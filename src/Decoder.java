import java.util.*;

/**
 * JJS moveset decoder: base64 -> zstd -> text.
 * No libraries needed; the zstd decompressor is included below.
 */

public class Decoder {

    public static String baseMovesetData;

    public static  String getBaseMovementData(){
        return baseMovesetData;
    }

    public static void main(String[] args){ Display.main(args); }
    static byte[] decodeText(String text) {
        byte[] raw = Base64.getMimeDecoder().decode(text.replace("\uFEFF", "").trim());
        return Zstd.decompress(raw);
    }

    static String pretty(String s) {
        StringBuilder sb = new StringBuilder();
        int ind = 0;
        boolean str = false, esc = false, pendingNl = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (str) {
                sb.append(c);
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') str = false;
                continue;
            }
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t') continue;
            if (c == '{' || c == '[') {
                if (pendingNl) nl(sb, ind);
                sb.append(c);
                ind++;
                pendingNl = true;
            } else if (c == '}' || c == ']') {
                ind--;
                if (pendingNl) pendingNl = false;
                else nl(sb, ind);
                sb.append(c);
            } else if (c == ',') {
                sb.append(c);
                nl(sb, ind);
            } else if (c == ':') {
                sb.append(": ");
            } else {
                if (pendingNl) { nl(sb, ind); pendingNl = false; }
                sb.append(c);
                if (c == '"') str = true;
            }
        }
        return sb.toString();
    }

    static void nl(StringBuilder sb, int ind) {
        sb.append('\n');
        for (int i = 0; i < ind; i++) sb.append("  ");
    }

    // ======================================================================
    //  Minimal zstd decompressor (RFC 8878). Single pass, no dictionaries.
    // ======================================================================
    static final class Zstd {
        final byte[] src;
        int pos;                       // position in src
        byte[] out = new byte[1 << 16];
        int outLen;
        int rep0 = 1, rep1 = 4, rep2 = 8;
        Huf huf;
        Fse llT, ofT, mlT;

        Zstd(byte[] src) { this.src = src; }

        static byte[] decompress(byte[] data) {
            Zstd z = new Zstd(data);
            while (z.pos + 4 <= data.length) {
                long magic = z.u32(z.pos);
                if (magic == 0xFD2FB528L) {
                    z.pos += 4;
                    z.frame();
                } else if ((magic & 0xFFFFFFF0L) == 0x184D2A50L) {
                    z.pos += 8 + (int) z.u32(z.pos + 4);
                } else {
                    throw new IllegalStateException("Not zstd data (bad magic number)");
                }
            }
            return Arrays.copyOf(z.out, z.outLen);
        }

        long u32(int p) {
            return (src[p] & 0xFFL) | ((src[p + 1] & 0xFFL) << 8) | ((src[p + 2] & 0xFFL) << 16) | ((src[p + 3] & 0xFFL) << 24);
        }

        int u16(int p) { return (src[p] & 0xFF) | ((src[p + 1] & 0xFF) << 8); }

        void ensure(int n) {
            if (outLen + n > out.length) out = Arrays.copyOf(out, Math.max(out.length * 2, outLen + n));
        }

        void frame() {
            int fhd = src[pos++] & 0xFF;
            int fcsFlag = fhd >> 6;
            boolean single = (fhd & 0x20) != 0;
            boolean checksum = (fhd & 0x04) != 0;
            int dictFlag = fhd & 3;
            if (!single) pos++;                               // window descriptor
            pos += new int[]{0, 1, 2, 4}[dictFlag];           // dictionary id (ignored)
            pos += fcsFlag == 0 ? (single ? 1 : 0) : (1 << fcsFlag);   // content size

            rep0 = 1; rep1 = 4; rep2 = 8;
            huf = null; llT = null; ofT = null; mlT = null;

            boolean last;
            do {
                int bh = (src[pos] & 0xFF) | ((src[pos + 1] & 0xFF) << 8) | ((src[pos + 2] & 0xFF) << 16);
                pos += 3;
                last = (bh & 1) != 0;
                int type = (bh >> 1) & 3;
                int size = bh >>> 3;
                switch (type) {
                    case 0:
                        ensure(size);
                        System.arraycopy(src, pos, out, outLen, size);
                        outLen += size;
                        pos += size;
                        break;
                    case 1:
                        ensure(size);
                        Arrays.fill(out, outLen, outLen + size, src[pos]);
                        outLen += size;
                        pos += 1;
                        break;
                    case 2:
                        block(pos, pos + size);
                        pos += size;
                        break;
                    default:
                        throw new IllegalStateException("Bad block type");
                }
            } while (!last);
            if (checksum) pos += 4;
        }

        // ---------------- compressed block ----------------
        int cur;   // cursor used while parsing a block

        void block(int start, int end) {
            int p = start;
            int b0 = src[p] & 0xFF;
            int ltype = b0 & 3;
            int sf = (b0 >> 2) & 3;
            byte[] lit;

            if (ltype < 2) {
                int regen, hdr;
                if (sf == 0 || sf == 2) { regen = b0 >> 3; hdr = 1; }
                else if (sf == 1) { regen = (b0 | ((src[p + 1] & 0xFF) << 8)) >> 4; hdr = 2; }
                else { regen = (b0 | ((src[p + 1] & 0xFF) << 8) | ((src[p + 2] & 0xFF) << 16)) >> 4; hdr = 3; }
                p += hdr;
                if (ltype == 0) {
                    lit = Arrays.copyOfRange(src, p, p + regen);
                    p += regen;
                } else {
                    lit = new byte[regen];
                    Arrays.fill(lit, src[p]);
                    p += 1;
                }
            } else {
                int streams = sf == 0 ? 1 : 4;
                int hdr = sf <= 1 ? 3 : (sf == 2 ? 4 : 5);
                int nb = sf <= 1 ? 10 : (sf == 2 ? 14 : 18);
                long hv = 0;
                for (int i = 0; i < hdr; i++) hv |= (src[p + i] & 0xFFL) << (8 * i);
                int mask = (1 << nb) - 1;
                int regen = (int) ((hv >> 4) & mask);
                int comp = (int) ((hv >> (4 + nb)) & mask);
                p += hdr;
                int litEnd = p + comp;
                if (ltype == 2) {
                    cur = p;
                    huf = readHuffTree(p);
                    p = cur;
                } else if (huf == null) {
                    throw new IllegalStateException("Treeless literals without a previous Huffman table");
                }
                lit = huffStreams(huf, p, litEnd, regen, streams);
                p = litEnd;
            }

            // ---- sequences ----
            int nbSeq;
            int s0 = src[p++] & 0xFF;
            if (s0 == 0) nbSeq = 0;
            else if (s0 < 128) nbSeq = s0;
            else if (s0 < 255) nbSeq = ((s0 - 128) << 8) + (src[p++] & 0xFF);
            else { nbSeq = (src[p] & 0xFF) + ((src[p + 1] & 0xFF) << 8) + 0x7F00; p += 2; }

            if (nbSeq == 0) {
                ensure(lit.length);
                System.arraycopy(lit, 0, out, outLen, lit.length);
                outLen += lit.length;
                return;
            }

            int modes = src[p++] & 0xFF;
            cur = p;
            llT = table((modes >> 6) & 3, llT, 9, LL_DIST, 6);
            ofT = table((modes >> 4) & 3, ofT, 8, OF_DIST, 5);
            mlT = table((modes >> 2) & 3, mlT, 9, ML_DIST, 6);
            p = cur;

            BBits br = new BBits(src, p, end);
            int llS = br.read(llT.log);
            int ofS = br.read(ofT.log);
            int mlS = br.read(mlT.log);
            int litPos = 0;

            for (int i = 0; i < nbSeq; i++) {
                int ofCode = ofT.sym[ofS];
                int mlCode = mlT.sym[mlS];
                int llCode = llT.sym[llS];
                if (ofCode > 28 || mlCode > 52 || llCode > 35) throw new IllegalStateException("Bad sequence code");

                int ofValue = (1 << ofCode) + br.read(ofCode);
                int ml = ML_BASE[mlCode] + br.read(ML_BITS[mlCode]);
                int ll = LL_BASE[llCode] + br.read(LL_BITS[llCode]);

                if (i < nbSeq - 1) {
                    llS = llT.base[llS] + br.read(llT.nb[llS]);
                    mlS = mlT.base[mlS] + br.read(mlT.nb[mlS]);
                    ofS = ofT.base[ofS] + br.read(ofT.nb[ofS]);
                }

                int offset;
                if (ofValue > 3) {
                    offset = ofValue - 3;
                    rep2 = rep1; rep1 = rep0; rep0 = offset;
                } else {
                    int idx = ofValue - 1 + (ll == 0 ? 1 : 0);
                    if (idx == 0) {
                        offset = rep0;
                    } else if (idx == 1) {
                        offset = rep1;
                        rep1 = rep0; rep0 = offset;
                    } else {
                        offset = (idx == 2) ? rep2 : rep0 - 1;
                        rep2 = rep1; rep1 = rep0; rep0 = offset;
                    }
                }
                if (offset <= 0) throw new IllegalStateException("Bad offset");

                if (litPos + ll > lit.length) throw new IllegalStateException("Literal overrun");
                ensure(ll + ml);
                System.arraycopy(lit, litPos, out, outLen, ll);
                litPos += ll;
                outLen += ll;
                if (offset > outLen) throw new IllegalStateException("Match offset too far back");
                for (int k = 0; k < ml; k++) {
                    out[outLen] = out[outLen - offset];
                    outLen++;
                }
            }

            int rest = lit.length - litPos;
            ensure(rest);
            System.arraycopy(lit, litPos, out, outLen, rest);
            outLen += rest;
        }

        Fse table(int mode, Fse prev, int maxLog, short[] dist, int defLog) {
            switch (mode) {
                case 0: return Fse.build(dist, defLog);
                case 1: return Fse.rle(src[cur++] & 0xFF);
                case 2: {
                    int[] used = new int[1];
                    Fse f = Fse.read(src, cur, maxLog, used);
                    cur += used[0];
                    return f;
                }
                default:
                    if (prev == null) throw new IllegalStateException("Repeat table with no previous table");
                    return prev;
            }
        }

        // ---------------- Huffman ----------------
        Huf readHuffTree(int p) {
            int hb = src[p++] & 0xFF;
            int[] w = new int[260];
            int n;
            if (hb >= 128) {
                n = hb - 127;
                for (int i = 0; i < n; i++) {
                    int by = src[p + (i >> 1)] & 0xFF;
                    w[i] = (i & 1) == 0 ? by >> 4 : by & 15;
                }
                p += (n + 1) / 2;
            } else {
                int[] used = new int[1];
                Fse t = Fse.read(src, p, 6, used);
                int fseEnd = p + hb;
                BBits br = new BBits(src, p + used[0], fseEnd);
                int s1 = br.read(t.log);
                int s2 = br.read(t.log);
                n = 0;
                while (true) {
                    if (n > 254) throw new IllegalStateException("Too many Huffman weights");
                    w[n++] = t.sym[s1];
                    s1 = t.base[s1] + br.read(t.nb[s1]);
                    if (br.pos < 0) { w[n++] = t.sym[s2]; break; }
                    w[n++] = t.sym[s2];
                    s2 = t.base[s2] + br.read(t.nb[s2]);
                    if (br.pos < 0) { w[n++] = t.sym[s1]; break; }
                }
                p = fseEnd;
            }
            cur = p;

            long total = 0;
            for (int i = 0; i < n; i++) if (w[i] > 0) total += 1L << (w[i] - 1);
            if (total == 0) throw new IllegalStateException("Bad Huffman weights");
            int maxBits = 64 - Long.numberOfLeadingZeros(total);
            long left = (1L << maxBits) - total;
            if (maxBits > 12 || left == 0 || (left & (left - 1)) != 0) throw new IllegalStateException("Bad Huffman weights");
            w[n++] = (63 - Long.numberOfLeadingZeros(left)) + 1;

            Huf h = new Huf();
            h.maxBits = maxBits;
            int size = 1 << maxBits;
            h.sym = new int[size];
            h.nb = new int[size];
            int idx = 0;
            for (int wt = 1; wt <= maxBits; wt++) {
                for (int s = 0; s < n; s++) {
                    if (w[s] == wt) {
                        int len = 1 << (wt - 1);
                        for (int k = 0; k < len; k++) {
                            h.sym[idx + k] = s;
                            h.nb[idx + k] = maxBits + 1 - wt;
                        }
                        idx += len;
                    }
                }
            }
            if (idx != size) throw new IllegalStateException("Bad Huffman table");
            return h;
        }

        byte[] huffStreams(Huf h, int p, int end, int regen, int streams) {
            byte[] o = new byte[regen];
            if (streams == 1) {
                huffOne(h, p, end, o, 0, regen);
            } else {
                int s1 = u16(p), s2 = u16(p + 2), s3 = u16(p + 4);
                int b = p + 6;
                int seg = (regen + 3) / 4;
                int[] st = {b, b + s1, b + s1 + s2, b + s1 + s2 + s3};
                int[] en = {b + s1, b + s1 + s2, b + s1 + s2 + s3, end};
                for (int i = 0; i < 4; i++) {
                    int off = i * seg;
                    int cnt = Math.max(0, Math.min(seg, regen - off));
                    if (cnt > 0) huffOne(h, st[i], en[i], o, off, cnt);
                }
            }
            return o;
        }

        void huffOne(Huf h, int p, int end, byte[] o, int off, int cnt) {
            BBits br = new BBits(src, p, end);
            for (int i = 0; i < cnt; i++) {
                int idx = br.peek(h.maxBits);
                o[off + i] = (byte) h.sym[idx];
                br.pos -= h.nb[idx];
            }
        }

        // ---------------- tables and constants ----------------
        static short[] d(int... spec) {
            int n = 0;
            for (int i = 1; i < spec.length; i += 2) n += spec[i];
            short[] r = new short[n];
            int k = 0;
            for (int i = 0; i < spec.length; i += 2) for (int j = 0; j < spec[i + 1]; j++) r[k++] = (short) spec[i];
            return r;
        }

        static final short[] LL_DIST = d(4, 1, 3, 1, 2, 11, 1, 3, 2, 9, 3, 1, 2, 1, 1, 5, -1, 4);
        static final short[] ML_DIST = d(1, 1, 4, 1, 3, 1, 2, 6, 1, 37, -1, 7);
        static final short[] OF_DIST = d(1, 6, 2, 3, 1, 15, -1, 5);

        static final int[] LL_BASE = new int[36];
        static final int[] LL_BITS = new int[36];
        static final int[] ML_BASE = new int[53];
        static final int[] ML_BITS = new int[53];

        static {
            int[] llb = {16, 18, 20, 22, 24, 28, 32, 40, 48, 64, 128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768, 65536};
            int[] llx = {1, 1, 1, 1, 2, 2, 3, 3, 4, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
            for (int i = 0; i < 16; i++) LL_BASE[i] = i;
            for (int i = 0; i < 20; i++) { LL_BASE[16 + i] = llb[i]; LL_BITS[16 + i] = llx[i]; }
            int[] mlb = {35, 37, 39, 41, 43, 47, 51, 59, 67, 83, 99, 131, 259, 515, 1027, 2051, 4099, 8195, 16387, 32771, 65539};
            int[] mlx = {1, 1, 1, 1, 2, 2, 3, 3, 4, 4, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
            for (int i = 0; i < 32; i++) ML_BASE[i] = i + 3;
            for (int i = 0; i < 21; i++) { ML_BASE[32 + i] = mlb[i]; ML_BITS[32 + i] = mlx[i]; }
        }
    }

    static final class Huf {
        int maxBits;
        int[] sym, nb;
    }

    /** FSE decoding table. */
    static final class Fse {
        int log;
        int[] sym, nb, base;

        static Fse rle(int s) {
            Fse f = new Fse();
            f.log = 0;
            f.sym = new int[]{s};
            f.nb = new int[]{0};
            f.base = new int[]{0};
            return f;
        }

        static Fse build(short[] prob, int log) {
            int size = 1 << log;
            Fse f = new Fse();
            f.log = log;
            f.sym = new int[size];
            f.nb = new int[size];
            f.base = new int[size];
            int[] next = new int[prob.length];
            int high = size - 1;
            for (int s = 0; s < prob.length; s++) {
                if (prob[s] == -1) { f.sym[high--] = s; next[s] = 1; }
                else next[s] = prob[s];
            }
            int step = (size >> 1) + (size >> 3) + 3;
            int mask = size - 1;
            int pos = 0;
            for (int s = 0; s < prob.length; s++) {
                for (int i = 0; i < prob[s]; i++) {
                    f.sym[pos] = s;
                    do { pos = (pos + step) & mask; } while (pos > high);
                }
            }
            for (int u = 0; u < size; u++) {
                int s = f.sym[u];
                int ns = next[s]++;
                int bits = log - (31 - Integer.numberOfLeadingZeros(ns));
                f.nb[u] = bits;
                f.base[u] = (ns << bits) - size;
            }
            return f;
        }

        /** Reads a table description (forward bitstream). used[0] = bytes consumed. */
        static Fse read(byte[] b, int start, int maxLog, int[] used) {
            int[] bp = {0};
            int log = fwd(b, start, bp, 4) + 5;
            if (log > maxLog) throw new IllegalStateException("FSE accuracy too large");
            int remaining = (1 << log) + 1;
            int threshold = 1 << log;
            int nbBits = log + 1;
            short[] prob = new short[256];
            int sym = 0;
            boolean prev0 = false;
            while (remaining > 1 && sym < 256) {
                if (prev0) {
                    int r;
                    do {
                        r = fwd(b, start, bp, 2);
                        sym += r;
                    } while (r == 3);
                    if (sym >= 256) throw new IllegalStateException("Bad FSE table");
                }
                int max = (2 * threshold - 1) - remaining;
                int count;
                int low = peekFwd(b, start, bp[0], nbBits - 1);
                if (low < max) {
                    count = low;
                    bp[0] += nbBits - 1;
                } else {
                    count = peekFwd(b, start, bp[0], nbBits);
                    if (count >= threshold) count -= max;
                    bp[0] += nbBits;
                }
                count--;
                remaining -= count < 0 ? -count : count;
                prob[sym++] = (short) count;
                prev0 = count == 0;
                while (remaining < threshold) { nbBits--; threshold >>= 1; }
            }
            if (remaining != 1) throw new IllegalStateException("Bad FSE table");
            used[0] = (bp[0] + 7) / 8;
            return build(Arrays.copyOf(prob, sym), log);
        }

        static int peekFwd(byte[] b, int start, int bitPos, int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                int bi = bitPos + i;
                int idx = start + (bi >> 3);
                int bit = idx < b.length ? (b[idx] >> (bi & 7)) & 1 : 0;
                v |= bit << i;
            }
            return v;
        }

        static int fwd(byte[] b, int start, int[] bp, int n) {
            int v = peekFwd(b, start, bp[0], n);
            bp[0] += n;
            return v;
        }
    }

    /** Bitstream that is read backwards from its last byte (used by FSE and Huffman data). */
    static final class BBits {
        final byte[] b;
        final int start;
        int pos;   // number of unread bits

        BBits(byte[] b, int start, int end) {
            this.b = b;
            this.start = start;
            int last = b[end - 1] & 0xFF;
            if (last == 0) throw new IllegalStateException("Bad bitstream");
            pos = (end - 1 - start) * 8 + (31 - Integer.numberOfLeadingZeros(last));
        }

        int peek(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                int bi = pos - n + i;
                int bit = bi >= 0 ? (b[start + (bi >> 3)] >> (bi & 7)) & 1 : 0;
                v |= bit << i;
            }
            return v;
        }

        int read(int n) {
            int v = peek(n);
            pos -= n;
            return v;
        }
    }
}

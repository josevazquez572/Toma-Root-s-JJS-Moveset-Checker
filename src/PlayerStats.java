import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** Reads exported stat passives and writes a new moveset copy. */
@SuppressWarnings("unchecked")
class PlayerStats {
    private static final Pattern HP=Pattern.compile("(?i)([0-9.]+)\\s+HP");
    private static final Pattern DEF=Pattern.compile("(?i)([0-9.]+)\\s+Defen[cs]e");
    final List<Object> rows;
    final List<Map<String,Object>> data=new ArrayList<>();
    final Set<Integer> changed=new HashSet<>();
    final Set<Double> scales=new LinkedHashSet<>();
    String hp="unspecified", speed="unspecified", defence="unspecified";
    int hpRow=-1, speedRow=-1, defenceRow=-1;
    PlayerStats(String text) {
        rows=(List<Object>)new Json(text).parse();
        for(Object item:rows) {
            Map<String,Object> row=ComboChecker.obj(item);
            Object payload=row.get("DATA");
            Map<String,Object> d=ComboChecker.obj(payload instanceof String?new Json((String)payload).parse():payload);
            int i=data.size();data.add(d);
            if(passive(row,d)) {
                String name=String.valueOf(row.get("NAME"));
                Matcher h=HP.matcher(name), f=DEF.matcher(name);
                if(h.matches()){hp=h.group(1);hpRow=i;}
                if(f.matches()){defence=f.group(1);defenceRow=i;}
                for(Object b:ComboChecker.list(d,"Line"))
                    if(isSpeed(b)){speed=String.valueOf(ComboChecker.obj(b).get("VALUE"));speedRow=i;}
            } else if(combat(row,d)) {
                double root=scale(d,1);scales.add(root);
                for(Object b:branches(d))scales.add(scale(ComboChecker.obj(b),root));
            }
        }
    }
    static boolean passive(Map<String,Object> r,Map<String,Object> d) {
        return "SKILL".equals(r.get("K_NAME")) && d.get("Prop") instanceof Map
            && Boolean.TRUE.equals(ComboChecker.obj(d.get("Prop")).get("USE"))
            && ComboChecker.list(d,"Req").stream().anyMatch(x->"DUR".equals(ComboChecker.obj(x).get("K_NAME")));
    }
    static boolean combat(Map<String,Object> r,Map<String,Object> d) {
        return Set.of("SKILL","MELEE","SPECIAL").contains(r.get("K_NAME"))
            && !passive(r,d) && !ComboChecker.list(d,"Line").isEmpty();
    }
    static Collection<Object> branches(Map<String,Object> d) {
        return d.get("Branch") instanceof Map?ComboChecker.obj(d.get("Branch")).values():List.of();
    }
    static boolean isSpeed(Object block) {
        Map<String,Object> b=ComboChecker.obj(block);
        return "STATE".equals(b.get("K_NAME")) && "SpeedMultiplier".equals(b.get("STATE"));
    }
    static double scale(Map<String,Object> d,double fallback) {
        if(!(d.get("Prop") instanceof Map))return fallback;
        Object v=ComboChecker.obj(d.get("Prop")).get("DMG");
        if(v==null)return fallback;
        double value=Double.parseDouble(v.toString());
        if(!Double.isFinite(value)||value<0)throw new IllegalArgumentException("Invalid DMG "+v);
        return value;
    }
    int dummy(String name) {
        Map<String,Object> d=new LinkedHashMap<>();
        d.put("Line",new ArrayList<>());d.put("Req",List.of(Map.of("K_NAME","DUR")));
        d.put("Prop",Map.of("USE",true,"AWK",true,"AWK2",true,"NOSTUN",true,"NOCANCEL",true));
        int i=rows.size();
        rows.add(new LinkedHashMap<>(Map.of("K_NAME","SKILL","KEY",0,"ADD",false,"COOLDOWN",0,"NAME",name)));
        data.add(d);changed.add(i);return i;
    }
    static final String[] ROLLS={"Lesser","Base","Greater","Prodigious","Mastered"};
    static final String[] STATS={"CE Output","CE Reinforcement","Strength","Agility","Potential"};
    static final double[] CE={.95,1,1.05,1.10,1.15};
    static final double[] STR={.90,1,1.08,1.16,1.24};
    static final double[] AGI={.94,1,1.08,1.16,1.24};
    static final List<String> GRADES=List.of("Grade 4","Grade 3","Semi-Grade 2","Grade 2","Semi-Grade 1","Grade 1","Special Grade");
    final Map<String,String> profile=new LinkedHashMap<>();
    static String input(BufferedReader in,String label) throws IOException {
        System.out.print(label+" > ");System.out.flush();
        String s=in.readLine();
        if(s==null)throw new EOFException("Missing "+label);
        return s.trim();
    }
    static int choice(BufferedReader in,String label,int min,int max) throws IOException {
        while(true){
            try {int v=Integer.parseInt(input(in,label));if(v>=min && v<=max)return v;}
            catch(NumberFormatException ignored){}
            System.out.println("Enter a number from "+min+" to "+max+".");
        }
    }
    static void setScale(Map<String,Object> d,double multiplier){
        if(!(d.get("Prop") instanceof Map))d.put("Prop",new LinkedHashMap<>());
        ComboChecker.obj(d.get("Prop")).put("DMG",java.math.BigDecimal.valueOf(multiplier)
            .setScale(6,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString());
    }
    void edit(BufferedReader in) throws IOException {
        int grade=GRADES.indexOf(Display.grade);
        if(grade<0)throw new IllegalArgumentException("Select a grade first.");
        int[] baseHP={150,250,300,400,550,800,1000};
        int[] moveGuide={3,4,5,5,6,7,8}, m1Guide={14,16,18,20,22,24,26};
        String plus=grade==6?"+":"";
        System.out.println("Grade guide | moves "+moveGuide[grade]+plus+" | M1 chain "+m1Guide[grade]+plus
            +" | R Special "+(grade>=3?"yes":"no")+" | Awakening "+(grade>=4?"yes":"no"));
        int base=grade==6?choice(in,"Staff-approved base HP (1000+)",1000,Integer.MAX_VALUE):baseHP[grade];
        int[] rolls=new int[5];
        System.out.println("1 Lesser / 2 Base / 3 Greater / 4 Prodigious / 5 Mastered");
        for(int i=0;i<STATS.length;i++){
            while(true){
                String v=input(in,STATS[i]+" roll on your sheet");
                int r=-1;
                for(int j=0;j<5;j++)if(ROLLS[j].equalsIgnoreCase(v)||Integer.toString(j+1).equals(v))r=j;
                if(r<0){System.out.println("Enter a roll name or 1-5.");continue;}
                rolls[i]=r;profile.put(STATS[i],ROLLS[r]);break;
            }
        }
        hp=java.math.BigDecimal.valueOf(base).multiply(java.math.BigDecimal.valueOf(CE[rolls[1]])).stripTrailingZeros().toPlainString();
        if(hpRow<0)hpRow=dummy(hp+" HP");
        ComboChecker.obj(rows.get(hpRow)).put("NAME",hp+" HP");
        if(speedRow<0)speedRow=hpRow;
        List<Object> line=ComboChecker.list(data.get(speedRow),"Line");
        speed=Double.toString(AGI[rolls[3]]);
        line.removeIf(o->isSpeed(o)||"JumpMultiplier".equals(ComboChecker.obj(o).get("STATE")));
        for(String state:List.of("SpeedMultiplier","JumpMultiplier"))
            line.add(Map.of("K_NAME","STATE","STATE",state,"VALUE",AGI[rolls[3]],"TIME",999999));
        changed.add(speedRow);changed.add(hpRow);
        List<Integer> skills=new ArrayList<>();
        for(int i=0;i<data.size();i++){
            Map<String,Object> row=ComboChecker.obj(rows.get(i)),d=data.get(i);
            if(!combat(row,d))continue;
            boolean melee="MELEE".equals(row.get("K_NAME"));
            if(!melee)skills.add(i);
            double mult=melee?STR[rolls[2]]:CE[rolls[0]];
            setScale(d,mult);
            for(Object branch:branches(d)){
                Map<String,Object> b=ComboChecker.obj(branch);
                if(b.get("Prop") instanceof Map && ComboChecker.obj(b.get("Prop")).containsKey("DMG"))setScale(b,mult);
            }
            changed.add(i);
        }
        int potential=rolls[4];
        int slots=new int[]{1,0,1,2,4}[potential];
        for(int pick=0;pick<slots && !skills.isEmpty();pick++){
            for(int j=0;j<skills.size();j++)System.out.println((j+1)+" "+ComboChecker.obj(rows.get(skills.get(j))).get("NAME"));
            int selected=choice(in,potential==0?"Move with 25% penalty":"Black Flash move (0 to finish)",potential==0?1:0,skills.size());
            if(selected==0)break;
            int i=skills.remove(selected-1);
            Map<String,Object> d=data.get(i);
            if(potential==0){
                profile.put("Potential penalty",Objects.toString(ComboChecker.obj(rows.get(i)).get("NAME")));
                setScale(d,CE[rolls[0]]*.75);
                for(Object b:branches(d))setScale(ComboChecker.obj(b),CE[rolls[0]]*.75);
            } else {
                Map<String,Object> branches=d.get("Branch") instanceof Map?ComboChecker.obj(d.get("Branch")):Map.of();
                List<String> names=new ArrayList<>(branches.keySet());
                if(names.isEmpty()){System.out.println("This move needs a Black Flash condition branch first.");pick--;continue;}
                for(int j=0;j<names.size();j++)System.out.println((j+1)+" "+names.get(j));
                int which=choice(in,"Existing branch that deals the conditional hit (0 to skip)",0,names.size());
                if(which==0){pick--;continue;}
                String name=names.get(which-1);
                setScale(ComboChecker.obj(branches.get(name)),CE[rolls[0]]*1.5);
                profile.put("Black Flash "+(pick+1),ComboChecker.obj(rows.get(i)).get("NAME")+" / "+name);
            }
        }
        profile.put("Grade",Display.grade);
        data.get(hpRow).put("CheckerStats",new LinkedHashMap<>(profile));
    }
    String serialize(){
        for(int i:changed)ComboChecker.obj(rows.get(i)).put("DATA",json(data.get(i)));
        return json(rows);
    }
    static String json(Object x){
        if(x instanceof Map){
            StringJoiner j=new StringJoiner(",","{","}");
            ComboChecker.obj(x).forEach((k,v)->j.add(json(k)+":"+json(v)));return j.toString();
        }
        if(x instanceof List){
            StringJoiner j=new StringJoiner(",","[","]");for(Object v:(List<?>)x)j.add(json(v));return j.toString();
        }
        if(!(x instanceof String))return String.valueOf(x);
        StringBuilder s=new StringBuilder("\"");
        for(char c:((String)x).toCharArray()){
            if(c=='"'||c=='\\')s.append('\\').append(c);
            else if(c<32)s.append(String.format("\\u%04x",(int)c));
            else s.append(c);
        }
        return s.append('"').toString();
    }
    static String encode(String text){
        return Base64.getEncoder().encodeToString(MovesetEncoder.compress(text.getBytes(StandardCharsets.UTF_8)));
    }
    static void export(Path path,String text) throws IOException {
        boolean raw=path.toString().toLowerCase(Locale.ROOT).endsWith(".json");
        Files.writeString(path,raw?text:encode(text),StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);
    }
}

/** Zstandard frame writer for moveset JSON. Shares the decoder's standard sequence tables. */
final class MovesetEncoder {
    private static final int BLOCK = 128 * 1024;
    private static final Decoder.Fse LL = Decoder.Fse.build(Decoder.Zstd.LL_DIST,6);
    private static final Decoder.Fse ML = Decoder.Fse.build(Decoder.Zstd.ML_DIST,6);
    private static final Decoder.Fse OF = Decoder.Fse.build(Decoder.Zstd.OF_DIST,5);

    static byte[] compress(byte[] input) {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        little(frame,0xfd2fb528,4);
        frame.write(0xa0);
        little(frame,input.length,4);
        int[] heads = new int[65536], previous = new int[BLOCK];
        Arrays.fill(heads,-1);
        int start=0;
        do {
            int size=Math.min(BLOCK,input.length-start);
            byte[] packed=pack(input,start,start+size,heads,previous);
            boolean smaller=packed!=null && packed.length<size;
            int header=((smaller?packed.length:size)<<3) | (smaller?4:0);
            if(size==input.length-start) header|=1;
            little(frame,header,3);
            if(smaller) frame.writeBytes(packed);
            else frame.write(input,start,size);
            start+=size;
        } while(start<input.length);
        return frame.toByteArray();
    }

    private static int hash(byte[] a,int i) {
        int word=(a[i]&255)|((a[i+1]&255)<<8)|((a[i+2]&255)<<16)|(a[i+3]<<24);
        return (word*0x9e3779b1)>>>16;
    }

    private static byte[] pack(byte[] a,int start,int end,int[] heads,int[] previous) {
        ByteArrayOutputStream literals=new ByteArrayOutputStream();
        List<int[]> sequences=new ArrayList<>();
        int anchor=start,i=start;
        while(end-i>=4) {
            int match=0,length=3;
            int candidate=heads[hash(a,i)];
            for(int tries=0;tries<48 && candidate>=0 && i-candidate<BLOCK;tries++) {
                int n=0;
                while(n<end-i && a[candidate+n]==a[i+n])n++;
                if(n>length){length=n;match=candidate;}
                if(n==end-i)break;
                candidate=previous[candidate&(BLOCK-1)];
            }
            int step=1;
            if(length>=4) {
                sequences.add(new int[]{i-anchor,length,i-match+3});
                literals.write(a,anchor,i-anchor);
                step=length;anchor=i+step;
            }
            int next=i+step;
            while(i<next){
                if(a.length-i>=4){
                    int key=hash(a,i);
                    previous[i&(BLOCK-1)]=heads[key];heads[key]=i;
                }
                i++;
            }
        }
        if(sequences.isEmpty())return null;
        literals.write(a,anchor,end-anchor);
        ByteArrayOutputStream block=new ByteArrayOutputStream();
        int n=literals.size();
        if(n<32) little(block,n<<3,1);
        else if(n<4096) little(block,(n<<4)|4,2);
        else little(block,(n<<4)|12,3);
        block.writeBytes(literals.toByteArray());
        int count=sequences.size();
        if(count<128)block.write(count);
        else if(count<0x7f00){block.write(128+(count>>>8));block.write(count);}
        else {block.write(255);little(block,count-0x7f00,2);}
        block.write(0); // predefined FSE tables
        Bits bits=new Bits();
        int ll=0,ml=0,of=0;
        for(int j=count-1;j>=0;j--){
            int[] seq=sequences.get(j);
            int lc=code(Decoder.Zstd.LL_BASE,seq[0]),mc=code(Decoder.Zstd.ML_BASE,seq[1]);
            int oc=31-Integer.numberOfLeadingZeros(seq[2]);
            boolean last=j==count-1;
            // Reverse the order in which the decoder consumes state transitions.
            of=state(OF,oc,of,last,bits);
            ml=state(ML,mc,ml,last,bits);
            ll=state(LL,lc,ll,last,bits);
            bits.put(seq[0]-Decoder.Zstd.LL_BASE[lc],Decoder.Zstd.LL_BITS[lc]);
            bits.put(seq[1]-Decoder.Zstd.ML_BASE[mc],Decoder.Zstd.ML_BITS[mc]);
            bits.put(seq[2]-(1<<oc),oc);
        }
        bits.put(ml,ML.log);bits.put(of,OF.log);bits.put(ll,LL.log);
        block.writeBytes(bits.finish());
        return block.toByteArray();
    }

    private static int code(int[] bases,int value){
        int i=Arrays.binarySearch(bases,value);
        return i>=0?i:-i-2;
    }
    private static int state(Decoder.Fse table,int symbol,int next,boolean last,Bits bits){
        for(int i=0;i<table.sym.length;i++){
            if(table.sym[i]!=symbol)continue;
            if(last)return i;
            int delta=next-table.base[i];
            if(delta>=0 && delta<(1<<table.nb[i])){
                bits.put(delta,table.nb[i]);return i;
            }
        }
        throw new IllegalStateException("Invalid Zstd sequence state");
    }
    private static void little(ByteArrayOutputStream out,int value,int bytes){
        for(int i=0;i<bytes;i++)out.write(value>>>(8*i));
    }
    private static final class Bits {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        int pending,width;
        void put(int value,int n){
            pending|=value<<width;width+=n;
            while(width>=8){out.write(pending);pending>>>=8;width-=8;}
        }
        byte[] finish(){
            put(1,1);
            if(width>0)out.write(pending);
            return out.toByteArray();
        }
    }
}

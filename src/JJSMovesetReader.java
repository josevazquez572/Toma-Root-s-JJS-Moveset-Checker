import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
 
@SuppressWarnings("unchecked")
public class JJSMovesetReader {
 
    // time for a come to jesus momement soon.
 
    public static String Reformat(String s){
        return s.replaceAll("\\\\\"[^\"\\\\]*\\\\\":\\{", "\n\n$0");
    }
 
    /*
       Average M1s
        Unless there is reason to do otherwise, default M1s should follow these standards:
        Position (0, 0, 4)
        Size (8.5, 8.5, 8.5)
        0.75s Stun
        0.225s - 0.275s Windup
        0.1s Endlag on hit & miss
        0.5s Stun/Endlag on missed final hit or uppercut; 0.75s Stun/Endlag on missed downslam
 
    Fast M1s: windup 0.15s - 0.2s.   Slow M1s: 0.85s stun, windup 0.3s - 0.4s+.
    */
 
    // ==================================================================
    //  THE NUMBERS FROM THE STANDARDS. Change them here.
    // ==================================================================
    static final double SIZE = 8.5;
    static final double HIT_ENDLAG = 0.1;
    static final double MISS_ENDLAG = 0.1;
    static final double MISS_ENDLAG_FINAL = 0.5;       // missed final hit or uppercut
    static final double MISS_ENDLAG_DOWNSLAM = 0.75;   // missed downslam
 
    public static double stunFor(String t){
        return t.equalsIgnoreCase("Slow") ? 0.85 : 0.75;
    }
 
    public static double[] windupRange(String t){
        if (t.equalsIgnoreCase("Average")) return new double[]{0.225, 0.275};
        if (t.equalsIgnoreCase("Fast"))    return new double[]{0.15, 0.2};
        if (t.equalsIgnoreCase("Slow"))    return new double[]{0.3, 99};      // "0.3s - 0.4s+" has no real top
        return null;
    }
 
    // ==================================================================
    //  GRADE: the decoded moveset goes in as a String.
    //
    //  Each M1 gets one of three results:
    //     PASS    nothing wrong and nothing odd
    //     REVIEW  no rule is clearly broken, but something needs a human look
    //             (modes, loops, grabs, hidden hitboxes, things that can't be measured)
    //     FAIL    a rule is clearly broken on the real M1 attack
    // ==================================================================
    public static void Grade(String text){
 
        List<Object> moves = (List<Object>) new Json(text.trim()).parse();
        int pass = 0, review = 0, fail = 0;
 
        for (Object o : moves){
            Map<String, Object> move = (Map<String, Object>) o;
 
            if(!"MELEE".equals(move.get("K_NAME"))) continue;
 
            Map<String, Object> data = (Map<String, Object>) new Json((String) move.get("DATA")).parse();
 
            System.out.println("M1 " + move.get("NAME") + ":");
            String verdict = CheckM1(data, "Average");
            System.out.println("  RESULT: " + verdict);
 
            if (verdict.equals("PASS")) pass++;
            else if (verdict.equals("REVIEW")) review++;
            else fail++;
        }
 
        System.out.println("\nM1 summary: " + pass + " PASS, " + review + " REVIEW, " + fail + " FAIL\n");
 
        ComboChecker.Check(text);
    }
 
    // ==================================================================
    //  CHECK ONE M1
    // ==================================================================
 
    // One "attack line": a list of blocks that runs top to bottom and (probably) contains a hit.
    static final class AttackPath {
        String label;          // for messages
        String branchName;     // null for the main line
        List<Object> line;
        double expectedMiss;   // how long the endlag should be if it misses
        boolean mode;          // reached through a conditional jump (a "mode"), not the plain M1
        boolean air;           // a variant that needs the player in the AIR (the downslam)
 
        AttackPath(String label, String branchName, List<Object> line, double expectedMiss, boolean mode, boolean air){
            this.label = label; this.branchName = branchName; this.line = line;
            this.expectedMiss = expectedMiss; this.mode = mode; this.air = air;
        }
    }
 
    static List<String> NOTES = new ArrayList<>();
 
    public static String CheckM1(Map<String, Object> m1, String t){
 
        if (windupRange(t) == null) {
            System.out.println("  FAIL: unknown M1 type " + t);
            return "FAIL";
        }
 
        List<String> fails = new ArrayList<>();
        List<String> reviews = new ArrayList<>();
        NOTES = new ArrayList<>();
 
        Map<String, Object> branches = branchesOf(m1);
        List<Object> main = lineOf(m1);
 
        // The main line is the plain M1. Its BRANCH blocks are the variants (uppercut, downslam).
        // TAG blocks that jump to a branch are conditional "modes".
        // An M1 whose main line has BRANCH blocks is the final hit.
        boolean isFinalHit = countKind(main, "BRANCH") > 0;
 
        List<AttackPath> paths = new ArrayList<>();
        paths.add(new AttackPath("main line", null, main, isFinalHit ? MISS_ENDLAG_FINAL : MISS_ENDLAG, false, false));
        findPaths(main, branches, new HashSet<>(), paths, false);
 
        boolean anyReal = false;
        Set<String> analyzed = new HashSet<>();
        for (AttackPath p : paths) {
            if (p.branchName != null) analyzed.add(p.branchName);
            anyReal |= checkPath(p, branches, t, fails, reviews);     // |= so every path gets checked
        }
        if (!anyReal) fails.add("no hitbox that deals damage was found");
 
        // Damaging hitboxes hiding in branches that aren't attack lines (hit/target branches etc.)
        for (Map.Entry<String, Object> e : branches.entrySet()) {
            if (analyzed.contains(e.getKey())) continue;
            List<Map<String, Object>> hidden = new ArrayList<>();
            findHitBoxes(e.getValue(), hidden);
            for (Map<String, Object> hb : hidden) {
                if (damageOf(hb) > 0) {
                    reviews.add("damaging hitbox hiding in branch \"" + e.getKey() + "\" (damage "
                            + fmt(hb.get("DAMAGE")) + ", size " + hb.get("SIZE") + ")");
                }
            }
        }
 
        if (countKindDeep(m1, "GRAB") > 0)       reviews.add("contains a GRAB, check it by hand");
        if (countKindDeep(m1, "PROJECTILE") > 0) reviews.add("contains a PROJECTILE, check it by hand");
 
        for (String s : fails)   System.out.println("  FAIL: " + s);
        for (String s : reviews) System.out.println("  REVIEW: " + s);
        for (String s : NOTES)   System.out.println("  note: " + s);
 
        if (!fails.isEmpty()) return "FAIL";
        if (!reviews.isEmpty()) return "REVIEW";
        return "PASS";
    }
 
    // Finds the attack lines reachable from a line by following BRANCH and TAG jumps.
    static void findPaths(List<Object> line, Map<String, Object> branches, Set<String> seen, List<AttackPath> paths, boolean inside){
        for (Object o : line) {
            Map<String, Object> block = (Map<String, Object>) o;
            String k = kind(block);
            Object name = block.get("BRANCH");
 
            if (!(k.equals("BRANCH") || k.equals("TAG"))) continue;
            if (!(name instanceof String)) continue;
            String n = (String) name;
            if (!branches.containsKey(n) || !seen.add(n)) continue;
 
            Map<String, Object> branch = (Map<String, Object>) branches.get(n);
            List<Object> branchLine = lineOf(branch);
 
            // A BRANCH block straight out of the main line is a variant (uppercut / downslam).
            // Anything else is a conditional mode.
            boolean variant = k.equals("BRANCH") && !inside;
            boolean air = requiresAir(branch);
            double expected = variant ? (air ? MISS_ENDLAG_DOWNSLAM : MISS_ENDLAG_FINAL) : MISS_ENDLAG;
 
            paths.add(new AttackPath("branch \"" + n + "\"", n, branchLine, expected, !variant, air));
            findPaths(branchLine, branches, seen, paths, true);
        }
    }
 
    // Checks one attack line. Returns true if the line has a hitbox that deals damage.
    static boolean checkPath(AttackPath p, Map<String, Object> branches, String t, List<String> fails, List<String> reviews){
        List<String> bad = new ArrayList<>();      // a rule is clearly broken
        List<String> unsure = new ArrayList<>();   // can't be measured
 
        List<Integer> real = new ArrayList<>();
        int zero = 0;
        for (int i = 0; i < p.line.size(); i++) {
            if (!kind(p.line.get(i)).equals("HITBOX")) continue;
            if (damageOf((Map<String, Object>) p.line.get(i)) > 0) real.add(i);
            else zero++;
        }
        if (real.isEmpty()) return false;
 
        if (zero > 0) NOTES.add("ignored " + zero + " zero-damage hitbox(es) in " + p.label);
 
        // --- size, stun, position of every hitbox that deals damage ---
        for (int i : real) {
            Map<String, Object> hb = (Map<String, Object>) p.line.get(i);
 
            Object size = hb.get("SIZE");
            if (size == null) unsure.add("hitbox has no SIZE");
            else if (!sizeIs(size, SIZE, SIZE, SIZE)) bad.add("hitbox size is " + size + ", should be 8.5, 8.5, 8.5");
 
            Object stun = hb.get("STUN");
            if (stun == null) unsure.add("hitbox has no STUN");
            else if (!stunIs(stun, stunFor(t))) bad.add("stun is " + fmt(stun) + ", should be " + stunFor(t));
 
            // No POSITION written = the default (0, 0, 4); the default M1s don't write one.
            Object pos = hb.get("POSITION");
            if (pos != null && !positionOk(pos, p.air)) bad.add("hitbox position is " + pos + ", should be 0, 0, 4");
        }
 
        // --- timing ---
        if (real.size() > 1) {
            unsure.add(real.size() + " damaging hitboxes in one line, can't tell which is the real hit (timing not measured)");
        }
        else if (countKind(p.line, "LOOP") > 0) {
            unsure.add("has a LOOP, so its waits can't just be added up (timing not measured)");
        }
        else {
            int h = real.get(0);
 
            double windup = waitTotal(p.line, 0, h);
            double[] range = windupRange(t);
            if (windup < range[0] - 0.0001 || windup > range[1] + 0.0001) {
                String should = range[1] >= 99 ? range[0] + "s or more" : range[0] + "s - " + range[1] + "s";
                bad.add("windup is " + nice(windup) + "s, should be " + should);
            }
 
            double missEnd = waitTotal(p.line, h + 1, p.line.size());
            if (!close(missEnd, p.expectedMiss)) {
                bad.add("endlag on miss is " + nice(missEnd) + "s, should be " + p.expectedMiss + "s");
            }
 
            Map<String, Object> hb = (Map<String, Object>) p.line.get(h);
            Object hitName = hb.get("BRANCH");
            Object hitBranch = (hitName instanceof String) ? branches.get(hitName) : null;
            if (hitBranch == null) {
                unsure.add("hitbox doesn't point to a hit branch, endlag on hit not measured");
            }
            else {
                List<Object> hitLine = lineOf((Map<String, Object>) hitBranch);
                double hitEnd = waitTotal(hitLine, 0, hitLine.size());
                if (!close(hitEnd, HIT_ENDLAG)) {
                    bad.add("endlag on hit is " + nice(hitEnd) + "s (branch \"" + hitName + "\"), should be " + HIT_ENDLAG + "s");
                }
            }
        }
 
        // --- report ---
        if (p.mode) {
            // A conditional mode isn't the plain M1: show what differs, but as REVIEW, never FAIL.
            List<String> all = new ArrayList<>(bad);
            all.addAll(unsure);
            if (!all.isEmpty()) reviews.add(p.label + " (conditional mode): " + String.join("; ", all));
        }
        else {
            for (String s : bad)    fails.add(p.label + ": " + s);
            for (String s : unsure) reviews.add(p.label + ": " + s);
        }
        return true;
    }
 
    // ==================================================================
    //  SMALL CHECKS
    // ==================================================================
 
    public static boolean stunIs(Object stun, double x){
        if (!(stun instanceof Number))
            return false;
 
        return close(((Number) stun).doubleValue(), x);
    }
 
    // "8.5, 8.5, 8.5" is TEXT. Split it at the commas, turn the pieces into numbers, compare.
    public static boolean sizeIs(Object size, double x, double y, double z){
        if (!(size instanceof String))
            return false;
 
        String[] parts = ((String) size).split(",");
 
        if (parts.length != 3)
            return false;
 
        return close(Double.parseDouble(parts[0].trim()), x) && close(Double.parseDouble(parts[1].trim()), y) && close(Double.parseDouble(parts[2].trim()), z);
    }
 
    // Position is (0, 0, 4). The downslam hitbox sits lower on purpose in the default M1s,
    // so a variant that needs the AIR only has to match on X and Z.
    public static boolean positionOk(Object pos, boolean airVariant){
        if (!airVariant) return sizeIs(pos, 0, 0, 4);
        if (!(pos instanceof String)) return false;
        String[] parts = ((String) pos).split(",");
        if (parts.length != 3) return false;
        return close(Double.parseDouble(parts[0].trim()), 0) && close(Double.parseDouble(parts[2].trim()), 4);
    }
 
    public static boolean close(double a, double b){
        return Math.abs(a - b) < 0.0001;
    }
 
    // ==================================================================
    //  HELPERS (the combo checker uses these too)
    // ==================================================================
 
    public static void findHitBoxes(Object node, List<Map<String, Object>> found){
        if (node instanceof Map) {
            Map<String, Object> block = (Map<String, Object>) node;
            if ("HITBOX".equals(block.get("K_NAME"))) found.add(block);
            for (Object child : block.values()) findHitBoxes(child, found);
        }
        else if (node instanceof List) {
            for (Object child : (List<Object>) node) findHitBoxes(child, found);
        }
    }
 
    // How many blocks of this K_NAME are anywhere inside this thing?
    public static int countKindDeep(Object node, String k){
        int n = 0;
        if (node instanceof Map) {
            Map<String, Object> block = (Map<String, Object>) node;
            if (k.equals(block.get("K_NAME"))) n++;
            for (Object child : block.values()) n += countKindDeep(child, k);
        }
        else if (node instanceof List) {
            for (Object child : (List<Object>) node) n += countKindDeep(child, k);
        }
        return n;
    }
 
    public static List<Object> lineOf(Map<String, Object> thing){
        Object line = thing.get("Line");
        return (line instanceof List) ? (List<Object>) line : new ArrayList<>();
    }
 
    public static Map<String, Object> branchesOf(Map<String, Object> thing){
        Object b = thing.get("Branch");
        return (b instanceof Map) ? (Map<String, Object>) b : new LinkedHashMap<>();
    }
 
    public static double damageOf(Map<String, Object> hitbox){
        Object d = hitbox.get("DAMAGE");
        return (d instanceof Number) ? ((Number) d).doubleValue() : 0;
    }
 
    public static String kind(Object block){
        return String.valueOf(((Map<String, Object>) block).get("K_NAME"));
    }
 
    public static double timeOf(Object block){
        Object t = ((Map<String, Object>) block).get("TIME");
        return (t instanceof Number) ? ((Number) t).doubleValue() : 0;
    }
 
    // Adds up the WAIT blocks from position 'from' up to (not including) position 'to'.
    public static double waitTotal(List<Object> line, int from, int to){
        double total = 0;
        for (int i = from; i < to; i++) {
            if (kind(line.get(i)).equals("WAIT")) total += timeOf(line.get(i));
        }
        return total;
    }
 
    public static int countKind(List<Object> line, String k){
        int n = 0;
        for (Object block : line) if (kind(block).equals(k)) n++;
        return n;
    }
 
    public static boolean requiresAir(Map<String, Object> branch){
        Object req = branch.get("Req");
        if (!(req instanceof List)) return false;
        for (Object r : (List<Object>) req) if (kind(r).equals("AIR")) return true;
        return false;
    }
 
    // 0.22500000000000003 -> 0.225, so messages look clean
    public static double nice(double d){
        return Math.round(d * 1000) / 1000.0;
    }
 
    // 3.0 -> "3", 0.75 -> "0.75"
    public static String fmt(Object v){
        if (v instanceof Number) {
            double d = nice(((Number) v).doubleValue());
            return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
        }
        return String.valueOf(v);
    }
}
 
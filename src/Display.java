import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class Display {
    // THEME: edit these values to change the look without touching the checker.
    private static final String TITLE = "Toma Root's JJS Moveset Checker";
    private static final String EDITION = "Terminal Edition / v1.0";
    private static final int RULE_WIDTH = 36;
    private static final String PROMPT = "> "; // Use any text your terminal can display.
    private static final boolean ENABLE_COLOR = true; // false for plain text everywhere.
    // ANSI colors: 31 red, 32 green, 33 yellow, 34 blue, 35 magenta, 36 cyan.
    // Add "1;" before a color to make it bold. Change these to swap the palette.
    private static final String ACCENT = "0;37";
    private static final String MUTED = "2";
    private static final String PASS_COLOR = "1;32";
    private static final String FAIL_COLOR = "1;31";
    private static final String REVIEW_COLOR = "1;33";

    private static String paint(String color, String text) {
        if (!ENABLE_COLOR || System.console() == null || System.getenv("NO_COLOR") != null
                || "dumb".equalsIgnoreCase(System.getenv("TERM"))) return text;
        return "\033[" + color + "m" + text + "\033[0m";
    }

    // Change the divider character and spacing here to restyle section headings.
    private static void section(String title) {
        section(title, "");
    }

    private static void section(String title, String suffix) {
        System.out.println();
        System.out.println(paint(ACCENT, title) + suffix);
        System.out.println(paint(MUTED, "-".repeat(RULE_WIDTH)));
    }

    // Change the row prefix here for both grade limits and combo stats.
    private static void row(String label, Object value) {
        System.out.println("  " + paint(MUTED, label) + "  " + value);
    }

    public static String grade="";
    static int[] rules;
    static boolean select(String input){
        String key=input.toLowerCase(Locale.ROOT).replaceAll("[\\s-]","").replace("grade","");
        if(key.equals("4")) rules=new int[]{50,25,50,1};
        else if(key.equals("3")) rules=new int[]{70,35,60,1};
        else if(key.equals("semi2")) rules=new int[]{100,50,80,2};
        else if(key.equals("2")) rules=new int[]{140,70,110,2};
        else if(key.equals("semi1")) rules=new int[]{180,90,140,2};
        else if(key.equals("1")) rules=new int[]{250,125,200,3};
        else if(key.equals("special")) rules=null;
        else return false;
        if (key.equals("special")) grade = "Special Grade";
        else if (key.startsWith("semi")) grade = "Semi-Grade " + key.substring(4);
        else grade = "Grade " + key;
        return true;
    }
    public static void intputGrade(String input){
        if(!select(input))throw new IllegalArgumentException("Unknown grade "+input);
    }
    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception e) {
            section("Could not check the moveset");
            System.out.println(paint(FAIL_COLOR, Objects.toString(e.getMessage(), e.toString())));
        }
    }

    static void run(String[] args) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        section(TITLE);
        System.out.println(paint(MUTED, EDITION));
        System.out.println();
        System.out.println("Check your rolls, review the combos,");
        System.out.println("then export. A moderator gives final approval.");
        String selected=args.length>1?args[1]:grade;
        while (!select(selected)) {
            if (selected.isBlank()) {
                section("Choose a grade");
                System.out.println("  4 / 3 / Semi-Grade 2 / 2");
                System.out.println("  Semi-Grade 1 / 1 / Special Grade");
            } else System.out.println(paint(REVIEW_COLOR, "Unknown grade. Try again."));
            System.out.print(paint(ACCENT, PROMPT) + "Grade: ");
            System.out.flush();
            selected = in.readLine();
            if (selected == null) return;
        }
        section(grade);
        if (rules == null) {
            row("Damage cap", "None");
        } else {
            row("Combo cap", rules[0]);
            row("Move cap", rules[1]);
            row("Maximum Output cap", rules[2]);
            row("Extender allowance", rules[3]);
        }
        String first;
        if (args.length > 0) {
            first = args[0];
        } else {
            section("Load moveset");
            System.out.println("Enter a file path or paste encoded text.");
            System.out.print(paint(ACCENT, PROMPT));
            System.out.flush();
            first = in.readLine();
        }
        if (first == null) return;
        first = first.trim();
        if (first.length() >= 2 && first.startsWith("\"") && first.endsWith("\"")) {
            first = first.substring(1, first.length() - 1);
        }

        Path file = null;
        try {
            if (!first.isEmpty() && Files.isRegularFile(Paths.get(first))) file = Paths.get(first);
        } catch (InvalidPathException ignored) { }

        byte[] data;
        if (file != null) {
            String contents = Files.readString(file, StandardCharsets.UTF_8);
            if (contents.stripLeading().startsWith("[")) {
                gradeAndExport(contents,in,file);
                return;
            }
            data = Decoder.decodeText(contents);
        } else {
            StringBuilder sb = new StringBuilder(first);
            while (true) {
                try {
                    data = Decoder.decodeText(sb.toString());
                    break;
                } catch (Exception e) {
                    String line = in.readLine();
                    if (line == null || line.trim().isEmpty()) throw e;
                    sb.append(line.trim());
                }
            }
        }

        show(data, file,in);
    }

    static void gradeAndExport(String text,BufferedReader in,Path source) throws IOException {
        PlayerStats stats=new PlayerStats(text);
        section("Player stats");
        System.out.println("Enter your five current rolls. Grade sets your base HP.");
        stats.edit(in);
        section("Applied player stats");
        stats.profile.forEach(Display::row);
        row("Max HP",stats.hp);
        row("Movement and jump multiplier",stats.speed);
        text=stats.serialize();
        Decoder.baseMovesetData=text;
        section("Moveset report");
        JJSMovesetReader.Grade(text);
        text=offerFixes(text,in);
        Decoder.baseMovesetData=text;
        String base = source == null ? "moveset" : source.toString();
        for(int copy=1;;copy++){
            Path path=Paths.get(base+".encoded"+(copy==1?"":"-"+copy)+".txt");
            try {
                PlayerStats.export(path,text);
                section("Saved encoded file");
                System.out.println(path.toAbsolutePath());return;
            } catch(FileAlreadyExistsException e){ /* Keep previous exports. */ }
        }
    }

    // Preview on a separate parsed copy. Only the accepted copy reaches export.
    private static String offerFixes(String original, BufferedReader in) throws IOException {
        PlayerStats draft=new PlayerStats(original);
        List<String> preview=new ArrayList<>();
        for(int i=0;i<draft.rows.size();i++){
            Map<String,Object> move=ComboChecker.obj(draft.rows.get(i));
            Map<String,Object> data=draft.data.get(i);
            String name=String.valueOf(move.get("NAME"));
            if("MELEE".equals(move.get("K_NAME")) && ComboChecker.list(data,"Req").isEmpty()){
                for(Object block:ComboChecker.list(data,"Line")){
                    Map<String,Object> hit=ComboChecker.obj(block);
                    if(!"HITBOX".equals(hit.get("K_NAME")) || ComboChecker.num(hit,"DAMAGE",0)<=0)continue;
                    int before=preview.size();
                    double size=JJSMovesetReader.SIZE;
                    if(!JJSMovesetReader.sizeIs(hit.get("SIZE"),size,size,size))
                        change(hit,"SIZE",size+", "+size+", "+size,"M1 "+name,preview);
                    double stun=JJSMovesetReader.stunFor("Average");
                    if(!JJSMovesetReader.stunIs(hit.get("STUN"),stun))
                        change(hit,"STUN",stun,"M1 "+name,preview);
                    if(hit.containsKey("POSITION") && !JJSMovesetReader.positionOk(hit.get("POSITION"),false))
                        change(hit,"POSITION","0, 0, 4","M1 "+name,preview);
                    if(before!=preview.size())draft.changed.add(i);
                }
            } else if(rules!=null && PlayerStats.combat(move,data) && !"MELEE".equals(move.get("K_NAME"))){
                // Even Maximum Output cannot exceed this ceiling on a single hit.
                int before=preview.size();
                capHits(data,name,preview);
                for(Map.Entry<String,Object> branch:ComboChecker.obj(data.getOrDefault("Branch",Map.of())).entrySet())
                    capHits(ComboChecker.obj(branch.getValue()),name+"/"+branch.getKey(),preview);
                if(before!=preview.size())draft.changed.add(i);
            }
        }
        section("Auto-fix preview");
        if(preview.isEmpty()){
            System.out.println("No automatic fixes available. Exporting.");
            return original;
        }
        for(String line:preview)System.out.println("  "+line);
        System.out.println("Other balance findings need manual review.");
        while(true){
            System.out.print(PROMPT+"Apply "+preview.size()+" edits before export? [y/N] ");
            System.out.flush();
            String reply=in.readLine();
            if(reply==null || reply.isBlank() || Set.of("n","no").contains(reply.trim().toLowerCase(Locale.ROOT)))
                return original;
            if(Set.of("y","yes").contains(reply.trim().toLowerCase(Locale.ROOT)))break;
            System.out.println("Enter Y to apply or N to skip.");
        }
        String fixed=draft.serialize();
        section("Report after fixes");
        JJSMovesetReader.Grade(fixed);
        return fixed;
    }

    private static void capHits(Map<String,Object> data,String name,List<String> preview){
        for(Object block:ComboChecker.list(data,"Line")){
            Map<String,Object> hit=ComboChecker.obj(block);
            if(("HITBOX".equals(hit.get("K_NAME")) || "PROJECTILE".equals(hit.get("K_NAME")))
                    && ComboChecker.num(hit,"DAMAGE",0)>rules[2])
                change(hit,"DAMAGE",rules[2],name,preview);
        }
    }

    private static void change(Map<String,Object> hit,String key,Object value,String name,List<String> preview){
        Object old=hit.put(key,value);
        preview.add(name+" | "+key+"  "+Objects.toString(old,"missing")+" -> "+value);
    }

    static void showCombo(ComboChecker result) {
        String title = result.gap == 0 ? "FULL COMBO" : "LOW-REACTION COMBO";
        String verdict = Double.isInfinite(result.limit) ? "NO CAP" : result.over(result.best) ? "FAIL" : "PASS";
        String limit = Double.isInfinite(result.limit) ? "None" : ComboChecker.fmt(result.limit);
        String verdictColor = verdict.equals("PASS") ? PASS_COLOR
                : verdict.equals("FAIL") ? FAIL_COLOR : ACCENT;
        section(title, " | " + paint(verdictColor, verdict));
        row("Raw damage (graded)", ComboChecker.fmt(result.best));
        row("With DMG on this route", ComboChecker.fmt(result.witnessAdjusted));
        row("Grade cap", limit);
        row("Free frames allowed", result.gap);
        if (result.capped || !result.notes.isEmpty() || result.best > result.known + 1e-9) {
            System.out.println();
            System.out.println(paint(REVIEW_COLOR, "Review in game"));
            System.out.println("Search limits or unchecked effects");
            System.out.println("can change this result.");
        }
        if (!result.witness.isEmpty()) {
            System.out.println();
            System.out.println(paint(ACCENT, "Best route found"));
            // The checker supplies the timestamp, action and hit details.
            for (String step : result.witness) row("-", step);
        }
    }

    static void show(byte[] data, Path src,BufferedReader in) throws IOException {
        int ctl = 0;
        for (byte b : data) {
            int v = b & 0xFF;
            if (v < 9 || (v > 13 && v < 32)) ctl++;
        }
        boolean isText = data.length > 0 && ctl < data.length * 0.02;
        String base = src != null ? src.toString() : "moveset";

        section("Decoded moveset");
        row("Bytes", data.length);
        if (isText) {
            String s = new String(data, StandardCharsets.UTF_8);
            String t = s.trim();
            if (t.startsWith("{") || t.startsWith("[")) s = Decoder.pretty(s);
            Path out = Paths.get(base + ".decoded.txt");
            Files.writeString(out, s, StandardCharsets.UTF_8);
            
            section("Saved decoded file");
            System.out.println(out.toAbsolutePath());
            gradeAndExport(s,in,src);
        } else {
            Path out = Paths.get(base + ".decoded.bin");
            Files.write(out, data);
            System.out.println("This looks like binary data, not text. Saved to " + out.toAbsolutePath());
            System.out.println("First 256 bytes (hex):");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(256, data.length); i++) sb.append(String.format("%02X ", data[i]));
            System.out.println(sb);
        }
    }

}
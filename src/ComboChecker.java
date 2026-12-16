import java.util.*;

/** Timing search for decoded movesets. Uses the project's Json parser. */
@SuppressWarnings("unchecked")
public class ComboChecker {
    public static double COMBO_LIMIT = 30, LOW_REACTION_LIMIT = 40, FPS = 60;
    public static int LOW_REACTION_FRAMES = 3, SPECIALS_TO_RESET = 2, MAX_ACTIONS = 40;
    public static long MAX_NODES = 250_000;
    public static boolean STOP_AT_LIMIT = true;
    public static final Map<String,double[]> OVERRIDES = new HashMap<>();
    private static final int MAX_BLOCKS = 1000, MAX_THREADS = 64;

    static Map<String,Object> obj(Object o) { return (Map<String,Object>)o; }
    static List<Object> list(Map<String,Object> m,String k) {
        return (List<Object>)m.getOrDefault(k,Collections.emptyList());
    }
    static double num(Map<String,Object> m,String k,double fallback) {
        Object v=m.get(k);
        return v instanceof Number ? ((Number)v).doubleValue() : fallback;
    }
    static String ref(Map<String,Object> m,String key) {
        String v=Objects.toString(m.get(key),"");
        return v.equals("nil") ? "" : v;
    }
    static String fmt(double n) { return String.format(Locale.ROOT,"%.3f",n); }
    static long frame(double t) { return (long)Math.ceil(t*FPS-1e-9); }

    static class Move {
        String name;
        Map<String,Set<String>> inputTags=new HashMap<>();
        Map<String,Double> damageScale=new HashMap<>();
        Map<String,Object> root,branches;
        int slot=-1,id;
        boolean conditional;
        String recastTag="", recastBranch="", recastValue="";
        double[] manual;
    }
    // Each scheduled line owns its program counter and loop counters. Target lines
    // run on the same clock but do not hold the attacker's input lock.
    static class Task implements Comparable<Task> {
        Move move;
        String branch="";
        boolean target,checkEntry;
        int pc,action;
        long order;
        double time;
        Map<Integer,Integer> loops=new HashMap<>();
        public int compareTo(Task b) {
            int c=Double.compare(time,b.time);
            return c!=0 ? c : Long.compare(order,b.order);
        }
        Task copy() {
            Task t=new Task();
            t.move=move;t.branch=branch;t.target=target;t.checkEntry=checkEntry;t.pc=pc;t.action=action;
            t.order=order;t.time=time;t.loops=new HashMap<>(loops);
            return t;
        }
        Map<String,Object> data() {
            return branch.isEmpty()?move.root:obj(move.branches.get(branch));
        }
        String label() { return move.name+(branch.isEmpty()?"":"/"+branch); }
    }
    static class Tag {
        final String value;
        final double until;
        final int writer;
        Tag(String value,double until,int writer) { this.value=value;this.until=until;this.writer=writer; }
    }
    static class State {
        PriorityQueue<Task> queue=new PriorityQueue<>();
        Map<String,Tag> tags=new HashMap<>();
        Map<String,Boolean> facts=new HashMap<>();
        Map<Integer,Double> actionDamage=new HashMap<>();
        BitSet used=new BitSet();
        BitSet pressedAgain=new BitSet();
        Map<Integer,Tag> armed=new HashMap<>();
        Map<Integer,Integer> firstAction=new HashMap<>();
        List<String> path=new ArrayList<>();
        double adjusted;
        double time,damage,stun=Double.NEGATIVE_INFINITY,lastContact=Double.NEGATIVE_INFINITY;
        double downUntil=Double.NEGATIVE_INFINITY;
        int next,specials,actions,blocks;
        long seq;
        boolean ready=true,approx;
        State copy() {
            State s=new State();
            // Queued tasks are immutable until dequeued and copied by the interpreter.
            s.queue.addAll(queue);s.tags.putAll(tags);s.facts.putAll(facts);
            s.actionDamage.putAll(actionDamage);s.used=(BitSet)used.clone();s.path.addAll(path);
            s.pressedAgain.or(pressedAgain);s.firstAction.putAll(firstAction);
            s.armed.putAll(armed);
            s.time=time;s.damage=damage;s.stun=stun;s.lastContact=lastContact;
            s.downUntil=downUntil;s.next=next;s.specials=specials;s.actions=actions;s.blocks=blocks;
            s.adjusted=adjusted;
            s.seq=seq;s.ready=ready;s.approx=approx;
            return s;
        }
        void schedule(Task t) { t.order=seq++;queue.add(t); }
    }
    Map<String,Double> moveDamage=new LinkedHashMap<>();
    double witnessAdjusted;
    List<Move> moves=new ArrayList<>();
    Set<String> notes=new LinkedHashSet<>();
    Set<String> visitedBranches=new LinkedHashSet<>();
    int gap;
    double limit,best,known;
    long nodes,workLimit;
    Move first;
    boolean capped;
    List<String> witness;
    static final Set<String> COSMETIC=Set.of("VISUAL","SFX","PARTICLE","ANIM");

    void read(String text) {
        int slot=0;
        for(Object entry:(List<?>)new Json(text.trim()).parse()) {
            Map<String,Object> row=obj(entry);
            String kind=ref(row,"K_NAME");
            if(kind.equals("AWAKENING")) { notes.add("Awakening needs meter and runtime state.");continue; }
            if (!Set.of("MELEE","SPECIAL","SKILL").contains(kind)) continue;
            Move m=new Move();
            m.name=ref(row,"NAME");m.id=moves.size();
            if(kind.equals("MELEE")) { m.slot=slot++;m.name="M1 "+m.name; }
            Object data=row.get("DATA");
            m.root=obj(data instanceof String?new Json((String)data).parse():data);
            m.branches=obj(m.root.getOrDefault("Branch",Collections.emptyMap()));
            m.manual=m.slot<0?OVERRIDES.get(m.name):null;
            if(m.manual!=null) {
                if(m.manual.length!=4 || Arrays.stream(m.manual).anyMatch(x->x<0 || !Double.isFinite(x)))
                    throw new IllegalArgumentException("Bad override for "+m.name);
                List<Object> line=new ArrayList<>();
                line.add(Map.of("K_NAME","WAIT","TIME",m.manual[0]));
                line.add(Map.of("K_NAME","HITBOX","DAMAGE",m.manual[1],"STUN",m.manual[2]));
                line.add(Map.of("K_NAME","WAIT","TIME",m.manual[3]));
                m.root=Map.of("Line",line);
            }
            Object props=m.root.get("Prop");
            double rootScale=PlayerStats.scale(m.root,1);
            m.damageScale.put("",rootScale);
            for(String branch:m.branches.keySet())
                m.damageScale.put(branch,PlayerStats.scale(obj(m.branches.get(branch)),rootScale));
            for(Object item:list(m.root,"Line")) {
                Map<String,Object> b=obj(item);
                if("TAG".equals(ref(b,"K_NAME")) && Boolean.TRUE.equals(b.get("CHECK"))
                        && num(b,"LAST HIT",-1)<0 && m.branches.containsKey(ref(b,"BRANCH")))
                    m.inputTags.computeIfAbsent(ref(b,"TAG"),k->new HashSet<>())
                        .add(Objects.toString(b.getOrDefault("VALUE","1")));
            }
            if(m.slot<0 && props instanceof Map) {
                String variant=ref(obj(props),"VAR");
                for(Object item:list(m.root,"Line")) {
                    Map<String,Object> block=obj(item);
                    if(!variant.isEmpty() && "TAG".equals(ref(block,"K_NAME"))
                            && Boolean.TRUE.equals(block.get("CHECK")) && variant.equals(ref(block,"TAG"))
                            && num(block,"LAST HIT",-1)<0 && m.branches.containsKey(ref(block,"BRANCH"))) {
                        m.recastTag=variant;m.recastBranch=ref(block,"BRANCH");
                        m.recastValue=Objects.toString(block.getOrDefault("VALUE","1"));
                        break;
                    }
                }
            }
            if(props instanceof Map && Boolean.TRUE.equals(obj(props).get("USE")) && list(m.root,"Req").stream()
                    .anyMatch(r->"DUR".equals(ref(obj(r),"K_NAME")))) {
                notes.add(m.name+" has USE and DUR. Treated as a passive. Check starting state.");continue;
            }
            if(props instanceof Map && !obj(props).isEmpty()) {
                m.conditional=true;notes.add(m.name+" uses unchecked properties "+obj(props).keySet()+". Damage uses raw block values.");
            }
            if(m.slot>=0 || !list(m.root,"Line").isEmpty()) moves.add(m);
        }
    }
    public static void main(String[] args) throws Exception {
        Display.main(args);
    }
    public static void Check(String text) {
        ComboChecker c=new ComboChecker();c.read(text);
        for(Move m:c.moves) System.out.println(m.name+" | "+m.branches.size()+" branches");
        System.out.println("One use per skill. A timed VAR tag can unlock a second press.");
        System.out.println("A second press can replace the active user line. Target branches keep running.");
        double gradeLimit=Display.rules==null?Double.POSITIVE_INFINITY:Display.rules[0];
        c.run(0,Display.grade.isEmpty()?COMBO_LIMIT:gradeLimit);
        c.run(LOW_REACTION_FRAMES,Display.grade.isEmpty()?LOW_REACTION_LIMIT:gradeLimit);
        if(Display.rules!=null){
            for(Map.Entry<String,Double> entry:c.moveDamage.entrySet()){
                double damage=entry.getValue();
                System.out.println(entry.getKey()+" | raw move damage found "+fmt(damage)+" | "+
                    (damage>Display.rules[2]+1e-9?"OVER maximum output guide":damage>Display.rules[1]+1e-9?"OVER regular guide. Check maximum output status.":"Within move guide so far"));
            }
            System.out.println("Check kit extender count manually. Grade guide: "+Display.rules[3]);
        }
        for(String n:c.notes) System.out.println("CHECK "+n);
    }
    void run(int frames,double threshold) {
        gap=frames;limit=threshold;best=known=0;nodes=0;capped=false;witness=List.of();
        visitedBranches.clear();witnessAdjusted=0;
        List<Move> starters=new ArrayList<>();
        for(Move m:moves) if(m.slot<=0) starters.add(m);
        for(int i=0;i<starters.size();i++) {
            first=starters.get(i);
            workLimit=nodes+(MAX_NODES-nodes)/(starters.size()-i);
            if(!open()) { if(nodes>=workLimit)capped=true;break; }
            walk(new State());
        }
        Display.showCombo(this);
    }
    void uncertain(State s,String msg) { s.approx=true;notes.add(msg); }
    boolean over(double damage){return Display.grade.isEmpty()?damage+1e-9>=limit:damage>limit+1e-9;}
    boolean open() { return nodes<workLimit && !(STOP_AT_LIMIT && over(known)); }
    boolean record(State s,double amount,double stun,Task task) {
        long free=s.damage==0?0:Math.max(0,frame(s.time)-frame(s.stun));
        if(free>gap) return false;
        String label=task.label();
        moveDamage.merge(task.move.name,s.actionDamage.merge(task.action,amount,Double::sum),Math::max);
        s.damage+=amount;s.stun=Math.max(s.stun,s.time+stun);
        s.adjusted+=amount*task.move.damageScale.getOrDefault(task.branch,1.0);
        s.path.add(fmt(s.time)+" "+label+" +"+fmt(amount)+" | gap "+free);
        if(s.damage>best+1e-9) { best=s.damage;witnessAdjusted=s.adjusted;witness=new ArrayList<>(s.path); }
        if(!s.approx) known=Math.max(known,s.damage);
        return true;
    }
    void tryRecast(State s,Move m) {
        if(m.recastTag.isEmpty() || s.pressedAgain.get(m.id))return;
        Tag tag=s.tags.get("user/"+m.recastTag);
        if(tag==null || tag!=s.armed.get(m.id) || tag.until<=s.time+1e-9 || !tag.value.equals(m.recastValue))return;
        State again=s.copy();
        Task follow=new Task();follow.move=m;follow.time=s.time;follow.action=s.firstAction.get(m.id);
        Map<String,Object> branch=obj(m.branches.get(m.recastBranch));
        if(requirements(again,follow,branch)==0)return;
        assume(again,follow,branch,true);
        follow.branch=m.recastBranch;again.ready=false;again.pressedAgain.set(m.id);
        again.path.add(fmt(s.time)+" press again "+follow.label());
        again.schedule(follow);walk(again);
    }
    void walk(State s) {
        // Iterate deterministic instructions. Recurse only when an actual choice forks.
        while(open()) {
            if(++nodes>=workLimit) { capped=true;return; }
            Task pending=s.queue.peek();
            if(s.ready && (pending==null || pending.time>s.time+1e-9)) {
                if(s.actions<MAX_ACTIONS && (s.damage==0 || frame(s.time)-frame(s.stun)<=gap)) {
                    for(Move m:moves) {
                        if(!open()) break;
                        if(s.actions==0 && m!=first)continue;
                        if(m.slot<0 && s.used.get(m.id)) { tryRecast(s,m);continue; }
                        if(m.slot>=0 && m.slot!=s.next)continue;
                        State a=s.copy();
                        Task t=new Task();t.move=m;t.time=a.time;t.action=++a.actions;
                        a.path.add(fmt(a.time)+" use "+m.name);
                        a.blocks=0;a.ready=false;
                        a.approx|=m.conditional;
                        if(m.slot>=0) { a.next++;a.specials=0; }
                        else { a.used.set(m.id);a.firstAction.put(m.id,t.action);if(++a.specials>=SPECIALS_TO_RESET)a.next=0; }
                        if(requirements(a,t,m.root)!=0) { assume(a,t,m.root,true);a.schedule(t);walk(a); }
                    }
                } else if(s.actions>=MAX_ACTIONS) capped=true;
                if(s.downUntil>s.time+1e-9 && (pending==null || pending.time>s.downUntil)) {
                    State wake=s.copy();wake.time=s.downUntil;walk(wake);
                }
                // Also allow a pending target event to land before the next input.
                if(pending==null)return;
            }
            Task t=s.queue.remove().copy();s.time=t.time;
            if(t.checkEntry) {
                t.checkEntry=false;
                int condition=requirements(s,t,t.data());
                if(condition==0)continue;
                if(condition<0) {
                    State skipped=s.copy();assume(skipped,t,t.data(),false);walk(skipped);
                    assume(s,t,t.data(),true);
                }
                visitedBranches.add(t.label());
            }
            List<Object> line=list(t.data(),"Line");
            if(t.pc>=line.size()) { if(!t.target)s.ready=true;continue; }
            if(++s.blocks>MAX_BLOCKS || s.queue.size()>=MAX_THREADS) { capped=true;return; }
            Map<String,Object> b=obj(line.get(t.pc++));
            String k=ref(b,"K_NAME");
            if(COSMETIC.contains(k)) { s.schedule(t);continue; }
            double dt=num(b,"TIME",0);
            switch(k) {
                case "WAIT":
                    // At a wait, all same-line tag writes before it are visible.
                    // A second skill may take over while its tagged variant is available.
                    if(dt>0 && !t.target && t.move.slot<0 && s.actions<MAX_ACTIONS) {
                        for(Move next:moves) {
                            if(next.slot>=0 || s.used.get(next.id))continue;
                            boolean unlocked=false;
                            for(String input:next.inputTags.keySet()) {
                                Tag tag=s.tags.get("user/"+input);
                                if(tag!=null && tag.until>s.time+1e-9 && tag.writer==t.action
                                        && next.inputTags.get(input).contains(tag.value))
                                    unlocked=true;
                            }
                            if(!unlocked)continue;
                            State linked=s.copy();Task second=new Task();
                            second.action=++linked.actions;second.move=next;second.time=s.time;
                            if(requirements(linked,second,next.root)==0)continue;
                            assume(linked,second,next.root,true);
                            linked.used.set(next.id);linked.firstAction.put(next.id,second.action);
                            if(++linked.specials>=SPECIALS_TO_RESET)linked.next=0;
                            linked.path.add(fmt(s.time)+" link "+t.move.name+" -> "+next.name);
                            uncertain(linked,"Linked input assumes the second skill can interrupt during the tag window.");
                            linked.schedule(second);walk(linked);
                        }
                    }
                    t.time+=Math.max(0,dt);break;
                case "LOOP": {
                    int back=(int)num(b,"LOOP BACK",0),count=(int)num(b,"LOOP AMOUNT",-1),at=t.pc-1;
                    if(back<=0 || back>at || count<0 || Boolean.TRUE.equals(b.get("HOLD"))) {
                        uncertain(s,t.label()+" has an unknown loop.");return;
                    }
                    uncertain(s,t.label()+" loop assumes LOOP AMOUNT extra repeats.");
                    int done=t.loops.getOrDefault(at,0);
                    if(done<count) { t.loops.put(at,done+1);t.pc=at-back; } else t.loops.remove(at);
                    break;
                }
                case "BRANCH": if(jump(s,t,ref(b,"BRANCH")))continue;break;
                case "TAG": {
                    double window=num(b,"LAST HIT",-1);
                    if(window>=0 && s.time-s.lastContact>window+1e-9)break;
                    boolean target=t.target || window>=0;
                    String key=(target?"target/":"user/")+ref(b,"TAG");
                    String value=Objects.toString(b.getOrDefault("VALUE","1"));
                    Tag tag=s.tags.get(key);
                    if(Boolean.TRUE.equals(b.get("CHECK"))) {
                        if(tag!=null && tag.until>s.time+1e-9 && tag.value.equals(value)
                            && jump(s,t,ref(b,"BRANCH")))continue;
                    } else if(Boolean.FALSE.equals(b.get("ADD/REMOVE"))) s.tags.remove(key);
                    else {
                        s.tags.put(key,new Tag(value,b.containsKey("TIME")?s.time+dt:Double.POSITIVE_INFINITY,t.action));
                        if(!target && !t.target && !t.move.recastTag.isEmpty() && ref(b,"TAG").equals(t.move.recastTag)) {
                            s.armed.put(t.move.id,s.tags.get(key));
                            tryRecast(s,t.move);
                        }
                    }
                    break;
                }
                case "HITBOX": case "PROJECTILE": {
                    if(s.time+1e-9<s.downUntil && !Boolean.TRUE.equals(b.get("HIT RAGDOLL"))) {
                        s.path.add(fmt(s.time)+" miss "+t.label()+" | target down");
                        break;
                    }
                    if(k.equals("PROJECTILE")) uncertain(s,t.label()+" projectile assumes one contact at launch.");
                    if(t.target) uncertain(s,t.label()+" assumes target-side damage hits the opponent.");
                    s.lastContact=s.time;
                    double damage=num(b,"DAMAGE",0),stun=Math.max(0,num(b,"STUN",0));
                    if(damage>0 && !record(s,damage,stun,t))return;
                    if(damage==0 && stun>0 && s.damage>0 && frame(s.time)-frame(s.stun)<=gap)
                        s.stun=Math.max(s.stun,s.time+stun);
                    String target=ref(b,"BRANCH TARGET");
                    if(!target.isEmpty()) {
                        Task callback=t.copy();callback.target=true;
                        enter(s,callback,target,false);
                    }
                    if(!ref(b,"BRANCH FINISHER").isEmpty()) uncertain(s,t.label()+" finisher unchecked.");
                    if(jump(s,t,ref(b,"BRANCH")))continue;
                    break;
                }
                case "HPGIB":
                    uncertain(s,t.label()+" changes HP. Effective loss needs target health and kill rules. Excluded from damage.");
                    break;
                case "VELO": {
                    double window=num(b,"LAST HIT",-1);
                    boolean onOpponent=t.target || (window>=0 && s.time-s.lastContact<=window+1e-9);
                    double down=num(b,"RAGDOLL",0);
                    if(onOpponent && down>0) {
                        s.downUntil=Math.max(s.downUntil,s.time+down);
                        if(s.damage==0 || frame(s.time)-frame(s.stun)<=gap)
                            s.stun=Math.max(s.stun,s.downUntil);
                        s.path.add(fmt(s.time)+" target down until "+fmt(s.downUntil));
                    }
                    uncertain(s,t.label()+" movement and spacing unchecked.");
                    break;
                }
                case "SETMELEE": {
                    int combo=(int)num(b,"COMBO",-1);
                    if(t.target || num(b,"LAST HIT",-1)>=0) {
                        uncertain(s,t.label()+" SETMELEE on target. Target combo order unchecked.");
                        break;
                    }
                    if(combo>=1) {
                        s.next=combo-1;s.specials=0;
                        s.path.add(fmt(s.time)+" next M1 "+combo);
                    }
                    if(combo<1 || num(b,"OFFSET",0)!=0)
                        uncertain(s,t.label()+" SETMELEE assumes positive COMBO is the next M1. OFFSET and nonpositive values unchecked.");
                    break;
                }
                case "STATE":
                    if(Set.of("NoJump","NoSprint").contains(ref(b,"STATE")))break;
                    // State/physics timing needs the runtime.
                default: uncertain(s,t.label()+" "+k+" effects unchecked.");
            }
            s.schedule(t);
        }
    }
    // 1 = true, 0 = false, -1 = needs an in-game condition.
    int requirements(State s,Task t,Map<String,Object> data) {
        int result=1;
        for(Object raw:list(data,"Req")) {
            Map<String,Object> req=obj(raw);
            String kind=ref(req,"K_NAME");
            String key=t.action+"/"+t.target+"/"+fmt(s.time)+"/"+kind+"/"+req.get("AMOUNT");
            Boolean fact=s.facts.get(key);
            if(fact==null) {
                uncertain(s,t.move.name+" requires "+req+". Checked as a possible condition.");
                result=-1;
            } else if(fact==Boolean.TRUE.equals(req.get("FLIP")))return 0;
        }
        return result;
    }
    void assume(State s,Task t,Map<String,Object> data,boolean passes) {
        // For a failed conjunction only a single predicate has an unambiguous inverse.
        List<Object> reqs=list(data,"Req");
        if(!passes && reqs.size()!=1)return;
        for(Object raw:reqs) {
            Map<String,Object> req=obj(raw);
            String key=t.action+"/"+t.target+"/"+fmt(s.time)+"/"+ref(req,"K_NAME")+"/"+req.get("AMOUNT");
            s.facts.put(key,passes!=Boolean.TRUE.equals(req.get("FLIP")));
        }
    }
    boolean jump(State s,Task t,String name) { return enter(s,t,name,true); }
    boolean enter(State s,Task t,String name,boolean replace) {
        if(name.isEmpty())return false;
        if(!t.move.branches.containsKey(name)) { uncertain(s,t.move.name+" missing branch "+name);return false; }
        Map<String,Object> data=obj(t.move.branches.get(name));
        if(!replace) {
            t.branch=name;t.pc=0;t.loops.clear();t.checkEntry=true;s.schedule(t);return true;
        }
        int req=requirements(s,t,data);
        if(req==0)return false;
        if(req<0 && replace) {
            State skip=s.copy();assume(skip,t,data,false);skip.schedule(t.copy());walk(skip);
        }
        assume(s,t,data,true);visitedBranches.add(t.move.name+"/"+name);
        s.path.add(fmt(s.time)+" branch "+t.move.name+"/"+name);
        t.branch=name;t.pc=0;t.loops.clear();s.schedule(t);return true;
    }
}

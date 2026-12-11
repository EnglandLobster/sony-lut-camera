package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** White balance shift (A-B / G-M fine-tune) for the session's white
 * balance preset. Pure: no Android types, host-testable.
 *
 * Sony's keys are {@code light-balance-for-white-balance} (A-B) and
 * {@code color-compensation-for-white-balance} (G-M), each with min/max keys
 * (A6300 and RX100M5 libcamera, -7..7 on the A6300 parameter dump);
 * {@code CameraEx.ParametersModifier.set/getLightBalanceForWhiteBalance} and
 * {@code ...ColorCompensationForWhiteBalance} only set and read those keys.
 * Signs follow Sony's own adjustment screen (WhiteBalanceAdjustmentMenuLayout
 * in vendor/sony-picture-effect-plus): light balance &gt; 0 is A (amber),
 * &lt; 0 is B (blue), right key +1; colour compensation &lt; 0 is G (green),
 * &gt; 0 is M (magenta), up key -1. The separate white-balance-shift-lb/cc/
 * mode keys (±32) are a different feature and are never written.
 *
 * Sony's PMCA framework (WhiteBalanceController) keeps a shift per preset in
 * the app's own preferences and writes it with every preset change: through
 * the parameters the camera holds one current pair. Whether the body also
 * keeps one pair per preset is not known, so this class records the pair of
 * every preset it sees, restores each preset it changed and restores the
 * preset that stays selected last. That leaves the native setting correct
 * under either model.
 *
 * The session's own shift is per preset as well ({@link Memory}): a preset
 * the app has a value for gets it; the preset the camera had when the session
 * opened otherwise keeps the camera's own pair; any other preset starts at
 * 0,0 as in Sony's PMCA apps. Every write is verified by readback. */
final class WhiteBalanceShift {
    interface Driver extends ParameterDriver {
        /** Writes both shift keys, and the preset in the same write when not null. */
        void setWhiteBalanceShift(String preset,int ab,int gm) throws Exception;
    }
    interface Log { void log(String name,String detail); }

    static final String WB="whitebalance",LB="light-balance-for-white-balance",CC="color-compensation-for-white-balance";

    /** A-B (light balance) and G-M (colour compensation) steps. */
    static final class Value {
        static final Value ZERO=new Value(0,0);
        /** &gt;0 A (amber), &lt;0 B (blue). */
        final int ab;
        /** &gt;0 M (magenta), &lt;0 G (green). */
        final int gm;
        Value(int ab,int gm){this.ab=ab;this.gm=gm;}
        boolean zero(){return ab==0&&gm==0;}
        String encode(){return ab+"/"+gm;}
        static Value decode(String text){
            if(text==null||!text.matches("-?[0-9]{1,2}/-?[0-9]{1,2}"))return null;
            String[] v=text.split("/");
            return new Value(Integer.parseInt(v[0]),Integer.parseInt(v[1]));
        }
        /** Sony's letters: "A2 G1", "B1 M2", "A3"; empty for 0,0. */
        String label(){
            StringBuilder s=new StringBuilder();
            if(ab!=0)s.append(ab>0?'A':'B').append(Math.abs(ab));
            if(gm!=0){if(s.length()>0)s.append(' ');s.append(gm>0?'M':'G').append(Math.abs(gm));}
            return s.toString();
        }
        /** Sony's grid readout: "A-B: A2  G-M: G1", zero as "A-B: 0". */
        String readout(){
            return "A-B: "+(ab>0?"A":ab<0?"B":"")+Math.abs(ab)+"  G-M: "+(gm>0?"M":gm<0?"G":"")+Math.abs(gm);
        }
        @Override public boolean equals(Object o){return o instanceof Value&&((Value)o).ab==ab&&((Value)o).gm==gm;}
        @Override public int hashCode(){return ab*31+gm;}
        @Override public String toString(){return encode();}
    }

    /** The app's shift per preset, kept across sessions. */
    static final class Memory {
        final Map<String,Value> presets=new LinkedHashMap<String,Value>();
        String encode(){
            StringBuilder s=new StringBuilder();
            for(Map.Entry<String,Value> e:presets.entrySet())s.append(e.getKey()).append('=').append(e.getValue().encode()).append(';');
            return s.toString();
        }
        /** Malformed entries are dropped, never fatal. */
        static Memory decode(String text){
            Memory m=new Memory();if(text==null)return m;
            for(String item:text.split(";")){
                int at=item.indexOf('=');if(at<=0)continue;
                String preset=item.substring(0,at);Value v=Value.decode(item.substring(at+1));
                if(preset.matches("[a-z0-9-]{1,40}")&&v!=null)m.presets.put(preset,v);
            }
            return m;
        }
    }

    private final Driver driver;
    private final Log log;
    private boolean available,ready;
    private int abMin,abMax,gmMin,gmMax;
    private String openingPreset,preset;
    private Value value=Value.ZERO;
    /** First pair seen per preset (after adoption), what the app last wrote,
     * and the session's wanted pair. */
    private final Map<String,Value> natives=new LinkedHashMap<String,Value>(),left=new LinkedHashMap<String,Value>();
    private Map<String,Value> wanted=new LinkedHashMap<String,Value>();
    private final Set<String> touched=new LinkedHashSet<String>(),adopted=new LinkedHashSet<String>();
    private NativeSettings.Pending pending;
    private Map<String,String> closedOriginal;

    WhiteBalanceShift(Driver driver,Log log){this.driver=driver;this.log=log;}

    private void log(String name,String detail){if(log!=null)log.log(name,detail);}
    private static int number(String v)throws IOException{
        try{return Integer.parseInt(v.trim());}catch(RuntimeException e){throw new IOException("bad shift value "+v);}
    }
    private static Value value(Map<String,String> p)throws IOException{
        String ab=p.get(LB),gm=p.get(CC);
        if(ab==null||gm==null)throw new IOException("white balance shift unreadable");
        return new Value(number(ab),number(gm));
    }

    // ---- lifecycle ----------------------------------------------------------------
    /** @param before parameters read before the session wrote anything: the
     * preset the camera had and its pair
     * @param pending native pairs an earlier session did not restore, or null
     * @return false when this camera offers no shift; nothing is written then */
    boolean open(Map<String,String> before,Memory remembered,NativeSettings.Pending pending){
        if(ready)throw new IllegalStateException("white balance shift already open");
        try{
            abMin=number(String.valueOf(before.get("min-"+LB)));abMax=number(String.valueOf(before.get("max-"+LB)));
            gmMin=number(String.valueOf(before.get("min-"+CC)));gmMax=number(String.valueOf(before.get("max-"+CC)));
            if(abMin>0||abMax<0||gmMin>0||gmMax<0||abMin==abMax&&gmMin==gmMax)throw new IOException("empty shift range");
            if(before.get(WB)==null)throw new IOException("no white balance preset");
            Value v=value(before);
            this.pending=pending;
            openingPreset=preset=before.get(WB);
            value=v;
            record(preset,v);
        }catch(IOException e){
            available=false;log("wb_shift_unavailable",e.getMessage());return false;
        }
        if(remembered!=null)wanted.putAll(remembered.presets);
        available=ready=true;
        log("wb_shift_open","preset="+preset+" value="+value+" ab="+abMin+".."+abMax+" gm="+gmMin+".."+gmMax+" remembered="+wanted.size());
        return true;
    }
    /** First sight of a preset's pair: the native pair, unless an earlier
     * session left this very pair there. */
    private void record(String p,Value seen){
        if(natives.containsKey(p))return;
        Value native_=seen;
        if(pending!=null){
            Value l=Value.decode(pending.left.get(p)),o=Value.decode(pending.original.get(p));
            if(l!=null&&o!=null&&l.equals(seen)&&!o.equals(seen)){
                native_=o;adopted.add(p);left.put(p,seen);
                log("wb_shift_native_recovered","preset="+p+" "+seen+"->"+o);
            }
        }
        natives.put(p,native_);
        log("wb_shift_native_seen","preset="+p+" value="+native_+(p.equals(openingPreset)?" opening":""));
    }
    /** The session's pair for a preset; see the class comment. */
    private Value want(String p){
        Value v=wanted.get(p);
        if(v!=null)return clamp(v);
        if(p.equals(openingPreset)&&natives.containsKey(p))return natives.get(p);
        return Value.ZERO;
    }
    private Value clamp(Value v){
        int ab=Math.max(abMin,Math.min(abMax,v.ab)),gm=Math.max(gmMin,Math.min(gmMax,v.gm));
        return ab==v.ab&&gm==v.gm?v:new Value(ab,gm);
    }

    /** After the preset or the exposure mode may have changed: record a new
     * preset's pair and put the session's pair for it in place. Sony may also
     * reset the shift with the mode (its framework rewrites the AWB shift on
     * every mode change). */
    void follow()throws Exception{
        if(!ready)return;
        Value target=readCurrent();
        if(!target.equals(value))write(target);
    }
    /** Snapshot the active pair before a combined Kelvin/shift write. */
    Value readCurrent()throws Exception{
        Map<String,String> p=driver.read();
        String now=p.get(WB);
        if(now==null)throw new IOException("white balance preset unreadable");
        value=value(p);
        preset=now;
        record(now,value);
        return want(now);
    }
    private void write(Value target)throws Exception{
        String p=preset;
        try{driver.setWhiteBalanceShift(null,target.ab,target.gm);}
        finally{touched.add(p);}
        Map<String,String> after=driver.read();
        Value actual=value(after);
        value=actual;preset=after.get(WB);
        left.put(p,actual);
        if(!p.equals(preset))throw new IOException("white balance preset changed to "+preset+" while shifting "+p);
        if(!actual.equals(target))throw new IOException("white balance shift readback "+actual+" expected "+target);
    }

    /** The user's pair for the current preset, clamped to the camera's range. */
    void set(Value target)throws Exception{
        requireReady();
        Value v=clamp(target);
        wanted.put(preset,v);
        if(!v.equals(value))write(v);
    }
    /** A combined color-temp transaction already wrote and verified the
     * pair. Track its actual state even if the body only partially applied it. */
    void kelvinShiftApplied(Map<String,String> after,Value target)throws IOException{
        String slot=WhiteBalanceKelvin.MODE;
        touched.add(slot);
        if(!slot.equals(after.get(WB)))return;
        value=value(after);
        left.put(slot,value);
        if(target!=null)wanted.put(slot,target);
    }
    /** The wanted pairs, so a cancelled list can return to them. */
    Map<String,Value> snapshot(){return new LinkedHashMap<String,Value>(wanted);}
    /** Takes back wanted pairs; {@link #follow} puts the current one in place. */
    void restore(Map<String,Value> snapshot){if(snapshot!=null)wanted=new LinkedHashMap<String,Value>(snapshot);}
    private void requireReady(){if(!ready)throw new IllegalStateException("white balance shift not ready");}

    // ---- readouts -----------------------------------------------------------------
    boolean available(){return available&&ready;}
    String preset(){return preset;}
    /** The camera's verified pair for the current preset. */
    Value value(){return value;}
    /** The pair a preset has (current) or will get when selected. */
    Value valueFor(String p){return p!=null&&p.equals(preset)?value:want(p);}
    int abMin(){return abMin;}int abMax(){return abMax;}int gmMin(){return gmMin;}int gmMax(){return gmMax;}
    Memory memory(){Memory m=new Memory();m.presets.putAll(wanted);return m;}
    String state(){return "preset="+preset+" value="+value+" touched="+touched+" natives="+natives;}

    /** Native pairs per preset, as {@link NativeSettings} tokens; also after
     * close. A preset this session never saw keeps an earlier record. */
    Map<String,String> original(){
        if(closedOriginal!=null)return new LinkedHashMap<String,String>(closedOriginal);
        if(!available)return null;
        Map<String,String> out=new LinkedHashMap<String,String>();
        if(pending!=null)for(Map.Entry<String,String> e:pending.original.entrySet())
            if(!natives.containsKey(e.getKey())&&Value.decode(e.getValue())!=null)out.put(e.getKey(),e.getValue());
        for(Map.Entry<String,Value> e:natives.entrySet())out.put(e.getKey(),e.getValue().encode());
        return out;
    }
    /** What the session leaves per preset, in the keys of {@link #original}. */
    Map<String,String> left(){
        Map<String,String> o=original();if(o==null)return null;
        Map<String,String> out=new LinkedHashMap<String,String>();
        for(String p:o.keySet()){
            Value l=left.get(p);
            if(l!=null)out.put(p,l.encode());
            else if(natives.containsKey(p))out.put(p,natives.get(p).encode());
            else if(pending!=null&&pending.left.get(p)!=null)out.put(p,pending.left.get(p));
            else out.put(p,o.get(p));
        }
        return out;
    }

    // ---- restore ------------------------------------------------------------------
    /** Restores every preset this session (or an unfinished earlier one)
     * changed, then the preset left selected, so a body with one shared pair
     * ends on the right one too. Run after the exposure restore has put the
     * native preset back.
     * @throws IOException naming each preset whose readback differs */
    void close()throws Exception{close(false);}
    void close(boolean restoreSelected)throws Exception{
        if(!ready){return;}
        ready=false;
        boolean pendingChanges=false;
        if(pending!=null)for(String key:pending.original.keySet())
            pendingChanges|=NativeSettings.leftChanged(pending,key);
        if(!restoreSelected&&touched.isEmpty()&&adopted.isEmpty()&&!pendingChanges)return;
        List<String> failed=new ArrayList<String>();
        Map<String,String> p=driver.read();
        String last=p.get(WB);Value lastSeen=value(p);
        if(last!=null)record(last,lastSeen);
        List<String> order=new ArrayList<String>();
        for(String s:natives.keySet())if((touched.contains(s)||adopted.contains(s))&&!s.equals(last))order.add(s);
        List<String> unseen=new ArrayList<String>();
        if(pending!=null)for(String s:pending.original.keySet())
            if(!natives.containsKey(s)&&!s.equals(last)&&NativeSettings.leftChanged(pending,s))unseen.add(s);
        StringBuilder trace=new StringBuilder();
        for(String s:order){
            Value target=natives.get(s);
            try{
                driver.setWhiteBalanceShift(s,target.ab,target.gm);
                Map<String,String> after=driver.read();
                if(!s.equals(after.get(WB))||!target.equals(value(after)))failed.add(s);else left.put(s,target);
                trace.append(s).append('=').append(target).append(' ');
            }catch(Exception e){failed.add(s);log("wb_shift_restore_error",s+" "+e);}
        }
        for(String s:unseen){
            Value o=Value.decode(pending.original.get(s)),l=Value.decode(pending.left.get(s));
            try{
                Map<String,String> sw=new LinkedHashMap<String,String>();sw.put(WB,s);driver.write(sw);
                Map<String,String> now=driver.read();
                if(!s.equals(now.get(WB))){failed.add(s);continue;}
                Value seen=value(now);
                if(seen.equals(l)&&!seen.equals(o)){
                    driver.setWhiteBalanceShift(s,o.ab,o.gm);
                    natives.put(s,o);
                    Value after=value(driver.read());left.put(s,after);
                    if(!o.equals(after))failed.add(s);
                    trace.append(s).append('=').append(o).append(" (earlier) ");
                }else natives.put(s,seen); // changed on the native camera since: kept
            }catch(Exception e){failed.add(s);log("wb_shift_restore_error",s+" "+e);}
        }
        // The preset left selected last, also when only others were restored:
        // on a body with one shared pair this is the pair that remains.
        if(last!=null&&(!order.isEmpty()||!unseen.isEmpty()||!lastSeen.equals(natives.get(last)))
                &&(restoreSelected||!order.isEmpty()||!unseen.isEmpty()||touched.contains(last)||adopted.contains(last))){
            Value target=natives.get(last);
            try{
                driver.setWhiteBalanceShift(last,target.ab,target.gm);
                Map<String,String> after=driver.read();
                if(!last.equals(after.get(WB))||!target.equals(value(after)))failed.add(last);else left.put(last,target);
                trace.append(last).append('=').append(target).append(" (selected)");
            }catch(Exception e){failed.add(last);log("wb_shift_restore_error",last+" "+e);}
        }
        Map<String,String> o=new LinkedHashMap<String,String>();
        if(pending!=null)for(Map.Entry<String,String> e:pending.original.entrySet())if(Value.decode(e.getValue())!=null)o.put(e.getKey(),e.getValue());
        for(Map.Entry<String,Value> e:natives.entrySet())o.put(e.getKey(),e.getValue().encode());
        closedOriginal=o;
        log("wb_shift_close","restored="+trace.toString().trim()+" failed="+failed);
        if(!failed.isEmpty())throw new IOException("white balance shift restore differs: "+failed);
    }
}

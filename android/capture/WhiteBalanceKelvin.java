package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Session state for Sony's color-temp slot. Camera I/O runs only when the
 * controller flushes a preview or restores the native settings. */
final class WhiteBalanceKelvin {
    static final String MODE="color-temp";
    static final String KEY="color-temperture-white-balance";
    static final String MIN="min-"+KEY,MAX="max-"+KEY,STEP="step-"+KEY;

    interface Driver extends ParameterDriver {
        Map<String,String> readKelvin()throws Exception;
        Map<String,String> setWhiteBalanceKelvin(int kelvin,Map<String,String> desired)throws Exception;
    }
    interface Store {
        boolean save(Map<String,String> original,Map<String,String> left,Map<String,String> requested);
        boolean remember(int kelvin);
    }

    static final class Range {
        final int min,max,step;
        final String minLabel,maxLabel;
        Range(int min,int max,int step){
            this.min=min;this.max=max;this.step=step;
            minLabel=min+"K";maxLabel=max+"K";
        }
        boolean contains(int value){return value>=min&&value<=max;}
        int move(int value,int steps){
            long index=(Math.max(0L,(long)value-min)+step/2L)/step+steps;
            return min+(int)(Math.max(0,Math.min((max-min)/step,index))*step);
        }
        public String toString(){return min+".."+max+"/"+step;}
    }

    static boolean advertised(Map<String,String> p){
        String values=p.get("whitebalance-values");
        if(values!=null)for(String value:values.split(","))if(MODE.equals(value.trim()))return true;
        return false;
    }
    static Range probe(Map<String,String> p){
        if(!advertised(p))return null;
        int min=number(p.get(MIN)),max=number(p.get(MAX)),step=number(p.get(STEP));
        if(min<=0||max<=min)return null;
        return new Range(min,max,step>0&&step<=max-min?step:100);
    }
    static int number(String value){
        try{return value==null?0:Integer.parseInt(value.trim());}
        catch(NumberFormatException e){return 0;}
    }
    static Map<String,String> token(int value){return Collections.singletonMap(KEY,Integer.toString(value));}

    private final Driver driver;
    private final WhiteBalanceShift.Log log;
    private final Store store;
    private final NativeSettings.Pending pending;
    private final int requested;
    final Range range;
    private int original,actual,wanted,committed;
    private boolean dirty;

    WhiteBalanceKelvin(Driver driver,WhiteBalanceShift.Log log,Store store,Map<String,String> before,
                       int remembered,NativeSettings.Pending pending,Map<String,String> requested){
        this.driver=driver;this.log=log;this.store=store;this.pending=pending;
        this.requested=number(requested.get(KEY));
        range=probe(before);
        committed=range!=null&&remembered>0?range.move(remembered,0):0;
        wanted=committed;
        if(range!=null)observe(before);
        log("camera_open","wb_kelvin="+state());
    }
    boolean available(){return range!=null;}
    int value(){return wanted>0?wanted:original;}
    int actual(){return actual;}
    int readout(){return available()&&range.contains(actual)?actual:0;}
    boolean changedNative(){return dirty;}
    void confirm()throws IOException{
        if(value()>0&&value()!=committed){
            if(!store.remember(value()))throw new IOException(I18n.t("无法记住色温"));
            committed=value();
        }
    }
    String state(){return range==null?"unavailable":range+" native="+original+" actual="+actual+" wanted="+value();}

    private void log(String event,String detail){if(log!=null)log.log(event,detail);}
    private void observe(Map<String,String> now){
        String preset=now.get(WhiteBalanceShift.WB);
        // A custom preset's measured temperature does not describe the Kelvin slot.
        actual=preset!=null&&preset.startsWith("custom")?0:number(now.get(KEY));
        if(original>0||!range.contains(actual))return;
        original=actual;
        if(pending!=null){
            int nativeValue=number(pending.original.get(KEY)),left=number(pending.left.get(KEY));
            if(range.contains(nativeValue)&&nativeValue!=actual&&(actual==left||actual==requested)){
                original=nativeValue;
                dirty=true;
                log("wb_kelvin_native_recovered",actual+"->"+original);
            }
        }
    }
    /** If the slot is unreadable outside color-temp, visit its readback
     * before a shift write can affect it. */
    void captureNative(String preset)throws Exception{
        if(available()&&original<=0&&MODE.equals(preset))observe(driver.readKelvin());
    }

    /** Follow a preset or exposure-mode change. Firmware may reset the slot. */
    void follow(String preset)throws Exception{
        if(!available()||!MODE.equals(preset))return;
        Map<String,String> before=driver.readKelvin();
        observe(before);
        if(original>0&&range.contains(actual)&&actual!=value())write(value(),before,null,null,"follow");
    }
    void set(int target)throws Exception{set(target,null,null);}
    void set(int target,WhiteBalanceShift shift,WhiteBalanceShift.Value pair)throws Exception{
        Map<String,String> before=driver.readKelvin();
        observe(before);
        if(original<=0)throw new IOException(I18n.t("无法读取相机原生色温"));
        if(!MODE.equals(before.get(WhiteBalanceShift.WB)))throw new IOException(I18n.t("相机未进入色温模式"));
        int kelvin=range.contains(target)?target:original;
        if(actual!=kelvin||pair!=null&&!pair.equals(shift.value()))write(kelvin,before,shift,pair,"adjust");
        wanted=kelvin;
    }
    void cancel(int previousValue,int previousActual)throws Exception{
        set(range.contains(previousActual)?previousActual:original);
        wanted=previousValue;
    }
    /** Before changing the slot, save both possible outcomes of an
     * interrupted write. A later native-camera change takes precedence. */
    private void write(int target,Map<String,String> before,WhiteBalanceShift shift,
                       WhiteBalanceShift.Value pair,String operation)throws Exception{
        Map<String,String> desired=before,requested=token(target);
        if(pair!=null){
            requested=new LinkedHashMap<String,String>(requested);
            requested.put(WhiteBalanceShift.LB,Integer.toString(pair.ab));
            requested.put(WhiteBalanceShift.CC,Integer.toString(pair.gm));
            desired=new LinkedHashMap<String,String>(before);
            desired.putAll(requested);
        }
        if(!store.save(token(original),token(actual),requested))throw new IOException(I18n.t("无法保存原生色温"));
        dirty=true;
        Map<String,String> after=driver.setWhiteBalanceKelvin(target,desired);
        actual=number(after.get(KEY));
        boolean matched=target==actual&&MODE.equals(after.get(WhiteBalanceShift.WB))&&sameShift(desired,after);
        if(pair!=null)shift.kelvinShiftApplied(after,matched?pair:null);
        if(!store.save(token(original),token(actual),null))throw new IOException(I18n.t("无法保存色温读回值"));
        log("wb_kelvin_"+operation,"target="+target+" actual="+actual+" shift="+after.get(WhiteBalanceShift.LB)+"/"+after.get(WhiteBalanceShift.CC)+" matched="+matched);
        if(!matched)throw new IOException(I18n.t("色温或白平衡偏移读回不一致"));
    }
    static boolean sameShift(Map<String,String> before,Map<String,String> after){
        String ab=before.get(WhiteBalanceShift.LB),gm=before.get(WhiteBalanceShift.CC);
        return (ab==null||ab.equals(after.get(WhiteBalanceShift.LB)))&&(gm==null||gm.equals(after.get(WhiteBalanceShift.CC)));
    }
    /** Resolve an interrupted combined K/shift write before shift.open()
     * adopts the per-preset native value. Compare the two axes as a pair. */
    static NativeSettings.Pending recoverShift(Map<String,String> observed,NativeSettings.Pending shift,Map<String,String> requested){
        if(shift==null||!MODE.equals(observed.get(WhiteBalanceShift.WB))
            ||!requested.containsKey(WhiteBalanceShift.LB)||!requested.containsKey(WhiteBalanceShift.CC)
            ||!sameShift(requested,observed))return shift;
        Map<String,String> left=new LinkedHashMap<String,String>(shift.left);
        left.put(MODE,requested.get(WhiteBalanceShift.LB)+"/"+requested.get(WhiteBalanceShift.CC));
        return new NativeSettings.Pending(shift.original,left);
    }

    /** Restore the slot while the camera is still in a controllable exposure
     * mode. The exposure and shift sessions return the native preset/pair
     * afterwards, including when this temporarily selects color-temp. */
    boolean restoreSlot()throws Exception{
        if(!available()||!dirty&&(pending==null||original>0))return false;
        Map<String,String> before=driver.readKelvin();
        boolean switched=!MODE.equals(before.get(WhiteBalanceShift.WB));
        if(switched){
            driver.write(Collections.singletonMap(WhiteBalanceShift.WB,MODE));
            before=driver.readKelvin();
        }
        observe(before);
        if(dirty){
            if(actual!=original)write(original,before,null,null,"restore");
            log("wb_kelvin_restore_readback","native="+original+" actual="+actual);
        }
        return switched;
    }
    void finishRestore()throws Exception{
        if(dirty){
            Map<String,String> now=driver.readKelvin();
            if(MODE.equals(now.get(WhiteBalanceShift.WB))&&number(now.get(KEY))!=original){
                write(original,now,null,null,"restore_final");
                now=driver.readKelvin();
            }
            int finalKelvin=number(now.get(KEY));
            log("wb_kelvin_close","preset="+now.get(WhiteBalanceShift.WB)+" native="+original+" actual="+finalKelvin
                +" shift="+now.get(WhiteBalanceShift.LB)+"/"+now.get(WhiteBalanceShift.CC));
            if(MODE.equals(now.get(WhiteBalanceShift.WB))&&finalKelvin!=original)
                throw new IOException(I18n.t("原生色温读回不一致"));
        }
        if(original>0&&(dirty||pending!=null)&&!store.save(null,null,null))throw new IOException(I18n.t("无法清除色温恢复记录"));
    }
}

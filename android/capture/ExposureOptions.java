package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Metering mode, ISO AUTO lower/upper limit and ISO AUTO minimum shutter
 * speed. Pure: no Android types, host-testable.
 *
 * Keys and methods come from the firmware's own sony.cameraex (A6300 and
 * RX100M5 odex, string table and method bodies, 2026-12-02):
 * {@code CameraEx.ParametersModifier.setMeteringMode(String)} sets
 * {@code metering-mode}, {@code getSupportedMeteringModes} splits
 * {@code metering-mode-values}; {@code setISOAutoMin(int)} /
 * {@code setISOAutoMax(int)} set {@code iso-auto-min} / {@code iso-auto-max}
 * and {@code getSupportedISOAutoMaxMin} splits {@code iso-auto-max-min-values}
 * (one list for both limits); {@code setIsoAutoMinShutterSpeedMode(String)}
 * sets {@code iso-auto-min-shut-speed-mode} (fast2, fast1, auto, slow1,
 * slow2, manual) and {@code setIsoAutoMinShutterSpeedValue(Pair)} sets
 * {@code iso-auto-min-shut-speed-nume} (first) and {@code -deno} (second),
 * whose value lists pair up by index. The A6300 2.01 readback is
 * multi,center-weighted,center-spot; 100..51200 for both limits (100 / 6400
 * native); auto with 1/60. RX100M5 and A6500 libcamera also know
 * highlight-weighted and entire-screen-average. A7, A7 II, A6000, A5100 and
 * RX100M3 firmware has only the metering keys.
 *
 * Each part is shown only when the camera advertises it; a body without any
 * part is never written. Every write is verified by readback. The native
 * values are recorded after the exposure session opened (a body in
 * intelligent auto may report a forced metering mode) and restored on
 * {@link #close} before the exposure restore leaves P/A/S/M; a session that
 * never restored is recognised through {@link NativeSettings}. The user's
 * choices are remembered and applied when the camera offers them. */
final class ExposureOptions {
    interface Driver extends ParameterDriver {
        void setMeteringMode(String mode) throws Exception;
        /** Both limits in one write; the caller keeps min &lt;= max. */
        void setIsoAutoRange(int min,int max) throws Exception;
        /** Mode, and for nume/deno &gt; 0 the manual minimum shutter speed. */
        void setIsoAutoMinShutter(String mode,int nume,int deno) throws Exception;
    }
    interface Log { void log(String name,String detail); }

    static final String METERING="metering-mode",METERING_VALUES="metering-mode-values";
    static final String ISO_MIN="iso-auto-min",ISO_MAX="iso-auto-max",ISO_VALUES="iso-auto-max-min-values";
    static final String SHUTTER_MODE="iso-auto-min-shut-speed-mode",SHUTTER_MODE_VALUES="iso-auto-min-shut-speed-mode-values";
    static final String SHUTTER_NUME="iso-auto-min-shut-speed-nume",SHUTTER_DENO="iso-auto-min-shut-speed-deno";
    interface BatchedRestore {
        void restoreMeteringAndIsoRange(String metering,int min,int max)throws Exception;
    }

    static final String MANUAL="manual";
    /** Joint keys for {@link NativeSettings#adopt}: parts restored together. */
    private static final String[] NATIVE_KEYS={METERING,ISO_MIN+"+"+ISO_MAX,SHUTTER_MODE+"+"+SHUTTER_NUME+"+"+SHUTTER_DENO};

    /** The user's choices, kept across sessions. */
    static final class Memory {
        String metering,shutter;int isoMin=-1,isoMax=-1;
        String encode(){
            StringBuilder s=new StringBuilder();
            if(metering!=null)s.append("metering=").append(metering).append(';');
            if(isoMin>0&&isoMax>0)s.append("iso_auto=").append(isoMin).append('-').append(isoMax).append(';');
            if(shutter!=null)s.append("min_shutter=").append(shutter).append(';');
            return s.toString();
        }
        /** Malformed entries are dropped, never fatal. */
        static Memory decode(String text){
            Memory m=new Memory();if(text==null)return m;
            for(String item:text.split(";")){
                int at=item.indexOf('=');if(at<=0)continue;
                String key=item.substring(0,at),value=item.substring(at+1);
                if(key.equals("metering")&&value.matches("[a-z0-9-]{1,40}"))m.metering=value;
                else if(key.equals("iso_auto")&&value.matches("[0-9]{2,6}-[0-9]{2,6}")){
                    String[] v=value.split("-");int lo=Integer.parseInt(v[0]),hi=Integer.parseInt(v[1]);
                    if(lo<=hi){m.isoMin=lo;m.isoMax=hi;}
                }
                else if(key.equals("min_shutter")&&(value.matches("[a-z0-9]{1,16}")||value.matches("[0-9]{1,5}/[0-9]{1,5}")))m.shutter=value;
            }
            return m;
        }
    }

    private final Driver driver;
    private final Log log;
    private boolean ready,meteringAvailable,isoAvailable,shutterAvailable;
    private final List<String> meteringValues=new ArrayList<String>(),shutterChoices=new ArrayList<String>();
    private final List<Integer> isoValues=new ArrayList<Integer>();
    private String metering,shutter;
    private int isoMin,isoMax;
    private Map<String,String> original,closedOriginal;
    private boolean restorePending;

    ExposureOptions(Driver driver,Log log){this.driver=driver;this.log=log;}

    private void log(String name,String detail){if(log!=null)log.log(name,detail);}
    private static List<String> values(String csv){
        List<String> out=new ArrayList<String>();
        if(csv!=null)for(String v:csv.split(",")){v=v.trim();if(v.length()>0&&!out.contains(v))out.add(v);}
        return out;
    }
    private static int number(String v){
        try{return v==null?-1:Integer.parseInt(v.trim());}catch(RuntimeException e){return -1;}
    }
    /** A manual minimum shutter as "nume/deno"; null when not positive. */
    static String shutterToken(int nume,int deno){return nume>0&&deno>0?nume+"/"+deno:null;}
    /** The current minimum-shutter choice: the mode, or the manual speed. */
    private static String shutterChoice(Map<String,String> p){
        String mode=p.get(SHUTTER_MODE);
        if(!MANUAL.equals(mode))return mode;
        String t=shutterToken(number(p.get(SHUTTER_NUME)),number(p.get(SHUTTER_DENO)));
        return t==null?mode:t;
    }
    static boolean manualShutter(String choice){return choice!=null&&choice.indexOf('/')>0;}

    // ---- lifecycle ----------------------------------------------------------------
    /** Reads the camera after the exposure session opened, records the
     * native values (taking back what an unfinished earlier session left),
     * then applies remembered choices the camera offers.
     * @param pending native values an earlier session did not restore, or null
     * @return false when the camera offers none of the parts; nothing is
     * written then */
    boolean open(Memory remembered,NativeSettings.Pending pending)throws Exception{
        if(ready)throw new IllegalStateException("exposure options already open");
        Map<String,String> p=driver.read();
        // Metering: every advertised value, unknown ones shown by their token.
        meteringValues.clear();meteringValues.addAll(values(p.get(METERING_VALUES)));
        metering=p.get(METERING);
        if(metering!=null&&!meteringValues.isEmpty()&&!meteringValues.contains(metering))meteringValues.add(0,metering);
        meteringAvailable=metering!=null&&meteringValues.size()>1;
        // ISO AUTO limits: one ascending list shared by both.
        isoValues.clear();
        for(String v:values(p.get(ISO_VALUES))){int n=number(v);if(n>0&&!isoValues.contains(Integer.valueOf(n)))isoValues.add(Integer.valueOf(n));}
        java.util.Collections.sort(isoValues);
        isoMin=number(p.get(ISO_MIN));isoMax=number(p.get(ISO_MAX));
        isoAvailable=isoMin>0&&isoMax>0&&isoValues.size()>1;
        if(isoAvailable){
            if(!isoValues.contains(Integer.valueOf(isoMin)))isoValues.add(Integer.valueOf(isoMin));
            if(!isoValues.contains(Integer.valueOf(isoMax)))isoValues.add(Integer.valueOf(isoMax));
            java.util.Collections.sort(isoValues);
        }
        // ISO AUTO minimum shutter: the modes, then the manual speeds when
        // "manual" is advertised and both value lists pair up.
        shutterChoices.clear();
        List<String> modes=values(p.get(SHUTTER_MODE_VALUES));
        for(String m:modes)if(!MANUAL.equals(m))shutterChoices.add(m);
        if(modes.contains(MANUAL)){
            String[] n=String.valueOf(p.get(SHUTTER_NUME+"-values")).split(","),d=String.valueOf(p.get(SHUTTER_DENO+"-values")).split(",");
            if(n.length==d.length)for(int i=0;i<n.length;i++){
                String t=shutterToken(number(n[i]),number(d[i]));
                if(t!=null&&!shutterChoices.contains(t))shutterChoices.add(t);
            }
        }
        shutter=shutterChoice(p);
        if(shutter!=null&&!shutterChoices.isEmpty()&&!shutterChoices.contains(shutter))shutterChoices.add(shutter);
        shutterAvailable=shutter!=null&&shutterChoices.size()>1;
        if(!meteringAvailable&&!isoAvailable&&!shutterAvailable){
            log("exposure_options_unavailable","metering="+metering+" values="+p.get(METERING_VALUES)+" iso_auto="+p.get(ISO_MIN)+"/"+p.get(ISO_MAX)
                +" min_shutter="+p.get(SHUTTER_MODE));
            return false;
        }
        Map<String,String> saved=new LinkedHashMap<String,String>();
        if(meteringAvailable)saved.put(METERING,metering);
        if(isoAvailable){saved.put(ISO_MIN,Integer.toString(isoMin));saved.put(ISO_MAX,Integer.toString(isoMax));}
        if(shutterAvailable){
            saved.put(SHUTTER_MODE,p.get(SHUTTER_MODE));
            if(number(p.get(SHUTTER_NUME))>0&&number(p.get(SHUTTER_DENO))>0){saved.put(SHUTTER_NUME,p.get(SHUTTER_NUME));saved.put(SHUTTER_DENO,p.get(SHUTTER_DENO));}
        }
        List<String> adopted=NativeSettings.adopt(saved,pending,NATIVE_KEYS);
        if(!adopted.isEmpty())log("exposure_options_native_recovered",adopted.toString());
        original=saved;ready=true;restorePending=!adopted.isEmpty();
        List<String> skipped=new ArrayList<String>();
        if(remembered!=null){
            if(remembered.metering!=null&&meteringAvailable&&meteringValues.contains(remembered.metering)&&!remembered.metering.equals(metering))
                try{setMetering(remembered.metering);}catch(Exception e){skipped.add("metering");log("exposure_options_restore_skipped","metering "+e);}
            if(remembered.isoMin>0&&isoAvailable&&isoValues.contains(Integer.valueOf(remembered.isoMin))&&isoValues.contains(Integer.valueOf(remembered.isoMax))
                    &&(remembered.isoMin!=isoMin||remembered.isoMax!=isoMax))
                try{writeRange(remembered.isoMin,remembered.isoMax);}catch(Exception e){skipped.add("iso_auto");log("exposure_options_restore_skipped","iso_auto "+e);}
            if(remembered.shutter!=null&&shutterAvailable&&shutterChoices.contains(remembered.shutter)&&!remembered.shutter.equals(shutter))
                try{setShutter(remembered.shutter);}catch(Exception e){skipped.add("min_shutter");log("exposure_options_restore_skipped","min_shutter "+e);}
        }
        log("exposure_options_open",state()+" metering_values="+meteringValues+" iso_values="+isoValues+" shutter_choices="+shutterChoices
            +" native="+NativeSettings.encode(original)+" skipped="+skipped);
        return true;
    }

    // ---- readouts -----------------------------------------------------------------
    boolean available(){return ready&&(meteringAvailable||isoAvailable||shutterAvailable);}
    boolean meteringAvailable(){return ready&&meteringAvailable;}
    boolean isoAvailable(){return ready&&isoAvailable;}
    boolean shutterAvailable(){return ready&&shutterAvailable;}
    List<String> meteringValues(){return new ArrayList<String>(meteringValues);}
    List<Integer> isoValues(){return new ArrayList<Integer>(isoValues);}
    List<String> shutterChoices(){return new ArrayList<String>(shutterChoices);}
    String metering(){return metering;}
    int isoMin(){return isoMin;}
    int isoMax(){return isoMax;}
    String shutter(){return shutter;}
    Memory memory(){
        Memory m=new Memory();
        if(meteringAvailable)m.metering=metering;
        if(isoAvailable){m.isoMin=isoMin;m.isoMax=isoMax;}
        if(shutterAvailable)m.shutter=shutter;
        return m;
    }
    String state(){return "metering="+metering+" iso_auto="+isoMin+"-"+isoMax+" min_shutter="+shutter;}
    /** The native values exit restores, as {@link NativeSettings} tokens;
     * also after close; null when the camera offered no part. */
    Map<String,String> original(){
        if(closedOriginal!=null)return new LinkedHashMap<String,String>(closedOriginal);
        return original==null?null:new LinkedHashMap<String,String>(original);
    }

    /** The pair a new lower limit leaves: the upper limit follows it up. */
    static int[] rangeForMin(int min,int max){return new int[]{min,Math.max(min,max)};}
    /** The pair a new upper limit leaves: the lower limit follows it down. */
    static int[] rangeForMax(int min,int max){return new int[]{Math.min(min,max),max};}

    // ---- writes -------------------------------------------------------------------
    private void requireReady(){if(!ready)throw new IllegalStateException("exposure options not open");}
    void setMetering(String value)throws Exception{
        requireReady();
        if(!meteringAvailable||!meteringValues.contains(value))throw new IOException("unsupported metering mode "+value);
        if(value.equals(metering))return;
        restorePending=true;
        try{driver.setMeteringMode(value);}
        finally{metering=driver.read().get(METERING);}
        if(!value.equals(metering)){
            log("exposure_options_unapplied","metering="+value+" readback="+metering);
            throw new IOException(I18n.t("相机未接受测光模式「")+meteringLabel(value)+"」");
        }
    }
    /** A new lower limit; a limit above the upper one raises that too. */
    void setIsoMin(int value)throws Exception{int[] r=rangeForMin(value,isoMax);writeRange(r[0],r[1]);}
    /** A new upper limit; a limit below the lower one lowers that too. */
    void setIsoMax(int value)throws Exception{int[] r=rangeForMax(isoMin,value);writeRange(r[0],r[1]);}
    private void writeRange(int min,int max)throws Exception{
        requireReady();
        if(!isoAvailable||!isoValues.contains(Integer.valueOf(min))||!isoValues.contains(Integer.valueOf(max)))throw new IOException("unsupported ISO AUTO range "+min+"-"+max);
        if(min>max)throw new IOException("ISO AUTO lower limit "+min+" above upper "+max);
        if(min==isoMin&&max==isoMax)return;
        restorePending=true;
        try{driver.setIsoAutoRange(min,max);}
        finally{Map<String,String> p=driver.read();isoMin=number(p.get(ISO_MIN));isoMax=number(p.get(ISO_MAX));}
        if(isoMin!=min||isoMax!=max){
            log("exposure_options_unapplied","iso_auto="+min+"-"+max+" readback="+isoMin+"-"+isoMax);
            throw new IOException(I18n.t("相机未接受 ISO AUTO ")+min+"–"+max);
        }
    }
    /** A minimum-shutter mode (auto, fast1...) or a manual speed "1/125". */
    void setShutter(String choice)throws Exception{
        requireReady();
        if(!shutterAvailable||!shutterChoices.contains(choice))throw new IOException("unsupported ISO AUTO minimum shutter "+choice);
        if(choice.equals(shutter))return;
        restorePending=true;
        try{
            if(manualShutter(choice)){
                String[] v=choice.split("/");
                driver.setIsoAutoMinShutter(MANUAL,Integer.parseInt(v[0]),Integer.parseInt(v[1]));
            }else driver.setIsoAutoMinShutter(choice,0,0);
        }finally{shutter=shutterChoice(driver.read());}
        if(!choice.equals(shutter)){
            log("exposure_options_unapplied","min_shutter="+choice+" readback="+shutter);
            throw new IOException(I18n.t("相机未接受 ISO AUTO 最低快门「")+shutterLabel(choice)+"」");
        }
    }

    // ---- restore ------------------------------------------------------------------
    /** Puts back each native value that differs now. Run before the exposure
     * restore leaves P/A/S/M.
     * @throws IOException naming each part whose readback differs */
    void close()throws Exception{close(false);}
    void close(boolean sceneMayHaveChanged)throws Exception{
        if(!ready)return;
        ready=false;
        Map<String,String> saved=original;closedOriginal=new LinkedHashMap<String,String>(saved);
        if(!restorePending&&!sceneMayHaveChanged)return;
        Map<String,String> now=driver.read();
        List<String> differs=new ArrayList<String>();StringBuilder trace=new StringBuilder();
        String m=saved.get(METERING);
        int lo=number(saved.get(ISO_MIN)),hi=number(saved.get(ISO_MAX));
        if(driver instanceof BatchedRestore&&m!=null&&!m.equals(now.get(METERING))&&lo>0&&hi>0
                &&(lo!=number(now.get(ISO_MIN))||hi!=number(now.get(ISO_MAX)))){
            try{((BatchedRestore)driver).restoreMeteringAndIsoRange(m,lo,hi);}
            catch(Exception error){log("exposure_options_batch_error",error.toString());}
            now=driver.read();
            trace.append("batched ");
        }
        if(m!=null&&!m.equals(now.get(METERING))){
            try{driver.setMeteringMode(m);}catch(Exception e){log("exposure_options_restore_error","metering "+e);}
            now=driver.read();
            trace.append("metering=").append(m).append(' ');
        }
        if(lo>0&&hi>0&&(lo!=number(now.get(ISO_MIN))||hi!=number(now.get(ISO_MAX)))){
            try{driver.setIsoAutoRange(lo,hi);}catch(Exception e){log("exposure_options_restore_error","iso_auto "+e);}
            now=driver.read();
            trace.append("iso_auto=").append(lo).append('-').append(hi).append(' ');
        }
        String mode=saved.get(SHUTTER_MODE);
        if(mode!=null){
            int n=number(saved.get(SHUTTER_NUME)),d=number(saved.get(SHUTTER_DENO));
            boolean values=n>0&&d>0&&(n!=number(now.get(SHUTTER_NUME))||d!=number(now.get(SHUTTER_DENO)));
            if(values||!mode.equals(now.get(SHUTTER_MODE))){
                try{
                    // The stored manual speed first (a body may keep it only
                    // in manual mode), then the native mode.
                    if(values)driver.setIsoAutoMinShutter(MANUAL,n,d);
                    if(!MANUAL.equals(mode)||!values)driver.setIsoAutoMinShutter(mode,0,0);
                }catch(Exception e){log("exposure_options_restore_error","min_shutter "+e);}
                Map<String,String> after=now=driver.read();
                boolean valuesOk=!(n>0&&d>0)||(n==number(after.get(SHUTTER_NUME))&&d==number(after.get(SHUTTER_DENO)));
                if(!mode.equals(after.get(SHUTTER_MODE)))differs.add(SHUTTER_MODE);
                else if(!valuesOk){
                    // The speed only matters in manual mode; elsewhere a body
                    // that refuses it keeps the native mode, which is restored.
                    if(MANUAL.equals(mode))differs.add("iso-auto-min-shut-speed");
                    else log("exposure_options_speed_kept","native="+n+"/"+d+" now="+after.get(SHUTTER_NUME)+"/"+after.get(SHUTTER_DENO));
                }
                trace.append("min_shutter=").append(mode).append(n>0?" "+n+"/"+d:"");
            }
        }
        if(m!=null&&!m.equals(now.get(METERING)))differs.add(METERING);
        if(lo>0&&hi>0&&(lo!=number(now.get(ISO_MIN))||hi!=number(now.get(ISO_MAX))))differs.add("iso-auto");
        log("exposure_options_close","restored="+trace.toString().trim()+" failed="+differs);
        if(!differs.isEmpty())throw new IOException("exposure options restore differs: "+differs);
    }

    // ---- labels -------------------------------------------------------------------
    /** Sony's own Chinese names (A6300 / RX100M5 string tables). */
    static String meteringLabel(String value){
        if(value==null)return "--";
        if(value.equals("multi"))return I18n.t("多重");
        if(value.equals("center-weighted"))return I18n.t("中心");
        if(value.equals("center-weighted-average"))return I18n.t("中心平均");
        if(value.equals("center-spot"))return I18n.t("点测光");
        if(value.equals("entire-screen-average"))return I18n.t("整个屏幕平均");
        if(value.equals("highlight-weighted"))return I18n.t("强光");
        return value;
    }
    /** Sony's ISO AUTO minimum speed names: 更快 / 高速 / 标准 / 低速 / 更慢;
     * a manual speed as 1/125 or 2". */
    static String shutterLabel(String choice){
        if(choice==null)return "--";
        if(choice.equals("fast2"))return I18n.t("更快");
        if(choice.equals("fast1"))return I18n.t("高速");
        if(choice.equals("auto"))return I18n.t("标准");
        if(choice.equals("slow1"))return I18n.t("低速");
        if(choice.equals("slow2"))return I18n.t("更慢");
        if(manualShutter(choice)){
            String[] v=choice.split("/");int n=number(v[0]),d=number(v[1]);
            if(n<=0||d<=0)return choice;
            if(n%d==0)return (n/d)+"\"";
            if(n==1)return "1/"+d;
            return String.format(java.util.Locale.US,"%.1f\"",n/(double)d);
        }
        return choice;
    }
}

package io.github.englandlobster.lutcamera;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Metering mode and ISO AUTO limits over host models of the parameter sets
 * Sony bodies report: A6300 2.01 (session logs), RX1R II / A7R II (NAS field
 * logs), RX100M5 / A6500 (libcamera also knows highlight-weighted and
 * entire-screen-average), A7 / A7 II / A6000 / NEX (metering keys only) and a
 * body with none of the keys. */
public final class ExposureOptionsTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}

    static final String A6300_SHUTTER_NUME="1,1,1,1,1,1,1,1,1,1,1,1,1,2,4,8,16,30";
    static final String A6300_SHUTTER_DENO="4000,2000,1000,500,250,125,60,30,15,8,4,2,1,1,1,1,1,1";

    static class Camera implements ExposureOptions.Driver {
        final Map<String,String> values=new LinkedHashMap<String,String>();
        int reads,writes;boolean refuseMetering,refuseRange,dropSpeedOutsideManual;
        final StringBuilder trace=new StringBuilder();
        Camera put(String key,String value){values.put(key,value);return this;}
        static Camera a6300(){
            return new Camera().put("metering-mode","multi").put("metering-mode-values","multi,center-weighted,center-spot")
                .put("iso-auto-min","100").put("iso-auto-max","6400").put("iso-auto-max-min-values","100,200,400,800,1600,3200,6400,12800,25600,51200")
                .put("iso-auto-min-shut-speed-mode","auto").put("iso-auto-min-shut-speed-mode-values","fast2,fast1,auto,slow1,slow2,manual")
                .put("iso-auto-min-shut-speed-nume","1").put("iso-auto-min-shut-speed-deno","60")
                .put("iso-auto-min-shut-speed-nume-values",A6300_SHUTTER_NUME).put("iso-auto-min-shut-speed-deno-values",A6300_SHUTTER_DENO)
                .put("iso-sensitivity","0");
        }
        public Map<String,String> read(){reads++;return new LinkedHashMap<String,String>(values);}
        public void write(Map<String,String> patch){writes++;values.putAll(patch);}
        public void setMeteringMode(String mode){
            writes++;trace.append("metering=").append(mode).append(' ');
            if(refuseMetering)throw new RuntimeException("setParameters failed");
            if(!Arrays.asList(values.get("metering-mode-values").split(",")).contains(mode))throw new RuntimeException("bad metering");
            values.put("metering-mode",mode);
        }
        public void setIsoAutoRange(int min,int max){
            writes++;trace.append("iso_auto=").append(min).append('-').append(max).append(' ');
            if(min>max)throw new RuntimeException("min above max");
            if(refuseRange)return; // silently ignored, as a body that inhibits it
            values.put("iso-auto-min",Integer.toString(min));values.put("iso-auto-max",Integer.toString(max));
        }
        public void setIsoAutoMinShutter(String mode,int nume,int deno){
            writes++;trace.append("min_shutter=").append(mode).append(nume>0?" "+nume+"/"+deno:"").append(' ');
            values.put("iso-auto-min-shut-speed-mode",mode);
            if(nume>0&&deno>0&&!(dropSpeedOutsideManual&&!"manual".equals(mode))){
                values.put("iso-auto-min-shut-speed-nume",Integer.toString(nume));values.put("iso-auto-min-shut-speed-deno",Integer.toString(deno));
            }
        }
    }
    static final class Log implements ExposureOptions.Log {
        final StringBuilder text=new StringBuilder();
        public void log(String name,String detail){text.append(name).append(' ').append(detail).append('\n');}
    }

    public static void main(String[] args)throws Exception{I18n.force("zh");
        // ---- labels: Sony's own Chinese names -----------------------------------
        check(ExposureOptions.meteringLabel("multi").equals("多重")&&ExposureOptions.meteringLabel("center-weighted").equals("中心")
            &&ExposureOptions.meteringLabel("center-spot").equals("点测光")&&ExposureOptions.meteringLabel("highlight-weighted").equals("强光")
            &&ExposureOptions.meteringLabel("entire-screen-average").equals("整个屏幕平均")&&ExposureOptions.meteringLabel("spot-x").equals("spot-x"),"metering labels");
        check(ExposureOptions.shutterLabel("fast2").equals("更快")&&ExposureOptions.shutterLabel("fast1").equals("高速")&&ExposureOptions.shutterLabel("auto").equals("标准")
            &&ExposureOptions.shutterLabel("slow1").equals("低速")&&ExposureOptions.shutterLabel("slow2").equals("更慢"),"minimum shutter mode labels");
        check(ExposureOptions.shutterLabel("1/125").equals("1/125")&&ExposureOptions.shutterLabel("30/1").equals("30\"")&&ExposureOptions.shutterLabel("1/1").equals("1\"")
            &&ExposureOptions.shutterLabel("2/5").equals("0.4\""),"manual speed labels "+ExposureOptions.shutterLabel("2/5"));
        check(Arrays.equals(ExposureOptions.rangeForMin(3200,1600),new int[]{3200,3200})&&Arrays.equals(ExposureOptions.rangeForMax(800,400),new int[]{400,400})
            &&Arrays.equals(ExposureOptions.rangeForMin(200,6400),new int[]{200,6400}),"min <= max: the other limit follows");

        // ---- memory -------------------------------------------------------------------
        ExposureOptions.Memory mem=new ExposureOptions.Memory();mem.metering="center-spot";mem.isoMin=200;mem.isoMax=3200;mem.shutter="1/125";
        check(mem.encode().equals("metering=center-spot;iso_auto=200-3200;min_shutter=1/125;"),mem.encode());
        ExposureOptions.Memory back=ExposureOptions.Memory.decode(mem.encode()+"iso_auto=6400-100;metering=Bad Mode;min_shutter=x/y;;=1");
        check("center-spot".equals(back.metering)&&back.isoMin==200&&back.isoMax==3200&&"1/125".equals(back.shutter),"memory drops malformed "+back.encode());
        check(ExposureOptions.Memory.decode("iso_auto=6400-100;").isoMin<0,"inverted range never remembered");
        check(ExposureOptions.Memory.decode(null).encode().equals(""),"empty memory");

        // ---- A6300: all three parts, native values kept without memory ----------
        {
            Camera c=Camera.a6300();Log log=new Log();
            ExposureOptions o=new ExposureOptions(c,log);
            check(o.open(new ExposureOptions.Memory(),null)&&c.writes==0,"open writes nothing without memory");
            check(o.meteringAvailable()&&o.isoAvailable()&&o.shutterAvailable(),"A6300 parts");
            check(o.meteringValues().equals(Arrays.asList("multi","center-weighted","center-spot")),"metering values "+o.meteringValues());
            check(o.isoValues().size()==10&&o.isoValues().get(0).intValue()==100&&o.isoValues().get(9).intValue()==51200,"ISO AUTO values "+o.isoValues());
            List<String> sh=o.shutterChoices();
            check(sh.subList(0,5).equals(Arrays.asList("fast2","fast1","auto","slow1","slow2"))&&!sh.contains("manual")&&sh.size()==5+18
                &&sh.get(5).equals("1/4000")&&sh.get(17).equals("1/1")&&sh.get(18).equals("2/1")&&sh.get(22).equals("30/1"),"modes, then the paired manual speeds "+sh);
            check(o.metering().equals("multi")&&o.isoMin()==100&&o.isoMax()==6400&&o.shutter().equals("auto"),"native state "+o.state());
            check(o.original().equals(NativeSettings.decode("metering-mode=multi;iso-auto-min=100;iso-auto-max=6400;iso-auto-min-shut-speed-mode=auto;iso-auto-min-shut-speed-nume=1;iso-auto-min-shut-speed-deno=60;")),
                "native record "+o.original());
            check(NativeSettings.decode(NativeSettings.encode(o.original())).equals(o.original()),"native record survives NativeSettings tokens");
            // Writes, each verified.
            o.setMetering("center-spot");check(c.values.get("metering-mode").equals("center-spot")&&o.metering().equals("center-spot"),"metering write");
            o.setIsoMin(3200);check(o.isoMin()==3200&&o.isoMax()==6400,"lower limit");
            o.setIsoMin(12800);check(o.isoMin()==12800&&o.isoMax()==12800&&c.trace.toString().contains("iso_auto=12800-12800"),"a lower limit above the upper raises it in the same write");
            o.setIsoMax(400);check(o.isoMin()==400&&o.isoMax()==400,"an upper limit below the lower lowers it");
            o.setIsoMax(6400);check(o.isoMin()==400&&o.isoMax()==6400,"upper limit alone");
            o.setShutter("slow1");check(c.values.get("iso-auto-min-shut-speed-mode").equals("slow1")&&o.shutter().equals("slow1"),"mode write");
            o.setShutter("1/125");check(c.values.get("iso-auto-min-shut-speed-mode").equals("manual")&&c.values.get("iso-auto-min-shut-speed-deno").equals("125")
                &&o.shutter().equals("1/125"),"manual speed: mode manual with nume/deno");
            boolean threw=false;try{o.setShutter("1/3");}catch(java.io.IOException e){threw=true;}
            check(threw&&o.shutter().equals("1/125"),"an unadvertised speed is refused before any write");
            threw=false;try{o.setIsoMin(150);}catch(java.io.IOException e){threw=true;}
            check(threw,"an unadvertised ISO is refused");
            ExposureOptions.Memory m=o.memory();
            check("center-spot".equals(m.metering)&&m.isoMin==400&&m.isoMax==6400&&"1/125".equals(m.shutter),"memory "+m.encode());
            // What the app leaves, as the Activity records it.
            Map<String,String> left=NativeSettings.project(c.read(),o.original().keySet());
            check("manual".equals(left.get("iso-auto-min-shut-speed-mode"))&&"400".equals(left.get("iso-auto-min")),"left "+left);
            // Exit restores everything, the stored speed before the native mode.
            int before=c.trace.length();
            o.close();
            check(c.values.get("metering-mode").equals("multi")&&c.values.get("iso-auto-min").equals("100")&&c.values.get("iso-auto-max").equals("6400")
                &&c.values.get("iso-auto-min-shut-speed-mode").equals("auto")&&c.values.get("iso-auto-min-shut-speed-deno").equals("60"),"restored "+c.values);
            String restore=c.trace.substring(before);
            check(restore.indexOf("min_shutter=manual 1/60")>=0&&restore.indexOf("min_shutter=manual 1/60")<restore.indexOf("min_shutter=auto"),"speed then mode: "+restore);
            check(!o.available()&&o.original()!=null&&log.text.toString().contains("exposure_options_close"),"closed, record kept for finishing");
            int w=c.writes;o.close();check(c.writes==w,"second close writes nothing");
        }

        // ---- remembered choices applied when offered; unchanged values not written
        {
            Camera c=Camera.a6300();
            ExposureOptions.Memory mem2=ExposureOptions.Memory.decode("metering=center-weighted;iso_auto=200-3200;min_shutter=fast1;");
            ExposureOptions o=new ExposureOptions(c,null);o.open(mem2,null);
            check(c.values.get("metering-mode").equals("center-weighted")&&c.values.get("iso-auto-min").equals("200")&&c.values.get("iso-auto-max").equals("3200")
                &&c.values.get("iso-auto-min-shut-speed-mode").equals("fast1"),"memory applied "+c.values);
            check(o.original().get("metering-mode").equals("multi")&&o.original().get("iso-auto-max").equals("6400"),"native recorded before memory");
            o.close();check(c.values.get("metering-mode").equals("multi")&&c.values.get("iso-auto-min-shut-speed-mode").equals("auto"),"memory session restored");
            Camera same=Camera.a6300();
            ExposureOptions untouched=new ExposureOptions(same,null);
            untouched.open(ExposureOptions.Memory.decode("metering=multi;iso_auto=100-6400;min_shutter=auto;"),null);
            int reads=same.reads;untouched.close();
            check(same.reads==reads&&same.writes==0,"equal options close without camera I/O");
            // Memory from a body with more options: unadvertised values skipped.
            Camera other=Camera.a6300();
            new ExposureOptions(other,null).open(ExposureOptions.Memory.decode("metering=highlight-weighted;iso_auto=50-102400;min_shutter=1/8000;"),null);
            check(other.writes==0,"values this body does not advertise are skipped");
        }

        // Both changes are verified from the same readback. A partial apply
        // uses the individual restore only for the values still different.
        for(final boolean partial:new boolean[]{false,true}){
            class BatchCamera extends Camera implements ExposureOptions.BatchedRestore {
                public void restoreMeteringAndIsoRange(String mode,int min,int max){
                    writes++;
                    values.put(ExposureOptions.METERING,mode);
                    if(!partial){
                        values.put(ExposureOptions.ISO_MIN,Integer.toString(min));
                        values.put(ExposureOptions.ISO_MAX,Integer.toString(max));
                    }
                }
            }
            Camera c=new BatchCamera();c.values.putAll(Camera.a6300().values);
            ExposureOptions o=new ExposureOptions(c,null);
            o.open(ExposureOptions.Memory.decode("metering=center-spot;iso_auto=200-3200;"),null);
            int reads=c.reads,writes=c.writes;
            o.close();
            int expected=partial?3:2;
            check(c.reads==reads+expected&&c.writes==writes+expected-1,"batch write and verified fallback");
            check(c.values.equals(Camera.a6300().values),"batch restores all advertised native values");
        }

        // ---- a refused remembered write never fails open, and is logged ----------
        {
            Camera c=Camera.a6300();c.refuseMetering=true;c.refuseRange=true;Log log=new Log();
            ExposureOptions o=new ExposureOptions(c,log);
            check(o.open(ExposureOptions.Memory.decode("metering=center-spot;iso_auto=200-3200;"),null),"open succeeds");
            check(o.metering().equals("multi")&&o.isoMin()==100&&log.text.toString().contains("exposure_options_restore_skipped metering")
                &&log.text.toString().contains("exposure_options_restore_skipped iso_auto"),"skipped writes logged: "+log.text);
            boolean threw=false;try{o.setIsoMax(3200);}catch(java.io.IOException e){threw=e.getMessage().equals("相机未接受 ISO AUTO 100–3200")&&log.text.toString().contains("exposure_options_unapplied iso_auto=100-3200 readback=100-6400");}
            check(threw&&o.isoMax()==6400,"an ignored write is caught by readback, state follows the camera");
            threw=false;try{o.setMetering("center-spot");}catch(Exception e){threw=true;}
            check(threw&&o.metering().equals("multi"),"a refused metering write keeps the camera's value");
        }

        // ---- RX100M5 / A6500: every advertised metering value, Sony labels -------
        {
            Camera c=Camera.a6300().put("metering-mode-values","multi,center-weighted,entire-screen-average,center-spot,highlight-weighted");
            ExposureOptions o=new ExposureOptions(c,null);o.open(null,null);
            check(o.meteringValues().equals(Arrays.asList("multi","center-weighted","entire-screen-average","center-spot","highlight-weighted")),"advertised order kept "+o.meteringValues());
            o.setMetering("highlight-weighted");check(c.values.get("metering-mode").equals("highlight-weighted"),"highlight metering");
            o.close();check(c.values.get("metering-mode").equals("multi"),"restored");
        }

        // ---- RX1R II: native minimum shutter is manual (NAS field log) -----------
        {
            Camera c=Camera.a6300().put("iso-auto-min-shut-speed-mode","manual").put("iso-auto-min-shut-speed-nume","1").put("iso-auto-min-shut-speed-deno","125")
                .put("iso-auto-max-min-values","100,200,400,800,1600,3200,6400,12800,25600,51200,102400");
            ExposureOptions o=new ExposureOptions(c,null);o.open(null,null);
            check(o.shutter().equals("1/125")&&o.isoValues().contains(Integer.valueOf(102400)),"manual native shown as its speed "+o.shutter());
            o.setShutter("auto");check(c.values.get("iso-auto-min-shut-speed-mode").equals("auto"),"to a mode");
            o.close();
            check(c.values.get("iso-auto-min-shut-speed-mode").equals("manual")&&c.values.get("iso-auto-min-shut-speed-deno").equals("125"),"manual 1/125 restored "+c.values);
        }

        // ---- a body that keeps the speed only in manual: native mode restored ---
        {
            Camera c=Camera.a6300();c.dropSpeedOutsideManual=true;Log log=new Log();
            ExposureOptions o=new ExposureOptions(c,log);o.open(null,null);
            o.setShutter("1/250");
            o.close(); // manual 1/60 first (kept), then auto
            check(c.values.get("iso-auto-min-shut-speed-mode").equals("auto")&&c.values.get("iso-auto-min-shut-speed-deno").equals("60"),"stored speed restored via manual "+c.values);
        }

        // ---- A7 / A7 II / A6000 / NEX: metering only -----------------------------
        {
            Camera c=new Camera().put("metering-mode","center-weighted").put("metering-mode-values","multi,center-weighted,center-spot").put("iso-sensitivity","0");
            ExposureOptions o=new ExposureOptions(c,null);
            check(o.open(new ExposureOptions.Memory(),null)&&o.meteringAvailable()&&!o.isoAvailable()&&!o.shutterAvailable(),"metering only");
            check(o.original().equals(NativeSettings.decode("metering-mode=center-weighted;")),"only the metering key recorded "+o.original());
            // Memory from an A6300 session on this body: ISO and shutter ignored.
            ExposureOptions o2=new ExposureOptions(c,null);
            o2.open(ExposureOptions.Memory.decode("metering=multi;iso_auto=200-3200;min_shutter=fast1;"),null);
            check(c.values.get("metering-mode").equals("multi")&&!c.values.containsKey("iso-auto-min")&&!c.values.containsKey("iso-auto-min-shut-speed-mode"),"no ISO AUTO keys written "+c.values);
            ExposureOptions.Memory m=o2.memory();
            check(m.isoMin<0&&m.shutter==null&&"multi".equals(m.metering),"memory only carries what this body has");
            boolean threw=false;try{o2.setIsoMin(200);}catch(java.io.IOException e){threw=true;}
            check(threw,"ISO AUTO write refused on a body without it");
            o2.close();check(c.values.get("metering-mode").equals("center-weighted"),"metering restored");
        }

        // ---- no keys at all (or a single value): nothing shown, nothing written --
        {
            Camera c=new Camera().put("iso-sensitivity","0");Log log=new Log();
            ExposureOptions o=new ExposureOptions(c,log);
            check(!o.open(ExposureOptions.Memory.decode("metering=center-spot;"),null)&&c.writes==0&&!o.available()&&o.original()==null,"no keys");
            check(log.text.toString().contains("exposure_options_unavailable"),"unavailable logged");
            o.close();check(c.writes==0,"close writes nothing");
            Camera single=new Camera().put("metering-mode","multi").put("metering-mode-values","multi");
            check(!new ExposureOptions(single,null).open(null,null),"one value is no choice");
            // Mismatched speed lists: the modes stay, no manual speeds.
            Camera odd=Camera.a6300().put("iso-auto-min-shut-speed-deno-values","4000,2000");
            ExposureOptions oo=new ExposureOptions(odd,null);oo.open(null,null);
            check(oo.shutterChoices().equals(Arrays.asList("fast2","fast1","auto","slow1","slow2")),"unpaired speed lists dropped "+oo.shutterChoices());
            // Mode values without manual: no speeds either.
            Camera nomanual=Camera.a6300().put("iso-auto-min-shut-speed-mode-values","fast2,fast1,auto,slow1,slow2");
            ExposureOptions on=new ExposureOptions(nomanual,null);on.open(null,null);
            check(on.shutterChoices().size()==5,"no manual mode, no speeds");
        }

        // ---- an earlier session that never restored ------------------------------
        {
            // It left center-spot / 400-3200 / 1/125 over native multi / 100-6400 / auto 1/60.
            Camera c=Camera.a6300().put("metering-mode","center-spot").put("iso-auto-min","400").put("iso-auto-max","3200")
                .put("iso-auto-min-shut-speed-mode","manual").put("iso-auto-min-shut-speed-deno","125");
            NativeSettings.Pending pending=NativeSettings.Pending.decode(
                "metering-mode=multi;iso-auto-min=100;iso-auto-max=6400;iso-auto-min-shut-speed-mode=auto;iso-auto-min-shut-speed-nume=1;iso-auto-min-shut-speed-deno=60;",
                "metering-mode=center-spot;iso-auto-min=400;iso-auto-max=3200;iso-auto-min-shut-speed-mode=manual;iso-auto-min-shut-speed-nume=1;iso-auto-min-shut-speed-deno=125;");
            Log log=new Log();ExposureOptions o=new ExposureOptions(c,log);o.open(null,pending);
            check(o.original().get("metering-mode").equals("multi")&&o.original().get("iso-auto-min").equals("100")&&o.original().get("iso-auto-min-shut-speed-mode").equals("auto"),
                "leftovers adopted "+o.original());
            check(log.text.toString().contains("exposure_options_native_recovered"),"recovery logged");
            o.close();
            check(c.values.get("metering-mode").equals("multi")&&c.values.get("iso-auto-max").equals("6400")&&c.values.get("iso-auto-min-shut-speed-mode").equals("auto")
                &&c.values.get("iso-auto-min-shut-speed-deno").equals("60"),"earlier leftovers restored "+c.values);
            // Changed on the native camera since: kept as native.
            Camera n=Camera.a6300().put("metering-mode","center-weighted");
            ExposureOptions on=new ExposureOptions(n,null);on.open(null,pending);
            check(on.original().get("metering-mode").equals("center-weighted"),"a native change since is kept");
        }

        // ---- viewfinder rows: UI first, writes after the pause --------------------
        {
            ManualExposureTest.Camera mc=new ManualExposureTest.Camera("program-auto");
            ManualExposure e=new ManualExposure(mc,null);e.open(new ManualExposure.Memory(),true);
            Camera c=Camera.a6300();ExposureOptions o=new ExposureOptions(c,null);o.open(null,null);
            ViewfinderControlsTest.Host host=new ViewfinderControlsTest.Host();host.hold=true;
            ViewfinderControls v=new ViewfinderControls(e,null,new ControlLayout(Arrays.asList(ControlLayout.Input.DIAL1,ControlLayout.Input.DIAL2)),true,host);
            host.controls=v;v.exposureOptions(o);
            v.press(UiKeyActions.DOWN);
            List<String> rows=Arrays.asList(v.rowLabels());
            check(rows.equals(Arrays.asList("曝光补偿","测光模式","ISO AUTO 下限","ISO AUTO 上限","ISO AUTO 最低快门","网格线","直方图"))&&"拍摄设置".equals(v.title()),"settings rows "+rows);
            check(Arrays.asList(v.rowValues()).subList(1,5).equals(Arrays.asList("多重","100","6400","标准")),"row values "+Arrays.asList(v.rowValues()));
            // ←→ quick change: the row moves at once, the camera after the pause.
            int w=c.writes;
            v.press(UiKeyActions.DOWN);v.press(UiKeyActions.RIGHT);v.press(UiKeyActions.RIGHT);
            check(v.rowValues()[1].equals("点测光")&&c.writes==w&&host.moved==2&&host.scheduled==1&&v.writePending(),"two quick changes, no write yet");
            check(v.pendingState().equals("OPTION METERING=center-spot"),v.pendingState());
            host.idle();check(c.values.get("metering-mode").equals("center-spot")&&c.writes==w+1&&!v.writePending(),"one write after the pause");
            v.press(UiKeyActions.RIGHT);check(v.rowValues()[1].equals("多重")&&v.writePending(),"metering wraps");
            v.press(UiKeyActions.LEFT);check(!v.writePending()&&v.rowValues()[1].equals("点测光"),"back on the camera's value drops the write");
            // ISO lower limit: ↓ to the row, quick change above the upper limit.
            v.press(UiKeyActions.DOWN);
            for(int i=0;i<7;i++)v.press(UiKeyActions.RIGHT);
            check(v.rowValues()[2].equals("12800")&&v.rowValues()[3].equals("12800")&&c.values.get("iso-auto-min").equals("100"),"upper limit follows in the HUD before the write "+Arrays.asList(v.rowValues()));
            // Moving to the next row writes the pending limit first.
            v.press(UiKeyActions.DOWN);
            check(c.values.get("iso-auto-min").equals("12800")&&c.values.get("iso-auto-max").equals("12800")&&v.selected()==3,"settled on the next key");
            for(int i=0;i<20;i++)v.press(UiKeyActions.RIGHT);
            check(v.rowValues()[3].equals("51200"),"upper limit stops at the end");
            v.press(UiKeyActions.LEFT);v.press(UiKeyActions.LEFT);v.press(UiKeyActions.LEFT);v.press(UiKeyActions.LEFT);v.press(UiKeyActions.LEFT);
            check(v.rowValues()[3].equals("1600")&&v.rowValues()[2].equals("1600"),"lower limit follows down "+Arrays.asList(v.rowValues()));
            // A shutter press writes what the HUD shows.
            v.shutter(true);
            check(c.values.get("iso-auto-max").equals("1600")&&c.values.get("iso-auto-min").equals("1600")&&!v.panelOpen(),"shutter flushes and closes");
            // Minimum shutter list: centre opens at the current value.
            v.press(UiKeyActions.DOWN);v.rotate(ControlLayout.Input.DIAL2,rows.indexOf("ISO AUTO 最低快门"));
            check(v.rowLabels()[v.selected()].equals("ISO AUTO 最低快门"),"on the shutter row");
            v.press(UiKeyActions.OK);
            check(v.panel()==ViewfinderControls.Panel.CHOICE&&"ISO AUTO 最低快门".equals(v.title())&&v.rowLabels()[v.selected()].equals("标准")
                &&v.rowLabels()[0].equals("更快")&&v.rowLabels()[5].equals("1/4000")&&v.rowLabels()[v.rowLabels().length-1].equals("30\""),"shutter options "+Arrays.asList(v.rowLabels()));
            for(int i=0;i<8;i++)v.press(UiKeyActions.DOWN); // auto -> 1/125 (index 2 + 8 = 10)
            check(v.rowLabels()[v.selected()].equals("1/125")&&c.writes>0,"highlight");
            int sw=c.writes;
            v.press(UiKeyActions.OK);
            check(v.panel()==ViewfinderControls.Panel.SETTINGS&&v.rowValues()[v.selected()].equals("1/125")&&c.writes==sw&&host.scheduled==2,"list closes at once, write after the frame");
            host.idle();check(c.values.get("iso-auto-min-shut-speed-mode").equals("manual")&&c.values.get("iso-auto-min-shut-speed-deno").equals("125"),"manual speed written");
            // MENU in a list leaves the value; MENU from settings writes a pending quick change first.
            v.press(UiKeyActions.RIGHT);check(v.rowValues()[v.selected()].equals("1/60")&&v.writePending(),"quick change pending");
            v.press(UiKeyActions.BACK);
            check(!v.panelOpen()&&c.values.get("iso-auto-min-shut-speed-deno").equals("60"),"MENU writes the pending value first");
            // A refused option reports and the row shows the camera's value.
            c.refuseMetering=true;
            v.press(UiKeyActions.DOWN);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.RIGHT);host.idle();
            check(host.failure!=null&&host.failure.startsWith("option_METERING")&&v.rowValues()[1].equals("点测光"),"refusal reported: "+host.failure);
            c.refuseMetering=false;
            // A dropped write (camera busy too long) returns to the camera's value.
            v.press(UiKeyActions.RIGHT);check(v.rowValues()[1].equals("多重"),"pending");
            v.cancelPending();check(!v.writePending()&&v.rowValues()[1].equals("点测光")&&c.values.get("metering-mode").equals("center-spot"),"cancelPending drops");
            v.closePanel();
        }
        // ---- metering-only body: only the metering row ---------------------------
        {
            ManualExposureTest.Camera mc=new ManualExposureTest.Camera("program-auto");
            ManualExposure e=new ManualExposure(mc,null);e.open(new ManualExposure.Memory(),true);
            Camera c=new Camera().put("metering-mode","multi").put("metering-mode-values","multi,center-weighted,center-spot");
            ExposureOptions o=new ExposureOptions(c,null);o.open(null,null);
            ViewfinderControlsTest.Host host=new ViewfinderControlsTest.Host();
            ViewfinderControls v=new ViewfinderControls(e,null,new ControlLayout(Arrays.asList(ControlLayout.Input.DIAL2)),true,host);
            host.controls=v;v.exposureOptions(o);
            v.press(UiKeyActions.DOWN);
            check(Arrays.asList(v.rowLabels()).equals(Arrays.asList("曝光补偿","测光模式","网格线","直方图")),"metering only "+Arrays.asList(v.rowLabels()));
            v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);
            check(Arrays.asList(v.rowLabels()).equals(Arrays.asList("多重","中心","点测光"))&&v.selected()==0,"metering options");
            v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);
            check(c.values.get("metering-mode").equals("center-weighted")&&v.panel()==ViewfinderControls.Panel.SETTINGS,"centre chooses (written after the frame)");
            // Choosing the value in effect writes nothing.
            int w=c.writes;v.press(UiKeyActions.OK);v.press(UiKeyActions.OK);
            check(c.writes==w&&!v.writePending(),"same value, no write");
            // Without options (or unavailable) the rows are absent.
            ViewfinderControls none=new ViewfinderControls(e,null,new ControlLayout(Arrays.asList(ControlLayout.Input.DIAL2)),true,new ViewfinderControlsTest.Host());
            none.exposureOptions(null);none.press(UiKeyActions.DOWN);
            check(Arrays.asList(none.rowLabels()).equals(Arrays.asList("曝光补偿","网格线","直方图")),"no option rows");
        }
        System.out.println("ExposureOptionsTest passed");
    }
}

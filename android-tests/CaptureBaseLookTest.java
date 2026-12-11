package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 拍摄底色 over host models of Sony parameter sets: A6300 2.01 readback
 * (color-mode standard, contrast -3..3, picture-effect list with
 * richtone-mono), A7R 3.20 / A7 (same keys, no pro-color-mode), NEX (no
 * sharpness limits modelled as a missing detail), a body without
 * picture-effect-values and a body with neither part. The camera model can
 * keep one detail triple per style (as Sony's PMCA controller does in its
 * own backup) or one triple for all, and can grey out the style while a
 * Picture Effect is on. */
public final class CaptureBaseLookTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}

    static final String COLORS="standard,vivid,neutral,clear,deep,light,portrait,landscape,sunset,night,red-leaves,mono,sepia";
    static final String EFFECTS="off,toy-camera,pop-color,posterization,retro-photo,soft-high-key,part-color,rough-mono,soft-focus,hdr-art,richtone-mono,miniature,illust,watercolor";

    static final class Camera implements CaptureBaseLook.Driver {
        final Map<String,String> values=new LinkedHashMap<String,String>();
        /** Per-style detail triples, when the body keeps them. */
        final Map<String,int[]> slots=new HashMap<String,int[]>();
        boolean perStyleSlots,effectInhibitsStyle=true,refuseColor,refuseRestoreColor,monoNoSaturation=true;
        boolean refuseSlotRestore,failReadOnce,failReadAfterColor;
        int dieAfterWrite,dieAfterDetail;
        Store verifyJournal;
        int reads,writes;
        final StringBuilder trace=new StringBuilder();
        Camera put(String key,String value){values.put(key,value);return this;}
        static Camera a6300(){
            return new Camera().put("color-mode","standard").put("color-mode-values",COLORS)
                .put("contrast","0").put("min-contrast","-3").put("max-contrast","3")
                .put("saturation","0").put("min-saturation","-3").put("max-saturation","3")
                .put("sharpness","0").put("min-sharpness","-3").put("max-sharpness","3")
                .put("picture-effect","off").put("picture-effect-values",EFFECTS)
                .put("dro-mode","auto").put("dro-level","1").put("pro-color-mode","pro-vivid");
        }
        /** The A7R report: 黑白 with contrast +2. */
        static Camera monoPlus2(boolean perStyle){
            Camera c=a6300();c.values.remove("pro-color-mode");c.perStyleSlots=perStyle;
            c.put("color-mode","mono").put("contrast","2");
            if(perStyle){c.slots.put("standard",new int[]{1,0,-1});c.slots.put("mono",new int[]{2,0,0});}
            return c;
        }
        int[] triple(){return new int[]{Integer.parseInt(values.get("contrast")),Integer.parseInt(values.get("saturation")),Integer.parseInt(values.get("sharpness"))};}
        void load(int[] t){values.put("contrast",""+t[0]);values.put("saturation",""+t[1]);values.put("sharpness",""+t[2]);}
        public Map<String,String> read()throws IOException{
            if(failReadOnce){failReadOnce=false;throw new IOException("read failed after camera mutation");}
            return new LinkedHashMap<String,String>(values);
        }
        void mutationDone(){
            if(dieAfterWrite==writes)throw new ProcessDeath();
        }
        public void write(Map<String,String> patch){writes++;values.putAll(patch);}
        public void setColorMode(String mode){
            writes++;trace.append("color=").append(mode).append(' ');
            if(refuseColor)return; // silently ignored, as an inhibited setting
            if(refuseRestoreColor&&!"standard".equals(mode))return;
            if(effectInhibitsStyle&&!"off".equals(values.get("picture-effect")))return;
            if(!Arrays.asList(values.get("color-mode-values").split(",")).contains(mode))throw new RuntimeException("bad color mode");
            if(perStyleSlots){slots.put(values.get("color-mode"),triple());int[] t=slots.get(mode);load(t==null?new int[]{0,0,0}:t);}
            values.put("color-mode",mode);
            if(failReadAfterColor){failReadOnce=true;failReadAfterColor=false;}
            mutationDone();
        }
        public void setStyleDetails(Map<String,Integer> details){
            writes++;trace.append("details=").append(details).append(' ');
            if(verifyJournal!=null&&"standard".equals(values.get("color-mode"))&&details.containsValue(Integer.valueOf(0)))
                check("1".equals(verifyJournal.original.get("standard.contrast"))&&"-1".equals(verifyJournal.original.get("standard.sharpness")),
                    "complete slot in journal before zeroing");
            if(refuseSlotRestore&&"standard".equals(values.get("color-mode"))&&details.containsValue(Integer.valueOf(1)))return;
            int written=0;
            for(Map.Entry<String,Integer> e:details.entrySet()){
                String k=e.getKey();int v=e.getValue().intValue();
                if(values.get("min-"+k)==null)throw new RuntimeException("no "+k);
                if(v<Integer.parseInt(values.get("min-"+k))||v>Integer.parseInt(values.get("max-"+k)))throw new RuntimeException("range "+k);
                if(k.equals("saturation")&&monoNoSaturation&&("mono".equals(values.get("color-mode"))||"sepia".equals(values.get("color-mode"))))continue;
                values.put(k,Integer.toString(v));
                if(perStyleSlots)slots.put(values.get("color-mode"),triple());
                if(++written==dieAfterDetail)throw new ProcessDeath();
            }
            mutationDone();
        }
        public void setPictureEffect(String effect){
            writes++;trace.append("effect=").append(effect).append(' ');
            if(!Arrays.asList(values.get("picture-effect-values").split(",")).contains(effect))throw new RuntimeException("bad effect");
            values.put("picture-effect",effect);
            mutationDone();
        }
    }
    static final class Log implements CaptureBaseLook.Log {
        final StringBuilder text=new StringBuilder();
        public void log(String name,String detail){text.append(name).append(' ').append(detail).append('\n');}
    }
    static final class ProcessDeath extends Error {}
    static final class Store implements CaptureBaseLook.Store {
        Map<String,String> original,left,requested;
        int saves,rejectFrom=Integer.MAX_VALUE;
        public boolean save(Map<String,String> o,Map<String,String> l,Map<String,String> r){
            if(++saves>=rejectFrom)return false;
            original=o==null?null:NativeSettings.decode(NativeSettings.encode(o));
            left=l==null?null:NativeSettings.decode(NativeSettings.encode(l));
            requested=r==null?null:NativeSettings.decode(NativeSettings.encode(r));
            return true;
        }
        NativeSettings.Pending pending(){
            return NativeSettings.Pending.decode(NativeSettings.encode(original),NativeSettings.encode(left));
        }
    }
    /** Repository source, or null where it is absent (the API10 emulator run). */
    static String source(String path)throws IOException{
        File f=new File(path);if(!f.isFile())return null;
        FileInputStream in=new FileInputStream(f);
        try{ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;while((n=in.read(b))>0)out.write(b,0,n);return out.toString("UTF-8");}
        finally{in.close();}
    }
    /** What the activity keeps on disk after a session opened: native record and what the app left. */
    static NativeSettings.Pending persisted(CaptureBaseLook b,Camera c)throws IOException{
        return NativeSettings.Pending.decode(NativeSettings.encode(b.original()),NativeSettings.encode(b.left(c.read())));
    }

    public static void main(String[] args)throws Exception{
        // ---- setting: default standard, two values, carried by Intent -------------
        check(CaptureBaseLook.mode(null).equals("standard")&&CaptureBaseLook.mode("junk").equals("standard")&&CaptureBaseLook.mode("follow").equals("follow"),"default 标准");
        check(CaptureBaseLook.next("standard").equals("follow")&&CaptureBaseLook.next("follow").equals("standard")&&CaptureBaseLook.next(null).equals("follow"),"two values cycle");
        check(CaptureBaseLook.modeLabel(null).equals("标准")&&CaptureBaseLook.modeLabel("follow").equals("跟随相机"),"labels");
        check(CaptureBaseLook.modeDetail("standard").contains("LUT 色彩准确")&&CaptureBaseLook.modeDetail("follow").contains("叠加"),"details");
        check(CaptureBaseLook.OPTIONS.equals(UiMotion.OPTIONS),"拍摄底色 lives in ui_options with 界面动效");
        check(!CaptureBaseLook.EXTRA.equals(UiMotion.EXTRA_ENABLED)&&CaptureBaseLook.EXTRA.equals("capture_base"),"own Intent extra");
        check(Arrays.asList(LibraryHome.SETTINGS).contains("拍摄底色"),"MENU → 应用设置 lists 拍摄底色");
        String library=source("android/app/LibraryActivity.java"),capture=source("android/capture/PreJpegProbeActivity.java");
        if(library==null||capture==null)System.out.println("CaptureBaseLookTest: activity sources absent, wiring checks skipped");
        else{
            check(library.contains(".putExtra(CaptureBaseLook.EXTRA,captureBase())"),"LUT library passes 拍摄底色 into the capture Intent");
            check(library.contains("getSharedPreferences(CaptureBaseLook.OPTIONS,0).getString(CaptureBaseLook.OPTION_KEY,null)"),"LUT library reads the saved setting");
            check(library.contains("row.equals(\"拍摄底色\")){cycleCaptureBase()"),"centre key cycles the setting");
            check(capture.contains("CaptureBaseLook.mode(getIntent().getStringExtra(CaptureBaseLook.EXTRA))"),"capture process reads the extra (missing = 标准)");
            // Entry after ManualExposure.open, before the preview session; exit before the exposure restore.
            int exposureOpen=capture.indexOf("exposure.open(ManualExposure.Memory.decode"),baseOpen=capture.indexOf("captureBase.open(baseMode");
            int baseClose=capture.indexOf("captureBase.close("),exposureClose=capture.indexOf("exposure.close(");
            int previewClose=capture.indexOf("isolationPreview.close();event(\"isolation_closed\"");
            check(exposureOpen>0&&baseOpen>exposureOpen,"entry after ManualExposure.open");
            check(previewClose>0&&baseClose>previewClose&&exposureClose>baseClose,"exit after the preview baseline, before the exposure restore");
            check(capture.indexOf("camera.setPreviewDisplay(holder);camera.startPreview()")>capture.indexOf("openControls();"),"controls (and the base) open before the preview starts, so before snapshot()");
        }

        // ---- Picture Profile bodies: hint only where PP exists --------------------------
        for(String m:new String[]{"ILCE-6300","ILCE-6500","ILCE-7M2","ILCE-7RM2","ILCE-7S","ILCE-7SM2","DSC-RX100M3","DSC-RX100M4","DSC-RX100M5","DSC-RX100M5A","DSC-RX10M2","DSC-RX10M3"})
            check(CaptureBaseLook.pictureProfileBody(m),"PP body "+m);
        for(String m:new String[]{"ILCE-7R","ILCE-7","ILCE-6000","ILCE-5000","ILCE-5100","NEX-5R","NEX-5T","NEX-6","DSC-HX60V","DSC-HX400V","DSC-HX90V","DSC-WX500","DSC-RX1RM2","ScalarA",null})
            check(!CaptureBaseLook.pictureProfileBody(m),"no PP hint on "+m);

        // ---- labels: Sony's own names ------------------------------------------------------
        check(CaptureBaseLook.colorLabel("mono").equals("黑白")&&CaptureBaseLook.colorLabel("sepia").equals("棕褐色")&&CaptureBaseLook.colorLabel("vivid").equals("生动")
            &&CaptureBaseLook.colorLabel("deep").equals("深色")&&CaptureBaseLook.colorLabel("x-new").equals("x-new"),"style labels");
        check(CaptureBaseLook.effectLabel("richtone-mono").equals("丰富色调黑白")&&CaptureBaseLook.effectLabel("retro-photo").equals("复古照片")
            &&CaptureBaseLook.effectLabel("off").equals("关"),"effect labels");

        // ---- A6300 already neutral: nothing written, nothing to restore -------------
        {
            Camera c=Camera.a6300();Log log=new Log();Store store=new Store();
            CaptureBaseLook b=new CaptureBaseLook(c,log);
            check(b.open(null,null,store)&&b.owned()&&c.writes==0,"neutral body: no writes "+c.trace);
            check(b.notice().equals(""),"no notice when nothing changed: "+b.notice());
            int reads=c.reads;
            b.close();check(c.reads==reads&&c.writes==0,"neutral close does no camera I/O "+c.trace);
            check(c.values.get("dro-mode").equals("auto")&&c.values.get("pro-color-mode").equals("pro-vivid"),"DRO and pro-color-mode untouched");
        }

        // ---- 黑白 + 对比度 +2: standard for the session, style before details on exit ----
        for(boolean perStyle:new boolean[]{true,false}){
            Camera c=Camera.monoPlus2(perStyle);Log log=new Log();Store store=new Store();
            CaptureBaseLook b=new CaptureBaseLook(c,log);
            check(b.open("standard",null,store),"open");
            check(c.values.get("color-mode").equals("standard")&&c.values.get("contrast").equals("0")&&c.values.get("saturation").equals("0")&&c.values.get("sharpness").equals("0"),
                "standard 0/0/0 for the session ("+perStyle+") "+c.values);
            check(store.saves>=2&&"mono".equals(store.original.get("color-mode"))&&"2".equals(store.original.get("contrast"))&&"standard".equals(store.left.get("color-mode")),
                "record persisted before the first write "+store.original+" "+store.left);
            check(b.notice().equals("创意风格 黑白 → 标准"),"notice: "+b.notice());
            check(b.followHint().equals(""),"no follow hint in 标准");
            Map<String,String> rec=b.original();
            check(rec.get("color-mode").equals("mono")&&rec.get("contrast").equals("2"),"record: user's look "+rec);
            if(perStyle)check("1".equals(rec.get("standard.contrast"))&&"-1".equals(rec.get("standard.sharpness"))&&"0".equals(rec.get("standard.saturation")),"standard slot recorded "+rec);
            check(!b.left(c.read()).containsKey("standard.contrast")&&b.left(c.read()).get("color-mode").equals("standard"),"left without slot keys");
            c.trace.setLength(0);
            b.close();
            check(c.values.get("color-mode").equals("mono")&&c.values.get("contrast").equals("2")&&c.values.get("saturation").equals("0")&&c.values.get("sharpness").equals("0"),
                "黑白 +2 back ("+perStyle+") "+c.values);
            String t=c.trace.toString();
            int color=t.indexOf("color=mono");
            check(color>=0,"style restored "+t);
            // Any detail write for the user's style comes after the style.
            int lastDetails=t.lastIndexOf("details=");
            check(lastDetails>color&&t.substring(lastDetails).contains("contrast=2"),"user's details written after the style: "+t);
            if(perStyle){
                check(t.indexOf("details={contrast=1, sharpness=-1}")>=0&&t.indexOf("details={contrast=1, sharpness=-1}")<color,"standard slot put back while in standard, before the style: "+t);
                check(Arrays.equals(c.slots.get("standard"),new int[]{1,0,-1}),"标准 own details not damaged "+Arrays.toString(c.slots.get("standard")));
            }
            check(b.original()!=null&&!b.owned(),"record readable after close for the activity");
            check(log.text.indexOf("capture_base_close")>=0&&log.text.indexOf("failed=[]")>=0,"close logged "+log.text);
        }

        // ---- standard with contrast +2: details to 0, back on exit -----------------------
        {
            Camera c=Camera.a6300().put("contrast","2").put("sharpness","-1");
            CaptureBaseLook b=new CaptureBaseLook(c,new Log());b.open("standard",null,null);
            check(c.values.get("contrast").equals("0")&&c.values.get("sharpness").equals("0"),"details zeroed");
            check(b.notice().equals("创意风格细项 → 0"),"notice "+b.notice());
            b.close();check(c.values.get("contrast").equals("2")&&c.values.get("sharpness").equals("-1"),"details back "+c.values);
        }

        // ---- Picture Effects: richtone-mono, retro-photo ... off and back ------------------
        for(String effect:new String[]{"richtone-mono","retro-photo","toy-camera","rough-mono","soft-focus","miniature"}){
            Camera c=Camera.a6300().put("picture-effect",effect).put("color-mode","vivid");
            CaptureBaseLook b=new CaptureBaseLook(c,new Log());b.open("standard",null,null);
            check(c.values.get("picture-effect").equals("off")&&c.values.get("color-mode").equals("standard"),"effect off first, then style ("+effect+") "+c.trace);
            check(c.trace.indexOf("effect=off")<c.trace.indexOf("color=standard"),"effect before style "+c.trace);
            check(b.notice().contains("照片效果 "+CaptureBaseLook.effectLabel(effect)+" → 关")&&b.notice().contains("创意风格 生动 → 标准"),"notice "+b.notice());
            c.trace.setLength(0);b.close();
            check(c.values.get("picture-effect").equals(effect)&&c.values.get("color-mode").equals("vivid"),"effect and style back "+c.values);
            check(c.trace.indexOf("color=vivid")<c.trace.indexOf("effect="+effect),"style before effect on exit "+c.trace);
        }

        // ---- process killed / battery pulled: next session recognises the leftovers ----
        for(boolean perStyle:new boolean[]{true,false}){
            Camera c=Camera.monoPlus2(perStyle).put("picture-effect","richtone-mono");
            CaptureBaseLook first=new CaptureBaseLook(c,new Log());first.open("standard",null,null);
            NativeSettings.Pending pending=persisted(first,c);
            // No close: the process died. The camera still holds the app's look.
            check(c.values.get("color-mode").equals("standard")&&c.values.get("picture-effect").equals("off"),"leftovers");
            Log log=new Log();
            CaptureBaseLook second=new CaptureBaseLook(c,log);second.open("standard",pending,null);
            check(log.text.indexOf("capture_base_native_recovered")>=0,"recovered logged "+log.text);
            check(second.original().get("color-mode").equals("mono")&&second.original().get("contrast").equals("2")&&second.original().get("picture-effect").equals("richtone-mono"),
                "adopted user's look "+second.original());
            check(second.notice().contains("创意风格 黑白 → 标准")&&second.notice().contains("照片效果 丰富色调黑白 → 关"),"notice after recovery "+second.notice());
            second.close();
            check(c.values.get("color-mode").equals("mono")&&c.values.get("contrast").equals("2")&&c.values.get("picture-effect").equals("richtone-mono"),"user's look back ("+perStyle+") "+c.values);
            if(perStyle)check(Arrays.equals(c.slots.get("standard"),new int[]{1,0,-1}),"standard slot from the record "+Arrays.toString(c.slots.get("standard")));
        }
        // ---- leftovers the user changed since on the native camera are kept -------------
        {
            Camera c=Camera.monoPlus2(false);
            CaptureBaseLook first=new CaptureBaseLook(c,new Log());first.open("standard",null,null);
            NativeSettings.Pending pending=persisted(first,c);
            c.put("color-mode","vivid"); // set on the native camera after the crash
            CaptureBaseLook second=new CaptureBaseLook(c,new Log());second.open("standard",pending,null);
            check(second.original().get("color-mode").equals("vivid"),"native change wins "+second.original());
            second.close();check(c.values.get("color-mode").equals("vivid"),"vivid kept");
        }

        // ---- 跟随相机: nothing written, a hint, leftovers still recovered ------------------
        {
            Camera c=Camera.monoPlus2(false).put("picture-effect","retro-photo");
            CaptureBaseLook b=new CaptureBaseLook(c,new Log());
            check(b.open("follow",null,null)&&!b.owned()&&c.writes==0,"follow writes nothing "+c.trace);
            check(b.original()==null&&b.notice().equals(""),"follow owns nothing");
            check(b.followHint().contains("创意风格「黑白」")&&b.followHint().contains("照片效果「复古照片」")&&b.followHint().contains("拍摄底色"),"follow hint "+b.followHint());
            b.close();check(c.writes==0,"follow close writes nothing");
            Camera neutral=Camera.a6300();CaptureBaseLook n=new CaptureBaseLook(neutral,new Log());n.open("follow",null,null);
            check(n.followHint().equals(""),"no hint for a neutral camera");
        }
        {
            Camera c=Camera.monoPlus2(true);
            CaptureBaseLook first=new CaptureBaseLook(c,new Log());first.open("standard",null,null);
            NativeSettings.Pending pending=persisted(first,c);
            CaptureBaseLook follow=new CaptureBaseLook(c,new Log());follow.open("follow",pending,null);
            check(c.values.get("color-mode").equals("mono")&&c.values.get("contrast").equals("2")&&follow.pendingSettled()&&!follow.owned(),
                "follow puts the leftovers back at once "+c.values);
            check(Arrays.equals(c.slots.get("standard"),new int[]{1,0,-1}),"standard slot restored in follow recovery");
            check(follow.followHint().contains("黑白"),"follow hint after recovery");
        }

        // ---- missing capabilities: skipped, never thrown ------------------------------------
        {
            // No sharpness limits (modelled NEX / unknown body): sharpness untouched.
            Camera c=Camera.monoPlus2(false).put("sharpness","2");c.values.remove("min-sharpness");c.values.remove("max-sharpness");
            CaptureBaseLook b=new CaptureBaseLook(c,new Log());b.open("standard",null,null);
            check(c.values.get("sharpness").equals("2")&&c.values.get("contrast").equals("0")&&!b.original().containsKey("sharpness"),"sharpness skipped "+c.values);
            b.close();check(c.values.get("color-mode").equals("mono")&&c.values.get("contrast").equals("2"),"restored");
        }
        {
            // No picture-effect-values: only the style.
            Camera c=Camera.monoPlus2(false).put("picture-effect","toy-camera");c.values.remove("picture-effect-values");c.effectInhibitsStyle=false;
            CaptureBaseLook b=new CaptureBaseLook(c,new Log());b.open("standard",null,null);
            check(c.values.get("picture-effect").equals("toy-camera")&&c.values.get("color-mode").equals("standard")&&!b.original().containsKey("picture-effect"),"effect skipped");
            b.close();
        }
        {
            // A style list without standard: only the effect.
            Camera c=Camera.a6300().put("color-mode-values","vivid,mono").put("color-mode","mono").put("picture-effect","pop-color");
            CaptureBaseLook b=new CaptureBaseLook(c,new Log());b.open("standard",null,null);
            check(c.values.get("color-mode").equals("mono")&&c.values.get("picture-effect").equals("off")&&!b.original().containsKey("color-mode"),"style skipped "+c.values);
            b.close();check(c.values.get("picture-effect").equals("pop-color"),"effect back");
        }
        {
            // Neither part: open false, nothing written.
            Camera c=new Camera().put("scene-mode","program-auto");Log log=new Log();
            CaptureBaseLook b=new CaptureBaseLook(c,log);
            check(!b.open("standard",null,null)&&c.writes==0&&log.text.indexOf("capture_base_unavailable")>=0,"no keys: unavailable");
            check(b.original()==null&&b.notice().equals(""),"nothing owned");
            b.close();
        }

        // ---- refused style write: user's details untouched, explained ----------------------
        {
            Camera c=Camera.monoPlus2(false);c.refuseColor=true;
            CaptureBaseLook b=new CaptureBaseLook(c,new Log());b.open("standard",null,null);
            check(c.values.get("color-mode").equals("mono")&&c.values.get("contrast").equals("2"),"refused style keeps mono +2 (details not zeroed) "+c.values);
            check(b.notice().contains("相机未接受标准风格")&&b.notice().contains("黑白"),"refusal explained "+b.notice());
            b.close();check(c.values.get("contrast").equals("2"),"nothing to put back");
        }
        // ---- restore refused: close reports, record stays for the next session ------------
        {
            Camera c=Camera.monoPlus2(false);
            CaptureBaseLook b=new CaptureBaseLook(c,new Log());b.open("standard",null,null);
            c.refuseRestoreColor=true;
            boolean threw=false;try{b.close();}catch(IOException e){threw=e.getMessage().contains("color-mode");}
            check(threw,"restore mismatch reported");
            check(b.original()!=null&&b.original().get("color-mode").equals("mono"),"record kept for the activity");
            // The next session (camera now accepts it) recognises the leftovers.
            NativeSettings.Pending pending=NativeSettings.Pending.decode(NativeSettings.encode(b.original()),NativeSettings.encode(b.left(c.read())));
            c.refuseRestoreColor=false;
            CaptureBaseLook next=new CaptureBaseLook(c,new Log());next.open("standard",pending,null);next.close();
            check(c.values.get("color-mode").equals("mono")&&c.values.get("contrast").equals("2"),"restored by the next session "+c.values);
        }
        // ---- 黑白 / 棕褐色 ignore saturation: not a restore failure -----------------------------
        {
            Camera c=Camera.a6300().put("color-mode","sepia").put("saturation","1");
            CaptureBaseLook b=new CaptureBaseLook(c,new Log());b.open("standard",null,null);
            check(c.values.get("saturation").equals("0"),"saturation zeroed in standard");
            b.close(); // the body refuses saturation in sepia: tolerated
            check(c.values.get("color-mode").equals("sepia"),"sepia back");
        }
        // ---- the record survives NativeSettings encoding -----------------------------------
        {
            Camera c=Camera.monoPlus2(true).put("contrast","-2");c.slots.put("mono",new int[]{-2,0,0});
            CaptureBaseLook b=new CaptureBaseLook(c,new Log());b.open("standard",null,null);
            Map<String,String> back=NativeSettings.decode(NativeSettings.encode(b.original()));
            check(back.equals(b.original()),"negative values and slot keys are valid tokens "+back);
            b.close();
        }
        recoveryBoundaries();
        System.out.println("CaptureBaseLookTest passed");
    }
    private static void recoveryBoundaries()throws Exception{
        Camera camera=Camera.monoPlus2(true).put("picture-effect","pop-color");
        Store store=new Store();
        store.rejectFrom=1;
        CaptureBaseLook base=new CaptureBaseLook(camera,new Log());
        base.open("standard",null,store);
        check(camera.writes==0&&!base.owned(),"failed initial commit does not mutate camera");

        camera=Camera.monoPlus2(true);
        store=new Store();
        store.rejectFrom=2;
        base=new CaptureBaseLook(camera,new Log());
        base.open("standard",null,store);
        check(camera.writes==1&&camera.values.get("contrast").equals("1")&&base.owned(),"rejecting the slot commit leaves its values intact");
        store.rejectFrom=Integer.MAX_VALUE;
        base.close();
        check("mono".equals(camera.values.get("color-mode"))&&store.pending()==null,"close recovers the earlier style switch");

        for(int failAt=1;failAt<=3;failAt++){
            camera=Camera.monoPlus2(true).put("picture-effect","pop-color");
            store=new Store();
            camera.verifyJournal=store;
            if(failAt==3)camera.dieAfterDetail=1;else camera.dieAfterWrite=failAt;
            try{
                new CaptureBaseLook(camera,new Log()).open("standard",null,store);
                throw new AssertionError("expected interruption "+failAt);
            }catch(ProcessDeath expected){}
            camera.dieAfterWrite=0;camera.dieAfterDetail=0;camera.verifyJournal=null;
            CaptureBaseLook restarted=new CaptureBaseLook(camera,new Log());
            restarted.open("follow",store.pending(),store.requested,store);
            check("mono".equals(camera.values.get("color-mode"))&&"2".equals(camera.values.get("contrast"))
                &&"pop-color".equals(camera.values.get("picture-effect"))&&store.pending()==null,"recover transition "+failAt+" "+camera.trace);
            check(Arrays.equals(camera.slots.get("standard"),new int[]{1,0,-1}),"standard slot survives interruption "+failAt);
        }

        camera=Camera.monoPlus2(true);
        store=new Store();
        camera.failReadAfterColor=true;
        base=new CaptureBaseLook(camera,new Log());
        try{
            base.open("standard",null,store);
            throw new AssertionError("expected read failure");
        }catch(IOException expected){check(base.owned(),"failed read after style write retains owner");}
        base.close();
        check("mono".equals(camera.values.get("color-mode"))&&store.pending()==null,"same object restored after failed read");

        camera=Camera.monoPlus2(true);
        store=new Store();
        base=new CaptureBaseLook(camera,new Log());
        base.open("standard",null,store);
        camera.refuseSlotRestore=true;
        try{
            base.close();
            throw new AssertionError("expected slot restore failure");
        }catch(IOException expected){check(expected.getMessage().contains("standard.contrast"),"slot mismatch reported "+expected);}
        check("standard".equals(camera.values.get("color-mode"))&&store.pending()!=null,"retain context and record for retry");
        camera.refuseSlotRestore=false;
        new CaptureBaseLook(camera,new Log()).open("follow",store.pending(),store.requested,store);
        check("mono".equals(camera.values.get("color-mode"))&&store.pending()==null
            &&Arrays.equals(camera.slots.get("standard"),new int[]{1,0,-1}),"verified slot recovery on retry");
    }

}

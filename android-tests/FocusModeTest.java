package io.github.englandlobster.lutcamera;

import com.sony.scalar.sysutil.ScalarInput;
import com.sony.scalar.sysutil.ScalarProperties;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Focus mode across bodies: who decides the mode, what is remembered, and
 * what the native camera gets back. Values as real bodies report them. */
public final class FocusModeTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}

    static final class Log implements FocusControls.Log {
        final List<String> lines=new ArrayList<String>();
        public void log(String name,String detail){lines.add(name+" "+detail);}
        boolean has(String part){for(String l:lines)if(l.contains(part))return true;return false;}
    }
    /** Lens metadata as CameraEx.getLensInfo returns it. */
    public static final class LensInfo {
        public String LensType,PhaseShiftSensor;
        LensInfo(String type,String sensor){LensType=type;PhaseShiftSensor=sensor;}
    }
    public static final class Body {
        LensInfo lens;
        Body(LensInfo lens){this.lens=lens;}
        public LensInfo getLensInfo(){return lens;}
    }
    static ManualExposureTest.Camera camera(String mode,String af){
        ManualExposureTest.Camera c=new ManualExposureTest.Camera("program-auto");
        c.values.put("focus-mode-values","manual,auto,dmf");c.values.put("af-mode-values","af-a,af-s,af-c");
        c.values.put("focus-mode",mode);c.values.put("af-mode",af);
        return c;
    }
    static FocusControls open(ManualExposureTest.Camera c,Log log,String memory)throws Exception{
        FocusControls f=new FocusControls(c,log);f.open(FocusControls.Memory.decode(memory));return f;
    }
    static String mode(ManualExposureTest.Camera c){return c.values.get("focus-mode")+"/"+c.values.get("af-mode");}

    public static void main(String[] args)throws Exception{
        untouched();remembered();refusals();restore();recovery();bodies();dial();lens();external();inputs();
        System.out.println("FocusModeTest passed: untouched default, memory, refusals, restore order, crash recovery, dial and wheel bodies, lenses, outside changes, input probes");
    }

    /** Nobody who leaves the row alone gets a mode written, now or later. */
    private static void untouched()throws Exception{
        ManualExposureTest.Camera c=camera("auto","af-c");
        FocusControls f=open(c,null,null);
        check(c.modeWrites==0&&"af-c".equals(f.focusMode()),"opening writes no mode");
        String memory=f.memory().encode();
        check(!memory.contains("mode="),"an untouched mode is not remembered: "+memory);
        f.close(true);
        check(c.modeWrites==0,"closing writes no mode, even after a scene change");
        // The lens is switched to MF meanwhile: theirs to switch back.
        f=open(c,null,memory);f.setFace(false);c.values.put("focus-mode","manual");f.close(true);
        check(c.modeWrites==0&&"manual/af-c".equals(mode(c)),"a mode this app never set is not put back");
        // The user changes the native camera between two sessions.
        c.values.put("focus-mode","manual");
        f=open(c,null,memory);
        check(c.modeWrites==0&&f.isManual(),"the native change is kept");
        f.setFace(false);f.close();
        check(c.modeWrites==0&&"manual/af-c".equals(mode(c)),"other focus settings do not touch the mode");
    }

    private static void remembered()throws Exception{
        ManualExposureTest.Camera c=camera("auto","af-s");
        FocusControls f=open(c,null,null);
        f.setFocusMode("dmf");String memory=f.memory().encode();
        check(memory.contains("mode=dmf;"),"a picked mode is remembered");
        f.close();check("auto/af-s".equals(mode(c)),"native mode back");
        f=open(c,null,memory);check(f.isDmf(),"and used next time");
        // Read back differently by the camera later on: the pick stays.
        c.values.put("focus-mode","manual");f.refreshSensor();
        check(f.isManual()&&f.memory().encode().contains("mode=dmf;"),"a lens switched to MF is not a pick");
        f.close();check("auto/af-s".equals(mode(c)),"native mode back again");
        check(FocusControls.Memory.decode("mode=neighbor;").mode==null&&FocusControls.Memory.decode("mode=x y;").mode==null,"only known modes are remembered");
    }

    private static void refusals()throws Exception{
        Log log=new Log();
        ManualExposureTest.Camera c=camera("manual","af-s");c.rejectFocusModes.add("auto");c.rejectFocusModes.add("dmf");
        FocusControls f=open(c,log,"mode=dmf;face=off;");
        check(f.isManual()&&!f.face()&&log.has("focus_restore_skipped mode"),"a refused remembered mode does not stop the session");
        check(f.memory().encode().contains("mode=dmf;"),"it stays remembered for a lens that takes it");
        boolean refused=false;
        try{f.setFocusMode("af-s");}catch(java.io.IOException e){refused=e.getMessage().contains("AF-S");}
        check(refused&&f.isManual()&&!f.focusModes().contains("af-s"),"refusal reported, shown mode is the camera's");
        check(f.memory().encode().contains("mode=dmf;"),"a refused pick is not remembered");
        f.refreshSensor();
        check(f.focusModes().contains("af-s"),"offered again when settings reopen: the lens may have changed");
        f.close();
        check("manual/af-s".equals(mode(c)),"unchanged");
        // Accepted without effect.
        c=camera("auto","af-s");c.ignoreFocusModes=true;f=open(c,null,null);refused=false;
        try{f.setFocusMode("dmf");}catch(java.io.IOException e){refused=true;}
        check(refused&&"af-s".equals(f.focusMode()),"a silent refusal is noticed by readback");
        f.close();
        // A body that lists nothing.
        c=camera(null,null);for(String k:new String[]{"focus-mode","af-mode","focus-mode-values","af-mode-values"})c.values.remove(k);
        f=open(c,null,"mode=dmf;");
        check(!f.modeSelectable()&&!f.showsMode()&&!f.isManual()&&c.modeWrites==0,"no keys: no row, no label, no write");
        f.refreshSensor();f.close();check(c.modeWrites==0,"nothing to restore");
    }

    private static void restore()throws Exception{
        // A lens switched to MF refuses the mode; area and face still go back.
        Log log=new Log();
        ManualExposureTest.Camera c=camera("auto","af-c");c.values.put("focus-area-type","multi");c.values.put("face-detection-mode","auto");
        FocusControls f=open(c,log,null);
        f.setFocusMode("af-s");f.setArea("center");f.setFace(false);
        c.values.put("focus-mode","manual");c.rejectFocusModes.add("auto");
        boolean differs=false;
        try{f.close();}catch(java.io.IOException e){differs=e.getMessage().contains("focus-mode");}
        check(differs&&"multi".equals(c.values.get("focus-area-type"))&&"auto".equals(c.values.get("face-detection-mode")),
            "each part restored on its own "+c.values.get("focus-area-type")+" "+c.values.get("face-detection-mode"));
        // Native MF keeps its AF setting too, although MF hides it.
        c=camera("manual","af-c");c.values.put("focus-area-type","multi");c.rejectAreaInMf=true;
        f=open(c,null,null);
        f.setFocusMode("af-s");f.setArea("center");f.setFocusMode("manual");
        f.close();
        check("manual/af-c".equals(mode(c))&&"multi".equals(c.values.get("focus-area-type")),"AF-C under native MF is back: "+mode(c)+" "+c.values.get("focus-area-type"));
        c=camera("dmf","af-c");f=open(c,null,null);f.setFocusMode("af-s");f.close();
        check("dmf/af-c".equals(mode(c)),"native DMF "+mode(c));
        c=camera("auto","af-a");f=open(c,null,null);f.setFocusMode("manual");f.close();
        check("auto/af-a".equals(mode(c)),"native AF-A "+mode(c));
    }

    private static void recovery()throws Exception{
        // The process died in DMF: the next session gives the native mode back.
        ManualExposureTest.Camera c=camera("auto","af-c");
        FocusControls f=open(c,null,null);
        Map<String,String> nativeValues=f.original();
        f.setFocusMode("dmf");Map<String,String> left=NativeSettings.project(c.read(),nativeValues.keySet());
        FocusControls next=new FocusControls(c,null);
        next.open(new FocusControls.Memory(),new NativeSettings.Pending(nativeValues,left));
        next.close();
        check("auto/af-c".equals(mode(c)),"recovered "+mode(c));
        // Set to MF on the native camera after the crash: that is the user's.
        c.values.put("focus-mode","manual");
        next=new FocusControls(c,null);next.open(new FocusControls.Memory(),new NativeSettings.Pending(nativeValues,left));next.close();
        check("manual/af-c".equals(mode(c)),"a later native change wins");
    }

    private static void bodies()throws Exception{
        // HX60: no focus ring, the rear wheel focuses in the native camera.
        ManualExposureTest.Camera c=camera("auto","af-s");c.values.put("af-mode-values","af-s,af-c");
        FocusControls f=new FocusControls(c,null);f.body(false,true);f.open(FocusControls.Memory.decode("mode=manual;"));
        check(f.focusModes().equals(Arrays.asList("af-s","af-c"))&&c.modeWrites==0,"MF would leave no way to focus: "+f.focusModes());
        f.close();
        c.values.put("focus-mode","manual");
        f=new FocusControls(c,null);f.body(false,true);f.open(new FocusControls.Memory());
        check(f.focusModes().equals(Arrays.asList("af-s","af-c","manual"))&&f.isManual(),"native MF is shown and can be left");
        f.setFocusMode("af-s");f.close();check("manual/af-s".equals(mode(c)),"and is back afterwards");
        // Sony's semi-manual mode has a name but is not offered.
        c.values.put("focus-mode","neighbor");c.values.put("focus-mode-values","auto,manual,neighbor");
        f=new FocusControls(c,null);f.body(false,true);f.open(new FocusControls.Memory());
        check("SMF".equals(FocusControls.modeLabel(f.focusMode()))&&f.focusModes().equals(Arrays.asList("af-s","af-c")),"semi-manual "+f.focusModes());
        f.setFocusMode("af-c");f.close();check("neighbor/af-s".equals(mode(c)),"semi-manual back "+mode(c));
        // Bodies without AF-A (A7, RX1R II) never show it.
        c=camera("auto","af-s");c.values.put("af-mode-values","af-s,af-c");f=open(c,null,"mode=af-a;");
        check(f.focusModes().equals(Arrays.asList("af-s","af-c","dmf","manual"))&&c.modeWrites==0,"AF-A not offered "+f.focusModes());
        f.close();
    }

    private static void dial()throws Exception{
        ManualExposureTest.Camera c=camera("auto","af-s");Log log=new Log();
        FocusControls f=new FocusControls(c,log);f.body(true,false);f.open(FocusControls.Memory.decode("mode=dmf;"));
        check(c.modeWrites==0&&!f.modeSelectable()&&f.showsMode()&&"af-s".equals(f.focusMode()),"the dial decides, nothing remembered is applied");
        f.followDial("manual");
        check(f.isManual()&&"manual".equals(c.values.get("focus-mode"))&&c.modeWrites==1,"turned to MF");
        check("manual".equals(f.original().get("focus-mode")),"which is now the native setting");
        f.followDial("manual");check(c.modeWrites==1,"already there");
        f.close(true);check("manual/af-s".equals(mode(c))&&c.modeWrites==1,"exit leaves the dial's mode");
        // A camera that follows the dial by itself needs no write.
        c=camera("auto","af-s");f=new FocusControls(c,null);f.body(true,false);f.open(new FocusControls.Memory());
        c.values.put("focus-mode","dmf");f.followDial("dmf");
        check(f.isDmf()&&c.modeWrites==0,"followed without a write");f.close();
        // An older record must not beat the dial.
        c=camera("dmf","af-s");f=new FocusControls(c,null);f.body(true,false);
        f.open(new FocusControls.Memory(),new NativeSettings.Pending(NativeSettings.decode("focus-mode=auto;"),NativeSettings.decode("focus-mode=dmf;")));
        f.close();check("dmf".equals(c.values.get("focus-mode")),"stale record ignored");
        // A refused write reports and shows the camera's mode.
        c=camera("auto","af-s");c.rejectFocusModes.add("manual");f=new FocusControls(c,null);f.body(true,false);f.open(new FocusControls.Memory());
        boolean failed=false;try{f.followDial("manual");}catch(RuntimeException e){failed=true;}
        check(failed&&"af-s".equals(f.focusMode()),"refused position");f.close();
        FocusControls plain=open(camera("auto","af-s"),null,null);plain.followDial("manual");
        check("af-s".equals(plain.focusMode()),"no dial, no effect");plain.close();
    }

    private static void lens()throws Exception{
        // A manual lens without contacts: getLensInfo answers null.
        ManualExposureTest.Camera c=camera("manual","af-s");Log log=new Log();
        FocusControls f=new FocusControls(c,log,new FocusCameraInfo(new Body(null),log),-1,FocusTarget.NORMAL_VIEW);
        f.open(FocusControls.Memory.decode("mode=af-c;"));
        check(f.isManual()&&c.modeWrites==0&&log.has("mode_no_lens"),"AF is not forced on a manual lens");
        check(f.memory().encode().contains("mode=af-c;"),"and stays remembered for an AF lens");
        f.close();
        c=camera("auto","af-s");
        f=new FocusControls(c,null,new FocusCameraInfo(new Body(null),null),-1,FocusTarget.NORMAL_VIEW);
        f.open(FocusControls.Memory.decode("mode=manual;"));check(f.isManual(),"remembered MF still applies");f.close();
        // No such method: unknown, not absent.
        c=camera("auto","af-s");
        f=new FocusControls(c,null,new FocusCameraInfo(new Object(),null),-1,FocusTarget.NORMAL_VIEW);
        f.open(FocusControls.Memory.decode("mode=dmf;"));check(f.isDmf()&&!f.phaseSensor(),"unknown lens keeps the pick");f.close();
        c=camera("manual","af-s");
        f=new FocusControls(c,null,new FocusCameraInfo(new Body(new LensInfo("A-mount","15Points")),null),-1,FocusTarget.NORMAL_VIEW);
        f.open(new FocusControls.Memory());check(f.phaseSensor(),"LA-EA2/EA4 phase sensor");f.close();
    }

    private static void external()throws Exception{
        ManualExposureTest.Camera c=camera("auto","af-s");FocusControls f=open(c,null,null);
        check(!f.modeDiffers("auto","af-s")&&f.modeDiffers("manual","af-s")&&f.modeDiffers("auto","af-c")&&!f.modeDiffers(null,null),"compares without the camera");
        f.close();check(!f.modeDiffers("manual","af-s"),"nothing after close");
        check(FocusControls.modeChange(new int[]{6,2})&&FocusControls.modeChange(new int[]{8})&&!FocusControls.modeChange(new int[]{6,9})
            &&!FocusControls.modeChange(null)&&!FocusControls.modeChange("2"),"only focus mode changes are looked at");
    }

    private static void inputs(){
        ScalarProperties.ints.clear();
        check(!CameraInputs.flag(CameraInputs.MF_OPERATION),"platform 1.x: property missing");
        ScalarProperties.ints.put(CameraInputs.MF_OPERATION,Integer.valueOf(0));check(!CameraInputs.flag(CameraInputs.MF_OPERATION),"0");
        ScalarProperties.ints.put(CameraInputs.MF_OPERATION,Integer.valueOf(1));check(CameraInputs.flag(CameraInputs.MF_OPERATION),"1");
        ScalarProperties.ints.clear();
        ScalarInput.focusDial=null;ScalarInput.s1=null;
        check(!CameraInputs.hasFocusDial()&&CameraInputs.focusDialMode()==null&&CameraInputs.halfPressed()==null,"camera would not say");
        ScalarInput.focusDial=new ScalarInput.KeyStatus(0,598);check(!CameraInputs.hasFocusDial()&&CameraInputs.focusDialMode()==null,"no dial");
        int[] positions={598,599,600,601,646,0};String[] modes={"manual","af-c","af-s","af-a","dmf",null};
        for(int i=0;i<positions.length;i++){
            ScalarInput.focusDial=new ScalarInput.KeyStatus(1,positions[i]);
            check(CameraInputs.hasFocusDial()&&(modes[i]==null?CameraInputs.focusDialMode()==null:modes[i].equals(CameraInputs.focusDialMode())),"position "+positions[i]);
        }
        ScalarInput.focusDial=null;
        for(int code:new int[]{597,598,599,600,601,646})check(CameraInputs.focusDialKey(code),"dial key "+code);
        for(int code:new int[]{0,589,595,596,602,516,645})check(!CameraInputs.focusDialKey(code),"other key "+code);
        ScalarInput.s1=new ScalarInput.KeyStatus(1,1);check(CameraInputs.halfPressed().booleanValue(),"half-pressed");
        ScalarInput.s1=new ScalarInput.KeyStatus(1,0);check(!CameraInputs.halfPressed().booleanValue(),"released");
        ScalarInput.s1=null;
    }
}

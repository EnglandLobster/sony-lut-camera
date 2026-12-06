package io.github.englandlobster.lutcamera;

import static io.github.englandlobster.lutcamera.Pf1ShutterProtocol.Step.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Shutter protocol per hardware layer (Pf1ShutterProtocol), release-lock
 * journal (ReleaseLockTracker) and review control (PictureReviewHold). The
 * session below replays the call order PreJpegProbeActivity makes, against a
 * recording camera, the way Picture Effect+ does it on PF API < 3. */
public final class Pf1ShutterProtocolTest {
    private static void check(boolean result,String context){
        if(!result)throw new AssertionError(context);
    }
    private static final String V140="140|1.03",V141="141|1.03",FW104="140|1.04";

    public static void main(String[] args)throws Exception{
        platformLayers();
        directSuccess();
        directFallbackToSoftware();
        rememberedModeAndUpgrades();
        noFalseSwitch();
        releaseLockJournal();
        pictureReview();
        System.out.println("PASS Pf1ShutterProtocolTest (27 bodies, PE+ direct and software shutter, fallback, memory, release lock, review)");
    }

    // ---- 27 bodies: 24 HW>=2 unchanged, 3 HW==1 on the PE+ protocol ----
    private static void platformLayers(){
        // docs/compatibility/firmware-sources.json (as HalfPressFocusTest).
        String[][] bodies={
            {"NEX-5R","1.1"},{"NEX-5T","1.1"},{"NEX-6","1.1"},
            {"ILCE-5000","2.3"},{"ILCE-5100","2.7"},{"ILCE-6000","2.4"},
            {"ILCE-6300","2.15"},{"ILCE-6500","2.17"},
            {"ILCE-7","2.3"},{"ILCE-7M2","2.10"},{"ILCE-7R","2.3"},
            {"ILCE-7RM2","2.14"},{"ILCE-7S","2.6"},{"ILCE-7SM2","2.14"},
            {"DSC-HX60","2.4"},{"DSC-HX60V","2.4"},{"DSC-HX90","2.13"},
            {"DSC-HX90V","2.13"},{"DSC-HX400","2.4"},{"DSC-HX400V","2.4"},
            {"DSC-RX1RM2","2.14"},{"DSC-RX10M2","2.14"},{"DSC-RX10M3","2.15"},
            {"DSC-RX100M3","2.6"},{"DSC-RX100M4","2.14"},{"DSC-RX100M5","2.16"},
            {"DSC-WX500","2.13"}
        };
        check(bodies.length==27,"all supported bodies");
        int pf1=0,pf2=0;
        for(String[] body:bodies){
            boolean expected=body[0].startsWith("NEX-");
            // Whatever is remembered, HW>=2 ignores it; a model name is never read.
            for(String[] memory:new String[][]{{null,null},{V140,null},{null,V140}}){
                Pf1ShutterProtocol p=Pf1ShutterProtocol.select(body[1],V140,memory[0],memory[1]);
                check(p.pf1==expected,body[0]+" layer");
                if(expected)checkPf1Direct(p,body[0],memory);
                else checkShipped(p,body[0]);
            }
            if(expected)pf1++;else pf2++;
        }
        check(pf1==3&&pf2==24,"3 HW==1 bodies, 24 HW>=2 bodies");
        // Unread or malformed platform: shipped behaviour.
        for(String v:new String[]{null,"","1","x.y","0.1","-1.1","1."})
            checkShipped(Pf1ShutterProtocol.select(v,V140,V140,null),"platform "+v);
        checkShipped(Pf1ShutterProtocol.unknown(),"before prepare");
        check(Pf1ShutterProtocol.pf1("1.0")&&Pf1ShutterProtocol.pf1("1.1"),"NEX initial and current firmware");
        check(Pf1ShutterProtocol.memoryKey(140,"1.03").equals(V140),"memory key");
        check(Pf1ShutterProtocol.memoryKey(140,null).equals("140|unknown"),"memory key without firmware");
    }
    /** HW>=2: exactly the v0.12.1-beta.4 calls. */
    private static void checkShipped(Pf1ShutterProtocol p,String body){
        check(!p.pf1,body+" not PF1");
        check(p.mode()==Pf1ShutterProtocol.Mode.DIRECT,body+" DirectShutter");
        check(!p.previewAtOpen()&&p.inheritSetting()==null&&!p.targetMedia(),body+" open options unchanged");
        check(!p.previewNoticeOptional()&&!p.originalColourOnly(),body+" preview path unchanged");
        check(p.autoReleaseLock(),body+" AUTO_RELEASE_LOCK");
        check(p.shutterStart().equals(Arrays.asList(START_DIRECT,UNLOCK)),body+" start then unlock, no review control");
        check(p.unlockAfterCancel()&&p.unlockForNextShot()&&p.holdsShutterForGallery(),body+" unlocks unchanged");
        check(p.unlockBeforeRelease(true,false)&&!p.unlockBeforeRelease(false,true),body+" release unlock follows the stop");
        check(p.shutterLive(true)&&!p.shutterLive(false),body+" live with DirectShutter");
        check(p.s2Down()==null&&p.s2Up()==null,body+" keys stay with DirectShutter");
        check(p.exposed()==null,body+" nothing remembered");
        check(!p.canceled(true,true),body+" no switch on a cancel");
        check(p.exitSteps().isEmpty(),body+" no exit steps");
    }
    private static void checkPf1Direct(Pf1ShutterProtocol p,String body,String[] memory){
        boolean software=V140.equals(memory[0]);
        check(p.mode()==(software?Pf1ShutterProtocol.Mode.SOFTWARE:Pf1ShutterProtocol.Mode.DIRECT),body+" remembered mode "+Arrays.toString(memory));
        check(p.previewAtOpen()&&Boolean.FALSE.equals(p.inheritSetting())&&p.targetMedia(),body+" PE+ open options");
        check(p.previewNoticeOptional()&&p.originalColourOnly(),body+" PE+ preview path");
        if(software)check(p.shutterStart().equals(Arrays.asList(REVIEW_OFF)),body+" software: review control only");
        else check(p.shutterStart().equals(Arrays.asList(REVIEW_OFF,START_DIRECT)),body+" direct: review control, start, no unlock");
    }

    // ---- recording camera, replays PreJpegProbeActivity's order ----
    static final class Camera {
        final List<String> calls=new ArrayList<String>();
        final ReleaseLockTracker locks=new ReleaseLockTracker();
        boolean directRunning;
        void lock(boolean lock,String site){locks.call(lock,site);calls.add(lock?"lock":"unlock");}
        void open(Pf1ShutterProtocol p){
            calls.add("open preview="+p.previewAtOpen()+" inherit="+p.inheritSetting()+" target="+p.targetMedia());
            calls.add("sequence.open");locks.opened();locks.registered(p.autoReleaseLock());
            calls.add("register defaults auto="+p.autoReleaseLock());lock(false,"default_unlock");
            calls.add("register configured auto="+p.autoReleaseLock());lock(false,"configured_unlock");
            for(Pf1ShutterProtocol.Step step:p.shutterStart()){
                if(step==REVIEW_OFF)calls.add("review 0");
                else if(step==START_DIRECT){calls.add("startDirectShutter");directRunning=true;}
                else if(step==UNLOCK)lock(false,"after_start_direct");
            }
        }
        /** S2 down in READY. */
        void press(Pf1ShutterProtocol p){
            Pf1ShutterProtocol.Step step=p.s2Down();
            if(step==TAKE_PICTURE)calls.add("burstableTakePicture");
            else check(step==null&&directRunning,"direct press needs DirectShutter");
        }
        void release(Pf1ShutterProtocol p){
            if(p.s2Up()==CANCEL_TAKE)calls.add("cancelTakePicture");
        }
        /** onShutter(0) then onShutterSequence; then rearm. */
        String shot(Pf1ShutterProtocol p){
            String remembered=p.exposed();locks.exposure();
            calls.add("raw");
            if(p.unlockForNextShot())lock(false,"next_shot");
            return remembered;
        }
        /** onShutter(1): returns true when the switch starts. */
        boolean canceled(Pf1ShutterProtocol p,boolean firmware,boolean fullPress){
            boolean change=p.canceled(firmware,fullPress);
            if(!change&&p.unlockAfterCancel())lock(false,"cancel");
            return change;
        }
        String switchShutter(Pf1ShutterProtocol p){
            check(p.switching(),"switch in progress");
            check(!p.shutterLive(directRunning),"no press reaches the camera while switching");
            check(p.s2Down()==null,"no take while switching");
            for(Pf1ShutterProtocol.Step step:Pf1ShutterProtocol.switchSteps()){
                switch(step){
                    case STOP_DIRECT:calls.add("stopDirectShutter");directRunning=false;break;
                    case RELEASE_SEQUENCE:calls.add("sequence.release");break;
                    case OPEN_SEQUENCE:calls.add("sequence.open");locks.opened();
                        locks.registered(Pf1ShutterProtocol.autoReleaseLock(Pf1ShutterProtocol.Mode.SOFTWARE));break;
                    case REGISTER_DEFAULTS:calls.add("register defaults auto="+Pf1ShutterProtocol.autoReleaseLock(Pf1ShutterProtocol.Mode.SOFTWARE));break;
                    case REGISTER_CONFIGURED:calls.add("register configured auto="+Pf1ShutterProtocol.autoReleaseLock(Pf1ShutterProtocol.Mode.SOFTWARE));break;
                    case UNLOCK:lock(false,"switch_unlock");break;
                    case REVIEW_OFF:break; // attached already
                    default:throw new AssertionError(step);
                }
            }
            return p.switched();
        }
        void close(Pf1ShutterProtocol p){
            for(Pf1ShutterProtocol.Step step:p.exitSteps()){
                if(step==CANCEL_TAKE)calls.add("cancelTakePicture");
                else if(step==REVIEW_RESTORE)calls.add("review restore");
            }
            boolean stopped=true;
            if(directRunning){lock(true,"handback_lock");calls.add("stopDirectShutter");directRunning=false;}
            if(p.pf1?p.unlockBeforeRelease(stopped,locks.locked()):stopped)lock(false,"release");
            calls.add("sequence.release");calls.add("camera.release");
        }
        int count(String call){int n=0;for(String c:calls)if(c.equals(call))n++;return n;}
        int after(String marker,String call){
            int at=calls.indexOf(marker),n=0;
            for(int i=at+1;i<calls.size();i++){if(calls.get(i).equals(call))n++;}
            return n;
        }
    }

    /** HW==1 first layer: PE+ SpinalExecutor. No unlock after startDirectShutter;
     * a later cancel after a successful shot does not switch. */
    private static void directSuccess(){
        Pf1ShutterProtocol p=Pf1ShutterProtocol.select("1.1",V140,null,null);
        Camera c=new Camera();
        c.open(p);
        check(c.calls.get(0).equals("open preview=true inherit=false target=true"),"PE+ open options");
        check(c.calls.subList(1,c.calls.size()).equals(Arrays.asList("sequence.open","register defaults auto=true","unlock",
            "register configured auto=true","unlock","review 0","startDirectShutter")),"PE+ prepare order: "+c.calls);
        check(c.after("startDirectShutter","unlock")==0,"R1: no unlock after startDirectShutter");
        check(c.locks.unlocks()==2&&c.locks.locks()==0,"two unlocks as ImagingAdapterImpl + EffectProcess");
        c.press(p);
        check(p.shutterLive(true),"DirectShutter live");
        check("140|1.03".equals(c.shot(p)),"first exposure remembers DIRECT for this version");
        check(c.locks.unlocks()==3,"one enableNextCapture unlock per shot");
        check(c.shot(p)==null,"remembered once");
        c.press(p);
        check(!c.canceled(p,true,true),"a cancel after a shot never switches");
        check(p.mode()==Pf1ShutterProtocol.Mode.DIRECT&&c.locks.unlocks()==5,"cancel unlocks like enableNextCapture");
        c.close(p);
        check(c.count("review restore")==1&&c.count("cancelTakePicture")==0,"direct exit: review back, nothing to cancel");
        check(c.calls.subList(c.calls.size()-6,c.calls.size()).equals(Arrays.asList("review restore","lock","stopDirectShutter","unlock","sequence.release","camera.release")),
            "beta.4 handback kept: "+c.calls);
    }

    /** HW==1: no exposure, STATUS_CANCELED after a real full press → stop
     * DirectShutter → software shutter + CameraSequence; S2 take/cancel; RAW;
     * remembered; clean exit. */
    private static void directFallbackToSoftware(){
        Map<String,String> prefs=new HashMap<String,String>();
        Pf1ShutterProtocol p=Pf1ShutterProtocol.select("1.1",V140,prefs.get("software"),prefs.get("direct"));
        Camera c=new Camera();
        c.open(p);
        c.press(p);
        // An app-side withdrawal (no firmware cancel) or a cancel without a full press does not switch.
        check(!p.canceled(false,true)&&!p.canceled(true,false),"only a firmware cancel of a real full press");
        int unlocks=c.locks.unlocks();
        check(c.canceled(p,true,true),"first firmware cancel with nothing exposed switches");
        check(c.locks.unlocks()==unlocks,"the switch skips the DirectShutter unlock");
        check(!c.canceled(p,true,true),"a second cancel while switching does nothing");
        String remembered=c.switchShutter(p);
        prefs.put("software",remembered);
        check(V140.equals(remembered),"switch remembers SOFTWARE for this version and firmware");
        check(p.mode()==Pf1ShutterProtocol.Mode.SOFTWARE&&!p.switching(),"software mode after the switch");
        check(!c.directRunning&&p.shutterLive(false),"software shutter live without DirectShutter");
        int at=c.calls.indexOf("stopDirectShutter");
        check(c.calls.subList(at,at+7).equals(Arrays.asList("stopDirectShutter","sequence.release","sequence.open",
            "register defaults auto=false","unlock","register configured auto=false","unlock")),"executor change order: "+c.calls);
        check(!p.autoReleaseLock()&&!p.unlockAfterCancel()&&!p.unlockForNextShot(),"CaptureImagingAdapterImpl: isNeedReleaseLock=false");
        check(!p.holdsShutterForGallery(),"no DirectShutter to stop for the history");
        unlocks=c.locks.unlocks();
        // S2 down → burstableTakePicture; S2 up → cancelTakePicture; RAW → LUT pipeline.
        c.press(p);
        check(c.calls.get(c.calls.size()-1).equals("burstableTakePicture"),"S2 down takes");
        c.release(p);
        check(c.calls.get(c.calls.size()-1).equals("cancelTakePicture"),"S2 up cancels the take");
        c.release(p);
        check(c.count("cancelTakePicture")==1,"one cancel per take");
        check(c.shot(p)==null,"software exposure is not a DIRECT verification");
        check(c.locks.unlocks()==unlocks,"no unlock after a software shot");
        // A focus-priority cancel in software mode stays in software mode, no unlock.
        c.press(p);
        check(!c.canceled(p,true,true)&&c.locks.unlocks()==unlocks,"software cancel: no switch, no unlock");
        c.release(p);
        check(c.count("cancelTakePicture")==2,"cancel per take");
        // Exit with a take in flight: canceled, review restored, nothing locked so nothing unlocked.
        c.press(p);
        c.close(p);
        List<String> tail=c.calls.subList(c.calls.size()-5,c.calls.size());
        check(tail.equals(Arrays.asList("burstableTakePicture","cancelTakePicture","review restore","sequence.release","camera.release")),"software exit: "+tail);
        check(c.locks.locks()==0,"never locked in this session");
        check(c.after("sequence.open","lock")==0,"no lock on the software sequence");
        check(p.s2Up()==null,"exit cleared the pending take");
    }

    /** Remembered SOFTWARE opens straight into it; an app or firmware change starts over at DIRECT. */
    private static void rememberedModeAndUpgrades(){
        Pf1ShutterProtocol p=Pf1ShutterProtocol.select("1.1",V140,V140,null);
        check(p.softwareShutter(),"remembered software");
        Camera c=new Camera();c.open(p);
        check(c.calls.equals(Arrays.asList("open preview=true inherit=false target=true","sequence.open","register defaults auto=false","unlock",
            "register configured auto=false","unlock","review 0")),"software prepare: "+c.calls);
        check(c.count("startDirectShutter")==0,"no DirectShutter");
        check(!p.canceled(true,true),"no switch from software");
        check(Pf1ShutterProtocol.select("1.1",V141,V140,null).mode()==Pf1ShutterProtocol.Mode.DIRECT,"app upgrade retries DIRECT");
        check(Pf1ShutterProtocol.select("1.1",FW104,V140,null).mode()==Pf1ShutterProtocol.Mode.DIRECT,"firmware upgrade retries DIRECT");
        check(Pf1ShutterProtocol.select("1.1",V140,V140,V140).mode()==Pf1ShutterProtocol.Mode.DIRECT,"DIRECT verified wins");
        // After an upgrade the old memory is stale: the first-layer fallback is available again.
        Pf1ShutterProtocol upgraded=Pf1ShutterProtocol.select("1.1",V141,V140,V140);
        check(upgraded.canceled(true,true),"after an upgrade a first failed press can switch again");
        check(V141.equals(upgraded.switched()),"and remembers the new version");
    }

    /** Direct mode that has exposed, in this or an earlier session, never switches. */
    private static void noFalseSwitch(){
        Pf1ShutterProtocol p=Pf1ShutterProtocol.select("1.1",V140,null,V140);
        check(!p.canceled(true,true),"DIRECT verified earlier: a quick release is just a cancel");
        Pf1ShutterProtocol q=Pf1ShutterProtocol.select("1.1",V140,null,null);
        q.exposed();
        check(!q.canceled(true,true),"exposed this session: no switch");
        Pf1ShutterProtocol r=Pf1ShutterProtocol.select("1.1",V140,null,null);
        check(r.canceled(true,true),"switch armed");
        r.switchAbandoned();
        check(r.mode()==Pf1ShutterProtocol.Mode.DIRECT&&!r.switching()&&r.unlockAfterCancel(),"a stop that never confirms stays DIRECT");
        boolean threw=false;
        try{r.switched();}catch(IllegalStateException expected){threw=true;}
        check(threw,"switched only after canceled");
    }

    private static void releaseLockJournal(){
        ReleaseLockTracker t=new ReleaseLockTracker();
        t.opened();t.registered(true);
        check(!t.locked(),"open sequence unlocked");
        t.exposure();
        check(t.locked(),"AUTO_RELEASE_LOCK locks after an exposure");
        String detail=t.call(false,"next_shot");
        check(!t.locked()&&detail.equals("site=next_shot value=unlock locks=0 unlocks=1 sequence=1 auto_release_lock=true"),detail);
        t.call(true,"gallery_hold");
        check(t.locked(),"app lock");
        t.opened();t.registered(false);
        check(!t.locked(),"a new sequence starts unlocked");
        t.exposure();
        check(!t.locked(),"no AUTO_RELEASE_LOCK: an exposure does not lock");
        check(t.locks()==1&&t.unlocks()==1&&t.summary().startsWith("locks=1 unlocks=1 sequences=2"),t.summary());
    }

    private static void pictureReview()throws Exception{
        final int[] time={2};final List<String> calls=new ArrayList<String>();
        PictureReviewHold.Driver driver=new PictureReviewHold.Driver(){
            public int time(){return time[0];}
            public void set(int s){time[0]=s;calls.add("set "+s);}
            public void detach(){calls.add("detach");}
        };
        PictureReviewHold hold=new PictureReviewHold();
        check(hold.disable(driver,-1)==2&&time[0]==0,"review off, native 2 s kept");
        check(hold.attached(),"attached");
        check(hold.restore()&&time[0]==2&&calls.equals(Arrays.asList("set 0","set 2","detach")),"restored then detached: "+calls);
        check(!hold.restore(),"restore once");
        // A crashed session left 0: the remembered native time is what goes back.
        time[0]=0;calls.clear();
        PictureReviewHold again=new PictureReviewHold();
        check(again.disable(driver,5)==5&&calls.isEmpty(),"already 0: no write, pending 5 s kept");
        check(again.restore()&&time[0]==5,"pending native time restored");
        // Review already off natively: nothing written, still detached.
        time[0]=0;calls.clear();
        PictureReviewHold off=new PictureReviewHold();
        check(off.disable(driver,-1)==0&&!off.restore()&&calls.equals(Arrays.asList("detach")),"native off: only detach");
        // A body without getPictureReviewTime: nothing set, control still detached.
        final List<String> failing=new ArrayList<String>();
        PictureReviewHold broken=new PictureReviewHold();
        try{broken.disable(new PictureReviewHold.Driver(){
            public int time()throws Exception{throw new NoSuchMethodException("getPictureReviewTime");}
            public void set(int s){failing.add("set "+s);}
            public void detach(){failing.add("detach");}
        },-1);check(false,"time failure surfaces");}catch(NoSuchMethodException expected){}
        check(broken.attached()&&!broken.restore()&&failing.equals(Arrays.asList("detach")),"unknown native time: never written, detached: "+failing);
    }
}

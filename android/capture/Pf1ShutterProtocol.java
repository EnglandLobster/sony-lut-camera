package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Shutter protocol for one capture session, chosen by Sony's hardware layer
 * (PROP_VERSION_PLATFORM "HW.API", the HW part as Environment.getVersionOfHW).
 *
 * HW>=2 (24 bodies): exactly the protocol shipped up to v0.12.1-beta.4.
 *
 * HW==1 (NEX-5R/5T/6, Sony PF API < 3) follows Picture Effect+:
 * - DIRECT is SpinalExecutor + ImagingAdapterImpl. CameraEx opens with
 *   preview, inherit_setting=false and the target medium
 *   (ExecutorCreator.InitRunnable); AutoPictureReviewControl is attached
 *   before startDirectShutter (ShootingExecutor.prepare); after
 *   startDirectShutter the release lock is not touched again until a
 *   shutter result (ImagingAdapterImpl.enableNextCapture).
 * - SOFTWARE is NormalExecutor + CaptureImagingAdapterImpl + EffectProcess:
 *   no DirectShutter, CameraSequence registered without AUTO_RELEASE_LOCK
 *   (isNeedReleaseLock=false, so no unlock after a result either), S2 down
 *   calls burstableTakePicture and S2 up cancelTakePicture.
 * Switching DIRECT to SOFTWARE is Sony's executor change
 * (ExecutorCreator._myUpdateSequence): stop DirectShutter, release the
 * CameraSequence, open and register a new one.
 *
 * A HW==1 session starts DIRECT unless SOFTWARE is remembered for this app
 * version and camera firmware. Its first full press that the camera cancels
 * with nothing ever exposed switches it to SOFTWARE and remembers that. */
final class Pf1ShutterProtocol {
    enum Mode {
        DIRECT("direct"), SOFTWARE("software");
        final String label;
        Mode(String label){this.label=label;}
    }
    enum Step {
        /** Attach AutoPictureReviewControl with a review time of 0. */
        REVIEW_OFF,
        START_DIRECT,
        /** CameraSequence.setReleaseLock(false). */
        UNLOCK,
        /** Asynchronous; the following steps run on its acknowledgement. */
        STOP_DIRECT,
        RELEASE_SEQUENCE, OPEN_SEQUENCE,
        /** setShutterSequenceCallback with the mode's default options. */
        REGISTER_DEFAULTS,
        /** setShutterSequenceCallback with memory map, exposure and record counts. */
        REGISTER_CONFIGURED,
        /** CameraEx.burstableTakePicture (EffectProcess.takePicture). */
        TAKE_PICTURE,
        /** CameraEx.cancelTakePicture (NormalExecutor.myCancelTakePicture). */
        CANCEL_TAKE,
        /** Put the review time back and detach the control. */
        REVIEW_RESTORE
    }
    /** The only words a user sees about any of this. */
    static final String SWITCH_HINT="已自动切换兼容快门，请再按一次";
    static final String PREFERENCES="pf1_shutter",SOFTWARE_FOR="software_for",DIRECT_OK_FOR="direct_ok_for";

    final boolean pf1;
    /** App version code and camera firmware; a remembered mode holds only for this key. */
    final String key;
    private Mode mode;
    /** DIRECT has exposed on this body under this key, in this or an earlier session. */
    private boolean directVerified;
    private boolean exposed,switching,takePending;

    private Pf1ShutterProtocol(boolean pf1,String key,Mode mode,boolean directVerified){
        this.pf1=pf1;this.key=key;this.mode=mode;this.directVerified=directVerified;
    }
    static boolean pf1(String platformVersion){return HalfPressFocus.hardware(platformVersion)==1;}
    static String memoryKey(int versionCode,String firmware){
        return versionCode+"|"+(firmware==null||firmware.length()==0?"unknown":firmware);
    }
    /** The protocol of a body whose platform has not been read: HW>=2 behaviour. */
    static Pf1ShutterProtocol unknown(){return new Pf1ShutterProtocol(false,null,Mode.DIRECT,false);}
    /** softwareFor / directOkFor: the keys stored in {@link #PREFERENCES}, or null. */
    static Pf1ShutterProtocol select(String platformVersion,String key,String softwareFor,String directOkFor){
        if(!pf1(platformVersion))return new Pf1ShutterProtocol(false,key,Mode.DIRECT,false);
        boolean verified=key!=null&&key.equals(directOkFor);
        boolean software=!verified&&key!=null&&key.equals(softwareFor);
        return new Pf1ShutterProtocol(true,key,software?Mode.SOFTWARE:Mode.DIRECT,verified);
    }

    synchronized Mode mode(){return mode;}
    synchronized boolean softwareShutter(){return mode==Mode.SOFTWARE;}
    synchronized boolean switching(){return switching;}
    synchronized boolean exposedThisSession(){return exposed;}

    // ---- CameraEx.open (ExecutorCreator.InitRunnable, PF API < 3) ----
    /** OpenOptions.setPreview: true starts EE inside open(). */
    synchronized boolean previewAtOpen(){return pf1;}
    /** OpenOptions.setInheritSetting(false), or null to leave the default. */
    synchronized Boolean inheritSetting(){return pf1?Boolean.FALSE:null;}
    synchronized boolean targetMedia(){return pf1;}
    /** With EE started by open(), its PreviewStart notice can precede the
     * listener; Picture Effect+ never waits for it before registering. */
    synchronized boolean previewNoticeOptional(){return pf1;}
    /** HW==1 has only the original-colour viewfinder path (one shutter protocol). */
    synchronized boolean originalColourOnly(){return pf1;}

    // ---- CameraSequence registration ----
    static boolean autoReleaseLock(Mode mode){return mode==Mode.DIRECT;}
    synchronized boolean autoReleaseLock(){return autoReleaseLock(mode);}
    /** After the configured registration and its unlock: what makes the shutter live. */
    synchronized List<Step> shutterStart(){
        if(!pf1)return Collections.unmodifiableList(Arrays.asList(Step.START_DIRECT,Step.UNLOCK));
        if(mode==Mode.SOFTWARE)return Collections.singletonList(Step.REVIEW_OFF);
        return Collections.unmodifiableList(Arrays.asList(Step.REVIEW_OFF,Step.START_DIRECT));
    }
    /** ImagingAdapterImpl.enableNextCapture after STATUS_CANCELED / ERROR. */
    synchronized boolean unlockAfterCancel(){return mode==Mode.DIRECT;}
    /** ImagingAdapterImpl.enableNextCapture after the RAW is processed. */
    synchronized boolean unlockForNextShot(){return mode==Mode.DIRECT;}
    /** Gallery: DIRECT locks and stops the shutter; SOFTWARE fires only on a call. */
    synchronized boolean holdsShutterForGallery(){return mode==Mode.DIRECT;}
    /** Release before CameraSequence.release: SOFTWARE unlocks only what is locked. */
    synchronized boolean unlockBeforeRelease(boolean stopped,boolean locked){
        return mode==Mode.SOFTWARE?locked:stopped;
    }
    /** A half/full press can reach the camera now. */
    synchronized boolean shutterLive(boolean directRunning){
        if(switching)return false;
        return mode==Mode.SOFTWARE||directRunning;
    }

    // ---- keys (SOFTWARE only) ----
    /** S2 down in READY: the call this press makes, or null to leave it to DirectShutter. */
    synchronized Step s2Down(){
        if(mode!=Mode.SOFTWARE||switching)return null;
        takePending=true;return Step.TAKE_PICTURE;
    }
    /** S2 up: ShootingStateKeyHandler.releasedS2Key. */
    synchronized Step s2Up(){
        if(mode!=Mode.SOFTWARE||!takePending)return null;
        takePending=false;return Step.CANCEL_TAKE;
    }
    /** burstableTakePicture threw: nothing to cancel. */
    synchronized void takeFailed(){takePending=false;}

    // ---- results ----
    /** Shutter OK or RAW. Returns the key to remember as DIRECT-verified, once. */
    synchronized String exposed(){
        exposed=true;
        if(pf1&&mode==Mode.DIRECT&&!directVerified){directVerified=true;return key;}
        return null;
    }
    /** STATUS_CANCELED (firmwareCanceled) or an unfired press withdrawn by the
     * app. True starts the switch: the caller skips the DIRECT unlock and
     * runs {@link #switchSteps()}. */
    synchronized boolean canceled(boolean firmwareCanceled,boolean fullPress){
        if(!pf1||mode!=Mode.DIRECT||switching||exposed||directVerified||!firmwareCanceled||!fullPress)return false;
        switching=true;
        return true;
    }
    static List<Step> switchSteps(){
        return Collections.unmodifiableList(Arrays.asList(Step.STOP_DIRECT,Step.RELEASE_SEQUENCE,Step.OPEN_SEQUENCE,
            Step.REGISTER_DEFAULTS,Step.UNLOCK,Step.REGISTER_CONFIGURED,Step.UNLOCK,Step.REVIEW_OFF));
    }
    /** The new sequence is registered. Returns the key to remember as SOFTWARE. */
    synchronized String switched(){
        if(!switching)throw new IllegalStateException("no shutter switch in progress");
        switching=false;mode=Mode.SOFTWARE;takePending=false;
        return key;
    }
    /** DirectShutter did not stop: stay DIRECT for this session. */
    synchronized void switchAbandoned(){switching=false;}

    /** Close/pause, before the sequence and camera are released (ShootingState.onPause). */
    synchronized List<Step> exitSteps(){
        List<Step> steps=new ArrayList<Step>();
        if(mode==Mode.SOFTWARE)steps.add(Step.CANCEL_TAKE);
        takePending=false;
        if(pf1)steps.add(Step.REVIEW_RESTORE);
        return steps;
    }
    synchronized String describe(){
        return "pf1="+pf1+" mode="+mode.label+" key="+key+" direct_verified="+directVerified
            +" exposed="+exposed+" switching="+switching;
    }
}

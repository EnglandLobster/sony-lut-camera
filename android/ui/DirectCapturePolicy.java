package io.github.englandlobster.lutcamera;

/** 打开时直接拍摄 and 开机回到应用 (应用设置), without Android types so the
 * decisions are host-tested. Maintainer review of PR #12: direct entry must
 * stay in the LUT library when the last capture entry did not come back
 * normally (A7R 1.01 hung on entering capture; after a battery pull every
 * open would hang again). */
final class DirectCapturePolicy {
    private DirectCapturePolicy(){}
    /** Same preference file as 保存方式, read in the UI process only. */
    static final String DIRECT_CAPTURE="direct_capture",POWER_ON_RETURN="power_on_return";
    /** On: the point of the option is one press fewer and a shorter powered
     * start on small batteries; the entry guard below covers the hang case. */
    static final boolean DIRECT_DEFAULT=true;
    /** Off: a power-on return changes what the power switch does on every body. */
    static final boolean POWER_ON_DEFAULT=false;
    /** Capture process copy of the power-on return choice (it never reads prefs). */
    static final String EXTRA_POWER_ON="power_on_return";
    /** Sony's launch reason extra (AppRoot.onSystemReady in Sony's own apps):
     * the resume key name, ending in PON for a power-on and APO for a wake. */
    static final String EXTRA_BOOT_FACTOR="param_boot_factor";
    /** Why this open stays in the LUT library, or null to enter shooting.
     * unfinished: the state of a capture entry that never returned normally. */
    static String skipReason(boolean enabled,boolean startupFailed,String unfinished,boolean recoveryPending,boolean exiting,boolean inLibrary,boolean hasLut){
        if(!enabled)return "disabled";
        if(startupFailed)return "startup_failed";
        if(unfinished!=null)return "previous_capture_"+unfinished;
        if(recoveryPending)return "writes_pending";
        if(exiting)return "exiting";
        if(!inLibrary)return "not_library";
        if(!hasLut)return "no_lut";
        return null;
    }
    /** Resume keys sent with AppInfo. The APO keys return a woken camera to
     * this app; KEY_POWER_SLIDE_PON (in every Sony shooting app's
     * RESUME_KEYS_FOR_SHOOTING) also returns a power switch OFF → ON. */
    static String[] resumeKeys(boolean powerOn){
        String[] apo={"KEY_RELEASE_APO","KEY_PLAY_APO","KEY_MEDIA_INOUT_APO","KEY_LENS_APO","KEY_ACCESSORY_APO","KEY_DEDICATED_APO","KEY_POWER_APO"};
        if(!powerOn)return apo;
        String[] keys=new String[apo.length+1];keys[0]="KEY_POWER_SLIDE_PON";System.arraycopy(apo,0,keys,1,apo.length);return keys;
    }
    /** Power-on return only while the last capture entry came back: a body
     * that hangs in capture must not be sent back into the app at power-on. */
    static boolean powerOnReturn(boolean setting,boolean entryUnfinished){return setting&&!entryUnfinished;}
    static String bootKind(String factor){
        if(factor==null||factor.length()<3)return "launcher";
        return factor.endsWith("PON")?"power_on":factor.endsWith("APO")?"wake":"launcher";
    }
}

package io.github.englandlobster.lutcamera;

/** App-wide Quick Capture (极速抓拍) setting and viewfinder status-dot model.
 *
 * Off by default (standard developing animation + full-screen post-shot review).
 * When on (for single/RAW continuous product capture), the camera stays on the
 * live viewfinder without developing animation, review bitmap sampling, or
 * post-shot review screen, signaling capture state via a corner status dot:
 *   - Red   (STATUS_GRADING): shutter / develop / LUT grading in progress
 *   - Yellow (STATUS_SAVING): saving to SD / rearming live view
 *   - Green  (STATUS_READY):  ready for the next shutter press
 *
 * Stored in the shared ui_options preference file and read only by the library
 * process; the capture process receives the choice through its launch Intent
 * extra, never opening SharedPreferences (same process-isolation rule as
 * UiMotion and GradingMode). */
final class QuickCaptureMode {
    static final String OPTIONS=UiMotion.OPTIONS;
    static final String OPTION_QUICK="quick_capture";
    static final String EXTRA_QUICK="quick_capture";

    static final int STATUS_OFF=0;
    static final int STATUS_READY=1;
    static final int STATUS_GRADING=2;
    static final int STATUS_SAVING=3;

    static final int COLOR_READY=0xff4cd964;
    static final int COLOR_GRADING=0xffe5484d;
    static final int COLOR_SAVING=0xfff5c451;

    static String logValue(boolean quick){return quick?"quick":"standard";}

    /** Maps current capture state to the Quick Capture viewfinder status dot. */
    static int statusFor(boolean quickActive,CaptureProgress.Stage stage,boolean busy,boolean rearming){
        if(!quickActive)return STATUS_OFF;
        if(rearming)return STATUS_SAVING;
        if(!busy)return STATUS_READY;
        if(stage==CaptureProgress.Stage.SAVE)return STATUS_SAVING;
        return STATUS_GRADING;
    }

    /** Quick capture never enters the processing or review page, whose return
     * to live view would take down a page shown during a slow save ("error",
     * or "processing" after the 25 s notice). Without this check that page
     * stays over the viewfinder for every later shot.
     * @param leaving the page tells the user the session is ending */
    static boolean restoresLive(String mode,boolean leaving){return !leaving&&!"live".equals(mode);}

    static int dotColor(int status){
        switch(status){
            case STATUS_READY:return COLOR_READY;
            case STATUS_GRADING:return COLOR_GRADING;
            case STATUS_SAVING:return COLOR_SAVING;
            default:return 0;
        }
    }

    private QuickCaptureMode(){}
}

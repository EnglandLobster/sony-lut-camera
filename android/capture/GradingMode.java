package io.github.englandlobster.lutcamera;

/** 极速调色 (应用设置): preference file/key written by the LUT library and
 * the Intent extra carrying it into the capture process (never read directly
 * from SharedPreferences in :CAP, matching UiMotion / CaptureBaseLook).
 * Default: off (bit-exact lossless per-pixel grading). */
final class GradingMode {
    static final String OPTIONS=UiMotion.OPTIONS;
    static final String OPTION_FAST="fast_grading";
    static final String EXTRA_FAST="fast_grading";
    private GradingMode(){}

    static String logValue(boolean fast){return fast?"fast":"lossless";}
}

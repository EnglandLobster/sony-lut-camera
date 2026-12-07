package io.github.englandlobster.lutcamera;

/** UiKeys action identifiers without Android types, for host-tested logic. */
final class UiKeyActions {
    private UiKeyActions(){}
    static final int NONE=0,UP=1,DOWN=2,LEFT=3,RIGHT=4,OK=5,BACK=6,PLAY=7,FN=8;
    private static final int FN_KEY=520;
    static boolean fn(int key,int scan){return key==FN_KEY||scan==FN_KEY;}
    /** Sony delete (trash) key, ISV_KEY_DELETE in OpenMemories ScalarInput;
     * C4 on ILCE-7M2 4.01 sends it (PR #12, Tony Chen, 2026-11-23). */
    static final int DELETE=595;
    static boolean exit(int key,int scan){return key==DELETE||scan==DELETE;}
    /** Playback magnify on bodies without a zoom lever: the AEL / AF/MF key,
     * which carries Sony's playback-enlarge mark on alpha 7, A6000/A6300/A6500,
     * NEX-6 and RX1R II. ScalarInput ISV_KEY_AEL 532, ISV_KEY_AFMF 533 and
     * ISV_KEY_AEL_AFMF 638 (the AF/MF-AEL lever's button); the values are the
     * same in all 20 audited firmware ScalarInput.odex (638 absent on NEX).
     * The slide-switch states (589, 596) are positions, not presses. */
    static final int AEL=532,AFMF=533,AEL_AFMF=638;
    static boolean magnify(int key,int scan){return magnifyCode(key)||magnifyCode(scan);}
    private static boolean magnifyCode(int code){return code==AEL||code==AFMF||code==AEL_AFMF;}
}

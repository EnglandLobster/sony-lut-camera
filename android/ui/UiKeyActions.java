package io.github.englandlobster.lutcamera;

/** UiKeys action identifiers without Android types, for host-tested logic. */
final class UiKeyActions {
    private UiKeyActions(){}
    static final int NONE=0,UP=1,DOWN=2,LEFT=3,RIGHT=4,OK=5,BACK=6,PLAY=7;
    /** Sony delete (trash) key, ISV_KEY_DELETE in OpenMemories ScalarInput;
     * C4 on ILCE-7M2 4.01 sends it (PR #12, Tony Chen, 2026-11-23). */
    static final int DELETE=595;
    static boolean exit(int key,int scan){return key==DELETE||scan==DELETE;}
}

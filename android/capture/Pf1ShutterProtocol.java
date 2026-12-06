package io.github.englandlobster.lutcamera;

/** UI-thread state for cameras whose shooting service owns the JPEG.
 * The hardware component of Sony's HW.API property selects the path. */
final class Pf1ShutterProtocol {
    enum Path { NATIVE_JPEG, RAW_SEQUENCE }

    static Path path(String version) {
        return HalfPressFocus.hardware(version)==1?Path.NATIVE_JPEG:Path.RAW_SEQUENCE;
    }

    private enum Mode { DIRECT, STOPPING, SOFTWARE }
    private Mode mode=Mode.DIRECT;
    private boolean directExposed, softwarePending;

    boolean switching(){return mode==Mode.STOPPING;}
    boolean software(){return mode==Mode.SOFTWARE;}
    boolean live(boolean directRunning){return software()||(!switching()&&directRunning);}

    static boolean qualifiesCancellation(long sincePressMs,String focusMode,boolean focusConfirmed){
        return sincePressMs>=1000||"manual".equals(focusMode)||focusConfirmed;
    }

    /** Only an actual S2 cancellation can move a session off DirectShutter. */
    boolean canceled(boolean fullPress, boolean qualified) {
        if(mode!=Mode.DIRECT||directExposed||!fullPress||!qualified)return false;
        mode=Mode.STOPPING;
        return true;
    }

    /** Returns true once, when the stop acknowledgement permits the retry. */
    boolean stopped() {
        if(!switching())return false;
        mode=Mode.SOFTWARE;
        return true;
    }

    boolean take() {
        if(!software()||softwarePending)return false;
        softwarePending=true;
        return true;
    }

    void exposed() {
        if(!software()) {
            directExposed=true;
            mode=Mode.DIRECT; // A late success supersedes the cancellation.
        }
        takeEnded();
    }

    boolean takeEnded() {
        boolean wasPending=softwarePending;
        softwarePending=false;
        return wasPending;
    }
}

package io.github.englandlobster.lutcamera;

/** Opens the capture camera in steps, one UI message each, so the loading card
 * can be drawn in between. Keys and lifecycle events may arrive between two
 * steps, so each step first asks whether the session is ending: no camera call
 * may follow MENU, a pause, a lost surface or a failure. What the earlier
 * steps opened is released and restored by the session's close(), which
 * handles a partly opened camera as it does a failed one.
 *
 * Pure Java with no Android types: the host tests run it. */
final class CaptureOpenSteps {
    /** Steps on the card, from 1. PREPARE (LUT and memory map) comes before
     * and SEQUENCE (RAW registration) after the ones run here. */
    static final int PREPARE=1,CAMERA=2,FORMAT=3,CONTROLS=4,PREVIEW=5,SEQUENCE=6,SHOWN=6;
    interface Host {
        /** The session is closed, closing, leaving, paused or failed. */
        boolean stopped();
        void run(int step)throws Exception;
        void show(int step);
        void post(Runnable next);
        /** Stopped before step {@code next}; called once. */
        void interrupted(int next);
        void failed(Throwable error);
    }
    private final Host host;private int step;
    CaptureOpenSteps(Host host){this.host=host;}
    void start(){next(CAMERA);}
    private void next(int value){step=value;host.show(value);host.post(run);}
    private final Runnable run=new Runnable(){public void run(){
        if(host.stopped()){host.interrupted(step);return;}
        try{host.run(step);}catch(Throwable e){host.failed(e);return;}
        if(step==PREVIEW)return;
        // A step may itself have ended the session.
        if(host.stopped()){host.interrupted(step+1);return;}
        next(step+1);
    }};
}

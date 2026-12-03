package io.github.englandlobster.lutcamera;

/** Sony's power-zoom lever: 610 tele and 611 wide while held, 645 when the
 * lever returns to centre (AppRoot.USER_KEYCODE; BetterManual reads the same
 * codes). Pure: the Activity supplies time and runs the delayed stop.
 *
 * A flick shorter than {@link #MIN_RUN_MS} keeps the drive running until the
 * Activity posts {@link #release}'s delay, so a tap still moves the lens. */
final class ZoomControl {
    static final int NONE=0,TELE=1,WIDE=-1,RELEASE=2;
    static final int MIN_RUN_MS=250;
    /** Safety stop if the lever's release never arrives (a stuck lens motor
     * cannot be stopped by the app after that). RX100 V covers 24-70 mm in
     * well under a second at maximum speed. */
    static final int MAX_RUN_MS=5000;
    /** CameraEx.ZOOM_DIRECTION_TELE/WIDE. */
    static final int DIRECTION_TELE=0,DIRECTION_WIDE=1;

    interface Drive{
        /** Sony ParametersModifier.getMaxZoomSpeed(); 0 without power zoom. */
        int maxSpeed();
        void start(int direction,int speed)throws Exception;
        void stop()throws Exception;
    }
    interface Log { void log(String name,String detail); }

    private final Drive drive;
    private final Log log;
    private final int speed;
    private boolean running;
    private int lever=NONE;
    private long started;

    ZoomControl(Drive drive,Log log){
        this.drive=drive;this.log=log;
        int max=drive.maxSpeed();
        speed=max>0?max:0;
    }

    /** Whether the app drives this body's zoom lever. Sony's own shooting
     * app reads ScalarProperties "device.zoom.lever" (1: present); that wins
     * when readable. API10 bodies may not have it: then only a fixed-lens
     * DSC- with power zoom. getMaxZoomSpeed alone is not a lever: an A6300
     * with the 16-50 PZ kit lens reports 8 (results/a6300-settings-20261101),
     * and its lens lever stays with the camera. */
    static boolean leverBody(Boolean zoomLever,int maxZoomSpeed,String model){
        if(zoomLever!=null)return zoomLever.booleanValue();
        return maxZoomSpeed>0&&fixedLens(model);
    }
    /** The lens ring is a camera setting (zoom, focus, ...) only on fixed-lens
     * DSC- bodies; RX100 V with the ring on zoom changed aperture and focal
     * length at once (user report 2026-12-01). Independent of power zoom. */
    static boolean cameraOwnsRing(boolean ringReported,String model){return ringReported&&fixedLens(model);}
    /** The focal-length readout (ZoomGauge) is read-only, so it follows the
     * optics, not the lever: any body whose lens reports power zoom
     * (getMaxZoomSpeed()>0), e.g. an A6300 with the E PZ 16-50 mm whose lens
     * lever stays with the camera. Sony's own ZoomBar shows under the same
     * power-zoom condition. */
    static boolean gauge(int maxZoomSpeed){return maxZoomSpeed>0;}
    static boolean fixedLens(String model){return model!=null&&model.toUpperCase(java.util.Locale.US).startsWith("DSC-");}

    static int key(int code){
        switch(code){
            case 610:return TELE;
            case 611:return WIDE;
            case 645:return RELEASE;
            default:return NONE;
        }
    }
    static String name(int value){return value==TELE?"tele":value==WIDE?"wide":value==RELEASE?"release":"none";}

    boolean available(){return speed>0;}
    boolean running(){return running;}
    int speed(){return speed;}

    /** Lever held: starts the drive, replacing the other direction. */
    void press(int value,long now)throws Exception{
        if(value!=TELE&&value!=WIDE)return;
        if(running&&lever==value)return;
        if(running)stop(now,"switch");
        drive.start(value==TELE?DIRECTION_TELE:DIRECTION_WIDE,speed);
        running=true;lever=value;started=now;
        log.log("zoom_lever",name(value)+" speed="+speed);
    }

    /** @return milliseconds the Activity should wait before {@link #stopNow},
     * 0 to stop now. Keeps a flick visible. */
    long release(long now){
        if(!running)return 0;
        long held=Math.max(0,now-started);
        return held>=MIN_RUN_MS?0:MIN_RUN_MS-held;
    }

    void stopNow(long now)throws Exception{stop(now,"released");}

    /** The drive stops first; only a confirmed stop changes the state, so a
     * failed stop leaves running() true and the next stop (lever, other key,
     * MAX_RUN_MS safety) tries again. */
    private void stop(long now,String why)throws Exception{
        if(!running)return;
        long held=Math.max(0,now-started);
        try{drive.stop();}
        catch(Exception e){log.log("zoom_stop_failed",name(lever)+" held_ms="+held+" why="+why+" "+e);throw e;}
        running=false;
        log.log("zoom_stop",name(lever)+" held_ms="+held+" why="+why);
        lever=NONE;
    }
}

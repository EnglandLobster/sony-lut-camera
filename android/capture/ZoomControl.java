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

    private void stop(long now,String why)throws Exception{
        if(!running)return;
        running=false;
        long held=Math.max(0,now-started);
        drive.stop();
        log.log("zoom_stop",name(lever)+" held_ms="+held+" why="+why);
        lever=NONE;
    }
}

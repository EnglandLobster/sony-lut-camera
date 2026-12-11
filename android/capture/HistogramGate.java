package io.github.englandlobster.lutcamera;

/** When the live histogram listener is registered, and how often its data
 * is drawn. Pure: the capture screen supplies its state.
 *
 * Native DirectShutter owns half and full press. As in Sony's app,
 * registration lasts through a shot and the HUD ignores data until live
 * view returns. History, DISP, disabling it, and session exit clear it. */
final class HistogramGate {
    /** At most one live update per interval (~5 per second). */
    static final long INTERVAL_MS=200;
    /** Remembered in viewfinder_controls. */
    static final String PREFERENCE="histogram";
    /** The owner's request (2026-12-01): Sony screens make exposure hard to judge. */
    static final boolean DEFAULT_ENABLED=true;

    private long last;private boolean primed;
    private int accepted,dropped;

    /** Throttle: true when an update arriving at now should be used. */
    boolean accept(long now){
        if(primed&&now>=last&&now-last<INTERVAL_MS){dropped++;return false;}
        primed=true;last=now;accepted++;return true;
    }
    /** After re-registering, the first update is used at once. */
    void reset(){primed=false;}
    int accepted(){return accepted;}
    int dropped(){return dropped;}

    static boolean decode(String value){
        if("on".equals(value))return true;
        if("off".equals(value))return false;
        return DEFAULT_ENABLED;
    }
    static String encode(boolean enabled){return enabled?"on":"off";}

    /**
     * @param enabled user setting
     * @param supported camera advertises preview-analize-supported and the
     *        listener API resolved; false after any failure
     * @param sessionOpen camera open, screen active, not failed
     * @param infoVisible DISP shows information (pure view hides it)
     * @param galleryOpen the history is shown over the camera
     * @param idleLive live view shown, gate READY, no review on screen
     * @param registered the listener is registered now
     */
    static boolean wanted(boolean enabled,boolean supported,boolean sessionOpen,boolean infoVisible,boolean galleryOpen,
            boolean idleLive,boolean registered){
        if(!enabled||!supported||!sessionOpen||!infoVisible||galleryOpen)return false;
        return registered||idleLive;
    }
    /** Whether arriving data is used: only over an idle live view. The ISO
     * and white balance lists keep it, so a previewed value shows its effect. */
    static boolean drawn(boolean enabled,boolean infoVisible,boolean idleLive){
        return enabled&&infoVisible&&idleLive;
    }
}

package io.github.englandlobster.lutcamera;

/** When the live histogram listener is registered, and how often its data
 * is drawn. Pure: the capture screen supplies its state.
 *
 * Sony's own shooting app keeps {@code setPreviewAnalizeListener} registered
 * while its histogram display is selected, through half-press and capture
 * (CameraSetting: registered or cleared only on display-mode changes). Here:
 * - Coloured (approximate) preview: registered only while composing in the
 *   coloured preview. The half-press clears it before the preview is
 *   restored and restarted for capture; it returns with the coloured preview.
 *   The release is locked in that state, so no exposure can overlap the call.
 * - Original-colour preview: DirectShutter may release without an app-controlled
 *   barrier. Registration stays through
 *   the shot, as in Sony's app, and the data is ignored until live view
 *   returns. It is cleared only at idle points (history, DISP, setting off).
 * Every session end (pause, history, close) clears it before the camera is
 * released. */
final class HistogramGate {
    /** At most one live update per interval (~5 per second). */
    static final long INTERVAL_MS=200;
    /** Allow transient empty frames during exposure settling (~2 seconds). */
    static final int EMPTY_FRAME_LIMIT=10;
    /** Remembered in viewfinder_controls. */
    static final String PREFERENCE="histogram";
    /** The owner's request (2026-12-01): Sony screens make exposure hard to judge. */
    static final boolean DEFAULT_ENABLED=true;

    private long last;private boolean primed;
    private int accepted,dropped,valid,consecutiveEmpty;

    /** Throttle: true when an update arriving at now should be used. */
    synchronized boolean accept(long now){
        if(primed&&now>=last&&now-last<INTERVAL_MS){dropped++;return false;}
        primed=true;last=now;accepted++;return true;
    }
    /** After re-registering, the first update is used at once. */
    synchronized void reset(){primed=false;consecutiveEmpty=0;}
    synchronized int accepted(){return accepted;}
    synchronized int dropped(){return dropped;}

    /** Count actual displayed samples independently of the callback throttle. */
    boolean sample(boolean validFrame,boolean emptyFrame){
        if(validFrame)valid++;
        if(!emptyFrame){consecutiveEmpty=0;return false;}
        return ++consecutiveEmpty==EMPTY_FRAME_LIMIT;
    }
    int valid(){return valid;}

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
     * @param coloredPreview session runs the approximate coloured preview
     * @param composing coloured preview in its PREVIEW state, half-press not held
     * @param registered the listener is registered now
     */
    static boolean wanted(boolean enabled,boolean supported,boolean sessionOpen,boolean infoVisible,boolean galleryOpen,
            boolean idleLive,boolean coloredPreview,boolean composing,boolean registered){
        if(!enabled||!supported||!sessionOpen||!infoVisible||galleryOpen)return false;
        if(coloredPreview)return idleLive&&composing;
        return registered||idleLive;
    }
    /** Whether arriving data is used: only over an idle live view. The ISO
     * and white balance lists keep it, so a previewed value shows its effect. */
    static boolean drawn(boolean enabled,boolean infoVisible,boolean idleLive){
        return enabled&&infoVisible&&idleLive;
    }
}

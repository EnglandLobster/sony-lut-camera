package io.github.englandlobster.lutcamera;

/** Tells when live view is really back after a shot, from Sony's
 * PreviewStart notifications alone: no camera call, no setting read or written.
 *
 * Each exposure ends with exactly two of them: the one this app requests when it
 * rearms, and the camera's own. With the camera's picture review ("自动检视")
 * off, its own comes 0.1-0.5 s after the shutter. With the review on, the camera
 * keeps showing its review for the menu time after the graded store and only then
 * returns to live view (about 1.85 s after the store at 2 s, 9.9 s on one A7), or
 * sooner when the user half-presses or the app ends it (AutoReviewEnd). The app's
 * own request is acknowledged within 10-50 ms in both cases, so that alone does
 * not mean live view is back: on an A6300 two of four presses this early were
 * refused. Field journals 2026-11/12: 72 of 72 shots watched for 2.5 s or longer,
 * 7 bodies, all three save modes. The firmware agrees: startPreview always sends
 * one, a change of the camera's state back to live view sends the other.
 *
 * This only decides what the screen says. The shutter is unlocked as before, so
 * a wrong or missing notification can never block a shot, and every wait ends:
 * HALF_PRESS_MS after a half press, LIMIT_MS otherwise. A body that never sends
 * the second notification stops waiting for the rest of the session. */
final class LiveViewReturn {
    static final int NOTICES=2;
    /** A half press ends the camera's review; live view followed in 0.11-0.41 s. */
    static final long HALF_PRESS_MS=1500;
    /** Longer than the longest picture review the camera menu offers (10 s). */
    static final long LIMIT_MS=11000;
    private int notices,misses;
    private boolean waiting,missed,unsupported;
    private long since=-1,halfPressAt=-1;
    /** The wait an exposure attempt interrupted; back when the camera refuses it. */
    private int heldNotices=-1;private long heldSince,heldHalfPress;

    /** A shutter press or notification arms a new attempt. */
    synchronized void armed(){
        heldNotices=waiting?notices:-1;heldSince=since;heldHalfPress=halfPressAt;
        notices=0;waiting=false;missed=false;since=-1;halfPressAt=-1;
    }
    /** The attempt took no picture: whatever was awaited before it still is. */
    synchronized void canceled(){
        if(heldNotices<0)return;
        notices+=heldNotices;since=heldSince;halfPressAt=heldHalfPress;heldNotices=-1;waiting=true;
    }
    /** Any PreviewStart notification, on whichever thread Sony delivers it. */
    synchronized void notice(){
        notices++;
        if(notices<NOTICES)return;
        // The signal exists after all, only later than a fallback allowed.
        if(missed||unsupported){missed=false;misses=0;unsupported=false;}
    }
    /** The shutter is unlocked for the next shot. */
    synchronized void rearmed(long now){heldNotices=-1;waiting=true;since=now;halfPressAt=-1;}
    synchronized void halfPressed(long now){if(waiting&&halfPressAt<0)halfPressAt=now;}
    synchronized boolean waiting(){return waiting;}
    /** Both notifications of this exposure have arrived: no review is on screen. */
    synchronized boolean back(){return notices>=NOTICES;}
    /** Stop waiting without a verdict: the history covers the viewfinder, or the session ends. */
    synchronized void reset(){waiting=false;heldNotices=-1;halfPressAt=-1;}
    /** Why live view counts as back now, once per wait; null while still waiting. */
    synchronized String settle(long now){
        if(!waiting)return null;
        String source;
        if(notices>=NOTICES){source="camera_notice";misses=0;}
        else if(unsupported)source="no_signal_on_this_body";
        else if(halfPressAt>=0&&now-halfPressAt>=HALF_PRESS_MS){source="half_press_timeout";missed=true;if(++misses>=2)unsupported=true;}
        else if(now-since>=LIMIT_MS){source="limit";missed=true;unsupported=true;}
        else return null;
        waiting=false;return source;
    }
    /** Delay until {@link #settle} can end the wait without a notification, or -1. */
    synchronized long fallbackIn(long now){
        if(!waiting)return -1;
        long at=since+LIMIT_MS;
        if(halfPressAt>=0)at=Math.min(at,halfPressAt+HALF_PRESS_MS);
        return Math.max(0,at-now);
    }
    synchronized String state(){return "notices="+notices+" waiting="+waiting+" unsupported="+unsupported;}
}

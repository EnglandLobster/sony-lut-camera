package io.github.englandlobster.lutcamera;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Ends the camera's own picture review ("自动检视") of the shot just stored, as
 * a half press does. The menu setting is neither read nor written.
 *
 * Read from the firmware of 20 bodies (test4 notes, 2026-12-25):
 * {@code CameraEx.native_cancelAutoPictureReview()} sends one message without
 * parameters (0x1024). The camera's daemon answers it at once: it posts a "stop
 * review" event and waits for nothing. The same event is posted every time an
 * app closes the camera, whether or not a review is on screen. Sony's apps reach
 * the call through AutoPictureReviewControl on the main thread whenever they
 * leave their review page; that class also sets the review's histogram and its
 * listeners, which this app must not touch, so the one call is made directly.
 *
 * Call it on the UI thread once the shutter is unlocked for the next shot. A
 * body without the call, or one that refuses it, keeps its review as before. */
final class AutoReviewEnd {
    static final String METHOD="native_cancelAutoPictureReview";
    private final Object camera;
    private Method cancel;
    /** Why there is no call to make; null while there is one. */
    private String reason;

    AutoReviewEnd(Object cameraEx){
        camera=cameraEx;
        try{
            cancel=cameraEx.getClass().getDeclaredMethod(METHOD);
            cancel.setAccessible(true);
        }catch(Exception e){cancel=null;reason="missing "+e.getClass().getSimpleName();}
        catch(LinkageError e){cancel=null;reason="missing "+e.getClass().getSimpleName();}
    }
    boolean available(){return cancel!=null;}
    String reason(){return reason;}
    /** Null when the camera took the request, else why it did not. The first
     * refusal is the last request of this session. */
    String cancel(){
        if(cancel==null)return reason;
        try{cancel.invoke(camera);return null;}
        catch(InvocationTargetException e){reason="refused "+e.getCause();}
        catch(Exception e){reason="refused "+e;}
        catch(LinkageError e){reason="refused "+e;}
        cancel=null;return reason;
    }
}

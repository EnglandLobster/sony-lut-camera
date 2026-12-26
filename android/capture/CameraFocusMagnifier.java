package io.github.englandlobster.lutcamera;

import android.hardware.Camera;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Pair;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;

/** Bridges Sony's CameraEx focus magnification (MF Assist) API to the pure
 * {@link FocusMagnifier} state machine on the UI thread. All CameraEx calls
 * go through reflection and are gated by {@link Host#allowed()} so nothing
 * ever touches the camera while a capture is running or after close(). A
 * body without the interface, the levels or an answer simply never magnifies. */
final class CameraFocusMagnifier {
    interface Host {
        /** True while live view owns the camera and controls may write it. */
        boolean allowed();
        /** No shot under way and live view really back: before that the
         * firmware refuses both starting and stopping. */
        boolean live();
        /** True when turning the focus ring may magnify now. */
        boolean ringAllowed();
        /** DMF: the view starts at the position the AF locked on. */
        boolean dmf();
        /** Called on the UI thread whenever the magnification HUD changes. */
        void changed();
    }

    private static final String LISTENER_CLASS="com.sony.scalar.hardware.CameraEx$PreviewMagnificationListener";
    private static final String VALUES="prv-mag-values",MODE="prv-mag-mode",TIME="prv-mag-time";
    private static final FocusMagnifier.Settings NONE=new FocusMagnifier.Settings(null,0,false,false);
    private final Handler ui;
    private final Host host;
    private final FocusJournal journal;
    private Object cameraEx;
    private Object listener;
    private FocusMagnifier state=new FocusMagnifier(NONE);
    private boolean closed;

    private final Runnable timer=new Runnable(){
        public void run(){
            if(closed)return;
            int before=state.unanswered();
            if(state.onTimer(SystemClock.uptimeMillis())==FocusMagnifier.Action.STOP){
                String reason=state.unanswered()>before?"no_answer":"timeout";
                journal.magnifier("af_mag_stop","reason="+reason+" supported="+state.supported());
                invokeStop(reason);
                host.changed();
            }else schedule();
        }
    };

    CameraFocusMagnifier(Handler ui,Host host,FocusJournal journal){
        this.ui=ui;this.host=host;this.journal=journal;
    }

    /** @param p the parameters the caller has just read; the three keys are
     *     in every one of the 20 firmware images, so no further camera read
     * @param adjustable false when the body focuses without a ring
     * @param movable false when it only magnifies the centre */
    void open(Object cameraEx,Camera.Parameters p,int viewPattern,float aspect,boolean adjustable,boolean movable){
        closed=false;
        this.cameraEx=cameraEx;
        int[] levels=FocusMagnifier.parseLevels(value(p,VALUES));
        // Capability keys may only be listed in the supported set.
        if(levels.length==0&&adjustable)levels=FocusMagnifier.parseLevels(value(supportedParameters(cameraEx),VALUES));
        boolean ring=FocusMagnifier.ringEnabled(value(p,MODE));
        long timeoutMs=FocusMagnifier.resolveTimeoutMs(ring,value(p,TIME));
        // Without the listener the camera's state would be unknown.
        boolean registered=adjustable&&levels.length>0&&registerListener(cameraEx);
        state=new FocusMagnifier(registered?new FocusMagnifier.Settings(levels,timeoutMs,ring,movable):NONE);
        state.viewPattern(viewPattern,0);
        state.aspect(aspect);
        journal.magnifierCaps("levels="+Arrays.toString(levels)
            +" native_on="+value(p,MODE)+" native_time_s="+value(p,TIME)
            +" timeout_ms="+timeoutMs+" adjustable="+adjustable+" movable="+movable+" listener="+registered);
    }

    boolean supported(){return state.supported();}
    boolean movable(){return state.movable();}
    boolean active(){return state.active();}
    int displayX(){return state.displayX();}
    int displayY(){return state.displayY();}
    float halfWidth(){return state.halfWidth();}
    float halfHeight(){return state.halfHeight();}
    String label(){return FocusMagnifier.formatLabel(host.dmf()?"DMF":"MF",state.actualRatio(),state.levelIndex(),state.levelCount());}
    void aspect(float aspect){state.aspect(aspect);}
    void viewPattern(int pattern){
        if(closed)return;
        apply(state.viewPattern(pattern,SystemClock.uptimeMillis()),"view");
    }

    /** Settings row, for lenses that report no ring (no contacts, adapters). */
    boolean start(){
        if(closed||!host.live()||!host.allowed())return false;
        FocusMagnifier.Action action=state.start(SystemClock.uptimeMillis());
        apply(action,"menu");
        return action==FocusMagnifier.Action.START;
    }
    void cycleLevel(){
        if(closed||!host.allowed())return;
        apply(state.cycleLevel(SystemClock.uptimeMillis()),"key");
    }
    void pan(int dx,int dy){
        if(closed||!host.allowed())return;
        apply(state.pan(dx,dy,SystemClock.uptimeMillis()),"pan");
    }
    void stop(String reason){
        ui.removeCallbacks(timer);
        if(!state.stop())return;
        journal.magnifier("af_mag_stop","reason="+reason);
        invokeStop(reason);
        host.changed();
    }

    /** Clear local state when S2 / capture arm takes over the camera. */
    void onCaptureArmed(){
        ui.removeCallbacks(timer);
        if(state.capture())host.changed();
    }
    /** Live view returned after a shot: never leave it magnified unseen. */
    void onLiveView(){
        if(closed||!state.liveAgain())return;
        journal.magnifier("af_mag_stop","reason=after_capture");
        if(!invokeStop("after_capture"))state.unconfirmed(); // again after the next shot, or on close
    }

    void close(){
        if(closed)return;
        closed=true;
        ui.removeCallbacks(timer);
        if(state.stop()||state.liveAgain())invokeStop("close");
        if(cameraEx!=null&&listener!=null){
            try{
                Class<?> type=Class.forName(LISTENER_CLASS);
                cameraEx.getClass().getMethod("setPreviewMagnificationListener",type).invoke(cameraEx,new Object[]{null});
            }catch(Exception e){journal.magnifier("af_mag_err","detach "+root(e));}
            catch(LinkageError e){journal.magnifier("af_mag_err","detach "+root(e));}
        }
        listener=null;
        cameraEx=null;
    }

    private void apply(FocusMagnifier.Action action,String reason){
        if(action==FocusMagnifier.Action.NONE)return;
        if(action==FocusMagnifier.Action.START){
            schedule();
            if(!"pan".equals(reason))journal.magnifier("af_mag_start","reason="+reason+" level="+state.level()+" x="+state.displayX()+" y="+state.y());
            invokeStart();
            host.changed();
        }else if(action==FocusMagnifier.Action.KEEP){
            schedule();
        }else{
            ui.removeCallbacks(timer);
            journal.magnifier("af_mag_stop","reason="+reason);
            invokeStop(reason);
            host.changed();
        }
    }
    private void schedule(){
        ui.removeCallbacks(timer);
        long at=state.nextTimer();
        if(at>0)ui.postDelayed(timer,Math.max(0L,at-SystemClock.uptimeMillis()));
    }

    private void invokeStart(){
        if(cameraEx==null)return;
        try{
            Pair<Integer,Integer> pos=new Pair<Integer,Integer>(Integer.valueOf(state.displayX()),Integer.valueOf(state.y()));
            cameraEx.getClass().getMethod("setPreviewMagnification",int.class,Pair.class)
                .invoke(cameraEx,Integer.valueOf(state.level()),pos);
        }catch(Exception e){startFailed(e);}
        catch(LinkageError e){startFailed(e);}
    }
    private void startFailed(Throwable e){
        journal.magnifier("af_mag_err","start "+root(e));
        ui.removeCallbacks(timer);
        // An earlier request may already have magnified the picture.
        if(state.stop())invokeStop("start_failed");
    }
    private boolean invokeStop(String reason){
        if(cameraEx==null)return false;
        try{cameraEx.getClass().getMethod("stopPreviewMagnification").invoke(cameraEx);return true;}
        catch(Exception e){journal.magnifier("af_mag_err","stop "+reason+" "+root(e));}
        catch(LinkageError e){journal.magnifier("af_mag_err","stop "+reason+" "+root(e));}
        return false;
    }

    private boolean registerListener(Object camEx){
        try{
            Class<?> type=Class.forName(LISTENER_CLASS);
            InvocationHandler handler=new InvocationHandler(){
                public Object invoke(Object proxy,Method method,Object[] args){
                    String name=method.getName();
                    if(method.getDeclaringClass()==Object.class){
                        if(name.equals("hashCode"))return Integer.valueOf(System.identityHashCode(proxy));
                        if(name.equals("equals"))return Boolean.valueOf(proxy==args[0]);
                        return "LutFocusMagnifier";
                    }
                    if("onInfoUpdated".equals(name)&&args!=null&&args.length>=2){
                        final boolean turning=Boolean.TRUE.equals(args[0]);
                        final int px=pairFirst(args[1]),py=pairSecond(args[1]);
                        ui.post(new Runnable(){public void run(){handleRing(turning,px,py);}});
                    }else if("onChanged".equals(name)&&args!=null&&args.length>=3){
                        final boolean on=Boolean.TRUE.equals(args[0]);
                        final int ratio=intArg(args[1]),level=intArg(args[2]);
                        ui.post(new Runnable(){public void run(){handleChanged(on,ratio,level);}});
                    }
                    return null;
                }
            };
            Object value=Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},handler);
            camEx.getClass().getMethod("setPreviewMagnificationListener",type).invoke(camEx,value);
            listener=value;
            return true;
        }catch(Exception e){journal.magnifier("af_mag_err","listener "+root(e));return false;}
        catch(LinkageError e){journal.magnifier("af_mag_err","listener "+root(e));return false;}
    }

    private void handleRing(boolean turning,int px,int py){
        if(closed)return;
        boolean allowed=turning&&!state.active()&&host.live()&&host.allowed()&&host.ringAllowed();
        boolean dmf=allowed&&host.dmf();
        apply(state.onRing(turning,dmf,px,py,allowed,SystemClock.uptimeMillis()),"ring_"+(dmf?"dmf":"mf"));
    }

    private void handleChanged(boolean on,int ratio,int level){
        if(closed)return;
        if(on&&!state.active()){
            // Magnified without a view on screen here, for instance restored
            // by the camera after a shot. During a shot, wait for live view.
            state.unconfirmed();
            if(host.live())onLiveView();
            return;
        }
        if(!state.onChanged(on,ratio,level))return;
        journal.magnifier("af_mag_state","on="+on+" ratio="+ratio+" level="+level);
        schedule();
        host.changed();
    }

    private static String value(Camera.Parameters p,String key){
        return p==null?null:p.get(key);
    }
    /** 0 is the still set, as Sony's CameraSetting asks for it; platform 1.x
     * (NEX) has no such method. */
    private static Camera.Parameters supportedParameters(Object camEx){
        try{return (Camera.Parameters)camEx.getClass().getMethod("getSupportedParameters",int.class).invoke(camEx,Integer.valueOf(0));}
        catch(Exception e){return null;}
        catch(LinkageError e){return null;}
    }
    private static int intArg(Object value){return value instanceof Number?((Number)value).intValue():0;}
    private static int pairFirst(Object value){return value instanceof Pair?intArg(((Pair<?,?>)value).first):0;}
    private static int pairSecond(Object value){return value instanceof Pair?intArg(((Pair<?,?>)value).second):0;}
    private static Throwable root(Throwable e){while(e.getCause()!=null)e=e.getCause();return e;}
}

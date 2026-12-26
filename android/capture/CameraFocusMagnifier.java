package io.github.englandlobster.lutcamera;

import android.hardware.Camera;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Pair;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;

/** Bridges Sony's CameraEx focus magnification (MF Assist) API to the pure
 * {@link FocusMagnifier} state machine on the UI thread. All CameraEx calls
 * are reflection-guarded and gated by {@link Host#allowed()} so nothing ever
 * touches the camera while a capture is running or after close(). */
final class CameraFocusMagnifier {
    interface Host {
        /** True while live view owns the camera and controls may write it. */
        boolean allowed();
        /** True when the active focus mode supports focus-ring assist (DMF or MF). */
        boolean ringAllowed();
        /** Short mode tag shown on the magnification badge ("DMF" or "MF"). */
        String modePrefix();
        /** Called on the UI thread whenever the magnification HUD changes. */
        void changed();
    }

    private static final String LISTENER_CLASS="com.sony.scalar.hardware.CameraEx$PreviewMagnificationListener";
    private final Handler ui;
    private final Host host;
    private final FocusJournal journal;
    private Object cameraEx;
    private Object listener;
    private FocusMagnifier state=new FocusMagnifier(new int[0],FocusMagnifier.DEFAULT_TIMEOUT_MS);
    private boolean closed;

    private final Runnable timeoutTask=new Runnable(){
        public void run(){
            if(closed)return;
            if(state.onTimeout(SystemClock.uptimeMillis())==FocusMagnifier.Action.STOP){
                journal.magnifier("af_mag_stop","reason=timeout");
                invokeStop("timeout");
                host.changed();
            }
        }
    };

    CameraFocusMagnifier(Handler ui,Host host,FocusJournal journal){
        this.ui=ui;this.host=host;this.journal=journal;
    }

    void open(Object cameraEx,Camera camera,int viewPattern){
        closed=false;
        this.cameraEx=cameraEx;
        int[] levels=readSupportedLevels(cameraEx,camera);
        boolean nativeEnabled=readNativeEnabled(cameraEx,camera);
        int nativeSeconds=readNativeTimeSeconds(cameraEx,camera);
        long timeoutMs=FocusMagnifier.resolveTimeoutMs(nativeEnabled,nativeSeconds);
        state=new FocusMagnifier(levels,timeoutMs);
        state.viewPattern(viewPattern);
        boolean registered=registerListener(cameraEx);
        journal.magnifierCaps("levels="+Arrays.toString(state.levels())
            +" native_on="+nativeEnabled+" native_time_s="+nativeSeconds
            +" timeout_ms="+timeoutMs+" listener="+registered);
    }

    boolean supported(){return state.supported();}
    boolean active(){return state.active();}
    int actualRatio(){return state.actualRatio();}
    int displayX(){return state.displayX();}
    int displayY(){return state.displayY();}
    String label(){return FocusMagnifier.formatLabel(host.modePrefix(),state.actualRatio(),state.levelIndex(),state.levelCount());}
    void viewPattern(int pattern){state.viewPattern(pattern);}

    boolean cycleLevel(){
        if(closed||!host.allowed()||!state.supported())return false;
        long now=SystemClock.uptimeMillis();
        FocusMagnifier.Action action=state.cycleLevel(now);
        applyAction(action,"key",now);
        return action!=FocusMagnifier.Action.NONE;
    }

    boolean pan(int dx,int dy){
        if(closed||!host.allowed()||!state.active())return false;
        long now=SystemClock.uptimeMillis();
        FocusMagnifier.Action action=state.pan(dx,dy,now);
        applyAction(action,"pan",now);
        return action!=FocusMagnifier.Action.NONE;
    }

    void stop(String reason){
        ui.removeCallbacks(timeoutTask);
        if(!state.stop())return;
        journal.magnifier("af_mag_stop","reason="+reason);
        invokeStop(reason);
        host.changed();
    }

    /** Clear local state when S2 / capture arm takes over the camera. */
    void onCaptureArmed(){
        ui.removeCallbacks(timeoutTask);
        if(state.clearLocal())host.changed();
    }

    void close(){
        if(closed)return;
        closed=true;
        ui.removeCallbacks(timeoutTask);
        if(state.stop())invokeStop("close");
        if(cameraEx!=null&&listener!=null){
            try{
                Class<?> type=Class.forName(LISTENER_CLASS);
                cameraEx.getClass().getMethod("setPreviewMagnificationListener",type).invoke(cameraEx,new Object[]{null});
            }catch(Throwable ignored){}
        }
        listener=null;
        cameraEx=null;
    }

    private void applyAction(FocusMagnifier.Action action,String reason,long now){
        if(action==FocusMagnifier.Action.NONE)return;
        if(action==FocusMagnifier.Action.START){
            scheduleTimeout(now);
            journal.magnifier("af_mag_start","reason="+reason+" level="+state.level()+" x="+state.x()+" y="+state.y());
            invokeStart(state.level(),state.x(),state.y(),reason);
            host.changed();
        }else if(action==FocusMagnifier.Action.KEEP){
            scheduleTimeout(now);
        }else if(action==FocusMagnifier.Action.STOP){
            ui.removeCallbacks(timeoutTask);
            journal.magnifier("af_mag_stop","reason="+reason);
            invokeStop(reason);
            host.changed();
        }
    }

    private void scheduleTimeout(long now){
        ui.removeCallbacks(timeoutTask);
        long deadline=state.deadline();
        if(deadline>0)ui.postDelayed(timeoutTask,Math.max(0L,deadline-now));
    }

    private void invokeStart(int level,int x,int y,String reason){
        if(cameraEx==null||!host.allowed())return;
        try{
            Pair<Integer,Integer> pos=new Pair<Integer,Integer>(Integer.valueOf(x),Integer.valueOf(y));
            cameraEx.getClass().getMethod("setPreviewMagnification",int.class,Pair.class)
                .invoke(cameraEx,Integer.valueOf(level),pos);
        }catch(Throwable e){
            journal.magnifier("af_mag_err","start "+reason+" "+root(e));
            ui.removeCallbacks(timeoutTask);
            state.clearLocal();
            host.changed();
        }
    }

    private void invokeStop(String reason){
        if(cameraEx==null)return;
        try{
            cameraEx.getClass().getMethod("stopPreviewMagnification").invoke(cameraEx);
        }catch(Throwable e){
            journal.magnifier("af_mag_err","stop "+reason+" "+root(e));
        }
    }

    private boolean registerListener(Object camEx){
        try{
            Class<?> type=Class.forName(LISTENER_CLASS);
            InvocationHandler handler=new InvocationHandler(){
                public Object invoke(Object proxy,Method method,Object[] args){
                    String name=method.getName();
                    if("onInfoUpdated".equals(name)&&args!=null&&args.length>=2){
                        final boolean turning=Boolean.TRUE.equals(args[0]);
                        final int px=pairFirst(args[1]),py=pairSecond(args[1]);
                        ui.post(new Runnable(){public void run(){handleRing(turning,px,py);}});
                    }else if("onChanged".equals(name)&&args!=null&&args.length>=4){
                        final boolean on=Boolean.TRUE.equals(args[0]);
                        final int ratio=intArg(args[1]),level=intArg(args[2]);
                        final int px=pairFirst(args[3]),py=pairSecond(args[3]);
                        ui.post(new Runnable(){public void run(){handleChanged(on,ratio,level,px,py);}});
                    }
                    return null;
                }
            };
            listener=Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},handler);
            camEx.getClass().getMethod("setPreviewMagnificationListener",type).invoke(camEx,listener);
            return true;
        }catch(Throwable e){
            journal.magnifier("af_mag_err","listener "+root(e));
            listener=null;
            return false;
        }
    }

    private void handleRing(boolean turning,int px,int py){
        if(closed||!host.allowed())return;
        long now=SystemClock.uptimeMillis();
        boolean allowedMode=host.ringAllowed();
        FocusMagnifier.Action action=state.onRing(turning,px,py,allowedMode,now);
        if(action==FocusMagnifier.Action.START){
            journal.magnifier("af_mag_ring","turning=true pos="+px+","+py+" mode="+host.modePrefix());
        }
        applyAction(action,"ring",now);
    }

    private void handleChanged(boolean on,int ratio,int level,int px,int py){
        if(closed)return;
        if(state.onChanged(on,ratio,level,px,py)){
            journal.magnifier("af_mag_state","on="+on+" ratio="+ratio+" level="+level+" pos="+px+","+py);
            if(!state.active())ui.removeCallbacks(timeoutTask);
            host.changed();
        }
    }

    private static int[] readSupportedLevels(Object camEx,Camera cam){
        int[] fromCurrent=levelsFromParameters(camEx,currentParameters(cam));
        if(fromCurrent.length>0)return fromCurrent;
        // Some Sony firmware exposes prv-mag-values only via getSupportedParameters.
        Camera.Parameters supported=supportedParameters(camEx);
        return levelsFromParameters(camEx,supported);
    }

    private static Camera.Parameters currentParameters(Camera cam){
        try{return cam.getParameters();}catch(Throwable e){return null;}
    }

    private static Camera.Parameters supportedParameters(Object camEx){
        try{return (Camera.Parameters)camEx.getClass().getMethod("getSupportedParameters",int.class).invoke(camEx,Integer.valueOf(0));}
        catch(Throwable first){
            try{return (Camera.Parameters)camEx.getClass().getMethod("getSupportedParameters").invoke(camEx);}
            catch(Throwable ignored){return null;}
        }
    }

    @SuppressWarnings("unchecked")
    private static int[] levelsFromParameters(Object camEx,Camera.Parameters p){
        if(p==null)return new int[0];
        try{
            Object modifier=camEx.getClass().getMethod("createParametersModifier",Camera.Parameters.class).invoke(camEx,p);
            Object raw=modifier.getClass().getMethod("getSupportedPreviewMagnification").invoke(modifier);
            if(raw instanceof List){
                List<?> list=(List<?>)raw;
                int[] out=new int[list.size()];
                for(int i=0;i<list.size();i++)out[i]=intArg(list.get(i));
                return FocusMagnifier.sanitizeLevels(out);
            }
        }catch(Throwable ignored){}
        return new int[0];
    }

    private static boolean readNativeEnabled(Object camEx,Camera cam){
        Camera.Parameters p=currentParameters(cam);
        if(p==null)return true;
        try{
            Object modifier=camEx.getClass().getMethod("createParametersModifier",Camera.Parameters.class).invoke(camEx,p);
            Object value=modifier.getClass().getMethod("getPreviewMagnificationOnManualFocus").invoke(modifier);
            return value==null||Boolean.TRUE.equals(value);
        }catch(Throwable ignored){return true;}
    }

    private static int readNativeTimeSeconds(Object camEx,Camera cam){
        Camera.Parameters p=currentParameters(cam);
        if(p==null)return -1;
        try{
            Object modifier=camEx.getClass().getMethod("createParametersModifier",Camera.Parameters.class).invoke(camEx,p);
            Object value=modifier.getClass().getMethod("getPreviewMagnificationTimeOnManualFocus").invoke(modifier);
            return value instanceof Integer?((Integer)value).intValue():-1;
        }catch(Throwable ignored){return -1;}
    }

    private static int intArg(Object value){return value instanceof Number?((Number)value).intValue():0;}
    private static int pairFirst(Object value){return value instanceof Pair?intArg(((Pair<?,?>)value).first):0;}
    private static int pairSecond(Object value){return value instanceof Pair?intArg(((Pair<?,?>)value).second):0;}
    private static Throwable root(Throwable e){while(e.getCause()!=null)e=e.getCause();return e;}
}

package io.github.englandlobster.lutcamera;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/** Read-only CameraEx zoom notifications for {@link ZoomGauge}.
 * FocalLengthChangeListener gives the current focal length; ZoomChangeListener
 * gives the optical position, magnification and whether the motor stopped.
 * Nothing here drives the lens: the ring and the lever keep their behavior.
 * Notifications arrive at the ring's own rate, so updates reach the UI at most
 * every DELIVER_MS. */
final class ZoomTelemetry {
    interface Observer{void changed();}
    interface Log{void log(String name,String detail);}
    private static final String TAG="LutZoom";
    private static final long DELIVER_MS=100;
    private final Handler ui;
    private final ZoomGauge gauge;
    private final Observer observer;
    private final Log log;
    private final List<Method> registered=new ArrayList<Method>();
    private Object cameraEx;
    private boolean closed,pending,focalSeen,infoStopped;
    private long deliveredAt,infoLoggedAt;
    private int focalMin,focalMax;
    private final Runnable deliver=new Runnable(){public void run(){
        pending=false;if(closed)return;
        deliveredAt=SystemClock.uptimeMillis();observer.changed();
    }};

    ZoomTelemetry(Handler ui,ZoomGauge gauge,Observer observer,Log log){
        this.ui=ui;this.gauge=gauge;this.observer=observer;this.log=log;
    }
    /** Gates as Sony's own shooting app (CameraSetting): the focal length
     * listener only when ParametersModifier.isSupportedFocalLengthNotify(),
     * LensInfo only when isSupportedLensInfo(). An unreadable gate counts as
     * unsupported; every call keeps its try/catch. model: PROP_MODEL_NAME. */
    void open(Object owner,android.hardware.Camera.Parameters parameters,String model){
        cameraEx=owner;
        gauge.crop(ZoomGauge.cropFor(model));
        log.log("zoom_crop","model="+model+" milli="+gauge.cropMilli+(gauge.cropMilli==ZoomGauge.CROP_NONE&&ZoomGauge.cropFor(model)==ZoomGauge.CROP_FROM_WIDE?" from_wide":""));
        Boolean focalNotify=supported(owner,parameters,"isSupportedFocalLengthNotify");
        Boolean lensInfo=supported(owner,parameters,"isSupportedLensInfo");
        log.log("zoom_supported","focal_notify="+focalNotify+" lens_info="+lensInfo);
        if(Boolean.TRUE.equals(lensInfo))readLens(owner);
        if(Boolean.TRUE.equals(focalNotify))register("FocalLengthChangeListener");
        register("ZoomChangeListener");
    }
    /** A ParametersModifier capability, null when it cannot be read. */
    private static Boolean supported(Object owner,android.hardware.Camera.Parameters parameters,String name){
        try{
            if(parameters==null)return null;
            Object modifier=owner.getClass().getMethod("createParametersModifier",android.hardware.Camera.Parameters.class).invoke(owner,parameters);
            Object value=modifier.getClass().getMethod(name).invoke(modifier);
            return value instanceof Boolean?(Boolean)value:null;
        }catch(Throwable e){return null;}
    }
    /** LensInfo.FocalLength is a WideTele pair in the camera's own unit; the
     * same unit as the focal notifications, so the bar needs no conversion. */
    private void readLens(Object owner){
        try{
            Object info=owner.getClass().getMethod("getLensInfo").invoke(owner);
            Object range=info.getClass().getField("FocalLength").get(info);
            int wide=range.getClass().getField("wide").getInt(range);
            int tele=range.getClass().getField("tele").getInt(range);
            gauge.lens(wide,tele);
            String name="";
            try{Object value=info.getClass().getField("LensName").get(info);if(value!=null)name=String.valueOf(value);}
            catch(Exception ignored){}
            log.log("zoom_lens","wide="+wide+" tele="+tele+" name="+name+" milli="+gauge.cropMilli);
        }catch(Exception e){
            android.util.Log.w(TAG,"lens_unavailable",e);
            log.log("zoom_lens_unavailable",String.valueOf(e));
        }
    }
    private void register(final String kind){
        try{
            final Object owner=cameraEx;
            Class<?> type=Class.forName("com.sony.scalar.hardware.CameraEx$"+kind);
            Object listener=Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},new InvocationHandler(){
                public Object invoke(Object proxy,Method method,Object[] args){
                    if(method.getDeclaringClass()==Object.class){
                        if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);
                        if(method.getName().equals("equals"))return proxy==args[0];
                        return "LutZoomTelemetry:"+kind;
                    }
                    if(closed||cameraEx!=owner)return null;
                    try{deliver(kind,owner,args);}catch(Exception e){android.util.Log.w(TAG,"notification_invalid kind="+kind,e);}
                    return null;
                }
            });
            Method setter=owner.getClass().getMethod("set"+kind,type);
            setter.invoke(owner,listener);registered.add(setter);
            android.util.Log.i(TAG,"listening "+kind);
            log.log("zoom_listener",kind);
        }catch(Exception e){
            android.util.Log.w(TAG,"notification_unavailable kind="+kind+" "+e);
            log.log("zoom_listener_unavailable",kind+" "+e);
        }
    }
    private void deliver(String kind,final Object owner,Object[] args)throws Exception{
        final Runnable apply;
        if(kind.equals("FocalLengthChangeListener")){
            final int value=((Integer)args[0]).intValue();
            // Only the first value and new extremes reach the diagnostic log;
            // the ring reports far too often to log every step.
            boolean changed=!focalSeen;
            if(!focalSeen){focalSeen=true;focalMin=value;focalMax=value;}
            else if(value<focalMin){focalMin=value;changed=true;}
            else if(value>focalMax){focalMax=value;changed=true;}
            if(changed){
                android.util.Log.i(TAG,"focal raw="+value);
                log.log("zoom_focal","raw="+value+" min="+focalMin+" max="+focalMax);
            }
            apply=new Runnable(){public void run(){
                if(closed||cameraEx!=owner)return;
                gauge.focal(value,SystemClock.uptimeMillis());schedule();
            }};
        }else{
            final Object info=args[0];
            final int position=field(info,"opticalPosition");
            final int magnification=field(info,"opticalMagnification");
            final int digital=field(info,"digitalMagnification");
            final boolean stopped=info!=null&&info.getClass().getField("stopped").getBoolean(info);
            long now=SystemClock.uptimeMillis();
            if(now-infoLoggedAt>=500||stopped!=infoStopped){
                infoLoggedAt=now;infoStopped=stopped;
                android.util.Log.i(TAG,"zoom pos="+position+" mag="+magnification+" digital="+digital+" stopped="+stopped);
            }
            apply=new Runnable(){public void run(){
                if(closed||cameraEx!=owner)return;
                gauge.moving(magnification,stopped,SystemClock.uptimeMillis());schedule();
            }};
        }
        if(Looper.myLooper()==ui.getLooper())apply.run();else ui.post(apply);
    }
    private static int field(Object info,String name)throws Exception{
        if(info==null)return 0;
        return info.getClass().getField(name).getInt(info);
    }
    private void schedule(){
        if(closed||pending)return;
        pending=true;
        long wait=DELIVER_MS-(SystemClock.uptimeMillis()-deliveredAt);
        if(wait<=0)ui.post(deliver);else ui.postDelayed(deliver,wait);
    }
    void close(){
        if(closed)return;closed=true;
        for(Method setter:registered)try{setter.invoke(cameraEx,new Object[]{null});}
        catch(Exception e){android.util.Log.w(TAG,"detach_failed method="+setter.getName(),e);}
        android.util.Log.i(TAG,"closed listeners="+registered.size());
        registered.clear();cameraEx=null;
    }
}

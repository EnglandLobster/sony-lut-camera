package io.github.englandlobster.lutcamera;

import android.hardware.Camera;
import android.os.Handler;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Tells when the camera itself changes the focus mode: an AF/MF switch on
 * the lens, or another lens. Read-only and optional; uses the values
 * CameraEx.SettingChangedListener brings, so it costs no camera access.
 * Sony sends it when a setting changes, not for metering or each frame. */
final class FocusModeWatch {
    interface Observer {
        /** UI thread. */
        void reported(String focusMode,String afMode);
    }
    private static final String NAME="SettingChangedListener";
    private final Handler ui;
    private final Observer observer;
    private Object cameraEx;
    private Method setter;
    private volatile boolean closed;

    FocusModeWatch(Handler ui,Observer observer){this.ui=ui;this.observer=observer;}

    /** Null when listening, else why this body cannot. */
    String open(Object owner){
        try{
            Class<?> type=Class.forName("com.sony.scalar.hardware.CameraEx$"+NAME);
            Object listener=Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},new InvocationHandler(){
                public Object invoke(Object proxy,Method method,Object[] args){
                    if(method.getDeclaringClass()==Object.class){
                        if(method.getName().equals("hashCode"))return Integer.valueOf(System.identityHashCode(proxy));
                        if(method.getName().equals("equals"))return Boolean.valueOf(proxy==args[0]);
                        return "LutFocusModeWatch";
                    }
                    if(!closed&&args!=null&&args.length>=2&&FocusControls.modeChange(args[0])&&args[1] instanceof Camera.Parameters)
                        deliver((Camera.Parameters)args[1]);
                    return null;
                }
            });
            Method set=owner.getClass().getMethod("set"+NAME,type);
            set.invoke(owner,listener);
            cameraEx=owner;setter=set;
            return null;
        }catch(Exception e){return root(e);}
        catch(LinkageError e){return root(e);}
    }
    private void deliver(Camera.Parameters p){
        final String focusMode=p.get("focus-mode"),afMode=p.get("af-mode");
        if(focusMode==null)return;
        ui.post(new Runnable(){public void run(){if(!closed)observer.reported(focusMode,afMode);}});
    }
    private static String root(Throwable e){while(e.getCause()!=null)e=e.getCause();return e.getClass().getSimpleName();}

    void close(){
        closed=true;
        if(setter!=null)try{setter.invoke(cameraEx,new Object[]{null});}
        catch(Exception ignored){}
        catch(LinkageError ignored){}
        setter=null;cameraEx=null;
    }
}

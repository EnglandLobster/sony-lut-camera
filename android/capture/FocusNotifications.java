package io.github.englandlobster.lutcamera;

import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/** Read-only CameraEx focus notifications for the HUD and capture journal. */
final class FocusNotifications {
    interface Observer {
        void changed();
        void areasChanged(FocusCameraInfo.Areas areas);
    }
    private static final String TAG="LutFocus";
    private final Handler ui;
    private final FocusFeedback feedback;
    private final Observer observer;
    private final FocusJournal journal;
    private final List<Method> registered=new ArrayList<Method>();
    private volatile Object cameraEx;
    private volatile boolean closed;

    FocusNotifications(Handler ui,FocusFeedback feedback,Observer observer,FocusJournal journal){
        this.ui=ui;this.feedback=feedback;this.observer=observer;this.journal=journal;
    }

    void open(Object owner){
        cameraEx=owner;
        List<String> ok=new ArrayList<String>(),failed=new ArrayList<String>();
        for(String kind:new String[]{"AutoFocusStartListener","AutoFocusDoneListener","FocusAreaListener"}){
            String error=register(kind);
            if(error==null)ok.add(kind);else failed.add(kind+":"+error);
        }
        if(journal!=null)journal.listeners(ok,failed);
    }
    /** Null when registered, else the reason. */
    private String register(final String kind){
        try{
            final Object owner=cameraEx;
            Class<?> type=Class.forName("com.sony.scalar.hardware.CameraEx$"+kind);
            Object listener=Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},new InvocationHandler(){
                public Object invoke(Object proxy,Method method,Object[] args){
                    if(method.getDeclaringClass()==Object.class){
                        if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);
                        if(method.getName().equals("equals"))return proxy==args[0];
                        return "LutFocusNotifications:"+kind;
                    }
                    if(closed||cameraEx!=owner)return null;
                    try{deliver(kind,owner,args);}
                    catch(Exception e){Log.w(TAG,"notification_invalid kind="+kind,e);}
                    catch(LinkageError e){Log.w(TAG,"notification_invalid kind="+kind,e);}
                    return null;
                }
            });
            Method setter=owner.getClass().getMethod("set"+kind,type);
            setter.invoke(owner,listener);registered.add(setter);
            Log.i(TAG,"listening "+kind);
            return null;
        }catch(Exception e){Log.w(TAG,"notification_unavailable kind="+kind+" "+e);return root(e);}
        catch(LinkageError e){Log.w(TAG,"notification_unavailable kind="+kind+" "+e);return root(e);}
    }
    private static String root(Throwable e){while(e.getCause()!=null)e=e.getCause();return e.getClass().getSimpleName();}
    private void deliver(String kind,final Object owner,Object[] args)throws Exception{
        final Runnable update;
        final long received=SystemClock.uptimeMillis();
        if(kind.equals("AutoFocusStartListener")){
            update=new Runnable(){public void run(){feedback.start();journal.start(received);}};
        }else if(kind.equals("AutoFocusDoneListener")){
            final int status=((Integer)args[0]).intValue();
            final int[] indexes=args[1] instanceof int[]?((int[])args[1]).clone():null;
            update=new Runnable(){public void run(){feedback.done(status,indexes);journal.done(status,indexes,received);}};
        }else{
            final FocusCameraInfo.Areas areas=FocusCameraInfo.read(args[0],FocusTarget.NORMAL_VIEW);
            update=new Runnable(){public void run(){
                journal.areas(areas);
                observer.areasChanged(areas);
            }};
        }
        // Run outside the native callback. Area updates can query CameraEx
        // again, and a synchronous notification may arrive during a write.
        ui.post(new Runnable(){public void run(){
            if(closed||cameraEx!=owner)return;
            update.run();observer.changed();
        }});
    }
    void close(){
        if(closed)return;closed=true;
        for(Method setter:registered)try{setter.invoke(cameraEx,new Object[]{null});}
        catch(Exception e){Log.w(TAG,"detach_failed method="+setter.getName(),e);}
        Log.i(TAG,"closed listeners="+registered.size());
        registered.clear();cameraEx=null;
    }
}

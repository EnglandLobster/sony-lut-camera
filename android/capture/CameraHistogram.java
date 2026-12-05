package io.github.englandlobster.lutcamera;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Sony's live histogram: {@code CameraEx.setPreviewAnalizeListener}.
 *
 * Verified against sony.cameraex (A6300 firmware, smali): the setter takes
 * {@code CameraEx$PreviewAnalizeListener} or null, and calls
 * native_setCallback(13) / native_unsetCallback(13). The listener method is
 * {@code onAnalizedData(CameraEx.AnalizedData, CameraEx)}; AnalizedData has
 * one field, {@code com.sony.scalar.meta.Histogram hist}, with short[] Y, R,
 * G, B. Callbacks are posted to the looper of the thread that opened the
 * camera (the UI thread here). ParametersModifier.isSupportedPreviewAnalize()
 * is {@code "true".equals(parameters.get("preview-analize-supported"))};
 * A6300 2.01 reports true (parameter dumps, 2026-10-18).
 *
 * Reads only. Never writes parameters. Any failure turns the feature off for
 * the session after one log line. Callbacks are throttled before any
 * reflection; the update path does not allocate. */
final class CameraHistogram {
    interface Host {
        /** UI thread: whether arriving data should be used now. */
        boolean wants();
        /** UI thread: target was refilled. */
        void updated();
        void event(String name,String detail);
    }
    private static final String TAG="LutHistogram";
    private final Handler ui;
    private final LumaHistogram target;
    private final Host host;
    private final HistogramGate gate=new HistogramGate();
    private Object cameraEx,listener;
    private Method setter;
    private Field histField,yField;
    private boolean supported,firstLogged;
    private volatile boolean registered,closed;
    private int registrations;
    private long registeredAt;
    /** Off-UI-thread delivery: one pending copy, never queued. */
    private final Object pendingLock=new Object();
    private short[] pending=new short[LumaHistogram.BINS*2];
    private short[] delivered=new short[LumaHistogram.BINS*2];
    private int pendingLength;private boolean pendingPosted;
    private final Runnable deliverPending=new Runnable(){public void run(){
        int length;
        synchronized(pendingLock){
            pendingPosted=false;length=pendingLength;
            short[] previous=delivered;delivered=pending;pending=previous;
        }
        if(!closed&&registered&&host.wants())fill(delivered,length);
    }};

    CameraHistogram(Handler ui,LumaHistogram target,Host host){this.ui=ui;this.target=target;this.host=host;}

    /** Resolves the API once. Returns whether the live histogram can be used. */
    boolean open(Object owner,String supportedValue){
        cameraEx=owner;
        if(!"true".equals(supportedValue)){host.event("histogram_supported","false preview-analize-supported="+supportedValue);return false;}
        try{
            Class<?> listenerType=Class.forName("com.sony.scalar.hardware.CameraEx$PreviewAnalizeListener");
            Class<?> dataType=Class.forName("com.sony.scalar.hardware.CameraEx$AnalizedData");
            Class<?> histType=Class.forName("com.sony.scalar.meta.Histogram");
            histField=dataType.getField("hist");yField=histType.getField("Y");
            if(yField.getType()!=short[].class)throw new NoSuchFieldException("Histogram.Y is "+yField.getType());
            setter=owner.getClass().getMethod("setPreviewAnalizeListener",listenerType);
            listener=Proxy.newProxyInstance(listenerType.getClassLoader(),new Class<?>[]{listenerType},new InvocationHandler(){
                public Object invoke(Object proxy,Method method,Object[] args){
                    if(method.getDeclaringClass()==Object.class){
                        if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);
                        if(method.getName().equals("equals"))return proxy==args[0];
                        return "LutHistogram";
                    }
                    receive(args);return null;
                }
            });
            supported=true;
            host.event("histogram_supported","true");
        }catch(Throwable e){unavailable("resolve",e);}
        return supported;
    }
    boolean supported(){return supported&&!closed;}
    boolean registered(){return registered;}

    /** UI thread. No-op when already registered or unavailable. */
    void register(){
        if(closed||!supported||registered)return;
        try{setter.invoke(cameraEx,listener);registered=true;registrations++;registeredAt=SystemClock.uptimeMillis();gate.reset();}
        catch(Throwable e){unavailable("register",e);}
    }
    /** UI thread. Clears the listener; the last data stays with the caller. */
    void unregister(){
        if(!registered)return;
        registered=false;
        synchronized(pendingLock){
            ui.removeCallbacks(deliverPending);pendingPosted=false;
        }
        try{setter.invoke(cameraEx,new Object[]{null});}
        catch(Throwable e){unavailable("unregister",e);}
    }
    private void unavailable(String where,Throwable e){
        Throwable root=e;while(root.getCause()!=null)root=root.getCause();
        if(supported||where.equals("resolve"))host.event("histogram_unavailable",where+" "+root);
        Log.w(TAG,"unavailable "+where,e);
        supported=false;registered=false;
    }

    /** Camera looper. Drops by time before touching the data. */
    private void receive(Object[] args){
        if(closed||!registered||args==null||args.length==0||args[0]==null)return;
        boolean onUi=Looper.myLooper()==ui.getLooper();
        if(onUi&&!host.wants())return;
        if(!gate.accept(SystemClock.uptimeMillis()))return;
        short[] y;
        try{Object hist=histField.get(args[0]);if(hist==null)return;y=(short[])yField.get(hist);}
        catch(Throwable e){
            if(!firstLogged){firstLogged=true;host.event("histogram_data_invalid",e.toString());}
            return;
        }
        if(onUi){fill(y,y==null?0:y.length);return;}
        synchronized(pendingLock){
            if(closed||!registered)return;
            int n=y==null?0:Math.min(y.length,pending.length);
            if(n>0)System.arraycopy(y,0,pending,0,n);
            pendingLength=n;
            if(!pendingPosted){pendingPosted=true;ui.post(deliverPending);}
        }
    }
    private final short[] none=new short[0];
    private void fill(short[] y,int length){
        if(y!=null&&length!=y.length){
            // Copy is longer than the data: fold only the valid part.
            if(length<=0)y=none;
            else{short[] part=scratch(length);System.arraycopy(y,0,part,0,length);y=part;}
        }
        boolean ok=target.fromSony(y);
        if(!firstLogged){
            firstLogged=true;
            long max=0;for(int i=0;i<LumaHistogram.BINS;i++)max=Math.max(max,target.count(i));
            host.event("histogram_first_data","length="+(y==null?-1:y.length)+" sum="+target.total()+" max_bin="+max
                +" valid="+ok+" after_register_ms="+(SystemClock.uptimeMillis()-registeredAt));
        }
        if(gate.sample(ok,y!=null&&y.length>0&&target.total()==0)){
            unregister();
            supported=false;
            host.event("histogram_disabled","reason=no_data");
        }
        host.updated();
    }
    private short[] scratchBuffer;
    private short[] scratch(int length){
        if(scratchBuffer==null||scratchBuffer.length!=length)scratchBuffer=new short[length];
        return scratchBuffer;
    }

    /** Before the camera is released. Safe to call twice. */
    void close(){
        if(closed)return;
        unregister();closed=true;ui.removeCallbacks(deliverPending);
        if(supported||registrations>0)host.event("histogram_closed","registrations="+registrations+" used="+gate.accepted()+" dropped="+gate.dropped()+" valid="+gate.valid());
        cameraEx=null;
    }
}

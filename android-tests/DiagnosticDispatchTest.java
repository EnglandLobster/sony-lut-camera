package io.github.englandlobster.lutcamera;

import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.lang.reflect.Field;

/** Isolated API 10 app_process. Drive the timer manually, without a camera. */
public final class DiagnosticDispatchTest {
    private static void set(String name,Object value)throws Exception{
        Field field=SupportDiagnostics.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null,value);
    }
    private static String read(File file)throws Exception{
        DataInputStream in=new DataInputStream(new FileInputStream(file));
        try{
            byte[] bytes=new byte[(int)file.length()];
            in.readFully(bytes);
            return new String(bytes,"UTF-8");
        }finally{in.close();}
    }
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception{
        File dir=new File(args[0],"diagnostic-dispatch");
        File log=new File(dir,"CAP0.TXT");
        if(Looper.myLooper()==null)Looper.prepare();
        set("session","isolated");
        set("role","CAP");
        set("flusher",new Handler());
        set("sd",new DiagnosticStore(dir,"CAP","header"));
        SupportDiagnostics.event("camera_open_begin","init");
        SupportDiagnostics.event("armed","one");
        SupportDiagnostics.event("lut_begin","grading");
        SupportDiagnostics.event("lut_native_stage","mapped");
        SupportDiagnostics.event("store_begin","graded");
        SupportDiagnostics.event("store_accepted","queued");
        SupportDiagnostics.flushPending();
        String before=read(log);
        check(before.contains("camera_open_begin"),"durable open checkpoint");
        check(!before.contains("armed")&&!before.contains("lut_begin")&&!before.contains("mapped")&&!before.contains("store_begin")&&!before.contains("store_accepted"),"normal capture hot path stays batched");
        // What the diagnostics thread runs next: the shot so far is on the card
        // before the native LUT or store can take the process down.
        SupportDiagnostics.checkpoint();
        before=read(log);
        check(before.contains("armed")&&before.contains("lut_begin")&&before.contains("mapped")&&before.contains("store_begin")&&before.contains("store_accepted"),"checkpoint inside the shot");
        Thread producer=new Thread(new Runnable(){public void run(){
            for(int i=0;i<210;i++)SupportDiagnostics.event("af_done","index="+i);
            SupportDiagnostics.event("preview_stop_begin","queued");
            SupportDiagnostics.event("preview_stop_done","done");
            SupportDiagnostics.event("next_ready","one");
        }});
        synchronized(SupportDiagnostics.class){
            producer.start();
            producer.join(10000);
            check(!producer.isAlive(),"ordinary producer waited on writer");
        }
        check(read(log).equals(before),"foreground overflow touched disk");
        SupportDiagnostics.event("armed","two");
        SupportDiagnostics.flushPending();
        String after=read(log);
        check(after.contains("diagnostic_overflow")&&after.contains("next_ready")&&!after.contains("\"detail\":\"two\""),"batch boundary");
        SupportDiagnostics.event("store_wait","pending");
        check(read(log).contains("store_wait"),"watchdog");
        SupportDiagnostics.event("failed","verification");
        check(read(log).contains("\"detail\":\"two\"")&&read(log).contains("verification"),"failure drain");
        SupportDiagnostics.event("activity_pause","last");
        SupportDiagnostics.close();
        check(read(log).contains("activity_pause"),"exit drain");
        System.out.println("PASS_DIAGNOSTIC_DISPATCH checkpoints, contention, overflow, timer, consecutive shots, watchdog, failure, close");
    }
}

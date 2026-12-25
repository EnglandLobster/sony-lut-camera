package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.os.*;
import java.io.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Per-process capture/UI recorder. No camera ownership, root, logcat or network. */
final class SupportDiagnostics {
    private static DiagnosticStore internal,sd;
    private static File internalDir,sdDir;
    private static String session,role,metadata,header,bootId;
    private static final DiagnosticBatch batch=new DiagnosticBatch();
    private static final java.util.concurrent.atomic.AtomicLong sequence=new java.util.concurrent.atomic.AtomicLong();
    private static String internalError="",sdError="";
    /** Idle coalescing interval. Active shots are released at next_ready or cancellation. */
    static final long FLUSH_DELAY_MS=1000;
    private static Handler flusher; // guarded by batch
    private static boolean flushScheduled;
    private static final Runnable FLUSH=new Runnable(){public void run(){flushPending();}};
    private static final Runnable CHECKPOINT=new Runnable(){public void run(){checkpoint();}};
    static synchronized void initialize(Context context){
        if(session!=null)return;session=UUID.randomUUID().toString();role="UI";
        try{FileInputStream in=new FileInputStream("/proc/self/cmdline");byte[] b=new byte[256];int n;
            try{n=in.read(b);}finally{in.close();}if(n>0&&new String(b,0,n,"UTF-8").contains(":capture"))role="CAP";
        }catch(Exception e){android.util.Log.w("LutSupport","process role unavailable",e);}
        internalDir=new File(context.getFilesDir(),"diagnostics");sdDir=new File(Environment.getExternalStorageDirectory(),"SONYLUT/DIAG/LOGS");
        String version="unknown";try{android.content.pm.PackageInfo info=context.getPackageManager().getPackageInfo(context.getPackageName(),0);version=info.versionName+" code="+info.versionCode;}catch(Exception ignored){}
        StringBuilder details=new StringBuilder("app="+version+" model="+Build.MODEL+" sdk="+Build.VERSION.SDK_INT+" release="+Build.VERSION.RELEASE+" abi="+Build.CPU_ABI+" max_heap="+Runtime.getRuntime().maxMemory());
        try{
            Class<?> props=Class.forName("com.sony.scalar.sysutil.ScalarProperties");
            for(String field:new String[]{"PROP_MODEL_NAME","PROP_VERSION_PLATFORM"})try{
                details.append(' ').append(field).append('=').append(props.getMethod("getString",String.class).invoke(null,props.getField(field).get(null)));
            }catch(Exception absent){details.append(' ').append(field).append("=unavailable");}
            try{details.append(" firmware=").append(props.getMethod("getFirmwareVersion").invoke(null));}catch(Exception ignored){}
        }catch(Throwable unavailable){details.append(" sony_properties=").append(unavailable.getClass().getSimpleName());}
        try{BufferedReader boot=new BufferedReader(new FileReader("/proc/sys/kernel/random/boot_id"));try{bootId=boot.readLine();details.append(" boot_id=").append(bootId);}finally{boot.close();}}catch(Exception ignored){}
        metadata=details.toString();header=line("session_header",metadata);
        HandlerThread thread=new HandlerThread("LutDiagnostics");thread.start();
        synchronized(batch){flusher=new Handler(thread.getLooper());}
        // The SD card is the journal. Private storage is the camera's settings RAM
        // disk (about 800 KB free on A6300 2.01), backed up at every standby and
        // restored at a cold boot, so it keeps only a small fallback when SD fails.
        String prior="previous=unavailable";
        try{sd=new DiagnosticStore(sdDir,role,header);prior=sd.previousSession(bootId);DiagnosticStore.remove(internalDir,role);}
        catch(Exception e){sdError=e.toString();openFallback();if(internal!=null)prior=internal.previousSession(bootId);}
        event("process_start","role="+role+" pid="+android.os.Process.myPid()+" internal="+(internal!=null)+" sd="+(sd!=null)+" "+memory()+" internal_free="+free(internalDir)+" sd_free="+free(Environment.getExternalStorageDirectory())+" "+powerSettings());
        event("previous_session",prior);
        registerPowerEvents(context.getApplicationContext());
        final Thread.UncaughtExceptionHandler previous=Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler(){public void uncaughtException(Thread thread,Throwable error){
            try{failure("uncaught "+thread.getName(),error);}catch(Throwable ignored){}
            close();
            if(previous!=null)previous.uncaughtException(thread,error);
            else{android.os.Process.killProcess(android.os.Process.myPid());System.exit(10);}
        }});
    }
    private static String line(String event,String detail){return "{\"schema\":1,\"session\":"+DiagnosticText.quote(session)+",\"seq\":"+sequence.getAndIncrement()
        +",\"wall_ms\":"+System.currentTimeMillis()+",\"uptime_ms\":"+SystemClock.elapsedRealtime()+",\"role\":"+DiagnosticText.quote(role)
        +",\"event\":"+DiagnosticText.quote(DiagnosticText.clean(event))+",\"detail\":"+DiagnosticText.quote(DiagnosticText.clean(detail))+"}";}
    static void event(String event,String detail){event(event,detail,false);}

    // The UI and capture callbacks never take the writer lock for ordinary events.
    // Checkpoints may overtake the batch on disk. Readers order by session + seq.
    static void event(String event,String detail,boolean beforePreviewStop){
        try{
            if(beforePreviewStop||DiagnosticStore.durable(event)){
                synchronized(SupportDiagnostics.class){
                    if("closed".equals(event)||"failed".equals(event)||"uncaught".equals(event)
                            ||"capture_interrupted".equals(event)||"system_suspend".equals(event)){
                        batch.endShot();
                        drain(true);
                    }
                    writeEvent(event,detail);
                }
            }else synchronized(batch){
                if(flusher==null)return;
                boolean finished=batch.add(event,line(event,detail));
                if(DiagnosticStore.checkpoint(event)){flusher.removeCallbacks(CHECKPOINT);flusher.post(CHECKPOINT);}
                if(finished||(batch.idle()&&!flushScheduled)){
                    if(finished)flusher.removeCallbacks(FLUSH);
                    flushScheduled=flusher.postDelayed(FLUSH,finished?0:FLUSH_DELAY_MS);
                }
            }
        }catch(Throwable ignored){/* Logging must not fail the camera operation. */}
    }

    private static void drain(boolean all){
        String[] lines=batch.take(all);
        for(String record:lines)append(record,false);
        long dropped=batch.takeDropped();
        if(dropped!=0)append(line("diagnostic_overflow","dropped="+dropped),false);
    }
    private static void writeEvent(String event,String detail){
        if(session!=null)append(line(event,detail),true);
    }
    private static void append(String line,boolean durable){
        if(sd!=null)try{sd.append(line,durable);}catch(Exception e){sdError=e.toString();try{sd.close();}catch(Exception ignored){}sd=null;openFallback();}
        if(sd==null&&internal!=null)try{internal.append(line,durable);}catch(Exception e){internalError=e.toString();try{internal.close();}catch(Exception ignored){}internal=null;}
        if(durable)scheduleRetry();
    }
    private static void scheduleRetry(){
        if((internal!=null&&internal.hasPending())||(sd!=null&&sd.hasPending())){
            synchronized(batch){
                if(!flushScheduled&&flusher!=null)flushScheduled=flusher.postDelayed(FLUSH,FLUSH_DELAY_MS);
            }
        }
    }
    /** Private-storage journal, opened only once the SD journal is unavailable. */
    private static void openFallback(){
        if(internal!=null||internalDir==null||header==null)return;
        try{internal=new DiagnosticStore(internalDir,role,header,DiagnosticStore.FALLBACK_LIMIT,DiagnosticStore.FALLBACK_COUNT);
            internal.append(line("sd_journal_unavailable",DiagnosticText.clean(sdError)),true);}
        catch(Exception e){internalError=e.toString();internal=null;}
    }
    /** Auto power-off delay as the camera reports it; Sony-only, so read reflectively. */
    static String powerSettings(){
        try{Object value=Class.forName("com.sony.scalar.sysutil.didep.Settings").getMethod("getAutoPowerOffTime").invoke(null);return "auto_power_off="+value;}
        catch(Throwable unavailable){return "auto_power_off=unavailable";}
    }
    static final String SONY_SUSPEND="com.android.server.SyncAndroidService.SUSPEND",SONY_RESUME="com.android.server.SyncAndroidService.RESUME";
    /** Records standby and wake as each process sees them; standby writes everything buffered first. */
    private static void registerPowerEvents(Context context){
        try{
            android.content.IntentFilter filter=new android.content.IntentFilter();
            for(String action:new String[]{SONY_SUSPEND,SONY_RESUME,android.content.Intent.ACTION_SCREEN_OFF,android.content.Intent.ACTION_SCREEN_ON})filter.addAction(action);
            context.registerReceiver(new android.content.BroadcastReceiver(){@Override public void onReceive(Context c,android.content.Intent intent){
                String action=intent.getAction();
                String name=SONY_SUSPEND.equals(action)?"system_suspend":SONY_RESUME.equals(action)?"system_resume":android.content.Intent.ACTION_SCREEN_OFF.equals(action)?"screen_off":"screen_on";
                event(name,powerSettings());
            }},filter);
        }catch(Throwable error){event("power_events_unavailable",error.getClass().getSimpleName());}
    }
    /** Activity lifecycle in the journal, so a pause from standby is told apart from a user exit. */
    static void lifecycle(android.app.Activity activity,String stage){
        event("activity_"+stage,activity.getClass().getSimpleName()+" finishing="+activity.isFinishing());
    }
    /** Next time flushPending may try the SD journal again after it failed. */
    private static long sdRetryAt;
    private static final long SD_RETRY_MS=10000;
    /** After the SD journal failed (ENOENT once the card was formatted, or a
     * card swap), events went to the small private fallback. Reopen the SD
     * journal in SONYLUT/DIAG/LOGS when the card takes writes again. The
     * fallback files stay until the next process start, so an export still
     * holds the interval they cover. force: skip the retry interval. */
    static synchronized boolean restoreSd(boolean force){
        if(session==null||sdDir==null||header==null)return sd!=null;
        // A writer whose folder went with a format has not failed yet: its
        // buffered events would be lost at the next flush.
        if(sd!=null&&sdDir.isDirectory())return true;
        long now=SystemClock.elapsedRealtime();if(!force&&now<sdRetryAt)return false;sdRetryAt=now+SD_RETRY_MS;
        try{if(!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState()))return false;}catch(Exception ignored){return false;}
        try{
            if(!sdDir.isDirectory()&&!sdDir.mkdirs())throw new IOException("cannot create diagnostic directory");
            if(sd!=null){try{sd.close();}catch(Exception e){sdError=e.toString();}sd=null;}
            DiagnosticStore restored=new DiagnosticStore(sdDir,role,header);
            if(internal!=null)try{internal.close();}catch(Exception e){internalError=e.toString();}finally{internal=null;}
            sd=restored;String previous=sdError;sdError="";
            writeEvent("sd_journal_restored","previous_error="+DiagnosticText.clean(previous));return true;
        }catch(Exception e){sdError=e.toString();return false;}
    }
    static void restoreSd(){try{restoreSd(true);}catch(Throwable ignored){/* logging must not fail the caller */}}
    /** Diagnostics thread: the shot so far, synced to the card. */
    static synchronized void checkpoint(){
        String[] lines=batch.take(true);
        for(int i=0;i<lines.length;i++)append(lines[i],i==lines.length-1);
    }
    static synchronized void flushPending(){
        synchronized(batch){
            if(flusher==null)return;
            flushScheduled=false;
        }
        if(sd==null)restoreSd(false);
        drain(false);
        if(internal!=null)try{internal.flush(false);}catch(Exception e){internalError=e.toString();try{internal.close();}catch(Exception ignored){}internal=null;}
        if(sd!=null)try{sd.flush(false);}catch(Exception e){sdError=e.toString();try{sd.close();}catch(Exception ignored){}sd=null;openFallback();}
        // Still buffered only when the SD journal was busy (being exported).
        scheduleRetry();
    }
    static void failure(String where,Throwable error){
        try{writeFailure(where,error);}catch(Throwable ignored){event("failed","error details unavailable");}
    }
    private static void writeFailure(String where,Throwable error){
        // Bounded walk avoids allocating an unbounded stack trace during OOM.
        StringBuilder out=new StringBuilder(where+" "+memory());Throwable cause=error;
        for(int depth=0;cause!=null&&depth<5;depth++){
            out.append('\n').append(cause.getClass().getName()).append(": ").append(DiagnosticText.clean(cause.getMessage()));
            StackTraceElement[] frames=cause.getStackTrace();for(int i=0;i<frames.length&&i<24;i++)out.append("\n at ").append(frames[i]);
            if(cause.getCause()==cause)break;cause=cause.getCause();
        }event("failed",out.toString());
    }
    private static String memory(){Runtime r=Runtime.getRuntime();return "heap_used="+(r.totalMemory()-r.freeMemory())+" heap_max="+r.maxMemory()+" native_heap="+Debug.getNativeHeapAllocatedSize();}
    /** Write buffered events before intentional process exit, including fatal Java errors. */
    static synchronized void close(){
        synchronized(batch){
            if(flusher!=null)flusher.removeCallbacks(FLUSH);
            flusher=null;
        }
        drain(true);
        if(internal!=null)try{internal.close();}catch(Exception e){internalError=e.toString();}finally{internal=null;}
        if(sd!=null)try{sd.close();}catch(Exception e){sdError=e.toString();}finally{sd=null;}
    }
    private static String free(File dir){try{StatFs stat=new StatFs(dir.getPath());return Long.toString((long)stat.getAvailableBlocks()*stat.getBlockSize());}catch(Exception e){return "unavailable";}}
    static synchronized File exportReport()throws IOException {
        if(internalDir==null)throw new IOException("diagnostic recorder unavailable");
        restoreSd(true);
        event("export_begin",memory());
        drain(true);
        String summary="LUT Camera diagnostics / schema 1\n"+metadata+"\n"+memory()+"\ninternal_free="+free(internalDir)+" sd_free="+free(Environment.getExternalStorageDirectory())
            +"\ninternal_writer="+(internal!=null)+" sd_writer="+(sd!=null)+"\ninternal_error="+DiagnosticText.clean(internalError)+"\nsd_error="+DiagnosticText.clean(sdError)
            +"\ncapture_recovery_snapshot=\n"+CaptureRecoveryFence.snapshot(internalDir.getParentFile())+"\n\nJSON lines: group by session; order by seq within session, deduplicate by session + seq.\n"
            +"wall_ms may be wrong if the camera clock is unset. uptime_ms is monotonic within one boot.\n"
            +"A capture session without closed may have been interrupted; it is not proof of a crash.\n"
            +"No photos, LUT payloads, network credentials or system logcat are included.\n"
            +"Please describe the visible symptom and the action immediately before it.\n";
        // Sony SD forbids a reader while a writer has the same file open (EBUSY).
        // Closing flushes this process's buffered events and, under this lock,
        // pauses its appends; the other process opens its journal only to flush.
        File report;List<String> skipped=new ArrayList<String>();
        try{
            if(internal!=null)internal.close();if(sd!=null)sd.close();
            report=DiagnosticStore.export(internalDir,sdDir,new File(Environment.getExternalStorageDirectory(),"SONYLUT/DIAG"),summary,skipped);
        }finally{
            if(internal!=null)try{internal.resume();}catch(Exception error){internalError=error.toString();internal=null;}
            if(sd!=null)try{sd.resume();}catch(Exception error){sdError=error.toString();sd=null;}
        }
        int entries=DiagnosticStore.verify(report);String busy=skipped.isEmpty()?"none":DiagnosticStore.join(skipped);
        event("export_complete","bytes="+report.length()+" entries="+entries+" skipped_busy="+busy);
        android.util.Log.i("LutSupport","export_complete bytes="+report.length()+" entries="+entries+" skipped_busy="+busy+" path=SONYLUT/DIAG/REPORT.ZIP");return report;
    }
}

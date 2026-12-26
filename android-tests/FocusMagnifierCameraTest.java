package io.github.englandlobster.lutcamera;

import android.hardware.Camera;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.util.Pair;
import com.sony.scalar.hardware.CameraEx;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The reflection boundary of {@link CameraFocusMagnifier} and
 * {@link FocusModeWatch} on API10: present, missing, empty, refusing and
 * throwing camera interfaces, with the real Handler, Pair and Parameters. */
public final class FocusMagnifierCameraTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}

    static final class Host implements CameraFocusMagnifier.Host {
        boolean allowed=true,ring=true,dmf=true,live=true;int changed;
        public boolean live(){return live;}
        public boolean allowed(){return allowed;}
        public boolean ringAllowed(){return ring;}
        public boolean dmf(){return dmf;}
        public void changed(){changed++;}
    }
    static final class Log implements FocusControls.Log {
        final List<String> lines=new ArrayList<String>();
        public void log(String name,String detail){lines.add(name+" "+detail);}
        boolean has(String part){for(String l:lines)if(l.contains(part))return true;return false;}
        int count(String part){int n=0;for(String l:lines)if(l.contains(part))n++;return n;}
    }
    static Handler ui;
    /** Runs the UI queue for a while, as the looper would. */
    static void pump(final long ms){
        ui.postDelayed(new Runnable(){public void run(){throw new Stop();}},ms);
        try{Looper.loop();}catch(Stop done){}
    }
    static final class Stop extends RuntimeException {}
    static Camera.Parameters parameters(String... pairs)throws Exception{
        Constructor<?> c=Camera.Parameters.class.getDeclaredConstructors()[0];c.setAccessible(true);
        Camera.Parameters p=(Camera.Parameters)c.newInstance(new Object[c.getParameterTypes().length]);
        for(int i=0;i<pairs.length;i+=2)p.set(pairs[i],pairs[i+1]);
        return p;
    }
    static final class Rig {
        final Host host=new Host();final Log log=new Log();final CameraFocusMagnifier magnifier;
        Rig(Object camera,Camera.Parameters p,boolean adjustable,boolean movable){
            magnifier=new CameraFocusMagnifier(ui,host,new FocusJournal(log));
            magnifier.open(camera,p,FocusTarget.NORMAL_VIEW,1.5f,adjustable,movable);
        }
    }
    static Pair<Integer,Integer> at(int x,int y){return new Pair<Integer,Integer>(Integer.valueOf(x),Integer.valueOf(y));}

    public static void main(String[] args)throws Exception{
        if(Looper.myLooper()==null)Looper.prepare();
        ui=new Handler();
        working();afterShot();missing();refusing();unanswered();watch();
        System.out.println("FocusMagnifierCameraTest passed: ring to camera and back, flip, shot, missing/empty/refusing/throwing interfaces, unanswered requests, outside mode changes");
        System.exit(0);
    }

    private static Camera.Parameters full()throws Exception{return parameters("prv-mag-values","100,200","prv-mag-mode","true","prv-mag-time","0");}

    private static void working()throws Exception{
        CameraEx camera=new CameraEx();Rig r=new Rig(camera,full(),true,true);
        check(r.magnifier.supported()&&camera.calls.isEmpty()&&r.log.has("levels=[100, 200] native_on=true native_time_s=0 timeout_ms=0"),"opening only listens "+camera.calls+r.log.lines);
        camera.magnification.onInfoUpdated(true,at(300,-200),camera);
        check(camera.calls.isEmpty(),"nothing runs on Sony's callback thread");pump(20);
        check(camera.calls.equals(Arrays.asList("start 100 300,-200"))&&r.magnifier.active(),"ring magnifies at the AF point "+camera.calls);
        camera.magnification.onChanged(true,590,100,at(300,-200),camera);pump(20);
        check("DMF ×5.9".equals(r.magnifier.label())&&r.host.changed>=2,"label "+r.magnifier.label());
        r.magnifier.viewPattern(FocusTarget.REVERSED_VIEW);
        check(camera.calls.get(1).equals("start 100 -300,-200")&&r.magnifier.displayX()==-300,"flipped monitor "+camera.calls);
        r.magnifier.cycleLevel();check(camera.calls.get(2).equals("start 200 -300,-200"),"second level");
        r.host.allowed=false;r.magnifier.pan(1,0);r.magnifier.cycleLevel();check(camera.calls.size()==3,"not while the camera is busy");
        r.host.allowed=true;
        r.magnifier.onCaptureArmed();
        check(!r.magnifier.active()&&camera.calls.size()==3,"a shot sends nothing to the camera");
        r.magnifier.onLiveView();r.magnifier.onLiveView();
        check(camera.calls.size()==4&&camera.calls.get(3).equals("stop"),"one stop once live view is back, unless the camera said so");
        r.host.dmf=false;r.host.ring=false;
        camera.magnification.onInfoUpdated(true,null,camera);pump(20);check(camera.calls.size()==4,"AF: the ring does nothing");
        r.host.ring=true;check(r.magnifier.start()&&camera.calls.size()==5,"settings row");
        r.magnifier.close();
        check(camera.calls.get(5).equals("stop")&&camera.magnification==null,"close stops and detaches");
        r.magnifier.close();r.magnifier.stop("late");r.magnifier.onLiveView();r.magnifier.viewPattern(FocusTarget.NORMAL_VIEW);
        check(camera.calls.size()==6&&!r.magnifier.start(),"nothing after close");
        // The camera menu's time limit, and a late callback after close.
        camera=new CameraEx();r=new Rig(camera,parameters("prv-mag-values","100","prv-mag-mode","false","prv-mag-time","1"),true,false);
        camera.magnification.onInfoUpdated(true,at(1,1),camera);pump(20);
        check(camera.calls.isEmpty()&&r.magnifier.supported(),"MF Assist off in the camera menu");
        camera.magnification.onInfoUpdated(false,at(1,1),camera);pump(20);
        check(r.magnifier.start()&&camera.calls.get(0).equals("start 100 0,0")&&!r.magnifier.movable(),"by hand, centre only");
        camera.magnification.onChanged(true,590,100,at(0,0),camera);pump(1200);
        check(!r.magnifier.active()&&r.log.has("reason=timeout"),"closes after the menu's time "+r.log.lines);
        CameraEx.PreviewMagnificationListener late=camera.magnification;r.magnifier.close();
        int calls=camera.calls.size();late.onInfoUpdated(true,at(1,1),camera);late.onChanged(true,590,100,null,camera);pump(20);
        check(camera.calls.size()==calls,"late callbacks are dropped");
    }

    private static void afterShot()throws Exception{
        CameraEx camera=new CameraEx();Rig r=new Rig(camera,full(),true,true);
        // Shutter unlocked, live view not back: the firmware would refuse, and
        // two refusals must not switch the magnifier off for the session.
        r.host.live=false;
        for(int i=0;i<3;i++){camera.magnification.onInfoUpdated(true,at(9,9),camera);camera.magnification.onInfoUpdated(false,at(9,9),camera);pump(20);}
        check(!r.magnifier.start()&&camera.calls.isEmpty()&&r.magnifier.supported(),"nothing asked before live view is back");
        r.host.live=true;check(r.magnifier.start(),"then it works");
        camera.magnification.onChanged(true,590,100,at(0,0),camera);pump(20);
        // The camera refuses the stop once, then takes it after the next shot.
        r.magnifier.onCaptureArmed();camera.failStop=true;r.magnifier.onLiveView();
        camera.failStop=false;r.magnifier.onCaptureArmed();r.magnifier.onLiveView();r.magnifier.onLiveView();
        check(camera.calls.equals(Arrays.asList("start 100 0,0","stop","stop")),"refused stop sent again, then no more "+camera.calls);
        // The camera magnifies again by itself after a shot.
        camera.calls.clear();r.host.live=false;
        camera.magnification.onChanged(true,590,100,at(0,0),camera);pump(20);
        check(camera.calls.isEmpty()&&!r.magnifier.active(),"not during the shot");
        r.host.live=true;r.magnifier.onLiveView();check(camera.calls.equals(Arrays.asList("stop")),"but once live view is back");
        camera.magnification.onChanged(true,590,100,at(0,0),camera);pump(20);
        check(camera.calls.size()==2,"at once while live "+camera.calls);
        camera.magnification.onChanged(false,100,0,at(0,0),camera);pump(20);r.magnifier.close();
        check(camera.calls.size()==2,"off reported: nothing left to stop on close "+camera.calls);
    }
    private static void inert(Rig r,CameraEx camera,String what){
        check(!r.magnifier.supported()&&!r.magnifier.start()&&!r.magnifier.active(),what+": never magnifies");
        r.magnifier.cycleLevel();r.magnifier.pan(1,1);r.magnifier.viewPattern(FocusTarget.REVERSED_VIEW);
        r.magnifier.onCaptureArmed();r.magnifier.onLiveView();r.magnifier.stop("test");r.magnifier.close();
        if(camera!=null)for(String c:camera.calls)check(c.startsWith("supported"),what+": no camera write "+camera.calls);
        check(r.host.changed==0,what+": no HUD change");
    }
    private static void missing()throws Exception{
        inert(new Rig(new CameraEx.Bare(),full(),true,true),null,"no methods");
        inert(new Rig(new CameraEx.Bare(),null,true,true),null,"no methods, no parameters");
        CameraEx camera=new CameraEx();inert(new Rig(camera,null,true,true),camera,"null parameters");
        camera=new CameraEx();inert(new Rig(camera,parameters("prv-mag-mode","true"),true,true),camera,"no levels");
        camera=new CameraEx();inert(new Rig(camera,parameters("prv-mag-values","0"),true,true),camera,"only the free-zoom level");
        camera=new CameraEx();Rig r=new Rig(camera,full(),false,true);
        check(camera.magnification==null,"HX60 (no focus ring): not even a listener");inert(r,camera,"wheel focus");
        camera=new CameraEx();camera.supported=parameters("prv-mag-values","100,200");
        r=new Rig(camera,parameters(),true,true);
        check(r.magnifier.supported()&&camera.calls.equals(Arrays.asList("supported 0")),"levels listed only as supported");r.magnifier.close();
    }
    private static void refusing()throws Exception{
        CameraEx camera=new CameraEx();camera.refuseListener=true;
        Rig r=new Rig(camera,full(),true,true);check(r.log.has("af_mag_err listener"),"logged");inert(r,camera,"listener refused");
        camera=new CameraEx();camera.failStart=true;camera.failStop=true;
        r=new Rig(camera,full(),true,true);r.magnifier.start();
        check(!r.magnifier.active()&&r.log.has("af_mag_err start")&&r.log.has("af_mag_err stop"),"a throwing camera returns the keys "+r.log.lines);
        r.magnifier.close();
    }
    private static void unanswered()throws Exception{
        CameraEx camera=new CameraEx();Rig r=new Rig(camera,full(),true,true);
        for(int i=0;i<2;i++){check(r.magnifier.start(),"try "+i);pump(FocusMagnifier.ANSWER_MS+100);check(!r.magnifier.active(),"given up "+i);}
        check(!r.magnifier.supported()&&!r.magnifier.start()&&r.log.count("reason=no_answer")==2,"not offered again "+r.log.lines);
        check(camera.calls.equals(Arrays.asList("start 100 0,0","stop","start 100 0,0","stop")),"camera left clean "+camera.calls);
        r.magnifier.close();
    }
    private static void watch()throws Exception{
        final List<String> seen=new ArrayList<String>();
        FocusModeWatch.Observer observer=new FocusModeWatch.Observer(){public void reported(String mode,String af){seen.add(mode+"/"+af);}};
        CameraEx camera=new CameraEx();FocusModeWatch watch=new FocusModeWatch(ui,observer);
        check(watch.open(camera)==null&&camera.settings!=null,"listening");
        CameraEx.SettingChangedListener l=camera.settings;
        l.onChanged(new int[]{6},parameters("focus-mode","manual"),camera);l.onChanged(null,null,camera);
        l.onChanged(new int[]{2},null,camera);l.onChanged(new int[]{2},parameters(),camera);pump(20);
        check(seen.isEmpty(),"other settings and empty reports ignored "+seen);
        l.onChanged(new int[]{7,2},parameters("focus-mode","manual","af-mode","af-s"),camera);pump(20);
        check(seen.equals(Arrays.asList("manual/af-s")),"lens switched to MF "+seen);
        l.onChanged(new int[]{2},parameters("focus-mode","auto"),camera);watch.close();pump(20);
        check(seen.size()==1&&camera.settings==null,"closed");
        check("NoSuchMethodException".equals(new FocusModeWatch(ui,observer).open(new CameraEx.Bare())),"missing method");
        new FocusModeWatch(ui,observer).close();
    }
}

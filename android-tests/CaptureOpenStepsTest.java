package io.github.englandlobster.lutcamera;

import java.util.*;

/** Opening the camera in steps: the order, and no camera call after MENU, a
 * pause, a lost surface or a failure arrives between (or during) two steps. */
public final class CaptureOpenStepsTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    /** A UI queue and a session whose close() releases what was opened. */
    static final class Session implements CaptureOpenSteps.Host {
        final List<Runnable> queue=new ArrayList<Runnable>();final List<String> log=new ArrayList<String>();
        boolean stopped;int stopDuring,failDuring,interrupted,failures;
        final CaptureOpenSteps steps=new CaptureOpenSteps(this);
        public boolean stopped(){return stopped;}
        public void run(int step)throws Exception{log.add("run"+step);if(step==stopDuring)stopped=true;if(step==failDuring)throw new Exception("refused");}
        public void show(int step){log.add("show"+step);}
        public void post(Runnable next){queue.add(next);}
        public void interrupted(int next){interrupted++;log.add("stop"+next);}
        public void failed(Throwable error){failures++;stopped=true;log.add("failed");}
        /** Delivers messages; the event arrives after this many steps. */
        void loop(int eventAfter){for(int i=0;!queue.isEmpty();i++){if(i==eventAfter)stopped=true;queue.remove(0).run();}}
    }
    public static void main(String[] args){
        Session s=new Session();s.steps.start();
        require(s.log.toString().equals("[show2]"),"nothing opens before the card is drawn");
        s.loop(-1);
        require(s.log.toString().equals("[show2, run2, show3, run3, show4, run4, show5, run5]")&&s.interrupted==0,"order "+s.log);
        for(int after=0;after<4;after++){
            s=new Session();s.steps.start();s.loop(after);
            String last="stop"+(after+2);
            require(s.interrupted==1&&s.log.get(s.log.size()-1).equals(last)&&!s.log.contains("run"+(after+2)),"event before step "+(after+2)+": "+s.log);
        }
        for(int during=2;during<5;during++){
            s=new Session();s.stopDuring=during;s.steps.start();s.loop(-1);
            require(s.interrupted==1&&!s.log.contains("show"+(during+1))&&!s.log.contains("run"+(during+1)),"ended during step "+during+": "+s.log);
        }
        for(int fail=2;fail<=5;fail++){
            s=new Session();s.failDuring=fail;s.steps.start();s.loop(-1);
            require(s.failures==1&&s.interrupted==0&&s.log.get(s.log.size()-1).equals("failed"),"failure in step "+fail+": "+s.log);
        }
        System.out.println("PASS_CAPTURE_OPEN_STEPS order kept; MENU / pause / surface loss / failure between or during steps stops every later camera call");
    }
}

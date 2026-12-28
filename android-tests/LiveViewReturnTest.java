package io.github.englandlobster.lutcamera;

/** Replays shots from field journals through {@link LiveViewReturn}: times are ms from
 * the shutter key, in the order store returned, rearm requested, shutter unlocked,
 * viewfinder opened by a half press (0: none), then every PreviewStart. */
public final class LiveViewReturnTest {
    private static final Object[][] SHOTS={
        // The camera's picture review off: its own notice comes right after the shutter.
        {"ILCE-7 review off",new int[]{3865,4194,4259,6388,171,4231},4259},
        {"ILCE-6000 review off",new int[]{4681,5222,5281,6253,117,5268},5281},
        {"ILCE-7M2 review off",new int[]{11236,12008,12066,17508,322,12053},12066},
        {"ILCE-7RM2 review off",new int[]{4662,5379,5614,32660,268,5393},5614},
        // Review on: the camera returns by itself about 1.85 s after the store.
        {"ILCE-7M2 review on",new int[]{7784,8544,8711,0,8643,9552},9552},
        {"ILCE-7SM2 review on",new int[]{3006,4083,4148,6064,4135,4840},4840},
        {"ILCE-7RM2 review on",new int[]{3767,4341,4424,10120,4406,5599},5599},
        // Ended early by a half press.
        {"ILCE-6300 +RAW, half press",new int[]{4755,5418,5454,6007,5444,6418},6418},
        // The review ended before the app rearmed: nothing left to wait for.
        {"ILCE-7 late rearm",new int[]{5744,7959,8019,14788,7700,7999},8019},
        {"ILCE-6300 original + graded",new int[]{5798,8779,8812,0,7661,8802},8812},
        // Both notices inside the rearm.
        {"ILCE-6300 both while rearming",new int[]{6033,7729,8544,0,8257,8260},8544},
    };

    public static void main(String[] args)throws Exception{
        for(Object[] shot:SHOTS){
            LiveViewReturn live=new LiveViewReturn();
            int[] t=(int[])shot[1];long back=replay(live,t,t[3]);
            check(back==((Integer)shot[2]).intValue(),shot[0]+": live view back at "+back+", journal "+shot[2]);
        }
        // Review off on a series: every shot is ready as soon as the shutter is unlocked.
        LiveViewReturn live=new LiveViewReturn();
        for(int i=0;i<5;i++)check(replay(live,(int[])SHOTS[1][1],0)==5281,"review off never waits, shot "+i);

        // 10 s in the camera menu: the camera's notice, not the limit, ends the wait.
        live=new LiveViewReturn();live.armed();live.notice();live.rearmed(1000);
        check(live.settle(10700)==null&&live.waiting(),"a 10 s review is waited for");
        live.notice();check("camera_notice".equals(live.settle(10850)),"10 s review");

        // A body without the second notice: bounded once, then never again.
        live=new LiveViewReturn();live.armed();live.notice();live.rearmed(1000);
        check(live.fallbackIn(1000)==LiveViewReturn.LIMIT_MS&&live.settle(11999)==null,"waits up to the limit");
        check("limit".equals(live.settle(12000))&&!live.waiting()&&live.settle(12001)==null,"the wait always ends, once");
        live.armed();live.notice();live.rearmed(20000);
        check("no_signal_on_this_body".equals(live.settle(20000)),"later shots do not wait");
        // The notice turns up after all: trust it again.
        live.notice();live.armed();live.notice();live.rearmed(30000);
        check(live.settle(30000)==null&&live.waiting(),"signal seen: waited for again");

        // A half press shortens the wait on any body.
        live=new LiveViewReturn();
        for(int i=0;i<2;i++){
            live.armed();live.notice();live.rearmed(1000);live.halfPressed(2000);live.halfPressed(2900);
            check(live.fallbackIn(2000)==LiveViewReturn.HALF_PRESS_MS&&live.settle(3499)==null,"half press: first press counts");
            check("half_press_timeout".equals(live.settle(3500)),"half press ends the wait");
        }
        live.armed();live.notice();live.rearmed(1000);
        check("no_signal_on_this_body".equals(live.settle(1000)),"two unanswered half presses: no signal");

        // A press the camera refuses takes nothing back and gives nothing away.
        live=new LiveViewReturn();live.armed();live.notice();live.rearmed(1000);live.halfPressed(1500);
        live.armed();check(!live.waiting(),"no claim while the attempt runs");
        live.canceled();check(live.waiting()&&live.settle(1600)==null,"refused press: still waiting");
        live.armed();live.notice();live.canceled();
        check("camera_notice".equals(live.settle(1700)),"live view came back during the refused press");
        live.armed();live.canceled();check(!live.waiting(),"refused press in live view: nothing to wait for");

        // A press the camera takes: the interrupted wait is over, the new shot counts afresh.
        live=new LiveViewReturn();live.armed();live.notice();live.rearmed(1000);
        live.armed();live.notice();live.rearmed(5000);live.canceled();
        check(live.waiting()&&live.settle(5001)==null,"a late cancel does not bring the old wait back");
        live.reset();check(!live.waiting()&&live.settle(99999)==null&&live.fallbackIn(0)==-1,"reset ends the wait silently");

        wiring();
        System.out.println("PASS live view return: 11 field timelines, picture review on/off/10 s, bounded fallback, refused presses");
    }

    /** First time after the unlock at which the app may call live view back. */
    private static long replay(LiveViewReturn live,int[] t,int half){
        live.armed();long back=-1;
        for(long now=0;now<t[2]+LiveViewReturn.LIMIT_MS+10&&back<0;now++){
            for(int i=4;i<t.length;i++)if(t[i]==now)live.notice();
            if(now==t[2])live.rearmed(now);
            if(half>0&&now==half)live.halfPressed(now);
            String source=live.settle(now);
            if(source!=null){check(source.equals("camera_notice"),"fallback used: "+source);back=now;}
        }
        return back;
    }

    private static void wiring()throws Exception{
        java.io.File file=new java.io.File("android/capture/PreJpegProbeActivity.java");
        if(!file.isFile())return; // on the emulator
        String s=new String(read(file),"UTF-8");
        String ready=part(s,"private void completeRearm(","private void checkLiveView(");
        check(ready.contains("liveView.rearmed(nextReadyAt)")&&!ready.contains("STATUS_READY"),"unlocking alone never turns the dot green");
        String check=part(s,"private void checkLiveView(","private void showViewfinder(");
        check(check.contains("waiting?QuickCaptureMode.STATUS_SAVING:QuickCaptureMode.STATUS_READY"),"the dot follows live view");
        check(part(s,"private void productLive(","productHud.qualityLabel").contains("||liveView.waiting()"),"a redrawn viewfinder keeps the dot yellow");
        String cancel=part(s,"private void cancelShutter(","private void arm(");
        check(cancel.contains("liveView.canceled()")&&cancel.contains("checkLiveView(false)"),"a refused press keeps its own hint");
        check(!s.contains("AutoPictureReview")&&!s.contains("PictureReviewTime"),"the menu's picture review time is neither read nor changed");
        check(part(s,"private void queuedConfirmed(","private void queuedHandedOff(").contains("storeSettled()")&&part(s,"private void queuedHandedOff(","private void lateReceipt(").contains("storeSettled()")
            &&part(s,"private void storeSettled(","private void pairHandedOff(").contains("quickCaptureLive()"),"a settled slow save takes its page down");
        // A shutter stop acknowledged late must not lock the library until a cold boot.
        check(!part(s,"private void handBackShutter(","private boolean release(").contains("cleanupFailed=true"),"a late stop acknowledgement is not a failed release");
        check(part(s,"private void failure(","private String[] shotOutcome(").contains("deferredFailure=where"),"a failure during a pending save is raised afterwards");
    }
    private static String part(String s,String from,String to){
        int a=s.indexOf(from),b=s.indexOf(to,a);check(a>=0&&b>a,"source marker "+from);return s.substring(a,b);
    }
    private static byte[] read(java.io.File file)throws Exception{
        java.io.RandomAccessFile in=new java.io.RandomAccessFile(file,"r");
        try{byte[] b=new byte[(int)in.length()];in.readFully(b);return b;}finally{in.close();}
    }
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
}

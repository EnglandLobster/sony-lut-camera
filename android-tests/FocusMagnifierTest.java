package io.github.englandlobster.lutcamera;

import java.util.Arrays;

/** Host tests for {@link FocusMagnifier}: MF Assist / DMF ring trigger,
 * ratio cycling, panning + flip-screen mirroring, timeout policy, async
 * firmware callback races, missing answers, captures and minimap geometry. */
public final class FocusMagnifierTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static final FocusMagnifier.Action NONE=FocusMagnifier.Action.NONE,START=FocusMagnifier.Action.START,
        KEEP=FocusMagnifier.Action.KEEP,STOP=FocusMagnifier.Action.STOP;
    private static FocusMagnifier magnifier(long timeout){
        return new FocusMagnifier(new FocusMagnifier.Settings(new int[]{200,100},timeout,true,true));
    }

    public static void main(String[] args){
        // Levels: ignores <=0 (Sony arbitrary-zoom sentinel), deduplicates, sorts ascending.
        check(Arrays.equals(FocusMagnifier.sanitizeLevels(new int[]{0,200,100,200,-1}),new int[]{100,200}),"sanitized 100/200 levels");
        check(FocusMagnifier.sanitizeLevels(new int[0]).length==0&&FocusMagnifier.sanitizeLevels(null).length==0,"no levels");
        check(Arrays.equals(FocusMagnifier.parseLevels("100, 200"),new int[]{100,200}),"prv-mag-values as the A6300 lists it");
        check(Arrays.equals(FocusMagnifier.parseLevels("0,x,200"),new int[]{200}),"unreadable levels left out");
        check(FocusMagnifier.parseLevels(null).length==0&&FocusMagnifier.parseLevels("").length==0,"missing key");

        // The camera menu's MF Assist setting and time.
        check(FocusMagnifier.ringEnabled("true")&&FocusMagnifier.ringEnabled(null)&&!FocusMagnifier.ringEnabled("false"),"MF Assist off in the camera menu");
        check(FocusMagnifier.resolveTimeoutMs(true,"2")==2000L&&FocusMagnifier.resolveTimeoutMs(true,"5")==5000L,"native seconds");
        check(FocusMagnifier.resolveTimeoutMs(true,"0")==0L,"no limit");
        check(FocusMagnifier.resolveTimeoutMs(false,"0")==5000L&&FocusMagnifier.resolveTimeoutMs(false,"2")==2000L,"assist off");
        check(FocusMagnifier.resolveTimeoutMs(true,null)==5000L&&FocusMagnifier.resolveTimeoutMs(true,"none")==5000L,"unknown -> 5s default");

        ring();unavailable();pan();levels();answers();captures();shotOrder();geometry();
        System.out.println("FocusMagnifierTest passed: levels, camera settings, ring trigger, cycling, panning/reversed view, unanswered requests, captures, minimap");
    }

    private static void ring(){
        FocusMagnifier m=magnifier(5000L);
        check(m.supported()&&!m.active()&&m.levelCount()==2,"initial inactive");
        check(m.onRing(true,true,200,-100,false,1000L)==NONE&&!m.active()&&m.ringTurning(),"ring not allowed now");
        check(m.onRing(false,true,200,-100,false,1100L)==NONE&&!m.ringTurning(),"ring stop while inactive is only noted");
        check(m.onRing(true,true,200,-100,true,2000L)==START,"ring starts magnification in DMF");
        check(m.active()&&m.level()==100&&m.x()==200&&m.y()==-100,"level 100 at the AF position");
        check(m.nextTimer()==2000L+FocusMagnifier.ANSWER_MS,"only the answer is awaited while the ring turns");
        check("DMF 1/2".equals(FocusMagnifier.formatLabel("DMF",m.actualRatio(),m.levelIndex(),m.levelCount())),"pre-ratio label");
        check(m.onRing(true,true,0,0,true,2200L)==KEEP&&m.x()==200,"continued turning keeps the view");
        check(m.onChanged(true,680,100)&&m.actualRatio()==680,"firmware reports 6.8x");
        check("DMF ×6.8".equals(FocusMagnifier.formatLabel("DMF",m.actualRatio(),m.levelIndex(),m.levelCount())),"6.8x label");
        check(m.nextTimer()==0,"no timer while the ring turns");
        // A stop reported while panels or a capture were in the way still counts.
        check(m.onRing(false,true,0,0,false,2500L)==KEEP&&m.nextTimer()==7500L,"ring stop arms timeout");
        check(m.onTimer(7499L)==NONE&&m.active(),"before the deadline stays active");
        check(m.onTimer(7500L)==STOP&&!m.active()&&m.nextTimer()==0,"timeout stops");
        // MF: no AF position, so the view reopens where it was.
        check(m.onRing(true,false,900,900,true,8000L)==START&&m.x()==200&&m.y()==-100,"MF reopens at the last position");
        m.stop();
        FocusMagnifier endless=magnifier(0L);
        endless.onRing(true,false,0,0,true,0L);endless.onChanged(true,680,100);endless.onRing(false,false,0,0,true,10L);
        check(endless.nextTimer()==0&&endless.onTimer(1000000L)==NONE,"no limit, as set on the camera");
    }

    private static void unavailable(){
        FocusMagnifier none=new FocusMagnifier(new FocusMagnifier.Settings(null,0,false,false));
        check(!none.supported()&&none.onRing(true,true,0,0,true,1L)==NONE&&none.start(1L)==NONE&&!none.active(),"no levels: nothing ever starts");
        check(none.cycleLevel(1L)==NONE&&none.pan(1,0,1L)==NONE&&!none.capture()&&!none.liveAgain()&&!none.stop(),"and every other input is inert");
        FocusMagnifier off=new FocusMagnifier(new FocusMagnifier.Settings(new int[]{100,200},5000,false,true));
        check(off.onRing(true,true,0,0,true,1L)==NONE,"MF Assist off: the ring does not magnify");
        check(off.start(2L)==START&&off.active(),"the settings row still does");
        FocusMagnifier fixed=new FocusMagnifier(new FocusMagnifier.Settings(new int[]{100},5000,true,false));
        check(fixed.onRing(true,true,500,300,true,1L)==START&&fixed.x()==0&&fixed.y()==0,"centre-only body gets the centre");
        check(fixed.pan(1,1,2L)==KEEP&&fixed.x()==0,"and cannot pan");
        check(fixed.cycleLevel(3L)==STOP&&!fixed.active(),"one level: the centre key leaves");
    }

    private static void pan(){
        FocusMagnifier m=magnifier(5000L);
        m.onRing(true,true,200,-100,true,0L);m.onChanged(true,1360,100);
        int step=40;
        check(m.pan(1,0,100L)==START&&m.x()==200+step&&m.y()==-100,"pan right");
        // Flipped monitor: Sony's app sends -x and sends it again on the flip.
        check(m.displayX()==240&&m.viewPattern(FocusTarget.REVERSED_VIEW,200L)==START&&m.displayX()==-240&&m.x()==240,"flip mirrors what the camera is given");
        check(m.viewPattern(FocusTarget.REVERSED_VIEW,210L)==NONE,"same side again");
        check(m.pan(1,0,300L)==START&&m.displayX()==-200&&m.x()==200,"right on the flipped screen moves right there");
        check(m.viewPattern(FocusTarget.NORMAL_VIEW,400L)==START&&m.displayX()==200,"flip back");
        int lim=m.panLimitX();
        check(lim==1000-Math.round(100000f/1360)&&lim==m.panLimitY(),"pan limit at 13.6x: "+lim);
        for(int i=0;i<40;i++)m.pan(1,-1,500L+i);
        check(m.x()==lim&&m.y()==-lim,"clamped at the frame edge ("+m.x()+","+m.y()+")");
        check(m.pan(1,-1,4000L)==KEEP,"at the edge only the timeout restarts");
        FocusMagnifier idle=magnifier(5000L);
        check(idle.viewPattern(FocusTarget.REVERSED_VIEW,0L)==NONE,"a flip without magnification sends nothing");
        check(idle.onRing(true,true,300,0,true,1L)==START&&idle.x()==300&&idle.displayX()==-300,"AF position mirrored for the camera");
    }

    private static void levels(){
        FocusMagnifier m=magnifier(5000L);
        m.onRing(true,true,950,950,true,0L);
        check(m.x()==950,"the first request keeps the AF position");
        check(m.onChanged(true,590,100)&&m.x()==m.panLimitX()&&m.y()==m.panLimitY(),"then stays inside the frame");
        check(m.cycleLevel(100L)==START&&m.level()==200,"next level");
        // Sony reports the old view ending before the new one starts.
        check(!m.onChanged(false,0,0)&&m.active(),"off between two levels is not the end");
        check(!m.onChanged(true,590,100)&&m.actualRatio()==590,"a late answer for the old level is ignored");
        check(m.onChanged(true,1170,200)&&m.actualRatio()==1170&&m.active(),"second level confirmed");
        check(m.cycleLevel(200L)==STOP&&!m.active(),"leaves after the highest level");
        check(m.cycleLevel(300L)==NONE,"the centre key does nothing outside");
        // A stop followed at once by a new start.
        check(m.start(1000L)==START&&m.stop()&&m.start(1050L)==START,"started again immediately");
        check(!m.onChanged(false,0,0)&&m.active()&&m.onChanged(true,590,100)&&m.onTimer(1050L+FocusMagnifier.ANSWER_MS)==NONE&&m.active(),"the first view's end does not close the second");
        check(m.onChanged(false,0,0)&&!m.active(),"the firmware's own cancel closes the view");
        check(!m.onChanged(true,590,100)&&!m.active(),"late on ignored");
    }

    private static void answers(){
        FocusMagnifier m=magnifier(0L);
        m.start(0L);
        check(m.nextTimer()==FocusMagnifier.ANSWER_MS&&m.onTimer(FocusMagnifier.ANSWER_MS-1)==NONE,"waits for the camera");
        check(m.onTimer(FocusMagnifier.ANSWER_MS)==STOP&&!m.active()&&m.supported(),"no answer: the keys go back");
        m.start(5000L);m.onChanged(false,0,0);
        check(m.onTimer(5000L+FocusMagnifier.ANSWER_MS)==STOP&&!m.supported(),"refused twice: not offered again this session");
        check(m.start(9000L)==NONE&&m.onRing(true,true,0,0,true,9000L)==NONE,"ring and row stay quiet");
        FocusMagnifier ok=magnifier(0L);
        ok.start(0L);ok.onTimer(FocusMagnifier.ANSWER_MS);
        ok.start(5000L);ok.onChanged(true,590,100);
        check(ok.unanswered()==0,"an answer clears the count");
        // Panning without a new report is fine once the view is confirmed.
        ok.pan(1,0,6000L);
        check(ok.onTimer(6000L+FocusMagnifier.ANSWER_MS)==NONE&&ok.active()&&ok.nextTimer()==0,"silent pan keeps the view");
        ok.pan(1,0,9000L);ok.onChanged(false,0,0);
        check(ok.onTimer(9000L+FocusMagnifier.ANSWER_MS)==STOP&&!ok.active()&&ok.supported(),"the view ended during a pan");
    }

    private static void captures(){
        FocusMagnifier m=magnifier(0L);
        m.onRing(true,true,0,0,true,0L);m.onChanged(true,590,100);
        check(m.capture()&&!m.active()&&!m.ringTurning()&&m.nextTimer()==0,"a shot clears the local state without a camera call");
        check(!m.capture(),"a second shot has nothing to clear");
        check(m.liveAgain()&&!m.liveAgain(),"never told it ended: stop once when live view is back");
        m.start(100L);m.onChanged(true,590,100);m.capture();
        check(!m.onChanged(false,0,0)&&!m.liveAgain(),"the firmware ended it itself");
        m.start(200L);m.capture();
        check(m.start(300L)==START&&!m.liveAgain(),"a new view before the check is left alone");
        check(m.stop()&&!m.stop(),"stop once");
        check(!m.liveAgain(),"no capture, nothing to check");
        m.unconfirmed();
        check(m.liveAgain()&&!m.liveAgain(),"a refused stop is sent again");
        m.unconfirmed();m.start(400L);
        check(!m.liveAgain(),"a view of our own replaces it");m.unconfirmed();m.stop();
        check(!m.liveAgain(),"and is not mistaken for a leftover");
    }

    /** The order of a shot taken from the magnified view, as the capture page
     * runs it: arm, the app's preview request, unlock, end of the picture
     * review (one message), the camera's own notice, then the one stop. */
    private static void shotOrder(){
        // Review on, ended by the app; standard and quick capture alike.
        FocusMagnifier m=magnifier(0L);LiveViewReturn live=new LiveViewReturn();
        m.start(0L);m.onChanged(true,590,100);
        live.armed();check(m.capture(),"arm clears the view");
        live.notice();live.rearmed(1000L);
        check(!live.back()&&live.settle(1000L)==null&&live.waiting(),"unlocked, review still on: end it, send no stop yet");
        live.notice();
        check("camera_notice".equals(live.settle(1100L))&&!live.waiting()&&m.liveAgain(),"live view back: now the stop");
        // Quick capture: the next press comes before live view is back.
        m.start(2000L);m.onChanged(true,590,100);live.armed();m.capture();live.notice();live.rearmed(3000L);
        live.armed();check(!m.capture()&&live.settle(3010L)==null,"second press: the first wait ends without a verdict");
        live.notice();live.notice();live.rearmed(6000L);
        check("camera_notice".equals(live.settle(6001L))&&m.liveAgain()&&!m.liveAgain(),"the stop is still owed, once, after the second shot");
        // A press the camera refused while the previous review was still on.
        m.start(7000L);m.onChanged(true,590,100);live.armed();m.capture();live.notice();live.rearmed(8000L);
        live.armed();m.capture();live.canceled();
        check(live.waiting(),"the earlier wait is back, so the stop waits with it");
        live.notice();check("camera_notice".equals(live.settle(8100L))&&m.liveAgain(),"and follows it");
        // Review off in the camera menu: live view is back before the unlock.
        m.start(9000L);m.onChanged(true,590,100);live.armed();m.capture();live.notice();live.notice();live.rearmed(9500L);
        check(live.back()&&"camera_notice".equals(live.settle(9500L))&&m.liveAgain(),"no review to end, the stop follows at once");
        // The camera reported the end itself: nothing to send.
        m.start(9900L);m.onChanged(true,590,100);live.armed();m.capture();m.onChanged(false,100,0);
        live.notice();live.notice();live.rearmed(9950L);live.settle(9950L);
        check(!m.liveAgain(),"no stop when the camera said so");
    }

    private static void geometry(){
        FocusMagnifier m=magnifier(0L);
        float[] box=new float[4];
        FocusMagnifier.minimapBox(0,0,100f,100f,box);
        check(near(box[0],0.45f)&&near(box[2],0.55f)&&near(box[1],0.45f)&&near(box[3],0.55f),"10x centered box");
        FocusMagnifier.minimapBox(1000,1000,200f,200f,box);
        check(box[0]>=0f&&near(box[2],1f)&&box[1]>=0f&&near(box[3],1f),"edge box stays inside [0,1]");
        // Sony getMagnifyingFrameSize: 3:2 plain, 16:9 taller, 4:3 and 1:1 wider.
        m.start(0L);m.onChanged(true,500,100);
        float[][] shapes={{3f/2,200f,200f},{16f/9,200f,200f*32/27},{4f/3,225f,200f},{1f,300f,200f},{0f,200f,200f}};
        for(float[] s:shapes){
            m.aspect(s[0]);
            check(near(m.halfWidth(),s[1])&&near(m.halfHeight(),s[2]),"window for "+s[0]+": "+m.halfWidth()+"x"+m.halfHeight());
        }
        m.aspect(1f);
        check(m.panLimitX()==700&&m.panLimitY()==800,"pan limits follow the shape");
    }
    private static boolean near(float a,float b){return Math.abs(a-b)<0.01f;}
}

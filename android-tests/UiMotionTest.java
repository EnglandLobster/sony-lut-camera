package io.github.englandlobster.lutcamera;

import java.lang.reflect.Method;

/** Fixed-point UI motion (UiMotion) and the LUT library choreography built on
 * it (HomeMotion): curve end points and shape, the spring keyframes, morphing
 * boxes, retargeting in mid-flight without a jump, time-based completion with
 * skipped frames, motion switched off, and no allocation per frame.
 * Java 7 / API10: runs on the host and in the API10 emulator. */
public final class UiMotionTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static void near(float actual,float expected,float tolerance,String why){
        if(Math.abs(actual-expected)>tolerance)throw new AssertionError(why+": "+actual+" != "+expected);
    }
    private static final int MAX=UiMotion.PROGRESS_MAX;

    public static void main(String[] args)throws Exception{
        clamp();
        easing();
        spring();
        interpolation();
        morphRect();
        tweenClock();
        valueRetarget();
        rectRetarget();
        frameSkipping();
        reducedMotion();
        homeFocus();
        homePanel();
        homeScroll();
        homePagesAndFade();
        homeMotionOff();
        String allocation=allocations();
        System.out.println("PASS_UI_MOTION curves, spring 0/870/1072/1012/1024, morph, retarget, time-based settle, motion off; "+allocation);
    }

    private static void clamp(){
        require(UiMotion.clamp(-1)==0&&UiMotion.clamp(Integer.MIN_VALUE)==0,"clamp below");
        require(UiMotion.clamp(0)==0&&UiMotion.clamp(1)==1&&UiMotion.clamp(1023)==1023&&UiMotion.clamp(1024)==1024,"clamp inside");
        require(UiMotion.clamp(1025)==1024&&UiMotion.clamp(Integer.MAX_VALUE)==1024,"clamp above");
    }

    private static void easing(){
        require(UiMotion.easeOutCubic(0)==0&&UiMotion.easeOutCubic(MAX)==MAX,"easeOutCubic end points");
        require(UiMotion.easeInOutCubic(0)==0&&UiMotion.easeInOutCubic(MAX)==MAX,"easeInOutCubic end points");
        require(UiMotion.easeOutCubic(-50)==0&&UiMotion.easeOutCubic(5000)==MAX&&UiMotion.easeInOutCubic(-50)==0&&UiMotion.easeInOutCubic(5000)==MAX,"easing clamps its input");
        // 1024 - 512^3 / 1024^2 = 896; the ease-in-out curve is symmetric about its middle.
        require(UiMotion.easeOutCubic(512)==896,"easeOutCubic(512) = 896, got "+UiMotion.easeOutCubic(512));
        require(UiMotion.easeOutCubic(256)==592,"easeOutCubic(256) = 592, got "+UiMotion.easeOutCubic(256));
        require(UiMotion.easeInOutCubic(512)==512&&UiMotion.easeInOutCubic(256)==64&&UiMotion.easeInOutCubic(768)==960,"easeInOutCubic quarter points");
        for(int p=1;p<=MAX;p++){
            require(UiMotion.easeOutCubic(p)>=UiMotion.easeOutCubic(p-1),"easeOutCubic monotonic at "+p);
            require(UiMotion.easeInOutCubic(p)>=UiMotion.easeInOutCubic(p-1),"easeInOutCubic monotonic at "+p);
            require(UiMotion.easeOutCubic(p)>=p,"easeOutCubic is ahead of linear at "+p);
            require(UiMotion.easeOutCubic(p)<=MAX&&UiMotion.easeInOutCubic(p)<=MAX,"easing stays in range at "+p);
            require(Math.abs(UiMotion.easeInOutCubic(p)+UiMotion.easeInOutCubic(MAX-p)-MAX)<=1,"easeInOutCubic symmetry at "+p);
        }
        require(UiMotion.curve(UiMotion.LINEAR,300)==300&&UiMotion.curve(UiMotion.LINEAR,2000)==MAX,"linear curve");
        require(UiMotion.curve(UiMotion.EASE_OUT,512)==896&&UiMotion.curve(UiMotion.EASE_IN_OUT,256)==64&&UiMotion.curve(UiMotion.SPRING,768)==1072,"curve selector");
    }

    private static void spring(){
        int[] time={0,512,768,896,1024},value={0,870,1072,1012,1024};
        for(int i=0;i<time.length;i++)require(UiMotion.spring(time[i])==value[i],"spring("+time[i]+") = "+value[i]+", got "+UiMotion.spring(time[i]));
        require(UiMotion.spring(-10)==0&&UiMotion.spring(4096)==MAX,"spring clamps its input");
        int peak=0,peakAt=0;
        for(int p=0;p<=MAX;p++){
            int v=UiMotion.spring(p);
            if(v>peak){peak=v;peakAt=p;}
            if(p>0){
                int step=v-UiMotion.spring(p-1);
                // Rise to the peak, fall back to 1012, rise to rest: never the other way.
                if(p<=768)require(step>=0,"spring rises to its peak at "+p);
                else if(p<=896)require(step<=0,"spring falls after its peak at "+p);
                else require(step>=0,"spring settles upward at "+p);
                require(Math.abs(step)<=4,"spring is continuous at "+p+" (step "+step+")");
            }
        }
        // +4.7 %: 1072 / 1024.
        require(peak==1072&&peakAt==768,"spring peaks once at 768 with 1072, got "+peak+" at "+peakAt);
        // CameraPage sizes its redraw area with this peak (SPRING_PEAK).
        for(int p=0;p<=MAX;p++)require(UiMotion.spring(p)>=0&&UiMotion.spring(p)<=1072,"spring stays within 0..1072 at "+p);
        require(UiMotion.smoothSegment(0,870,0,512)==0&&UiMotion.smoothSegment(0,870,512,512)==870&&UiMotion.smoothSegment(0,870,256,512)==435,"smoothSegment end points and middle");
        require(UiMotion.smoothSegment(1072,1012,64,128)==1042,"smoothSegment falls through its middle");
        require(UiMotion.smoothSegment(5,9,3,0)==9&&UiMotion.smoothSegment(5,9,-1,10)==5&&UiMotion.smoothSegment(5,9,11,10)==9,"smoothSegment outside its span");
    }

    private static void interpolation(){
        require(UiMotion.interpolate(100,300,0)==100&&UiMotion.interpolate(100,300,MAX)==300&&UiMotion.interpolate(100,300,512)==200,"interpolate up");
        require(UiMotion.interpolate(300,100,256)==250&&UiMotion.interpolate(-40,40,512)==0,"interpolate down and across zero");
        // A spring value above 1024 goes past the target: 1072 is +4.7 % of the distance.
        require(UiMotion.interpolate(0,1024,1072)==1072&&UiMotion.interpolate(1024,0,1072)==-48,"interpolate overshoots with the spring");
        require(UiMotion.interpolate(Integer.MIN_VALUE,Integer.MAX_VALUE,MAX)==Integer.MAX_VALUE&&UiMotion.interpolate(Integer.MAX_VALUE,Integer.MIN_VALUE,512)==0,"interpolate does not overflow");
        near(UiMotion.interpolate(48f,113f,512),80.5f,.001f,"float interpolate");
        near(UiMotion.interpolate(48f,113f,1072),116.047f,.01f,"float interpolate overshoot");
        require(UiMotion.color(0xff2d261b,0xff282a28,0)==0xff2d261b&&UiMotion.color(0xff2d261b,0xff282a28,MAX)==0xff282a28,"colour end points");
        require(UiMotion.color(0xff000000,0xffffffff,512)==0xff7f7f7f&&UiMotion.color(0x00102030,0xff102030,256)==0x3f102030,"colour middle and alpha");
        require(UiMotion.color(0xff2d261b,0xff282a28,1072)==0xff282a28&&UiMotion.color(0xff2d261b,0xff282a28,-9)==0xff2d261b,"colours never overshoot");
    }

    private static void morphRect(){
        UiMotion.MorphRect a=new UiMotion.MorphRect().set(16,48,122,44,10,0),b=new UiMotion.MorphRect().set(146,113,248,60,10,255),out=new UiMotion.MorphRect();
        UiMotion.MorphRect.interpolateInto(a,b,0,out);require(out.same(a),"morph starts on start");
        UiMotion.MorphRect.interpolateInto(a,b,MAX,out);require(out.same(b),"morph ends on target");
        UiMotion.MorphRect.interpolateInto(a,b,512,out);
        near(out.x,81,.001f,"morph x");near(out.y,80.5f,.001f,"morph y");near(out.width,185,.001f,"morph width");near(out.height,52,.001f,"morph height");near(out.radius,10,.001f,"morph radius");
        require(out.opacity==127,"morph opacity, got "+out.opacity);
        near(out.right(),266,.001f,"right");near(out.bottom(),132.5f,.001f,"bottom");
        // Past the target with the spring: geometry overshoots, opacity is held at 255.
        UiMotion.MorphRect.interpolateInto(a,b,1072,out);
        require(out.x>b.x&&out.y>b.y&&out.width>b.width&&out.opacity==255,"overshoot moves geometry, not opacity");
        UiMotion.MorphRect.interpolateInto(b,a,1072,out);
        require(out.x<a.x&&out.opacity==0,"overshoot towards zero opacity stays at 0");
        // A box shrinking to nothing never gets a negative size.
        UiMotion.MorphRect none=new UiMotion.MorphRect().set(0,0,0,0,0,0);
        UiMotion.MorphRect.interpolateInto(b,none,1072,out);require(out.width==0&&out.height==0&&out.radius==0,"size and radius stay non-negative");
        // out may be one of the inputs.
        UiMotion.MorphRect start=new UiMotion.MorphRect().set(a);UiMotion.MorphRect.interpolateInto(start,b,512,start);
        near(start.x,81,.001f,"in-place morph x");near(start.width,185,.001f,"in-place morph width");
        require(!a.same(b)&&a.same(new UiMotion.MorphRect().set(a)),"same() compares every field");
    }

    private static void tweenClock(){
        UiMotion.Tween t=new UiMotion.Tween();
        require(!t.active()&&t.progress(123)==MAX,"an idle tween is at its end");
        t.start(1000,200);
        require(t.active()&&t.progress(1000)==0&&t.progress(1050)==256&&t.progress(1100)==512&&t.active(),"linear progress from the clock");
        require(t.progress(900)==0&&t.active(),"a clock before the start reads 0");
        require(t.progress(1199)==1018&&t.active(),"one millisecond before the end is still active");
        // movingAt asks without advancing: PhotoHud uses it to draw the settling frame in full.
        require(t.movingAt(1000)&&t.movingAt(1199)&&!t.movingAt(1200)&&!t.movingAt(5000)&&t.active(),"movingAt reads the clock and changes nothing");
        require(t.progress(1200)==MAX&&!t.active()&&!t.movingAt(1100),"the end settles and stops");
        t.start(0,150);require(t.progress(1000000)==MAX&&!t.active(),"a very late frame settles and stops");
        t.start(50,0);require(!t.active()&&t.progress(50)==MAX,"a zero duration never starts");
        t.start(50,-5);require(!t.active(),"a negative duration never starts");
        t.start(0,100);t.stop();require(!t.active()&&t.progress(10)==MAX,"stop");
    }

    private static void valueRetarget(){
        UiMotion.Value v=new UiMotion.Value();
        v.snap(10);require(!v.active()&&v.value()==10&&v.target()==10,"snap");
        v.to(110,0,100,UiMotion.LINEAR);
        require(v.active()&&v.value()==10,"a new target starts from the current value");
        require(v.update(40)&&Math.abs(v.value()-50)<.2f,"linear value at 40 %");
        v.to(110,60,100,UiMotion.LINEAR);
        require(v.update(60)&&Math.abs(v.value()-70)<.2f,"the same target keeps the flight and its clock");
        float before=v.value();
        v.to(-30,60,100,UiMotion.LINEAR);
        require(v.value()==before&&v.target()==-30&&v.active(),"retarget: no jump");
        require(v.update(60)&&v.value()==before,"retarget: elapsed time restarts at 0");
        require(v.update(110)&&Math.abs(v.value()-(before+(-30-before)/2))<.2f,"retarget: half way after half the new duration");
        require(v.movingAt(159)&&!v.movingAt(160),"a value's movingAt follows its clock");
        require(!v.update(160)&&v.value()==-30&&!v.active(),"retarget settles on the new target");
        require(!v.update(170)&&v.value()==-30,"a settled value stays");
    }

    /** Mid-flight retargeting of the focus box: the box drawn at the moment
     * of the key press is the new start, and nothing waits. */
    private static void rectRetarget(){
        UiMotion.MorphRect rowA=new UiMotion.MorphRect().set(146,48,248,60,10,255),rowB=new UiMotion.MorphRect().set(146,113,248,60,10,255),category=new UiMotion.MorphRect().set(16,96,122,44,10,0);
        UiMotion.RectTween focus=new UiMotion.RectTween();
        focus.to(rowA,0,150,UiMotion.SPRING);
        require(!focus.active()&&focus.current.same(rowA),"the first target is placed, not animated");
        focus.to(rowB,1000,150,UiMotion.SPRING);
        require(focus.active()&&focus.current.same(rowA)&&focus.start.same(rowA)&&focus.target.same(rowB),"flight starts where the box is");
        require(focus.update(1060)&&focus.current.y>rowA.y&&focus.current.y<rowB.y,"in flight between the rows");
        UiMotion.MorphRect before=new UiMotion.MorphRect().set(focus.current);
        focus.to(category,1060,190,UiMotion.SPRING);
        require(focus.current.same(before)&&focus.start.same(before)&&focus.target.same(category)&&focus.active(),"retarget: start is the box on screen");
        require(focus.update(1060)&&focus.current.same(before)&&focus.progress()==0,"retarget: zero jump, clock back at 0");
        // From here the box only leaves the old flight: towards the category, never on to row B.
        float lastX=before.x,lastY=before.y;
        for(long now=1061;now<1060+97;now++){ // first half of the spring: monotonic approach
            require(focus.update(now),"still flying at "+now);
            require(focus.current.x<=lastX+.001f,"x heads for the category at "+now);
            require(Math.abs(focus.current.x-lastX)<=3&&Math.abs(focus.current.y-lastY)<=3,"no jump between milliseconds at "+now);
            lastX=focus.current.x;lastY=focus.current.y;
        }
        require(focus.movingAt(1060+189)&&!focus.movingAt(1060+190)&&focus.active(),"a rect's movingAt follows its clock");
        require(!focus.update(1060+190)&&focus.current.same(category)&&!focus.active()&&focus.progress()==MAX,"lands exactly on the new target");
        // Retargeting back to the same target is not a restart.
        focus.to(rowA,2000,150,UiMotion.SPRING);focus.update(2050);UiMotion.MorphRect flying=new UiMotion.MorphRect().set(focus.current);
        focus.to(rowA,2050,150,UiMotion.SPRING);require(focus.current.same(flying)&&focus.start.same(category),"same target: flight continues");
        require(!focus.update(2150)&&focus.current.same(rowA),"and ends on time");
        // The spring passes the target (peak at 3/4 of the time) and comes back.
        focus.to(rowB,3000,160,UiMotion.SPRING);focus.update(3120);
        near(focus.current.y,rowA.y+(rowB.y-rowA.y)*1072f/1024,.01f,"spring peak: +4.7 % past the row");
        require(focus.progress()==1072,"eased progress at the peak");
        focus.finish();require(!focus.active()&&focus.current.same(rowB)&&focus.start.same(rowB),"finish lands on target");
    }

    /** Time decides the position: few late frames land where many frames do. */
    private static void frameSkipping(){
        UiMotion.MorphRect a=new UiMotion.MorphRect().set(0,0,100,40,10,255),b=new UiMotion.MorphRect().set(300,200,160,60,10,255);
        UiMotion.RectTween smooth=new UiMotion.RectTween(),slow=new UiMotion.RectTween();
        smooth.snap(a);slow.snap(a);smooth.to(b,0,150,UiMotion.SPRING);slow.to(b,0,150,UiMotion.SPRING);
        for(long now=0;now<=90;now+=2)smooth.update(now);
        slow.update(90); // one frame after a 90 ms stall
        require(slow.current.same(smooth.current),"a late frame is where the smooth run is");
        int frames=0;long now=90;
        while(slow.update(now+=70))frames++; // 70 ms per frame: a slow Android 2.3 body
        require(frames==0&&!slow.active()&&slow.current.same(b),"one more slow frame ends the 150 ms flight: no slow motion");
        require(!slow.update(now+1000)&&slow.current.same(b),"settled: nothing moves, nothing restarts");
        UiMotion.RectTween late=new UiMotion.RectTween();late.snap(a);late.to(b,0,150,UiMotion.SPRING);
        require(!late.update(60000)&&late.current.same(b)&&!late.active(),"a huge time step settles cleanly");
        UiMotion.Value v=new UiMotion.Value();v.snap(0);v.to(1024,0,190,UiMotion.EASE_OUT);
        require(!v.update(5000)&&v.value()==1024&&!v.active(),"a value settles after a huge step too");
    }

    /** Reduce motion: a duration of 0 snaps and is never active. */
    private static void reducedMotion(){
        UiMotion.MorphRect a=new UiMotion.MorphRect().set(0,0,100,40,10,255),b=new UiMotion.MorphRect().set(300,200,160,60,10,0);
        UiMotion.RectTween focus=new UiMotion.RectTween();focus.snap(a);
        focus.to(b,500,0,UiMotion.SPRING);
        require(!focus.active()&&focus.current.same(b)&&focus.start.same(b)&&!focus.update(500)&&!focus.update(501),"a 0 ms rect snaps");
        // Switching motion off in mid-flight lands at once.
        focus.to(a,600,150,UiMotion.SPRING);focus.update(640);require(focus.active(),"flying");
        focus.to(b,640,0,UiMotion.SPRING);require(!focus.active()&&focus.current.same(b),"0 ms in mid-flight snaps to the new target");
        UiMotion.Value v=new UiMotion.Value();v.snap(3);v.to(9,0,0,UiMotion.EASE_OUT);
        require(!v.active()&&v.value()==9&&!v.update(1),"a 0 ms value snaps");
    }

    private static final int CATEGORIES=HomeMotion.CATEGORIES,LIST=HomeMotion.LIST,ACTIONS=HomeMotion.ACTIONS;
    /** Runs the motion to rest in 5 ms steps; returns the time of the last moving frame. */
    private static long settle(HomeMotion m,long now,long limit){
        long last=-1;for(long t=now;t<=now+limit;t+=5)if(m.advance(t))last=t;
        require(!m.active(),"motion settles within "+limit+" ms");return last;
    }

    private static void homeFocus(){
        for(float width:new float[]{640,720,683.5f}){ // 4:3 LCD, 3:2 LCD, an EVF in between
            LibraryHome.Layout l=new LibraryHome.Layout(width);HomeMotion m=new HomeMotion();
            m.home(l,LIST,0,2,0,10,"全部",0,1000);
            require(!m.advance(1000)&&!m.active()&&m.focusVisible(),"the first home draw is placed without motion");
            UiMotion.MorphRect f=m.focus.current;
            require(f.x==l.listX&&f.y==l.rowTop(2)&&f.width==l.listRight-l.listX&&f.height==60&&f.radius==10&&f.opacity==255,"focus on LUT row 2 at width "+width);
            // ↓ inside the list: a spring slide of MOVE_MS.
            m.home(l,LIST,0,3,0,10,"全部",0,2000);
            require(m.advance(2000)&&m.focus.active()&&f.y==l.rowTop(2),"slide starts on the old row");
            require(m.advance(2000+HomeMotion.MOVE_MS-1),"still sliding one millisecond before MOVE_MS");
            require(!m.advance(2000+HomeMotion.MOVE_MS)&&f.y==l.rowTop(3)&&f.x==l.listX,"slide ends on the new row after MOVE_MS");
            // ← to the sidebar: position, size and accent morph for PANE_MS.
            m.home(l,CATEGORIES,1,3,0,10,"全部",0,3000);
            require(m.advance(3000+HomeMotion.MOVE_MS)&&m.focus.active(),"a pane morph is longer than a slide");
            require(f.x<l.listX&&f.width<l.listRight-l.listX&&f.height<60,"morphing position and size");
            require(!m.advance(3000+HomeMotion.PANE_MS),"pane morph ends after PANE_MS");
            require(f.x==l.leftX&&f.y==l.categoryTop(1)&&f.width==l.leftRight-l.leftX&&f.height==44&&f.opacity==0,"focus on category row 1 (warm, no bar)");
            // → → : list, then the LUT actions, pressed before the first morph ends.
            m.home(l,LIST,1,3,0,10,"全部",0,4000);m.advance(4060);
            float x=f.x,y=f.y,w=f.width;
            m.home(l,ACTIONS,1,3,0,10,"全部",0,4060);
            require(m.advance(4060)&&f.x==x&&f.y==y&&f.width==w,"retarget across panes starts from the box on screen");
            require(m.focus.target.x==l.previewX&&m.focus.target.y==l.actionTop(0)&&m.focus.target.height==44,"target: first action row");
            require(settle(m,4060,400)<4060+HomeMotion.PANE_MS&&f.same(m.focus.target),"lands on the action row within PANE_MS of the last key");
            // ↓ in the actions.
            m.home(l,ACTIONS,1,3,0,10,"全部",2,5000);require(m.advance(5001),"action slide");
            settle(m,5000,400);require(f.y==l.actionTop(2)&&f.x==l.previewX&&f.width==l.previewRight-l.previewX,"focus on action row 2");
        }
        // An empty list has no highlight; the next LUT list places it without a flight.
        LibraryHome.Layout l=new LibraryHome.Layout(640);HomeMotion m=new HomeMotion();
        m.home(l,LIST,0,0,0,0,"全部",0,0);require(!m.focusVisible()&&!m.advance(0),"no highlight on an empty list");
        m.home(l,LIST,0,1,0,3,"全部",0,50);require(m.focusVisible()&&!m.advance(50)&&m.focus.current.y==l.rowTop(1),"placed when LUTs appear");
        // LCD ↔ EVF: a different layout width is placed, not animated.
        m.home(l,LIST,0,2,0,3,"全部",0,100);require(m.advance(100),"moving");
        LibraryHome.Layout evf=new LibraryHome.Layout(700);
        m.home(evf,LIST,0,2,0,3,"全部",0,120);require(!m.advance(120)&&m.focus.current.x==evf.listX&&m.focus.current.width==evf.listRight-evf.listX,"a new width snaps to its layout");
    }

    private static void homePanel(){
        LibraryHome.Layout l=new LibraryHome.Layout(640);HomeMotion m=new HomeMotion();
        m.home(l,LIST,0,2,0,10,"全部",0,0);m.advance(0);
        require(m.panel()==0&&!m.panelActive(),"photo above the info card");
        m.home(l,ACTIONS,0,2,0,10,"全部",0,1000);
        require(m.advance(1000)&&m.panel()==0&&m.panelActive(),"expanding starts closed");
        m.advance(1000+HomeMotion.PANEL_MS/2);int half=m.panel();
        require(half==UiMotion.easeOutCubic(512)||Math.abs(half-UiMotion.easeOutCubic(512))<=6,"ease-out: 87 % of the way at half time, got "+half);
        // ← before it has opened: collapse from where it is, no jump.
        m.home(l,LIST,0,2,0,10,"全部",0,1000+HomeMotion.PANEL_MS/2);
        require(m.advance(1000+HomeMotion.PANEL_MS/2)&&m.panel()==half,"collapse starts from the half-open column");
        int last=half;for(long t=1000+HomeMotion.PANEL_MS/2;t<1000+HomeMotion.PANEL_MS/2+HomeMotion.PANEL_MS;t+=3){m.advance(t);require(m.panel()<=last,"collapsing only shrinks");last=m.panel();}
        require(!m.advance(1000+HomeMotion.PANEL_MS/2+HomeMotion.PANEL_MS)&&m.panel()==0&&!m.panelActive(),"collapsed after PANEL_MS");
        m.home(l,ACTIONS,0,2,0,10,"全部",0,3000);require(!m.advance(3000+HomeMotion.PANEL_MS)&&m.panel()==1024,"open after PANEL_MS");
        // The photo's lower edge follows the panel between y 347 and y 280 (640 and 720 wide).
        require(l.previewBottom==347&&l.compactBottom==280&&UiMotion.interpolate(l.previewBottom,l.compactBottom,0)==347&&UiMotion.interpolate(l.previewBottom,l.compactBottom,1024)==280,"photo y 48..347 ↔ 48..280");
        require(l.actionTop(0)==340&&l.cardBottom==433,"action rows y 340..433");
    }

    private static void homeScroll(){
        LibraryHome.Layout l=new LibraryHome.Layout(640);HomeMotion m=new HomeMotion();
        float pitch=LibraryHome.Layout.ROW_HEIGHT+LibraryHome.Layout.ROW_GAP;require(pitch==65,"row pitch");
        m.home(l,LIST,0,2,0,10,"全部",0,0);m.advance(0);
        // ↓ past the window: first 0 → 1. The rows start one pitch lower and glide up to 0.
        m.home(l,LIST,0,2,1,10,"全部",0,1000);
        require(m.advance(1000)&&m.scrollActive()&&m.scroll()==pitch,"glide starts one row away");
        require(!m.focus.active()&&m.focus.current.y==l.rowTop(2),"the highlight stays; the rows move under it");
        float last=pitch;for(long t=1000;t<1000+HomeMotion.SCROLL_MS;t+=4){m.advance(t);require(m.scroll()<=last&&m.scroll()>=0,"glide only approaches 0");last=m.scroll();}
        require(!m.advance(1000+HomeMotion.SCROLL_MS)&&m.scroll()==0&&!m.scrollActive(),"glide ends at 0 after SCROLL_MS");
        // ↑ back: the other direction.
        m.home(l,LIST,0,2,0,10,"全部",0,2000);require(m.advance(2000)&&m.scroll()==-pitch,"glide down starts one row above");
        // Another row while gliding: the remaining offset is carried over, no jump.
        m.home(l,LIST,0,2,1,10,"全部",0,2000);m.advance(2000);require(m.scroll()==0&&!m.scrollActive(),"back and forth in one instant cancels");
        m.home(l,LIST,0,2,2,10,"全部",0,3000);m.advance(3040);float remaining=m.scroll();require(remaining>0&&remaining<pitch,"in flight");
        m.home(l,LIST,0,2,3,10,"全部",0,3040);require(m.advance(3040)&&Math.abs(m.scroll()-(remaining+pitch))<.01f,"a second step adds one pitch to what is left");
        // A long dial spin: the glide never starts more than three rows away.
        for(int first=4;first<=9;first++)m.home(l,LIST,0,2,first,20,"全部",0,3040);
        m.home(l,LIST,0,2,9,10,"全部",0,3040); // (a different count is a different list)
        require(m.scroll()==0,"a changed list does not glide");
        m.home(l,LIST,0,2,0,30,"长",0,4000);m.advance(4000);
        for(int first=1;first<=8;first++)m.home(l,LIST,0,2,first,30,"长",0,4000);
        require(m.advance(4000)&&m.scroll()==HomeMotion.MAX_SCROLL_ROWS*pitch,"capped at three rows");
        settle(m,4000,400);
        // Another category: new rows are simply there.
        m.home(l,CATEGORIES,1,0,0,7,"胶片",0,5000);m.advance(5000);require(m.scroll()==0&&!m.scrollActive(),"switching to the sidebar does not glide");
        m.home(l,CATEGORIES,2,0,3,30,"长",0,5200);m.advance(5200);require(m.scroll()==0&&!m.scrollActive(),"a different group never glides");
        settle(m,5200,400);
    }

    private static void homePagesAndFade(){
        LibraryHome.Layout l=new LibraryHome.Layout(640);HomeMotion m=new HomeMotion();
        require(m.fade()==255&&!m.fading()&&!m.pageActive()&&m.pageShift()==0&&m.pageVeil()==0,"at rest");
        m.home(l,LIST,0,2,0,10,"全部",0,0);m.advance(0);
        // MENU: the settings page enters from the right; its highlight is placed.
        m.page(1,1000);m.rows(640,0,0,7,1000);
        require(m.advance(1000)&&m.pageActive()&&m.pageShift()==HomeMotion.PAGE_SHIFT&&m.pageVeil()==255-HomeMotion.PAGE_START_OPACITY,"entry starts shifted 18 px at about 30 % opacity");
        require(!m.focus.active()&&m.focus.current.x==28&&m.focus.current.y==148&&m.focus.current.width==584&&m.focus.current.height==56,"menu highlight is in place");
        float shift=m.pageShift();int veil=m.pageVeil();
        for(long t=1000;t<1000+HomeMotion.PAGE_MS;t+=4){m.advance(t);require(m.pageShift()<=shift&&m.pageShift()>=0&&m.pageVeil()<=veil,"entry only settles");shift=m.pageShift();veil=m.pageVeil();}
        require(!m.advance(1000+HomeMotion.PAGE_MS)&&m.pageShift()==0&&m.pageVeil()==0&&!m.pageActive(),"entry ends after PAGE_MS");
        // ↓ in the menu slides; the next page of four rows is placed.
        m.rows(640,1,0,7,2000);require(m.advance(2001)&&m.focus.active(),"menu rows slide");
        settle(m,2000,400);require(m.focus.current.y==148+62,"second menu row");
        m.rows(640,0,4,7,3000);require(!m.advance(3000)&&m.focus.current.y==148,"a new page of rows is placed");
        m.rows(640,0,0,0,3100);require(!m.focusVisible(),"a page without rows has no highlight");
        // MENU back: from the left; any key ends the entry at once.
        m.page(-1,4000);m.home(l,LIST,0,2,0,10,"全部",0,4000);
        require(m.advance(4000)&&m.pageShift()==-HomeMotion.PAGE_SHIFT&&!m.focus.active()&&m.focus.current.y==l.rowTop(2),"return enters from the left with the highlight in place");
        m.advance(4040);m.finishPage();
        require(!m.pageActive()&&m.pageShift()==0&&m.pageVeil()==0&&!m.advance(4041),"a key press ends the entry");
        // Reference photo: alpha 0 → 255 in FADE_MS.
        m.preview(5000);require(m.advance(5000)&&m.fading()&&m.fade()==0,"a new photo starts transparent");
        int alpha=0;for(long t=5000;t<5000+HomeMotion.FADE_MS;t+=4){m.advance(t);require(m.fade()>=alpha&&m.fade()<=255,"fade only rises");alpha=m.fade();}
        require(!m.advance(5000+HomeMotion.FADE_MS)&&m.fade()==255&&!m.fading(),"opaque after FADE_MS");
        m.preview(6000);m.advance(6050);m.preview(6050);require(m.advance(6050)&&m.fade()==0,"a newer photo restarts the fade");
        m.finishFade();require(m.fade()==255&&!m.fading(),"finishFade");
        // Pause: everything lands.
        m.home(l,ACTIONS,0,2,1,10,"全部",1,7000);m.preview(7000);m.page(1,7000);m.advance(7030);require(m.active(),"all in flight");
        m.finish();
        require(!m.active()&&!m.advance(7031)&&m.panel()==1024&&m.scroll()==0&&m.fade()==255&&m.pageShift()==0&&m.focus.current.same(m.focus.target)&&m.focus.current.y==l.actionTop(1),"finish lands every animation on its target");
    }

    /** 界面动效 关: every change is in place at once and nothing is ever active. */
    private static void homeMotionOff(){
        LibraryHome.Layout l=new LibraryHome.Layout(720);HomeMotion m=new HomeMotion();
        require(m.enabled(),"motion is on by default");
        m.home(l,LIST,0,2,0,10,"全部",0,0);m.home(l,ACTIONS,0,2,0,10,"全部",0,10);require(m.advance(20)&&m.active(),"on: moving");
        m.enabled(false);
        require(!m.enabled()&&!m.active()&&!m.advance(21)&&m.panel()==1024&&m.focus.current.y==l.actionTop(0),"switching off lands what was flying");
        m.home(l,LIST,0,3,1,10,"全部",0,100);
        require(!m.active()&&!m.advance(100)&&m.focus.current.y==l.rowTop(3)&&m.focus.current.x==l.listX&&m.panel()==0&&m.scroll()==0,"off: focus, panel and list are in place at once");
        m.home(l,CATEGORIES,2,3,1,10,"全部",0,200);require(!m.active()&&m.focus.current.x==l.leftX&&m.focus.current.opacity==0,"off: pane switch snaps");
        m.page(1,300);m.rows(720,2,0,7,300);require(!m.active()&&!m.advance(300)&&m.pageShift()==0&&m.pageVeil()==0&&m.focus.current.y==148+2*62,"off: pages and menu rows snap");
        m.preview(400);require(!m.active()&&m.fade()==255,"off: photos switch at once");
        for(long t=0;t<2000;t+=7)require(!m.advance(t),"off: never a frame to schedule");
        m.enabled(true);m.rows(720,3,0,7,3000);require(m.advance(3001)&&m.active(),"on again: moves again");
    }

    /** On Dalvik (API10 emulator): a second of frames allocates nothing. */
    private static String allocations()throws Exception{
        Method start,count;
        try{Class<?> debug=Class.forName("android.os.Debug");start=debug.getMethod("startAllocCounting");count=debug.getMethod("getThreadAllocCount");}
        catch(ClassNotFoundException host){return "allocation count needs Dalvik (skipped on the host)";}
        LibraryHome.Layout l=new LibraryHome.Layout(640);HomeMotion m=new HomeMotion();
        m.home(l,LIST,0,2,0,10,"全部",0,0);m.advance(0);
        start.invoke(null);
        int empty=frames(m,l,count,0),moving=frames(m,l,count,200);
        // Reading the counter by reflection costs the same in both runs.
        require(moving==empty,"200 animated frames allocate nothing (extra objects: "+(moving-empty)+")");
        return "0 allocations in 200 animated frames on Dalvik";
    }
    private static int frames(HomeMotion m,LibraryHome.Layout l,Method count,int frames)throws Exception{
        int before=(Integer)count.invoke(null);
        long now=10000;int sum=0;
        for(int i=0;i<frames;i++){
            now+=20;
            // Every 9 frames a key: list ↔ actions ↔ sidebar, rows and the window move.
            if(i%9==0){int step=i/9;m.home(l,step%3==0?ACTIONS:step%3==1?LIST:CATEGORIES,step%4,2,step%5,10,"全部",step%3,now);if(step%4==0)m.preview(now);if(step%7==0)m.page(1,now);}
            if(m.advance(now))sum+=(int)m.focus.current.y+m.panel()+(int)m.scroll()+m.fade()+m.pageVeil()+UiMotion.color(0xff2d261b,0xff282a28,m.focus.progress());
        }
        int after=(Integer)count.invoke(null);
        if(sum==Integer.MIN_VALUE)throw new AssertionError("unreachable");
        return after-before;
    }
}

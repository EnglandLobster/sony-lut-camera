package io.github.englandlobster.lutcamera;

import java.util.Arrays;

/** Host tests for {@link FocusMagnifier}: MF Assist / DMF ring trigger,
 * ratio cycling, panning + flip-screen mirroring, timeout policy, async
 * firmware callback races, and minimap geometry. */
public final class FocusMagnifierTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}

    public static void main(String[] args){
        // 1. Level sanitization: ignores <=0 (Sony arbitrary-zoom sentinel), deduplicates, sorts ascending.
        check(Arrays.equals(FocusMagnifier.sanitizeLevels(new int[]{0,200,100,200,-1}),new int[]{100,200}),
            "sanitized 100/200 levels");
        check(Arrays.equals(FocusMagnifier.sanitizeLevels(new int[0]),new int[0]),"empty levels");
        check(Arrays.equals(FocusMagnifier.sanitizeLevels(null),new int[0]),"null levels");

        // 2. Timeout resolution policy.
        check(FocusMagnifier.resolveTimeoutMs(true,2)==2000L,"native 2s");
        check(FocusMagnifier.resolveTimeoutMs(true,5)==5000L,"native 5s");
        check(FocusMagnifier.resolveTimeoutMs(true,0)==0L,"native enabled + 0 = unlimited");
        check(FocusMagnifier.resolveTimeoutMs(false,0)==FocusMagnifier.DEFAULT_TIMEOUT_MS,"native off + 0 -> 5s default");
        check(FocusMagnifier.resolveTimeoutMs(false,2)==2000L,"native off + positive seconds still honored");
        check(FocusMagnifier.resolveTimeoutMs(false,-1)==FocusMagnifier.DEFAULT_TIMEOUT_MS,"unknown -> 5s default");

        // 3. Ring trigger in DMF / MF, ignored in AF-S/AF-C.
        FocusMagnifier m=new FocusMagnifier(new int[]{100,200},5000L);
        check(m.supported()&&!m.active()&&m.levelCount()==2,"initial inactive");
        check(m.onRing(true,200,-100,false,1000L)==FocusMagnifier.Action.NONE&&!m.active(),"ring ignored in AF-S/AF-C");
        check(m.onRing(false,200,-100,false,1100L)==FocusMagnifier.Action.NONE,"ring stop while inactive is no-op");
        check(m.onRing(true,200,-100,true,2000L)==FocusMagnifier.Action.START,"ring starts magnification in DMF");
        check(m.active()&&m.level()==100&&m.levelIndex()==0&&m.x()==200&&m.y()==-100&&m.deadline()==0L,"level 0 active, no deadline while ring turning");
        check("DMF 1/2".equals(FocusMagnifier.formatLabel("DMF",m.actualRatio(),m.levelIndex(),m.levelCount())),"pre-ratio label");
        // Continued turning keeps active without restarting.
        check(m.onRing(true,200,-100,true,2200L)==FocusMagnifier.Action.KEEP,"continued turning keeps active");
        // Firmware reports actual magnification ratio 680 (6.8x).
        check(m.onChanged(true,680,100,200,-100)&&m.actualRatio()==680,"firmware reports 6.8x");
        check("DMF ×6.8".equals(FocusMagnifier.formatLabel("DMF",m.actualRatio(),m.levelIndex(),m.levelCount())),"6.8x label");
        // Ring stops turning -> schedules auto-exit deadline.
        check(m.onRing(false,200,-100,true,2500L)==FocusMagnifier.Action.KEEP&&m.deadline()==7500L,"ring stop arms timeout");
        check(m.onTimeout(7499L)==FocusMagnifier.Action.NONE&&m.active(),"before deadline stays active");

        // 4. Center key cycles 100 -> 200 -> stop.
        check(m.cycleLevel(3000L)==FocusMagnifier.Action.START&&m.level()==200&&m.levelIndex()==1&&m.deadline()==8000L,"cycled to level 200");
        check(m.onChanged(true,1360,200,200,-100)&&m.actualRatio()==1360,"firmware reports 13.6x");
        check("DMF ×13.6".equals(FocusMagnifier.formatLabel("DMF",m.actualRatio(),m.levelIndex(),m.levelCount())),"13.6x label");

        // 5. Panning + flip-screen (REVERSED_VIEW) X mirroring + clamping.
        int step=Math.max(40,25000/1360);
        check(m.pan(1,0,3100L)==FocusMagnifier.Action.START&&m.x()==200+step&&m.y()==-100,"pan right normal view");
        m.viewPattern(FocusTarget.REVERSED_VIEW);
        check(m.displayX()==-(200+step)&&m.displayY()==-100,"displayX mirrored in reversed view");
        check(m.pan(1,0,3200L)==FocusMagnifier.Action.START&&m.x()==200&&m.displayX()==-200,"pan right in reversed view moves camera left");
        m.viewPattern(FocusTarget.NORMAL_VIEW);
        int lim=m.panLimit();
        check(lim==1000-100000/1360,"panLimit at 13.6x: "+lim);
        for(int i=0;i<40;i++)m.pan(1,-1,3300L+i);
        check(m.x()==lim&&m.y()==-lim,"clamped to +-panLimit ("+m.x()+","+m.y()+")");
        check(m.pan(1,-1,4000L)==FocusMagnifier.Action.KEEP,"panning at edge returns KEEP to refresh timeout");

        // Cycle past highest level stops magnification.
        check(m.cycleLevel(4100L)==FocusMagnifier.Action.STOP&&!m.active(),"cycled off from highest level");

        // 6. Async onChanged race guards.
        // Stop followed immediately by a new start before stale onChanged(false) arrives.
        check(m.onRing(true,0,0,true,5000L)==FocusMagnifier.Action.START,"re-started");
        check(m.stop()&&!m.active(),"stopped");
        check(m.onRing(true,0,0,true,5050L)==FocusMagnifier.Action.START,"started again immediately");
        check(!m.onChanged(false,0,0,0,0)&&m.active(),"stale onChanged(false) after stop() ignored while awaiting new start");
        // Mismatched level callback ignored.
        check(!m.onChanged(true,1360,200,0,0)&&m.actualRatio()==0,"stale wrong-level callback ignored");
        // Matching level confirms start; subsequent firmware onChanged(false) cancels cleanly.
        check(m.onChanged(true,680,100,10,-20)&&m.actualRatio()==680&&m.x()==10&&m.y()==-20,"matching level confirmed");
        check(m.onChanged(false,0,0,0,0)&&!m.active(),"genuine firmware cancel exits");
        // Late onChanged(true) while inactive is ignored.
        check(!m.onChanged(true,680,100,0,0)&&!m.active(),"late onChanged(true) ignored");

        // 7. Timeout expiry and clearLocal (onCaptureArmed).
        check(m.onRing(true,0,0,true,6000L)==FocusMagnifier.Action.START,"start for timeout test");
        check(m.onRing(false,0,0,true,6100L)==FocusMagnifier.Action.KEEP,"release ring");
        check(m.onTimeout(11100L)==FocusMagnifier.Action.STOP&&!m.active(),"timeout stops magnification");
        check(m.onRing(true,0,0,true,12000L)==FocusMagnifier.Action.START,"start for clearLocal test");
        check(m.clearLocal()&&!m.active()&&!m.ringTurning(),"clearLocal resets without camera stop");
        check(!m.clearLocal(),"second clearLocal is false");

        // 8. Minimap geometry.
        float[] box=new float[4];
        FocusMagnifier.minimapBox(0,0,1000,box);
        check(Math.abs(box[0]-0.45f)<1e-4&&Math.abs(box[2]-0.55f)<1e-4
            &&Math.abs(box[1]-0.45f)<1e-4&&Math.abs(box[3]-0.55f)<1e-4,"10x centered box");
        FocusMagnifier.minimapBox(1000,1000,500,box);
        check(box[0]>=0f&&box[2]<=1f&&box[1]>=0f&&box[3]<=1f,"edge box stays inside [0,1]");

        System.out.println("FocusMagnifierTest passed: levels, timeouts, ring trigger, cycling, panning/reversed-view, async races, minimap");
    }
}


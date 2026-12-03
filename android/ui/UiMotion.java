package io.github.englandlobster.lutcamera;

/** Deterministic fixed-point UI motion, after the owner's ESP32-C3 project
 * (ai-passport-liquid-glass-ui: ui_glass_motion.c / liquid_glass_motion.c).
 * The formulas and the spring keyframes are the ones in the owner's porting
 * brief of 2026-12-02; the C sources were not read for this port.
 * Progress is an int in [0, PROGRESS_MAX]; the curves
 * use integer math only, so the host, the API10 emulator and the camera give
 * the same values. API 10 has no ValueAnimator: the caller reads the clock
 * (SystemClock.uptimeMillis) and asks for the value at that time, so a slow
 * CPU skips frames and never plays in slow motion.
 *
 * Nothing here allocates after construction: MorphRect, Tween, Value and
 * RectTween are mutable and meant to be fields of the view that draws. */
final class UiMotion {
    static final int PROGRESS_MAX=1024;
    /** 界面动效 (应用设置): the preference file and key written by the LUT
     * library, and the Intent extra that carries the value into the capture
     * process (as save_original / save_raw are carried). Default: on. */
    static final String OPTIONS="ui_options",OPTION_ENABLED="motion",EXTRA_ENABLED="ui_motion";
    /** Curves for curve(): linear time, ease-out cubic, ease-in-out cubic, spring. */
    static final int LINEAR=0,EASE_OUT=1,EASE_IN_OUT=2,SPRING=3;
    /** Spring keyframes (ui_glass_motion.c): 870 at half time, a 1072 peak
     * (+4.7 %) at three quarters, 1012, then exactly 1024. */
    private static final int[] SPRING_TIME={0,512,768,896,1024},SPRING_VALUE={0,870,1072,1012,1024};
    private UiMotion(){}

    static int clamp(int progress){return progress<0?0:progress>PROGRESS_MAX?PROGRESS_MAX:progress;}

    /** 1024 - (1024 - p)^3 / 1024^2 */
    static int easeOutCubic(int progress){
        long rest=PROGRESS_MAX-clamp(progress);
        return (int)(PROGRESS_MAX-rest*rest*rest/((long)PROGRESS_MAX*PROGRESS_MAX));
    }

    /** 4p^3 / 1024^2 below the middle, mirrored above it. */
    static int easeInOutCubic(int progress){
        long p=clamp(progress),square=(long)PROGRESS_MAX*PROGRESS_MAX;
        if(p<PROGRESS_MAX/2)return (int)(4*p*p*p/square);
        long rest=PROGRESS_MAX-p;
        return (int)(PROGRESS_MAX-4*rest*rest*rest/square);
    }

    /** Gentle under-damped spring: smoothstep pieces between the keyframes.
     * The result exceeds PROGRESS_MAX between the second and last keyframes. */
    static int spring(int progress){
        int p=clamp(progress);
        for(int i=1;i<SPRING_TIME.length;i++)
            if(p<=SPRING_TIME[i])return smoothSegment(SPRING_VALUE[i-1],SPRING_VALUE[i],p-SPRING_TIME[i-1],SPRING_TIME[i]-SPRING_TIME[i-1]);
        return PROGRESS_MAX;
    }

    /** Smoothstep from start to end: t^2 * (3*span - 2*t) / span^2 is the
     * eased position in [0, span] for t = local. */
    static int smoothSegment(int start,int end,int local,int span){
        if(span<=0||local>=span)return end;
        if(local<=0)return start;
        long t=local,eased=t*t*(3L*span-2*t)/((long)span*span);
        return (int)(start+(end-start)*eased/span);
    }

    static int curve(int curve,int progress){
        return curve==SPRING?spring(progress):curve==EASE_OUT?easeOutCubic(progress):curve==EASE_IN_OUT?easeInOutCubic(progress):clamp(progress);
    }

    /** start + (target - start) * progress / 1024. Progress is not clamped:
     * a spring value above 1024 goes past the target. */
    static int interpolate(int start,int target,int progress){
        return (int)(start+((long)target-start)*progress/PROGRESS_MAX);
    }
    static float interpolate(float start,float target,int progress){
        return start+(target-start)*progress/PROGRESS_MAX;
    }
    /** ARGB blend per channel; progress is clamped, so colours never overshoot. */
    static int color(int start,int target,int progress){
        int p=clamp(progress);
        return interpolate(start>>>24,target>>>24,p)<<24|interpolate(start>>16&255,target>>16&255,p)<<16
            |interpolate(start>>8&255,target>>8&255,p)<<8|interpolate(start&255,target&255,p);
    }

    /** A rounded box that can morph: position, size, corner radius and an
     * opacity in [0, 255]. */
    static final class MorphRect {
        float x,y,width,height,radius;int opacity=255;
        MorphRect set(float x,float y,float width,float height,float radius,int opacity){
            this.x=x;this.y=y;this.width=width;this.height=height;this.radius=radius;this.opacity=opacity;return this;
        }
        MorphRect set(MorphRect other){return set(other.x,other.y,other.width,other.height,other.radius,other.opacity);}
        boolean same(MorphRect other){
            return x==other.x&&y==other.y&&width==other.width&&height==other.height&&radius==other.radius&&opacity==other.opacity;
        }
        float right(){return x+width;}
        float bottom(){return y+height;}
        /** out may be start or target. Geometry follows an overshooting
         * progress; size and radius stay non-negative, opacity in [0, 255]. */
        static void interpolateInto(MorphRect start,MorphRect target,int progress,MorphRect out){
            float x=interpolate(start.x,target.x,progress),y=interpolate(start.y,target.y,progress);
            float width=Math.max(0,interpolate(start.width,target.width,progress)),height=Math.max(0,interpolate(start.height,target.height,progress));
            float radius=Math.max(0,interpolate(start.radius,target.radius,progress));
            int opacity=interpolate(start.opacity,target.opacity,progress);
            out.set(x,y,width,height,radius,opacity<0?0:opacity>255?255:opacity);
        }
    }

    /** Time base of one animation. progress() depends only on the clock, so
     * late frames land where on-time frames would have. */
    static final class Tween {
        private long startedAt;private int duration;private boolean active;
        /** A duration of 0 or less does not start: the caller snaps. */
        void start(long now,int durationMs){
            if(durationMs<=0){active=false;return;}
            startedAt=now;duration=durationMs;active=true;
        }
        void stop(){active=false;}
        boolean active(){return active;}
        /** Whether a frame drawn at now would still be in flight (progress()
         * at now would not settle). Changes nothing. */
        boolean movingAt(long now){return active&&now-startedAt<duration;}
        /** Linear progress at now. At or past the end: PROGRESS_MAX, and the
         * tween is no longer active. */
        int progress(long now){
            if(!active)return PROGRESS_MAX;
            long elapsed=now-startedAt;
            if(elapsed>=duration){active=false;return PROGRESS_MAX;}
            return elapsed<=0?0:(int)(elapsed*PROGRESS_MAX/duration);
        }
    }

    /** One animated number with mid-flight retargeting. */
    static final class Value {
        private final Tween time=new Tween();
        private float start,target,value;private int curve;
        float value(){return value;}
        float target(){return target;}
        boolean active(){return time.active();}
        boolean movingAt(long now){return time.movingAt(now);}
        void snap(float next){start=target=value=next;time.stop();}
        /** New target: continues from the value at now (no jump) with the
         * clock restarted. The same target keeps the running flight; a
         * duration of 0 snaps. */
        void to(float next,long now,int durationMs,int curve){
            if(durationMs<=0){snap(next);return;}
            if(next==target)return;
            update(now);start=value;target=next;this.curve=curve;time.start(now,durationMs);
        }
        /** Moves value to its place at now. False once settled. */
        boolean update(long now){
            if(!time.active())return false;
            int progress=time.progress(now);
            if(!time.active()){value=target;return false;}
            value=interpolate(start,target,UiMotion.curve(curve,progress));return true;
        }
    }

    /** An animated MorphRect with mid-flight retargeting: a new target takes
     * the box as it is drawn right now as the new start and restarts the
     * clock, so there is no jump and no wait for the old flight to end. */
    static final class RectTween {
        final MorphRect start=new MorphRect(),target=new MorphRect(),current=new MorphRect();
        private final Tween time=new Tween();
        private int curve,progress=PROGRESS_MAX;private boolean placed;
        boolean active(){return time.active();}
        boolean movingAt(long now){return time.movingAt(now);}
        /** Eased progress of the last update(); above PROGRESS_MAX while a spring overshoots. */
        int progress(){return progress;}
        void snap(MorphRect next){start.set(next);target.set(next);current.set(next);time.stop();progress=PROGRESS_MAX;placed=true;}
        /** The first target, and any target with a duration of 0, snaps. */
        void to(MorphRect next,long now,int durationMs,int curve){
            if(!placed||durationMs<=0){snap(next);return;}
            if(target.same(next))return;
            update(now);start.set(current);target.set(next);this.curve=curve;progress=0;time.start(now,durationMs);
        }
        /** Moves current to its place at now. False once settled on target. */
        boolean update(long now){
            if(!time.active())return false;
            int linear=time.progress(now);
            if(!time.active()){current.set(target);progress=PROGRESS_MAX;return false;}
            progress=UiMotion.curve(curve,linear);MorphRect.interpolateInto(start,target,progress,current);return true;
        }
        /** Ends the flight on its target. */
        void finish(){if(placed){start.set(target);current.set(target);}time.stop();progress=PROGRESS_MAX;}
    }
}

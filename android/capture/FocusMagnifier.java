package io.github.englandlobster.lutcamera;

import java.util.Arrays;

/** Pure MF Assist / DMF focus magnification state machine and minimap geometry.
 * No Android types so host tests cover every ring, shutter, pan, timeout and
 * async callback race. Sony's coordinates stay in NORMAL_VIEW (-1000..1000)
 * and mirror X only for display and horizontal D-pad panning in REVERSED_VIEW. */
final class FocusMagnifier {
    enum Action { NONE, START, KEEP, STOP }

    static final int LIMIT=1000;
    static final long DEFAULT_TIMEOUT_MS=5000L;

    private final int[] levels;
    private final long timeoutMs;
    private int viewPattern=FocusTarget.NORMAL_VIEW;
    private boolean active,awaiting,expectStaleOff,ringTurning;
    private int levelIndex=-1,actualRatio,x,y;
    private long deadline;

    FocusMagnifier(int[] supportedLevels,long timeoutMs){
        this.levels=sanitizeLevels(supportedLevels);
        this.timeoutMs=Math.max(0L,timeoutMs);
    }

    /** Filter out <= 0 (Sony uses 0 as an arbitrary-zoom sentinel), deduplicate
     * and sort ascending so level 0 is the lowest magnification step. */
    static int[] sanitizeLevels(int[] raw){
        if(raw==null||raw.length==0)return new int[0];
        int[] copy=Arrays.copyOf(raw,raw.length);
        Arrays.sort(copy);
        int count=0;
        for(int i=0;i<copy.length;i++){
            int v=copy[i];
            if(v<=0)continue;
            if(count>0&&copy[count-1]==v)continue;
            copy[count++]=v;
        }
        return Arrays.copyOf(copy,count);
    }

    /** Resolve effective auto-exit timeout from Sony's native MF Assist
     * settings. Positive native seconds are honored directly; 0 means
     * unlimited when native MF Assist is enabled; otherwise fall back to 5 s
     * so magnification always returns cleanly even if native MF Assist was off. */
    static long resolveTimeoutMs(boolean nativeEnabled,int nativeSeconds){
        if(nativeSeconds>0)return nativeSeconds*1000L;
        if(nativeSeconds==0&&nativeEnabled)return 0L;
        return DEFAULT_TIMEOUT_MS;
    }

    boolean supported(){return levels.length>0;}
    int[] levels(){return Arrays.copyOf(levels,levels.length);}
    int levelCount(){return levels.length;}
    int levelIndex(){return levelIndex;}
    int level(){return levelIndex>=0&&levelIndex<levels.length?levels[levelIndex]:0;}
    boolean active(){return active;}
    boolean ringTurning(){return ringTurning;}
    int actualRatio(){return actualRatio;}
    int x(){return x;}
    int y(){return y;}
    int displayX(){return viewPattern==FocusTarget.REVERSED_VIEW?-x:x;}
    int displayY(){return y;}
    long timeoutMs(){return timeoutMs;}
    long deadline(){return deadline;}
    void viewPattern(int pattern){viewPattern=pattern;}

    /** Camera coordinate pan limit for the current magnification ratio. */
    int panLimit(){
        return actualRatio>100?Math.max(0,LIMIT-100000/actualRatio):900;
    }

    private static int clamp(int value,int limit){
        return Math.max(-limit,Math.min(limit,value));
    }

    /** Lens focus ring notification from CameraEx.PreviewMagnificationListener. */
    Action onRing(boolean turning,int focusX,int focusY,boolean allowedMode,long now){
        ringTurning=turning;
        if(turning){
            deadline=0;
            if(!allowedMode||!supported())return Action.NONE;
            if(!active){
                levelIndex=0;
                actualRatio=0;
                x=clamp(focusX,LIMIT);
                y=clamp(focusY,LIMIT);
                active=true;
                awaiting=true;
                return Action.START;
            }
            return Action.KEEP;
        }
        if(active&&timeoutMs>0){
            deadline=now+timeoutMs;
            return Action.KEEP;
        }
        return Action.NONE;
    }

    /** Center key: start at level 0, step to the next level, or stop after the
     * highest level so every camera can both step up and exit cleanly. */
    Action cycleLevel(long now){
        if(!supported())return Action.NONE;
        if(!active){
            levelIndex=0;
            actualRatio=0;
            x=0;y=0;
            active=true;
            awaiting=true;
            deadline=!ringTurning&&timeoutMs>0?now+timeoutMs:0;
            return Action.START;
        }
        if(levelIndex+1<levels.length){
            levelIndex++;
            actualRatio=0;
            awaiting=true;
            int lim=panLimit();
            x=clamp(x,lim);y=clamp(y,lim);
            deadline=!ringTurning&&timeoutMs>0?now+timeoutMs:0;
            return Action.START;
        }
        stop();
        return Action.STOP;
    }

    /** Pan the magnified region with D-pad; dx is in screen space and mirrors
     * in REVERSED_VIEW. */
    Action pan(int dx,int dy,long now){
        if(!active||(dx==0&&dy==0))return Action.NONE;
        int mx=viewPattern==FocusTarget.REVERSED_VIEW?-dx:dx;
        int step=actualRatio>100?Math.max(40,25000/actualRatio):100;
        int lim=panLimit();
        int nx=clamp(x+mx*step,lim),ny=clamp(y+dy*step,lim);
        deadline=!ringTurning&&timeoutMs>0?now+timeoutMs:0;
        if(nx==x&&ny==y)return Action.KEEP;
        x=nx;y=ny;
        awaiting=true;
        return Action.START;
    }

    /** Async state callback from CameraEx.PreviewMagnificationListener.
     * Returns true when visible HUD state changed. */
    boolean onChanged(boolean on,int ratio,int reportedLevel,int rx,int ry){
        if(!on){
            if(active&&awaiting&&expectStaleOff){
                expectStaleOff=false;
                return false;
            }
            expectStaleOff=false;
            if(!active)return false;
            active=false;awaiting=false;levelIndex=-1;actualRatio=0;deadline=0;
            return true;
        }
        expectStaleOff=false;
        if(!active)return false;
        int wanted=level();
        if(wanted>0&&reportedLevel>0&&reportedLevel!=wanted)return false;
        awaiting=false;
        int nx=clamp(rx,LIMIT),ny=clamp(ry,LIMIT);
        int nr=ratio>0?ratio:actualRatio;
        boolean changed=nr!=actualRatio||nx!=x||ny!=y;
        actualRatio=nr;x=nx;y=ny;
        return changed;
    }

    /** Auto-exit timer fired at {@code now}. */
    Action onTimeout(long now){
        if(!active||ringTurning||deadline<=0||now<deadline)return Action.NONE;
        stop();
        return Action.STOP;
    }

    /** Stop magnification (user MENU, S1 release in DMF, gallery, pause, close).
     * Returns true when a CameraEx.stopPreviewMagnification call is needed. */
    boolean stop(){
        if(!active)return false;
        active=false;awaiting=false;expectStaleOff=true;
        levelIndex=-1;actualRatio=0;deadline=0;
        return true;
    }

    /** Clear local state when capture starts (firmware stops magnified live
     * view automatically on S2 without needing a synchronous stop call). */
    boolean clearLocal(){
        boolean was=active;
        active=false;awaiting=false;expectStaleOff=false;ringTurning=false;
        levelIndex=-1;actualRatio=0;deadline=0;
        return was;
    }

    /** Preformatted HUD label (called only on state changes, never in onDraw). */
    static String formatLabel(String prefix,int actualRatio,int levelIndex,int levelCount){
        String base=prefix==null||prefix.length()==0?"MF":prefix;
        if(actualRatio>=100){
            int tenths=(actualRatio+5)/10;
            return base+" ×"+(tenths/10)+"."+(tenths%10);
        }
        if(levelCount>1&&levelIndex>=0)return base+" "+(levelIndex+1)+"/"+levelCount;
        return base;
    }

    /** Normalized [left, top, right, bottom] (0..1) of the magnified window
     * inside the full frame minimap. Writes into caller's float[4] to avoid
     * allocations in onDraw. */
    static void minimapBox(int displayX,int displayY,int actualRatio,float[] out){
        float half=actualRatio>100?100000f/actualRatio:200f;
        if(half<60f)half=60f;
        if(half>1000f)half=1000f;
        float cx=Math.max(-1000f+half,Math.min(1000f-half,displayX));
        float cy=Math.max(-1000f+half,Math.min(1000f-half,displayY));
        out[0]=Math.max(0f,(cx-half+1000f)/2000f);
        out[1]=Math.max(0f,(cy-half+1000f)/2000f);
        out[2]=Math.min(1f,(cx+half+1000f)/2000f);
        out[3]=Math.min(1f,(cy+half+1000f)/2000f);
    }
}

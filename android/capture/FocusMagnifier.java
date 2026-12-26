package io.github.englandlobster.lutcamera;

import java.util.Arrays;

/** Pure MF Assist / DMF focus magnification state machine and minimap geometry.
 * No Android types so host tests cover every ring, shutter, pan, timeout and
 * async callback race.
 *
 * <p>Positions are kept in Sony's NORMAL_VIEW space (-1000..1000, the range
 * CommandProcessorCameraStartPreviewMagnification accepts). The camera takes
 * them as the screen shows them: with the monitor flipped Sony's own app
 * negates X in startFocusMagnification and sends the position again when the
 * monitor flips while magnified, and so does this class. The AF position the
 * ring notification brings is NORMAL_VIEW already. Positions the camera
 * reports back are not used, as in Sony's app. */
final class FocusMagnifier {
    enum Action { NONE, START, KEEP, STOP }

    static final int LIMIT=1000;
    static final long DEFAULT_TIMEOUT_MS=5000L;
    /** A request the camera has not answered by then did not magnify. */
    static final long ANSWER_MS=1500L;
    /** Unanswered requests after which this session stops asking, so the
     * keys never keep being taken for a picture that is not magnified. */
    static final int MAX_UNANSWERED=2;

    /** What the body offers; read once when the camera opens. */
    static final class Settings {
        /** Sony's level ids (100, 200), not ratios. */
        final int[] levels;
        final long timeoutMs;
        /** False when MF Assist is off in the camera menu: the ring then
         * does not magnify; the settings row still does. */
        final boolean ring;
        /** False on bodies that only magnify the centre (ui.preview.magnification=1). */
        final boolean movable;
        Settings(int[] levels,long timeoutMs,boolean ring,boolean movable){
            this.levels=sanitizeLevels(levels);this.timeoutMs=Math.max(0L,timeoutMs);this.ring=ring;this.movable=movable;
        }
    }

    private final Settings settings;
    /** Magnified window relative to 2000/ratio; see {@link #windowScale}. */
    private float scaleX=1f,scaleY=1f;
    private int viewPattern=FocusTarget.NORMAL_VIEW;
    private boolean active,acknowledged,awaiting,offWhileAwaiting,ringTurning,captured;
    private int levelIndex=-1,actualRatio,x,y,unanswered;
    private int lastX,lastY;
    private long deadline,answerBy;

    FocusMagnifier(Settings settings){this.settings=settings;}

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
    /** "100,200" from prv-mag-values; anything unreadable is left out. */
    static int[] parseLevels(String csv){
        if(csv==null)return new int[0];
        String[] parts=csv.split(",");
        int[] out=new int[parts.length];
        for(int i=0;i<parts.length;i++)try{out[i]=Integer.parseInt(parts[i].trim());}catch(NumberFormatException e){out[i]=0;}
        return sanitizeLevels(out);
    }
    /** prv-mag-mode: MF Assist in the camera menu; on unless it says "false". */
    static boolean ringEnabled(String mode){return !"false".equals(mode);}
    /** prv-mag-time: seconds after the ring stops, 0 for no limit (as in
     * Sony's own app). Missing, unreadable, or with MF Assist off: 5 s. */
    static long resolveTimeoutMs(boolean nativeEnabled,String nativeSeconds){
        int seconds;
        try{seconds=nativeSeconds==null?-1:Integer.parseInt(nativeSeconds.trim());}catch(NumberFormatException e){seconds=-1;}
        if(seconds>0)return seconds*1000L;
        if(seconds==0&&nativeEnabled)return 0L;
        return DEFAULT_TIMEOUT_MS;
    }

    boolean supported(){return settings.levels.length>0&&unanswered<MAX_UNANSWERED;}
    boolean ringEnabled(){return settings.ring;}
    boolean movable(){return settings.movable;}
    int[] levels(){return Arrays.copyOf(settings.levels,settings.levels.length);}
    int levelCount(){return settings.levels.length;}
    int levelIndex(){return levelIndex;}
    int level(){return levelIndex>=0&&levelIndex<settings.levels.length?settings.levels[levelIndex]:0;}
    boolean active(){return active;}
    boolean ringTurning(){return ringTurning;}
    int actualRatio(){return actualRatio;}
    int x(){return x;}
    int y(){return y;}
    /** X as the screen shows it, which is also what the camera is given. */
    int displayX(){return viewPattern==FocusTarget.REVERSED_VIEW?-x:x;}
    int displayY(){return y;}

    /** START when the magnified view has to be sent again for the new side. */
    Action viewPattern(int pattern,long now){
        if(viewPattern==pattern)return Action.NONE;
        viewPattern=pattern;
        return active&&x!=0?request(now):Action.NONE;
    }

    /** Sony's window is 2000/ratio on both axes for a 3:2 picture; other
     * shapes stretch the axis that fills less of the monitor
     * (FocusMagnificationController.getMagnifyingFrameSize). */
    static float[] windowScale(float aspect){
        if(aspect>1.6f)return new float[]{1f,32f/27f};
        if(aspect<=0f||aspect>=1.45f)return new float[]{1f,1f};
        return aspect<1.2f?new float[]{1.5f,1f}:new float[]{1.125f,1f};
    }
    void aspect(float aspect){float[] s=windowScale(aspect);scaleX=s[0];scaleY=s[1];}
    float halfWidth(){return half(actualRatio,scaleX);}
    float halfHeight(){return half(actualRatio,scaleY);}
    private static float half(int ratio,float scale){
        float half=(ratio>100?100000f/ratio:200f)*scale;
        return Math.max(60f,Math.min(1000f,half));
    }
    int panLimitX(){return actualRatio>100?LIMIT-Math.round(halfWidth()):900;}
    int panLimitY(){return actualRatio>100?LIMIT-Math.round(halfHeight()):900;}
    private void clampPosition(){x=clamp(x,panLimitX());y=clamp(y,panLimitY());}
    private static int clamp(int value,int limit){return Math.max(-limit,Math.min(limit,value));}

    private Action begin(int px,int py,long now){
        levelIndex=0;actualRatio=0;
        x=settings.movable?clamp(px,LIMIT):0;y=settings.movable?clamp(py,LIMIT):0;
        active=true;acknowledged=false;
        return request(now);
    }
    private Action request(long now){
        awaiting=true;offWhileAwaiting=false;captured=false;answerBy=now+ANSWER_MS;
        keepAlive(now);
        return Action.START;
    }
    private void keepAlive(long now){deadline=!ringTurning&&settings.timeoutMs>0?now+settings.timeoutMs:0;}
    private void clear(){
        if(active){lastX=x;lastY=y;}
        active=false;acknowledged=false;awaiting=false;offWhileAwaiting=false;levelIndex=-1;actualRatio=0;deadline=0;answerBy=0;
    }

    /** Lens focus ring notification from CameraEx.PreviewMagnificationListener.
     * Always tell this class about the ring, so a stop during a capture is
     * not missed; {@code allowed} says whether it may magnify now.
     * @param atFocus start at the AF position (DMF after a half-press);
     *     otherwise where the last magnified view was */
    Action onRing(boolean turning,boolean atFocus,int focusX,int focusY,boolean allowed,long now){
        ringTurning=turning;
        if(active){keepAlive(now);return Action.KEEP;}
        if(!turning||!allowed||!settings.ring||!supported())return Action.NONE;
        return begin(atFocus?focusX:lastX,atFocus?focusY:lastY,now);
    }

    /** Start by hand (settings row): lenses that report no ring. */
    Action start(long now){
        if(active||!supported())return Action.NONE;
        return begin(lastX,lastY,now);
    }

    /** Center key while magnified: the next level, or stop after the highest. */
    Action cycleLevel(long now){
        if(!active)return Action.NONE;
        if(levelIndex+1<settings.levels.length){
            levelIndex++;
            return request(now);
        }
        stop();
        return Action.STOP;
    }

    /** Pan the magnified region with D-pad; dx is in screen space. */
    Action pan(int dx,int dy,long now){
        if(!active||(dx==0&&dy==0))return Action.NONE;
        keepAlive(now);
        if(!settings.movable)return Action.KEEP;
        int mx=viewPattern==FocusTarget.REVERSED_VIEW?-dx:dx;
        int step=actualRatio>100?Math.max(40,25000/actualRatio):100;
        int nx=clamp(x+mx*step,panLimitX()),ny=clamp(y+dy*step,panLimitY());
        if(nx==x&&ny==y)return Action.KEEP;
        x=nx;y=ny;
        return request(now);
    }

    /** Async state callback from CameraEx.PreviewMagnificationListener.
     * Returns true when visible HUD state changed. */
    boolean onChanged(boolean on,int ratio,int reportedLevel){
        if(!on){
            captured=false;
            if(!active)return false;
            // Off while a request is out belongs to the previous view, or is
            // a refusal; the answer deadline tells which.
            if(awaiting){offWhileAwaiting=true;return false;}
            clear();
            return true;
        }
        if(!active)return false;
        int wanted=level();
        if(wanted>0&&reportedLevel>0&&reportedLevel!=wanted)return false;
        awaiting=false;offWhileAwaiting=false;answerBy=0;acknowledged=true;unanswered=0;
        int nr=ratio>0?ratio:actualRatio,ox=x,oy=y;
        boolean changed=nr!=actualRatio;
        actualRatio=nr;
        if(changed)clampPosition();
        return changed||ox!=x||oy!=y;
    }

    /** When {@link #onTimer} has something to decide next; 0 for never. */
    long nextTimer(){
        if(!active)return 0;
        long idle=ringTurning?0:deadline;
        return idle>0&&answerBy>0?Math.min(idle,answerBy):Math.max(idle,answerBy);
    }
    /** STOP when the view was idle too long, or the camera never answered. */
    Action onTimer(long now){
        if(!active)return Action.NONE;
        if(answerBy>0&&now>=answerBy){
            answerBy=0;
            if(!acknowledged||offWhileAwaiting){
                if(!acknowledged)unanswered++;
                stop();
                return Action.STOP;
            }
            awaiting=false; // same place again: the camera has nothing to report
        }
        if(ringTurning||deadline<=0||now<deadline)return Action.NONE;
        stop();
        return Action.STOP;
    }
    int unanswered(){return unanswered;}

    /** Stop magnification (user MENU, half-press, gallery, pause, close).
     * Returns true when a CameraEx.stopPreviewMagnification call is needed. */
    boolean stop(){
        if(!active)return false;
        clear();
        return true;
    }

    /** A capture starts. Nothing is sent to the camera then: the firmware
     * leaves the magnified view by itself. {@link #liveAgain} checks it did. */
    boolean capture(){
        boolean was=active;
        clear();ringTurning=false;
        if(was)captured=true;
        return was;
    }
    /** Live view is back after a capture. True when the camera has not said
     * that the magnified view ended, so it has to be told. */
    boolean liveAgain(){
        if(!captured||active)return false;
        captured=false;
        return true;
    }
    /** The camera may be magnifying although nothing here asked for it: a
     * stop it refused, or an "on" nobody waits for. {@link #liveAgain}
     * reports it once more. */
    void unconfirmed(){if(!active)captured=true;}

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
    static void minimapBox(int displayX,int displayY,float halfWidth,float halfHeight,float[] out){
        float cx=Math.max(-1000f+halfWidth,Math.min(1000f-halfWidth,displayX));
        float cy=Math.max(-1000f+halfHeight,Math.min(1000f-halfHeight,displayY));
        out[0]=Math.max(0f,(cx-halfWidth+1000f)/2000f);
        out[1]=Math.max(0f,(cy-halfHeight+1000f)/2000f);
        out[2]=Math.min(1f,(cx+halfWidth+1000f)/2000f);
        out[3]=Math.min(1f,(cy+halfHeight+1000f)/2000f);
    }
}

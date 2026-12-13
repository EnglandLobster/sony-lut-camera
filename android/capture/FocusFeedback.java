package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.List;

/** Focus confirmation for the viewfinder. Pure: fed by Sony's
 * AutoFocusStart/AutoFocusDone/FocusArea notifications, read by the HUD.
 *
 * CameraEx.AutoFocusDoneListener statuses: 0 CLEAR, 1 LOCK, 2 LOCK_WARN,
 * 3 WORKING, 4 CONTINUOUS. LOCK and CONTINUOUS (AF-C in focus) turn the
 * finder green, LOCK_WARN reports a miss, CLEAR (half-press released)
 * removes the indication.
 *
 * A6300 2026-11-20: a half-press on a subject that is already in focus
 * brings no AutoFocusStart and a LOCK that names only the whole AF area.
 * Sony's own finder still shows the frames in focus, so such a lock keeps
 * the frames of the last real AF run. A run that starts and does not say
 * where it focused drops them. */
final class FocusFeedback {
    enum State { NONE, WORKING, LOCKED, FAILED }
    static final int CLEAR=0,LOCK=1,LOCK_WARN=2,WORKING=3,CONTINUOUS=4;
    /** Sony frame space used by focus-point-x/y. */
    static final int LIMIT=FocusTarget.LIMIT;

    private State state=State.NONE;
    private String mode;
    private final List<int[]> areas=new ArrayList<int[]>(); // {index,left,top,right,bottom}
    private final List<Integer> focused=new ArrayList<Integer>();
    /** Frames of the last AF run that named them; survive CLEAR. */
    private final List<int[]> held=new ArrayList<int[]>();
    private boolean started;
    private List<int[]> shown=new ArrayList<int[]>();
    /** Frames are held as Sony reports them (NORMAL_VIEW) and mirrored here,
     * once, for the current view pattern, like the idle target. */
    private int viewPattern=FocusTarget.NORMAL_VIEW;
    void viewPattern(int pattern){viewPattern=pattern;}

    void start(){state=State.WORKING;focused.clear();shown=new ArrayList<int[]>();started=true;}
    void done(int status,int[] indexes){
        focused.clear();shown=new ArrayList<int[]>();
        switch(status){
            case LOCK:case CONTINUOUS:
                state=State.LOCKED;
                if(indexes!=null)for(int i:indexes)focused.add(Integer.valueOf(i));
                shown=resolve();
                if(!shown.isEmpty()){held.clear();held.addAll(shown);}
                else if(status==LOCK&&!started&&indexes!=null&&!held.isEmpty()&&!targetMode())shown=new ArrayList<int[]>(held);
                else if(started)held.clear();
                started=false;
                break;
            case LOCK_WARN:state=State.FAILED;break;
            case WORKING:state=State.WORKING;break;
            default:state=State.NONE;
        }
    }
    void clear(){state=State.NONE;focused.clear();shown=new ArrayList<int[]>();started=false;}
    /** The camera's AF frames; rects outside Sony's frame space are kept
     * for the log but never drawn (their coordinate system is unknown). */
    boolean sameArea(String focusAreaMode){return mode==null?focusAreaMode==null:mode.equals(focusAreaMode);}
    void areas(String focusAreaMode,List<int[]> frames){
        if(!sameArea(focusAreaMode))clear();
        mode=focusAreaMode;areas.clear();if(frames!=null)areas.addAll(frames);held.clear();
    }

    State state(){return state;}
    /** Frames to draw green, in -1000..1000 frame space, as
     * {left,top,right,bottom}. Empty when Sony did not say which frames
     * focused or their coordinates are not frame space. */
    List<int[]> lockedFrames(){
        List<int[]> out=new ArrayList<int[]>();
        if(state!=State.LOCKED)return out;
        for(int[] r:shown)out.add(viewPattern==FocusTarget.REVERSED_VIEW?new int[]{-r[2],r[1],-r[0],r[3]}:r.clone());
        return out;
    }
    // Single-target modes use the HUD target for confirmation.
    private boolean targetMode(){return FocusTarget.supported(mode);}
    private List<int[]> resolve(){
        List<int[]> out=new ArrayList<int[]>();
        if(targetMode())return out;
        for(int[] a:areas){
            if(!focused.contains(Integer.valueOf(a[0])))continue;
            if(!frameSpace(a)||container(a))continue;
            out.add(new int[]{a[1],a[2],a[3],a[4]});
        }
        return out;
    }
    /** Index 0 in every A6300 mode is the whole AF coverage; any frame
     * wider or taller than half the finder is an outline, not a focus point. */
    private static boolean container(int[] a){return a[3]-a[1]>LIMIT||a[4]-a[2]>LIMIT;}
    private static boolean frameSpace(int[] a){
        for(int i=1;i<5;i++)if(a[i]<-LIMIT||a[i]>LIMIT)return false;
        return a[3]>a[1]&&a[4]>a[2];
    }
}

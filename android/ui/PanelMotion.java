package io.github.englandlobster.lutcamera;

/** Motion state of the capture screen's overlays (PhotoHud): the list card on
 * the right (ISO, white balance, shooting settings, option lists, the
 * history's delete confirmation), the white balance shift grid and the
 * review's 原片 / LUT 成片 switch. Pure Java on UiMotion, so the host and the
 * API10 emulator test the choreography the camera runs.
 *
 * - enter: the card arrives from the right with a short fade (ENTER_MS,
 *   ease-out). There is no exit: a closed card is gone with the next frame,
 *   because the camera write that follows a closed list blocks the UI thread
 *   and a shot never waits for a list.
 * - focus: the highlight slides to the new row (MOVE_MS, spring).
 * - scroll: the rows glide when the window shifts (SCROLL_MS, ease-out).
 * - cursor: the shift grid's dot slides between cells (CURSOR_MS, ease-out).
 * - toggle: the amber block of the review switch (TOGGLE_MS, ease-out).
 *
 * Every flight is shorter than the 250 ms pause before a list's camera write
 * (PreJpegProbeActivity.SELECTION_SETTLE_MS). Nothing here allocates after
 * construction.
 *
 * Animations start only while the host says the screen is steady (nothing
 * captures, no preview transition) and motion is on; finish() lands
 * everything at once (shutter keys, mode changes, pause).
 *
 * Safety for slow bodies: a flight that got no more than FEW_FRAMES frames,
 * or whose slowest animation frame took more than SLOW_FRAME_MS, is a bad
 * run; BAD_RUNS bad runs in a row switch motion off for this session only
 * (the saved 界面动效 setting is untouched). */
final class PanelMotion {
    static final int MOVE_MS=150,SCROLL_MS=140,ENTER_MS=130,CURSOR_MS=100,TOGGLE_MS=150;
    static final float ENTER_SHIFT=14,RADIUS=10;
    /** The entering card starts at about 30 % opacity, readable in its first frame. */
    static final int ENTER_START_OPACITY=77;
    /** Visible list rows, and rows of context kept above the highlight (as on the home screen). */
    static final int VISIBLE_ROWS=7,LEAD_ROWS=2;
    static final int FEW_FRAMES=2,SLOW_FRAME_MS=50,BAD_RUNS=2;
    static final int ENTER=0,MOVE=1,CURSOR=2,TOGGLE=3;
    static final String[] KINDS={"enter","move","cursor","toggle"};
    /** Review switch 原片 | LUT 成片, in PhotoHud's 480-high layout. */
    static final float TOGGLE_X=24,TOGGLE_Y=78,TOGGLE_WIDTH=184,TOGGLE_HEIGHT=35;

    /** 字体大小：大 shows one taller row less. */
    static int visibleRows(){return UiText.large()?VISIBLE_ROWS-1:VISIBLE_ROWS;}
    static int windowStart(int selected,int count){return UiList.windowStart(selected,count,Math.min(Math.max(count,1),visibleRows()),LEAD_ROWS);}

    /** Card geometry in PhotoHud's 480-high layout; one instance is reused. */
    static final class Layout {
        static final float WIDTH=300,MARGIN=20,TOP=74,ROW_PITCH=38,ROW_HEIGHT=34,ROW_INSET=8,ROWS_TOP=44,HEAD=50,HINT=30,PAD=8,GRID_TOP=64,CELL=12;
        /** The rows of this 字体大小; the constants above are 标准. */
        static float rowPitch(){return UiText.pick(ROW_PITCH,46);}
        static float rowHeight(){return UiText.pick(ROW_HEIGHT,42);}
        private static float hint(boolean shown){return shown?UiText.pick(HINT,36):PAD;}
        /** The card. */
        float left,top,right,bottom;
        /** List: first row's top and the bottom of the rows' viewport. */
        float rowsTop,rowsBottom;int visible;
        /** Shift grid: cell size and the grid's box. */
        float cell,gridLeft,gridTop,gridRight,gridBottom;
        boolean grid;
        private static float width(float pageWidth){return Math.min(UiText.pick(WIDTH,400),pageWidth-2*MARGIN);}
        private void card(float pageWidth,float height){
            float width=width(pageWidth);
            left=pageWidth-width-MARGIN;top=UiText.pick(TOP,64);right=left+width;bottom=top+height;
        }
        /** A list of count rows (up to VISIBLE_ROWS shown), with or without a hint line. */
        Layout list(float pageWidth,int count,boolean hint){
            visible=Math.max(0,Math.min(count,visibleRows()));grid=false;
            card(pageWidth,UiText.pick(HEAD,56)+visible*rowPitch()+hint(hint));
            rowsTop=top+UiText.pick(ROWS_TOP,50);rowsBottom=rowsTop+visible*rowPitch();
            return this;
        }
        void kelvin(float pageWidth){
            list(pageWidth,0,false);
            card(pageWidth,UiText.pick(170,202));
        }
        /** The white balance shift grid of columns by rows cells. */
        Layout grid(float pageWidth,int columns,int rows,boolean hint){
            float width=width(pageWidth),head=UiText.pick(GRID_TOP,74);
            cell=Math.min(CELL,Math.min((width-80)/Math.max(1,columns),180f/Math.max(1,rows)));
            float gw=cell*Math.max(1,columns),gh=cell*Math.max(1,rows);
            card(pageWidth,head+gh+UiText.pick(30+26,64)+hint(hint));
            gridLeft=left+(width-gw)/2;gridTop=top+head;gridRight=gridLeft+gw;gridBottom=gridTop+gh;
            visible=0;grid=true;rowsTop=rowsBottom=0;
            return this;
        }
        float rowTop(int position){return rowsTop+position*rowPitch();}
        float cellX(int column){return gridLeft+(column+.5f)*cell;}
        float cellY(int row){return gridTop+(row+.5f)*cell;}
        boolean same(Layout o){return left==o.left&&top==o.top&&right==o.right&&bottom==o.bottom&&rowsTop==o.rowsTop&&visible==o.visible
            &&grid==o.grid&&cell==o.cell&&gridLeft==o.gridLeft&&gridTop==o.gridTop;}
        void set(Layout o){left=o.left;top=o.top;right=o.right;bottom=o.bottom;rowsTop=o.rowsTop;rowsBottom=o.rowsBottom;visible=o.visible;
            cell=o.cell;gridLeft=o.gridLeft;gridTop=o.gridTop;gridRight=o.gridRight;gridBottom=o.gridBottom;grid=o.grid;}
    }

    final UiMotion.RectTween focus=new UiMotion.RectTween();
    private final UiMotion.RectTween cursor=new UiMotion.RectTween();
    private final UiMotion.Value enter=new UiMotion.Value(),scroll=new UiMotion.Value(),toggle=new UiMotion.Value();
    private final UiMotion.MorphRect target=new UiMotion.MorphRect(),far=new UiMotion.MorphRect();
    private final Layout shown=new Layout();
    private boolean enabled=true,steady=true,degraded,open,listShown,gridShown,togglePlaced;
    private String key;private int first,count;
    /** Area the next animation frame has to redraw, set by dirty(). */
    float dirtyLeft,dirtyTop,dirtyRight,dirtyBottom;
    // Frame statistics: the run in flight, the last settled run, and the session.
    private int runKind=-1,runFrames,runSum,runMax,runCounted,runFull,bad;
    int lastKind,lastFrames,lastAverage,lastMax,lastFull;
    private boolean newlyDegraded;
    private final int[] runs=new int[KINDS.length],frames=new int[KINDS.length],sum=new int[KINDS.length],counted=new int[KINDS.length],max=new int[KINDS.length];
    private int fullMax;

    PanelMotion(){enter.snap(UiMotion.PROGRESS_MAX);}

    boolean enabled(){return enabled;}
    /** 界面动效 off: everything lands and nothing animates again. */
    void enabled(boolean on){enabled=on;if(!on)finish();}
    /** The host's view of the camera: false lands everything and keeps new
     * animations from starting (capture, preview transition, leaving). */
    void steady(boolean value){steady=value;if(!value)finish();}
    boolean degraded(){return degraded;}
    private boolean animating(){return enabled&&steady&&!degraded;}
    private int ms(int duration){return animating()?duration:0;}

    /** A list card for this draw: key names the list (its title), selected is
     * the highlighted row and windowFirst the first visible row. */
    void list(Layout l,String listKey,int selected,int windowFirst,int rows,long now){
        boolean entering=!open,fresh=entering||!listShown||listKey==null||!listKey.equals(key)||rows!=count||!l.same(shown);
        target.set(l.left+Layout.ROW_INSET,l.rowTop(selected-windowFirst),l.right-l.left-2*Layout.ROW_INSET,Layout.rowHeight(),RADIUS,255);
        if(fresh||rows==0)focus.snap(target);else focus.to(target,now,ms(MOVE_MS),UiMotion.SPRING);
        if(fresh||!animating())scroll.snap(0);
        else if(windowFirst!=first){
            scroll.update(now);
            float limit=3*Layout.rowPitch(),from=scroll.value()+(windowFirst-first)*Layout.rowPitch();
            scroll.snap(Math.max(-limit,Math.min(limit,from)));scroll.to(0,now,SCROLL_MS,UiMotion.EASE_OUT);
        }
        if(entering)enter(now);
        cursor.finish();
        open=true;listShown=true;gridShown=false;key=listKey;first=windowFirst;count=rows;shown.set(l);
    }
    /** The shift grid for this draw, with its dot on cell (column, row). */
    void grid(Layout l,String gridKey,int column,int row,long now){
        boolean entering=!open,fresh=entering||!gridShown||gridKey==null||!gridKey.equals(key)||!l.same(shown);
        target.set(l.cellX(column),l.cellY(row),0,0,0,255);
        if(fresh)cursor.snap(target);else cursor.to(target,now,ms(CURSOR_MS),UiMotion.EASE_OUT);
        if(entering)enter(now);
        focus.finish();scroll.snap(0);
        open=true;gridShown=true;listShown=false;key=gridKey;shown.set(l);
    }
    private void enter(long now){
        if(!animating()){enter.snap(UiMotion.PROGRESS_MAX);return;}
        enter.snap(0);enter.to(UiMotion.PROGRESS_MAX,now,ENTER_MS,UiMotion.EASE_OUT);
    }
    /** No card in this draw: it is gone at once. */
    void closed(){
        if(!open)return;
        open=false;listShown=false;gridShown=false;key=null;
        enter.snap(UiMotion.PROGRESS_MAX);focus.finish();cursor.finish();scroll.snap(0);
    }
    /** The review switch for this draw; hidden places it for its next appearance. */
    void toggle(boolean visible,boolean original,long now){
        float side=original?0:UiMotion.PROGRESS_MAX;
        if(!visible){togglePlaced=false;toggle.snap(side);return;}
        if(!togglePlaced)toggle.snap(side);else toggle.to(side,now,ms(TOGGLE_MS),UiMotion.EASE_OUT);
        togglePlaced=true;
    }

    /** Moves everything to its place at now. True while anything still moves. */
    boolean advance(long now){
        boolean moving=focus.update(now);
        moving|=cursor.update(now);moving|=enter.update(now);moving|=scroll.update(now);moving|=toggle.update(now);
        return moving;
    }
    boolean active(){return focus.active()||cursor.active()||enter.active()||scroll.active()||toggle.active();}
    /** Whether a frame drawn at now still shows something in flight. The
     * frame that settles is drawn in full by the view, so the picture at rest
     * never depends on how the partial frames before it were clipped. */
    boolean movingAt(long now){return focus.movingAt(now)||cursor.movingAt(now)||enter.movingAt(now)||scroll.movingAt(now)||toggle.movingAt(now);}
    /** Lands everything on its target. A run in flight is dropped from the
     * statistics: it was cut short, not slow. True when something was moving. */
    boolean finish(){
        boolean moving=active();
        focus.finish();cursor.finish();enter.snap(UiMotion.PROGRESS_MAX);scroll.snap(0);toggle.snap(toggle.target());
        runKind=-1;
        return moving;
    }

    boolean entering(){return enter.active();}
    /** Horizontal offset of the entering card. */
    float enterShift(){return enter.active()?ENTER_SHIFT*(UiMotion.PROGRESS_MAX-enter.value())/UiMotion.PROGRESS_MAX:0;}
    /** Opacity of the card, 0–255. */
    int enterAlpha(){return enter.active()?ENTER_START_OPACITY+(int)((255-ENTER_START_OPACITY)*enter.value()/UiMotion.PROGRESS_MAX):255;}
    float scroll(){return scroll.value();}
    float cursorX(){return cursor.current.x;}
    float cursorY(){return cursor.current.y;}
    /** Review switch: 0 = 原片 (left), 1024 = LUT 成片 (right). */
    int toggle(){return UiMotion.clamp((int)toggle.value());}

    /** Sets dirtyLeft..dirtyBottom to what the moving parts can touch until
     * they settle, in layout units. False when nothing moves. The list areas
     * stay inside the card, away from its rounded edge, so a partial redraw
     * never cuts an anti-aliased shape of the card. */
    boolean dirty(){
        float l=Float.MAX_VALUE,t=Float.MAX_VALUE,r=-Float.MAX_VALUE,b=-Float.MAX_VALUE;
        Layout s=shown;
        if(enter.active()){l=s.left-2;t=s.top-2;r=s.right+ENTER_SHIFT+2;b=s.bottom+2;}
        if(scroll.active()){l=Math.min(l,s.left+2);t=Math.min(t,s.rowsTop-2);r=Math.max(r,s.right-2);b=Math.max(b,s.rowsBottom);}
        if(focus.active()){
            // Between start and target, and the spring's furthest point past the target.
            UiMotion.MorphRect.interpolateInto(focus.start,focus.target,SPRING_PEAK,far);
            float top=Math.min(focus.start.y,Math.min(focus.target.y,far.y))-1,bottom=Math.max(focus.start.bottom(),Math.max(focus.target.bottom(),far.bottom()))+1;
            l=Math.min(l,s.left+2);r=Math.max(r,s.right-2);
            t=Math.min(t,Math.max(s.rowsTop-2,top));b=Math.max(b,Math.min(s.rowsBottom,bottom));
        }
        if(cursor.active()){float m=s.cell+4;l=Math.min(l,s.gridLeft-m);t=Math.min(t,s.gridTop-m);r=Math.max(r,s.gridRight+m);b=Math.max(b,s.gridBottom+m);}
        if(toggle.active()){l=Math.min(l,TOGGLE_X-2);t=Math.min(t,TOGGLE_Y-2);r=Math.max(r,TOGGLE_X+TOGGLE_WIDTH+2);b=Math.max(b,TOGGLE_Y+TOGGLE_HEIGHT+2);}
        if(l>=r||t>=b)return false;
        dirtyLeft=l;dirtyTop=t;dirtyRight=r;dirtyBottom=b;return true;
    }
    /** Highest value of UiMotion.spring. */
    static final int SPRING_PEAK=1072;

    /** A flight has started and its settling frame has not been counted yet. */
    boolean flying(){return runKind>=0;}
    private int kind(){return enter.active()?ENTER:cursor.active()?CURSOR:toggle.active()?TOGGLE:MOVE;}
    /** After each drawn frame. moving: something still moves after it;
     * costMs: time spent drawing it; partial: an animation frame (only the
     * moving area was redrawn), as opposed to the full redraw a key causes.
     * True when a flight just settled: lastKind, lastFrames, lastAverage,
     * lastMax (animation frames, ms) and lastFull (slowest full redraw, ms)
     * describe it. */
    boolean frame(boolean moving,int costMs,boolean partial){
        if(runKind<0){
            if(!moving)return false;
            runKind=kind();runFrames=runSum=runMax=runCounted=runFull=0;
        }
        runFrames++;
        if(partial){runSum+=costMs;runCounted++;if(costMs>runMax)runMax=costMs;}
        else if(costMs>runFull)runFull=costMs;
        if(moving)return false;
        int k=runKind;runKind=-1;
        lastKind=k;lastFrames=runFrames;lastMax=runMax;lastFull=runFull;lastAverage=runCounted==0?0:runSum/runCounted;
        runs[k]++;frames[k]+=runFrames;sum[k]+=runSum;counted[k]+=runCounted;if(runMax>max[k])max[k]=runMax;if(runFull>fullMax)fullMax=runFull;
        if(runFrames<=FEW_FRAMES||runMax>SLOW_FRAME_MS){
            if(++bad>=BAD_RUNS&&!degraded){degraded=true;newlyDegraded=true;}
        }else bad=0;
        return true;
    }
    /** True once, right after motion switched itself off for this session. */
    boolean takeDegraded(){boolean value=newlyDegraded;newlyDegraded=false;return value;}
    boolean hasRuns(){for(int k=0;k<KINDS.length;k++)if(runs[k]>0)return true;return false;}
    /** One line for the diagnostic journal: per kind runs/frames/average/max
     * of animation frames in ms, the slowest full redraw and whether motion
     * switched itself off. Allocates: call it outside drawing. */
    String summary(){
        StringBuilder s=new StringBuilder("enabled=").append(enabled).append(" degraded=").append(degraded);
        for(int k=0;k<KINDS.length;k++)if(runs[k]>0)
            s.append(' ').append(KINDS[k]).append("=runs:").append(runs[k]).append(",frames:").append(frames[k])
                .append(",avg_ms:").append(counted[k]==0?0:sum[k]/counted[k]).append(",max_ms:").append(max[k]);
        return s.append(" full_redraw_max_ms=").append(fullMax).toString();
    }
    /** Starts the session statistics again (after they were logged). */
    void resetStatistics(){
        for(int k=0;k<KINDS.length;k++)runs[k]=frames[k]=sum[k]=counted[k]=max[k]=0;
        fullMax=0;
    }
}

package io.github.englandlobster.lutcamera;

/** Motion state of the LUT library screens (CameraPage): what moves, how far
 * and for how long. Pure Java on UiMotion, so the host and the API10 emulator
 * test the same choreography the camera runs. The key handlers never wait for
 * any of this: LibraryHome changes at once, and the next draw hands the new
 * layout to home() or rows(), which retargets whatever is still flying.
 *
 * - focus: the highlight box. Inside a pane it slides (MOVE_MS, spring);
 *   between panes it morphs position and size (PANE_MS, spring). Its opacity
 *   field is the accent amount: 255 = neutral fill with the amber bar (LUT
 *   list, LUT actions, single-column pages), 0 = warm fill without a bar
 *   (category sidebar).
 * - panel: right column, 0 = reference photo above the info card, 1024 = LUT
 *   actions open (compact photo, title, action rows). PANEL_MS, ease-out.
 * - scroll: pixel offset of the LUT rows while the six-row window shifts; it
 *   runs to 0. SCROLL_MS, ease-out.
 * - fade: alpha of a new reference photo over the previous one. FADE_MS.
 * - page: entry of a different page (home / settings / sub-pages): a short
 *   horizontal shift with a veil in the background colour. PAGE_MS.
 *
 * With motion switched off (应用设置 → 界面动效) every duration is 0: targets
 * snap, advance() returns false and the view schedules no frame. */
final class HomeMotion {
    static final int MOVE_MS=150,PANE_MS=190,PANEL_MS=190,SCROLL_MS=140,FADE_MS=130,PAGE_MS=160;
    static final float PAGE_SHIFT=18,ACTION_SLIDE=8,RADIUS=10;
    /** A new page starts at about 30 % opacity, so its first frame is already readable. */
    static final int PAGE_START_OPACITY=77;
    static final int NONE=-1,CATEGORIES=0,LIST=1,ACTIONS=2,ROWS=3;
    /** Row geometry of CameraPage's single-column pages (four rows per page). */
    static final float ROWS_X=28,ROWS_TOP=148,ROWS_PITCH=62,ROWS_HEIGHT=56;
    /** The same with 字体大小：大: still four rows, from under a tighter title. */
    static float rowsTop(){return UiText.pick(ROWS_TOP,130);}
    static float rowsPitch(){return UiText.pick(ROWS_PITCH,67);}
    static float rowsHeight(){return UiText.pick(ROWS_HEIGHT,62);}
    /** A window jump of more rows than this starts the glide from here. */
    static final int MAX_SCROLL_ROWS=3;

    final UiMotion.RectTween focus=new UiMotion.RectTween();
    private final UiMotion.Value panel=new UiMotion.Value(),scroll=new UiMotion.Value(),fade=new UiMotion.Value(),page=new UiMotion.Value();
    private final UiMotion.MorphRect target=new UiMotion.MorphRect();
    private boolean enabled=true,focusVisible,snapNext;
    private int pane=NONE,listFirst,listCount,pageDirection=1;
    private float width;private String listKey;

    HomeMotion(){fade.snap(255);page.snap(UiMotion.PROGRESS_MAX);}

    boolean enabled(){return enabled;}
    /** Off: everything in flight lands at once and nothing animates again. */
    void enabled(boolean on){enabled=on;if(!on)finish();}
    private int ms(int duration){return enabled?duration:0;}

    /** Home screen layout for this draw. pane is CATEGORIES, LIST or
     * ACTIONS; categoryRow, listRow and actionRow are visible row positions;
     * first is the first visible LUT; key names the list (the group), so a
     * different group never scrolls. */
    void home(LibraryHome.Layout l,int nextPane,int categoryRow,int listRow,int first,int count,String key,int actionRow,long now){
        boolean fresh=snapNext||pane==NONE||pane==ROWS||l.width!=width,show=true;
        if(nextPane==CATEGORIES)target.set(l.leftX,l.categoryTop(categoryRow),l.leftRight-l.leftX,l.categoryHeight,RADIUS,0);
        else if(nextPane==ACTIONS)target.set(l.previewX,l.actionTop(actionRow),l.previewRight-l.previewX,l.actionHeight,RADIUS,255);
        else{target.set(l.listX,l.rowTop(listRow),l.listRight-l.listX,l.rowHeight,RADIUS,255);show=count>0;}
        if(fresh||!show||!focusVisible)focus.snap(target);
        else focus.to(target,now,ms(nextPane==pane?MOVE_MS:PANE_MS),UiMotion.SPRING);
        focusVisible=show;
        float open=nextPane==ACTIONS?UiMotion.PROGRESS_MAX:0;
        if(fresh)panel.snap(open);else panel.to(open,now,ms(PANEL_MS),UiMotion.EASE_OUT);
        boolean sameList=!fresh&&key!=null&&key.equals(listKey)&&count==listCount;
        if(!sameList||!enabled)scroll.snap(0);
        else if(first!=listFirst){
            scroll.update(now);
            float pitch=l.rowHeight+l.rowGap,limit=MAX_SCROLL_ROWS*pitch,from=scroll.value()+(first-listFirst)*pitch;
            scroll.snap(Math.max(-limit,Math.min(limit,from)));scroll.to(0,now,SCROLL_MS,UiMotion.EASE_OUT);
        }
        pane=nextPane;width=l.width;listFirst=first;listCount=count;listKey=key;snapNext=false;
    }

    /** Single-column page for this draw: row is the highlighted row's
     * position on its page of four, pageFirst the first row of that page. */
    void rows(float pageWidth,int row,int pageFirst,int count,long now){
        boolean fresh=snapNext||pane!=ROWS||pageWidth!=width||pageFirst!=listFirst,show=count>0;
        target.set(ROWS_X,rowsTop()+row*rowsPitch(),pageWidth-2*ROWS_X,rowsHeight(),RADIUS,255);
        if(fresh||!show||!focusVisible)focus.snap(target);
        else focus.to(target,now,ms(MOVE_MS),UiMotion.SPRING);
        focusVisible=show;panel.snap(0);scroll.snap(0);
        pane=ROWS;width=pageWidth;listFirst=pageFirst;listCount=count;listKey=null;snapNext=false;
    }

    /** A different page is about to be drawn: direction +1 enters (content
     * arrives from the right), -1 returns. The highlight starts in place. */
    void page(int direction,long now){
        snapNext=true;pageDirection=direction<0?-1:1;
        if(!enabled){page.snap(UiMotion.PROGRESS_MAX);return;}
        page.snap(0);page.to(UiMotion.PROGRESS_MAX,now,PAGE_MS,UiMotion.EASE_OUT);
    }
    /** Ends the page entry at once (any key press). */
    void finishPage(){page.snap(UiMotion.PROGRESS_MAX);}

    /** A new reference photo is shown: it fades in from now. */
    void preview(long now){
        if(!enabled){fade.snap(255);return;}
        fade.snap(0);fade.to(255,now,FADE_MS,UiMotion.EASE_OUT);
    }
    void finishFade(){fade.snap(255);}

    /** Moves everything to its place at now. True while anything still moves. */
    boolean advance(long now){
        boolean moving=focus.update(now);
        moving|=panel.update(now);moving|=scroll.update(now);moving|=fade.update(now);moving|=page.update(now);
        return moving;
    }
    boolean active(){return focus.active()||panel.active()||scroll.active()||fade.active()||page.active();}
    /** Lands everything on its target (pause, destroy, before capture, motion off). */
    void finish(){focus.finish();panel.snap(panel.target());scroll.snap(0);fade.snap(255);page.snap(UiMotion.PROGRESS_MAX);}

    boolean focusVisible(){return focusVisible;}
    /** 0 = info card, 1024 = LUT actions. */
    int panel(){return UiMotion.clamp((int)panel.value());}
    boolean panelActive(){return panel.active();}
    float scroll(){return scroll.value();}
    boolean scrollActive(){return scroll.active();}
    /** Alpha of the newest reference photo, 0–255. */
    int fade(){int a=(int)fade.value();return a<0?0:a>255?255:a;}
    boolean fading(){return fade.active();}
    boolean pageActive(){return page.active();}
    /** Horizontal offset of the entering page, in layout units. */
    float pageShift(){return page.active()?pageDirection*PAGE_SHIFT*(UiMotion.PROGRESS_MAX-page.value())/UiMotion.PROGRESS_MAX:0;}
    /** Alpha of the background-colour veil over the entering page, 0–255. */
    int pageVeil(){return page.active()?(int)((255-PAGE_START_OPACITY)*(UiMotion.PROGRESS_MAX-page.value())/UiMotion.PROGRESS_MAX):0;}
}

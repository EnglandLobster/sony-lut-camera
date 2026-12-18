package io.github.englandlobster.lutcamera;

import java.lang.reflect.Method;

/** Capture overlay choreography (PanelMotion): the list card's entrance,
 * highlight slide and row glide, the shift grid's dot, the review switch, the
 * shared window rule, the redraw areas, landing on demand (shutter, unsteady
 * camera, motion off), the slow-body safety switch and its statistics, and
 * no allocation per frame. Java 7 / API10: host and API10 emulator. */
public final class PanelMotionTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static void near(float actual,float expected,float tolerance,String why){
        if(Math.abs(actual-expected)>tolerance)throw new AssertionError(why+": "+actual+" != "+expected);
    }
    private static final int MAX=UiMotion.PROGRESS_MAX;
    private static final float PITCH=PanelMotion.Layout.ROW_PITCH;

    public static void main(String[] args)throws Exception{I18n.force("zh");
        windowRule();
        geometry();
        durations();
        entrance();
        highlight();
        rowGlide();
        shiftCursor();
        reviewSwitch();
        redrawAreas();
        landing();
        motionOff();
        slowBodies();
        statistics();
        String allocation=allocations();
        System.out.println("PASS_PANEL_MOTION window rule, entrance 130 ms, slide 150 ms, glide 140 ms, cursor 100 ms, switch 150 ms, redraw areas, landing, safety switch; "+allocation);
    }

    /** The viewfinder lists scroll like the home screen's LUT list: two rows
     * above the highlight, a full window at the end. */
    private static void windowRule(){
        require(PanelMotion.VISIBLE_ROWS==7&&PanelMotion.LEAD_ROWS==2,"seven rows, two of context");
        int[] first29={0,0,0,1,2,3,4};
        for(int i=0;i<first29.length;i++)require(PanelMotion.windowStart(i,29)==first29[i],"ISO list of 29, row "+i+": "+PanelMotion.windowStart(i,29));
        require(PanelMotion.windowStart(13,29)==11&&PanelMotion.windowStart(24,29)==22,"two rows of context in the middle");
        require(PanelMotion.windowStart(25,29)==22&&PanelMotion.windowStart(28,29)==22,"the window stays full over the last rows");
        for(int i=0;i<5;i++)require(PanelMotion.windowStart(i,5)==0,"a short list never scrolls");
        require(PanelMotion.windowStart(0,0)==0&&PanelMotion.windowStart(9,1)==0&&PanelMotion.windowStart(-3,29)==0&&PanelMotion.windowStart(99,29)==22,"empty, single and out-of-range");
        // The highlight really moves at both ends and the rows scroll in between.
        int moved=0,scrolled=0;
        for(int i=1;i<29;i++){
            int before=(i-1)-PanelMotion.windowStart(i-1,29),after=i-PanelMotion.windowStart(i,29);
            if(after!=before)moved++;else scrolled++;
            require(after>=0&&after<7,"row "+i+" is inside the window");
        }
        require(moved==6&&scrolled==22,"29 rows: 6 highlight moves (2 at the top, 4 at the end), 22 scrolls; got "+moved+"/"+scrolled);
        // The same rule as the LUT library's list.
        for(int count=0;count<20;count++)for(int i=0;i<Math.max(1,count);i++)
            require(UiList.windowStart(i,count,LibraryHome.LIST_ROWS,LibraryHome.LIST_LEAD)==LibraryHome.listStart(i,count),"home list uses the shared rule at "+i+"/"+count);
        require(LibraryHome.listStart(4,10)==2&&LibraryHome.listStart(9,10)==4&&LibraryHome.listStart(6,7)==1,"home list values unchanged");
    }

    private static void geometry(){
        PanelMotion.Layout l=new PanelMotion.Layout().list(640,29,true);
        require(l.left==320&&l.right==620&&l.top==74&&l.visible==7&&l.rowsTop==118&&l.rowsBottom==118+7*38&&l.bottom==74+50+7*38+30,"ISO list card at 640");
        require(l.rowTop(0)==118&&l.rowTop(6)==118+6*38,"row tops");
        l.list(720,3,false);
        require(l.left==400&&l.right==700&&l.visible==3&&l.bottom==74+50+3*38+8,"three rows without a hint at 720");
        l.list(300,2,true);require(l.left==20&&l.right==280,"a narrow page narrows the card");
        // A6300 white balance shift: A-B and G-M both -7..7, 15 x 15 cells of 12 px.
        l.grid(640,15,15,true);
        require(l.grid&&l.cell==12&&l.gridRight-l.gridLeft==180&&l.gridBottom-l.gridTop==180&&l.gridTop==74+64&&l.gridLeft==320+60,"15 x 15 grid");
        require(l.cellX(7)==l.gridLeft+90&&l.cellY(0)==l.gridTop+6&&l.bottom==74+64+180+30+26+30,"cell centres and card height");
        l.grid(640,29,15,false);near(l.cell,220f/29,.001f,"a wide range shrinks the cells");
        PanelMotion.Layout a=new PanelMotion.Layout().list(640,5,true),b=new PanelMotion.Layout().list(640,5,true);
        require(a.same(b)&&!a.same(new PanelMotion.Layout().list(640,6,true))&&!a.same(new PanelMotion.Layout().list(700,5,true)),"same()");
    }

    /** Every flight ends inside the 250 ms pause before a list's camera write. */
    private static void durations(){
        int settle=250; // PreJpegProbeActivity.SELECTION_SETTLE_MS
        require(PanelMotion.MOVE_MS==150&&PanelMotion.SCROLL_MS==140&&PanelMotion.ENTER_MS==130&&PanelMotion.CURSOR_MS==100&&PanelMotion.TOGGLE_MS==150,"durations");
        require(PanelMotion.MOVE_MS<settle&&PanelMotion.SCROLL_MS<settle&&PanelMotion.ENTER_MS<settle&&PanelMotion.CURSOR_MS<settle&&PanelMotion.TOGGLE_MS<settle,"shorter than the write pause");
    }

    private static PanelMotion.Layout iso(){return new PanelMotion.Layout().list(640,29,true);}

    private static void entrance(){
        PanelMotion m=new PanelMotion();PanelMotion.Layout l=iso();
        require(!m.active()&&m.enterShift()==0&&m.enterAlpha()==255,"at rest");
        m.list(l,"ISO",13,11,29,1000);
        require(m.advance(1000)&&m.entering()&&m.enterShift()==PanelMotion.ENTER_SHIFT&&m.enterAlpha()==PanelMotion.ENTER_START_OPACITY,"the card starts 14 px to the right at about 30 % opacity");
        require(!m.focus.active()&&m.focus.current.y==l.rowTop(2)&&m.focus.current.x==l.left+8&&m.focus.current.width==284&&m.focus.current.height==34&&m.focus.current.radius==10,"its highlight is in place: row 2 of the window, radius 10");
        float shift=m.enterShift();int alpha=m.enterAlpha();
        for(long t=1000;t<1000+PanelMotion.ENTER_MS;t+=4){m.advance(t);require(m.enterShift()<=shift&&m.enterShift()>=0&&m.enterAlpha()>=alpha&&m.enterAlpha()<=255,"the entrance only settles");shift=m.enterShift();alpha=m.enterAlpha();}
        require(m.advance(1000+PanelMotion.ENTER_MS-1)&&m.movingAt(1000+PanelMotion.ENTER_MS-1),"still entering one millisecond before ENTER_MS");
        // The view draws the settling frame in full: it asks before drawing whether a frame at that time still moves.
        require(!m.movingAt(1000+PanelMotion.ENTER_MS)&&m.active(),"a frame at ENTER_MS settles (asked without advancing)");
        require(!m.advance(1000+PanelMotion.ENTER_MS)&&m.enterShift()==0&&m.enterAlpha()==255&&!m.active(),"entered after ENTER_MS");
        // No exit: a closed card is gone with the next frame.
        m.list(l,"ISO",14,12,29,2000);require(m.advance(2010),"moving");
        m.closed();
        require(!m.active()&&!m.advance(2011)&&m.enterShift()==0&&m.scroll()==0,"closing lands everything at once");
        // Opening again enters again; another list in the open card does not.
        m.list(l,"ISO",3,1,29,3000);require(m.advance(3000)&&m.entering(),"a reopened card enters again");
        m.finish();
        PanelMotion.Layout options=new PanelMotion.Layout().list(640,3,true);
        m.list(new PanelMotion.Layout().list(640,10,true),"拍摄设置",1,0,10,4000);m.finish();
        m.list(options,"对焦区域",2,0,3,5000);
        require(!m.advance(5000)&&!m.entering()&&m.focus.current.y==options.rowTop(2),"an option list replaces the settings without motion");
        // The shift grid over the open white balance list: no entrance either.
        PanelMotion.Layout grid=new PanelMotion.Layout().grid(640,15,15,true);
        m.grid(grid,"白平衡偏移",7,7,6000);require(!m.advance(6000)&&m.cursorX()==grid.cellX(7)&&m.cursorY()==grid.cellY(7),"the grid is placed in the open card");
    }

    private static void highlight(){
        PanelMotion m=new PanelMotion();PanelMotion.Layout l=iso();
        m.list(l,"ISO",0,0,29,0);m.finish();
        // ↓ at the top of the list: the highlight slides one row.
        m.list(l,"ISO",1,0,29,1000);
        require(m.advance(1000)&&m.focus.active()&&m.focus.current.y==l.rowTop(0)&&!m.entering(),"the slide starts on the old row");
        require(m.advance(1000+PanelMotion.MOVE_MS-1),"still sliding one millisecond before MOVE_MS");
        require(!m.advance(1000+PanelMotion.MOVE_MS)&&m.focus.current.y==l.rowTop(1),"on the new row after MOVE_MS");
        // The dial turns again in mid-flight: on from the box on screen, no jump.
        m.list(l,"ISO",2,0,29,2000);m.advance(2060);float y=m.focus.current.y;require(y>l.rowTop(1)&&y<l.rowTop(2),"in flight");
        m.list(l,"ISO",1,0,29,2060);
        require(m.advance(2060)&&m.focus.current.y==y&&m.focus.start.y==y&&m.focus.target.y==l.rowTop(1),"retarget: start is the box on screen");
        long last=-1;for(long t=2060;t<2060+400;t+=5)if(m.advance(t))last=t;
        require(last<2060+PanelMotion.MOVE_MS&&m.focus.current.y==l.rowTop(1),"lands within MOVE_MS of the last key");
        // The spring passes the row by 4.7 % and comes back.
        m.list(l,"ISO",2,0,29,3000);m.advance(3000+PanelMotion.MOVE_MS*3/4);
        near(m.focus.current.y,l.rowTop(1)+PITCH*1072f/1024,.05f,"spring peak");
        m.finish();require(m.focus.current.y==l.rowTop(2),"finish lands on the row");
        // The delete confirmation (two rows) slides the same way.
        PanelMotion.Layout confirm=new PanelMotion.Layout().list(640,2,true);PanelMotion g=new PanelMotion();
        g.list(confirm,"删除这张照片？",0,0,2,0);g.finish();
        g.list(confirm,"删除这张照片？",1,0,2,100);require(g.advance(150)&&g.focus.active(),"取消 → 删除 slides");
        require(!g.advance(100+PanelMotion.MOVE_MS)&&g.focus.current.y==confirm.rowTop(1),"on 删除");
    }

    private static void rowGlide(){
        PanelMotion m=new PanelMotion();PanelMotion.Layout l=iso();
        m.list(l,"ISO",13,11,29,0);m.finish();
        // ↓ in the middle: the window moves one row; the highlight stays, the rows glide under it.
        m.list(l,"ISO",14,12,29,1000);
        require(m.advance(1000)&&m.scroll()==PITCH&&!m.focus.active()&&m.focus.current.y==l.rowTop(2),"rows start one pitch lower; the highlight does not move");
        float last=PITCH;for(long t=1000;t<1000+PanelMotion.SCROLL_MS;t+=4){m.advance(t);require(m.scroll()<=last&&m.scroll()>=0,"the glide only approaches 0");last=m.scroll();}
        require(!m.advance(1000+PanelMotion.SCROLL_MS)&&m.scroll()==0,"rows in place after SCROLL_MS");
        m.list(l,"ISO",13,11,29,2000);require(m.advance(2000)&&m.scroll()==-PITCH,"↑ glides the other way");
        m.finish();
        // A fast dial: what is left of the glide is carried over, capped at three rows.
        m.list(l,"ISO",14,12,29,3000);m.advance(3040);float left=m.scroll();require(left>0&&left<PITCH,"in flight");
        m.list(l,"ISO",15,13,29,3040);require(m.advance(3040)&&Math.abs(m.scroll()-(left+PITCH))<.01f,"a second step adds one pitch to what is left");
        m.list(l,"ISO",24,22,29,3040);require(m.advance(3040)&&m.scroll()==3*PITCH,"capped at three rows");
        m.finish();
        // Near the end the window is full: the highlight moves, nothing glides.
        m.list(l,"ISO",25,22,29,4000);
        require(m.advance(4001)&&m.focus.active()&&m.scroll()==0,"over the last rows the highlight moves");
        m.finish();
        // Another list is simply there.
        m.list(new PanelMotion.Layout().list(640,13,true),"白平衡",5,3,13,5000);require(!m.advance(5000)&&m.scroll()==0,"a different list does not glide");
    }

    private static void shiftCursor(){
        PanelMotion m=new PanelMotion();PanelMotion.Layout g=new PanelMotion.Layout().grid(640,15,15,true);
        m.grid(g,"白平衡偏移 · 日光",7,7,0);
        require(m.advance(0)&&m.entering(),"a grid opened from live view enters like a list");
        m.finish();require(m.cursorX()==g.cellX(7)&&m.cursorY()==g.cellY(7),"dot on 0,0");
        // → A: one cell to the right in CURSOR_MS, ease-out (no overshoot).
        m.grid(g,"白平衡偏移 · 日光",8,7,1000);
        require(m.advance(1000)&&m.cursorX()==g.cellX(7),"the dot starts on its old cell");
        float x=g.cellX(7);for(long t=1000;t<1000+PanelMotion.CURSOR_MS;t+=3){m.advance(t);require(m.cursorX()>=x&&m.cursorX()<=g.cellX(8)&&m.cursorY()==g.cellY(7),"the dot only approaches its cell");x=m.cursorX();}
        require(!m.advance(1000+PanelMotion.CURSOR_MS)&&m.cursorX()==g.cellX(8),"on the cell after CURSOR_MS");
        // ↑ G while → is still flying: diagonal, from where the dot is.
        m.grid(g,"白平衡偏移 · 日光",9,7,2000);m.advance(2040);float fx=m.cursorX();
        m.grid(g,"白平衡偏移 · 日光",9,6,2040);require(m.advance(2040)&&m.cursorX()==fx&&m.cursorY()==g.cellY(7),"retarget from the dot on screen");
        m.advance(2040+PanelMotion.CURSOR_MS);require(!m.active()&&m.cursorX()==g.cellX(9)&&m.cursorY()==g.cellY(6),"lands on A2 G1");
        // Another preset's grid is placed.
        m.grid(g,"白平衡偏移 · 阴天",3,3,3000);require(!m.advance(3000)&&m.cursorX()==g.cellX(3),"another preset: placed");
    }

    private static void reviewSwitch(){
        PanelMotion m=new PanelMotion();
        m.toggle(false,false,0);require(!m.active()&&m.toggle()==MAX,"hidden: on LUT 成片");
        m.toggle(true,false,100);require(!m.advance(100)&&m.toggle()==MAX,"first shown: placed on LUT 成片");
        m.toggle(true,true,1000);
        require(m.advance(1000)&&m.toggle()==MAX,"● : the block starts under LUT 成片");
        int at=MAX;for(long t=1000;t<1000+PanelMotion.TOGGLE_MS;t+=4){m.advance(t);require(m.toggle()<=at&&m.toggle()>=0,"the block only approaches 原片");at=m.toggle();}
        require(!m.advance(1000+PanelMotion.TOGGLE_MS)&&m.toggle()==0,"under 原片 after TOGGLE_MS");
        m.toggle(true,false,2000);m.advance(2050);int mid=m.toggle();m.toggle(true,true,2050);
        require(m.advance(2050)&&m.toggle()==mid,"● again in mid-flight: back from where the block is");
        m.finish();require(m.toggle()==0,"finish lands under 原片");
        // Leaving review and coming back: placed for the photo on screen, no slide.
        m.toggle(false,false,3000);m.toggle(true,false,3100);require(!m.advance(3100)&&m.toggle()==MAX,"a new review is placed");
        require(PanelMotion.TOGGLE_WIDTH==184&&PanelMotion.TOGGLE_HEIGHT==35,"switch size");
    }

    /** Animation frames redraw only what moves. */
    private static void redrawAreas(){
        PanelMotion m=new PanelMotion();PanelMotion.Layout l=iso();
        require(!m.dirty()&&!m.movingAt(0),"nothing moves: nothing to redraw");
        m.list(l,"ISO",0,0,29,0);m.advance(0);
        require(m.dirty()&&m.dirtyLeft==l.left-2&&m.dirtyTop==l.top-2&&m.dirtyRight==l.right+PanelMotion.ENTER_SHIFT+2&&m.dirtyBottom==l.bottom+2,"entrance: the card and its way in");
        m.finish();require(!m.dirty(),"landed: nothing to redraw");
        // Highlight slide: the two rows, inside the card.
        m.list(l,"ISO",1,0,29,1000);m.advance(1000);
        require(m.dirty()&&m.dirtyLeft==l.left+2&&m.dirtyRight==l.right-2,"slide: inside the card, clear of its edge");
        require(m.dirtyTop==l.rowsTop-1&&m.dirtyBottom>l.rowTop(1)+34&&m.dirtyBottom<l.rowTop(2),"slide: rows 0 and 1 and the overshoot, not the row below; bottom "+m.dirtyBottom);
        for(long t=1000;t<=1000+PanelMotion.MOVE_MS;t+=3){m.advance(t);UiMotion.MorphRect f=m.focus.current;
            require(f.y>=m.dirtyTop&&f.bottom()<=m.dirtyBottom&&f.x>=m.dirtyLeft&&f.right()<=m.dirtyRight,"the highlight stays inside its redraw area at "+t);}
        // A slide to the last visible row: the overshoot is cut at the rows' viewport.
        m.list(l,"ISO",6,4,29,2000);m.finish();m.list(l,"ISO",28,22,29,2100);m.advance(2100);
        require(m.dirty()&&m.dirtyTop>=l.rowsTop-2&&m.dirtyBottom<=l.rowsBottom,"never outside the rows' viewport");
        m.finish();
        // Row glide: the rows' viewport.
        m.list(l,"ISO",13,11,29,3000);m.finish();m.list(l,"ISO",14,12,29,3100);m.advance(3100);
        require(m.dirty()&&m.dirtyTop==l.rowsTop-2&&m.dirtyBottom==l.rowsBottom&&m.dirtyLeft==l.left+2&&m.dirtyRight==l.right-2,"glide: the rows' viewport");
        m.finish();m.closed();
        // Shift grid: the grid and the dot's rim, inside the card.
        PanelMotion.Layout g=new PanelMotion.Layout().grid(640,15,15,true);
        m.grid(g,"偏移",7,7,4000);m.finish();m.grid(g,"偏移",14,0,4100);m.advance(4100);
        require(m.dirty()&&m.dirtyLeft==g.gridLeft-16&&m.dirtyTop==g.gridTop-16&&m.dirtyRight==g.gridRight+16&&m.dirtyBottom==g.gridBottom+16,"cursor: the grid plus the dot's rim");
        require(m.dirtyLeft>g.left&&m.dirtyRight<g.right&&m.dirtyTop>g.top&&m.dirtyBottom<g.bottom,"inside the card");
        m.finish();m.closed();
        // Review switch: about 184 x 35.
        m.toggle(true,false,5000);m.toggle(true,true,5100);m.advance(5100);
        require(m.dirty()&&m.dirtyLeft==22&&m.dirtyTop==76&&m.dirtyRight==210&&m.dirtyBottom==115,"switch: its own box");
    }

    /** Shutter keys, an unsteady camera and closing land everything. */
    private static void landing(){
        PanelMotion m=new PanelMotion();PanelMotion.Layout l=iso();
        m.list(l,"ISO",13,11,29,0);m.advance(40);require(m.active(),"entering");
        require(m.finish()&&!m.active()&&!m.advance(41)&&m.enterShift()==0&&m.enterAlpha()==255,"finish (shutter key): landed, nothing left to schedule");
        require(!m.finish(),"finish with nothing moving reports nothing");
        // The camera is busy (capture, preview transition): nothing starts.
        m.steady(false);
        m.list(l,"ISO",14,12,29,1000);require(!m.active()&&!m.advance(1000)&&m.focus.current.y==l.rowTop(2)&&m.scroll()==0,"unsteady: in place at once");
        m.closed();m.list(l,"ISO",3,1,29,1100);require(!m.active()&&m.enterShift()==0,"unsteady: no entrance");
        m.toggle(true,false,1200);m.toggle(true,true,1300);require(!m.active()&&m.toggle()==0,"unsteady: the switch snaps");
        // It becomes unsteady in mid-flight: lands on the next frame's check.
        m.steady(true);m.list(l,"ISO",4,2,29,2000);require(m.advance(2010),"steady again: moves");
        m.steady(false);require(!m.active()&&m.focus.current.y==l.rowTop(2)&&m.scroll()==0,"turning unsteady lands the flight");
        m.steady(true);
        // Every flight at once, then finish.
        PanelMotion all=new PanelMotion();
        all.list(l,"ISO",0,0,29,0);all.finish();all.list(l,"ISO",3,1,29,100);all.toggle(true,false,100);all.toggle(true,true,110);
        require(all.advance(120)&&all.finish()&&!all.active()&&all.scroll()==0&&all.toggle()==0&&all.focus.current.same(all.focus.target),"finish lands list and switch");
    }

    /** 界面动效 关: nothing is ever active in capture or the history. */
    private static void motionOff(){
        PanelMotion m=new PanelMotion();PanelMotion.Layout l=iso(),g=new PanelMotion.Layout().grid(640,15,15,true);
        require(m.enabled(),"on by default");
        m.list(l,"ISO",0,0,29,0);require(m.advance(10),"on: enters");
        m.enabled(false);
        require(!m.enabled()&&!m.active()&&m.enterShift()==0&&m.enterAlpha()==255,"switching off lands what was flying");
        m.list(l,"ISO",5,3,29,100);require(!m.active()&&m.focus.current.y==l.rowTop(2)&&m.scroll()==0,"off: rows in place");
        m.closed();m.list(l,"ISO",5,3,29,200);require(!m.active()&&m.enterShift()==0&&m.enterAlpha()==255,"off: no entrance");
        m.closed();m.grid(g,"偏移",7,7,300);m.grid(g,"偏移",9,3,400);require(!m.active()&&m.cursorX()==g.cellX(9)&&m.cursorY()==g.cellY(3),"off: the dot jumps");
        m.toggle(true,false,500);m.toggle(true,true,600);require(!m.active()&&m.toggle()==0,"off: the switch jumps");
        for(long t=0;t<1000;t+=9)require(!m.advance(t)&&!m.dirty(),"off: never a frame to schedule");
        require(!m.frame(false,3,false)&&!m.hasRuns(),"off: no statistics either");
    }

    /** One flight of full then animation frames; returns what frame() said at the end. */
    private static boolean fly(PanelMotion m,PanelMotion.Layout l,int row,int frames,int cost){
        m.list(l,"ISO",row,0,29,0);
        boolean settled=m.frame(frames>1,9,false); // the key's full redraw
        for(int i=1;i<frames;i++)settled=m.frame(i<frames-1,cost,true);
        m.finish();
        return settled;
    }
    /** A body that cannot animate switches motion off for the session. */
    private static void slowBodies(){
        PanelMotion.Layout l=iso();
        // A healthy body: five frames of a few ms. Never degraded.
        PanelMotion fast=new PanelMotion();fast.list(l,"ISO",0,0,29,0);fast.finish();
        for(int i=0;i<40;i++)require(fly(fast,l,1+i%2,5,6)&&!fast.degraded(),"healthy runs never degrade");
        // Two flights in a row that got two frames each: degraded.
        PanelMotion slow=new PanelMotion();slow.list(l,"ISO",0,0,29,0);slow.finish();
        require(fly(slow,l,1,2,20)&&!slow.degraded()&&!slow.takeDegraded(),"one starved flight is not enough");
        require(fly(slow,l,2,2,20)&&slow.degraded()&&slow.takeDegraded()&&!slow.takeDegraded(),"two in a row: motion is off for the session, reported once");
        require(slow.enabled(),"the user's setting is untouched");
        slow.list(l,"ISO",1,0,29,5000);require(!slow.active()&&slow.focus.current.y==l.rowTop(1),"degraded: everything is in place at once");
        slow.closed();slow.list(l,"ISO",1,0,29,6000);require(!slow.active()&&slow.enterShift()==0,"degraded: no entrance");
        // A slow animation frame (over 50 ms) counts the same; the key's full redraw does not.
        PanelMotion heavy=new PanelMotion();heavy.list(l,"ISO",0,0,29,0);heavy.finish();
        fly(heavy,l,1,5,PanelMotion.SLOW_FRAME_MS+1);require(!heavy.degraded(),"one slow flight");
        fly(heavy,l,2,5,PanelMotion.SLOW_FRAME_MS+1);require(heavy.degraded(),"two slow flights: off");
        PanelMotion full=new PanelMotion();full.list(l,"ISO",0,0,29,0);full.finish();
        for(int i=0;i<6;i++){full.list(l,"ISO",1+i%2,0,29,0);full.frame(true,90,false);full.frame(true,8,true);full.frame(true,8,true);full.frame(false,8,true);}
        require(!full.degraded()&&full.lastFull==90&&full.lastMax==8,"a slow full redraw alone never degrades");
        // A good flight between two bad ones starts the count again.
        PanelMotion mixed=new PanelMotion();mixed.list(l,"ISO",0,0,29,0);mixed.finish();
        fly(mixed,l,1,2,20);fly(mixed,l,2,5,6);fly(mixed,l,1,2,20);require(!mixed.degraded(),"bad, good, bad: not in a row");
        fly(mixed,l,2,2,20);require(mixed.degraded(),"then two in a row");
        // A flight cut short by the shutter is not a slow one.
        PanelMotion cut=new PanelMotion();cut.list(l,"ISO",0,0,29,0);cut.finish();
        for(int i=0;i<6;i++){cut.list(l,"ISO",1+i%2,0,29,0);cut.frame(true,9,false);cut.finish();require(!cut.frame(false,9,false),"a landed flight reports nothing");}
        require(!cut.degraded()&&!cut.hasRuns(),"cut flights are not counted");
    }

    private static void statistics(){
        PanelMotion m=new PanelMotion();PanelMotion.Layout l=iso();
        require(!m.hasRuns()&&m.summary().equals("enabled=true degraded=false full_redraw_max_ms=0"),"empty summary: "+m.summary());
        // Entrance: full frame of 30 ms, three animation frames of 4, 6 and 8 ms.
        m.list(l,"ISO",0,0,29,0);m.advance(0);
        require(!m.frame(true,30,false)&&!m.frame(true,4,true)&&!m.frame(true,6,true),"in flight");
        require(m.frame(false,8,true)&&m.lastKind==PanelMotion.ENTER&&m.lastFrames==4&&m.lastAverage==6&&m.lastMax==8&&m.lastFull==30,"entrance run");
        m.finish();
        // Two slides.
        for(int i=0;i<2;i++){m.list(l,"ISO",1+i,0,29,1000+i*500);m.advance(1000+i*500);m.frame(true,20,false);m.frame(true,10,true);m.frame(false,12,true);m.finish();}
        require(m.lastKind==PanelMotion.MOVE&&m.lastFrames==3&&m.lastAverage==11&&m.lastMax==12,"slide run");
        // Review switch.
        m.closed();m.toggle(true,false,3000);m.toggle(true,true,3100);m.advance(3100);m.frame(true,15,false);m.frame(true,2,true);m.frame(true,2,true);m.frame(false,3,true);m.finish();
        require(m.lastKind==PanelMotion.TOGGLE,"switch run");
        // Shift dot.
        PanelMotion.Layout g=new PanelMotion.Layout().grid(640,15,15,true);
        m.grid(g,"偏移",7,7,4000);m.finish();m.grid(g,"偏移",8,7,4100);m.advance(4100);m.frame(true,25,false);m.frame(true,5,true);m.frame(true,5,true);m.frame(false,5,true);
        require(m.lastKind==PanelMotion.CURSOR&&m.hasRuns(),"cursor run");
        String s=m.summary();
        require(s.equals("enabled=true degraded=false enter=runs:1,frames:4,avg_ms:6,max_ms:8 move=runs:2,frames:6,avg_ms:11,max_ms:12 cursor=runs:1,frames:4,avg_ms:5,max_ms:5 toggle=runs:1,frames:4,avg_ms:2,max_ms:3 full_redraw_max_ms=30"),"summary: "+s);
        m.resetStatistics();require(!m.hasRuns()&&m.summary().equals("enabled=true degraded=false full_redraw_max_ms=0"),"statistics start again");
        require(PanelMotion.KINDS.length==4&&PanelMotion.KINDS[PanelMotion.ENTER].equals("enter")&&PanelMotion.KINDS[PanelMotion.MOVE].equals("move")
            &&PanelMotion.KINDS[PanelMotion.CURSOR].equals("cursor")&&PanelMotion.KINDS[PanelMotion.TOGGLE].equals("toggle"),"kind names");
    }

    /** On Dalvik (API10 emulator): frames allocate nothing. */
    private static String allocations()throws Exception{
        Method start,count;
        try{Class<?> debug=Class.forName("android.os.Debug");start=debug.getMethod("startAllocCounting");count=debug.getMethod("getThreadAllocCount");}
        catch(ClassNotFoundException host){return "allocation count needs Dalvik (skipped on the host)";}
        PanelMotion m=new PanelMotion();PanelMotion.Layout list=new PanelMotion.Layout(),grid=new PanelMotion.Layout();
        m.list(list.list(640,29,true),"ISO",0,0,29,0);m.finish();
        start.invoke(null);
        int empty=frames(m,list,grid,count,0),moving=frames(m,list,grid,count,300);
        // Reading the counter by reflection costs the same in both runs.
        require(moving==empty,"300 animated frames allocate nothing (extra objects: "+(moving-empty)+")");
        return "0 allocations in 300 animated frames on Dalvik";
    }
    private static int frames(PanelMotion m,PanelMotion.Layout list,PanelMotion.Layout grid,Method count,int frames)throws Exception{
        int before=(Integer)count.invoke(null);
        long now=10000;int sum=0;
        for(int i=0;i<frames;i++){
            now+=20;
            // Every 7 frames a key: list rows, the grid, closing and the review switch.
            if(i%7==0){int step=i/7;
                if(step%5==3){m.grid(grid.grid(640,15,15,true),"偏移",step%15,(step*3)%15,now);}
                else if(step%5==4){m.closed();m.toggle(true,step%2==0,now);}
                else{int row=(step*5)%29;m.toggle(false,false,now);m.list(list.list(640,29,true),"ISO",row,PanelMotion.windowStart(row,29),29,now);}
            }
            boolean moving=m.advance(now);
            if(m.dirty())sum+=(int)m.dirtyLeft+(int)m.dirtyBottom;
            sum+=(int)m.focus.current.y+(int)m.scroll()+(int)m.cursorX()+m.toggle()+m.enterAlpha()+(int)m.enterShift();
            m.frame(moving,3,i%7!=0);
        }
        int after=(Integer)count.invoke(null);
        if(sum==Integer.MIN_VALUE)throw new AssertionError("unreachable");
        return after-before;
    }
}

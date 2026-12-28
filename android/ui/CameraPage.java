package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.graphics.*;
import android.os.Debug;
import android.os.Handler;
import android.os.SystemClock;
import android.view.MotionEvent;
import java.util.*;

/** Physical-key UI with separate LCD/EVF geometry. The home screen (Home)
 * has three columns: categories, LUTs and the live LUT reference photo.
 *
 * Motion (HomeMotion on UiMotion): the focus highlight slides and morphs, the
 * right column expands and collapses, the LUT rows glide when the window
 * shifts, a new reference photo fades in and a different page enters with a
 * short shift. Callers only change the fields and invalidate, as before;
 * onDraw compares the new layout with the one being shown and animates from
 * whatever is on screen at that moment. Frames run on a Handler only while
 * something moves, and onDraw allocates nothing per frame. */
final class CameraPage extends SonyReviewView {
    static final int BG=0xff0d1114,PANEL=0xff181e22,FOCUS=0xff282a28,LINE=0xff30383d,TEXT=0xfff2f3ef,MUTED=0xff9ba6ab,ACCENT=0xffeac28c,ERROR=0xfff0a092;
    static final class Row {
        final String title,detail,badge;final boolean good;
        Row(String title,String detail,String badge){this(title,detail,badge,true);}
        Row(String title,String detail,String badge,boolean good){this.title=title;this.detail=detail;this.badge=badge;this.good=good;}
    }
    interface Tap {void select(int row);}
    /** Home screen touch (A5100, NEX-5R/5T): visible-page row indexes are
     * already turned into list positions. */
    interface HomeTap {void category(int row);void lut(int row);void preview();void action(int row);}
    /** Scheme C home screen (LibraryHome): category sidebar, LUT list,
     * reference photo with an info card. Null on every other page. */
    static final class Home {
        List<Row> categories=new ArrayList<Row>(),luts=new ArrayList<Row>();
        int category,selected,action;boolean categoryFocus,actionsFocus;
        String pill="",status="",hint="",counter="",empty="",emptyDetail="";
        /** Names the LUT list (the group): the rows glide only inside one list. */
        String group="";
        Row info;
        /** The highlighted LUT's actions (right column). Filled whenever a
         * LUT is highlighted, so they can fade out after actionsFocus ends. */
        List<Row> actions=new ArrayList<Row>();
    }
    String section=I18n.t("LUT 库"),title=I18n.t("选择你的色彩"),subtitle="",note="",footer="",empty="",emptyDetail=I18n.t("MENU → 导入 LUT");
    List<Row> rows=new ArrayList<Row>();int selected;boolean busy,previewLoading;String previewMessage=I18n.t("效果参考");Tap tap;Home home;HomeTap homeTap;
    /** Reference photo, and the one it is fading in over (never recycled
     * here: both belong to LutPreview's cache). */
    private Bitmap preview,previewFrom;
    private final Paint paint=new Paint(3);private final RectF rect=new RectF();
    private float pixelAspect=1,logicalWidth=640,scale=1;
    private LibraryHome.Layout layout;
    private final HomeMotion motion=new HomeMotion();
    private final Handler frames=new Handler();
    private boolean ticking,probe;
    /** Frame statistics of the animation in flight, and of the last one that settled. */
    private int runFrames,runMaxDraw,runFirstAllocs,runFrameAllocs,doneFrames,doneMs,doneMaxDraw,doneFirstAllocs,doneFrameAllocs;
    private long runStart;
    /** What the last draw showed, to tell a frame with new content (a key press) from an animation frame. */
    private Home drawnHome;private List<Row> drawnRows;private int drawnSelected;
    /** Highest value of UiMotion.spring, and scratch for the box drawn there. */
    private static final int SPRING_PEAK=1072;private final UiMotion.MorphRect focusFar=new UiMotion.MorphRect();
    private final Runnable tick=new Runnable(){public void run(){ticking=false;invalidateMoving();}};
    private final Runnable report=new Runnable(){public void run(){
        android.util.Log.i("LutUI","motion_settled frames="+doneFrames+" ms="+doneMs+" max_draw_ms="+doneMaxDraw
            +(probe?" change_allocs="+doneFirstAllocs+" frame_allocs="+doneFrameAllocs:""));
    }};
    CameraPage(Context context){super(context);setBackgroundColor(BG);setFocusable(true);paint.setTypeface(UiFont.get(context));}
    @Override protected void pixelAspectChanged(float value){pixelAspect=value;invalidate();}

    /** 界面动效 off: every change is drawn at once and no frame is scheduled. */
    void motion(boolean enabled){motion.enabled(enabled);if(!enabled)finishMotion();}
    /** Lands every animation and stops the frame timer (pause, destroy,
     * before capture). The previous reference photo is let go. */
    void finishMotion(){
        frames.removeCallbacks(tick);frames.removeCallbacks(report);ticking=false;
        motion.finish();previewFrom=null;runFrames=0;drawnHome=null;drawnRows=null;invalidate();
    }
    /** A different page is drawn next: +1 enters, -1 returns. */
    void pageTransition(int direction){motion.page(direction,SystemClock.uptimeMillis());}
    /** Any key ends a page entry at once; the key itself is never delayed. */
    void keyPressed(){if(motion.pageActive()){motion.finishPage();invalidate();}}
    /** Test builds: count onDraw allocations per animation (logcat motion_settled). */
    void probeAllocations(){probe=true;Debug.startAllocCounting();}
    /** New reference photo: fades in over the photo on screen, or over the
     * empty frame. The earlier photo is kept only until the fade ends. */
    void showPreview(Bitmap next){
        previewLoading=false;
        if(next!=preview){
            previewFrom=preview;preview=next;motion.preview(SystemClock.uptimeMillis());
            if(!motion.fading())previewFrom=null;
        }
        invalidate();
    }
    /** No photo (loading, failed, closing): nothing is kept. */
    void clearPreview(){preview=null;previewFrom=null;motion.finishFade();invalidate();}

    private static int alpha(int color,int alpha){return UiDraw.alpha(color,alpha);}
    private void text(Canvas c,String text,float x,float y,float size,int color){paint.setTextAlign(Paint.Align.LEFT);paint.setColor(color);paint.setTextSize(size);c.drawText(text,x,y,paint);}
    private void right(Canvas c,String text,float x,float y,float size,int color){paint.setTextAlign(Paint.Align.RIGHT);paint.setColor(color);paint.setTextSize(size);c.drawText(text,x,y,paint);}
    private final UiDraw.Fit fits=new UiDraw.Fit();
    /** One line each, shortened once and reused (UiDraw.Fit). */
    private String fit(String s,float width,float size){return fits.fit(paint,s,width,size);}
    /** One text cut to a width, at the size 字体大小 gives it (UiDraw.Fit.size). */
    private void line(Canvas c,String s,float x,float y,float width,float standard,int color){float size=fits.size(paint,s,width,standard);text(c,fit(s,width,size),x,y,size,color);}
    private void lineRight(Canvas c,String s,float x,float y,float width,float standard,int color){float size=fits.size(paint,s,width,standard);right(c,fit(s,width,size),x,y,size,color);}
    private static float at(float standard,float big){return UiText.pick(standard,big);}
    private void round(Canvas c,float x,float y,float r,float b,int color){paint.setStyle(Paint.Style.FILL);paint.setColor(color);rect.set(x,y,r,b);c.drawRoundRect(rect,10,10,paint);}
    private void stroke(Canvas c,float x,float y,float r,float b,float radius,int color){paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1);paint.setColor(color);rect.set(x+.5f,y+.5f,r-.5f,b-.5f);c.drawRoundRect(rect,radius,radius,paint);paint.setStyle(Paint.Style.FILL);}
    private void outline(Canvas c,float x,float y,float r,float b,boolean focus){stroke(c,x,y,r,b,10,focus?ACCENT:LINE);}
    private LibraryHome.Layout layout(float width){if(layout==null||layout.width!=width||layout.large!=UiText.large())layout=new LibraryHome.Layout(width);return layout;}
    /** "3 / 12" for the single-column pages, rebuilt only when it changes. */
    private String position="";private int positionAt=-1,positionOf=-1;
    private String position(int at,int of){if(at!=positionAt||of!=positionOf){positionAt=at;positionOf=of;position=(at+1)+" / "+of;}return position;}

    private Runnable firstDraw;
    void onNextDraw(Runnable listener){firstDraw=listener;invalidate();}

    @Override protected void onDraw(Canvas c){super.onDraw(c);
        long now=SystemClock.uptimeMillis();int allocations=probe?Debug.getThreadAllocCount():0;
        scale=getHeight()/480f;if(scale<=0)return;logicalWidth=getWidth()*pixelAspect/scale;
        float w=logicalWidth;Home h=home;LibraryHome.Layout l=null;
        if(h!=null){
            l=layout(w);
            int firstGroup=UiList.pageStart(h.category,h.categories.size(),l.categoryRows),first=LibraryHome.listStart(h.selected,h.luts.size());
            motion.home(l,h.categoryFocus?HomeMotion.CATEGORIES:h.actionsFocus?HomeMotion.ACTIONS:HomeMotion.LIST,h.category-firstGroup,h.selected-first,first,h.luts.size(),h.group,h.action,now);
        }else{int first=UiList.pageStart(selected,rows.size(),4);motion.rows(w,UiList.clamp(selected,rows.size())-first,first,rows.size(),now);}
        boolean moving=motion.advance(now);
        if(previewFrom!=null&&(!motion.fading()||previewFrom.isRecycled()))previewFrom=null;
        c.save();c.scale(scale/pixelAspect,scale);
        float shift=motion.pageShift();int veil=motion.pageVeil();
        if(shift!=0)c.translate(shift,0);
        if(h!=null)drawHome(c,h,l);else drawRows(c,w);
        if(veil>0){paint.setStyle(Paint.Style.FILL);paint.setColor(alpha(BG,veil));c.drawRect(-HomeMotion.PAGE_SHIFT,0,w+HomeMotion.PAGE_SHIFT,480,paint);}
        c.restore();
        // Frame clock: one delayed tick per drawn frame, only while moving.
        int cost=(int)(SystemClock.uptimeMillis()-now),allocated=probe?Debug.getThreadAllocCount()-allocations:0;
        if(moving||runFrames>0){
            // Allocations: frames that draw new content (a key press may cut a string
            // or rebuild the position text once) are counted apart from animation frames.
            boolean changed=h!=drawnHome||rows!=drawnRows||selected!=drawnSelected;
            if(runFrames==0){runStart=now;runMaxDraw=0;runFirstAllocs=allocated;runFrameAllocs=0;}else if(changed)runFirstAllocs+=allocated;else runFrameAllocs+=allocated;
            runFrames++;if(cost>runMaxDraw)runMaxDraw=cost;
            if(moving){if(!ticking){ticking=true;frames.postDelayed(tick,cost>=16?4:20-cost);}}
            else{doneFrames=runFrames;doneMs=(int)(now-runStart);doneMaxDraw=runMaxDraw;doneFirstAllocs=runFirstAllocs;doneFrameAllocs=runFrameAllocs;runFrames=0;frames.post(report);}
        }
        drawnHome=h;drawnRows=rows;drawnSelected=selected;
        if(firstDraw!=null){frames.post(firstDraw);firstDraw=null;}
    }
    /** Content band between the bars: the highlight is clipped to it and
     * animation frames redraw inside it. */
    private static final float BAND_TOP=LibraryHome.Layout.TOP+2,BAND_BOTTOM=LibraryHome.Layout.BOTTOM-1;
    /** Next frame: redraws only the columns that are moving (the first frame
     * of every change is a full invalidate from the caller). The area is
     * whole columns of the content band, so its edges run through the gaps
     * between columns and never cut an anti-aliased shape. */
    private void invalidateMoving(){
        LibraryHome.Layout l=layout;
        if(home==null||l==null||motion.pageActive()||scale<=0){invalidate();return;}
        float left=Float.MAX_VALUE,right=-Float.MAX_VALUE;
        if(motion.focus.active()){
            // The flight stays between its start, its target and the spring's furthest point past the target.
            UiMotion.MorphRect a=motion.focus.start,b=motion.focus.target,far=focusFar;
            UiMotion.MorphRect.interpolateInto(a,b,SPRING_PEAK,far);
            left=Math.min(a.x,Math.min(b.x,far.x));right=Math.max(a.right(),Math.max(b.right(),far.right()));
        }
        if(motion.scrollActive()){left=Math.min(left,l.listX);right=Math.max(right,l.listRight);}
        if(motion.panelActive()||motion.fading()){left=Math.min(left,l.previewX);right=Math.max(right,l.previewRight);}
        if(left>=right){invalidate();return;}
        float half=LibraryHome.Layout.GAP/2,firstGap=l.leftRight+half,secondGap=l.listRight+half;
        left=left<firstGap?0:left<secondGap?firstGap:secondGap;
        right=right>secondGap?l.width:right>firstGap?secondGap:firstGap;
        float sx=scale/pixelAspect;
        invalidate((int)Math.floor(left*sx),(int)Math.floor(BAND_TOP*scale),(int)Math.ceil(right*sx),(int)Math.ceil(BAND_BOTTOM*scale));
    }
    /** The focus highlight where the animation has it now (UiDraw.focus:
     * fill, a bright top edge, amber outline and, on LUT list, actions and
     * menus, the amber bar). */
    private void drawFocus(Canvas c){
        if(!motion.focusVisible())return;
        UiMotion.MorphRect f=motion.focus.current;
        UiDraw.focus(c,paint,rect,f.x,f.y,f.width,f.height,f.radius,f.opacity,255);
    }
    /** Single-column pages: settings, import, help, notices. */
    private void drawRows(Canvas c,float w){
        line(c,"LUT CAMERA",28,34,w/2-28,15,ACCENT);lineRight(c,section,w-28,34,w/2-40,15,MUTED);
        paint.setColor(LINE);c.drawRect(28,52,w-28,53,paint);
        line(c,title,28,at(94,88),w-56,29,TEXT);line(c,subtitle,28,at(123,116),w-56,16,MUTED);
        float rowsTop=HomeMotion.rowsTop(),pitch=HomeMotion.rowsPitch(),height=HomeMotion.rowsHeight();
        int first=UiList.pageStart(selected,rows.size(),4),last=Math.min(rows.size(),first+4);
        for(int i=first;i<last;i++){float y=rowsTop+(i-first)*pitch;round(c,28,y,w-28,y+height,PANEL);outline(c,28,y,w-28,y+height,false);}
        if(!rows.isEmpty())drawFocus(c);
        for(int i=first;i<last;i++)row(c,rows.get(i),i==selected,28,rowsTop+(i-first)*pitch,w-28,w-190);
        if(rows.isEmpty()){round(c,28,157,w-28,335,PANEL);outline(c,28,157,w-28,335,false);line(c,empty,50,222,w-104,23,TEXT);line(c,busy?I18n.t("请稍候，正在处理…"):emptyDetail,50,265,w-104,17,MUTED);}
        if(note.length()>0)line(c,note,28,at(422,424),w-at(118,132),15,MUTED);
        if(rows.size()>4)lineRight(c,position(selected,rows.size()),w-28,at(422,424),at(118,90),15,ACCENT);
        paint.setColor(LINE);c.drawRect(28,437,w-28,438,paint);
        line(c,footer,28,at(465,466),w-56,17,TEXT);
    }
    private void row(Canvas c,Row row,boolean focus,float x,float y,float right,float textWidth){
        if(UiText.large()){
            // The value sits beside the title and the detail gets the whole row.
            float badge=0,base=row.detail.length()==0?y+40:y+28;
            if(row.badge.length()>0){
                float size=fits.size(paint,row.badge,170,15);String value=fit(row.badge,170,size);
                right(c,value,right-16,base,size,focus?ACCENT:MUTED);badge=paint.measureText(value)+14;
            }
            line(c,row.title,x+17,base,right-x-33-badge,20,TEXT);
            line(c,row.detail,x+17,y+52,right-x-33,13,focus?0xffc2c8c7:MUTED);
            return;
        }
        float available=Math.min(textWidth,right-x-150);
        text(c,fit(row.title,available,20),x+17,y+25,20,TEXT);
        text(c,fit(row.detail,available,13),x+17,y+45,13,focus?0xffc2c8c7:MUTED);
        if(row.badge.length()>0)right(c,fit(row.badge,92,15),right-16,y+33,15,focus?ACCENT:MUTED);
    }
    static final int CATEGORY_FILL=0xff2d261b,CATEGORY_CURRENT=0xff1c2429,DIM_OUTLINE=0xff56605f;
    /** Right column, on the 0–1024 panel scale: the info card has faded out
     * by CARD_GONE, the LUT actions fade in from ACTIONS_FROM. */
    private static final int CARD_GONE=384,ACTIONS_FROM=256;
    private void drawHome(Canvas c,Home h,LibraryHome.Layout l){
        float w=l.width,top=LibraryHome.Layout.CONTENT_TOP;
        // Top bar (40 px): name, save mode pill, focus / total on the right.
        float name=UiText.size(15),tag=UiText.size(12);
        text(c,"LUT CAMERA",LibraryHome.Layout.SIDE,26,name,ACCENT);
        paint.setTextSize(name);float pillX=LibraryHome.Layout.SIDE+paint.measureText("LUT CAMERA")+12;
        if(h.pill.length()>0){paint.setTextSize(tag);float pw=paint.measureText(h.pill)+16;
            stroke(c,pillX,at(10,7),pillX+pw,at(30,33),9,LINE);
            text(c,h.pill,pillX+8,at(24,26),tag,TEXT);pillX+=pw;}
        lineRight(c,h.status,w-LibraryHome.Layout.SIDE,at(25,26),w-LibraryHome.Layout.SIDE-pillX-16,13,MUTED);
        paint.setColor(LINE);c.drawRect(0,LibraryHome.Layout.TOP,w,LibraryHome.Layout.TOP+1,paint);
        int firstGroup=UiList.pageStart(h.category,h.categories.size(),l.categoryRows),lastGroup=Math.min(h.categories.size(),firstGroup+l.categoryRows);
        int first=LibraryHome.listStart(h.selected,h.luts.size()),last=Math.min(h.luts.size(),first+l.listRows);
        boolean listFocus=!h.categoryFocus&&!h.actionsFocus;
        // Right column state: 0 = photo above the info card, 1024 = LUT actions open.
        // The info card is gone before the action rows appear (and back), so
        // their texts never sit on top of each other.
        int open=h.luts.isEmpty()?0:motion.panel(),cardAlpha=open>=CARD_GONE?0:255*(CARD_GONE-open)/CARD_GONE,actionAlpha=open<=ACTIONS_FROM?0:255*(open-ACTIONS_FROM)/(UiMotion.PROGRESS_MAX-ACTIONS_FROM);
        float slide=HomeMotion.ACTION_SLIDE*(UiMotion.PROGRESS_MAX-open)/UiMotion.PROGRESS_MAX,photoBottom=UiMotion.interpolate(l.previewBottom,l.compactBottom,open);
        float offset=motion.scroll();int extra=offset==0?0:(int)Math.ceil(Math.abs(offset)/(l.rowHeight+l.rowGap));
        int from=Math.max(0,first-extra),to=Math.min(h.luts.size(),last+extra);

        // Under the highlight: the current category's tint, the LUT rows, the
        // info card and the action rows.
        if(!h.categoryFocus&&h.category>=firstGroup&&h.category<lastGroup){float y=l.categoryTop(h.category-firstGroup);round(c,l.leftX,y,l.leftRight,y+l.categoryHeight,CATEGORY_CURRENT);}
        if(h.luts.isEmpty()){
            round(c,l.listX,top,l.listRight,l.cardBottom,PANEL);outline(c,l.listX,top,l.listRight,l.cardBottom,false);
            float mid=(top+l.cardBottom)/2;
            line(c,h.empty,l.listX+14,mid-6,l.listRight-l.listX-28,20,TEXT);
            line(c,busy?I18n.t("请稍候，正在处理…"):h.emptyDetail,l.listX+14,mid+at(20,24),l.listRight-l.listX-28,13,MUTED);
        }else{
            // A gliding window is clipped to the list column.
            c.save();c.clipRect(l.listX,top,l.listRight,l.cardBottom);
            for(int i=from;i<to;i++){float y=l.rowTop(i-first)+offset;if(y<l.cardBottom&&y+l.rowHeight>top)round(c,l.listX,y,l.listRight,y+l.rowHeight,PANEL);}
            c.restore();
        }
        if(cardAlpha>0){round(c,l.previewX,l.cardTop,l.previewRight,l.cardBottom,alpha(PANEL,cardAlpha));stroke(c,l.previewX,l.cardTop,l.previewRight,l.cardBottom,10,alpha(LINE,cardAlpha));}
        // Title and action rows show only below the photo as it retracts.
        float actionsClip=photoBottom+LibraryHome.Layout.GAP;
        if(actionAlpha>0){
            c.save();c.clipRect(l.previewX,actionsClip,l.previewRight,BAND_BOTTOM);
            for(int i=0;i<h.actions.size()&&i<LibraryHome.Layout.ACTION_ROWS;i++){
                float y=l.actionTop(i)+slide,b=y+l.actionHeight;
                round(c,l.previewX,y,l.previewRight,b,alpha(PANEL,actionAlpha));stroke(c,l.previewX,y,l.previewRight,b,10,alpha(LINE,actionAlpha));
            }
            c.restore();
        }
        // A long flight overshoots by up to 16 px: never onto the top or bottom bar.
        c.save();c.clipRect(0,BAND_TOP,w,BAND_BOTTOM);drawFocus(c);c.restore();

        // Left column: categories with counts.
        for(int i=firstGroup;i<lastGroup;i++){
            Row row=h.categories.get(i);float y=l.categoryTop(i-firstGroup);boolean active=i==h.category;
            int color=active?(h.categoryFocus?ACCENT:TEXT):MUTED;
            float count=UiText.size(13);
            paint.setTextSize(count);float countWidth=paint.measureText(row.badge)+6;
            line(c,row.title,l.leftX+12,y+at(28,37),l.leftRight-l.leftX-24-countWidth,16,color);
            right(c,row.badge,l.leftRight-10,y+at(28,37),count,active?color:MUTED);
        }
        // Middle column: a six-row window on the LUT list.
        if(!h.luts.isEmpty()){
            c.save();c.clipRect(l.listX,top,l.listRight,l.cardBottom);
            for(int i=from;i<to;i++){float y=l.rowTop(i-first)+offset;if(y<l.cardBottom&&y+l.rowHeight>top)lutRow(c,h.luts.get(i),i==h.selected,listFocus,l.listX,y,l.listRight,l.rowHeight);}
            c.restore();
        }
        // Right column: un-cropped reference photo above the info card, or,
        // with the LUT's actions open, a compact photo above title and actions.
        float padding=6;
        round(c,l.previewX,top,l.previewRight,photoBottom,PANEL);outline(c,l.previewX,top,l.previewRight,photoBottom,false);
        float iw=l.previewRight-l.previewX-2*padding,ih=photoBottom-top-2*padding,ix=l.previewX+padding,iy=top+padding;
        if(preview!=null&&iw>0&&ih>0){
            paint.setColor(0xff0a0d0f);c.drawRect(ix,iy,ix+iw,iy+ih,paint);
            int fade=motion.fade();
            if(previewFrom!=null&&fade<255)photo(c,previewFrom,ix,iy,iw,ih,255);
            photo(c,preview,ix,iy,iw,ih,fade);
        }else if(!h.luts.isEmpty()){line(c,previewLoading?I18n.t("正在生成效果参考"):previewMessage,ix+8,iy+ih/2,iw-12,14,MUTED);}
        float cw=l.previewRight-l.previewX-24;
        if(h.info!=null&&cardAlpha>0){
            line(c,h.info.title,l.previewX+12,l.cardTop+at(27,29),cw,17,alpha(TEXT,cardAlpha));
            line(c,h.info.detail,l.previewX+12,l.cardTop+at(48,55),cw,12,alpha(MUTED,cardAlpha));
            line(c,h.info.badge,l.previewX+12,l.cardTop+at(66,79),cw,12,alpha(MUTED,cardAlpha));}
        if(actionAlpha>0){c.save();c.clipRect(l.previewX,actionsClip,l.previewRight,BAND_BOTTOM);drawActions(c,h,l,cw,slide,actionAlpha);c.restore();}
        // Bottom bar (38 px): hints and position.
        paint.setColor(LINE);c.drawRect(0,LibraryHome.Layout.BOTTOM,w,LibraryHome.Layout.BOTTOM+1,paint);
        float counter=UiText.size(14);
        paint.setTextSize(counter);float counterWidth=h.counter.length()==0?0:paint.measureText(h.counter)+16;
        line(c,h.hint,LibraryHome.Layout.SIDE,467,w-2*LibraryHome.Layout.SIDE-counterWidth,15,TEXT);
        if(h.counter.length()>0)right(c,h.counter,w-LibraryHome.Layout.SIDE,467,counter,ACCENT);
    }
    /** Fits a reference photo into the frame, whole and unstretched. */
    private void photo(Canvas c,Bitmap bitmap,float ix,float iy,float iw,float ih,int alpha){
        if(alpha<=0||bitmap.isRecycled())return;
        float factor=Math.min(iw/bitmap.getWidth(),ih/bitmap.getHeight()),dw=bitmap.getWidth()*factor,dh=bitmap.getHeight()*factor;
        rect.set(ix+(iw-dw)/2,iy+(ih-dh)/2,ix+(iw+dw)/2,iy+(ih+dh)/2);
        paint.setColor(0xff000000);paint.setAlpha(alpha);c.drawBitmap(bitmap,null,rect,paint);paint.setAlpha(255);
    }
    /** LUT actions: title of the LUT being changed, then up to three rows
     * (their boxes are drawn under the focus highlight in drawHome). */
    private void drawActions(Canvas c,Home h,LibraryHome.Layout l,float cw,float slide,int alpha){
        float tt=l.actionTitleTop+slide;
        if(h.info!=null){
            line(c,h.info.title,l.previewX+12,tt+at(19,23),cw,17,alpha(TEXT,alpha));
            line(c,h.info.detail,l.previewX+12,tt+at(38,47),cw,12,alpha(MUTED,alpha));
        }
        for(int i=0;i<h.actions.size()&&i<LibraryHome.Layout.ACTION_ROWS;i++){
            Row row=h.actions.get(i);float y=l.actionTop(i)+slide;boolean focus=h.actionsFocus&&i==h.action;
            line(c,row.title,l.previewX+14,y+at(20,25),cw,16,alpha(focus?ACCENT:TEXT,alpha));
            line(c,row.detail,l.previewX+14,y+at(36,47),cw,11,alpha(focus?0xffc2c8c7:MUTED,alpha));
        }
    }
    /** One LUT row's text (its box is drawn under the focus highlight). */
    private void lutRow(Canvas c,Row row,boolean selected,boolean listFocus,float x,float y,float right,float height){
        float b=y+height;
        if(selected&&!listFocus)stroke(c,x,y,right,b,10,DIM_OUTLINE);
        boolean bright=listFocus||selected;
        float badge=UiText.size(13);
        paint.setTextSize(badge);float badgeWidth=row.badge.length()==0?0:paint.measureText(row.badge)+10;
        // 大: 当前 stands in the second line, so the name keeps the whole row.
        float available=right-x-28-badgeWidth;
        line(c,row.title,x+14,y+at(26,32),UiText.large()?right-x-28:available,18,bright?TEXT:MUTED);
        line(c,row.detail,x+14,y+at(46,58),available,12,selected&&listFocus?0xffc2c8c7:MUTED);
        if(badgeWidth>0)right(c,row.badge,right-12,y+at(34,58),badge,listFocus?ACCENT:MUTED);
    }
    @Override public boolean onTouchEvent(MotionEvent event){if(event.getAction()!=MotionEvent.ACTION_UP)return true;
        if(home!=null){if(busy||homeTap==null||scale<=0)return true;
            LibraryHome.Layout l=layout(logicalWidth);float x=event.getX()*pixelAspect/scale,y=event.getY()/scale;
            int group=l.categoryRowAt(x,y),lut=l.listRowAt(x,y);
            if(home.actionsFocus&&l.actionRowAt(x,y)>=0){int row=l.actionRowAt(x,y);if(row<home.actions.size())homeTap.action(row);}
            else if(!home.actionsFocus&&!home.categoryFocus&&l.inPreviewColumn(x,y))homeTap.preview();
            else if(group>=0){int row=UiList.pageStart(home.category,home.categories.size(),l.categoryRows)+group;if(row<home.categories.size())homeTap.category(row);}
            else if(lut>=0){int row=LibraryHome.listStart(home.selected,home.luts.size())+lut;if(row<home.luts.size())homeTap.lut(row);}
            return true;}
        float y=event.getY()/scale;int index=UiList.pageStart(selected,rows.size(),4)+(int)((y-HomeMotion.rowsTop())/HomeMotion.rowsPitch());
        if(y>=HomeMotion.rowsTop()&&y<HomeMotion.rowsTop()+4*HomeMotion.rowsPitch()&&index>=0&&index<rows.size()&&tap!=null&&!busy)tap.select(index);return true;}
}

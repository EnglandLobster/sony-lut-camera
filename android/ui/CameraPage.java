package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import java.util.*;

/** Physical-key UI with separate LCD/EVF geometry. The home screen (Home)
 * has three columns: categories, LUTs and the live LUT reference photo. */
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
        Row info;
        /** The highlighted LUT's actions (right column, actionsFocus). */
        List<Row> actions=new ArrayList<Row>();
    }
    String section="LUT 库",title="选择你的色彩",subtitle="",note="",footer="",empty="",emptyDetail="MENU → 导入 LUT";
    List<Row> rows=new ArrayList<Row>();int selected;boolean busy,previewLoading;Bitmap preview;String previewMessage="效果参考";Tap tap;Home home;HomeTap homeTap;
    private final Paint paint=new Paint(3);private float pixelAspect=1,logicalWidth=640,scale=1;
    CameraPage(Context context){super(context);setBackgroundColor(BG);setFocusable(true);paint.setTypeface(UiFont.get(context));}
    @Override protected void pixelAspectChanged(float value){pixelAspect=value;invalidate();}
    private void text(Canvas c,String text,float x,float y,float size,int color){paint.setTextAlign(Paint.Align.LEFT);paint.setColor(color);paint.setTextSize(size);c.drawText(text,x,y,paint);}
    private void right(Canvas c,String text,float x,float y,float size,int color){paint.setTextAlign(Paint.Align.RIGHT);paint.setColor(color);paint.setTextSize(size);c.drawText(text,x,y,paint);}
    /** One line each: a newline would draw as a box glyph (☒) in the camera font. */
    private String fit(String s,float width,float size){s=s.replace('\n',' ');paint.setTextSize(size);if(paint.measureText(s)<=width)return s;int n=paint.breakText(s,true,Math.max(0,width-paint.measureText("…")),null);return s.substring(0,n)+"…";}
    private void round(Canvas c,float x,float y,float r,float b,int color){paint.setStyle(Paint.Style.FILL);paint.setColor(color);c.drawRoundRect(new RectF(x,y,r,b),10,10,paint);}
    private void outline(Canvas c,float x,float y,float r,float b,boolean focus){paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1);paint.setColor(focus?ACCENT:LINE);c.drawRoundRect(new RectF(x+.5f,y+.5f,r-.5f,b-.5f),10,10,paint);paint.setStyle(Paint.Style.FILL);}
    private void badge(Canvas c,String value,float x,float y,boolean focus){if(value.length()==0)return;right(c,fit(value,92,15),x,y,15,focus?ACCENT:MUTED);}
    @Override protected void onDraw(Canvas c){super.onDraw(c);scale=getHeight()/480f;if(scale<=0)return;logicalWidth=getWidth()*pixelAspect/scale;
        c.save();c.scale(scale/pixelAspect,scale);float w=logicalWidth;
        if(home!=null){drawHome(c,home,new LibraryHome.Layout(w));c.restore();return;}
        text(c,"LUT CAMERA",28,34,15,ACCENT);right(c,section,w-28,34,15,MUTED);
        paint.setColor(LINE);c.drawRect(28,52,w-28,53,paint);
        text(c,fit(title,w-56,29),28,94,29,TEXT);text(c,fit(subtitle,w-56,16),28,123,16,MUTED);
        int first=UiList.pageStart(selected,rows.size(),4),last=Math.min(rows.size(),first+4);
        for(int i=first;i<last;i++)row(c,rows.get(i),i,i==selected,28,148+(i-first)*62,w-28,56,w-190);
        if(rows.isEmpty()){round(c,28,157,w-28,335,PANEL);outline(c,28,157,w-28,335,false);text(c,fit(empty,w-104,23),50,222,23,TEXT);text(c,fit(busy?"请稍候，正在处理…":emptyDetail,w-104,17),50,265,17,MUTED);}
        if(note.length()>0)text(c,fit(note,w-118,15),28,422,15,MUTED);
        if(rows.size()>4)right(c,(selected+1)+" / "+rows.size(),w-28,422,15,ACCENT);
        paint.setColor(LINE);c.drawRect(28,437,w-28,438,paint);
        text(c,fit(footer,w-56,17),28,465,17,TEXT);c.restore();
    }
    private void row(Canvas c,Row row,int index,boolean focus,float x,float y,float right,float height,float textWidth){
        round(c,x,y,right,y+height,focus?FOCUS:PANEL);outline(c,x,y,right,y+height,focus);
        if(focus){paint.setColor(ACCENT);c.drawRoundRect(new RectF(x,y+12,x+4,y+height-12),2,2,paint);}
        float available=Math.min(textWidth,right-x-150);
        text(c,fit(row.title,available,20),x+17,y+25,20,TEXT);
        text(c,fit(row.detail,available,13),x+17,y+45,13,focus?0xffc2c8c7:MUTED);
        badge(c,row.badge,right-16,y+33,focus);
    }
    static final int CATEGORY_FILL=0xff2d261b,CATEGORY_CURRENT=0xff1c2429,DIM_OUTLINE=0xff56605f;
    private void drawHome(Canvas c,Home h,LibraryHome.Layout l){
        float w=l.width;
        // Top bar (40 px): name, save mode pill, focus / total on the right.
        text(c,"LUT CAMERA",LibraryHome.Layout.SIDE,26,15,ACCENT);
        paint.setTextSize(15);float pillX=LibraryHome.Layout.SIDE+paint.measureText("LUT CAMERA")+12;
        if(h.pill.length()>0){paint.setTextSize(12);float pw=paint.measureText(h.pill)+16;
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1);paint.setColor(LINE);c.drawRoundRect(new RectF(pillX+.5f,10.5f,pillX+pw-.5f,29.5f),9,9,paint);paint.setStyle(Paint.Style.FILL);
            text(c,h.pill,pillX+8,24,12,TEXT);pillX+=pw;}
        right(c,fit(h.status,w-LibraryHome.Layout.SIDE-pillX-16,13),w-LibraryHome.Layout.SIDE,25,13,MUTED);
        paint.setColor(LINE);c.drawRect(0,LibraryHome.Layout.TOP,w,LibraryHome.Layout.TOP+1,paint);
        // Left column: categories with counts.
        int firstGroup=UiList.pageStart(h.category,h.categories.size(),LibraryHome.CATEGORY_ROWS),lastGroup=Math.min(h.categories.size(),firstGroup+LibraryHome.CATEGORY_ROWS);
        for(int i=firstGroup;i<lastGroup;i++){
            Row row=h.categories.get(i);float y=l.categoryTop(i-firstGroup),b=y+LibraryHome.Layout.CATEGORY_HEIGHT;boolean active=i==h.category;
            if(active){round(c,l.leftX,y,l.leftRight,b,h.categoryFocus?CATEGORY_FILL:CATEGORY_CURRENT);if(h.categoryFocus)outline(c,l.leftX,y,l.leftRight,b,true);}
            int color=active?(h.categoryFocus?ACCENT:TEXT):MUTED;
            paint.setTextSize(13);float countWidth=paint.measureText(row.badge)+6;
            text(c,fit(row.title,l.leftRight-l.leftX-24-countWidth,16),l.leftX+12,y+28,16,color);
            right(c,row.badge,l.leftRight-10,y+28,13,active?color:MUTED);
        }
        // Middle column: a six-row window on the LUT list.
        if(h.luts.isEmpty()){
            round(c,l.listX,LibraryHome.Layout.CONTENT_TOP,l.listRight,l.cardBottom,PANEL);outline(c,l.listX,LibraryHome.Layout.CONTENT_TOP,l.listRight,l.cardBottom,false);
            float mid=(LibraryHome.Layout.CONTENT_TOP+l.cardBottom)/2;
            text(c,fit(h.empty,l.listRight-l.listX-28,20),l.listX+14,mid-6,20,TEXT);
            text(c,fit(busy?"请稍候，正在处理…":h.emptyDetail,l.listRight-l.listX-28,13),l.listX+14,mid+20,13,MUTED);
        }
        int first=LibraryHome.listStart(h.selected,h.luts.size()),last=Math.min(h.luts.size(),first+LibraryHome.LIST_ROWS);
        boolean listFocus=!h.categoryFocus&&!h.actionsFocus;
        for(int i=first;i<last;i++)lutRow(c,h.luts.get(i),i==h.selected,listFocus,l.listX,l.rowTop(i-first),l.listRight);
        // Right column: un-cropped reference photo above the info card, or,
        // with the LUT's actions open, a compact photo above title and actions.
        float top=LibraryHome.Layout.CONTENT_TOP,padding=6,photoBottom=h.actionsFocus?l.compactBottom:l.previewBottom;
        round(c,l.previewX,top,l.previewRight,photoBottom,PANEL);outline(c,l.previewX,top,l.previewRight,photoBottom,false);
        float iw=l.previewRight-l.previewX-2*padding,ih=photoBottom-top-2*padding,ix=l.previewX+padding,iy=top+padding;
        if(preview!=null&&iw>0&&ih>0){
            float factor=Math.min(iw/preview.getWidth(),ih/preview.getHeight()),dw=preview.getWidth()*factor,dh=preview.getHeight()*factor;
            paint.setColor(0xff0a0d0f);c.drawRect(ix,iy,ix+iw,iy+ih,paint);
            c.drawBitmap(preview,null,new RectF(ix+(iw-dw)/2,iy+(ih-dh)/2,ix+(iw+dw)/2,iy+(ih+dh)/2),paint);
        }else if(!h.luts.isEmpty()){text(c,fit(previewLoading?"正在生成效果参考":previewMessage,iw-12,14),ix+8,iy+ih/2,14,MUTED);}
        if(h.actionsFocus)drawActions(c,h,l);
        else{round(c,l.previewX,l.cardTop,l.previewRight,l.cardBottom,PANEL);outline(c,l.previewX,l.cardTop,l.previewRight,l.cardBottom,false);}
        if(h.info!=null&&!h.actionsFocus){float cw=l.previewRight-l.previewX-24;
            text(c,fit(h.info.title,cw,17),l.previewX+12,l.cardTop+27,17,TEXT);
            text(c,fit(h.info.detail,cw,12),l.previewX+12,l.cardTop+48,12,MUTED);
            text(c,fit(h.info.badge,cw,12),l.previewX+12,l.cardTop+66,12,MUTED);}
        // Bottom bar (38 px): hints and position.
        paint.setColor(LINE);c.drawRect(0,LibraryHome.Layout.BOTTOM,w,LibraryHome.Layout.BOTTOM+1,paint);
        paint.setTextSize(14);float counterWidth=h.counter.length()==0?0:paint.measureText(h.counter)+16;
        text(c,fit(h.hint,w-2*LibraryHome.Layout.SIDE-counterWidth,15),LibraryHome.Layout.SIDE,467,15,TEXT);
        if(h.counter.length()>0)right(c,h.counter,w-LibraryHome.Layout.SIDE,467,14,ACCENT);
    }
    /** LUT actions: title of the LUT being changed, then up to three rows. */
    private void drawActions(Canvas c,Home h,LibraryHome.Layout l){
        float cw=l.previewRight-l.previewX-24,tt=l.actionTitleTop;
        if(h.info!=null){
            text(c,fit(h.info.title,cw,17),l.previewX+12,tt+19,17,TEXT);
            text(c,fit(h.info.detail,cw,12),l.previewX+12,tt+38,12,MUTED);
        }
        for(int i=0;i<h.actions.size()&&i<LibraryHome.Layout.ACTION_ROWS;i++){
            Row row=h.actions.get(i);float y=l.actionTop(i),b=y+LibraryHome.Layout.ACTION_HEIGHT;boolean focus=i==h.action;
            round(c,l.previewX,y,l.previewRight,b,focus?FOCUS:PANEL);outline(c,l.previewX,y,l.previewRight,b,focus);
            if(focus){paint.setColor(ACCENT);c.drawRoundRect(new RectF(l.previewX,y+10,l.previewX+4,b-10),2,2,paint);}
            text(c,fit(row.title,cw,16),l.previewX+14,y+20,16,focus?ACCENT:TEXT);
            text(c,fit(row.detail,cw,11),l.previewX+14,y+36,11,focus?0xffc2c8c7:MUTED);
        }
    }
    private void lutRow(Canvas c,Row row,boolean selected,boolean listFocus,float x,float y,float right){
        float b=y+LibraryHome.Layout.ROW_HEIGHT;
        if(selected&&listFocus){round(c,x,y,right,b,FOCUS);outline(c,x,y,right,b,true);paint.setColor(ACCENT);c.drawRoundRect(new RectF(x,y+12,x+4,b-12),2,2,paint);}
        else{round(c,x,y,right,b,PANEL);
            if(selected){paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1);paint.setColor(DIM_OUTLINE);c.drawRoundRect(new RectF(x+.5f,y+.5f,right-.5f,b-.5f),10,10,paint);paint.setStyle(Paint.Style.FILL);}}
        boolean bright=listFocus||selected;
        paint.setTextSize(13);float badgeWidth=row.badge.length()==0?0:paint.measureText(row.badge)+10;
        float available=right-x-28-badgeWidth;
        text(c,fit(row.title,available,18),x+14,y+26,18,bright?TEXT:MUTED);
        text(c,fit(row.detail,available,12),x+14,y+46,12,selected&&listFocus?0xffc2c8c7:MUTED);
        if(badgeWidth>0)right(c,row.badge,right-12,y+34,13,listFocus?ACCENT:MUTED);
    }
    @Override public boolean onTouchEvent(MotionEvent event){if(event.getAction()!=MotionEvent.ACTION_UP)return true;
        if(home!=null){if(busy||homeTap==null||scale<=0)return true;
            LibraryHome.Layout l=new LibraryHome.Layout(logicalWidth);float x=event.getX()*pixelAspect/scale,y=event.getY()/scale;
            int group=l.categoryRowAt(x,y),lut=l.listRowAt(x,y);
            if(home.actionsFocus&&l.actionRowAt(x,y)>=0){int row=l.actionRowAt(x,y);if(row<home.actions.size())homeTap.action(row);}
            else if(!home.actionsFocus&&!home.categoryFocus&&l.inPreviewColumn(x,y))homeTap.preview();
            else if(group>=0){int row=UiList.pageStart(home.category,home.categories.size(),LibraryHome.CATEGORY_ROWS)+group;if(row<home.categories.size())homeTap.category(row);}
            else if(lut>=0){int row=LibraryHome.listStart(home.selected,home.luts.size())+lut;if(row<home.luts.size())homeTap.lut(row);}
            return true;}
        float y=event.getY()/scale;int index=UiList.pageStart(selected,rows.size(),4)+(int)((y-148)/62);
        if(y>=148&&y<398&&index>=0&&index<rows.size()&&tap!=null&&!busy)tap.select(index);return true;}
}

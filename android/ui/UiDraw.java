package io.github.englandlobster.lutcamera;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

/** Drawing shared by the LUT library (CameraPage) and the capture overlays
 * (PhotoHud), so a highlight looks the same on every screen. Nothing here
 * allocates while drawing: callers pass their Paint and scratch RectF. */
final class UiDraw {
    static final int FOCUS=0xff282a28,WARM_FOCUS=0xff2d261b,ACCENT=0xffeac28c;
    /** One-pixel bright edge inside the top of the focus highlight. */
    static final int SPECULAR=0x34ffffff;
    private UiDraw(){}

    static int alpha(int color,int alpha){return alpha>=255?color:(color&0x00ffffff)|((color>>>24)*Math.max(0,alpha)/255)<<24;}

    /** The focus highlight: rounded fill, a bright top edge, amber outline
     * and, with accent above 0, the amber bar on the left. accent is 0–255:
     * 255 = neutral fill with the bar (lists, menus), 0 = warm fill without
     * it (category sidebar). opacity fades the whole highlight (0–255). */
    static void focus(Canvas c,Paint paint,RectF rect,float x,float y,float width,float height,float radius,int accent,int opacity){
        float r=x+width,b=y+height;
        if(width<2*radius||height<2*radius||opacity<=0)return;
        paint.setStyle(Paint.Style.FILL);paint.setColor(alpha(UiMotion.color(WARM_FOCUS,FOCUS,accent*UiMotion.PROGRESS_MAX/255),opacity));
        rect.set(x,y,r,b);c.drawRoundRect(rect,radius,radius,paint);
        paint.setColor(alpha(SPECULAR,opacity));c.drawRect(x+radius,y+1,r-radius,y+2,paint);
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1);paint.setColor(alpha(ACCENT,opacity));
        rect.set(x+.5f,y+.5f,r-.5f,b-.5f);c.drawRoundRect(rect,radius,radius,paint);paint.setStyle(Paint.Style.FILL);
        if(accent>0){
            float inset=Math.min(12,10+(height-44)/6); // 10 on a 44 px row, 12 on 56 px and taller
            paint.setColor(alpha(alpha(ACCENT,accent),opacity));rect.set(x,y+inset,x+4,b-inset);c.drawRoundRect(rect,2,2,paint);
        }
    }

    /** Text shortened to a width, remembered by source, width and size: a
     * cut costs allocations, so it is made once and reused while the text
     * stays on screen. */
    static final class Fit {
        private static final int SLOTS=32;
        private final String[] source=new String[SLOTS],result=new String[SLOTS];
        private final float[] widths=new float[SLOTS],sizes=new float[SLOTS];private int next;
        /** The size to draw this text at (字体大小, UiText): the large one when it
         * fits, else the largest that does, down to a little under the standard
         * one where 大 makes a column narrower. So nothing is cut in 大 that
         * 标准 shows whole. */
        float size(Paint paint,String s,float width,float standard){
            float size=UiText.size(standard);
            if(size==standard)return standard;
            paint.setTextSize(size);float wide=paint.measureText(s);
            if(wide<=width)return size;
            size=Math.min(size-.5f,(float)Math.ceil(2*size*width/wide)/2);
            for(float least=standard-2;size>=least;size-=.5f){paint.setTextSize(size);if(paint.measureText(s)<=width)return size;}
            return standard;
        }
        /** One line: a newline would draw as a box glyph in the camera font. */
        String fit(Paint paint,String s,float width,float size){
            paint.setTextSize(size);
            if(s.indexOf('\n')<0&&paint.measureText(s)<=width)return s;
            for(int i=0;i<SLOTS;i++){String known=source[i];if(known!=null&&widths[i]==width&&sizes[i]==size&&(known==s||known.equals(s)))return result[i];}
            String line=s.replace('\n',' '),out=line;
            if(paint.measureText(line)>width){int n=paint.breakText(line,true,Math.max(0,width-paint.measureText("…")),null);out=line.substring(0,n)+"…";
                android.util.Log.i("LutUI","text_cut size="+size+" width="+(int)width+" text="+line);}
            source[next]=s;result[next]=out;widths[next]=width;sizes[next]=size;next=(next+1)%SLOTS;
            return out;
        }
    }
}

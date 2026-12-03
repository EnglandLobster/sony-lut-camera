package io.github.englandlobster.lutcamera;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

/** Draws a {@link LumaHistogram} and fills one from a review bitmap. */
final class HistogramGraphics {
    /** Box size in the HUD's 480-high layout: 64 columns of 2 px plus padding. */
    static final float WIDTH=136,HEIGHT=60;
    private static final float PAD=4,EDGE=3;
    static final int BACKGROUND=0x900d1114,BARS=0xd8f2f3ef,GUIDES=0x40f2f3ef,CLIPPED=0xfff0a092;
    /** Samples per review image: 750x500 is read every third pixel. */
    static final int MAX_SAMPLES=48000;
    private HistogramGraphics(){}

    /** Draws into box (left, top, left+WIDTH, top+HEIGHT). No allocation:
     * the caller owns paint and scratch. An invalid histogram draws nothing. */
    static void draw(Canvas c,Paint p,RectF scratch,LumaHistogram h,float left,float top){
        if(h==null||!h.valid())return;
        Paint.Style style=p.getStyle();
        p.setStyle(Paint.Style.FILL);
        scratch.set(left,top,left+WIDTH,top+HEIGHT);
        p.setColor(BACKGROUND);c.drawRoundRect(scratch,5,5,p);
        float x0=left+PAD,bottom=top+HEIGHT-PAD,graph=HEIGHT-2*PAD,column=(WIDTH-2*PAD)/LumaHistogram.COLUMNS;
        // Quarter guides, faint, so mid-tones can be placed.
        p.setColor(GUIDES);
        for(int q=1;q<4;q++){float x=x0+q*(WIDTH-2*PAD)/4;c.drawRect(x,top+PAD,x+1,bottom,p);}
        p.setColor(BARS);
        for(int i=0;i<LumaHistogram.COLUMNS;i++){
            float level=h.level(i);if(level<=0)continue;
            float height=Math.max(1,level*graph);
            c.drawRect(x0+i*column,bottom-height,x0+(i+1)*column,bottom,p);
        }
        // Clipped ends: a warm edge on the clipped side, like Sony's warnings.
        p.setColor(CLIPPED);
        if(h.shadowClipped())c.drawRect(left,top+PAD,left+EDGE,bottom,p);
        if(h.highlightClipped())c.drawRect(left+WIDTH-EDGE,top+PAD,left+WIDTH,bottom,p);
        p.setStyle(style);
    }

    /** Fills h from every step-th pixel of bitmap (see MAX_SAMPLES). One
     * row buffer per call; returns false for a missing or recycled bitmap. */
    static boolean sample(Bitmap bitmap,LumaHistogram h){
        h.beginSamples();
        if(bitmap==null||bitmap.isRecycled())return h.finishSamples();
        int width=bitmap.getWidth(),height=bitmap.getHeight();
        if(width<=0||height<=0)return h.finishSamples();
        int step=LumaHistogram.sampleStep(width,height,MAX_SAMPLES);
        int[] row=new int[width];
        for(int y=step/2;y<height;y+=step){
            bitmap.getPixels(row,0,width,0,y,width,1);
            h.addRow(row,step/2,width,step);
        }
        return h.finishSamples();
    }
}

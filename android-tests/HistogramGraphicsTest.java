package io.github.englandlobster.lutcamera;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Debug;

/** API10 emulator: review-bitmap sampling against a full count, its cost at
 * review and MPF sizes on a 24 MiB heap, and the drawn box. Synthetic images
 * only; no camera. */
public final class HistogramGraphicsTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}

    public static void main(String[] args){
        accuracy();
        timing(750,500);timing(808,540);timing(1616,1080);
        drawing();
        System.out.println("PASS HistogramGraphicsTest: sampled review histogram matches full count, timing/heap above, box drawn with clip edges");
    }

    /** Diagonal gradient with a clipped white corner and a black band. */
    static Bitmap scene(int width,int height){
        Bitmap b=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        int[] row=new int[width];
        for(int y=0;y<height;y++){
            for(int x=0;x<width;x++){
                int v=(x+y)*255/(width+height-2);
                int r=v,g=Math.min(255,v+20),bl=Math.max(0,v-30);
                if(x>width*9/10&&y<height/10){r=g=bl=255;}
                if(y>height*19/20){r=g=bl=0;}
                row[x]=0xff000000|r<<16|g<<8|bl;
            }
            b.setPixels(row,0,width,0,y,width,1);
        }
        return b;
    }

    static void accuracy(){
        Bitmap b=scene(750,500);
        LumaHistogram sampled=new LumaHistogram(),full=new LumaHistogram();
        check(HistogramGraphics.sample(b,sampled),"sampled valid");
        full.beginSamples();int[] row=new int[750];
        for(int y=0;y<500;y++){b.getPixels(row,0,750,0,y,750,1);full.addRow(row,0,750,1);}
        check(full.finishSamples()&&full.total()==375000,"full count");
        check(sampled.total()>=40000&&sampled.total()<=48000,"sample count "+sampled.total());
        float worst=0;
        for(int c=0;c<LumaHistogram.COLUMNS;c++)worst=Math.max(worst,Math.abs(sampled.level(c)-full.level(c)));
        check(worst<0.08f,"sampled columns within 0.08 of the full count: "+worst);
        check(sampled.highlightClipped()==full.highlightClipped()&&sampled.shadowClipped()==full.shadowClipped()
            &&full.highlightClipped()&&full.shadowClipped(),"clip flags agree");
        // Graded vs original: a different image gives a different histogram.
        Bitmap dark=Bitmap.createBitmap(750,500,Bitmap.Config.ARGB_8888);dark.eraseColor(0xff202020);
        LumaHistogram other=new LumaHistogram();check(HistogramGraphics.sample(dark,other),"dark valid");
        check(other.count(16)==other.total()&&!other.highlightClipped()&&!other.shadowClipped(),"flat dark image in one bin");
        dark.recycle();check(!HistogramGraphics.sample(dark,other)&&!other.valid(),"recycled bitmap gives none");
        check(!HistogramGraphics.sample(null,other),"null bitmap");
        b.recycle();
        System.out.println("accuracy worst_column_delta="+worst+" samples="+sampled.total());
    }

    static void timing(int width,int height){
        Bitmap b=scene(width,height);LumaHistogram h=new LumaHistogram();
        HistogramGraphics.sample(b,h); // warm the JIT, as a second review would
        Runtime rt=Runtime.getRuntime();System.gc();
        long heapBefore=rt.totalMemory()-rt.freeMemory();
        int runs=10;long cpu=Debug.threadCpuTimeNanos(),wall=System.nanoTime();
        Debug.resetThreadAllocSize();Debug.startAllocCounting();
        for(int i=0;i<runs;i++)check(HistogramGraphics.sample(b,h),"valid");
        Debug.stopAllocCounting();
        long allocBytes=Debug.getThreadAllocSize();
        double cpuMs=(Debug.threadCpuTimeNanos()-cpu)/1e6/runs,wallMs=(System.nanoTime()-wall)/1e6/runs;
        long heapAfter=rt.totalMemory()-rt.freeMemory();
        System.out.println("timing size="+width+"x"+height+" step="+LumaHistogram.sampleStep(width,height,HistogramGraphics.MAX_SAMPLES)
            +" samples="+h.total()+" cpu_ms="+String.format("%.2f",cpuMs)+" wall_ms="+String.format("%.2f",wallMs)
            +" alloc_bytes_per_call="+(allocBytes/runs)+" heap_delta="+(heapAfter-heapBefore)+" heap_max="+rt.maxMemory());
        check(allocBytes/runs<=width*4+256,"one row buffer per call: "+allocBytes/runs);
        b.recycle();
    }

    static void drawing(){
        Bitmap target=Bitmap.createBitmap(160,80,Bitmap.Config.ARGB_8888);target.eraseColor(0xff000000);
        Canvas c=new Canvas(target);Paint p=new Paint();RectF scratch=new RectF();
        LumaHistogram h=new LumaHistogram();
        // Invalid: nothing drawn.
        HistogramGraphics.draw(c,p,scratch,h,10,10);
        check(target.getPixel(80,40)==0xff000000,"invalid draws nothing");
        short[] y=new short[128];y[0]=2000;y[64]=20000;y[65]=10000;y[127]=767;
        check(h.fromSony(y)&&h.shadowClipped()&&h.highlightClipped(),"fixture clipped both ends");
        HistogramGraphics.draw(c,p,scratch,h,10,10);
        // Column 32 is full height: its pixels are the bar colour over the box.
        float column=(HistogramGraphics.WIDTH-8)/LumaHistogram.COLUMNS;
        int barX=(int)(10+4+32.5f*column),top=(int)(10+4+1),bottom=(int)(10+HistogramGraphics.HEIGHT-4-1);
        check(bright(target.getPixel(barX,top))&&bright(target.getPixel(barX,bottom)),"full bar drawn");
        // Column 10 is empty: box background only (dark, translucent over black).
        int emptyX=(int)(10+4+10.5f*column);
        check(!bright(target.getPixel(emptyX,top+10)),"empty column dark");
        // Clip edges: warm colour on both sides, red channel above blue.
        int left=target.getPixel(11,40),right=target.getPixel((int)(10+HistogramGraphics.WIDTH-2),40);
        check(warm(left)&&warm(right),"clip edges "+Integer.toHexString(left)+" "+Integer.toHexString(right));
        // Outside the box untouched.
        check(target.getPixel(5,5)==0xff000000&&target.getPixel(155,75)==0xff000000,"outside untouched");
        check(p.getStyle()==Paint.Style.FILL,"paint style restored");
        target.recycle();
    }
    static boolean bright(int argb){return ((argb>>8)&0xff)>180;}
    static boolean warm(int argb){int r=(argb>>16)&0xff,b=argb&0xff;return r>200&&r-b>60;}
}

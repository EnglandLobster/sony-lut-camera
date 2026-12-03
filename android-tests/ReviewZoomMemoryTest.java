package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Build;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/** API10 emulator, 24 MiB heap (app_process -Xmx24m, dalvik.vm.heapsize 24m):
 * playback zoom of portrait photos as the capture screen's history does it,
 * with the camera process's other bitmaps held beside it.
 *
 * Synthetic photos only: a stand-in main image plus an MPF preview of
 * 1616x1080 (Sony 3:2) stored landscape with EXIF orientation 6. For each
 * page: navigation copy into the 6 MiB cache with its neighbours, zoom in
 * (cache trimmed to the shown photo, zoom copy decoded by
 * SonyPhotoPreview.loadFull), step to 400 %, pan to every edge, draw, back to
 * 100 %, next page. Checks:
 * - no OutOfMemoryError anywhere, zoom copy is RGB_565 at full preview size
 *   and is drawn turned by the view's matrix (no rotated copy);
 * - heap and external bitmap bytes return to the starting level (no leak);
 * - with the heap nearly full, loadFull declines instead of failing. */
public final class ReviewZoomMemoryTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    static final int PAGES=12,PREVIEW_W=1616,PREVIEW_H=1080;

    public static void main(String[] args){
        // An uncaught error in app_process ends in SIGKILL without a message: report it here.
        try{run(args);}catch(Throwable e){e.printStackTrace(System.out);System.out.println("FAIL_REVIEW_ZOOM_MEMORY "+e);System.out.flush();System.exit(1);}
        System.exit(0);
    }

    /** Heap in use plus API10's external bitmap bytes. */
    static long used(){return Runtime.getRuntime().maxMemory()-SonyPhotoPreview.heapHeadroom();}
    static void settle(){for(int i=0;i<3;i++){System.gc();System.runFinalization();}}

    static void run(String[] args)throws Exception{
        if(Build.VERSION.SDK_INT!=10)throw new IllegalStateException("requires the API10 emulator");
        long max=Runtime.getRuntime().maxMemory();
        check(max<=24L<<20,"runs with the camera's 24 MiB heap, got "+max);
        File dir=new File(args.length>0?args[0]:"/data/local/tmp","review-zoom");dir.mkdirs();
        Looper.prepareMainLooper();
        Class<?> at=Class.forName("android.app.ActivityThread");
        Object thread=at.getMethod("systemMain").invoke(null);
        Context context=(Context)at.getMethod("getSystemContext").invoke(thread);

        // Synthetic portrait photos: quadrants red/green/blue/white as stored.
        List<File> photos=new ArrayList<File>();
        byte[] preview=quadrants();
        for(int i=0;i<PAGES;i++){
            File f=new File(dir,"DSC0"+(1000+i)+".JPG");
            FileOutputStream out=new FileOutputStream(f);
            try{out.write(JpegPreviewTest.photo(true,6,preview,0x010002,true));}finally{out.close();}
            photos.add(f);
        }
        preview=null;

        // The capture process beside the history: the shot's seed copy and the
        // two review buffers (750x500 ARGB_8888), plus Java objects.
        Bitmap seed=Bitmap.createBitmap(750,500,Bitmap.Config.ARGB_8888);
        Bitmap reviewA=Bitmap.createBitmap(750,500,Bitmap.Config.ARGB_8888),reviewB=Bitmap.createBitmap(750,500,Bitmap.Config.ARGB_8888);
        byte[] objects=new byte[2<<20];objects[1]=1;

        SonyReviewView view=new SonyReviewView(context);
        view.assumePixelAspect(1f);
        view.measure(640|(1<<30),480|(1<<30));view.layout(0,0,640,480);
        Bitmap screen=Bitmap.createBitmap(640,480,Bitmap.Config.ARGB_8888);Canvas canvas=new Canvas(screen);
        PreviewCache<Bitmap> cache=new PreviewCache<Bitmap>(6L<<20,new PreviewCache.Disposal<Bitmap>(){public void release(Bitmap b){b.recycle();}});
        settle();
        long baseline=used();
        long lowest=Long.MAX_VALUE;int zoomed=0,steps=0;

        for(int page=0;page<PAGES;page++){
            String key=photos.get(page).getPath();
            // Navigation copy for this page and its neighbours, as prefetch does.
            for(int n=page;n<=Math.min(PAGES-1,page+2);n++){
                String k=photos.get(n).getPath();
                if(cache.contains(k))continue;
                Bitmap nav=navigation(photos.get(n));
                check(cache.put(k,nav,(long)nav.getRowBytes()*nav.getHeight()),"navigation copy fits the cache");
            }
            cache.pin(key);
            Bitmap nav=cache.get(key);view.setImageBitmap(nav);
            // Zoom in: neighbours leave, the zoom copy is decoded.
            cache.retainOnly(key);
            check(view.zoomBy(ReviewZoom.STEP),"first lever step");
            long headroom=SonyPhotoPreview.heapHeadroom();lowest=Math.min(lowest,headroom);
            SonyPhotoPreview.Full full=SonyPhotoPreview.loadFull(photos.get(page));
            check(full!=null,"MPF preview found");
            check(full.bitmap!=null,"zoom copy decoded with "+headroom+" bytes free: "+full.skipped);
            check(full.bitmap.getConfig()==Bitmap.Config.RGB_565,"RGB_565: "+full.bitmap.getConfig());
            check(full.bitmap.getWidth()==PREVIEW_W&&full.bitmap.getHeight()==PREVIEW_H,"stored size, not turned: "+full.bitmap.getWidth()+"x"+full.bitmap.getHeight());
            check(full.orientation==6,"orientation travels with the bitmap");
            if(page==0){
                // At 100 % the turned photo must look like the navigation copy.
                view.resetZoom();view.replaceBitmap(full.bitmap,full.orientation);
                draw(view,screen,canvas);
                orientation(screen,"zoom copy at 100%");
                view.setImageBitmap(nav);draw(view,screen,canvas);
                orientation(screen,"navigation copy");
                view.replaceBitmap(full.bitmap,full.orientation);view.zoomBy(ReviewZoom.STEP);
            }else view.replaceBitmap(full.bitmap,full.orientation);
            check(view.zoomPercent()==ReviewZoom.MIN+ReviewZoom.STEP,"zoom kept across the sharper copy: "+view.zoomPercent());
            while(view.zoomBy(ReviewZoom.STEP)){steps++;if(steps%3==0)draw(view,screen,canvas);}
            check(view.zoomPercent()==ReviewZoom.MAX,"400%");
            // Pan to every edge; arrows disappear at the edge reached.
            for(int i=0;i<40;i++)view.panBy(ReviewZoom.PAN_STEP,0);
            check((view.panEdges()&ReviewZoom.EDGE_LEFT)==0&&(view.panEdges()&ReviewZoom.EDGE_RIGHT)!=0,"left edge reached: "+view.panEdges());
            for(int i=0;i<40;i++)view.panBy(0,-ReviewZoom.PAN_STEP);
            check((view.panEdges()&ReviewZoom.EDGE_BOTTOM)==0,"bottom edge reached: "+view.panEdges());
            draw(view,screen,canvas);
            // Back to 100 % and on to the next page, as the browser does.
            view.resetZoom();view.setImageBitmap(nav);full.bitmap.recycle();zoomed++;
        }
        view.setImageBitmap(null);cache.clear();
        settle();
        long after=used();
        check(after-baseline<(1L<<20),"no leak: "+baseline+" -> "+after);

        // Heap nearly full: loadFull declines; nothing throws.
        List<byte[]> filler=new ArrayList<byte[]>();
        long needed=ReviewZoom.bytes(PREVIEW_W,PREVIEW_H,1,2);
        try{
            while(SonyPhotoPreview.heapHeadroom()>needed+ReviewZoom.HEAP_RESERVE-(256<<10))filler.add(new byte[256<<10]);
        }catch(OutOfMemoryError e){filler.clear();throw new AssertionError("filler ran out before the threshold");}
        SonyPhotoPreview.Full declined=SonyPhotoPreview.loadFull(photos.get(0));
        long left=SonyPhotoPreview.heapHeadroom();
        filler.clear();
        check(declined!=null&&declined.bitmap==null&&declined.skipped!=null&&declined.skipped.startsWith("heap"),"declined with "+left+" free: "+(declined==null?"null":declined.skipped));
        settle();
        seed.recycle();reviewA.recycle();reviewB.recycle();screen.recycle();objects=null;
        for(File f:photos)f.delete();
        System.out.println("PASS_REVIEW_ZOOM_MEMORY pages="+zoomed+" steps="+steps+" max_heap="+max+" lowest_headroom="+lowest
            +" baseline="+baseline+" after="+after+": portrait 1616x1080 RGB_565 zoom copy turned by the matrix, 400% and pan on 24 MiB, no OOM, no leak, declines when full");
    }

    /** As SonyPhotoPreview.load's embedded path: halved ARGB_8888, turned copy. */
    static Bitmap navigation(File f)throws Exception{
        JpegPreview.Found found=JpegPreview.read(f);
        BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=2;
        Bitmap b=BitmapFactory.decodeByteArray(found.jpeg,0,found.jpeg.length,o);
        return ReviewLoader.rotate(b,found.orientation);
    }
    static byte[] quadrants(){
        Bitmap b=Bitmap.createBitmap(PREVIEW_W,PREVIEW_H,Bitmap.Config.RGB_565);Canvas c=new Canvas(b);Paint p=new Paint();
        int[] colors={Color.RED,Color.GREEN,Color.BLUE,Color.WHITE};
        for(int i=0;i<4;i++){p.setColor(colors[i]);float x=(i%2)*PREVIEW_W/2f,y=(i/2)*PREVIEW_H/2f;c.drawRect(x,y,x+PREVIEW_W/2f,y+PREVIEW_H/2f,p);}
        ByteArrayOutputStream out=new ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.JPEG,90,out);b.recycle();
        return out.toByteArray();
    }
    static void draw(SonyReviewView view,Bitmap screen,Canvas canvas){screen.eraseColor(Color.BLACK);view.draw(canvas);}
    /** EXIF 6 turns the stored photo a quarter clockwise: stored bottom-left
     * (blue) shows at the top left, stored top-left (red) at the top right. */
    static void orientation(Bitmap screen,String what){
        // 1080x1616 fitted into 640x480: 320.7 wide, centred at x 320.
        near(screen.getPixel(240,120),Color.BLUE,what+" top left");
        near(screen.getPixel(400,120),Color.RED,what+" top right");
        near(screen.getPixel(240,360),Color.WHITE,what+" bottom left");
        near(screen.getPixel(400,360),Color.GREEN,what+" bottom right");
        near(screen.getPixel(80,240),Color.BLACK,what+" pillar box");
    }
    static void near(int got,int want,String what){
        int d=Math.abs(Color.red(got)-Color.red(want))+Math.abs(Color.green(got)-Color.green(want))+Math.abs(Color.blue(got)-Color.blue(want));
        check(d<60,what+": got #"+Integer.toHexString(got)+" want #"+Integer.toHexString(want));
    }
}

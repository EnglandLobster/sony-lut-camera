package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Environment;
import android.os.SystemClock;
import java.io.*;
import java.lang.reflect.Method;
import java.util.*;

/** Reads the preview a saved photo already carries, for history: the JPEG's
 * own MPF large thumbnail, else Sony's screen-nail (camera closed only), else
 * a subsampled decode of the photo. No camera session, LUT cache, re-encode or
 * mutation of the saved photo. */
final class SonyPhotoPreview {
    /** Navigation copy: long side at most this many pixels. */
    static final int PREVIEW_MAX_SIDE=1024;
    /** Zoom copy: the embedded preview at its own size. Sony's MPF preview
     * is 1616x1080 (3:2) or 1920x1080 (16:9); the decoder only halves, so a
     * cap below 1616 would give back the 808x540 navigation copy. */
    static final int ZOOM_MAX_SIDE=1920;
    /** RGB_565: 1616x1080 is 3.4 MB, 1920x1080 4.1 MB (ARGB_8888 was twice
     * that, plus a rotated copy for portrait photos). */
    static final long ZOOM_MAX_BYTES=1920L*1080*2;
    private final PhotoIndex index;
    private final Method screenNail,imageInfo;
    /** False over an open camera: Sony's screen-nail decode fails there. */
    private final boolean screenNails;
    SonyPhotoPreview(final Context context,boolean screenNails,boolean fileOnly)throws Exception{
        this.screenNails=screenNails&&!fileOnly;
        if(fileOnly){index=null;screenNail=null;imageInfo=null;return;}
        Class<?> media=Class.forName("com.sony.scalar.provider.AvindexStore$Images$Media");
        final Uri external=(Uri)media.getField("EXTERNAL_CONTENT_URI").get(null);
        imageInfo=media.getMethod("getImageInfo",String.class);
        screenNail=Class.forName("com.sony.scalar.graphics.AvindexGraphics").getMethod("getScreenNail",String.class);
        index=new PhotoIndex(new PhotoIndex.Query(){public List<PhotoIndex.Entry> read(String selection,String order,int limit)throws IOException{
            Cursor cursor=context.getContentResolver().query(external,new String[]{"_data","rec_order","dcf_folder_number","dcf_file_number"},selection,null,order);
            if(cursor==null)throw new IOException("相机照片索引不可用");
            List<PhotoIndex.Entry> rows=new ArrayList<PhotoIndex.Entry>();
            try{while(rows.size()<limit&&cursor.moveToNext())rows.add(new PhotoIndex.Entry(cursor.getString(0),cursor.getLong(1),cursor.getInt(2),cursor.getInt(3)));}
            finally{cursor.close();}return rows;
        }},new File(Environment.getExternalStorageDirectory(),"DCIM").getCanonicalFile());
    }
    Bitmap load(final File file)throws Exception{
        long begin=SystemClock.elapsedRealtime();
        if(!file.isFile())throw new IOException("照片已移动或 SD 卡不可用");
        JpegPreview.Found embedded=null;
        try{embedded=JpegPreview.read(file);}catch(IOException e){android.util.Log.w("LutUI","gallery_embedded_unreadable file="+file.getName()+" "+e.getMessage());}
        if(embedded!=null&&embedded.jpeg!=null){
            long read=SystemClock.elapsedRealtime();
            Bitmap bitmap=decode(embedded.jpeg);long decoded=SystemClock.elapsedRealtime();
            Bitmap result=ReviewLoader.rotate(bitmap,embedded.orientation);
            android.util.Log.i("LutUI","gallery_decode file="+file.getName()+" source=mpf bytes="+embedded.jpeg.length+" read_ms="+(read-begin)
                +" decode_ms="+(decoded-read)+" rotate_ms="+(SystemClock.elapsedRealtime()-decoded)+" orientation="+embedded.orientation);
            return result;
        }
        if(!screenNails||Pf1JpegCapture.owns(file)){
            // No embedded preview and no Sony decoder: subsample the photo itself.
            BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(file.getPath(),options);
            if(options.outWidth<=0||options.outHeight<=0)throw new IOException("照片尺寸无效");
            options.inSampleSize=sample(options,PREVIEW_MAX_SIDE);options.inJustDecodeBounds=false;
            Bitmap bitmap=BitmapFactory.decodeFile(file.getPath(),options);
            if(bitmap==null)throw new IOException("照片读取失败");
            android.util.Log.i("LutUI","gallery_decode file="+file.getName()+" source=photo sample="+options.inSampleSize+" ms="+(SystemClock.elapsedRealtime()-begin));
            return ReviewLoader.rotate(bitmap,embedded==null?1:embedded.orientation);
        }
        PhotoIndex.Entry entry=new IndexReady().await(new IndexReady.Lookup(){public PhotoIndex.Entry read()throws IOException{return index.source(file);}},3000);
        long indexed=SystemClock.elapsedRealtime();
        Object info=imageInfo.invoke(null,entry.uri);if(info==null)throw new IOException("照片信息暂不可用");int orientation;
        try{orientation=((Integer)info.getClass().getMethod("getAttributeInt",String.class,int.class).invoke(info,"Orientation",1)).intValue();}
        finally{info.getClass().getMethod("recycle").invoke(info);}
        long metadata=SystemClock.elapsedRealtime();
        byte[] jpeg=(byte[])screenNail.invoke(null,entry.uri);
        if(jpeg==null||jpeg.length==0)throw new IOException("相机预览暂不可用，请重新打开照片");
        long read=SystemClock.elapsedRealtime();
        Bitmap bitmap=decode(jpeg);
        long decoded=SystemClock.elapsedRealtime();Bitmap result=ReviewLoader.rotate(bitmap,orientation);
        android.util.Log.i("LutUI","gallery_decode file="+file.getName()+" source=screen_nail index_ms="+(indexed-begin)+" info_ms="+(metadata-indexed)
            +" read_ms="+(read-metadata)+" decode_ms="+(decoded-read)+" rotate_ms="+(SystemClock.elapsedRealtime()-decoded));
        return result;
    }
    /** Playback zoom's copy: the bitmap as stored (the view turns it by
     * orientation), or why there is none. */
    static final class Full {
        final Bitmap bitmap;final int orientation;final String skipped;
        Full(Bitmap bitmap,int orientation,String skipped){this.bitmap=bitmap;this.orientation=orientation;this.skipped=skipped;}
    }
    /** The embedded preview without the navigation downsample, for playback
     * zoom: the same photo the user is looking at, with the pixels the
     * magnified view needs. Null when the file carries no preview (nothing
     * sharper to load). A Full without bitmap when the heap cannot take it:
     * the capture process has a 24 MiB heap with the camera open, so the
     * zoom stays on the navigation copy rather than risk an OutOfMemoryError. */
    static Full loadFull(final File file)throws Exception{
        if(!file.isFile())throw new IOException("照片已移动或 SD 卡不可用");
        JpegPreview.Found embedded=JpegPreview.read(file);
        if(embedded==null||embedded.jpeg==null)return null;
        long begin=SystemClock.elapsedRealtime();
        BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(embedded.jpeg,0,embedded.jpeg.length,options);
        if(options.outWidth<=0||options.outHeight<=0)throw new IOException("照片预览尺寸无效");
        int sample=ReviewZoom.sample(options.outWidth,options.outHeight,ZOOM_MAX_SIDE,ZOOM_MAX_BYTES,2);
        long needed=ReviewZoom.bytes(options.outWidth,options.outHeight,sample,2);
        long headroom=heapHeadroom();
        if(!ReviewZoom.affordable(needed,headroom)){
            android.util.Log.w("LutUI","gallery_zoom_skipped file="+file.getName()+" reason=heap needed="+needed+" headroom="+headroom);
            return new Full(null,embedded.orientation,"heap needed="+needed+" headroom="+headroom);
        }
        options.inJustDecodeBounds=false;options.inSampleSize=sample;
        options.inPreferredConfig=Bitmap.Config.RGB_565;options.inDither=false;
        Bitmap bitmap;
        try{bitmap=BitmapFactory.decodeByteArray(embedded.jpeg,0,embedded.jpeg.length,options);}
        catch(OutOfMemoryError e){
            android.util.Log.w("LutUI","gallery_zoom_skipped file="+file.getName()+" reason=oom needed="+needed+" headroom="+headroom);
            return new Full(null,embedded.orientation,"oom needed="+needed);
        }
        if(bitmap==null)throw new IOException("照片预览读取失败");
        android.util.Log.i("LutUI","gallery_zoom_source file="+file.getName()+" size="+bitmap.getWidth()+"x"+bitmap.getHeight()+" config="+bitmap.getConfig()
            +" orientation="+embedded.orientation+" headroom="+headroom+" ms="+(SystemClock.elapsedRealtime()-begin));
        return new Full(bitmap,embedded.orientation,null);
    }
    /** Bytes the Dalvik heap can still give: max - used, less API 10's
     * external (bitmap pixel) allocations, which count against the same limit
     * there but not in Runtime's figures. */
    static long heapHeadroom(){
        Runtime r=Runtime.getRuntime();
        return r.maxMemory()-(r.totalMemory()-r.freeMemory())-externalBytes();
    }
    private static Method externalBytes;private static Object vmRuntime;private static boolean externalProbed;
    private static synchronized long externalBytes(){
        if(!externalProbed){
            externalProbed=true;
            try{
                if(android.os.Build.VERSION.SDK_INT<11){
                    Class<?> type=Class.forName("dalvik.system.VMRuntime");
                    vmRuntime=type.getMethod("getRuntime").invoke(null);
                    externalBytes=type.getMethod("getExternalBytesAllocated");
                }
            }catch(Throwable e){externalBytes=null;}
        }
        if(externalBytes==null)return 0;
        try{return ((Long)externalBytes.invoke(vmRuntime)).longValue();}catch(Throwable e){return 0;}
    }
    private static int sample(BitmapFactory.Options options,int maxSide){
        int sample=1;while(Math.max(options.outWidth,options.outHeight)/sample>maxSide)sample*=2;return sample;
    }
    private static Bitmap decode(byte[] jpeg)throws IOException{
        BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,options);
        if(options.outWidth<=0||options.outHeight<=0)throw new IOException("照片预览尺寸无效");
        options.inJustDecodeBounds=false;options.inSampleSize=sample(options,PREVIEW_MAX_SIDE);
        Bitmap bitmap=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,options);
        if(bitmap==null)throw new IOException("照片预览读取失败");
        return bitmap;
    }
}

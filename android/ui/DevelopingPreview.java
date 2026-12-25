package io.github.englandlobster.lutcamera;

import android.graphics.*;

/** Owns small preview copies and a UI-only blend buffer; never draws capture-owned bitmaps. */
final class DevelopingPreview {
    static final int WIDTH=300,HEIGHT=200;
    static final class Source {
        Bitmap positive,negative,composite;
        Canvas compositeCanvas;
        void release(){
            // API10 Canvas.setBitmap(null) throws; this canvas is never reused.
            compositeCanvas=null;
            recycle(positive);recycle(negative);recycle(composite);positive=null;negative=null;composite=null;
        }
    }
    private final DevelopTimeline timeline=new DevelopTimeline();
    private Source source;
    private int compositeAlpha=-1;
    // Small preview only: nearest sampling avoids the camera's slow software
    // bilinear path on every frame. The one-time downsample remains filtered.
    private final Paint imagePaint=new Paint();
    private final RectF fitted=new RectF();

    static Bitmap allocateThumbnail(Bitmap input){
        float[] fit=ReviewGeometry.fit(input.getWidth(),input.getHeight(),WIDTH,HEIGHT,1);
        int width=Math.max(1,Math.round(input.getWidth()*fit[0])),height=Math.max(1,Math.round(input.getHeight()*fit[1]));
        return Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
    }
    // Called on the existing capture worker only after its preview write finishes.
    static Bitmap thumbnail(Bitmap input){
        Bitmap copy=allocateThumbnail(input);
        try{new Canvas(copy).drawBitmap(input,null,new Rect(0,0,copy.getWidth(),copy.getHeight()),new Paint(Paint.FILTER_BITMAP_FLAG));return copy;}
        catch(RuntimeException e){copy.recycle();throw e;}
        catch(OutOfMemoryError e){copy.recycle();throw e;}
    }
    static Source createSource(Bitmap input){return fromOwnedThumbnail(thumbnail(input));}
    static Source fromOwnedThumbnail(Bitmap thumbnail){
        Source frame=null;
        try{
            frame=new Source();
            frame.positive=thumbnail;
            int width=frame.positive.getWidth(),height=frame.positive.getHeight();
            frame.negative=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            Paint paint=new Paint();
            paint.setColorFilter(new ColorMatrixColorFilter(new float[]{
                -.85f,0,0,0,245, 0,-.85f,0,0,205, 0,0,-.75f,0,155, 0,0,0,1,0}));
            Canvas canvas=new Canvas(frame.negative);
            canvas.drawBitmap(frame.positive,0,0,paint);
            // Bake the broad developer pools once into the negative. They
            // dissolve with it; no shader evaluation during animation frames.
            paint.setColorFilter(null);paint.setAlpha(75);
            paint.setShader(new RadialGradient(width*.2f,height*.8f,width*.65f,0xff080d11,0x00080d11,Shader.TileMode.CLAMP));
            canvas.drawRect(0,0,width,height,paint);
            paint.setShader(new RadialGradient(width*.85f,height*.15f,width*.6f,0xff080d11,0x00080d11,Shader.TileMode.CLAMP));
            canvas.drawRect(0,0,width,height,paint);
            frame.composite=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            frame.compositeCanvas=new Canvas(frame.composite);
            return frame;
        }catch(RuntimeException e){discardSource(frame,thumbnail);throw e;}
        catch(OutOfMemoryError e){discardSource(frame,thumbnail);throw e;}
    }
    private static void discardSource(Source frame,Bitmap thumbnail){
        if(frame==null)recycle(thumbnail);else frame.release();
    }
    void begin(long shot,boolean enabled){end();timeline.begin(shot,enabled);}
    boolean source(long shot,Source incoming,long now){
        if(!timeline.source(shot,now)){incoming.release();return false;}
        source=incoming;compositeAlpha=-1;return true;
    }
    boolean graded(long shot,Bitmap incoming,long now){
        if(source==null||!timeline.graded(shot,now)){recycle(incoming);return false;}
        Bitmap previous=source.positive;source.positive=incoming;compositeAlpha=-1;recycle(previous);return true;
    }
    void pause(){timeline.pause();}
    void resume(){timeline.resume();}
    boolean paused(){return timeline.paused();}
    boolean moving(long now){return timeline.moving(now);}
    boolean hasSource(){return source!=null&&timeline.hasSource();}
    long bytes(){return source==null?0:(long)source.positive.getRowBytes()*source.positive.getHeight()+(long)source.negative.getRowBytes()*source.negative.getHeight()+(long)source.composite.getRowBytes()*source.composite.getHeight();}
    void draw(Canvas canvas,RectF bounds,long now){
        if(!hasSource())return;
        float reveal=timeline.reveal(now);
        int alpha=Math.round(255*reveal);
        Bitmap display=alpha==0?source.negative:source.positive;
        // Blend at thumbnail resolution, then send one opaque image to the
        // display surface. Screen-sized alpha blending is slow on this camera.
        if(alpha>0&&alpha<255){
            if(alpha!=compositeAlpha){
                imagePaint.setAlpha(255);source.compositeCanvas.drawBitmap(source.negative,0,0,imagePaint);
                imagePaint.setAlpha(alpha);source.compositeCanvas.drawBitmap(source.positive,0,0,imagePaint);
                imagePaint.setAlpha(255);compositeAlpha=alpha;
            }
            display=source.composite;
        }
        DrawFilter previous=canvas.getDrawFilter();canvas.setDrawFilter(null);
        float scale=Math.min(bounds.width()/display.getWidth(),bounds.height()/display.getHeight());
        float width=display.getWidth()*scale,height=display.getHeight()*scale;
        fitted.set(bounds.centerX()-width/2,bounds.centerY()-height/2,bounds.centerX()+width/2,bounds.centerY()+height/2);
        try{canvas.drawBitmap(display,null,fitted,imagePaint);}
        finally{canvas.setDrawFilter(previous);}
    }
    void end(){
        imagePaint.setAlpha(255);timeline.end();
        Source previous=source;source=null;compositeAlpha=-1;
        if(previous!=null)previous.release();
    }
    static void recycle(Bitmap bitmap){if(bitmap!=null&&!bitmap.isRecycled())bitmap.recycle();}
}

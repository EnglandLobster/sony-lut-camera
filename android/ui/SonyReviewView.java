package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;
import android.widget.ImageView;
import java.lang.reflect.*;

/** Bitmap display that honors the active Sony panel/finder's physical aspect. */
class SonyReviewView extends ImageView {
    private Object displayManager;
    private Class<?> managerType;
    private float pixelAspect=1;
    private boolean displayKnown,videoTracking;
    private SonyGraphicsPrecision graphicsPrecision;
    private final Matrix fitMatrix=new Matrix();
    /** Playback zoom; 100% is the fitted frame. */
    final ReviewZoom zoom=new ReviewZoom();
    /** ReviewZoom.EDGE_* still showing hidden photo beyond the view. */
    private int panEdges;

    SonyReviewView(Context context){super(context);setScaleType(ScaleType.MATRIX);}

    void startDisplayTracking()throws Exception{
        if(displayManager!=null)return;
        managerType=Class.forName("com.sony.scalar.hardware.avio.DisplayManager");
        displayManager=managerType.newInstance();
        try{
            graphicsPrecision=new SonyGraphicsPrecision();graphicsPrecision.acquire();
            Class<?> listenerType=Class.forName("com.sony.scalar.hardware.avio.DisplayManager$DisplayEventListener");
            Object listener=Proxy.newProxyInstance(listenerType.getClassLoader(),new Class<?>[]{listenerType},new InvocationHandler(){
                public Object invoke(Object proxy,Method method,Object[] args){
                    if(method.getDeclaringClass()==Object.class){
                        if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);
                        if(method.getName().equals("equals"))return proxy==args[0];
                        return "ReviewDisplayListener";
                    }
                    post(new Runnable(){public void run(){
                        if(displayManager==null)return;
                        try{readDisplay();}catch(Exception e){displayKnown=false;setVisibility(INVISIBLE);displayFailed(e);}
                    }});
                    return null;
                }
            });
            managerType.getMethod("setDisplayStatusListener",listenerType).invoke(displayManager,listener);
            if(tracksVideoRect())startVideoTracking();
            readDisplay();
        }catch(Exception e){stopDisplayTracking();throw e;}
    }

    private void readDisplay()throws Exception{
        String device=(String)managerType.getMethod("getActiveDevice").invoke(displayManager);
        if(device==null||device.equals(managerType.getField("DEVICE_ID_NONE").get(null)))return;
        Object info=managerType.getMethod("getDeviceInfo",String.class).invoke(displayManager,device);
        int aspect=info.getClass().getField("aspect").getInt(info);
        String[] names={"ASPECT_RATIO_3_2","ASPECT_RATIO_4_3","ASPECT_RATIO_5_3","ASPECT_RATIO_11_9","ASPECT_RATIO_16_9"};
        float[] ratios={3f/2,4f/3,5f/3,11f/9,16f/9};
        float physical=0;
        for(int i=0;i<names.length;i++)if(aspect==managerType.getField(names[i]).getInt(null))physical=ratios[i];
        Display display=((WindowManager)getContext().getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay();
        int width=display.getWidth(),height=display.getHeight();
        if(!(physical>0)||width<=0||height<=0)throw new IllegalStateException("unknown Sony display geometry: "+device+"/"+aspect);
        pixelAspect=physical*height/width;displayKnown=true;
        pixelAspectChanged(pixelAspect);
        if(tracksVideoRect()){
            viewPatternChanged(readViewPattern());
            refreshVideoRect();
        }
        Log.i("SonyReview","display device="+device+" framebuffer="+width+"x"+height+" physical_aspect="+physical+" pixel_aspect="+pixelAspect);
        fit(true);
    }

    /** For a view stacked over one that already tracks the display: take its
     * pixel aspect instead of opening a second DisplayManager and graphics
     * precision owner. */
    void assumePixelAspect(float value){
        if(!(value>0))return;
        pixelAspect=value;displayKnown=true;pixelAspectChanged(value);fit(true);
    }

    protected void displayFailed(Exception e){Log.e("SonyReview","display_changed_failed",e);}
    protected void pixelAspectChanged(float value){}

    private int readViewPattern(){
        try{
            Object status=managerType.getMethod("getActiveDeviceStatus").invoke(displayManager);
            if(status!=null)return status.getClass().getField("viewPattern").getInt(status);
        }catch(Exception error){Log.d("SonyReview","view_pattern_unavailable",error);}
        catch(LinkageError error){Log.d("SonyReview","view_pattern_unavailable",error);}
        return FocusTarget.NORMAL_VIEW;
    }
    protected void viewPatternChanged(int pattern){}
    protected boolean tracksVideoRect(){return false;}
    protected void videoRectChanged(int left,int top,int right,int bottom){}

    private final Runnable videoRefresh=new Runnable(){public void run(){refreshVideoRect();}};
    private void startVideoTracking(){
        try{
            Class<?> type=Class.forName(managerType.getName()+"$VideoLayoutStatusListener");
            Object listener=Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},new InvocationHandler(){
                public Object invoke(Object proxy,Method method,Object[] args){
                    String name=method.getName();
                    if("onLayoutChanged".equals(name)){removeCallbacks(videoRefresh);post(videoRefresh);}
                    else if("hashCode".equals(name))return System.identityHashCode(proxy);
                    else if("equals".equals(name))return proxy==args[0];
                    else if("toString".equals(name))return "VideoLayoutListener";
                    return null;
                }
            });
            managerType.getMethod("setLayoutStatusListener",type).invoke(displayManager,listener);
            videoTracking=true;
        }catch(Exception error){Log.d("SonyReview","video_layout_listener_unavailable",error);}
    }

    void refreshVideoRect(){
        if(displayManager!=null)try{
            Object rect=managerType.getMethod("getDisplayedVideoRect").invoke(displayManager);
            if(rect!=null){
                Class<?> type=rect.getClass();
                videoRectChanged(type.getField("pxLeft").getInt(rect),type.getField("pxTop").getInt(rect),
                    type.getField("pxRight").getInt(rect),type.getField("pxBottom").getInt(rect));
                return;
            }
        }catch(Exception error){Log.d("SonyReview","video_rect_unavailable",error);}
        videoRectChanged(0,0,0,0);
    }

    void showGraphicsOutput()throws Exception{
        if(displayManager==null)throw new IllegalStateException("display manager is not active");
        // Sony ProgressLayout restores OSD output 300ms after making its UI
        // visible. Capture can mute this plane independently of Android views.
        managerType.getMethod("controlGraphicsOutputAll",boolean.class).invoke(displayManager,true);
    }

    void stopDisplayTracking(){
        Object manager=displayManager;displayManager=null;displayKnown=false;
        if(graphicsPrecision!=null){try{graphicsPrecision.release();graphicsPrecision=null;}
            catch(Exception e){Log.e("SonyReview","graphics_precision_restore_failed",e);}}
        removeCallbacks(videoRefresh);
        if(manager==null)return;
        if(videoTracking)try{managerType.getMethod("releaseLayoutStatusListener").invoke(manager);}
        catch(Exception error){Log.w("SonyReview","video_layout_listener_release_failed",error);}
        finally{videoTracking=false;}
        try{managerType.getMethod("releaseDisplayStatusListener").invoke(manager);}
        catch(Exception e){Log.w("SonyReview","listener_release_failed",e);}
        finally{
            try{managerType.getMethod("finish").invoke(manager);}
            catch(Exception e){Log.w("SonyReview","display_finish_failed",e);}
        }
    }

    @Override public void setImageBitmap(Bitmap bitmap){
        // Android 4.1 wraps even null in a BitmapDrawable whose intrinsic
        // dimensions are invalid. Clearing is an empty-view operation, not a fit.
        orientation=1;
        if(bitmap==null){zoom.reset();panEdges=0;super.setImageDrawable(null);fitMatrix.reset();setImageMatrix(fitMatrix);return;}
        // A new photo always starts at the fitted size, centred.
        zoom.reset();
        super.setImageBitmap(bitmap);fit(true);
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){super.onSizeChanged(w,h,oldw,oldh);fit(true);}

    int zoomPercent(){return zoom.percent;}
    int panEdges(){return panEdges;}
    /** A sharper copy of the shown photo arrived: keep the current zoom and
     * pan instead of fitting it again. orientation is the photo's EXIF value
     * (1 upright): the matrix turns the bitmap, so a portrait photo needs no
     * second, rotated copy in memory. */
    void replaceBitmap(Bitmap bitmap,int orientation){
        if(bitmap==null)return;
        this.orientation=orientation;
        super.setImageBitmap(bitmap);fit(true);
    }
    // Held lever: about 20 steps a second. These fits do not log.
    boolean zoomBy(int delta){boolean changed=zoom.zoomBy(delta);if(changed)fit(false);return changed;}
    boolean panBy(float dx,float dy){
        if(!zoom.zoomed())return false;
        zoom.panX+=dx;zoom.panY+=dy;fit(false);return true;
    }
    void resetZoom(){if(zoom.zoomed()){zoom.reset();fit(true);}}

    /** EXIF orientation of the drawable (replaceBitmap), 1 for bitmaps that
     * arrive upright. */
    private int orientation=1;
    private final RectF oriented=new RectF();

    private void fit(boolean log){
        Drawable image=getDrawable();
        if(!displayKnown||image==null||getWidth()==0||getHeight()==0)return;
        int bw=image.getIntrinsicWidth(),bh=image.getIntrinsicHeight();
        // The bitmap as the photo stands: turned (and mirrored) by its EXIF
        // orientation, moved back to the origin.
        boolean turned=ReviewLoader.orient(fitMatrix,orientation);
        oriented.set(0,0,bw,bh);
        if(turned){fitMatrix.mapRect(oriented);fitMatrix.postTranslate(-oriented.left,-oriented.top);}
        float w=oriented.width(),h=oriented.height();
        float[] fit=ReviewGeometry.fit(Math.round(w),Math.round(h),getWidth(),getHeight(),pixelAspect);
        float scale=zoom.percent/100f,sx=fit[0]*scale,sy=fit[1]*scale;
        zoom.clamp(w*sx,h*sy,getWidth(),getHeight());
        panEdges=ReviewZoom.edges(zoom.panX,zoom.panY,w*sx,h*sy,getWidth(),getHeight());
        fitMatrix.postScale(sx,sy);
        fitMatrix.postTranslate((getWidth()-w*sx)/2f+zoom.panX,(getHeight()-h*sy)/2f+zoom.panY);
        setImageMatrix(fitMatrix);
        if(log)Log.i("SonyReview","fit image="+bw+"x"+bh+" orientation="+orientation+" view="+getWidth()+"x"+getHeight()+" zoom="+zoom.percent+"% pan="+zoom.panX+","+zoom.panY);
    }
}

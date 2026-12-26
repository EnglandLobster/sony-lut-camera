package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.os.Build;
import android.os.Looper;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;

/** API10 emulator: the real PhotoHud drawn into a bitmap, frame by frame.
 * For every animated change of the capture overlays (list card entrance,
 * highlight slide, row glide, shift dot, review switch, delete confirmation)
 * it checks that
 * - animation frames really are partial redraws and something moves in them,
 * - they allocate nothing on Dalvik,
 * - the settled picture is pixel for pixel the one drawn with 界面动效 off,
 * - finishMotion() (shutter keys) and an unsteady camera land at once.
 * Frames are driven by hand: each animation frame is clipped to the area the
 * view itself would invalidate and cleared first, as the window does.
 * Synthetic content only; no camera. */
public final class PhotoHudMotionTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    static Context context;
    static File frames;
    static int runs,partialFrames;

    interface Scene {void apply(PhotoHud hud);}
    static final String[] ISO=iso();
    static String[] iso(){
        int[] v={0,100,125,160,200,250,320,400,500,640,800,1000,1250,1600,2000,2500,3200,4000,5000,6400,8000,10000,12800,16000,20000,25600,32000,40000,51200};
        String[] rows=new String[v.length];for(int i=0;i<v.length;i++)rows[i]=v[i]==0?"AUTO":Integer.toString(v[i]);return rows;
    }
    static final String[] SETTINGS={"曝光补偿","移动对焦点","对焦区域","人脸优先","测光模式","ISO AUTO 下限","ISO AUTO 上限","ISO AUTO 最低快门","网格线","直方图"};
    static final String[] SETTING_VALUES={"+0.3 EV","","自由点","开","多重","100","6400","标准","九宫格","开"};
    static final String[] CONFIRM={"取消","删除"};

    static PhotoHud live(boolean motion){
        PhotoHud h=new PhotoHud(context);h.motion(motion);
        h.mode="live";h.name="Fuji C200";h.qualityLabel="JPEG EXTRA FINE · 本机最高画质";
        h.liveMode="A";h.liveIso="ISO 1600";h.liveCompensation="-0.3 EV";h.liveWhiteBalance="AWB";
        h.readout.shutterNumerator=1;h.readout.shutterDenominator=60;h.readout.aperture=280;h.readout.battery=86;
        h.pixelAspect=1;h.probeAllocations();
        return h;
    }
    /** Everything the viewfinder can show at once, under and beside the card. */
    static void busy(PhotoHud h){
        h.grid=CompositionGrid.THIRDS_DIAGONAL;
        h.afTarget=FocusTarget.resolve("flex-spot",115,-369,null,null,null);
        h.focusState=PhotoHud.FOCUS_LOCKED;h.focusFrames=new ArrayList<int[]>();h.focusFrames.add(new int[]{-200,-150,60,90});
        h.writing="写入中 2";h.liveWhiteBalanceShift="A2 G1";
        h.histogramEnabled=true;short[] bins=new short[128];for(int i=0;i<128;i++)bins[i]=(short)(40+i*3%97);
        fill(h.liveHistogram,bins);
        h.showSettingsNotice("已切换为单张拍摄 · JPEG · 3:2 L 24M · 画质 EXTRA FINE");
        h.showPersistentLiveHint("拨轮 光圈 · 控制轮 EV · → ISO · ← 白平衡 · ↓ 设置");
    }
    static void fill(LumaHistogram h,short[] bins){
        int[] row=new int[256];for(int i=0;i<256;i++){int v=(i*7)%256;row[i]=0xff000000|v<<16|v<<8|v;}
        h.beginSamples();for(int i=0;i<40;i++)h.addRow(row,0,256,1);h.finishSamples();
    }
    static PhotoHud review(boolean motion,boolean gallery){
        PhotoHud h=new PhotoHud(context);h.motion(motion);h.reviewPanel=gallery;if(gallery)h.screen="gallery";
        h.mode="review";h.name="Fuji C200";h.tag="";h.detail="DSC04087.JPG";h.footer="←→ 翻看  ● 对照  ↓ 删除  MENU 返回  半按拍摄";
        h.hasOriginal=true;h.original=false;h.pixelAspect=1;h.probeAllocations();
        return h;
    }

    static final class Frames {
        final int width,height;final Bitmap bitmap;final Canvas canvas;final Rect dirty=new Rect();
        Frames(int width,int height){this.width=width;this.height=height;bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);canvas=new Canvas(bitmap);}
        void full(PhotoHud hud,long now){hud.testClock=now;bitmap.eraseColor(0);hud.draw(canvas);}
        /** One animation frame as the window draws it: the invalidated area,
         * cleared, then drawn. False: the view asked for a full redraw (the
         * frame that settles), and got it. */
        boolean partial(PhotoHud hud,long now){
            hud.testClock=now;
            if(!hud.motionFrame(dirty,now)){bitmap.eraseColor(0);hud.draw(canvas);return false;}
            check(dirty.width()*dirty.height()<width*height*3/5,"an animation frame redraws part of the screen, not "+dirty);
            canvas.save();canvas.clipRect(dirty);canvas.drawColor(0,PorterDuff.Mode.CLEAR);hud.draw(canvas);canvas.restore();
            return true;
        }
    }
    static int[] pixels(Bitmap b){int[] p=new int[b.getWidth()*b.getHeight()];b.getPixels(p,0,b.getWidth(),0,0,b.getWidth(),b.getHeight());return p;}
    static int differing(int[] a,int[] b){int n=0;for(int i=0;i<a.length;i++)if(a[i]!=b[i])n++;return n;}
    static void save(Bitmap b,String name)throws Exception{
        if(frames==null)return;
        FileOutputStream out=new FileOutputStream(new File(frames,name+".png"));
        try{b.compress(Bitmap.CompressFormat.PNG,100,out);}finally{out.close();}
    }

    /** Applies a change to the animated overlay and plays it to rest;
     * compares the settled picture with a motion-off overlay in the same state. */
    static int[] play(String name,Frames f,PhotoHud on,PhotoHud off,Scene change,long start,boolean expectMotion)throws Exception{
        change.apply(on);change.apply(off);
        on.takeFrameAllocations();
        f.full(on,start); // the key's frame: a full redraw
        int[] first=pixels(f.bitmap);
        int count=0,moved=0;long now=start;int[] previous=first;
        int fulls=0;
        while(on.motionActive()){
            now+=20;boolean partial=f.partial(on,now);
            // Partial frames while in flight; the frame that settles is a full redraw.
            if(!partial){fulls++;check(!on.motionActive(),name+": only the settling frame is a full redraw");}
            count++;check(count<60,name+": the animation ends");
            int[] frame=pixels(f.bitmap);if(differing(previous,frame)>0)moved++;previous=frame;
            if(count==2)save(f.bitmap,name+"-frame2");
        }
        int allocations=on.takeFrameAllocations();
        // Counted inside onDraw: the partial frames and the full frame that settles them.
        check(allocations==0,name+": animation frames allocate nothing, got "+allocations+" in "+count+" frames");
        if(expectMotion){
            check(fulls==1,name+": one full redraw to settle, got "+fulls);
            check(count>=4&&count<=12,name+": about 100-150 ms of 20 ms frames, got "+count);
            check(moved>=3,name+": the picture changes while it animates ("+moved+" of "+count+" frames)");
            runs++;partialFrames+=count;
        }else check(count==0,name+": nothing animates here, got "+count+" frames");
        save(f.bitmap,name+"-settled");
        int[] settled=pixels(f.bitmap);
        Frames reference=new Frames(f.width,f.height);reference.full(off,now);
        check(!off.motionActive(),name+": with 界面动效 off nothing ever moves");
        int[] expected=pixels(reference.bitmap);reference.bitmap.recycle();
        int wrong=differing(settled,expected);
        check(wrong==0,name+": settled picture differs from the motion-off picture in "+wrong+" pixels");
        return settled;
    }

    /** LUT grading: the seconds change alone, in a small box, and the screen
     * is then what a full redraw would show. */
    static void gradingClock(int width){
        PhotoHud h=new PhotoHud(context);h.mode="processing";h.name="Fuji C200";h.detail="正在应用 LUT";h.footer="正在保存成片，请保持相机开机";
        h.processingStage=CaptureProgress.Stage.GRADE;h.pixelAspect=width==720?8/9f:1;h.progress="2.4 秒";h.layout(0,0,width,480);
        Frames f=new Frames(width,480);f.full(h,0);
        h.gradingProgress("9.9 秒");check(h.progress.equals("2.4 秒")&&h.progressDirty.isEmpty(),"no separate clock before grading");
        h.setLutGrading(true);
        for(String value:new String[]{"3.4 秒","9.4 秒","10.4 秒","11.4 秒"}){
            int[] before=pixels(f.bitmap);
            h.gradingProgress(value);Rect d=h.progressDirty;
            check(d.left>=0&&d.right<=width&&d.width()*d.height()<width*480/50,"the clock's own box, got "+d);
            f.canvas.save();f.canvas.clipRect(d);h.draw(f.canvas);f.canvas.restore();
            int[] now=pixels(f.bitmap);check(differing(before,now)>0,"the seconds change: "+value);
            Frames whole=new Frames(width,480);whole.full(h,0);int wrong=differing(now,pixels(whole.bitmap));whole.bitmap.recycle();
            check(wrong==0,"clock box "+value+" at "+width+" differs from a full redraw in "+wrong+" pixels");
        }
        h.endDeveloping();f.bitmap.recycle();
    }

    static void liveLists(final int width,final boolean busy)throws Exception{
        String tag=(busy?"busy":"plain")+width;
        Frames f=new Frames(width,480);PhotoHud on=live(true),off=live(false);on.layout(0,0,width,480);off.layout(0,0,width,480);
        if(busy){busy(on);busy(off);}
        f.full(on,0);check(!on.motionActive(),tag+": the first viewfinder draw is still");
        long t=1000;
        // → ISO list.
        play(tag+"-iso-enter",f,on,off,new Scene(){public void apply(PhotoHud h){
            h.panelTitle="ISO";h.panelRows=ISO;h.panelValues=null;h.panelSelected=13;h.panelHint="↑↓ 实时预览 · ● 确认 · MENU 取消";}},t,true);
        // ↓ in the middle: rows glide under the highlight.
        play(tag+"-iso-glide",f,on,off,new Scene(){public void apply(PhotoHud h){h.panelSelected=14;}},t+=1000,true);
        // A dial burst to the end: highlight slides and rows glide.
        play(tag+"-iso-end",f,on,off,new Scene(){public void apply(PhotoHud h){h.panelSelected=28;}},t+=1000,true);
        // ↑ over the last rows: only the highlight moves.
        play(tag+"-iso-slide",f,on,off,new Scene(){public void apply(PhotoHud h){h.panelSelected=27;}},t+=1000,true);
        // MENU: the card is gone at once, no exit animation.
        play(tag+"-iso-close",f,on,off,new Scene(){public void apply(PhotoHud h){h.panelTitle=null;h.panelRows=null;h.panelHint="";}},t+=1000,false);
        // ↓ shooting settings with values; ←→ value change redraws without motion.
        play(tag+"-settings-enter",f,on,off,new Scene(){public void apply(PhotoHud h){
            h.panelTitle="拍摄设置";h.panelRows=SETTINGS;h.panelValues=SETTING_VALUES;h.panelSelected=0;h.panelHint="←→ 调节 · ● 归零 · MENU 返回";}},t+=1000,true);
        play(tag+"-settings-slide",f,on,off,new Scene(){public void apply(PhotoHud h){h.panelSelected=1;}},t+=1000,true);
        play(tag+"-settings-value",f,on,off,new Scene(){public void apply(PhotoHud h){
            String[] values=SETTING_VALUES.clone();values[0]="+0.7 EV";h.panelValues=values;h.panelSelected=1;}},t+=1000,false);
        // ● option list in the open card: placed, not animated.
        play(tag+"-options",f,on,off,new Scene(){public void apply(PhotoHud h){
            h.panelTitle="对焦区域";h.panelRows=new String[]{"广域","中间","自由点"};h.panelValues=null;h.panelSelected=2;h.panelHint="↑↓ 选择 · ● 确认并移动对焦点 · MENU 返回";}},t+=1000,false);
        play(tag+"-options-slide",f,on,off,new Scene(){public void apply(PhotoHud h){h.panelSelected=1;}},t+=1000,true);
        play(tag+"-options-close",f,on,off,new Scene(){public void apply(PhotoHud h){h.panelTitle=null;h.panelRows=null;h.panelHint="";}},t+=1000,false);
        // ← white balance, → shift grid, dot moves, MENU back to the list.
        final String[] wb={"自动","日光","阴影","阴天","白炽灯","荧光灯 暖白色","荧光灯 冷白色","荧光灯 日光白色","荧光灯 日光","闪光灯","色温","自定义"};
        play(tag+"-wb-enter",f,on,off,new Scene(){public void apply(PhotoHud h){
            h.panelTitle="白平衡";h.panelRows=wb;h.panelValues=null;h.panelSelected=1;h.panelHint="↑↓ 预览 · → 偏移 · ← 归零 · MENU 取消";}},t+=1000,true);
        play(tag+"-shift-open",f,on,off,new Scene(){public void apply(PhotoHud h){
            h.panelTitle="白平衡偏移 · 日光";h.shiftGrid=new int[]{0,0,-7,7,-7,7};h.panelHint="方向键／拨轮调整 · ● 确认 · MENU 取消";}},t+=1000,false);
        play(tag+"-shift-a1",f,on,off,new Scene(){public void apply(PhotoHud h){h.shiftGrid=new int[]{1,0,-7,7,-7,7};}},t+=1000,true);
        play(tag+"-shift-corner",f,on,off,new Scene(){public void apply(PhotoHud h){h.shiftGrid=new int[]{7,-7,-7,7,-7,7};}},t+=1000,true);
        play(tag+"-shift-back",f,on,off,new Scene(){public void apply(PhotoHud h){
            h.shiftGrid=null;h.panelTitle="白平衡";h.panelHint="↑↓ 预览 · → 偏移 · ← 归零 · MENU 取消";}},t+=1000,false);
        play(tag+"-wb-close",f,on,off,new Scene(){public void apply(PhotoHud h){h.panelTitle=null;h.panelRows=null;h.panelHint="";}},t+=1000,false);

        // Shutter key in mid-flight: finishMotion lands it; the next draw is the settled picture.
        Scene open=new Scene(){public void apply(PhotoHud h){h.panelTitle="ISO";h.panelRows=ISO;h.panelValues=null;h.panelSelected=3;h.panelHint="↑↓ 实时预览 · ● 确认 · MENU 取消";}};
        open.apply(on);open.apply(off);t+=1000;
        f.full(on,t);check(on.motionActive()&&f.partial(on,t+20)&&on.motionActive(),tag+": entering");
        on.finishMotion();
        check(!on.motionActive()&&!on.motionDirty(f.dirty)&&!on.motionFrame(f.dirty,t+21),tag+": finishMotion lands the overlay");
        f.full(on,t+21);Frames reference=new Frames(width,480);reference.full(off,t+21);
        check(differing(pixels(f.bitmap),pixels(reference.bitmap))==0&&!on.motionActive(),tag+": after finishMotion the picture is the settled one");
        // The camera turns busy: nothing starts, even with motion on.
        final boolean[] steady={false};on.steady=new PhotoHud.Steady(){public boolean steady(){return steady[0];}};
        play(tag+"-unsteady",f,on,off,new Scene(){public void apply(PhotoHud h){h.panelSelected=9;}},t+=1000,false);
        steady[0]=true;
        play(tag+"-steady-again",f,on,off,new Scene(){public void apply(PhotoHud h){h.panelSelected=10;}},t+=1000,true);
        // It turns busy while the rows glide: the next frame lands.
        Scene move=new Scene(){public void apply(PhotoHud h){h.panelSelected=11;}};move.apply(on);move.apply(off);t+=1000;
        f.full(on,t);check(on.motionActive(),tag+": gliding");
        steady[0]=false;f.full(on,t+20);reference.full(off,t+20);
        check(!on.motionActive()&&differing(pixels(f.bitmap),pixels(reference.bitmap))==0,tag+": an unsteady camera lands the flight in the next frame");
        // A mode change (shutter → processing/review) lands too.
        steady[0]=true;Scene again=new Scene(){public void apply(PhotoHud h){h.panelSelected=12;}};again.apply(on);t+=1000;
        f.full(on,t);check(on.motionActive(),tag+": gliding again");
        on.mode="review";on.update();check(!on.motionActive(),tag+": a mode change lands every animation");
        f.bitmap.recycle();reference.bitmap.recycle();
    }

    static void reviewAndGallery(int width)throws Exception{
        String tag="review"+width;
        Frames f=new Frames(width,480);PhotoHud on=review(true,false),off=review(false,false);on.layout(0,0,width,480);off.layout(0,0,width,480);
        f.full(on,0);check(!on.motionActive(),tag+": a new review is still");
        long t=1000;
        play(tag+"-original",f,on,off,new Scene(){public void apply(PhotoHud h){h.original=true;}},t,true);
        play(tag+"-graded",f,on,off,new Scene(){public void apply(PhotoHud h){h.original=false;}},t+=1000,true);
        // Next shot's review: placed for that photo.
        play(tag+"-live",f,on,off,new Scene(){public void apply(PhotoHud h){h.mode="live";h.update();}},t+=1000,false);
        play(tag+"-next",f,on,off,new Scene(){public void apply(PhotoHud h){h.mode="review";h.original=true;h.update();}},t+=1000,false);
        // History: ↓ delete confirmation over the photo's bars.
        PhotoHud gallery=review(true,true),still=review(false,true);gallery.layout(0,0,width,480);still.layout(0,0,width,480);
        gallery.hasOriginal=false;still.hasOriginal=false;
        f.full(gallery,0);
        play(tag+"-confirm-enter",f,gallery,still,new Scene(){public void apply(PhotoHud h){
            h.panelTitle="删除这张照片？";h.panelRows=CONFIRM;h.panelValues=null;h.panelSelected=0;h.panelHint="删除后不能恢复";}},t+=1000,true);
        play(tag+"-confirm-delete",f,gallery,still,new Scene(){public void apply(PhotoHud h){h.panelSelected=1;}},t+=1000,true);
        play(tag+"-confirm-cancel",f,gallery,still,new Scene(){public void apply(PhotoHud h){h.panelSelected=0;}},t+=1000,true);
        play(tag+"-confirm-close",f,gallery,still,new Scene(){public void apply(PhotoHud h){h.panelRows=null;h.panelHint="";}},t+=1000,false);
        // The confirmation over a loading page (next photo still decoding).
        play(tag+"-loading",f,gallery,still,new Scene(){public void apply(PhotoHud h){h.mode="loading";h.detail="正在打开 LUT 成片";h.progress="";h.update();}},t+=1000,false);
        play(tag+"-loading-confirm",f,gallery,still,new Scene(){public void apply(PhotoHud h){
            h.panelTitle="删除这张照片？";h.panelRows=CONFIRM;h.panelValues=null;h.panelSelected=0;h.panelHint="删除后不能恢复";}},t+=1000,true);
        f.bitmap.recycle();
    }

    /** The zoom bar (ZoomTelemetry → zoomChanged): every update redraws only
     * its own box, allocates nothing, and the partial frame equals a full
     * redraw. No bar under a list, the shift grid or the settings notice. */
    static void zoomBar(int width)throws Exception{
        String tag="zoom"+width;
        Frames f=new Frames(width,480);PhotoHud hud=live(true),ref=live(false);
        hud.layout(0,0,width,480);ref.layout(0,0,width,480);
        long t=1000;
        for(PhotoHud h:new PhotoHud[]{hud,ref}){h.zoom.crop(ZoomGauge.CROP_ONE_INCH);h.zoom.lens(88,257);h.zoom.focal(88,t);h.zoom.moving(100,false,t);}
        f.full(hud,t);
        Rect box=new Rect();
        check(hud.zoomDirty(box),tag+": the bar has its box");
        check(box.width()*box.height()<width*480/8&&box.right<=width&&box.left>width/2,tag+": a small box at the right edge, not "+box);
        Frames reference=new Frames(width,480);
        int[] focals={100,130,172,200,257,230,180,88};
        hud.takeFrameAllocations();
        for(int i=0;i<focals.length;i++){
            t+=100;
            // The telemetry's delivery: the gauge (and its label) change outside onDraw.
            hud.zoom.focal(focals[i],t);ref.zoom.focal(focals[i],t);hud.zoomChanged();
            check(hud.zoomDirty(box),tag+": box kept");
            hud.testClock=t;f.canvas.save();f.canvas.clipRect(box);f.canvas.drawColor(0,PorterDuff.Mode.CLEAR);hud.draw(f.canvas);f.canvas.restore();
            reference.full(ref,t);
            int wrong=differing(pixels(f.bitmap),pixels(reference.bitmap));
            check(wrong==0,tag+": partial zoom frame "+i+" differs from a full redraw in "+wrong+" pixels");
            if(i==3)save(f.bitmap,tag+"-bar");
        }
        int allocations=hud.takeFrameAllocations();
        check(allocations==0,tag+": zoom bar frames allocate nothing, got "+allocations);
        // Lens stopped: the reading lingers, then its box is cleared.
        hud.zoom.moving(100,true,t);ref.zoom.moving(100,true,t);t+=ZoomGauge.LINGER_MS+50;
        hud.testClock=t;f.canvas.save();f.canvas.clipRect(box);f.canvas.drawColor(0,PorterDuff.Mode.CLEAR);hud.draw(f.canvas);f.canvas.restore();
        reference.full(ref,t);
        check(differing(pixels(f.bitmap),pixels(reference.bitmap))==0,tag+": the expired bar leaves nothing behind");
        Frames bare=new Frames(width,480);PhotoHud plain=live(false);plain.layout(0,0,width,480);bare.full(plain,t);
        check(differing(pixels(reference.bitmap),pixels(bare.bitmap))==0,tag+": hidden bar draws nothing");
        // Room taken: a list card, the shift grid, the settings notice.
        hud.zoom.moving(100,false,t);
        hud.panelTitle="ISO";hud.panelRows=ISO;hud.panelSelected=3;hud.panelHint="";hud.finishMotion();
        f.full(hud,t);check(!hud.zoomDirty(box),tag+": no bar beside the list card");
        hud.panelTitle=null;hud.panelRows=null;hud.shiftGrid=new int[]{0,0,-7,7,-7,7};f.full(hud,t);
        check(!hud.zoomDirty(box),tag+": no bar beside the shift grid");
        hud.shiftGrid=null;hud.showSettingsNotice("已切换为单张拍摄");f.full(hud,t);
        check(!hud.zoomDirty(box),tag+": no bar under the settings notice");
        f.bitmap.recycle();reference.bitmap.recycle();bare.bitmap.recycle();
        runs++;
    }
    /** Magnified live view in each photo shape: the window inside the
     * minimap, nothing allocated while drawing, nothing left afterwards. */
    static void focusMagnifier(int width)throws Exception{
        String tag="magnifier"+width;
        Frames f=new Frames(width,480),bare=new Frames(width,480);
        PhotoHud hud=live(true),plain=live(false);
        hud.layout(0,0,width,480);plain.layout(0,0,width,480);
        hud.liveFocusMode=plain.liveFocusMode="MF";
        FocusMagnifier m=new FocusMagnifier(new FocusMagnifier.Settings(new int[]{100,200},0,true,true));
        m.start(0);m.onChanged(true,590,100);for(int i=0;i<40;i++)m.pan(1,-1,1);
        hud.focusMagX=m.displayX();hud.focusMagY=m.displayY();
        hud.focusMagLabel=FocusMagnifier.formatLabel("MF",m.actualRatio(),m.levelIndex(),m.levelCount());
        hud.focusMagHint=I18n.t("↑↓←→ 移动 · ● 切换倍率 · MENU 退出");hud.focusMagActive=true;
        float[] shapes={3f/2,16f/9,4f/3,1f};
        f.full(hud,1000);hud.takeFrameAllocations();
        for(int i=0;i<shapes.length;i++){
            m.aspect(shapes[i]);hud.captureAspect=shapes[i];hud.focusMagHalfWidth=m.halfWidth();hud.focusMagHalfHeight=m.halfHeight();
            f.full(hud,1100+i*100);save(f.bitmap,tag+"-"+i);
        }
        check(hud.takeFrameAllocations()==0,tag+": drawing allocates nothing");
        hud.liveInfoVisible=false;f.full(hud,1600);save(f.bitmap,tag+"-clean");hud.liveInfoVisible=true;
        hud.focusMagActive=false;hud.captureAspect=plain.captureAspect;f.full(hud,2000);bare.full(plain,2000);
        check(differing(pixels(f.bitmap),pixels(bare.bitmap))==0,tag+": nothing left after it closes");save(bare.bitmap,tag+"-off");
        plain.liveKelvin=true;plain.liveWhiteBalance="9900K";plain.liveWhiteBalanceShift="A7 G7";plain.liveFocusMode="AF-S";
        bare.full(plain,2100);save(bare.bitmap,tag+"-kelvin");
        f.bitmap.recycle();bare.bitmap.recycle();runs++;
    }
    /** Enlarged playback: arrows and the zoom readout redraw without
     * allocating; no 原片 / LUT 成片 switch, no histogram. */
    static void enlargedReview(int width)throws Exception{
        String tag="enlarged"+width;
        Frames f=new Frames(width,480);PhotoHud on=review(true,true);on.layout(0,0,width,480);
        on.histogramEnabled=true;short[] bins=new short[128];for(int i=0;i<128;i++)bins[i]=(short)(40+i*3%97);fill(on.reviewHistogram,bins);
        f.full(on,0);int[] normal=pixels(f.bitmap);
        on.reviewZoom=true;on.zoomLabel="240%";on.zoomHint="● 恢复";
        on.panEdges=ReviewZoom.EDGE_LEFT|ReviewZoom.EDGE_RIGHT|ReviewZoom.EDGE_TOP|ReviewZoom.EDGE_BOTTOM;on.update();
        f.full(on,1000);check(!on.motionActive(),tag+": entering the zoom does not animate the switch");
        int[] enlarged=pixels(f.bitmap);
        check(differing(normal,enlarged)>0,tag+": the overlay changes");
        // The compare switch area (PanelMotion.TOGGLE_*) is clear while enlarged.
        int x=(int)((PanelMotion.TOGGLE_X+PanelMotion.TOGGLE_WIDTH/2)),y=(int)(PanelMotion.TOGGLE_Y+PanelMotion.TOGGLE_HEIGHT/2);
        check(f.bitmap.getPixel(x,y)==0,tag+": no compare switch while enlarged");
        save(f.bitmap,tag);
        on.takeFrameAllocations();
        for(int i=0;i<4;i++){
            on.panEdges=i%2==0?ReviewZoom.EDGE_RIGHT|ReviewZoom.EDGE_BOTTOM:ReviewZoom.EDGE_LEFT|ReviewZoom.EDGE_TOP;
            on.testClock=1100+i;f.canvas.save();f.canvas.clipRect(0,0,width,470);f.canvas.drawColor(0,PorterDuff.Mode.CLEAR);on.draw(f.canvas);f.canvas.restore();
        }
        check(on.takeFrameAllocations()==0,tag+": arrows reuse one Path");
        f.bitmap.recycle();runs++;
    }

    static void kelvinCard(final int width)throws Exception{
        PhotoHud on=live(true),off=live(false);
        on.layout(0,0,width,480);off.layout(0,0,width,480);
        Frames f=new Frames(width,480);
        Frames reference=new Frames(width,480);
        final WhiteBalanceKelvin.Range range=new WhiteBalanceKelvin.Range(2500,9900,100);
        play("kelvin-enter-"+width,f,on,off,new Scene(){public void apply(PhotoHud h){
            h.kelvinRange=range;h.kelvinValue=2500;h.liveKelvin=true;
            h.kelvinPanelText=h.liveWhiteBalance="2500K";h.liveWhiteBalanceShift="A1 G1";
            h.panelHint="↑↓／拨轮调节 · → 偏移";
        }},1000,true);
        int[] before=pixels(f.bitmap);
        Rect dirty=new Rect();
        check(on.kelvinDirty(dirty)&&dirty.left>width/3&&dirty.bottom<300,"Kelvin card has a local dirty rectangle");
        on.takeFrameAllocations();
        for(int i=1;i<=74;i++){
            on.kelvinValue=2500+i*100;on.kelvinPanelText=on.liveWhiteBalance=on.kelvinValue+"K";
            on.testClock=1300+i;
            f.canvas.save();f.canvas.clipRect(dirty);f.canvas.drawColor(0,PorterDuff.Mode.CLEAR);on.draw(f.canvas);f.canvas.restore();
        }
        check(on.takeFrameAllocations()==0,"74 consecutive Kelvin redraws allocate nothing inside onDraw");
        off.kelvinValue=9900;off.kelvinPanelText="9900K";
        // The card clip intentionally leaves the separate top readout unchanged.
        reference.full(off,1400);
        int[] after=pixels(f.bitmap);
        check(differing(before,after)>0&&differing(after,pixels(reference.bitmap))==0,"partial detents draw the exact final slider");
        on.liveWhiteBalance="9900K";off.liveWhiteBalance="9900K";
        f.full(on,1500);reference.full(off,1500);
        check(differing(pixels(f.bitmap),pixels(reference.bitmap))==0,"9900K and both shift labels render with the final slider");
        f.bitmap.recycle();reference.bitmap.recycle();
    }

    private static void focusTargets()throws Exception{
        PhotoHud hud=live(false);
        hud.layout(0,0,640,480);
        hud.liveInfoVisible=false;
        hud.grid=CompositionGrid.THIRDS_DIAGONAL;
        hud.captureAspect=16f/9f;
        hud.videoRect(0,60,640,420);
        FocusTarget.Rect center=new FocusTarget.Rect(-200,-200,200,200);
        hud.afTarget=FocusTarget.resolve("center",0,0,center,null,null);
        hud.update();
        Frames f=new Frames(640,480);
        f.full(hud,0);
        check(f.bitmap.getPixel(256,240)==Color.WHITE,"center target stays white in DISP clean view");
        check(f.bitmap.getPixel(254,240)!=Color.WHITE&&Color.alpha(f.bitmap.getPixel(254,240))>0,"target has a dark edge");
        save(f.bitmap,"center-idle-16x9");
        hud.focusFrames=new ArrayList<int[]>();
        hud.focusFrames.add(new int[]{-500,-500,-300,-300});
        hud.focusState=PhotoHud.FOCUS_LOCKED;
        f.full(hud,1);
        check(f.bitmap.getPixel(256,240)==PhotoHud.GREEN&&f.bitmap.getPixel(160,168)!=PhotoHud.GREEN,"only one green target on center lock");
        save(f.bitmap,"center-locked-16x9");
        hud.focusState=PhotoHud.FOCUS_FAILED;
        f.full(hud,2);
        check(f.bitmap.getPixel(256,240)==Color.WHITE&&Color.alpha(f.bitmap.getPixel(16,414))>0,"failure keeps the white target and draws its chip");
        save(f.bitmap,"center-failed-16x9");

        hud.afTarget=FocusTarget.resolve("flex-spot",250,-300,null,new FocusTarget.Rect(2,2,202,202),null);
        hud.afEditing=true;hud.focusState=PhotoHud.FOCUS_NONE;
        f.full(hud,3);
        check(f.bitmap.getPixel(368,186)==CameraPage.ACCENT,"flex target uses camera size and video rect");
        save(f.bitmap,"flex-edit-16x9");
        hud.afEditing=false;
        for(int state:new int[]{PhotoHud.FOCUS_NONE,PhotoHud.FOCUS_LOCKED,PhotoHud.FOCUS_FAILED}){
            hud.focusState=state;
            f.full(hud,4+state);
            check(f.bitmap.getPixel(368,186)==(state==PhotoHud.FOCUS_LOCKED?PhotoHud.GREEN:Color.WHITE),"flex target state "+state);
        }
        hud.afTarget=null;hud.focusState=PhotoHud.FOCUS_LOCKED;
        f.full(hud,8);
        check(f.bitmap.getPixel(160,168)==PhotoHud.GREEN,"wide lock draws Sony's frame");
        // Multi (广域) with face off: index 0 as a range layer, drawn as
        // Sony's four corner marks (box 64,132-544,348; arm 24 px). The lock
        // draws Sony's frames inside it; the corners stay white.
        check(PhotoHud.rangeCornerArm(480,216)==24&&PhotoHud.rangeCornerArm(100,80)==12
            &&PhotoHud.rangeCornerArm(30,20)==6&&PhotoHud.rangeCornerArm(10,8)==4,"corner arm: 15% of the short side, 6..24 px, at most half a side");
        hud.afTarget=FocusTarget.resolve("multi",0,0,null,null,null,new FocusTarget.Rect(-800,-600,700,600),false);
        f.full(hud,9);
        check(f.bitmap.getPixel(160,168)==PhotoHud.GREEN,"multi lock draws Sony's frames inside the range layer");
        rangeCorners(f.bitmap,"lock");
        save(f.bitmap,"multi-range-lock-16x9");
        hud.focusState=PhotoHud.FOCUS_NONE;
        f.full(hud,10);
        check(f.bitmap.getPixel(160,168)!=PhotoHud.GREEN,"multi idle: corners only");
        rangeCorners(f.bitmap,"idle");
        save(f.bitmap,"multi-range-idle-16x9");
        f.bitmap.recycle();
        System.out.println("PASS_FOCUS_TARGET_GRAPHICS center/flex idle, lock and failure; editing, wide, multi corner marks, grid, DISP and 16:9");
    }

    /** The range layer is four white L marks with a dark edge; the sides
     * between them, and the scene inside, are left alone. */
    private static void rangeCorners(Bitmap b,String tag){
        int[][] white={{64,140},{80,132},{544,140},{530,132},{64,340},{80,348},{544,340},{530,348}};
        for(int[] q:white)check(b.getPixel(q[0],q[1])==Color.WHITE,tag+": corner mark at "+q[0]+","+q[1]);
        int[][] clear={{64,240},{544,240},{304,132},{304,348},{64,170},{110,132},{544,170},{110,348}};
        for(int[] q:clear)check(b.getPixel(q[0],q[1])!=Color.WHITE,tag+": side left open at "+q[0]+","+q[1]);
        int edge=b.getPixel(62,140);
        check(edge!=Color.WHITE&&Color.alpha(edge)>0,tag+": corner mark has a dark edge");
    }

    public static void main(String[] args){
        // An uncaught error in app_process ends in SIGKILL without a message: report it here.
        try{run(args);}catch(Throwable e){e.printStackTrace(System.out);System.out.println("FAIL_PHOTO_HUD_MOTION "+e);System.out.flush();System.exit(1);}
        System.exit(0);
    }
    static void run(String[] args)throws Exception{
        if(Build.VERSION.SDK_INT!=10)throw new IllegalStateException("requires the API10 emulator");
        Looper.prepareMainLooper();
        Class<?> at=Class.forName("android.app.ActivityThread");
        Object thread=at.getMethod("systemMain").invoke(null);
        Context system=(Context)at.getMethod("getSystemContext").invoke(thread);
        // The installed app's assets: the HUD draws with the real UIFONT.TTF.
        context=system.createPackageContext("io.github.englandlobster.lutcamera",0);
        if(args.length>0){frames=new File(args[0]);frames.mkdirs();if(!frames.isDirectory())frames=null;}
        focusTargets();
        for(int width:new int[]{640,720})gradingClock(width);
        System.out.println("PASS_GRADING_CLOCK seconds redraw their own box; the same picture as a full redraw at 640 and 720");
        for(int width:new int[]{640,720}){
            liveLists(width,false);
            liveLists(width,true);
            reviewAndGallery(width);
            zoomBar(width);
            focusMagnifier(width);
            enlargedReview(width);
            kelvinCard(width);
        }
        System.out.println("PASS_PHOTO_HUD_MOTION animated runs="+runs+" partial frames="+partialFrames
            +": 0 allocations in animation frames, settled pictures identical to motion off at 640 and 720, finishMotion / unsteady / mode change land at once; zoom bar redraws its own box with 0 allocations; enlarged review reuses its Path; 74 Kelvin detents render locally with 0 allocations");
    }
}

package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.graphics.*;
import android.os.Debug;
import android.os.Handler;
import android.view.View;
import android.os.SystemClock;

/** Overlay only: never takes space away from the image or viewfinder.
 *
 * Motion (PanelMotion on UiMotion): the list card enters from the right, its
 * highlight slides and its rows glide, the white balance shift dot slides
 * between cells and the review's 原片 / LUT 成片 block slides. Callers set the
 * fields and call update() as before; onDraw compares what it is asked to
 * show with what it showed and animates from there. A key's frame is a full
 * redraw; animation frames redraw only the moving area and allocate nothing.
 * Frames run on a Handler only while something moves and the host says the
 * screen is steady; finishMotion() lands everything (shutter keys, mode
 * changes, pause). Never animated: shutter and focus feedback, the AF point,
 * the readouts, the histogram, the grid, the developing page and the photos.
 *
 * The histogram and the zoom bar update on their own (camera notifications)
 * and redraw only their own box (histogramChanged, zoomChanged). */
final class PhotoHud extends View {
    /** Whether animations may run right now (no capture, no preview
     * transition, not leaving). Asked on every frame; null: always. */
    interface Steady {boolean steady();}
    Steady steady;
    /** Names this overlay in the motion diagnostics. */
    String screen="capture";
    private final PanelMotion motion=new PanelMotion();
    private final PanelMotion.Layout layout=new PanelMotion.Layout();
    private final Handler frames=new Handler();
    private boolean ticking,probe;
    private int probeFrameAllocs;
    /** Tests drive the clock and the frames themselves: uptime in ms, or -1. */
    long testClock=-1;
    private final Rect clip=new Rect(),moving=new Rect();
    private final Runnable tick=new Runnable(){public void run(){
        ticking=false;
        if(!drivable()||steady!=null&&!steady.steady()){finishMotion();return;}
        if(motionFrame(moving,SystemClock.uptimeMillis()))invalidate(moving);else invalidate();
    }};
    private final Runnable report=new Runnable(){public void run(){
        String run="kind="+PanelMotion.KINDS[motion.lastKind]+" frames="+motion.lastFrames+" avg_ms="+motion.lastAverage+" max_ms="+motion.lastMax+" full_ms="+motion.lastFull;
        android.util.Log.i("LutUI","motion_settled screen="+screen+" "+run+(probe?" frame_allocs="+probeFrameAllocs:""));
        probeFrameAllocs=0;
        // Motion switched itself off for this session: say so in the journal at once.
        if(motion.takeDegraded()){
            android.util.Log.w("LutUI","motion_degraded screen="+screen+" "+run);
            SupportDiagnostics.event("ui_motion_degraded","screen="+screen+" last_"+run+" "+motion.summary());
        }
    }};
    /** 界面动效 off: every change is drawn at once and no frame is scheduled. */
    void motion(boolean enabled){motion.enabled(enabled);if(!enabled)finishMotion();}
    /** Lands every animation and removes the frame timer. Cheap when nothing moves. */
    void finishMotion(){frames.removeCallbacks(tick);ticking=false;if(motion.finish())invalidate();}
    boolean motionActive(){return motion.active();}
    boolean motionDegraded(){return motion.degraded();}
    /** Writes this session's motion statistics to the diagnostic journal
     * (one line, only when something was animated) and starts them again. */
    void logMotion(){
        if(!motion.hasRuns())return;
        SupportDiagnostics.event("ui_motion","screen="+screen+" "+motion.summary());motion.resetStatistics();
    }
    /** Test builds: count onDraw allocations in animation frames and the
     * frame that settles them (logcat motion_settled frame_allocs=). */
    void probeAllocations(){probe=true;Debug.startAllocCounting();}
    int takeFrameAllocations(){int n=probeFrameAllocs;probeFrameAllocs=0;return n;}
    private boolean drivable(){return attached&&getVisibility()==VISIBLE&&getWindowVisibility()==VISIBLE;}
    /** The frame to draw at now: true with the area to redraw while things
     * are in flight, false for a full redraw. The frame that settles is a
     * full one: partial frames clip anti-aliased shapes under and beside the
     * card (grid lines, chips), and the picture at rest must not depend on
     * that. */
    boolean motionFrame(Rect out,long now){return motion.movingAt(now)&&motionDirty(out);}
    /** The area an animation frame redraws, in view pixels. False: nothing moves. */
    boolean motionDirty(Rect out){
        float scale=getHeight()/480f;
        if(scale<=0||!motion.dirty())return false;
        float sx=scale/pixelAspect;
        out.set((int)Math.floor(motion.dirtyLeft*sx)-1,(int)Math.floor(motion.dirtyTop*scale)-1,(int)Math.ceil(motion.dirtyRight*sx)+1,(int)Math.ceil(motion.dirtyBottom*scale)+1);
        return true;
    }
    private static final String[] PROCESSING_LABELS={"拍摄","显影","调色","保存"};
    String mode="loading",name="LUT Camera",detail=I18n.t("正在准备拍摄"),footer="",progress="",tag="";
    CaptureProgress.Stage processingStage=CaptureProgress.Stage.CAPTURE;
    /** Start-up step under way and their number, shown as segments; 0 hides them. */
    private int loadingStep,loadingSteps;
    void loading(String text,int step,int steps){
        detail=text;loadingStep=step;loadingSteps=steps;progress=I18n.f("第 %d 步，共 %d 步",step,steps);update();
    }
    boolean liveInfoVisible=true;
    String liveExposure="",liveCompensation="+0.0 EV",qualityLabel="",liveMode="P",liveFocusMode="",liveIso="",liveWhiteBalance="";
    /** Active white balance shift ("A2 G1") over the WB readout; empty at 0,0. */
    String liveWhiteBalanceShift="";
    /** White balance shift grid {ab, gm, abMin, abMax, gmMin, gmMax} while it
     * is open, drawn in place of the list; null otherwise. */
    int[] shiftGrid;
    boolean liveKelvin;
    WhiteBalanceKelvin.Range kelvinRange;
    int kelvinValue;
    String kelvinPanelText="";
    private final Rect kelvinDirty=new Rect(),kelvinReadoutDirty=new Rect();

    /** A detent only changes the card's value/marker and the WB readout. */
    void kelvinChanged(){
        if(kelvinDirty.isEmpty()){invalidate();return;}
        invalidate(kelvinDirty);
        if(liveInfoVisible)invalidate(kelvinReadoutDirty);
    }
    boolean kelvinDirty(Rect out){
        if(kelvinDirty.isEmpty())return false;
        out.set(kelvinDirty);
        return true;
    }
    /** Viewfinder list: ISO/WB choices or focus settings. Null when closed. */
    String panelTitle;String[] panelRows,panelValues;int panelSelected;String panelHint="";
    /** Quick Capture (极速抓拍) corner status dot state; STATUS_OFF hides it. */
    int quickCaptureStatus=QuickCaptureMode.STATUS_OFF;
    private final Rect quickDotDirty=new Rect();
    void setQuickCaptureStatus(int status){
        if(quickCaptureStatus==status)return;
        boolean layoutChanged=quickCaptureStatus==QuickCaptureMode.STATUS_OFF||status==QuickCaptureMode.STATUS_OFF;
        quickCaptureStatus=status;
        if(layoutChanged||quickDotDirty.isEmpty()||!mode.equals("live"))invalidate();
        else invalidate(quickDotDirty);
    }
    /** Gallery only: the panel also draws outside live view (delete confirmation). */
    boolean reviewPanel;
    /** Background card write of a released shot ("写入中"), empty when none. */
    String writing="";
    /** Focus magnification (MF Assist / DMF) HUD state; preformatted off onDraw. */
    boolean focusMagActive;
    int focusMagX,focusMagY;
    /** Half the magnified window in Sony's -1000..1000 frame space. */
    float focusMagHalfWidth,focusMagHalfHeight;
    String focusMagLabel="",focusMagHint="";
    private final float[] focusMagBox=new float[4];
    /** Flexible-spot AF point in Sony's -1000..1000 frame coordinates. */
    FocusTarget afTarget;
    boolean afEditing;
    /** Composition guides over the capture frame, in both DISP states. */
    CompositionGrid grid=CompositionGrid.OFF;
    float captureAspect=1.5f,developedAspect=1.5f;
    private final Rect videoRect=new Rect();

    void videoRect(int left,int top,int right,int bottom){
        videoRect.set(left,top,right,bottom);
        invalidate();
    }
    /** Focus confirmation: 0 none, 1 in focus (green), 2 missed. Frames
     * are Sony-reported in-focus AF frames in -1000..1000 frame space. */
    static final int FOCUS_NONE=0,FOCUS_LOCKED=1,FOCUS_FAILED=2;
    static final int GREEN=0xff4cd964;
    int focusState;java.util.List<int[]> focusFrames=new java.util.ArrayList<int[]>();
    /** Luminance histograms: Sony's live analysis (before the LUT) and the
     * review image on screen (graded or original). Drawn at the lower left,
     * above the hint row, while the setting is on and information is shown. */
    boolean histogramEnabled;
    final LumaHistogram liveHistogram=new LumaHistogram(),reviewHistogram=new LumaHistogram();
    private final RectF histogramBox=new RectF();private final Rect histogramDirty=new Rect();
    /** Redraws only the histogram box once it has been drawn. */
    void histogramChanged(){if(histogramDirty.isEmpty())invalidate();else invalidate(histogramDirty);}
    CaptureReadout readout=new CaptureReadout();
    /** Live zoom: focal length and lens position from ZoomTelemetry. Shown
     * on the right edge while the lens moves and briefly after; not while a
     * list card, the shift grid or the session's settings notice uses that
     * side, nor while a card moves. */
    final ZoomGauge zoom=new ZoomGauge();
    private final Rect zoomDirty=new Rect();
    /** The gauge changed (UI thread): redraws the zoom bar's box only, and
     * only where the last draw had room for it. */
    void zoomChanged(){
        removeCallbacks(zoomExpired);
        if(zoomDirty.isEmpty())return;
        invalidate(zoomDirty);
        if(zoom.known())postDelayed(zoomExpired,Math.max(16,zoom.hideAt()-SystemClock.uptimeMillis()+16));
    }
    /** The view-pixel box the zoom bar redraws; false when it has no room
     * in the last draw. For tests and the frame clock. */
    boolean zoomDirty(Rect out){if(zoomDirty.isEmpty())return false;out.set(zoomDirty);return true;}
    private final Runnable zoomExpired=new Runnable(){public void run(){
        long now=SystemClock.uptimeMillis();
        if(zoom.visible(now))postDelayed(this,Math.max(16,zoom.hideAt()-now+16));
        else if(!zoomDirty.isEmpty())invalidate(zoomDirty);
    }};
    String liveShortcut="";
    private String liveHint="",settingsNotice="",settingsNoticeFooter="";
    /** Footer under a notice of settings the session adjusted. */
    static final String SETTINGS_NOTICE_FOOTER="仅本次拍摄生效，退出后恢复";
    private final Runnable clearSettingsNotice=new Runnable(){public void run(){settingsNotice="";invalidate();}};
    void showSettingsNotice(String text){showSettingsNotice(text,I18n.t(SETTINGS_NOTICE_FOOTER));}
    /** footer "" for a notice that only explains (拍摄底色 跟随相机, PP hint). */
    void showSettingsNotice(String text,String footer){settingsNotice=text;settingsNoticeFooter=footer==null?"":footer;removeCallbacks(clearSettingsNotice);postDelayed(clearSettingsNotice,10000);invalidate();}
    private boolean attached;
    private final DevelopingPreview developingPreview=new DevelopingPreview();
    private boolean animationQueued,imageDirty,wasMoving,fullFramePending=true,lutGrading,lutGradingDeferred;
    private String lastMode="";
    private long lastDevelopFrameAt,developFrames,developCpuNs,developMaxNs,developShot;
    void beginDeveloping(long shot,boolean enabled){
        endDeveloping();developedAspect=captureAspect;developingPreview.begin(shot,enabled);developShot=shot;
        developFrames=developCpuNs=developMaxNs=0;
    }
    void sourceDeveloping(long shot,DevelopingPreview.Source source){
        if(developingPreview.source(shot,source,SystemClock.uptimeMillis())){imageDirty=true;update();}
    }
    void gradedDeveloping(long shot,Bitmap bitmap){
        if(developingPreview.graded(shot,bitmap,SystemClock.uptimeMillis())){
            lutGrading=false;lutGradingDeferred=false;imageDirty=true;update();
        }
    }
    /** Pause periodic processing/developing redraws while native LUT workers
     * saturate the CPU; keep the current static frame on screen until grading
     * finishes. Only the elapsed time goes on ({@link #gradingProgress}). */
    void setLutGrading(boolean grading){
        if(lutGrading==grading)return;
        lutGrading=grading;
        if(grading){
            developingPreview.pause();
            if(processingVisible()&&(fullFramePending||imageDirty||animationQueued)){
                if(fullFramePending||getHeight()==0)invalidate();
                else{
                    int top=(int)((imageDirty||wasMoving?76:390)*getHeight()/480f);
                    invalidate(0,top,getWidth(),getHeight());
                }
                fullFramePending=false;imageDirty=false;
            }
            stopAnimation();
        }else{
            developingPreview.resume();
            boolean deferred=lutGradingDeferred;lutGradingDeferred=false;
            if((deferred||imageDirty||fullFramePending)&&processingVisible())requestDevelopFrame();
        }
    }
    private static final int PROGRESS_RIGHT=28,PROGRESS_Y=409;
    private static float progressSize(){return UiText.size(17);}
    /** The elapsed time's own box in view pixels, set by gradingProgress. */
    final Rect progressDirty=new Rect();
    /** The elapsed time during LUT grading: redraws its own box, neither the
     * photo nor the stage line. */
    void gradingProgress(String value){
        if(!lutGrading||!mode.equals("processing")||value.equals(progress)||getHeight()==0)return;
        float scale=getHeight()/480f,sx=scale/pixelAspect,w=getWidth()/sx;
        p.setTextSize(progressSize());
        float width=Math.max(p.measureText(progress),p.measureText(value));
        progress=value;
        progressDirty.set((int)Math.floor((w-PROGRESS_RIGHT-width-3)*sx),(int)Math.floor((PROGRESS_Y-progressSize()-3)*scale),
            (int)Math.ceil((w-PROGRESS_RIGHT+3)*sx),(int)Math.ceil((PROGRESS_Y+7)*scale));
        invalidate(progressDirty);
    }
    void endDeveloping(){
        lutGrading=false;lutGradingDeferred=false;
        stopAnimation();
        if(developFrames>0)android.util.Log.i("LutUI","develop_render shot="+developShot+" frames="+developFrames
                +" cpu_ms="+(developCpuNs/1000000.0)+" max_wall_ms="+(developMaxNs/1000000.0)+" bytes="+developingPreview.bytes());
        developFrames=0;developingPreview.end();fullFramePending=true;
    }
    private void stopAnimation(){removeCallbacks(animateDeveloping);animationQueued=false;lastDevelopFrameAt=0;wasMoving=false;}
    private boolean processingVisible(){return attached&&getVisibility()==VISIBLE&&getWindowVisibility()==VISIBLE&&mode.equals("processing");}
    private void requestDevelopFrame(){
        if(lutGrading){lutGradingDeferred=true;stopAnimation();return;}
        if(animationQueued||!processingVisible())return;
        animationQueued=true;postDelayed(animateDeveloping,Math.max(0,DevelopTimeline.FRAME_MS-(SystemClock.uptimeMillis()-lastDevelopFrameAt)));
    }
    private final RectF frame=new RectF();
    /** Draw-time scratch: no allocation per rounded box on API 10. */
    private final RectF box=new RectF(),shiftBox=new RectF();
    private LinearGradient abGradient,gmGradient;
    private RectF box(float l,float t,float r,float b){box.set(l,t,r,b);return box;}
    private final Runnable clearLiveHint=new Runnable(){public void run(){hideLiveHint();}};
    private final Runnable animateDeveloping=new Runnable(){public void run(){
        animationQueued=false;if(!processingVisible())return;
        lastDevelopFrameAt=SystemClock.uptimeMillis();
        boolean moving=developingPreview.moving(lastDevelopFrameAt);
        if(fullFramePending||getHeight()==0)invalidate();
        else{
            // Keep the static negative intact while the capture worker runs
            // LUT. Clock/stage ticks only damage the controls below the photo.
            int top=(int)((imageDirty||moving||wasMoving?76:390)*getHeight()/480f);
            invalidate(0,top,getWidth(),getHeight());
        }
        fullFramePending=false;imageDirty=false;wasMoving=moving;
        if(moving)requestDevelopFrame();
    }};
    /** Review: whether an original exists to compare against. */
    boolean hasOriginal=true;
    /** Enlarged playback: clean screen with only the zoom readout and edge arrows. */
    boolean reviewZoom;int panEdges;String zoomLabel="",zoomHint="";
    boolean original;float pixelAspect=1;private final Paint p=new Paint(3);
    PhotoHud(Context context){super(context);p.setTypeface(UiFont.get(context));
        // The outlined viewfinder text sets round joins; set here as well, so the
        // AF and focus frames have the same corners in the first draw as in every later one.
        p.setStrokeJoin(Paint.Join.ROUND);}
    void update(){
        if(grid!=linesOf||captureAspect!=linesAspect){
            linesOf=grid;linesAspect=captureAspect;gridLines=grid.lines(captureAspect);
        }
        if(!mode.equals(lastMode)){fullFramePending=true;lastMode=mode;finishMotion();}
        if(processingVisible())requestDevelopFrame();
        else{stopAnimation();invalidate();}
    }
    void showLiveHint(String value){showPersistentLiveHint(value);postDelayed(clearLiveHint,3000);}
    void showPersistentLiveHint(String value){removeCallbacks(clearLiveHint);liveHint=value;invalidate();}
    void hideLiveHint(){removeCallbacks(clearLiveHint);liveHint="";invalidate();}
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();attached=true;fullFramePending=true;update();}
    @Override protected void onVisibilityChanged(View changed,int visibility){super.onVisibilityChanged(changed,visibility);if(changed==this){fullFramePending=true;finishMotion();update();}}
    @Override protected void onWindowVisibilityChanged(int visibility){super.onWindowVisibilityChanged(visibility);fullFramePending=true;finishMotion();update();}
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){super.onSizeChanged(w,h,oldw,oldh);fullFramePending=true;update();}
    @Override protected void onDetachedFromWindow(){attached=false;endDeveloping();finishMotion();frames.removeCallbacks(report);removeCallbacks(clearLiveHint);removeCallbacks(zoomExpired);super.onDetachedFromWindow();}
    /** The hint row's top: the chip ends above the exposure readouts. */
    private static float hintTop(){return UiText.pick(390,378);}
    private void chip(Canvas c,String value,float x,float y,float maxWidth,float standard,boolean alignRight){
        float size=fits.size(p,value,maxWidth-20,standard);
        String label=fit(value,maxWidth-20,size);float width=p.measureText(label)+20;
        float left=alignRight?x-width:x;
        p.setColor(0x900d1114);c.drawRoundRect(box(left,y,left+width,y+at(32,38)),5,5,p);
        text(c,label,left+10,y+at(22,27),size,CameraPage.TEXT);
    }
    // Readout texts are rebuilt only when their numbers change, not per frame.
    private int batteryShown=-2,shutterNumeratorShown=-1,shutterDenominatorShown=-1,apertureShown=-1,autoIsoShown=-1;
    private String batteryText="--%",shutterText="--",apertureText="F--",isoText="ISO AUTO";
    private void readouts(){
        CaptureReadout r=readout;
        if(r.shutterNumerator!=shutterNumeratorShown||r.shutterDenominator!=shutterDenominatorShown){
            shutterNumeratorShown=r.shutterNumerator;shutterDenominatorShown=r.shutterDenominator;shutterText=r.shutterText();}
        if(r.aperture!=apertureShown){apertureShown=r.aperture;apertureText=r.apertureText();}
        if(r.autoIso!=autoIsoShown){autoIsoShown=r.autoIso;isoText=r.isoText();}
    }
    private void battery(Canvas c,float x,float y){
        int color=readout.battery>=0&&readout.battery<=15?CameraPage.ERROR:CameraPage.TEXT;
        p.setStyle(Paint.Style.FILL);p.setColor(0xc0000000);c.drawRect(x-2,y-2,x+29,y+15,p);
        p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.5f);
        c.drawRect(x,y,x+24,y+13,p);p.setStyle(Paint.Style.FILL);c.drawRect(x+24,y+4,x+27,y+9,p);
        if(readout.battery>0)c.drawRect(x+3,y+3,x+3+18*readout.battery/100f,y+10,p);
        if(readout.battery!=batteryShown){batteryShown=readout.battery;batteryText=readout.battery<0?"--%":readout.battery+"%";}
        String label=batteryText;
        text(c,label,x+35,y+at(13,14),size(17),color);
        if(readout.charging)text(c,"+",x-12,y+13,16,CameraPage.ACCENT);
    }
    /** Drawing inside the list card: one fill pass per text (the card is
     * dark, the outline is only for text on the bare viewfinder), faded with
     * the entering card. */
    private boolean card;private int cardAlpha=255;
    private int faded(int color){return UiDraw.alpha(color,cardAlpha);}
    private void label(Canvas c,String value,float x,float y,float size,int color,Paint.Align align){
        p.setTextAlign(align);p.setTextSize(size);
        if(card){p.setStyle(Paint.Style.FILL);p.setColor(faded(color));c.drawText(value,x,y,p);return;}
        if(mode.equals("live")){
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2.5f);p.setStrokeJoin(Paint.Join.ROUND);p.setColor(0xe0000000);
            c.drawText(value,x,y,p);p.setStyle(Paint.Style.FILL);
        }
        p.setColor(color);c.drawText(value,x,y,p);
    }
    // Sizes and lines below are those of 字体大小 标准; size() and at() give 大.
    private void text(Canvas c,String value,float x,float y,float size,int color){label(c,value,x,y,size,color,Paint.Align.LEFT);}
    private void right(Canvas c,String value,float x,float y,float size,int color){label(c,value,x,y,size,color,Paint.Align.RIGHT);}
    private void center(Canvas c,String value,float x,float y,float size,int color){label(c,value,x,y,size,color,Paint.Align.CENTER);}
    private static float size(float standard){return UiText.size(standard);}
    private static float at(float standard,float big){return UiText.pick(standard,big);}
    /** One text cut to a width, at the size 字体大小 gives it (UiDraw.Fit.size). */
    private void line(Canvas c,String value,float x,float y,float width,float standard,int color,Paint.Align align){
        float size=fits.size(p,value,width,standard);label(c,fit(value,width,size),x,y,size,color,align);
    }
    private void text(Canvas c,String value,float x,float y,float width,float standard,int color){line(c,value,x,y,width,standard,color,Paint.Align.LEFT);}
    private void right(Canvas c,String value,float x,float y,float width,float standard,int color){line(c,value,x,y,width,standard,color,Paint.Align.RIGHT);}
    private void center(Canvas c,String value,float x,float y,float width,float standard,int color){line(c,value,x,y,width,standard,color,Paint.Align.CENTER);}
    /** One segment per step, equal widths: which step, not how much time. */
    private void loadingBar(Canvas c,float w){
        float gap=6,width=(w-56-gap*(loadingSteps-1))/loadingSteps;
        p.setStyle(Paint.Style.FILL);
        for(int i=0;i<loadingSteps;i++){
            float x=28+i*(width+gap);
            p.setColor(i<loadingStep?CameraPage.ACCENT:CameraPage.LINE);c.drawRect(x,212,x+width,218,p);
        }
    }
    private final UiDraw.Fit fits=new UiDraw.Fit();
    /** Shortened once and reused while the text stays (UiDraw.Fit). */
    private String fit(String s,float width,float size){return fits.fit(p,s,width,size);}
    private void developing(Canvas c,float w){
        float center=w/2,fw=ViewfinderGeometry.fitWidth(Math.min(450,w-96),300,developedAspect);
        float fh=fw/developedAspect,left=center-fw/2,top=77+(300-fh)/2;
        frame.set(left,top,left+fw,top+fh);
        p.setStyle(Paint.Style.FILL);p.setColor(0xff101518);c.drawRect(frame,p);
        if(developingPreview.hasSource()&&!c.quickReject(frame,Canvas.EdgeType.BW)){
            long wall=System.nanoTime(),cpu=android.os.Debug.threadCpuTimeNanos();
            try{developingPreview.draw(c,frame,SystemClock.uptimeMillis());}
            catch(RuntimeException e){android.util.Log.w("LutUI","develop_draw_disabled",e);stopAnimation();developingPreview.end();}
            catch(OutOfMemoryError e){android.util.Log.w("LutUI","develop_draw_disabled",e);stopAnimation();developingPreview.end();}
            developCpuNs+=android.os.Debug.threadCpuTimeNanos()-cpu;
            developMaxNs=Math.max(developMaxNs,System.nanoTime()-wall);developFrames++;
        }
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);p.setColor(0xff3c3b36);c.drawRect(frame,p);p.setStyle(Paint.Style.FILL);
        center(c,detail,center,409,w-at(96,220),18,CameraPage.TEXT);
        int active=processingStage.ordinal();float track=Math.min(330,w-128),start=center-track/2,step=track/3,y=434;
        p.setStrokeWidth(1);p.setColor(CameraPage.LINE);c.drawLine(start,y,start+track,y,p);
        if(active>0){p.setColor(CameraPage.ACCENT);c.drawLine(start,y,start+step*active,y,p);}
        for(int i=0;i<4;i++){
            float x=start+step*i;boolean passed=i<=active;
            p.setColor(passed?CameraPage.ACCENT:CameraPage.LINE);c.drawCircle(x,y,i==active?4:2.5f,p);
            center(c,I18n.t(PROCESSING_LABELS[i]),x,at(460,462),size(13),passed?CameraPage.TEXT:CameraPage.MUTED);
        }
        right(c,progress,w-PROGRESS_RIGHT,PROGRESS_Y,progressSize(),CameraPage.ACCENT);
    }
    private final RectF imageBox=new RectF(),videoBox=new RectF();
    private RectF imageFrame(float w){
        RectF video=videoFrame(w);
        float ratio=captureAspect;
        if(ViewfinderGeometry.matchesAspect(video.width(),video.height(),ratio))return video;
        float iw=ViewfinderGeometry.fitWidth(video.width(),video.height(),ratio),h=iw/ratio;
        imageBox.set(video.centerX()-iw/2,video.centerY()-h/2,video.centerX()+iw/2,video.centerY()+h/2);
        return imageBox;
    }
    private RectF videoFrame(float w){
        if(!videoRect.isEmpty()&&videoRect.left>=0&&videoRect.top>=0
                &&videoRect.right<=getWidth()&&videoRect.bottom<=getHeight()){
            float sx=w/getWidth(),sy=480f/getHeight();
            videoBox.set(videoRect.left*sx,videoRect.top*sy,videoRect.right*sx,videoRect.bottom*sy);
        }else{
            float iw=ViewfinderGeometry.fitWidth(w,480,captureAspect),h=iw/captureAspect;
            videoBox.set((w-iw)/2,(480-h)/2,(w+iw)/2,(480+h)/2);
        }
        return videoBox;
    }
    private CompositionGrid linesOf;
    private float linesAspect;
    private float[][] gridLines=new float[0][];
    /** Thin light lines with a dark edge so they read on bright and dark scenes. */
    private void grid(Canvas c,float w){
        float[][] lines=gridLines;if(lines.length==0)return;
        RectF f=imageFrame(w);
        p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.BUTT);
        for(int pass=0;pass<2;pass++){
            p.setStrokeWidth(pass==0?3:1.2f);p.setColor(pass==0?0x50000000:0xb0ffffff);
            for(int i=0;i<lines.length;i++){float[] l=lines[i];c.drawLine(f.left+l[0]*f.width(),f.top+l[1]*f.height(),f.left+l[2]*f.width(),f.top+l[3]*f.height(),p);}
        }
        p.setStyle(Paint.Style.FILL);
    }
    private void afPoint(Canvas c,float w){
        RectF f=videoFrame(w);
        float l=ViewfinderGeometry.focusCoordinate(f.left,f.width(),afTarget.left(f.width()));
        float t=ViewfinderGeometry.focusCoordinate(f.top,f.height(),afTarget.top(f.height()));
        float r=ViewfinderGeometry.focusCoordinate(f.left,f.width(),afTarget.right(f.width()));
        float b=ViewfinderGeometry.focusCoordinate(f.top,f.height(),afTarget.bottom(f.height()));
        int save=c.save();c.clipRect(f);
        p.setStyle(Paint.Style.STROKE);
        if(afTarget.range()){
            // Multi's coverage: four thin corner marks like Sony's own AF
            // area, so the scene inside stays clear. It stays white: Sony's
            // in-focus frames inside it are the confirmation, drawn by
            // focusConfirmation.
            float a=rangeCornerArm(r-l,b-t);
            float[] q=rangeCorners;
            corner(q,0,l,t,a,a);corner(q,8,r,t,-a,a);corner(q,16,l,b,a,-a);corner(q,24,r,b,-a,-a);
            p.setStrokeCap(Paint.Cap.SQUARE);
            p.setStrokeWidth(4);p.setColor(0x90000000);c.drawLines(q,p);
            p.setStrokeWidth(2);p.setColor(afEditing?CameraPage.ACCENT:Color.WHITE);c.drawLines(q,p);
            p.setStrokeCap(Paint.Cap.BUTT);
        }else{
            p.setStrokeWidth(afEditing?3:2);
            p.setColor(0xc0000000);c.drawRect(l-1,t-1,r+1,b+1,p);
            p.setColor(afEditing?CameraPage.ACCENT:focusState==FOCUS_LOCKED?GREEN:Color.WHITE);
            c.drawRect(l,t,r,b,p);
        }
        p.setStyle(Paint.Style.FILL);c.restoreToCount(save);
    }
    private final float[] rangeCorners=new float[32];
    /** Corner mark length: 15% of the shorter side, 6 to 24 px, never more
     * than half a side so opposite marks do not meet. */
    static float rangeCornerArm(float width,float height){
        float side=Math.min(Math.abs(width),Math.abs(height));
        return Math.min(side/2,Math.max(6,Math.min(24,side*.15f)));
    }
    /** One L: a horizontal and a vertical arm from (x,y), dx/dy pointing inward. */
    private static void corner(float[] q,int i,float x,float y,float dx,float dy){
        q[i]=x;q[i+1]=y;q[i+2]=x+dx;q[i+3]=y;
        q[i+4]=x;q[i+5]=y;q[i+6]=x;q[i+7]=y+dy;
    }
    /** Quick Capture (极速抓拍) corner status dot: red=grading, yellow=saving/rearming, green=ready.
     * Drawn in both normal and DISP-clean live view; allocates nothing in onDraw. */
    private void quickCaptureDot(Canvas c,float w,float scale){
        int color=QuickCaptureMode.dotColor(quickCaptureStatus);
        if(color==0){quickDotDirty.setEmpty();return;}
        float cx=w-22,cy=24,r=7.5f,pad=11f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xc8000000);c.drawCircle(cx,cy,r+2f,p);
        p.setColor(color);c.drawCircle(cx,cy,r,p);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1f);p.setColor(0x66ffffff);c.drawCircle(cx,cy,r,p);
        p.setStyle(Paint.Style.FILL);
        float sx=scale/pixelAspect;
        quickDotDirty.set((int)Math.floor((cx-pad)*sx)-1,(int)Math.floor((cy-pad)*scale)-1,
            (int)Math.ceil((cx+pad)*sx)+1,(int)Math.ceil((cy+pad)*scale)+1);
    }
    /** Sony-style MF Assist corner minimap and magnification ratio badge.
     * Allocates nothing during onDraw. */
    private void focusMagnifier(Canvas c,float w){
        float mw=100f,mh=Math.round(mw/Math.max(1f,captureAspect));
        float mr=w-16f,ml=mr-mw,mb=420f,mt=mb-mh;
        p.setStyle(Paint.Style.FILL);p.setColor(0xa80d1114);
        c.drawRect(ml,mt,mr,mb,p);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.5f);p.setColor(0x90ffffff);
        c.drawRect(ml,mt,mr,mb,p);
        FocusMagnifier.minimapBox(focusMagX,focusMagY,focusMagHalfWidth,focusMagHalfHeight,focusMagBox);
        float bl=ml+focusMagBox[0]*mw,bt=mt+focusMagBox[1]*mh;
        float br=ml+focusMagBox[2]*mw,bb=mt+focusMagBox[3]*mh;
        p.setStyle(Paint.Style.FILL);p.setColor(0x38e29a3b);
        c.drawRect(bl,bt,br,bb,p);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2f);p.setColor(CameraPage.ACCENT);
        c.drawRect(bl,bt,br,bb,p);
        p.setStyle(Paint.Style.FILL);
        if(focusMagLabel.length()>0)right(c,focusMagLabel,mr,mt-8f,size(18),CameraPage.ACCENT);
        if(liveInfoVisible&&focusMagHint.length()>0)chip(c,focusMagHint,12,hintTop(),ml-24,15,false);
    }
    /** Sony-style confirmation: green frames where the camera focused and a
     * green dot at the lower left; a miss says so in the same place. */
    private void focusConfirmation(Canvas c,float w){
        if(focusState==FOCUS_LOCKED){
            RectF f=videoFrame(w);
            int save=c.save();c.clipRect(f);
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2);
            // A single focus target is itself the confirmation (it turns
            // green); a range layer (multi's outline) is not, so Sony's
            // in-focus frames are drawn inside it.
            boolean frames=afTarget==null||afTarget.range();
            for(int i=0;frames&&i<focusFrames.size();i++){int[] r=focusFrames.get(i);
                float l=ViewfinderGeometry.focusCoordinate(f.left,f.width(),r[0]);
                float t=ViewfinderGeometry.focusCoordinate(f.top,f.height(),r[1]);
                float rr=ViewfinderGeometry.focusCoordinate(f.left,f.width(),r[2]);
                float b=ViewfinderGeometry.focusCoordinate(f.top,f.height(),r[3]);
                p.setColor(0xc0000000);c.drawRect(l-1,t-1,rr+1,b+1,p);
                p.setColor(GREEN);c.drawRect(l,t,rr,b,p);
            }
            p.setStyle(Paint.Style.FILL);c.restoreToCount(save);
            p.setColor(0xc0000000);c.drawCircle(26,428,11,p);
            p.setColor(GREEN);c.drawCircle(26,428,9,p);
        }else if(focusState==FOCUS_FAILED){
            // 大: above the hint row, which would cover it.
            chip(c,I18n.t("对焦失败"),12,at(412,liveHint.length()>0||liveInfoVisible&&liveShortcut.length()>0?hintTop()-42:402),at(112,170),16,false);
        }
    }
    /** Lower left, clear of the hint chip (y 390) and focus marks (y 412+). */
    private void histogram(Canvas c,LumaHistogram h,float left,float bottom,float scale){
        if(!histogramEnabled||!h.valid())return;
        float top=bottom-HistogramGraphics.HEIGHT;
        HistogramGraphics.draw(c,p,histogramBox,h,left,top);
        float sx=scale/pixelAspect;
        histogramDirty.set((int)Math.floor(left*sx)-2,(int)Math.floor(top*scale)-2,
            (int)Math.ceil((left+HistogramGraphics.WIDTH)*sx)+2,(int)Math.ceil(bottom*scale)+2);
    }
    static final float ZOOM_TOP=150,ZOOM_BOTTOM=330;
    /** Live zoom: focal length above a T/W bar on the right edge, like the
     * camera's own finder. The label is the gauge's cached text: no
     * allocation per frame. */
    private void zoomBar(Canvas c,float w,long now,float scale){
        float x=w-40,top=ZOOM_TOP,bottom=ZOOM_BOTTOM;
        // The box the bar can ever cover: the label (up to "1200mm" at 20 px)
        // above, W below.
        float sx=scale/pixelAspect;
        zoomDirty.set((int)Math.floor((x-48)*sx)-2,(int)Math.floor((top-at(42,52))*scale)-2,
            Math.min(getWidth(),(int)Math.ceil((x+48)*sx)+2),(int)Math.ceil((bottom+at(22,28))*scale)+2);
        if(!zoom.visible(now))return;
        p.setStyle(Paint.Style.FILL);p.setColor(0x70000000);
        c.drawRect(x-3,top-3,x+3,bottom+3,p);
        int fraction=zoom.fraction();
        if(fraction>=0){
            float y=bottom-(bottom-top)*fraction/1000f;
            p.setColor(CameraPage.ACCENT);c.drawRect(x-2,y,x+2,bottom,p);
            c.drawCircle(x,y,3.5f,p);
        }
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);p.setColor(0x90ffffff);
        c.drawLine(x,top,x,bottom,p);
        p.setStyle(Paint.Style.FILL);
        String label=zoom.label();
        if(label.length()>0)center(c,label,x,top-at(20,24),size(20),CameraPage.TEXT);
        center(c,"T",x,top-5,size(13),CameraPage.MUTED);
        center(c,"W",x,bottom+at(16,20),size(13),CameraPage.MUTED);
    }
    /** Playback zoom: one arrow per screen edge that still hides photo. */
    private final Path arrowPath=new Path();
    private void panArrows(Canvas c,float w){
        if(panEdges==0)return;
        p.setStyle(Paint.Style.FILL);
        for(int pass=0;pass<2;pass++){
            p.setColor(pass==0?0x90000000:CameraPage.ACCENT);
            float size=pass==0?13:11;
            if((panEdges&ReviewZoom.EDGE_LEFT)!=0)arrow(c,24,240,-1,0,size);
            if((panEdges&ReviewZoom.EDGE_RIGHT)!=0)arrow(c,w-24,240,1,0,size);
            if((panEdges&ReviewZoom.EDGE_TOP)!=0)arrow(c,w/2,20,0,-1,size);
            if((panEdges&ReviewZoom.EDGE_BOTTOM)!=0)arrow(c,w/2,418,0,1,size);
        }
    }
    private void arrow(Canvas c,float x,float y,float dx,float dy,float size){
        float bx=x-dx*size*.6f,by=y-dy*size*.6f;
        Path path=arrowPath;path.rewind();path.moveTo(x+dx*size,y+dy*size);
        path.lineTo(bx+dy*size*.85f,by-dx*size*.85f);
        path.lineTo(bx-dy*size*.85f,by+dx*size*.85f);
        path.close();c.drawPath(path,p);
    }
    // The card's texts, cut to its width once per content, not per frame.
    private String[] rowsPrepared,valuesPrepared,rowText=new String[0],valueText=new String[0],valueFocusText=new String[0];
    private float[] rowSize=new float[0],valueSize=new float[0];private float titleSize,hintSize;private boolean largePrepared;
    private String titlePrepared,hintPrepared,titleText="",hintText="",positionText="",shiftText="";
    private float widthPrepared=-1;private int positionAt=-1,positionOf=-1,shiftAb=Integer.MIN_VALUE,shiftGm=Integer.MIN_VALUE;
    private void preparePanel(float pw){
        if(panelRows==rowsPrepared&&panelValues==valuesPrepared&&panelTitle==titlePrepared&&panelHint==hintPrepared&&pw==widthPrepared&&largePrepared==UiText.large())return;
        rowsPrepared=panelRows;valuesPrepared=panelValues;titlePrepared=panelTitle;hintPrepared=panelHint;widthPrepared=pw;largePrepared=UiText.large();
        int n=panelRows==null?0:panelRows.length;
        if(rowText.length!=n){rowText=new String[n];valueText=new String[n];valueFocusText=new String[n];rowSize=new float[n];valueSize=new float[n];}
        for(int i=0;i<n;i++){
            String value=panelValues==null?"":panelValues[i];
            float room=value.length()>0?pw*0.45f:pw-48;valueText[i]=valueFocusText[i]="";
            if(value.length()>0){
                // One size for the value with and without its arrows: moving the highlight never resizes it.
                String arrows="← "+value+" →";float size=valueSize[i]=fits.size(p,arrows,pw*0.5f,17);
                valueText[i]=fit(value,pw*0.5f,size);valueFocusText[i]=fit(arrows,pw*0.5f,size);
                // A short value leaves the rest of the row to its name.
                room=Math.max(room,pw-38-14-p.measureText(valueFocusText[i]));
            }
            rowSize[i]=fits.size(p,panelRows[i],room,18);rowText[i]=fit(panelRows[i],room,rowSize[i]);
        }
        String title=panelTitle==null?"":panelTitle;float titleRoom=pw-(largePrepared?32+70:32);
        titleSize=fits.size(p,title,titleRoom,17);titleText=fit(title,titleRoom,titleSize);
        hintSize=fits.size(p,panelHint,pw-32,14);hintText=panelHint.length()>0?fit(panelHint,pw-32,hintSize):"";
    }
    /** "3 / 12", as on the home screen. */
    private String position(int at,int of){if(at!=positionAt||of!=positionOf){positionAt=at;positionOf=of;positionText=(at+1)+" / "+of;}return positionText;}
    static final int CARD=0xe6181e22;
    /** The card behind a list or the shift grid: home screen panel colour, 90 % over the viewfinder. */
    private void cardBox(Canvas c,PanelMotion.Layout l){
        p.setStyle(Paint.Style.FILL);p.setColor(faded(CARD));c.drawRoundRect(box(l.left,l.top,l.right,l.bottom),PanelMotion.RADIUS,PanelMotion.RADIUS,p);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);p.setColor(faded(CameraPage.LINE));c.drawRoundRect(box(l.left+.5f,l.top+.5f,l.right-.5f,l.bottom-.5f),PanelMotion.RADIUS,PanelMotion.RADIUS,p);
        p.setStyle(Paint.Style.FILL);
    }
    /** A list card: ISO, white balance, shooting settings, options, delete confirmation. */
    private void panel(Canvas c){
        PanelMotion.Layout l=layout;int rows=panelRows.length,visible=l.visible,first=PanelMotion.windowStart(panelSelected,rows);
        float shift=motion.enterShift();
        c.save();if(shift!=0)c.translate(shift,0);
        card=true;cardAlpha=motion.enterAlpha();
        cardBox(c,l);
        text(c,titleText,l.left+16,l.top+at(30,34),titleSize,CameraPage.ACCENT);
        if(rows>visible)right(c,position(panelSelected,rows),l.right-16,l.top+at(30,34),size(14),CameraPage.MUTED);
        // Highlight and rows stay inside the rows' viewport while they slide.
        c.save();c.clipRect(l.left+2,l.rowsTop-2,l.right-2,l.rowsBottom);
        UiMotion.MorphRect f=motion.focus.current;
        if(rows>0)UiDraw.focus(c,p,box,f.x,f.y,f.width,f.height,f.radius,255,cardAlpha);
        float offset=motion.scroll();int extra=offset==0?0:(int)Math.ceil(Math.abs(offset)/PanelMotion.Layout.rowPitch());
        int from=Math.max(0,first-extra),to=Math.min(rows,first+visible+extra);
        for(int i=from;i<to;i++){
            float y=l.rowTop(i-first)+offset;if(y>=l.rowsBottom||y+PanelMotion.Layout.rowPitch()<=l.rowsTop-2)continue;
            boolean focus=i==panelSelected;
            text(c,rowText[i],l.left+20,y+at(25,30),rowSize[i],focus?CameraPage.TEXT:CameraPage.MUTED);
            String value=focus?valueFocusText[i]:valueText[i];
            if(value.length()>0)right(c,value,l.right-18,y+at(25,30),valueSize[i],focus?CameraPage.ACCENT:CameraPage.MUTED);
        }
        c.restore();
        if(hintText.length()>0)text(c,hintText,l.left+16,l.bottom-at(12,13),hintSize,CameraPage.MUTED);
        card=false;cardAlpha=255;c.restore();
    }
    /** Sony's A-B / G-M grid: G at the top, M at the bottom, B left, A right. */
    private void shiftPanel(Canvas c){
        PanelMotion.Layout l=layout;int ab=shiftGrid[0],gm=shiftGrid[1],abMin=shiftGrid[2],gmMin=shiftGrid[4];
        int cols=Math.max(1,shiftGrid[3]-abMin+1),rows=Math.max(1,shiftGrid[5]-gmMin+1);
        float cell=l.cell,gx=l.gridLeft,gy=l.gridTop,gw=l.gridRight-gx,gh=l.gridBottom-gy,shift=motion.enterShift();
        c.save();if(shift!=0)c.translate(shift,0);
        card=true;cardAlpha=motion.enterAlpha();
        cardBox(c,l);
        text(c,titleText,l.left+16,l.top+at(30,34),titleSize,CameraPage.ACCENT);
        RectF g=shiftBox;
        if(abGradient==null||g.left!=gx||g.top!=gy||g.right!=gx+gw||g.bottom!=gy+gh){
            // Built once per geometry, not on every key's redraw.
            g.set(gx,gy,gx+gw,gy+gh);
            abGradient=new LinearGradient(gx,0,gx+gw,0,0x803060ff,0x80ffa020,Shader.TileMode.CLAMP);
            gmGradient=new LinearGradient(0,gy,0,gy+gh,0x6040e060,0x60e040c0,Shader.TileMode.CLAMP);
        }
        p.setStyle(Paint.Style.FILL);p.setColor(faded(0xff000000));
        p.setShader(abGradient);c.drawRect(g,p);
        p.setShader(gmGradient);c.drawRect(g,p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);p.setColor(faded(0x40ffffff));
        for(int i=1;i<cols;i++)c.drawLine(gx+i*cell,gy,gx+i*cell,gy+gh,p);
        for(int i=1;i<rows;i++)c.drawLine(gx,gy+i*cell,gx+gw,gy+i*cell,p);
        p.setColor(faded(0xb0ffffff));
        float zx=l.cellX(0-abMin),zy=l.cellY(0-gmMin);
        c.drawLine(zx,gy,zx,gy+gh,p);c.drawLine(gx,zy,gx+gw,zy,p);
        p.setColor(faded(CameraPage.LINE));c.drawRect(g,p);
        // The dot where the animation has it (on its cell once settled).
        float mx=motion.cursorX(),my=motion.cursorY();
        p.setStyle(Paint.Style.FILL);p.setColor(faded(0xe0000000));c.drawCircle(mx,my,cell*.55f+2,p);
        p.setColor(faded(CameraPage.ACCENT));c.drawCircle(mx,my,cell*.55f,p);
        center(c,"G",gx+gw/2,gy-6,size(15),CameraPage.TEXT);center(c,"M",gx+gw/2,gy+gh+at(17,21),size(15),CameraPage.TEXT);
        right(c,"B",gx-8,gy+gh/2+6,size(15),CameraPage.TEXT);text(c,"A",gx+gw+8,gy+gh/2+6,size(15),CameraPage.TEXT);
        if(ab!=shiftAb||gm!=shiftGm){shiftAb=ab;shiftGm=gm;shiftText=new WhiteBalanceShift.Value(ab,gm).readout();}
        center(c,shiftText,(l.left+l.right)/2,gy+gh+at(46,52),size(17),CameraPage.TEXT);
        if(hintText.length()>0)text(c,hintText,l.left+16,l.bottom-at(12,13),hintSize,CameraPage.MUTED);
        card=false;cardAlpha=255;c.restore();
    }
    private void kelvinPanel(Canvas c){
        PanelMotion.Layout l=layout;
        c.save();c.translate(motion.enterShift(),0);
        card=true;cardAlpha=motion.enterAlpha();
        cardBox(c,l);
        text(c,I18n.t("色温"),l.left+16,l.top+at(30,34),size(17),CameraPage.TEXT);
        center(c,kelvinPanelText.length()>0?kelvinPanelText:"--",(l.left+l.right)/2,l.top+at(69,78),size(29),CameraPage.ACCENT);
        float left=l.left+18,right=l.right-18,y=l.top+at(91,102);
        p.setColor(faded(CameraPage.LINE));c.drawRect(left,y-1,right,y+1,p);
        if(kelvinValue>0){
            float fraction=(kelvinValue-kelvinRange.min)/(float)(kelvinRange.max-kelvinRange.min);
            p.setColor(faded(CameraPage.ACCENT));c.drawCircle(left+(right-left)*fraction,y,4,p);
        }
        text(c,kelvinRange.minLabel,left,y+at(21,25),size(14),CameraPage.MUTED);
        right(c,kelvinRange.maxLabel,right,y+at(21,25),size(14),CameraPage.MUTED);
        text(c,panelHint,l.left+16,l.bottom-at(35,40),at(100000,l.right-l.left-32),14,CameraPage.MUTED);
        text(c,I18n.t("● 确认 · MENU 取消"),l.left+16,l.bottom-at(13,14),at(100000,l.right-l.left-32),14,CameraPage.MUTED);
        card=false;cardAlpha=255;c.restore();
    }
    /** Review: 原片 | LUT 成片, an amber block under the one on screen. */
    private void compareSwitch(Canvas c){
        float x=PanelMotion.TOGGLE_X,y=PanelMotion.TOGGLE_Y,bw=PanelMotion.TOGGLE_WIDTH,bh=PanelMotion.TOGGLE_HEIGHT;
        int at=motion.toggle();float block=x+bw/2*at/UiMotion.PROGRESS_MAX;
        p.setStyle(Paint.Style.FILL);p.setColor(0xe0181e22);c.drawRoundRect(box(x,y,x+bw,y+bh),PanelMotion.RADIUS,PanelMotion.RADIUS,p);
        p.setColor(CameraPage.ACCENT);c.drawRoundRect(box(block,y,block+bw/2,y+bh),PanelMotion.RADIUS,PanelMotion.RADIUS,p);
        // Dark on the amber block, muted beside it; the colours follow the block.
        center(c,I18n.t("原片"),x+bw/4,y+at(24,25),at(100000,bw/2-8),16,UiMotion.color(CameraPage.BG,CameraPage.MUTED,at));
        center(c,I18n.t("LUT 成片"),x+bw*3/4,y+at(24,25),at(100000,bw/2-8),16,UiMotion.color(CameraPage.MUTED,CameraPage.BG,at));
    }
    private static boolean letter(char c){return c>='A'&&c<='Z'||c>='a'&&c<='z'||c>='0'&&c<='9';}
    /** The lines of an error page's text, up to six in 标准; draws them unless
     * c is null, and returns how many there are. */
    private int paragraphs(Canvas c,float width,float size,float top,float space){
        p.setTextSize(size);int line=0,most=UiText.large()?20:6;
        for(String paragraph:progress.split("\n",-1)){
            if(paragraph.length()==0){line++;continue;}
            while(paragraph.length()>0&&line<most){
                int count=p.breakText(paragraph,true,width,null);if(count<1)break;
                // English wraps at a space; Chinese keeps breaking anywhere, as before.
                if(I18n.english()&&count<paragraph.length()&&paragraph.charAt(count)!=' '){int gap=paragraph.lastIndexOf(' ',count-1);if(gap>0)count=gap+1;}
                // Never inside a word such as LUT.
                if(count<paragraph.length()&&letter(paragraph.charAt(count))){int start=count;while(start>0&&letter(paragraph.charAt(start-1)))start--;if(start>0)count=start;}
                if(c!=null)text(c,paragraph.substring(0,count),28,top+line*space,size,CameraPage.TEXT);
                paragraph=paragraph.substring(count);if(paragraph.startsWith(" "))paragraph=paragraph.substring(1);line++;
            }
        }
        return line;
    }
    // 设置变更说明: wrapped once per text and width.
    private String noticeWrapped;private float noticeWidth=-1,noticeSize;private final String[] noticeLines=new String[6];private int noticeCount;
    private void wrapNotice(float width){
        if(settingsNotice==noticeWrapped&&width==noticeWidth&&noticeSize==size(17))return;
        noticeWrapped=settingsNotice;noticeSize=size(17);noticeWidth=width;noticeCount=0;
        p.setTextSize(noticeSize);String remaining=settingsNotice;
        while(remaining.length()>0&&noticeCount<noticeLines.length){
            int count=p.breakText(remaining,true,width,null);if(count<1)break;
            noticeLines[noticeCount++]=remaining.substring(0,count);remaining=remaining.substring(count);
        }
    }
    @Override protected void onDraw(Canvas c){float scale=getHeight()/480f;if(scale<=0)return;float w=getWidth()*pixelAspect/scale;
        long started=SystemClock.uptimeMillis(),now=testClock>=0?testClock:started;int allocations=probe?Debug.getThreadAllocCount():0;
        // An animation frame redraws part of the view; a key's frame all of it.
        boolean partial=c.getClipBounds(clip)&&(clip.left>0||clip.top>0||clip.right<getWidth()||clip.bottom<getHeight());
        boolean processing=mode.equals("processing"),full=processing||mode.equals("loading")||mode.equals("error"),live=mode.equals("live");
        // What this draw shows, handed to the motion: it slides from what the last draw showed.
        boolean kelvinShown=live&&kelvinRange!=null;
        boolean gridShown=live&&shiftGrid!=null,listShown=!gridShown&&!kelvinShown&&panelRows!=null&&(live||reviewPanel&&!processing);
        kelvinDirty.setEmpty();kelvinReadoutDirty.setEmpty();
        if(steady!=null)motion.steady(steady.steady());
        if(gridShown){
            int columns=Math.max(1,shiftGrid[3]-shiftGrid[2]+1),rows=Math.max(1,shiftGrid[5]-shiftGrid[4]+1);
            layout.grid(w,columns,rows,panelHint.length()>0);preparePanel(layout.right-layout.left);
            motion.grid(layout,panelTitle,shiftGrid[0]-shiftGrid[2],shiftGrid[1]-shiftGrid[4],now);
        }else if(kelvinShown){
            layout.kelvin(w);
            motion.list(layout,I18n.t("色温"),0,0,0,now);
            float sx=scale/pixelAspect;
            kelvinDirty.set((int)((layout.left-2)*sx),(int)((layout.top-2)*scale),
                (int)Math.ceil((layout.right+PanelMotion.ENTER_SHIFT+2)*sx),(int)Math.ceil((layout.bottom+2)*scale));
            kelvinReadoutDirty.set((int)((w-at(176,232))*sx),(int)(at(36,33)*scale),getWidth(),(int)Math.ceil(at(60,64)*scale));
        }else if(listShown){
            layout.list(w,panelRows.length,panelHint.length()>0);preparePanel(layout.right-layout.left);
            motion.list(layout,panelTitle,panelSelected,PanelMotion.windowStart(panelSelected,panelRows.length),panelRows.length,now);
        }else motion.closed();
        boolean enlarged=reviewZoom&&mode.equals("review");
        motion.toggle(mode.equals("review")&&hasOriginal&&!enlarged,original,now);
        boolean moves=motion.advance(now);
        c.save();c.scale(scale/pixelAspect,scale);
        histogramDirty.setEmpty();
        zoomDirty.setEmpty(); // set again by zoomBar where the bar has room
        if(full){
            // Header as on the LUT library's pages (CameraPage): no jump when capture takes over from 「正在准备」.
            p.setColor(CameraPage.BG);c.drawRect(0,0,w,480,p);
            text(c,"LUT CAMERA",28,34,size(15),CameraPage.ACCENT);right(c,name,w-28,34,w/2-50,15,CameraPage.MUTED);
            p.setColor(CameraPage.LINE);c.drawRect(28,52,w-28,53,p);
            if(processing)developing(c,w);
            else{
                text(c,detail,28,at(194,mode.equals("error")?160:194),w-56,29,mode.equals("error")?CameraPage.ERROR:CameraPage.TEXT);
                if(mode.equals("error")){
                    // 大: the largest size whose lines all fit above the footer.
                    float size=size(19),top=at(244,206),space=at(28,34);
                    while(size>19&&paragraphs(null,w-56,size,top,space)*space>at(168,214)){size-=1;space=size*1.42f;}
                    paragraphs(c,w-56,size,top,Math.max(28,space));
                }else{
                    if(mode.equals("loading")&&loadingSteps>0)loadingBar(c,w);
                    text(c,progress,28,at(244,250),w-56,19,CameraPage.ACCENT);
                }
                if(!mode.equals("error"))text(c,name,28,at(286,294),w-56,17,CameraPage.MUTED);
                text(c,footer,28,at(443,448),w-56,17,CameraPage.MUTED);
            }
            if(listShown)panel(c);
        }else if(live){
            // Camera-style edge readouts, with outlined text instead of
            // full-width bars. The native preview geometry is unchanged.
            if(!focusMagActive){
                grid(c,w);
                if(afTarget!=null)afPoint(c,w);
                focusConfirmation(c,w);
            }
            quickCaptureDot(c,w,scale);
            if(liveInfoVisible){
                if(!focusMagActive)histogram(c,liveHistogram,12,at(382,370),scale);
                text(c,liveMode,14,at(34,35),size(24),CameraPage.ACCENT);
                text(c,name,at(48,54),31,w-(quickCaptureStatus!=QuickCaptureMode.STATUS_OFF?at(208,214):at(180,186)),18,CameraPage.TEXT);
                text(c,qualityLabel,at(48,54),at(55,57),w-(liveKelvin?at(228,290):at(180,186)),16,CameraPage.MUTED);
                float rightEdge=w-14;
                if(liveKelvin){
                    if(liveWhiteBalanceShift.length()>0){
                        right(c,liveWhiteBalanceShift,rightEdge,at(55,57),size(16),CameraPage.ACCENT);
                        // right() leaves the paint at the text size it used.
                        rightEdge-=p.measureText(liveWhiteBalanceShift)+8;
                    }
                    right(c,liveWhiteBalance,rightEdge,at(55,57),size(18),CameraPage.TEXT);
                    rightEdge-=p.measureText(liveWhiteBalance)+12;
                }
                if(liveFocusMode.length()>0&&!focusMagActive){
                    int fmColor="DMF".equals(liveFocusMode)||"MF".equals(liveFocusMode)?CameraPage.ACCENT:CameraPage.MUTED;
                    right(c,liveFocusMode,rightEdge,at(55,57),size(16),fmColor);
                }
                battery(c,w-(quickCaptureStatus!=QuickCaptureMode.STATUS_OFF?132:104),17);
                readouts();
                float cell=w/5;
                center(c,shutterText,cell*.5f,463,cell-16,21,CameraPage.TEXT);
                center(c,apertureText,cell*1.5f,463,cell-16,21,CameraPage.TEXT);
                center(c,liveIso.length()>0?liveIso:isoText,cell*2.5f,463,cell-at(16,8),21,CameraPage.TEXT);
                center(c,liveCompensation,cell*3.5f,463,cell-at(16,8),21,CameraPage.TEXT);
                if(!liveKelvin){
                    // "Fluor.: Daylight" and the like get a smaller size instead of losing their end.
                    p.setTextSize(21);center(c,liveWhiteBalance,cell*4.5f,463,cell-8,p.measureText(liveWhiteBalance)>cell-8?16:21,CameraPage.TEXT);
                    if(liveWhiteBalanceShift.length()>0)center(c,liveWhiteBalanceShift,cell*4.5f,at(438,436),cell-16,16,CameraPage.ACCENT);
                }
                if(!focusMagActive&&!listShown&&!gridShown&&!kelvinShown&&!motion.active()&&settingsNotice.length()==0)zoomBar(c,w,now,scale);
            }
            if(focusMagActive)focusMagnifier(c,w);
            if(settingsNotice.length()>0){
                wrapNotice(w-72);
                for(int line=0;line<noticeCount;line++)chip(c,noticeLines[line],24,78+line*at(30,37),w-48,17,false);
                if(settingsNoticeFooter.length()>0)chip(c,settingsNoticeFooter,24,78+noticeCount*at(30,37),w-48,16,false);
            }
            // 大: a long notice reaches the badge, which then goes under it.
            if(writing.length()>0)chip(c,writing,w-12,UiText.large()&&settingsNotice.length()>0?78+37*(noticeCount+(settingsNoticeFooter.length()>0?1:0)):64,w/2,16,true);
            if(kelvinShown)kelvinPanel(c);
            else if(gridShown)shiftPanel(c);
            else if(listShown)panel(c);
            if(!focusMagActive){
                if(liveHint.length()>0)chip(c,liveHint,12,hintTop(),w-24,16,false);
                else if(liveInfoVisible&&!listShown&&!gridShown&&!kelvinShown&&!afEditing&&liveShortcut.length()>0)
                    chip(c,liveShortcut,12,hintTop(),w-24,16,false);
            }
        }else if(enlarged){
            // Enlarged playback: the photo alone, with the zoom readout at the
            // bottom and an arrow on every edge that still has photo beyond.
            // No 原片 / LUT 成片 switch and no histogram here.
            p.setStyle(Paint.Style.FILL);p.setColor(0xd80d1114);c.drawRect(0,434,w,480,p);
            text(c,zoomLabel,24,463,w/2-36,18,CameraPage.ACCENT);
            right(c,zoomHint,w-24,463,w/2-36,18,CameraPage.TEXT);
            panArrows(c,w);
            if(listShown)panel(c);
        }else{
            boolean hasDetail=detail.length()>0,hasTag=tag.length()>0;
            p.setColor(0xd80d1114);c.drawRect(0,0,w,64,p);
            if(hasDetail||footer.length()>0)c.drawRect(0,hasDetail?392:436,w,480,p);
            text(c,"LUT",24,at(25,24),size(13),CameraPage.ACCENT);text(c,name,24,at(51,53),w-(hasTag?230:48),21,CameraPage.TEXT);
            if(hasTag)right(c,tag,w-24,at(41,42),180,18,CameraPage.ACCENT);
            if(mode.equals("review"))histogram(c,reviewHistogram,24,(hasDetail?392:footer.length()>0?436:480)-12,scale);
            if(hasDetail)text(c,detail,24,at(424,422),w-48,18,CameraPage.TEXT);
            text(c,footer,24,hasDetail?at(456,460):at(463,465),w-48,15,CameraPage.MUTED);
            if(mode.equals("review")&&hasOriginal)compareSwitch(c);
            if(writing.length()>0)chip(c,writing,w-12,72,w/2,16,true);
            if(listShown)panel(c);
        }
        c.restore();
        // Frame clock: one delayed tick per drawn frame, only while something moves.
        int cost=(int)(SystemClock.uptimeMillis()-started);
        // Probe: allocations while drawing an animation frame or the full frame that settles a flight.
        if(probe&&(partial||!moves&&motion.flying()))probeFrameAllocs+=Debug.getThreadAllocCount()-allocations;
        if(motion.frame(moves,cost,partial))frames.post(report);
        if(moves&&testClock<0){
            if(!drivable())finishMotion();
            else if(!ticking){ticking=true;frames.postDelayed(tick,cost>=16?4:20-cost);}
        }
    }
}

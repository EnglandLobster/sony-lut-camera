package io.github.englandlobster.lutcamera;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.hardware.Camera;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.lang.reflect.*;
import java.util.LinkedHashMap;
import java.util.Map;

/** Staged CameraSequence capture. Independent of the legacy JPEG photo path.
 * preview: camera-only control; handoff: return RAW to Sony;
 * develop: Sony RAW->YC then Sony storeImage; develop-xfine changes only
 * JPEG quality to 95 for a single, transferred-image store. lut: preserve original, grade,
 * then store a second JPEG from the retained YC. init_only defaults to true;
 * init_stage defaults to defaults (no extra map). Configured is explicit.
 * continuous=true rearms the paired LUT session; verify_payloads=true enables
 * the full diagnostic scan. Neither changes pixels, JPEG quality or retention.
 * No JpegExporter, custom memory map, software codec, or auto shutter.
 */
public class PreJpegProbeActivity extends Activity implements SurfaceHolder.Callback {
    protected boolean productUi(){return false;}
    protected boolean previewIsolationProbe(){return false;}
    protected boolean automaticNativePreview(){return false;}
    private NativePreviewSession isolationPreview;
    private PreviewCaptureBarrier isolationBarrier;
    private AutoPreviewGate autoPreview;
    private CameraNativePreviewDriver previewDriver;
    private NativePreviewProfile automaticProfile;
    private LutLibrary.Entry selectedLut;
    private PhotoHud productHud;
    private volatile boolean developEnabledThisShot;
    private ManualExposure exposure;
    private FocusControls focus;
    private WhiteBalanceShift wbShift;
    private ExposureOptions exposureOptions;
    /** 拍摄底色 (Creative Style / Picture Effect under the LUT); null when the body has neither. */
    private CaptureBaseLook captureBase;
    private ViewfinderControls controls;
    private ZoomControl zoomControl;
    private ZoomTelemetry zoomTelemetry;
    private boolean zoomGauge;
    private final Runnable zoomStop=new Runnable(){public void run(){stopZoomNow(SystemClock.uptimeMillis());}};
    private boolean physicalDial,consumeBackRelease;
    private android.content.BroadcastReceiver modeDialReceiver;
    private int dialSyncRetries;
    private final class ControlLog implements ManualExposure.Log,FocusControls.Log,WhiteBalanceShift.Log,ExposureOptions.Log,CaptureBaseLook.Log,ZoomControl.Log {
        public void log(String name,String detail){event(name,detail);}
    }
    private final ViewfinderControls.Host controlHost=new ViewfinderControls.Host(){
        public void changed(){
            showUserExposure();refreshControls();
            ui.removeCallbacks(saveLeftSettings);if(!closed)ui.postDelayed(saveLeftSettings,LEFT_SAVE_DELAY_MS);
        }
        public void hint(String text){if(productHud!=null&&!closed){productHud.showLiveHint(text);}}
        public void failed(String where,Exception error){
            Throwable root=cause(error);event("control_error",where+" "+root);
            if(productHud!=null&&!closed)productHud.showLiveHint("设置未生效："+(root.getMessage()==null?root.getClass().getSimpleName():root.getMessage()));
        }
        public void whiteBalanceChanged(){if(previewDriver!=null)previewDriver.rebaseWhiteBalance();}
        public void selectionMoved(){
            // UI first: the moved highlight is drawn with this key; the camera
            // write (reads, write, preview rebase: up to about a second on the
            // A6300) waits until keys and dials pause, one write per burst.
            // A highlight move alone is no camera change to remember either.
            ui.removeCallbacks(saveLeftSettings);
            ui.removeCallbacks(applySelection);selectionRetries=0;
            if(!closed)ui.postDelayed(applySelection,SELECTION_SETTLE_MS);
        }
        public void writeSoon(){
            // Queued behind the redraw this key already requested, so the
            // closed list is drawn before the write blocks the UI thread.
            ui.removeCallbacks(applySelection);selectionRetries=0;
            if(!closed)ui.post(applySelection);
        }
        public void writeSettled(){ui.removeCallbacks(applySelection);selectionRetries=0;}
        public void gridChanged(CompositionGrid grid){
            event("viewfinder_grid","value="+grid.key);
            getSharedPreferences("viewfinder_controls",0).edit().putString(GRID,grid.key).apply();
        }
        public void histogramChanged(boolean enabled){
            event("viewfinder_histogram","value="+HistogramGate.encode(enabled));
            getSharedPreferences("viewfinder_controls",0).edit().putString(HistogramGate.PREFERENCE,HistogramGate.encode(enabled)).apply();
            histogramEnabled=enabled;
            if(productHud!=null){productHud.histogramEnabled=enabled;if(!enabled)productHud.liveHistogram.clear();}
            syncHistogram();
        }
    };
    /** Trailing pause after the last ISO/WB/shift move before its camera write. */
    static final long SELECTION_SETTLE_MS=250;
    private int selectionRetries;
    private final Runnable applySelection=new Runnable(){public void run(){
        if(controls==null||closed||!controls.writePending())return;
        if(!controlsAdjustable(false)){
            // Never write during a capture or preview transition; a value the
            // camera cannot take within 2 s is dropped and the HUD shows the
            // value in effect again.
            if(selectionRetries++<8){ui.postDelayed(this,250);return;}
            selectionRetries=0;event("control_write_dropped",controls.pendingState()+" gate="+gate.state()+" preview="+(autoPreview==null?"none":autoPreview.state()));
            controls.cancelPending();return;
        }
        selectionRetries=0;
        String what=controls.pendingState();long start=SystemClock.uptimeMillis();
        controls.flush();
        event("control_write",what+" ms="+(SystemClock.uptimeMillis()-start));
    }};
    private final Runnable syncDial=new Runnable(){public void run(){
        if(closed||controls==null)return;
        if(workerActive||gate.state()!=PreJpegGate.State.READY||(autoPreview!=null&&autoPreview.state()!=AutoPreviewGate.State.PREVIEW
                &&autoPreview.state()!=AutoPreviewGate.State.READY)){
            // Never write camera settings during a capture/transition; follow later.
            if(dialSyncRetries++<40)ui.postDelayed(this,250);else event("dial_sync_deferred_abandoned","state="+gate.state());
            return;
        }
        dialSyncRetries=0;
        int position=CameraInputs.dialPosition();
        event("mode_dial_position","code="+position+" name="+ControlLayout.dialName(position)+" status="+CameraInputs.dialStatus());
        controls.dialChanged(position);
    }};
    private CaptureSetup captureSetup;
    private CaptureGeometry captureGeometry=new CaptureGeometry(6000,4000);
    // Picture-size stays captureGeometry; a shot in APS-C crop develops smaller.
    private CaptureGeometry developedGeometry;private String advertisedSizes;
    private CaptureMemoryMap.Selection captureMap;
    private boolean originalColorOnly;
    private final CaptureSurfaceGate surfaceGate=new CaptureSurfaceGate();
    private long surfaceWaitStarted=-1;
    private final Runnable retrySurface=new Runnable(){public void run(){open();}};
    private CaptureJpegQuality captureQuality;
    private Map<String,String> initialCaptureSettings;
    private String settingsNotice="",settingsNoticeFooter="";
    private boolean settingsNoticeShown;
    private CaptureStoreEvents storeEvents;
    private CaptureStoreCompletion storeCompletion;
    private CaptureStoreIndex storeIndex;
    private volatile boolean stopAfterStore,recoveryNoticeShown;
    private volatile boolean storeRpcActive;
    private Runnable pendingStorePoll;
    private HandlerThread storeObserverThread;private Handler storeObserver;
    private CaptureRecoveryFence recoveryFence;
    private volatile boolean recoveryDetached,cleanupFailed;
    private volatile long storeObserverAt;
    private volatile int captureWorkerTid;
    private volatile String storeCallStage="idle";
    private final Runnable storeWatchdog=new Runnable(){public void run(){
        if(closed||storeCompletion==null||!storeCompletion.pending())return;
        if(storeCompletion.overdue(storeCompletion.token(),SystemClock.elapsedRealtime())){
            recoverySnapshot("watchdog");showStoreRecovery();
        }
        ui.postDelayed(this,5000);
    }};
    private volatile String startupFailure;
    /** See {@link ShutterConfirmation}: a full press the camera never took. */
    private volatile boolean shutterNoticed;
    private boolean fullPressHeld;
    private final Runnable unfiredPress=new Runnable(){public void run(){
        if(closed||fullPressHeld||shutterNoticed||gate.state()!=PreJpegGate.State.ARMED)return;
        event("shutter_not_released","since_press_ms="+(SystemClock.elapsedRealtime()-pressAt));
        cancelShutter("相机没有释放快门 · 请重新按下快门",false);
    }};
    private void watchUnfiredPress(){
        ui.removeCallbacks(unfiredPress);
        if(shutterNoticed||productHud==null||gate.state()!=PreJpegGate.State.ARMED)return;
        long wait=ShutterConfirmation.waitMs(productHud.readout.shutterNumerator,productHud.readout.shutterDenominator);
        if(wait>0)ui.postDelayed(unfiredPress,wait);
    }
    private CaptureTelemetry telemetry;
    private final FocusFeedback focusFeedback=new FocusFeedback();
    private FocusNotifications focusNotifications;
    private final FocusShotSummary focusSummary=new FocusShotSummary();
    private final FocusShotSummary.Journal focusJournal=new FocusShotSummary.Journal(){
        public void event(String name,String detail){PreJpegProbeActivity.this.event(name,detail);}
    };
    private String platformVersion;
    private HalfPressFocus halfPressFocus=new HalfPressFocus(HalfPressFocus.Driver.FIRMWARE);
    private boolean halfPressHeld,pf1AfConfirmed;
    /** HW>=2: the shipped protocol. HW==1: Picture Effect+ (see Pf1ShutterProtocol). */
    private Pf1ShutterProtocol pf1Shutter;
    private Pf1JpegCapture pf1Photos;
    private long pf1Engine;
    private Runnable pf1StopTimeout,pf1ExposureTimeout;
    private int pf1Orientation=1;
    private volatile int pf1Status=-1;
    private String pf1Look="";
    private volatile boolean pf1SourceFound;
    private final Pf1JpegCapture.Clock pf1Clock=new Pf1JpegCapture.Clock(){
        public long now(){return SystemClock.elapsedRealtime();}
        public void sleep(long ms)throws InterruptedException{
            if(pf1Status>0)throw new InterruptedException("camera ended the take: status "+pf1Status);
            Thread.sleep(ms);
        }
    };
    private boolean pf1Native(){return pf1Shutter!=null;}
    private final ReleaseLockTracker releaseLocks=new ReleaseLockTracker();
    private PictureReviewHold pictureReview;
    /** Sony's live luminance analysis; see {@link HistogramGate} for when it is registered. */
    private CameraHistogram liveHistogram;
    private boolean histogramEnabled=HistogramGate.DEFAULT_ENABLED;
    private final Runnable histogramSync=new Runnable(){public void run(){applyHistogram();}};
    private int pendingReceipts;
    private long recordedPairShot=-1;
    private boolean showingOriginal;
    private boolean playbackRequested;
    private int playbackOffset;
    private static boolean hasEnteredProbe;
    private final Handler ui=new Handler();
    private final PreJpegGate gate=new PreJpegGate();
    private HandlerThread thread;private Handler work;
    private SurfaceHolder holder;private TextView status;
    private Object cameraEx,sequence,filter;private Camera camera;
    /** True between startDirectShutter and its stopped callback. */
    private boolean directShutterRunning;
    private final DirectShutterStop directShutterStop=new DirectShutterStop();
    private boolean closing;
    private boolean closeComplete,handBackComplete,resumedDuringClose;
    private boolean shutterWasRunning,shutterStopped;
    private long shutterStopWaitMs;
    private Runnable afterClose;
    private Class<?> cameraType,sequenceType,rawType,imageType;
    private volatile boolean active,prepared,workerActive,destroyed;
    private boolean initOnly,preparePending;private volatile boolean closed;private String phase,mapPath,initStage,mapRevision;private File run,sd;
    private boolean normalizeZoom,continuous,verifyPayloads,overlapOriginal,sourceReferenceEnabled,alternateOverlap,overlapThisShot;
    /** LUT sessions: also store the developed original as its own JPEG. Off
     * in the product unless the user enables it (owner, 2026-11-20). */
    private boolean saveOriginal;
    /** Owner decision 2026-11-20 (保存方式 ＋RAW): Sony's develop marks the
     * RAW and the single graded store writes it beside the JPEG, like the
     * camera's RAW+JPEG. Verified on ILCE-6300 2.01; the ARW is not read back. */
    private boolean saveRaw;
    /** Owner decision 2026-11-22: on bodies with Sony's named store receipt, a
     * graded-only/＋RAW shot is released for the next capture once storeImage
     * returns; the camera writes the card in the background. The receipt still
     * confirms the file before its gallery record, and at most one store is ever
     * unconfirmed: the next shot develops and grades, then its store waits.
     * A6300 2.01: the write finished 0.6-2.0 s after the return, display ~1.5 s
     * earlier (results/queue-exp-20261122).
     * Owner decision 2026-11-27: legacy bodies without the receipt queue the
     * same way. Their file is looked for by the predicted DCF name; a store
     * still unidentified CaptureStoreCompletion.HANDOFF_MS after the return is
     * handed off to the camera unconfirmed, without a history record, instead of
     * holding the next store or the exit until power-off (NAS A7R 用户, a7r1). */
    private boolean queuedStores;
    /** Device tests only, passed through from the library's launch intent; the
     * product UI never sets it. "legacy": ignore Sony's named receipt, so a
     * receipt body confirms like a legacy one, and +原片 grades only after the
     * original is confirmed or handed off, as on legacy bodies. "unidentified": also no index
     * entry and no prediction, so every queued store is handed off. */
    private String storeTest;
    private boolean failAfterDevelop;
    /** Stores issued against this shot's declared records (RECORD_COUNT). */
    private volatile int storesIssued;
    /** Records stored only to let Sony close the sequence after a failure. */
    private volatile boolean failureRecords;
    private volatile int failureRecordsStored;
    /** The LUT was already applied in place when the failure records were stored. */
    private volatile boolean failureRecordsGraded;
    private static final class QueuedShot {
        final long shot;final LutLibrary.Entry lut;volatile long token; // token: diagnostics only
        volatile File file;volatile boolean failed,handedOff;long display=-1,ready=-1;boolean recorded;
        QueuedShot(long shot,LutLibrary.Entry lut){this.shot=shot;this.lut=lut;}
    }
    /** The released shot whose store is unconfirmed or whose record is unwritten. */
    private volatile QueuedShot queued;
    private final Object storeTurn=new Object();
    private boolean exitAfterWrites;
    /** Trash key (PR #12): leave the app, not just this screen. Same safe path
     * as MENU (the shot, background writes and stores finish, close() restores
     * the camera and hands the shutter back); the library then runs its native
     * exit (退出应用) on the exit_app result. */
    private boolean exitApp;
    private void requestAppExit(String reason){
        if(isFinishing()||destroyed)return;
        if(!exitApp)event("app_exit_requested","reason="+reason+" state="+gate.state()+" writing="+writing()+" busy="+(workerActive||gate.busy()));
        exitApp=true;ui.removeCallbacks(exitRetry);
        if(controls!=null)controls.closePanel(); // also drops a pending list write
        onBackPressed();
        // A shot without background writes ignores MENU until it ends; retry.
        if(!closing&&!isFinishing()&&!exitAfterWrites&&!stopAfterStore)ui.postDelayed(exitRetry,500);
    }
    private final Runnable exitRetry=new Runnable(){public void run(){if(exitApp&&active)requestAppExit("retry");}};
    private void setDoneResult(){if(exitApp)setResult(RESULT_OK,new android.content.Intent().putExtra("exit_app",true));else setResult(RESULT_OK);}
    /** Owner decision 2026-11-22: PLAY shows the history over this open camera
     * instead of releasing it, so half-press returns to shooting at once (the
     * release, library hop and reopen took ~6 s on the A6300 2.01). Opens only
     * when every write and record is done and the shutter cannot fire. */
    private GalleryBrowser gallery;private FrameLayout page;private long galleryOpenedAt;
    private static final long GALLERY_CACHE_BYTES=6L*1024*1024;
    /** This session's history once listed, kept current with each record
     * written here and each delete in the browser: nothing else can change
     * the card while this camera session runs. */
    private java.util.List<PhotoCatalog.Pair> galleryPhotos;
    /** The newest recorded shot; lutReview still holds its graded review
     * whenever the history can open (every write done, no shot in progress). */
    private File lastShotFile;private String lastShotLut;
    private static final int SHUTTER_LIVE=0,SHUTTER_STOPPING=1,SHUTTER_HELD=2;
    /** Original-colour sessions only: DirectShutter state while the history is up. */
    private int galleryShutter=SHUTTER_LIVE;private boolean galleryShutterResume;
    private final GalleryBrowser.Host galleryHost=new GalleryBrowser.Host(){
        public void left(boolean capture){galleryLeft(capture);}
        // A listing that outlived its browser is kept unless a record was
        // written since that browser opened (the listing would lack it).
        public void listed(java.util.List<PhotoCatalog.Pair> photos){
            if(galleryPhotos==null&&catalogued==cataloguedAtOpen)galleryPhotos=photos;
            event("gallery_listed","photos="+photos.size()+" kept="+(galleryPhotos==photos));
        }
        public boolean deleteWithoutCamera(PhotoCatalog.Pair pair){return galleryDelete(pair);}
    };
    private int catalogued,cataloguedAtOpen;
    // Store notifications queue on the same worker as grading. The original
    // remains the sole pending store until confirmed, even with overlap enabled.
    private boolean lutApplied;private Bitmap sourceReference;
    private PhotoFiles photoFiles;
    private Object retainedImage;private long lutCache;private Bitmap lutReview;
    private File originalFile,gradedFile;
    /** Legacy +原片: that store was handed off unconfirmed (CaptureStoreCompletion.handOff). */
    private boolean originalHandedOff,gradedHandedOff;
    private ReviewView review;private boolean awaitFirstFrame;
    private long displayedAt,nextReadyAt,rearmAt;private boolean finishingRearm,reviewing;
    private boolean reviewClearCheck;
    private Thread.UncaughtExceptionHandler previousExceptionHandler,exceptionHandler;
    private final Map<String,String> originalZoom=new LinkedHashMap<String,String>();
    private final java.util.Set<String> zoomCapabilities=new java.util.HashSet<String>();
    private static final String[] ZOOM_KEYS={"smart-zoom","super-resolution-zoom","precision-zoom"};
    private long pressAt,rawAt,storeAt;private String timingOrigin="unset";
    private FileOutputStream journal;private boolean journalClosed;private long journalMs,journalAtPress;
    private boolean processingVisible,awaitProcessingFrame;private String processingText;
    private final CaptureProgress processingProgress=new CaptureProgress();
    private final Runnable processingTick=new Runnable(){public void run(){
        if(!active||destroyed||!processingVisible)return;
        long tenths=(SystemClock.elapsedRealtime()-pressAt)/100;
        if(productHud!=null){productHud.setVisibility(View.VISIBLE);productHud.mode="processing";productHud.detail=processingText;productHud.processingStage=processingProgress.stage();productHud.progress=(tenths/10)+"."+(tenths%10)+" 秒";
            productHud.footer=(paired()?"正在保存原片与成片":rawPaired()?"正在保存成片与 RAW":"正在保存成片")+"，请保持相机开机";productHud.update();status.setVisibility(View.GONE);}
        else status.setText(processingText+"\n"+(tenths/10)+"."+(tenths%10)+" 秒");
        // Updating the hidden legacy TextView would request a new layout and
        // defeat the product HUD's partial redraw while the negative is still.
        ui.postDelayed(this,250);
    }};
    private final Runnable restoreGraphics=new Runnable(){public void run(){
        if(!active||closed||destroyed||!processingVisible)return;
        try{
            review.showGraphicsOutput();awaitProcessingFrame=true;status.invalidate();
            event("graphics_restored","from_press_ms="+(SystemClock.elapsedRealtime()-pressAt));
        }catch(Exception e){
            // A display failure must not invalidate an in-flight photo/save.
            android.util.Log.e("SonyPreJpeg","graphics_restore_failed",e);
        }
    }};
    /** A LUT session: develop, grade and store the graded JPEG. */
    private boolean lutSession(){return "lut".equals(phase);}
    /** A LUT session that also stores the original: RECORD_COUNT=2. */
    private boolean paired(){return lutSession()&&saveOriginal;}
    /** A LUT session whose graded store also writes the camera RAW. It is
     * one record (RECORD_COUNT=1): the ARW shares the JPEG's DCF number. */
    private boolean rawPaired(){return lutSession()&&saveRaw&&!saveOriginal;}
    private boolean develops(){return "develop".equals(phase)||"develop-xfine".equals(phase)||lutSession();}
    private boolean managedJpegQuality(){return "develop-xfine".equals(phase)||lutSession();}
    private final Runnable hideReviewStatus=new Runnable(){public void run(){
        if(active&&review!=null&&review.getVisibility()==View.VISIBLE)status.setVisibility(View.INVISIBLE);
    }};
    private final class StatusView extends TextView {
        StatusView(){super(PreJpegProbeActivity.this);}
        @Override protected void onDraw(Canvas canvas){super.onDraw(canvas);
            if(awaitProcessingFrame){awaitProcessingFrame=false;
                android.util.Log.i("SonyPreJpeg",SystemClock.elapsedRealtime()+" processing_frame from_press_ms="+(SystemClock.elapsedRealtime()-pressAt));
            }
        }
    }
    private final class ReviewView extends SonyReviewView {
        ReviewView(){super(PreJpegProbeActivity.this);}
        @Override protected void pixelAspectChanged(float value){if(productHud!=null){productHud.pixelAspect=value;productHud.update();}if(gallery!=null)gallery.pixelAspect(value);}
        @Override protected void displayFailed(Exception e){failure("display_geometry",e);}
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);
            if(reviewClearCheck&&getWidth()>0&&getHeight()>0){
                reviewClearCheck=false;post(new Runnable(){public void run(){checkReviewClear();}});
            }
            if(awaitFirstFrame&&getDrawable()!=null){
                awaitFirstFrame=false;final long shownAt=SystemClock.elapsedRealtime();
                final long shot=gate.shot();displayedAt=shownAt;
                savedStatus("成片 "+seconds(shownAt-pressAt)+" 秒"+(continuous?" · 正在准备下一张":paired()?" · 已保存原片 + LUT":rawPaired()?" · 已保存 LUT 成片 + RAW":" · 已保存 LUT 成片"));
                work.post(new Runnable(){public void run(){
                    if(closed||shot!=gate.shot())return;
                    event("first_frame","shutter_to_displayed_ms="+(shownAt-pressAt)+" journal_write_ms="+journalWriteMs()+" journal_shot_ms="+(journalWriteMs()-journalAtPress)+" original="+originalFile+" graded="+gradedFile);
                    if(verifyPayloads)verifyPairPayloads();
                    else event("payload_verification_skipped","mode=normal post_display=true");
                    if(continuous&&gate.state()==PreJpegGate.State.SAVED)ui.post(new Runnable(){public void run(){rearm(shot);}});
                }});
            }
        }
    }

    private synchronized void event(String name,String detail){
        String line=SystemClock.elapsedRealtime()+" "+name+" "+detail+" shot="+gate.shot();
        android.util.Log.i("SonyPreJpeg",line);
        if(productUi())SupportDiagnostics.event(name,detail+" shot="+gate.shot());
        long start=SystemClock.elapsedRealtime();
        if(run!=null&&!journalClosed)try{
            // Keep one descriptor for the run. Each unbuffered write still
            // reaches the filesystem; avoid repeating SD path lookup/open/close.
            if(journal==null)journal=new FileOutputStream(RunFiles.file(run,"PROBE.JSN"),true);
            journal.write((line+"\n").getBytes("UTF-8"));
        }catch(IOException e){android.util.Log.e("SonyPreJpeg","journal_write_failed",e);}
        journalMs+=SystemClock.elapsedRealtime()-start;
    }
    private synchronized void closeJournal(){journalClosed=true;
        if(journal!=null)try{journal.close();}catch(IOException e){android.util.Log.e("SonyPreJpeg","journal_close_failed",e);}finally{journal=null;}
    }
    private synchronized long journalWriteMs(){return journalMs;}
    private static String seconds(long ms){return String.format(java.util.Locale.US,"%.3f",ms/1000.0);}
    private void processing(final CaptureProgress.Stage stage,final String text){
        final long shot=gate.shot();
        ui.post(new Runnable(){public void run(){
        if(!active||destroyed||closed||!gate.busy()||!processingProgress.advance(shot,stage))return;
        processingText=text;
        android.util.Log.i("LutUI","capture_progress shot="+shot+" stage="+stage+" text="+text);
        if(!processingVisible){
            processingVisible=true;ui.removeCallbacks(hideReviewStatus);
            status.setLayoutParams(new FrameLayout.LayoutParams(-1,-1));
            status.setBackgroundColor(0xff181818);status.setGravity(Gravity.CENTER);status.setTextSize(24);
            status.setSingleLine(false);status.setMaxLines(3);status.setVisibility(View.VISIBLE);
        }
        ui.removeCallbacks(processingTick);processingTick.run();
    }});}
    private void endProcessing(){
        boolean wasVisible=processingVisible;
        if(productHud!=null)productHud.endDeveloping();
        processingVisible=false;awaitProcessingFrame=false;ui.removeCallbacks(processingTick);ui.removeCallbacks(restoreGraphics);
        if(!wasVisible)return;
        status.setLayoutParams(new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        status.setBackgroundColor(0xb0000000);status.setGravity(Gravity.LEFT|Gravity.CENTER_VERTICAL);status.setTextSize(17);
    }
    private void message(final String value){ui.post(new Runnable(){public void run(){if(!destroyed){
        ui.removeCallbacks(hideReviewStatus);status.setVisibility(View.VISIBLE);status.setSingleLine(false);status.setMaxLines(3);status.setText(value);
        if(productHud!=null){status.setVisibility(View.GONE);
            if(gate.state()==PreJpegGate.State.READY&&!reviewing)productLive();
            else if(gate.busy()){productHud.mode="processing";productHud.detail=value.startsWith("接口等待")?"保存时间较长，请继续等待":value;productHud.progress="";productHud.update();}
        }
    }}});}
    private void savedStatus(String value){
        endProcessing();
        ui.removeCallbacks(hideReviewStatus);status.setSingleLine(true);status.setVisibility(View.VISIBLE);status.setText(value);
        if(productHud!=null){status.setVisibility(View.GONE);productHud.setVisibility(View.VISIBLE);productHud.mode="review";productHud.original=showingOriginal;
            productHud.detail="";
            productHud.footer="←→ / 拨轮翻图  ● 对照  ↑ 信息  半按继续";productHud.progress="";productHud.update();
        }else ui.postDelayed(hideReviewStatus,3500);
    }
    private static Throwable cause(Throwable e){while(e.getCause()!=null)e=e.getCause();return e;}
    private void failure(final String where,final Throwable e){
        // A missing/invalid receipt is not permission to release a source that
        // the encoder may still hold. Keep read-only confirmation alive.
        if(storeCompletion!=null&&storeCompletion.pending()){
            event("store_recovery_error",where+" "+cause(e));showStoreRecovery();return;
        }
        final CaptureStartupError friendly=CaptureStartupError.from(e);
        if(productUi())SupportDiagnostics.failure(where,e);
        android.util.Log.e("SonyPreJpeg","failure stage="+where,e);
        if(productUi()&&gate.shot()==0){
            startupFailure="阶段："+where+"\n"+cause(e).toString();

        }
        event("failed",where+" "+cause(e));gate.fail();message("测试停止："+where+"\n请保留当前页面，读取日志。");
        ui.post(new Runnable(){public void run(){
            if(autoPreview!=null){
                autoPreview.close();
                if(sequence!=null)try{setReleaseLock(true,"failure");}
                catch(Exception lockError){event("failure_lock_error",cause(lockError).toString());}
            }
            endProcessing();closeGallery();
            if(productHud!=null){status.setVisibility(View.GONE);productHud.setVisibility(View.VISIBLE);productHud.mode="error";productHud.detail=startupFailure!=null?friendly.title:"拍摄未完成";
                String[] outcome=startupFailure!=null?null:shotOutcome();
                productHud.progress=startupFailure!=null?friendly.message():outcome[0];
                productHud.footer=startupFailure!=null?"MENU 返回 → MENU 设置 → 导出诊断日志":"MENU 返回 LUT 库后重试";
                if(startupFailure!=null)setResult(Activity.RESULT_FIRST_USER,new android.content.Intent().putExtra("startup_failure",friendly.message()).putExtra("startup_title",friendly.title).putExtra("startup_diagnostic",true));
                // Without a result the library showed 拍摄会话意外结束 with P-mode/HDR advice,
                // which does not fit a shot that failed after develop (A6300 2026-11-29).
                else setResult(Activity.RESULT_FIRST_USER,new android.content.Intent().putExtra("shot_failure",outcome[1]));
                productHud.update();}
            if(active&&review!=null)try{review.showGraphicsOutput();}catch(Exception x){android.util.Log.e("SonyPreJpeg","error_graphics_restore_failed",x);}
            if(!active)close();
        }});
    }
    /** What of a failed shot reached the card: {HUD line, library dialog text}. */
    private String[] shotOutcome(){
        if(pf1Native()&&pf1SourceFound&&gradedFile==null)return new String[]{"这张已存为未调色的照片","这张没能完成调色，原片仍在存储卡上。"};
        if(failureRecordsStored>0)return failureRecordsGraded?new String[]{"照片已存到卡上","照片已存到卡上。"}
            :new String[]{"这张已存为未调色的照片","这张没能完成调色，已存为未调色的照片。"};
        if(gradedFile!=null||gradedHandedOff)return new String[]{"照片已存到卡上","照片已存到卡上。"};
        if(originalFile!=null||originalHandedOff)return new String[]{"原片已保存","原片已保存，成片没有保存。"};
        return new String[]{"请返回 LUT 库重新进入拍摄","这张照片可能没有保存，请在回放中确认。"};
    }
    @Override public void onCreate(Bundle state){super.onCreate(state);
        if(productUi())try{
            event("activity_create","model="+Build.MODEL+" sdk="+Build.VERSION.SDK_INT+" abi="+Build.CPU_ABI
                +" max_heap="+Runtime.getRuntime().maxMemory()+" app="+getPackageManager().getPackageInfo(getPackageName(),0).versionName);
        }catch(Exception e){android.util.Log.e("SonyPreJpeg","startup_diagnostic_open_failed",e);}
        previousExceptionHandler=Thread.getDefaultUncaughtExceptionHandler();
        exceptionHandler=new Thread.UncaughtExceptionHandler(){public void uncaughtException(Thread thread,Throwable error){
            android.util.Log.e("SonyPreJpeg","uncaught thread="+thread.getName()+" shot="+gate.shot(),error);
            try{if(run!=null){PrintWriter out=new PrintWriter(new FileOutputStream(RunFiles.file(run,"CRASH.TXT"),true));
                try{out.println("thread="+thread.getName()+" state="+gate.state()+" shot="+gate.shot());error.printStackTrace(out);out.flush();}finally{out.close();}}}
            catch(Throwable ignored){}
            if(previousExceptionHandler!=null)previousExceptionHandler.uncaughtException(thread,error);
            else{android.os.Process.killProcess(android.os.Process.myPid());System.exit(10);}
        }};
        Thread.setDefaultUncaughtExceptionHandler(exceptionHandler);
        if(getIntent().getBooleanExtra("review_clear_check",false)){
            phase="review";initOnly=true;reviewClearCheck=true;createPage();
            lutReview=Bitmap.createBitmap(30,20,Bitmap.Config.ARGB_8888);
            review.setImageBitmap(lutReview);review.setVisibility(View.VISIBLE);
            message("显示组件检查 · 不打开拍摄接口");return;
        }
        final String reviewPhoto=getIntent().getStringExtra("review_photo");
        if(reviewPhoto!=null){
            // Inspect an already-saved result through the exact same display
            // layout. No CameraEx, capture sequence, LUT or new output file.
            phase="review";initOnly=true;createPage();
            work.post(new Runnable(){public void run(){loadExistingReview(reviewPhoto);}});return;
        }
        phase=getIntent().getStringExtra("phase");String token=getIntent().getStringExtra("probe_token");
        initOnly=getIntent().getBooleanExtra("init_only",true);
        initStage=getIntent().getStringExtra("init_stage");if(initStage==null)initStage="defaults";
        mapRevision=getIntent().getStringExtra("map_revision");if(mapRevision==null)mapRevision="firmware00";
        continuous=getIntent().getBooleanExtra("continuous",false);
        verifyPayloads=getIntent().getBooleanExtra("verify_payloads",false);
        overlapOriginal=getIntent().getBooleanExtra("overlap_original",false);
        sourceReferenceEnabled=getIntent().getBooleanExtra("source_reference",false);
        alternateOverlap=getIntent().getBooleanExtra("alternate_overlap",false);
        // Diagnostic entries keep the verified pair; the product passes the user's choice.
        saveOriginal=getIntent().getBooleanExtra("save_original",!productUi());
        saveRaw=getIntent().getBooleanExtra("save_raw",false);
        storeTest=getIntent().getStringExtra("store_test");
        // Device test: fail every shot after develop, where an APS-C geometry
        // mismatch failed (NAS 298007, 俯瞰风景), to observe the exit that follows.
        failAfterDevelop="fail_after_develop".equals(storeTest);
        if(!"legacy".equals(storeTest)&&!"unidentified".equals(storeTest))storeTest=null;
        if(saveRaw&&(!lutSession()||saveOriginal)){
            status=new TextView(this);status.setText("RAW 只能和成片一起保存，不能同时保存原片 JPEG。");setContentView(status);return;
        }
        if(alternateOverlap&&(!continuous||!overlapOriginal)){
            status=new TextView(this);status.setText("交替测速需要开启连续保存重叠测试。");setContentView(status);return;
        }
        if((overlapOriginal&&!lutSession())||(verifyPayloads&&lutSession()&&!paired())||(sourceReferenceEnabled&&(!paired()||!verifyPayloads||continuous))){
            status=new TextView(this);status.setText("原片对照仅用于单张诊断；保存重叠仅用于双文件 LUT 流程。");setContentView(status);return;
        }
        if(continuous&&(!lutSession()||initOnly)){
            status=new TextView(this);status.setText("连续拍摄仅用于已验证的双文件 LUT 流程。");setContentView(status);return;
        }
        boolean freshEntry=!hasEnteredProbe;hasEnteredProbe=true;
        if(productUi()&&!freshEntry){restartStaleProcess();return;}
        normalizeZoom=getIntent().getBooleanExtra("normalize_zoom",false);
        // Revision00 stalls even in a fresh process. The reference application
        // actually selects its newer bundled revision01, now verified to save
        // a full EXTRA FINE JPEG. All EXTRA FINE probes still require a fresh,
        // explicitly selected revision01 session; revision00 stays blocked.
        if((!"firmware00".equals(mapRevision)&&!"reference01".equals(mapRevision))||
                (managedJpegQuality()&&!initOnly&&(!"reference01".equals(mapRevision)||
                !freshEntry||!getIntent().getBooleanExtra("fresh_session",false)))){
            status=new TextView(this);status.setText("此保存组合尚未开放测试。\n正常拍摄请打开 LUT Camera。");setContentView(status);return;
        }
        if(getIntent().getBooleanExtra("restore_smart_zoom",false)&&(!"preview".equals(phase)||!initOnly)){
            status=new TextView(this);status.setText("设置恢复仅允许在无拍摄的预览检查中执行。");setContentView(status);return;
        }
        if((!"preview".equals(phase)&&!"handoff".equals(phase)&&!develops())||token==null||token.length()<8
                ||(!"defaults".equals(initStage)&&!"configured".equals(initStage))
                ||(!initOnly&&!"configured".equals(initStage))
                ||token.equals(getPreferences(0).getString("entered",null))
                ||!getPreferences(0).edit().putString("entered",token).commit()){
            status=new TextView(this);status.setText("单次测试已结束或缺少测试标识。\n正常拍照请打开 LUT Camera。");setContentView(status);return;
        }
        createPage();
        // Display setup runs in onResume. Do not start allocating capture
        // resources until that prerequisite has succeeded.
        preparePending=true;
    }
    private void createPage(){
        SurfaceView surface=new SurfaceView(this);holder=surface.getHolder();holder.setType(SurfaceHolder.SURFACE_TYPE_PUSH_BUFFERS);holder.addCallback(this);
        FrameLayout frame=new FrameLayout(this);frame.addView(surface,new FrameLayout.LayoutParams(-1,-1));
        review=new ReviewView();review.setBackgroundColor(Color.BLACK);review.setVisibility(View.INVISIBLE);
        frame.addView(review,new FrameLayout.LayoutParams(-1,-1));
        status=new StatusView();status.setTextSize(17);status.setMaxLines(3);status.setTextColor(Color.WHITE);
        status.setBackgroundColor(0xb0000000);status.setPadding(8,3,8,3);status.setText("检测相机拍摄接口…");
        frame.addView(status,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        if(productUi()){productHud=new PhotoHud(this);frame.addView(productHud,new FrameLayout.LayoutParams(-1,-1));status.setVisibility(View.GONE);
            // 界面动效 comes with the Intent (LibraryActivity.launchCapture); this process reads no preference file for it.
            productHud.motion(uiMotion());productHud.steady=hudSteady;
            if(getIntent().getBooleanExtra("motion_probe",false))productHud.probeAllocations();}
        page=frame;setContentView(frame);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        thread=new HandlerThread("prejpeg-probe");thread.start();work=new Handler(thread.getLooper());
        storeObserverThread=new HandlerThread("store-confirmation");storeObserverThread.start();storeObserver=new Handler(storeObserverThread.getLooper());
    }
    private void loadExistingReview(String path){try{
        File root=new File(Environment.getExternalStorageDirectory(),"DCIM").getCanonicalFile();
        final File file=new File(path).getCanonicalFile();
        if(!file.getPath().startsWith(root.getPath()+File.separator)||!file.getName().matches("[A-Z0-9_]{1,8}\\.JPG")||
                !PhotoFiles.jpegHeader(file,6000,4000))throw new IOException("review requires a saved 6000x4000 DCIM JPEG");
        BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=8;
        final Bitmap bitmap=BitmapFactory.decodeFile(file.getPath(),options);
        if(bitmap==null)throw new IOException("saved review decode failed");
        ui.post(new Runnable(){public void run(){
            if(destroyed||closed){bitmap.recycle();return;}
            lutReview=bitmap;review.setImageBitmap(bitmap);review.setVisibility(View.VISIBLE);
            savedStatus("已保存的 LUT 成片");
            event("review_loaded","file="+file+" bitmap="+bitmap.getWidth()+"x"+bitmap.getHeight()+" camera_opened=false");
        }});
    }catch(Throwable e){failure("review_file",e);}
    }
    private String captureModel,capturePixels;
    private void prepare(){captureWorkerTid=android.os.Process.myTid();try{
        if(closed||destroyed)return;
        if(productUi()){
            recoveryFence=CaptureRecoveryFence.local(getFilesDir());
            if(recoveryFence.blocked())throw new IOException("上一张照片仍在保存核验，请先返回 LUT 库");
        }
        sd=Environment.getExternalStorageDirectory();run=productUi()?null:RunFiles.create(sd);event("prepare","phase="+phase+" save_original="+saveOriginal+" save_raw="+saveRaw+" init_only="+initOnly+" init_stage="+initStage+" run="+run+" pid="+android.os.Process.myPid()+" fresh_session="+getIntent().getBooleanExtra("fresh_session",false)+" continuous="+continuous+" verify_payloads="+verifyPayloads+" overlap_original="+overlapOriginal+" source_reference="+sourceReferenceEnabled+" probe_token="+getIntent().getStringExtra("probe_token"));
        Class<?> props=Class.forName("com.sony.scalar.sysutil.ScalarProperties");Method get=props.getMethod("getString",String.class);
        String memory=(String)get.invoke(null,"device.memory"),pixels=(String)get.invoke(null,"mem.rawimage.size.in.mega.pixel");
        event("platform","memory="+memory+" pixels="+pixels);
        for(String field:new String[]{"PROP_MODEL_NAME","PROP_VERSION_PLATFORM"})try{
            String value=String.valueOf(get.invoke(null,props.getField(field).get(null)));
            if("PROP_MODEL_NAME".equals(field))captureModel=value;
            else platformVersion=value;
            event("platform_property",field+"="+value);
        }catch(Exception unavailable){event("platform_property",field+" unavailable="+cause(unavailable));}
        try{event("firmware",String.valueOf(props.getMethod("getFirmwareVersion").invoke(null)));}
        catch(Exception unavailable){event("firmware","unavailable="+cause(unavailable));}
        if(Pf1ShutterProtocol.path(platformVersion)==Pf1ShutterProtocol.Path.NATIVE_JPEG)pf1Shutter=new Pf1ShutterProtocol();
        if(!pf1Native()){
            File map;
            if(!initOnly)photoFiles=new PhotoFiles(sd,"handoff".equals(phase)?PhotoFiles.Format.ARW:PhotoFiles.Format.JPEG,!develops());
            if(productUi()){
                InputStream catalog=getAssets().open("CAPMAP.TXT");
                try{captureMap=CaptureMemoryMap.select(CaptureMemoryMap.read(catalog),memory,pixels,new File("/system/etc/memmap"),
                    new CaptureMemoryMap.Bundled(){public File extract(String name)throws IOException{
                        return Assets.extract(new File(getApplicationInfo().sourceDir),name,getCacheDir());
                    }});
                }finally{catalog.close();}
                map=captureMap.file;mapRevision="selected_"+captureMap.entry.revision;
                event("memory_map_selected","memory="+memory+" pixels="+pixels+" revision="+captureMap.entry.revision
                    +" source="+(captureMap.firmware?"firmware":"bundled")+" reviewed_fingerprint="+captureMap.reviewed+" sha256="+captureMap.entry.sha256);
            }else if("reference01".equals(mapRevision)){
                if(!"ILDCSC_MUSASHI8Gb".equals(memory)||!"24".equals(pixels))throw new IOException("当前内存布局尚未适配：diagnostic "+memory+"/"+pixels);
                // These bytes are the original exact-platform reference asset.
                // They are data consumed by Sony's map loader, not a shared library.
                map=Assets.extract(new File(getApplicationInfo().sourceDir),"MAP24R1.BIN",getCacheDir());
                if(map.length()!=1860)throw new IOException("reference map size mismatch");
            }else{
                if(!"ILDCSC_MUSASHI8Gb".equals(memory)||!"24".equals(pixels))throw new IOException("当前内存布局尚未适配：diagnostic "+memory+"/"+pixels);
                map=new File("/system/etc/memmap/libILDCSC_MUSASHI8Gb24m_PictureEffectPlus_00_00.so");
                if(!map.isFile()||map.length()!=1020)throw new IOException("validated firmware map unavailable");
            }
            // Sony AV service resolves native paths outside the Android chroot.
            mapPath="/android"+map.getPath();event("profile","memory="+memory+" pixels="+pixels+" map_revision="+mapRevision+" map="+mapPath);
            sequenceType=Class.forName("com.sony.scalar.hardware.CameraSequence");
            rawType=Class.forName("com.sony.scalar.hardware.CameraSequence$RawData");imageType=Class.forName("com.sony.scalar.graphics.OptimizedImage");
            if(develops())checkPostCaptureApi();
            if(lutSession()&&!initOnly)event("device_memory_api",Native.devicePreflight());
        }else event("pf1_capture_path","platform="+platformVersion+" path=native_jpeg");
        cameraType=Class.forName("com.sony.scalar.hardware.CameraEx");
        capturePixels=pixels;
        if(lutSession()&&!initOnly){
            File custom=RunFiles.file(RunFiles.file(sd,"SONYLUT"),"CUSTOM.CUB");
            File lut;
            if(productUi()){
                long findAt=SystemClock.elapsedRealtime();
                selectedLut=new LutLibrary(ProductFiles.library()).find(getIntent().getStringExtra("lut_id"),getIntent().getStringExtra("lut_dir"));
                event("lut_found","ms="+(SystemClock.elapsedRealtime()-findAt)+" by_directory="+(getIntent().getStringExtra("lut_dir")!=null));
                if(selectedLut==null)throw new IOException("selected LUT is unavailable");
                lut=selectedLut.file;
                ui.post(new Runnable(){public void run(){if(!destroyed&&productHud!=null){productHud.name=selectedLut.name;productHud.tag="";productHud.update();}}});
            }else lut=custom.isFile()?custom:Assets.extract(new File(getApplicationInfo().sourceDir),"COLOR17.CUB",run);
            long loadStart=SystemClock.elapsedRealtime();
            if(productUi()){
                LutBinaryCache.verifySource(selectedLut);
                originalColorOnly=pf1Native()||!NativePreviewCapability.available();
                if(originalColorOnly)event("preview_capability","original_colour_only; full_saved_LUT=true");
                if(automaticNativePreview()&&!originalColorOnly&&PreviewProfileStore.choice(selectedLut).enabled){
                    automaticProfile=PreviewProfileStore.load(selectedLut);
                    if(automaticProfile==null)throw new IOException("请返回 LUT 库生成近似预览");
                    event("preview_profile_loaded","fit_version="+automaticProfile.fitVersion+" mae="+automaticProfile.mae+" warning="+automaticProfile.largeError());
                }
                event("lut_source_verified","ms="+(SystemClock.elapsedRealtime()-loadStart));
                if(pf1Native()){
                    pf1Engine=Native.createCompiled(lut.getPath(),LutBinaryCache.binary(lut).getPath(),selectedLut.id,1);
                    event("lut_load","workers=1 source_and_load_ms="+(SystemClock.elapsedRealtime()-loadStart));
                }else{
                    event("lut_load_begin","workers="+captureMap.workers()+" cache_mib="+captureMap.cacheMiB());
                    lutCache=Native.prepareDeviceLutBudget(lut.getPath(),LutBinaryCache.binary(lut).getPath(),selectedLut.id,captureMap.workers(),captureMap.cacheMiB());
                }
            }else if(pf1Native())pf1Engine=Native.create(lut.getPath(),1);
            else lutCache=Native.prepareDeviceLut(lut.getPath(),4);
            if(!pf1Native())event("lut_load",Native.deviceLutLoadInfo(lutCache)+" source_and_load_ms="+(SystemClock.elapsedRealtime()-loadStart));
            event("lut_prepared","file="+lut);
        }
        prepared=true;ui.post(new Runnable(){public void run(){open();}});
    }catch(Throwable e){failure("prepare",e);}
    finally{workerActive=false;if(!active)ui.post(new Runnable(){public void run(){if(!active)close();}});}}
    private Object listener(String iface,InvocationHandler callback)throws Exception{
        Class<?> type=Class.forName(iface);return Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},callback);
    }
    private void checkPostCaptureApi()throws Exception{
        sequenceType.getMethod("storeImage",imageType,boolean.class);
        for(String name:new String[]{"getWidth","getHeight","getImageFormat","isValid","release"})imageType.getMethod(name);
        rawType.getMethod("isValid");rawType.getMethod("release");
        Class<?> develop=Class.forName("com.sony.scalar.hardware.CameraSequence$DefaultDevelopFilter");
        develop.getConstructor();develop.getMethod("setSource",rawType,boolean.class);
        if(rawPaired())develop.getMethod("setRawFileStoreEnabled",boolean.class);
        for(String name:new String[]{"isSupported","execute","getOutput","release"})develop.getMethod(name);
        event("post_capture_api","develop/image/store declarations present before opening camera");
    }
    private static Object objectMethod(Object proxy,Method method,Object[] args){
        if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);
        if(method.getName().equals("equals"))return proxy==args[0];return "PreJpegProbeListener";
    }
    private void open(){
        if(closing)return;
        if(gate.state()==PreJpegGate.State.FAILED){ui.removeCallbacks(retrySurface);return;}
        if(surfaceGate.waiting(active,prepared,closed)){
            long now=SystemClock.elapsedRealtime();
            if(surfaceWaitStarted<0){surfaceWaitStarted=now;event("surface_wait","waiting for lifecycle callback");}
            if(now-surfaceWaitStarted>=5000){
                ui.removeCallbacks(retrySurface);
                failure("preview_surface_timeout",new IOException("preview surface callbacks unavailable"));close();return;
            }
            ui.removeCallbacks(retrySurface);ui.postDelayed(retrySurface,250);return;
        }
        if(!surfaceGate.claim(active,prepared,closed,holder!=null))return;
        ui.removeCallbacks(retrySurface);surfaceWaitStarted=-1;
        event("surface_ready","lifecycle callback received; Android isValid is not a camera prerequisite");
        try{
            // Start EE after listener registration so its readiness event is not
            // lost during open(). Retain the user's existing shooting settings.
            event("camera_api_lookup","CameraEx.OpenOptions");
            Class<?> openType=Class.forName("com.sony.scalar.hardware.CameraEx$OpenOptions");Object options=openType.newInstance();
            openType.getMethod("setPreview",boolean.class).invoke(options,false);
            event("camera_open_begin","preview=false inherit_setting=default");cameraEx=cameraType.getMethod("open",int.class,openType).invoke(null,0,options);
            camera=(Camera)cameraType.getMethod("getNormalCamera").invoke(cameraEx);Camera.Parameters p=camera.getParameters();Camera.Size size=p.getPictureSize();
            if(productUi())initialCaptureSettings=new CameraExposureDriver(camera).read();
            event("camera_parameters","drive="+p.get("drive-mode")+" storage="+p.get("storage-fmt")+" hdr="+p.get("hdr-mode")+" effect="+p.get("picture-effect")+" scene="+p.get("scene-mode")+" jpeg_quality="+p.get("jpeg-quality")+" size="+(size==null?"null":size.width+"x"+size.height)
                +" color_mode="+p.get("color-mode")+" contrast="+p.get("contrast")+" saturation="+p.get("saturation")+" sharpness="+p.get("sharpness")
                +" picture_effect="+p.get("picture-effect")+" dro_mode="+p.get("dro-mode")+" dro_level="+p.get("dro-level")+" pro_color_mode="+p.get("pro-color-mode"));
            event("camera_zoom",zoomValues(p));
            event("camera_capabilities","drive="+p.get("drive-mode-values")+" sizes="+p.get("picture-size-values")
                +" quality="+p.get("jpeg-quality-values")+" matrix="+p.get("rgb-matrix-supported")+" gamma="+p.get("extended-gamma-table-supported")+" apsc="+apscParameters(p));
            if(productUi()){
                captureGeometry=CaptureGeometry.select(p.get("picture-size-values"),size==null?null:size.width+"x"+size.height,
                    pf1Native()?"unknown":captureMap.entry.memory,pf1Native()?Integer.parseInt(capturePixels):captureMap.entry.pixels);
                event("capture_settings_begin","single/"+captureStorage()+"/"+captureGeometry);
                openCaptureSetup(true);
                p=camera.getParameters();size=p.getPictureSize();event("capture_settings_ready","single/"+captureStorage()+"/"+captureGeometry);
            }
            if(!"single".equals(p.get("drive-mode"))||!captureStorage().equals(p.get("storage-fmt")))throw new IOException("probe requires existing single/JPEG settings");
            if(size==null)throw new IOException("picture-size unavailable");
            captureGeometry.verify(size.width,size.height);
            advertisedSizes=p.get("picture-size-values");developedGeometry=captureGeometry;
            if(photoFiles!=null)photoFiles.expect(captureGeometry);
            if(pf1Native())pf1Photos=new Pf1JpegCapture(sd,captureGeometry);
            if(lutSession()&&!initOnly){
                lutReview=Bitmap.createBitmap(captureGeometry.reviewWidth(),captureGeometry.reviewHeight(),Bitmap.Config.ARGB_8888);
                if(sourceReferenceEnabled||productUi())sourceReference=Bitmap.createBitmap(captureGeometry.reviewWidth(),captureGeometry.reviewHeight(),Bitmap.Config.ARGB_8888);
                event("review_buffers_ready","geometry="+captureGeometry+" review="+captureGeometry.reviewWidth()+"x"+captureGeometry.reviewHeight());
            }
            if(productUi()&&automaticProfile!=null&&(!"true".equals(p.get("rgb-matrix-supported"))||!"true".equals(p.get("extended-gamma-table-supported")))){
                automaticProfile=null;originalColorOnly=true;event("preview_capability","parameters require original colour; full_saved_LUT=true");
            }
            // Explicit recovery for the recorded 0.6.18 transaction: the native
            // close restored quality50 but force-stop left smart zoom disabled.
            // Run within this proven Activity lifecycle, never app_process.
            if(getIntent().getBooleanExtra("restore_smart_zoom",false)){
                if(!"50".equals(p.get(CaptureJpegQuality.KEY))||!"false".equals(p.get("super-resolution-zoom"))||!"false".equals(p.get("precision-zoom"))
                        ||(!"true".equals(p.get("smart-zoom"))&&!"false".equals(p.get("smart-zoom"))))
                    throw new IOException("recovery preconditions differ from recorded original settings");
                if(!"true".equals(p.get("smart-zoom"))){
                    event("recorded_zoom_restore_begin","smart-zoom=true original_run=R54CCEF1");
                    p.set("smart-zoom","true");camera.setParameters(p);
                }
                if(!"true".equals(camera.getParameters().get("smart-zoom")))throw new IOException("smart zoom restore readback failed");
                event("recorded_zoom_restore_done",zoomValues(camera.getParameters()));
            }
            if("develop".equals(phase)&&!"50".equals(p.get(CaptureJpegQuality.KEY)))throw new IOException("accepted Fine control requires jpeg-quality=50; current="+p.get(CaptureJpegQuality.KEY));
            if(normalizeZoom){
                for(String key:ZOOM_KEYS){String value=p.get(key);
                    if(value==null){if(productUi()){event("zoom_unavailable",key);continue;}throw new IOException("missing zoom capability "+key);}
                    if(!"true".equals(value)&&!"false".equals(value))throw new IOException("unknown zoom capability "+key+"="+value);
                    zoomCapabilities.add(key);
                    if(!"false".equals(value)){originalZoom.put(key,value);p.set(key,"false");}}
                if(!originalZoom.isEmpty()){
                    event("zoom_disable_begin",originalZoom.toString());camera.setParameters(p);
                    event("zoom_disable_done",zoomValues(camera.getParameters()));
                }
            }
            if(managedJpegQuality()){
                if(captureSetup==null)openCaptureSetup(false);
                captureQuality=captureSetup.configureQuality(!productUi());
                event("quality_capabilities","values="+captureQuality.advertised);
                event("quality_configured",captureQuality.detail());
            }
            if(productUi()){
                // The camera's own picture review ("自动检视") stays as the user set
                // it. Switched off, the firmware returns to live view 0.1-0.2 s
                // after the shutter, before either record is stored; left on, only
                // after the graded store (ILCE-6300 2.01, 2026-11-16).
                // v0.10.1-beta.1 switched it off for the session.
                openControls();
            }
            registerCameraListeners();
            if(productUi()){
                telemetry=new CaptureTelemetry(this,ui,new CaptureTelemetry.Observer(){
                    public void changed(CaptureReadout values){
                        if(closed||destroyed||productHud==null)return;
                        productHud.readout=values;
                        if(productHud.mode.equals("live")&&productHud.liveInfoVisible)refreshReadouts();
                    }
                });
                Camera.Parameters current=camera.getParameters();
                telemetry.open(cameraEx,current);
                if(zoomGauge){
                    // Read-only, so on any power-zoom optics, lever or not.
                    // Each delivery redraws the zoom bar's own box (PhotoHud.zoomChanged), never the screen.
                    zoomTelemetry=new ZoomTelemetry(ui,productHud.zoom,new ZoomTelemetry.Observer(){
                        public void changed(){if(!closed&&!destroyed&&productHud!=null)productHud.zoomChanged();}
                    },new ZoomTelemetry.Log(){public void log(String name,String detail){event(name,detail);}});
                    zoomTelemetry.open(cameraEx,current,captureModel);
                }
                focusFeedback.clear();
                focusNotifications=new FocusNotifications(ui,focusFeedback,new FocusNotifications.Observer(){
                    public void started(){if(collectFocus())focusSummary.start();}
                    public void done(int status){if(collectFocus())focusSummary.done(status);}
                    public void changed(){showFocus();}
                });
                focusNotifications.open(cameraEx);
                liveHistogram=new CameraHistogram(ui,productHud.liveHistogram,histogramHost);
                // A capability key: the parameters read at open are current for it.
                liveHistogram.open(cameraEx,p.get("preview-analize-supported"));
            }
            event("preview_request_begin","");camera.setPreviewDisplay(holder);camera.startPreview();event("preview_request_done","");
            ui.postDelayed(new Runnable(){public void run(){if(!closed&&gate.state()==PreJpegGate.State.NEW){
                failure("preview_start_timeout",new IOException("no native preview notification; RAW registration skipped"));close();
            }}},5000);
        }catch(Throwable e){failure("open",e);close();}
    }
    private String captureStorage(){return pf1Native()&&rawPaired()?CaptureSetup.RAW_JPEG:"jpeg";}

    private void openCaptureSetup(boolean product)throws Exception{
        final android.content.SharedPreferences memory=getSharedPreferences("viewfinder_controls",0);
        CaptureSetup.Journal journal=new CaptureSetup.Journal(){
            public boolean save(CaptureSetup.Recovery recovery){
                android.content.SharedPreferences.Editor edit=memory.edit();
                if(recovery==null)edit.remove("capture_native").remove("capture_left").remove("capture_requested").remove("capture_jpeg_original");
                else edit.putString("capture_native",NativeSettings.encode(recovery.original))
                    .putString("capture_left",NativeSettings.encode(recovery.left))
                    .putString("capture_requested",NativeSettings.encode(recovery.requested))
                    .putString("capture_jpeg_original",recovery.jpegOriginal);
                boolean saved=edit.commit();
                if(!saved)event("native_settings_error","capture settings commit failed");
                return saved;
            }
        };
        CaptureSetup.Recovery pending=CaptureSetup.Recovery.decode(
            memory.getString("capture_native",null),memory.getString("capture_left",null),
            memory.getString("capture_requested",null),memory.getString("capture_jpeg_original",null));
        if(pending!=null)event("capture_settings_recovery","checking native format and JPEG readback");
        captureSetup=new CaptureSetup(new CameraExposureDriver(camera),captureGeometry,journal,pf1Native());
        captureSetup.open(product,pending,captureStorage());
        if(captureSetup.recoveryIssue()!=null)event("capture_settings_recovery_deferred",captureSetup.recoveryIssue());
    }

    private void observeCaptureQuality(String stage)throws Exception{
        if(captureQuality==null)return;
        captureQuality=captureSetup.observeQuality();
        event(stage,captureQuality.detail());
    }

    private String captureQualityDisplay(){
        return captureQuality==null?"JPEG 跟随相机":captureQuality.display();
    }
    private void onPreviewStarted(){
        event("preview_started","state="+gate.state());
        if(autoPreview!=null&&autoPreview.state()==AutoPreviewGate.State.WAITING){
            ui.post(new Runnable(){public void run(){if(active&&!closed)autoPreview.previewReady();}});return;
        }
        if(previewIsolationProbe()&&isolationBarrier!=null&&active&&!closed
                &&isolationBarrier.state()==PreviewCaptureBarrier.State.WAITING_PREVIEW){
            ui.post(new Runnable(){public void run(){try{
                if(!active||closed)return;
                if(isolationBarrier.previewReady()){
                    event("isolation_capture_ready","baseline_verified=true direct_shutter=true");
                    message("原色已恢复 · 现在可半按对焦、全按拍照");
                    if(productHud!=null){productHud.showPersistentLiveHint("隔离测试：原色已恢复 · 按快门拍一张");productHud.update();}
                }
            }catch(Exception e){isolationBarrier.fail();failure("isolation_unlock",e);}}});return;
        }
        if(active&&!closed&&gate.state()==PreJpegGate.State.REARMING){
            final long shot=gate.shot();
            ui.post(new Runnable(){public void run(){finishRearm(shot);}});return;
        }
        if(!active||closed||gate.state()!=PreJpegGate.State.NEW)return;
        gate.preview();
        // Return to the event loop before issuing the next synchronous vendor RPC.
        ui.post(new Runnable(){public void run(){
            if(!active||closed)return;
            if("preview".equals(phase)){initComplete("camera_only");return;}
            if(pf1Native())configureNativeCapture();else configureSequence();
        }});
    }
    private void initComplete(String scope){
        event("init_done","scope="+scope+" shutter_enabled=false");message("初始化验证完成\n未触发拍摄，正在退出测试。");
        ui.postDelayed(new Runnable(){public void run(){finishCapture();}},1500);
    }
    private void configureSequence(){
        try{
            // The A6300 ScalarDaemon rejects RAW mode while electronic/super-
            // resolution zoom is enabled. Its JNI error cleanup then aborts.
            // Check before calling the vendor entry, including init-only tests.
            Camera.Parameters checked=camera.getParameters();event("raw_preconditions",zoomValues(checked));
            for(String key:ZOOM_KEYS)if((!productUi()||zoomCapabilities.contains(key))&&!"false".equals(checked.get(key)))throw new IOException("RAW requires disabled "+key);
            gate.registering();
            event("sequence_open_begin","");sequence=sequenceType.getMethod("open",cameraType).invoke(null,cameraEx);event("sequence_open_done","");
            Class<?> optionsType=Class.forName("com.sony.scalar.hardware.CameraSequence$Options");
            Class<?> callback=Class.forName("com.sony.scalar.hardware.CameraSequence$ShutterSequenceCallback");
            Object rawListener=rawListener(callback);
            releaseLocks.opened();releaseLocks.registered(true);
            // Match ImagingAdapterImpl.prepare(): first default registration and
            // unlock. The device wrapper disables the old mode before the second
            // callback registration. Keep both calls visible in the SD journal.
            Object defaults=sequenceDefaults(optionsType);
            event("default_register_begin","no memory map; automatic release lock; shutter disabled");
            sequenceType.getMethod("setShutterSequenceCallback",callback,optionsType).invoke(sequence,rawListener,defaults);
            gate.defaultRegistered();event("default_register_done","");
            event("default_unlock_begin","");setReleaseLock(false,"default_unlock");
            gate.defaultUnlocked();event("default_unlock_done","");
            if("defaults".equals(initStage)){gate.defaultsComplete();initComplete("default_registration");return;}
            gate.configuring();
            Object options=optionsType.newInstance();
            optionsType.getMethod("setOption",String.class,String.class).invoke(options,"MEMORY_MAP_FILE",mapPath);
            optionsType.getMethod("setOption",String.class,int.class).invoke(options,"EXPOSURE_COUNT",1);
            optionsType.getMethod("setOption",String.class,int.class).invoke(options,"RECORD_COUNT",paired()?2:1);
            optionsType.getMethod("setOption",String.class,boolean.class).invoke(options,"AUTO_RELEASE_LOCK_ENABLED",true);
            event("register_begin","two-stage map="+mapRevision+" exposure=1 record="+(paired()?2:1)+" automatic release lock");
            sequenceType.getMethod("setShutterSequenceCallback",callback,optionsType).invoke(sequence,rawListener,options);event("register_done","");
            observeCaptureQuality("quality_after_register");
            if(managedJpegQuality()){
                Camera.Size registeredSize=camera.getParameters().getPictureSize();
                if(registeredSize==null)throw new IOException("picture-size unavailable after registration");
                captureGeometry.verify(registeredSize.width,registeredSize.height);
            }
            buildSettingsNotice();
            event("configured_unlock_begin","");setReleaseLock(false,"configured_unlock");event("configured_unlock_done","");
            if(initOnly){gate.registered(true);initComplete("raw_registration");return;}
            if(develops())prepareFilter();
            if(previewIsolationProbe()){
                configureHalfPressFocus(false);
                gate.registered(false);prepareIsolationPreview();return;
            }
            if(automaticNativePreview()&&automaticProfile!=null){
                configureHalfPressFocus(false);
                gate.registered(false);prepareAutomaticPreview();return;
            }
            configureHalfPressFocus(true);
            gate.registered(false);
            startDirectShutter();
            setReleaseLock(false,"after_start_direct");
            event("ready","phase="+phase+" continuous="+continuous);
            if(lutSession()){
                String files=paired()?"原片与成片分别保存":rawPaired()?"保存成片与 RAW":"保存 LUT 成片";
                message("按快门拍照 · "+files+" · "+captureGeometry+" · "+captureQualityDisplay());
            }else message(("handoff".equals(phase)?"接口验证 1：RAW 交还相机保存":
                (managedJpegQuality()?"单张 EXTRA FINE 保存验证":"接口验证 2：索尼显影后直接保存"))
                +"\n请正常半按对焦、全按拍一张。\n本次不添加 LUT。");
            maybeOpenGallery();
        }catch(Throwable e){failure("configure_sequence",e);close();}
    }
    private void buildSettingsNotice(){
        if(productUi()){
            settingsNotice=CaptureSettingsNotice.between(initialCaptureSettings,new CameraExposureDriver(camera).read(),captureQuality);
            initialCaptureSettings=null;
            // 拍摄底色: what the standard look changed for this session.
            String baseNotice=captureBase==null?"":captureBase.notice();
            if(baseNotice.length()>0)settingsNotice=settingsNotice.length()>0?settingsNotice+" · "+baseNotice:"已自动调整："+baseNotice;
            // The footer ("restored on exit") only when something was adjusted.
            settingsNoticeFooter=settingsNotice.length()>0?PhotoHud.SETTINGS_NOTICE_FOOTER:"";
            if(originalColorOnly)settingsNotice+=(settingsNotice.length()>0?" · ":"")+"本机使用原色取景，照片仍应用完整 LUT";
            String followHint=captureBase==null?"":captureBase.followHint();
            if(followHint.length()>0)settingsNotice+=(settingsNotice.length()>0?" · ":"")+followHint;
            if(pictureProfileHintDue())settingsNotice+=(settingsNotice.length()>0?" · ":"")+CaptureBaseLook.PICTURE_PROFILE_HINT;
        }
    }
    private void prepareIsolationPreview()throws Exception{
        // DirectShutter has never been started in this branch. Keep the native
        // release lock too; a Java key filter is not an exposure barrier.
        setReleaseLock(true,"isolation_lock");
        CameraNativePreviewDriver driver=new CameraNativePreviewDriver(cameraEx,camera);previewDriver=driver;
        isolationPreview=new NativePreviewSession(driver);isolationPreview.open();
        java.io.InputStream in=getAssets().open("native-preview/IDENT.PRV");NativePreviewProfile profile;
        try{profile=NativePreviewProfile.read(in,selectedLut.id);}finally{in.close();}
        isolationBarrier=new PreviewCaptureBarrier(new PreviewCaptureBarrier.Driver(){
            public void restoreAndVerify()throws Exception{
                isolationPreview.restore();isolationPreview.requireBaseline();
                event("isolation_baseline_restored","direct_shutter=false native_lock=true quality="+camera.getParameters().get(CaptureJpegQuality.KEY));
            }
            public void restartPreview()throws Exception{
                camera.stopPreview();event("isolation_preview_restart","direct_shutter=false native_lock=true");camera.startPreview();
            }
            public void enableCapture()throws Exception{
                isolationPreview.requireBaseline();
                cameraType.getMethod("startDirectShutter").invoke(cameraEx);directShutterRunning=true;
                setReleaseLock(false,"isolation_enable");
            }
        });
        isolationPreview.apply(profile);event("isolation_preview_ready","direct_shutter=false native_lock=true profile="+profile.cubeSha256);
        message("隔离测试：近似预览 · 快门关闭\n中央键恢复原色并准备拍摄");
        if(productHud!=null){productHud.showPersistentLiveHint("隔离测试：快门关闭 · 中央键准备拍摄");productHud.update();}
    }
    private void prepareIsolationCapture(){
        if(isolationBarrier==null||isolationBarrier.state()!=PreviewCaptureBarrier.State.PREVIEW_ONLY)return;
        try{
            isolationBarrier.prepare();
            ui.postDelayed(new Runnable(){public void run(){
                if(!closed&&isolationBarrier.state()==PreviewCaptureBarrier.State.WAITING_PREVIEW){
                    isolationBarrier.fail();failure("isolation_preview_timeout",new IOException("native preview did not acknowledge restored baseline"));
                }
            }},5000);
        }catch(Exception e){isolationBarrier.fail();failure("isolation_restore",e);}
    }
    private void watchAutomaticTransition(){
        if(autoPreview==null)return;
        final AutoPreviewGate owner=autoPreview;final long token=owner.generation();
        ui.postDelayed(new Runnable(){public void run(){if(active&&!closed&&autoPreview==owner)owner.timeout(token);}},5000);
    }
    private void prepareAutomaticPreview()throws Exception{
        previewDriver=new CameraNativePreviewDriver(cameraEx,camera);
        isolationPreview=new NativePreviewSession(previewDriver);isolationPreview.open();
        final NativePreviewProfile profile=automaticProfile;
        if(profile==null)throw new IOException("preview profile not prepared");
        final Object owner=cameraEx;
        autoPreview=new AutoPreviewGate(new AutoPreviewGate.Driver(){
            public void lock()throws Exception{setReleaseLock(true,"auto_preview_lock");}
            public void stopDirect(final Runnable done)throws Exception{
                event("auto_preview_stop_requested","");
                stopDirectShutter(new Runnable(){public void run(){
                    if(!active||closed||cameraEx!=owner)return;
                    event("auto_preview_shutter_stopped","");done.run();
                }});
                watchAutomaticTransition();
            }
            public void apply()throws Exception{
                isolationPreview.apply(profile);event("auto_preview_applied","direct_shutter=false native_lock=true lut="+profile.cubeSha256);
            }
            public void restore()throws Exception{
                event("auto_preview_restore_begin","");isolationPreview.restore();isolationPreview.requireBaseline();
                event("auto_preview_restored","direct_shutter=false native_lock=true quality="+camera.getParameters().get(CaptureJpegQuality.KEY));
            }
            public void restartPreview()throws Exception{
                camera.stopPreview();camera.startPreview();watchAutomaticTransition();
            }
            public void enable()throws Exception{
                isolationPreview.requireBaseline();
                cameraType.getMethod("startDirectShutter").invoke(cameraEx);directShutterRunning=true;
                setReleaseLock(false,"auto_preview_enable");
                event("auto_preview_capture_ready","baseline_verified=true direct_shutter=true");
            }
        },new AutoPreviewGate.Listener(){
            public void colored(){
                if(gate.state()==PreJpegGate.State.REARMING)completeRearm(gate.shot());
                if(!reviewing&&productHud!=null)productLive();
                event("auto_preview_ready","state="+gate.state());maybeOpenGallery();
            }
            public void ready(){
                if(gate.state()==PreJpegGate.State.READY&&!reviewing&&productHud!=null){productHud.hideLiveHint();productLive();}
            }
            public void failed(Exception error){failure("automatic_preview",error);}
        });
        autoPreview.start();
    }
    private void registerCameraListeners()throws Exception{
        final Object owner=cameraEx;
        for(final String kind:new String[]{"ShutterListener","PreviewStartListener"}){
            final String name="com.sony.scalar.hardware.CameraEx$"+kind;
            Object value=listener(name,new InvocationHandler(){public Object invoke(Object proxy,Method method,Object[] args){
                if(method.getDeclaringClass()==Object.class)return objectMethod(proxy,method,args);
                if(closed||cameraEx!=owner)return null;
                if(kind.equals("ShutterListener")){
                    int status=((Integer)args[0]).intValue();event("shutter","status="+status);
                    if(pf1Native()){nativeShutterStatus(status);return null;}
                    // CameraEx.ShutterListener: OK=0, CANCELED=1, ERROR=2.
                    if(status==0){arm("shutter_callback");shutterNoticed=true;ui.removeCallbacks(unfiredPress);noteExposure();}
                    else if(status==1)cancelShutter("拍摄已取消 · 可重新半按对焦后拍摄",true);
                    else{
                        if(gate.state()==PreJpegGate.State.ARMED||gate.state()==PreJpegGate.State.READY)
                            applyHalfPress(halfPressFocus.shutter(status));
                        if(gate.state()==PreJpegGate.State.ARMED)focusSummary.flush(focusJournal);
                        failure("shutter",new IOException("status "+status));
                    }
                }else onPreviewStarted();return null;
            }});
            cameraType.getMethod("set"+kind,Class.forName(name)).invoke(cameraEx,value);
        }
        if(pf1Native())return;
        storeEvents=new CaptureStoreEvents(owner,new CaptureStoreEvents.Sink(){
            public void named(final int receiptId,final String directory,final String file){
                if(closed||cameraEx!=owner)return;
                if(failureRecords){event("failure_record_receipt","receipt_id="+receiptId+" file="+file);return;}
                if(storeTest!=null){event("named_receipt_ignored","store_test="+storeTest+" file="+file);return;}
                final long shot=gate.shot(),at=SystemClock.elapsedRealtime();
                final long token=storeCompletion==null?0:storeCompletion.token();
                storeObserver.post(new Runnable(){public void run(){
                    if(closed||(!queuedStores&&shot!=gate.shot())){event("stale_store_ignored","event_shot="+shot+" file="+file);return;}
                    event("stored_notification","receipt_id="+receiptId+" dir="+directory+" file="+file+" token="+token+" state="+gate.state());
                    try{if(photoFiles.knownStore(directory,file)){event("duplicate_store_ignored","file="+file);return;}}
                    catch(IOException e){failure("store_path",e);return;}
                    if(storeCompletion!=null){
                        try{storeCompletion.notified(token,directory,file);pollStore(token,shot);}
                        catch(Exception error){event("store_receipt_rejected",cause(error).toString());showStoreRecovery();}
                    }else work.post(new Runnable(){public void run(){verifyStored(directory,file,at);}});
                }});
            }
            public void failed(Throwable error){if(!closed&&cameraEx==owner&&!failureRecords)failure("store_notification",error);}
        });
        final boolean namedReceipt=storeEvents.hasNamedReceipt()&&storeTest==null;
        if(!initOnly&&develops()){
            storeIndex=new CaptureStoreIndex(this,sd);
            CaptureStoreCompletion.Registration registration=storeIndex;
            if("unidentified".equals(storeTest))registration=new CaptureStoreCompletion.Registration(){
                public void begin()throws Exception{storeIndex.begin();}
                public PhotoIndex.Entry saved(){return null;}
                public void accepted(File file)throws Exception{storeIndex.accepted(file);}
            };
            storeCompletion=new CaptureStoreCompletion(photoFiles,registration,namedReceipt);
            event("store_validation","jpeg_header_and_tail");
        }
        queuedStores=productUi()&&develops()&&lutSession()&&!paired()&&storeCompletion!=null;
        event("store_queue","enabled="+queuedStores+(queuedStores&&!namedReceipt?" hand_off_ms="+CaptureStoreCompletion.HANDOFF_MS+" limit_ms="+CaptureStoreCompletion.HANDOFF_LIMIT_MS:""));
        event("store_protocol",(namedReceipt?"named_store_complete_with_index_recovery":"index_and_complete_file; overlap_original=false")+(storeTest==null?"":" store_test="+storeTest+" receipt_available="+storeEvents.hasNamedReceipt()));
    }
    private void storeToCamera(Class<?> type,Object image,boolean releaseSource)throws Exception{
        final long shot=gate.shot();
        final long token;
        try{
            if(recoveryFence!=null)recoveryFence.acquire();
            storeCallStage="index_snapshot";
            ui.post(new Runnable(){public void run(){ui.removeCallbacks(storeWatchdog);ui.postDelayed(storeWatchdog,1000);}});
            token=storeCompletion==null?0:paired()&&(originalFile!=null||originalHandedOff)&&gate.state()==PreJpegGate.State.SAVING
                ?storeCompletion.beginFinalStore(SystemClock.elapsedRealtime()):storeCompletion.begin(SystemClock.elapsedRealtime());recoveryNoticeShown=false;
        }
        catch(Exception error){
            // Callers have handed ownership over when releaseSource is true.
            // A failed index snapshot occurs before Sony receives that image.
            if(releaseSource)release(image);throw error;
        }
        storeCallStage="native_store";storeRpcActive=true;
        if(storeCompletion!=null){
            storeCompletion.rpcStarted(token);
            scheduleStorePoll(token,shot,200);
            ui.post(new Runnable(){public void run(){ui.removeCallbacks(storeWatchdog);ui.postDelayed(storeWatchdog,1000);}});
        }
        storesIssued++;
        try{sequenceType.getMethod("storeImage",type,boolean.class).invoke(sequence,image,releaseSource);}
        finally{
            storeCallStage="store_returned";storeRpcActive=false;
            if(storeCompletion!=null){
                storeCompletion.rpcReturned(token);
                scheduleStorePoll(token,shot,200);
                if(recoveryNoticeShown){recoveryNoticeShown=false;showStoreRecovery();}
            }
        }
    }
    private void scheduleStorePoll(final long token,final long shot,final long delay){
        // All poll scheduling, callbacks and file/index reads share this queue.
        // It remains independent of the potentially blocked native-call worker.
        storeObserver.post(new Runnable(){public void run(){
            if(closed||storeCompletion==null||!storeCompletion.active(token))return;
            if(pendingStorePoll!=null)storeObserver.removeCallbacks(pendingStorePoll);
            pendingStorePoll=new Runnable(){public void run(){pollStore(token,shot);}};
            storeObserver.postDelayed(pendingStorePoll,delay);
        }});
    }
    private void pollStore(final long token,final long shot){
        if(closed||(!queuedStores&&shot!=gate.shot())||storeCompletion==null||!storeCompletion.active(token))return;
        if(pendingStorePoll!=null){storeObserver.removeCallbacks(pendingStorePoll);pendingStorePoll=null;}
        storeObserverAt=SystemClock.elapsedRealtime();
        try{
            final CaptureStoreCompletion.Receipt receipt=storeCompletion.poll(token,storeObserverAt);
            if(receipt!=null&&queuedStores){queuedConfirmed(token,receipt);return;}
            if(receipt!=null){
                work.post(new Runnable(){public void run(){
                    if(closed||shot!=gate.shot())return;
                    if(receipt.stopRequested)stopAfterStore=true;
                    File file=receipt.file;
                    event(receipt.recovered?"store_recovered":"store_confirmed","file="+file+" token="+token+" recovered="+receipt.recovered+" confirmation="+(receipt.predicted?"dcf_prediction":receipt.recovered?"index_recovery":"named_receipt")+" "+storeCompletion.diagnostics());
                    long confirmedAt=SystemClock.elapsedRealtime();
                    if(lutSession())verifyPairStore(file,confirmedAt);
                    else verifyStored("DCIM/"+file.getParentFile().getName()+"/",file.getName(),confirmedAt);
                }});return;
            }
            if(storeCompletion.overdue(token,SystemClock.elapsedRealtime()))showStoreRecovery();
        }catch(final CaptureStoreCompletion.ConfirmedInvalid error){
            QueuedShot q=queued;
            if(queuedStores&&q!=null){q.failed=true;synchronized(storeTurn){storeTurn.notifyAll();}}
            work.post(new Runnable(){public void run(){
                photoFiles.accepted(error.file);
                if(gate.state()==PreJpegGate.State.ORIGINAL_SAVING)originalFile=error.file;
                event("store_confirmed_invalid","file preserved; no further store");
                failure("stored_geometry",error);
                if(!active)ui.post(new Runnable(){public void run(){close();}});
            }});return;
        }catch(Throwable error){
            storeCompletion.readFailed(error);
            android.util.Log.w("SonyPreJpeg","store_recovery_read_failed",error);
            if(storeCompletion.overdue(token,SystemClock.elapsedRealtime()))showStoreRecovery();
        }
        storeObserverAt=SystemClock.elapsedRealtime();
        if(queuedStores&&storeCompletion.handOff(token,storeObserverAt)){queuedHandedOff(token);return;}
        if(productUi()&&paired()&&storeCompletion.handOff(token,storeObserverAt)){pairHandedOff(token,shot);return;}
        if(storeCompletion.active(token))scheduleStorePoll(token,shot,recoveryNoticeShown?1000:200);
    }
    private String procWait(String name,boolean firstToken){
        if(captureWorkerTid<=0)return "unavailable";
        try{FileInputStream in=new FileInputStream("/proc/self/task/"+captureWorkerTid+"/"+name);
            try{byte[] data=new byte[256];int n=in.read(data);String value=n>0?new String(data,0,n,"UTF-8").trim():"empty";
                return firstToken?value.split("\\s+")[0]:value;
            }finally{in.close();}
        }catch(IOException error){return "unavailable";}
    }
    private void recoverySnapshot(String reason){
        if(recoveryFence==null)return;
        StringBuilder detail=new StringBuilder("reason=").append(reason).append(" uptime_ms=").append(SystemClock.elapsedRealtime())
            .append(" stage=").append(storeCallStage).append(" shot=").append(gate.shot()).append(" state=").append(gate.state()).append(" rpc_active=").append(storeRpcActive)
            .append(" disk_confirmed=").append(storeCompletion!=null&&storeCompletion.confirmed())
            .append(' ').append(storeCompletion==null?"confirmation=none":storeCompletion.diagnostics())
            .append(' ').append(storeIndex==null?"index_worker=none":storeIndex.diagnostics())
            .append(" observer_last_ms=").append(storeObserverAt).append(" detached=").append(recoveryDetached).append('\n');
        detail.append("worker_tid=").append(captureWorkerTid).append(" wchan=").append(procWait("wchan",false)).append(" syscall=").append(procWait("syscall",true)).append('\n');
        // Durable journal copy on the confirmation thread: a hung capture must still
        // leave its wait state on SD, but the UI watchdog never waits on SD itself.
        final String waitState=detail.toString().replace('\n',' ').trim();
        if(storeObserver!=null)storeObserver.post(new Runnable(){public void run(){event("store_wait",waitState);}});
        if(thread!=null){detail.append("worker_state=").append(thread.getState()).append('\n');
            StackTraceElement[] frames=thread.getStackTrace();
            for(int i=0;i<Math.min(12,frames.length);i++)detail.append(frames[i].getClassName()).append('.').append(frames[i].getMethodName()).append(" native=").append(frames[i].isNativeMethod()).append('\n');}
        try{recoveryFence.snapshot(detail.toString());}catch(IOException error){
            android.util.Log.w("SonyPreJpeg","recovery_snapshot_failed",error);
            final String reasonText=cause(error).toString();
            if(storeObserver!=null)storeObserver.post(new Runnable(){public void run(){event("recovery_snapshot_failed",reasonText);}});
        }
    }
    private void showStoreRecovery(){
        recoveryNoticeShown=true;
        ui.post(new Runnable(){public void run(){
            if(destroyed||!active||closed||storeCompletion==null||!storeCompletion.pending())return;
            endProcessing();
            if(productHud!=null){productHud.mode="error";productHud.detail=stopAfterStore?"正在结束此次拍摄":"正在核验照片保存";
                String stage=storeCompletion.stage();
                productHud.progress=storeRpcActive?"正在等待相机完成保存。"
                    :stage.equals("index_error")?"照片索引查询失败，正在重试。"
                    :stage.equals("file_error")?"照片读取失败，正在重试。"
                    :stage.equals("await_notification")?"正在等待相机保存完成通知。"
                    :stage.equals("await_index")||stage.equals("index_query")?"正在等待相机照片索引更新。"
                    :"正在检查已保存照片的完整性。";
                productHud.footer=storeCompletion.overdue(storeCompletion.token(),SystemClock.elapsedRealtime())?"MENU 返回 LUT 库，后台继续核验":"MENU 完成本次保存后返回";productHud.update();}
        }});
    }
    private void setReleaseLock(boolean lock,String site)throws Exception{
        sequenceType.getMethod("setReleaseLock",boolean.class).invoke(sequence,lock);
        releaseLocks.call(lock,site);
    }
    private Object rawListener(Class<?> callback)throws Exception{
        return listener(callback.getName(),new InvocationHandler(){public Object invoke(Object proxy,Method method,Object[] args){
            if(method.getDeclaringClass()==Object.class)return objectMethod(proxy,method,args);
            if(!closed&&method.getName().equals("onShutterSequence"))receiveRaw(args[0]);return null;
        }});
    }
    private static Object sequenceDefaults(Class<?> optionsType)throws Exception{
        Object defaults=optionsType.newInstance();
        optionsType.getMethod("setOption",String.class,boolean.class).invoke(defaults,"AUTO_RELEASE_LOCK_ENABLED",true);
        return defaults;
    }

    private void startDirectShutter()throws Exception{
        cameraType.getMethod("startDirectShutter").invoke(cameraEx);
        directShutterRunning=true;
    }

    /** HW==1: CameraEx.AutoPictureReviewControl with no review time. */
    private void disablePictureReview(){
        if(pictureReview!=null&&pictureReview.attached())return;
        try{
            final Class<?> type=Class.forName("com.sony.scalar.hardware.CameraEx$AutoPictureReviewControl");
            final Object control=type.newInstance(),owner=cameraEx;
            cameraType.getMethod("setAutoPictureReviewControl",type).invoke(owner,control);
            PictureReviewHold hold=new PictureReviewHold();pictureReview=hold;
            int original=hold.disable(new PictureReviewHold.Driver(){
                public int time()throws Exception{return ((Integer)type.getMethod("getPictureReviewTime").invoke(control)).intValue();}
                public void set(int seconds)throws Exception{type.getMethod("setPictureReviewTime",int.class).invoke(control,seconds);}
                public void detach()throws Exception{cameraType.getMethod("setAutoPictureReviewControl",type).invoke(owner,(Object)null);}
            });
            event("picture_review","attached=true review_seconds=0 native_seconds="+original);
        }catch(Throwable error){event("picture_review_error","attached="+(pictureReview!=null)+" "+cause(error));}
    }
    private void restorePictureReview(){
        PictureReviewHold hold=pictureReview;pictureReview=null;
        if(hold==null)return;
        try{
            boolean written=hold.restore();
            event("picture_review_restored","native_seconds="+hold.original()+" written="+written+" detached=true");
        }catch(Throwable error){event("picture_review_restore_error",cause(error).toString());}
    }
    private void configureNativeCapture(){
        try{
            if(initOnly){initComplete("camera_only");return;}
            if(pf1Engine==0)throw new IOException("selected LUT is unavailable");
            buildSettingsNotice();
            configureHalfPressFocus(true);
            disablePictureReview();
            snapshotForNativeShutter(0);
        }catch(Throwable error){failure("native_shutter_setup",error);close();}
    }

    /** Capture the card baseline before letting either shutter expose. Sony's
     * DirectShutter can expose before Android delivers the S2 key event. */
    private void snapshotForNativeShutter(final long rearmShot){
        workerActive=true;
        work.post(new Runnable(){public void run(){
            Throwable problem=null;
            try{pf1Photos.snapshot();}catch(Throwable error){problem=error;}
            final Throwable result=problem;
            ui.post(new Runnable(){public void run(){
                workerActive=false;
                if(!active||destroyed||closing){close();return;}
                if(gate.state()==PreJpegGate.State.FAILED){close();return;}
                if(result!=null){failure("native_photo_snapshot",result);close();return;}
                if(exitAfterWrites){recordPair();finishAfterWrites();return;}
                try{
                    Camera.Parameters p=camera.getParameters();
                    pf1Look=" dro_mode="+p.get("dro-mode")+" picture_effect="+p.get("picture-effect");
                    if(!pf1Shutter.software())startDirectShutter();
                    if(rearmShot!=0)completeRearm(rearmShot);
                    else{
                        gate.nativeReady();
                        event("ready","phase="+phase+" continuous="+continuous);
                        message("按快门拍照 · "+captureQualityDisplay());
                        maybeOpenGallery();
                    }
                }catch(Throwable error){failure("native_shutter_start",error);close();}
            }});
        }});
    }

    private void nativeShutterStatus(final int shutterStatus){
        // Use the opening looper for both key and CameraEx events.
        if(android.os.Looper.myLooper()!=ui.getLooper()){
            final Object owner=cameraEx;
            ui.post(new Runnable(){public void run(){if(owner==cameraEx&&!closed)nativeShutterStatus(shutterStatus);}});
            return;
        }
        PreJpegGate.State state=gate.state();
        event("pf1_native_capture","shutter_status="+shutterStatus+" state="+state+pf1Look);
        if(shutterStatus==0){
            if(state==PreJpegGate.State.NATIVE_JPEG&&pf1Shutter.software()){
                pf1Status=0;pf1Shutter.exposed();
                return; // the fallback is already watching the card
            }
            if(state==PreJpegGate.State.READY&&directShutterRunning)arm("shutter_callback");
            if(gate.state()!=PreJpegGate.State.ARMED)return;
            pf1Status=0;
            pf1Shutter.exposed();
            observeNativePhoto(Pf1JpegCapture.WRITE_TIMEOUT_MS);
            if(!closing)stopNativeDirect(false);
            return;
        }
        if(state==PreJpegGate.State.NATIVE_JPEG&&pf1Shutter.software()&&pf1Status!=0){
            pf1Status=shutterStatus;
            pf1Shutter.takeEnded();
            return;
        }
        if(state!=PreJpegGate.State.ARMED||pf1Shutter.switching())return;
        pf1Status=shutterStatus;
        if(shutterStatus==1){
            pf1Shutter.takeEnded();
            boolean qualified=Pf1ShutterProtocol.qualifiesCancellation(SystemClock.elapsedRealtime()-pressAt,focusMode(),pf1AfConfirmed);
            if(active&&pf1Shutter.canceled("physical_full_press".equals(timingOrigin),qualified)){
                clearNativeExposureTimeout();
                stopNativeDirect(true);
                return;
            }
            clearNativeExposureTimeout();
            cancelShutter("拍摄已取消 · 可重新半按对焦后拍摄",true);
            if(exitAfterWrites)finishAfterWrites();
        }else{
            clearNativeExposureTimeout();
            failure("native_shutter",new IOException("status "+shutterStatus));close();
        }
    }

    /** One stop slot for the fallback retry and the normal between-shots
     * pause. A successful shutter event racing the stop wins over the retry. */
    private void stopNativeDirect(boolean fallback){
        if(!directShutterRunning||pf1StopTimeout!=null)return;
        pf1StopTimeout=new Runnable(){public void run(){
            pf1StopTimeout=null;
            directShutterStop.abandon();
            if(!closed){
                failure("native_shutter_stop",new IOException("camera did not acknowledge the shutter stop"));
                close();
            }
        }};
        ui.postDelayed(pf1StopTimeout,2000);
        try{
            stopDirectShutter(new Runnable(){public void run(){
                ui.removeCallbacks(pf1StopTimeout);pf1StopTimeout=null;
                if(closing||closed)return;
                if(pf1Shutter.switching()){
                    ui.post(new Runnable(){public void run(){
                        if(closed||!pf1Shutter.stopped()||gate.state()!=PreJpegGate.State.ARMED)return;
                        if(!active||exitAfterWrites){
                            cancelShutter("",false);
                            if(exitAfterWrites)finishAfterWrites();
                            return;
                        }
                        event("pf1_native_fallback","shutter_status=1 retry=same_press call=Camera.takePicture"+pf1Look);
                        takeNativePicture();
                    }});
                }else deliverNativeShot();
            }});
        }catch(Throwable error){
            ui.removeCallbacks(pf1StopTimeout);pf1StopTimeout=null;
            if(fallback)event("pf1_native_fallback","stop_error="+cause(error));
            failure("native_shutter_stop",error);close();
        }
    }

    private void clearNativeExposureTimeout(){
        if(pf1ExposureTimeout!=null){ui.removeCallbacks(pf1ExposureTimeout);pf1ExposureTimeout=null;}
    }

    private void watchNativeExposure(final long shot){
        clearNativeExposureTimeout();
        pf1ExposureTimeout=new Runnable(){public void run(){
            pf1ExposureTimeout=null;
            if(closed||gate.shot()!=shot||gate.state()!=PreJpegGate.State.ARMED)return;
            event("pf1_native_capture","shutter_status=missing elapsed_ms="+(SystemClock.elapsedRealtime()-pressAt)+pf1Look);
            // The camera may have accepted the press without a notification.
            // Close the session before arming against another DCIM snapshot.
            failure("native_shutter_timeout",new IOException("camera did not confirm exposure"));close();
        }};
        ui.postDelayed(pf1ExposureTimeout,35000);
    }

    private void takeNativePicture(){
        if(!pf1Shutter.take())return;
        try{
            // Single-shot JPEG is written by Sony with all callbacks null.
            // Neither S2-up nor AF release cancels this take. Some firmware
            // may omit the extended shutter event for this ordinary API;
            // a complete, unique DCIM JPEG also confirms the exposure.
            pf1Status=-1;
            camera.takePicture(null,null,null);
            if(gate.state()==PreJpegGate.State.ARMED)observeNativePhoto(55000);
        }catch(Throwable error){
            clearNativeExposureTimeout();
            if(pf1Shutter.takeEnded())cancelNativeTake("take_error");
            failure("native_take_picture",error);close();
        }
    }

    private void cancelNativeTake(String reason){
        try{cameraType.getMethod("cancelTakePicture").invoke(cameraEx);event("pf1_native_capture","take_cancel reason="+reason);}
        catch(Throwable error){event("pf1_native_capture","take_cancel_error reason="+reason+" "+cause(error));}
    }

    private void observeNativePhoto(final long timeout){
        clearNativeExposureTimeout();
        gate.nativeExposed();
        halfPressFocus.shutter(0);focusSummary.flush(focusJournal);
        workerActive=true;
        processing(CaptureProgress.Stage.CAPTURE,"正在等待照片保存");
        ui.removeCallbacks(restoreGraphics);ui.postDelayed(restoreGraphics,300);
        work.post(new Runnable(){public void run(){processNativePhoto(timeout);}});
    }

    private static long dalvikUsed(){
        Runtime heap=Runtime.getRuntime();
        return heap.totalMemory()-heap.freeMemory();
    }

    private void processNativePhoto(long timeout){
        long waitStart=SystemClock.elapsedRealtime();
        long dalvikBefore=dalvikUsed(),nativeBefore=android.os.Debug.getNativeHeapAllocatedSize();
        try{
            final Pf1JpegCapture.Shot shot=pf1Photos.await(pf1Clock,timeout);
            pf1SourceFound=true;
            final long waitMs=SystemClock.elapsedRealtime()-waitStart;
            pf1Orientation=JpegPreview.orientation(shot.file);
            long gradeStart=SystemClock.elapsedRealtime();
            final long[] encoderSample=new long[3];
            processing(CaptureProgress.Stage.GRADE,"正在应用 LUT");
            gradedFile=pf1Photos.publish(shot,paired(),new Pf1JpegCapture.Encoder(){
                public void encode(File source,File temporary){
                    long started=SystemClock.elapsedRealtime();
                    String stats=Native.fileWithReview(pf1Engine,source.getPath(),temporary.getPath(),100,sourceReference,lutReview);
                    encoderSample[0]=SystemClock.elapsedRealtime()-started;
                    encoderSample[1]=dalvikUsed();encoderSample[2]=android.os.Debug.getNativeHeapAllocatedSize();
                    event("lut_done",stats);
                }
            },new Pf1JpegCapture.Progress(){public void saving(){
                processing(CaptureProgress.Stage.SAVE,"正在保存成片");
            }});
            originalFile=paired()?shot.file:null;lutApplied=true;
            event("pf1_native_capture","shutter_status="+pf1Status+" dcim_file="+shot.file.getName()
                +" wait_ms="+waitMs+" lut_process_ms="+encoderSample[0]+" lut_and_save_ms="+(SystemClock.elapsedRealtime()-gradeStart)
                +" output_bytes="+gradedFile.length()+" dalvik_peak_sample_bytes="+Math.max(dalvikBefore,encoderSample[1])
                +" dalvik_limit_bytes="+Runtime.getRuntime().maxMemory()
                +" native_peak_sample_bytes="+Math.max(nativeBefore,encoderSample[2])+pf1Look);
            if(gate.state()==PreJpegGate.State.NATIVE_JPEG)gate.nativeSaved();
        }catch(Throwable error){
            event("pf1_native_capture","shutter_status="+pf1Status+" source_found="+pf1SourceFound
                +" elapsed_ms="+(SystemClock.elapsedRealtime()-waitStart)+" error="+cause(error)+pf1Look);
            failure("native_photo",error);
        }finally{
            ui.post(new Runnable(){public void run(){
                workerActive=false;
                if(pf1Shutter.takeEnded()&&gate.state()==PreJpegGate.State.FAILED)cancelNativeTake("wait_failed");
                if(gate.state()==PreJpegGate.State.FAILED){close();return;}
                deliverNativeShot();
            }});
        }
    }

    private void setShotReview(Bitmap image){
        if(pf1Native())review.replaceBitmap(image,pf1Orientation);
        else review.setImageBitmap(image);
    }

    private void deliverNativeShot(){
        if(workerActive||gate.state()!=PreJpegGate.State.SAVED)return;
        if(closing||!active||destroyed){close();return;}
        if(directShutterRunning)return;
        if(exitAfterWrites){recordPair();finishAfterWrites();return;}
        try{
            endProcessing();
            if(!pf1Shutter.software())camera.stopPreview();
            setShotReview(lutReview);reviewing=true;awaitFirstFrame=true;
            review.setVisibility(View.VISIBLE);review.invalidate();reviewHistogram(lutReview);
        }catch(Throwable error){failure("native_photo_review",error);close();}
    }

    private void noteExposure(){releaseLocks.exposure();}

    private void configureHalfPressFocus(boolean directShutter){
        HalfPressFocus.Driver driver=HalfPressFocus.driver(platformVersion,directShutter);
        halfPressFocus=new HalfPressFocus(driver);
        event("focus_driver","af_driver="+driver.label+" platform="+platformVersion);
    }

    private boolean collectFocus(){
        PreJpegGate.State state=gate.state();
        return !closed&&gallery==null&&(state==PreJpegGate.State.READY||state==PreJpegGate.State.ARMED);
    }

    private String focusMode(){
        try{return camera.getParameters().get("focus-mode");}
        catch(RuntimeException error){event("af_mode_unavailable",cause(error).toString());return null;}
    }

    private void applyHalfPress(HalfPressFocus.Action action){
        if(action==HalfPressFocus.Action.NONE||camera==null)return;
        final long token=halfPressFocus.request();
        if(pf1Native())pf1AfConfirmed=false;
        try{
            if(action==HalfPressFocus.Action.START){
                // Picture Effect+ SpinalExecutor inherits the public Camera API.
                // quick-af-values on PF1 may omit af_woaf. Use plain AF and leave
                // the firmware's AF/AE behavior parameters alone.
                final HalfPressFocus owner=halfPressFocus;
                camera.autoFocus(new Camera.AutoFocusCallback(){
                    public void onAutoFocus(boolean success,Camera source){
                        if(!closed&&source==camera){
                            if(pf1Native()&&owner.pending()&&token==owner.request())pf1AfConfirmed=success;
                            event("af_callback","success="+success+" request="+token);owner.afDone(token);
                        }
                    }
                });
            }else camera.cancelAutoFocus();
        }catch(RuntimeException error){
            if(action==HalfPressFocus.Action.START)halfPressFocus.requestFailed(token);
            event("af_request_error","action="+action+" "+cause(error));
        }
    }

    private void cancelShutter(String hint,boolean firmwareCanceled){
        ui.removeCallbacks(unfiredPress);
        if(gate.state()!=PreJpegGate.State.ARMED){
            if(gate.state()==PreJpegGate.State.READY)applyHalfPress(halfPressFocus.shutter(1));
            event("shutter_cancel_ignored","state="+gate.state());return;
        }
        boolean app=halfPressFocus.driver==HalfPressFocus.Driver.APP;
        boolean requested=halfPressFocus.requested();
        String af="af_driver="+halfPressFocus.driver.label+" af_requested="+requested+" af_last="+focusSummary.last();
        if(firmwareCanceled&&!app&&!focusSummary.started()){
            String mode=focusMode();
            if(mode!=null&&!"manual".equals(mode))event("af_not_started_before_cancel","focus_mode="+mode);
        }
        boolean warning=focusSummary.focusWarning(app&&(requested||HalfPressFocus.wants(focusMode())),
            requested&&!halfPressFocus.pending());
        focusSummary.flush(focusJournal);
        try{
            if(!gate.cancelShutter())return;
            applyHalfPress(halfPressFocus.shutter(1));
            if(closing||!active){
                event("shutter_canceled","ready=true filter_preserved=true "+af);
                close();
                return;
            }
            if(autoPreview==null&&!pf1Native())setReleaseLock(false,"cancel");
            endProcessing();reviewing=false;clearOriginalReview();
            review.setImageBitmap(null);review.setVisibility(View.INVISIBLE);
            if(active)review.showGraphicsOutput();
            String message=warning?"未合焦，快门未释放（相机为对焦优先）":hint;
            if(productHud!=null){status.setVisibility(View.GONE);productLive();
                productHud.detail=message;productHud.showLiveHint(message);productHud.update();}
            else{status.setText(warning?message:"拍摄已取消 · 可重新拍摄");status.setVisibility(View.VISIBLE);}
            event("shutter_canceled","ready=true filter_preserved="+!pf1Native()+" "+af);
            if(autoPreview!=null)autoPreview.shotCanceled();
            maybeOpenGallery();
        }catch(Throwable e){failure("cancel_recovery",e);}
    }
    private void arm(String origin){
        if(gate.state()==PreJpegGate.State.READY&&autoPreview!=null&&!autoPreview.shotStarted()){
            autoPreview.fail(new IOException("shutter before preview baseline barrier: "+origin));return;
        }
        if(gate.arm()){
        shutterNoticed=false;
        if(pf1Native()){pf1Status=-1;pf1SourceFound=false;}
        final long shot=gate.shot();processingProgress.begin(shot);pressAt=SystemClock.elapsedRealtime();timingOrigin=origin;journalAtPress=journalWriteMs();
        originalFile=null;gradedFile=null;originalHandedOff=false;gradedHandedOff=false;displayedAt=0;nextReadyAt=0;awaitFirstFrame=false;lutApplied=false;
        // Bodies with the completed-store callback grade while the original is
        // being written: pixel-checked on ILCE-6300 2.01, and the A7R II port of
        // this engine has run the same way for all its users (ILCE-7RM2 4.01).
        overlapThisShot=paired()&&overlapOriginal&&storeEvents!=null&&storeEvents.hasNamedReceipt()&&storeTest==null
                &&(!alternateOverlap||shot%2==0);
        event("armed","origin="+origin+" lut_cache_reused="+(shot>1)+" overlap_original="+overlapThisShot);
        ui.post(new Runnable(){public void run(){if(shot==gate.shot()){clearOriginalReview();reviewing=false;review.setVisibility(View.INVISIBLE);review.setImageBitmap(null);}}});
        developEnabledThisShot=!pf1Native()&&productUi()&&getIntent().getBooleanExtra("develop_animation",true)
                &&(!getIntent().getBooleanExtra("develop_animation_alternate",false)||shot%2==1);
        if(productHud!=null){productHud.hideLiveHint();productHud.liveHistogram.clear();productHud.beginDeveloping(shot,developEnabledThisShot);}
        event("develop_animation_mode","enabled="+developEnabledThisShot);
        processing(CaptureProgress.Stage.CAPTURE,"正在拍摄");
        if(pf1Native()){watchNativeExposure(shot);return;}
        ui.postDelayed(new Runnable(){public void run(){if(gate.busyShot(shot)){
            if(stopAfterStore)return;
            if(storeCompletion!=null&&storeCompletion.pending()){showStoreRecovery();return;}
            endProcessing();
            if(active&&review!=null)try{review.showGraphicsOutput();}catch(Exception e){android.util.Log.e("SonyPreJpeg","timeout_graphics_restore_failed",e);}
            event("timeout","state="+gate.state());message("接口等待超过 25 秒\n请保留当前页面，读取日志。");
        }}},25000);
    }}
    private void receiveRaw(final Object raw){
        try{
            // RAW delivery is itself evidence of a physical exposure. Some
            // bodies can omit/reorder the earlier key/shutter notification.
            // arm still enforces the original-colour preview barrier.
            if(gate.state()==PreJpegGate.State.READY)arm("raw_callback_without_shutter_notice");
            gate.raw();
            noteExposure();
            halfPressFocus.shutter(0);focusSummary.flush(focusJournal);
            rawAt=SystemClock.elapsedRealtime();event("raw_received","from_press_ms="+(rawAt-pressAt));workerActive=true;
            processing(develops()?CaptureProgress.Stage.DEVELOP:CaptureProgress.Stage.SAVE,develops()?"正在显影":"正在保存原片");
            // RAW delivery confirms exposure is complete. Follow Sony's
            // progress-layout protocol: draw first, restore graphics 300ms later.
            ui.post(new Runnable(){public void run(){ui.removeCallbacks(restoreGraphics);ui.postDelayed(restoreGraphics,300);}});
            work.post(new Runnable(){public void run(){process(raw);}});
        }catch(Throwable e){
            // A rejected callback still transfers RAW ownership to us. Release
            // it so camera teardown cannot wait forever for an orphaned buffer.
            release(raw);event("unexpected_raw",cause(e).toString());
            if(gate.state()!=PreJpegGate.State.FAILED)failure("raw_state",e);
        }
    }
    /** Work thread, a failure after exposure. Sony keeps the camera until every
     * record declared by RECORD_COUNT is stored: with them missing,
     * CameraEx.release blocked forever in CameraHardwareDiadem::release
     * (SDComIPC::sendSync) and only a power cycle recovered (A6300 2.01 forced
     * failure after develop, 2026-11-29; NAS 俯瞰风景 ILCE-7RM2 4.00 and
     * 298007 ILCE-7M2 4.01 in APS-C). Store the developed image still held,
     * as it is, into the missing records; the card gets an ungraded photo
     * instead of a hung camera. Returns true when Sony now owns the image. */
    private boolean completeDeclaredRecords(Object image,String where){
        int missing=(paired()?2:1)-storesIssued;
        if(missing<=0||image==null||sequence==null||!develops())return false;
        if(storeCompletion!=null&&storeCompletion.pending()){event("failure_records_skipped","where="+where+" store_pending=true missing="+missing);return false;}
        boolean owned=false;
        try{
            if(!((Boolean)imageType.getMethod("isValid").invoke(image)).booleanValue()){
                event("failure_records_skipped","where="+where+" image_invalid=true missing="+missing);return false;
            }
            failureRecords=true;failureRecordsGraded=lutApplied;
            event("failure_records_begin","where="+where+" missing="+missing+" lut_applied="+lutApplied);
            Method store=sequenceType.getMethod("storeImage",imageType,boolean.class);
            for(int i=1;i<=missing;i++){
                boolean last=i==missing;long at=SystemClock.elapsedRealtime();
                storesIssued++;owned=last; // As in storeToCamera: once handed over, never release it here.
                store.invoke(sequence,image,last);failureRecordsStored++;
                event("failure_record_stored","record="+i+"/"+missing+" release_source="+last+" call_ms="+(SystemClock.elapsedRealtime()-at));
            }
        }catch(Throwable e){event("failure_records_error","where="+where+" "+cause(e));}
        return owned;
    }
    private void process(Object raw){Object image=null;boolean rawTransferred=false,imageTransferred=false;
        storesIssued=0;
        try{
            if(develops()){
                Object f=filter;event("develop_begin","release_source=true raw_file_store="+rawPaired());long begin=SystemClock.elapsedRealtime();
                f.getClass().getMethod("setSource",rawType,boolean.class).invoke(f,raw,true);
                rawTransferred=true;
                if(rawPaired()){
                    // 2026-11-20 A6300: storeImage(RawData) after a develop that
                    // kept the RAW never returned, and a develop with RAW file
                    // store wrote nothing until a store. Mark the RAW here and
                    // let the single graded store write it.
                    f.getClass().getMethod("setRawFileStoreEnabled",boolean.class).invoke(f,true);
                    event("raw_file_store","enabled="+f.getClass().getMethod("isRawFileStoreEnabled").invoke(f));
                }
                if(!((Boolean)f.getClass().getMethod("execute").invoke(f)).booleanValue())throw new IOException("develop returned false");
                image=f.getClass().getMethod("getOutput").invoke(f);if(image==null)throw new IOException("develop returned no image");
                event("develop_done","ms="+(SystemClock.elapsedRealtime()-begin)+" raw_valid="+rawType.getMethod("isValid").invoke(raw));
                f.getClass().getMethod("release").invoke(f);filter=null;
                int w=((Integer)imageType.getMethod("getWidth").invoke(image)).intValue(),h=((Integer)imageType.getMethod("getHeight").invoke(image)).intValue();
                int format=((Integer)imageType.getMethod("getImageFormat").invoke(image)).intValue();
                event("image","width="+w+" height="+h+" format="+format+" "+Native.deviceInfo(image));
                if(failAfterDevelop)throw new IOException("store_test=fail_after_develop: forced failure after develop");
                CaptureGeometry developed=captureGeometry.developed(w,h,advertisedSizes);
                if(!developed.same(developedGeometry)){
                    // Saved JPEGs are checked against what was developed.
                    event("developed_geometry","requested="+captureGeometry+" developed="+developed+(developed==captureGeometry?"":" crop=true"));
                    developedGeometry=developed;if(photoFiles!=null)photoFiles.expect(developed);
                }
                if(format!=0)throw new IOException("unexpected developed image format");
                if(sourceReference!=null){
                    long referenceAt=SystemClock.elapsedRealtime();Native.devicePreview(image,sourceReference);
                    event("source_reference_snapshot","ms="+(SystemClock.elapsedRealtime()-referenceAt)+" source=developed_before_original_store sample="+captureGeometry.reviewWidth()+"x"+captureGeometry.reviewHeight());
                    publishDevelopPreview(false);
                }
                if(paired()){
                    gate.savingOriginal();retainedImage=image;storeAt=SystemClock.elapsedRealtime();
                    // Original preservation prepares grading; only the graded
                    // file's store is the final SAVE milestone in the product UI.
                    processing(CaptureProgress.Stage.GRADE,productUi()?"正在准备调色":"正在保存原片");
                    event("store_begin","type=YC role=original release_source=false");
                    storeToCamera(imageType,image,false);
                }else if(lutSession()){
                    // No original: grade the developed buffer in place, then
                    // hand it to Sony as the session's single record.
                    retainedImage=image;applyRetainedLut("developed_no_original");retainedImage=null;
                    if(queuedStores)awaitPreviousStore();
                    gate.saving();storeAt=SystemClock.elapsedRealtime();imageTransferred=true;
                    processing(CaptureProgress.Stage.SAVE,rawPaired()?"正在保存成片与 RAW":"正在保存成片");
                    event("store_begin","type=YC role=graded release_source=true original=skipped raw_file_store="+rawPaired()+" queued="+queuedStores);
                    QueuedShot q=queuedStores?new QueuedShot(gate.shot(),selectedLut):null;
                    if(q!=null)synchronized(storeTurn){queued=q;}
                    try{storeToCamera(imageType,image,true);}
                    catch(Exception error){if(q!=null)synchronized(storeTurn){if(queued==q)queued=null;}throw error;}
                    if(q!=null){q.token=storeCompletion.token();releaseQueued(q);return;}
                }else{
                    gate.saving();storeAt=SystemClock.elapsedRealtime();event("store_begin","type=YC release_source=true");imageTransferred=true;
                    processing(CaptureProgress.Stage.SAVE,"正在保存原片");
                    storeToCamera(imageType,image,true);
                }
            }else{
                gate.saving();storeAt=SystemClock.elapsedRealtime();event("store_begin","type=RAW release_source=true");rawTransferred=true;
                storeToCamera(rawType,raw,true);
            }
            event("store_accepted","call_ms="+(SystemClock.elapsedRealtime()-storeAt));
            // Explicit experiment: CreateStream replies from CaptureDevExit
            // after encode/sort. The original completed-file event still gates
            // the second store. Never issue concurrent stores on this sequence.
            if(paired()&&overlapThisShot&&!stopAfterStore)applyRetainedLut("store_return_before_file_confirmation");
        }catch(Throwable e){
            if(!imageTransferred&&completeDeclaredRecords(image,"process")){imageTransferred=true;if(retainedImage==image)retainedImage=null;}
            failure("process",e);
        }
        finally{
            if(!imageTransferred&&image!=retainedImage)release(image);if(!rawTransferred)release(raw);workerActive=false;
            if(!active&&!gate.busy())ui.post(new Runnable(){public void run(){close();}});
        }
    }
    private void verifyStored(String directory,String name,long notifiedAt){
        try{
        if(gate.state()!=PreJpegGate.State.SAVING)throw new IOException("unexpected store event in "+gate.state());
        photoFiles.confirmStored(directory,name);File file=photoFiles.pollReady(true);
        String expected="handoff".equals(phase)?"ARW":"JPEG";
        if(file==null)throw new IOException("new "+expected+" file not visible: "+directory+name);
        event("verify_begin","expected="+expected+" file="+file+" bytes="+file.length());
        if(!photoFiles.complete(file))throw new IOException("saved "+expected+" structure or payload incomplete: "+file);
        long bytes=file.length();photoFiles.accepted(file);
        gate.saved();long total=SystemClock.elapsedRealtime()-pressAt;
        event("done","phase="+phase+" timing_origin="+timingOrigin+" total_ms="+total+" store_notification_ms="+(notifiedAt-pressAt)+" raw_ms="+(rawAt-pressAt)+" store_ms="+(notifiedAt-storeAt)+" bytes="+bytes+" file="+file);
        ui.post(new Runnable(){public void run(){endProcessing();}});
        message("验证成功："+expected+" 原片已保存\n保存 "+((notifiedAt-pressAt)/1000.0)+" 秒；核验 "+(total/1000.0)+" 秒\n请保留此页，读取测试结果。");
        // Keep the one-shot release lock until this probe exits; no second shot.
        if(!active)ui.post(new Runnable(){public void run(){close();}});
    }catch(Throwable e){failure("verify",e);}}
    /** Work thread, after storeImage returned: show the result and allow the
     * next shot while Sony writes the card. */
    private void releaseQueued(QueuedShot q){
        long at=SystemClock.elapsedRealtime();
        gate.saved();
        event("store_accepted","call_ms="+(at-storeAt)+" queued=true token="+q.token+" from_press_ms="+(at-pressAt)+" written="+(q.file!=null));
        ui.post(new Runnable(){public void run(){
            writingChanged();
            if(!active||destroyed){close();return;}
            try{endProcessing();long start=SystemClock.elapsedRealtime();camera.stopPreview();long stopped=SystemClock.elapsedRealtime();
                review.setImageBitmap(lutReview);reviewing=true;awaitFirstFrame=true;review.setVisibility(View.VISIBLE);review.invalidate();reviewHistogram(lutReview);
                android.util.Log.i("SonyPreJpeg","review_setup stop_preview_ms="+(stopped-start)+" view_ms="+(SystemClock.elapsedRealtime()-stopped)+" queued=true");
            }catch(Throwable e){failure("show_review",e);}
        }});
    }
    /** Work thread: one unconfirmed store at a time. The next shot has already
     * been captured, developed and graded; only its store waits. */
    private void awaitPreviousStore()throws InterruptedException,IOException{
        QueuedShot q=queued;if(q==null||q.file!=null||q.handedOff)return;
        long begin=SystemClock.elapsedRealtime();
        processing(CaptureProgress.Stage.SAVE,"正在等待上一张写入");
        synchronized(storeTurn){while(!closed&&!q.failed&&q.file==null&&!q.handedOff&&gate.state()!=PreJpegGate.State.FAILED)storeTurn.wait(100);}
        event("store_turn_waited","ms="+(SystemClock.elapsedRealtime()-begin)+" previous_shot="+q.shot+" written="+(q.file!=null)+" handed_off="+q.handedOff);
        if(q.file==null&&!q.handedOff)throw new IOException("previous photo was not confirmed");
    }
    /** Confirmation thread: the queued store's file is confirmed. */
    private void queuedConfirmed(long token,CaptureStoreCompletion.Receipt receipt){
        final QueuedShot q=queued;
        if(receipt.stopRequested)stopAfterStore=true;
        final File file=receipt.file;
        event(receipt.recovered?"store_recovered":"store_confirmed","file="+file+" token="+token+" recovered="+receipt.recovered+" queued=true confirmation="+(receipt.predicted?"dcf_prediction":receipt.recovered?"index_recovery":"named_receipt")+" "+storeCompletion.diagnostics());
        photoFiles.accepted(file);
        // Only one store is ever unconfirmed, so this receipt is the queued
        // shot's; its token may not be copied yet when the receipt is quick.
        if(q==null||q.file!=null){event("queued_receipt_unmatched","file="+file+" token="+token);return;}
        synchronized(storeTurn){q.file=file;storeTurn.notifyAll();}
        event("graded_saved","file="+file+" bytes="+file.length()+" queued=true shot_of_file="+q.shot+" current_shot="+gate.shot());
        ui.post(new Runnable(){public void run(){
            writingChanged();recordQueued(q,false);
            if(!active||destroyed){close();return;}
            if(stopAfterStore||exitAfterWrites)finishAfterWrites();
            maybeOpenGallery();
        }});
    }
    /** Confirmation thread, legacy bodies: nothing identified the queued
     * store's file in time. The camera writes it as it writes any shot; the
     * app keeps no history record for it and stops waiting. */
    private void queuedHandedOff(long token){
        final QueuedShot q=queued;
        String detail="token="+token+" "+storeCompletion.diagnostics();
        if(q==null||q.file!=null){event("store_handed_off","unmatched "+detail);return;}
        synchronized(storeTurn){q.handedOff=true;storeTurn.notifyAll();}
        event("store_handed_off","shot_of_file="+q.shot+" current_shot="+gate.shot()+" "+detail);
        ui.post(new Runnable(){public void run(){
            writingChanged();recordQueued(q,false);
            if(!active||destroyed){close();return;}
            if(stopAfterStore||exitAfterWrites)finishAfterWrites();
            maybeOpenGallery();
        }});
    }
    /** Confirmation thread, legacy +原片: nothing identified this store's file
     * in time. The pair goes on as if confirmed, without that file: a handed-off
     * original still gets its graded store, a handed-off graded file no record. */
    private void pairHandedOff(long token,final long shot){
        event("store_handed_off","role="+(gate.state()==PreJpegGate.State.ORIGINAL_SAVING?"original":"graded")+" token="+token+" "+storeCompletion.diagnostics());
        work.post(new Runnable(){public void run(){
            if(closed||shot!=gate.shot())return;
            verifyPairStore(null,SystemClock.elapsedRealtime());
        }});
    }
    /** UI thread. A record needs the confirmed file and the shot's timing; a
     * forced record (session closing) writes without the ready time. A
     * handed-off shot has no file: it only leaves the queue. */
    private void recordQueued(QueuedShot q,boolean force){
        // The confirmation may land after the next shot replaced `queued`.
        if(q==null||q.recorded||(q.file==null&&!q.handedOff)||q.lut==null||(q.ready<0&&!force))return;
        q.recorded=true;synchronized(storeTurn){if(queued==q)queued=null;}
        if(q.file==null){event("receipt_skipped","shot_of_file="+q.shot+" handed_off=true");return;}
        writeReceipt(null,q.file,q.lut,Math.max(0,q.display),Math.max(0,q.ready));
    }
    private boolean writing(){QueuedShot q=queued;return q!=null&&q.file==null&&!q.handedOff;}
    private void writingChanged(){
        if(productHud==null)return;
        productHud.writing=writing()?(playbackRequested?"写入中 · 写完打开相册":"写入中"):"";productHud.invalidate();
    }
    private void finishAfterWrites(){
        if(closed||workerActive||gate.busy()||writing()||pendingReceipts!=0)return;
        event("exit_after_writes","stop_after_store="+stopAfterStore);
        if(startupFailure==null&&gate.state()!=PreJpegGate.State.FAILED)setDoneResult();
        finishCapture();
    }
    /** A confirmed file, or null for a store handed off unconfirmed (legacy). */
    private void verifyPairStore(File file,long confirmedAt){workerActive=true;try{
        boolean original=gate.state()==PreJpegGate.State.ORIGINAL_SAVING;
        if(!original&&gate.state()!=PreJpegGate.State.SAVING)throw new IOException("unexpected pair store in "+gate.state());
        if(file!=null)photoFiles.accepted(file);
        event(original?"original_saved":"graded_saved","file="+(file==null?"none handed_off=true":file+" bytes="+file.length())+" from_press_ms="+(confirmedAt-pressAt)+" store_ms="+(confirmedAt-storeAt));
        if(original){
            originalFile=file;originalHandedOff=file==null;gate.originalSaved();
            // RECORD_COUNT=2 was declared before exposure. Even a MENU/stop
            // request must drain its second record before leaving the sequence.
            if(stopAfterStore)event("capture_finishing_pair","stop requested; completing declared second record");
            if(!lutApplied)applyRetainedLut(file==null?"original_handed_off":"original_file_confirmed");
            gate.savingGraded();storeAt=SystemClock.elapsedRealtime();event("store_begin","type=YC role=graded release_source=true");
            processing(CaptureProgress.Stage.SAVE,"正在保存成片");
            Object image=retainedImage;retainedImage=null;
            storeToCamera(imageType,image,true);
            event("store_accepted","role=graded call_ms="+(SystemClock.elapsedRealtime()-storeAt));
        }else{
            if(paired()&&((originalFile==null&&!originalHandedOff)||(file!=null&&file.equals(originalFile))))throw new IOException("graded save did not preserve distinct original");
            gradedFile=file;gradedHandedOff=file==null;gate.saved();event("pair_saved","shutter_to_saved_ms="+(confirmedAt-pressAt));
            ui.post(new Runnable(){public void run(){
                if(closing){close();return;}
                if(stopAfterStore){recordPair();setDoneResult();finishCapture();return;}
                if(!active||destroyed){close();return;}
                try{endProcessing();long start=SystemClock.elapsedRealtime();camera.stopPreview();long stopped=SystemClock.elapsedRealtime();
                    review.setImageBitmap(lutReview);reviewing=true;awaitFirstFrame=true;review.setVisibility(View.VISIBLE);review.invalidate();reviewHistogram(lutReview);
                    android.util.Log.i("SonyPreJpeg","review_setup stop_preview_ms="+(stopped-start)+" view_ms="+(SystemClock.elapsedRealtime()-stopped));
                }
                catch(Throwable e){failure("show_review",e);}
            }});
        }
    }catch(Throwable e){
        if(retainedImage!=null&&completeDeclaredRecords(retainedImage,"pair_store"))retainedImage=null;
        failure("pair_store",e);
    }
    finally{workerActive=false;if(!active&&!gate.busy())ui.post(new Runnable(){public void run(){close();}});}}
    private void applyRetainedLut(String trigger)throws Exception{
        if(lutApplied)throw new IllegalStateException("LUT applied twice");
        if(retainedImage==null||!((Boolean)imageType.getMethod("isValid").invoke(retainedImage)).booleanValue())
            throw new IOException("retained YC invalid before LUT");
        event("lut_begin","trigger="+trigger+" original_confirmed="+(originalFile!=null)+" no_jpeg_decode=true");
        long start=SystemClock.elapsedRealtime();processing(CaptureProgress.Stage.GRADE,"正在应用 LUT");
        String stats=Native.deviceLutReview(retainedImage,lutCache,lutReview);lutApplied=true;
        event("lut_done","wall_ms="+(SystemClock.elapsedRealtime()-start)+" "+stats);
        publishDevelopPreview(true);
    }
    // Runs only after the native preview writer has completed, on the same
    // worker. UI receives an owned copy; it never races native buffer reuse.
    private void publishDevelopPreview(final boolean graded){
        if(!developEnabledThisShot)return;
        final long shot=gate.shot();long start=SystemClock.elapsedRealtime();
        DevelopingPreview.Source ownedSource=null;Bitmap ownedBitmap=null;boolean posted=false;
        try{
            if(graded)ownedBitmap=DevelopingPreview.thumbnail(lutReview);
            else ownedSource=DevelopingPreview.createSource(sourceReference);
            final DevelopingPreview.Source source=ownedSource;final Bitmap bitmap=ownedBitmap;
            posted=ui.post(new Runnable(){public void run(){
                if(!active||destroyed||closed||shot!=gate.shot()||productHud==null){
                    if(source!=null)source.release();DevelopingPreview.recycle(bitmap);return;
                }
                if(graded)productHud.gradedDeveloping(shot,bitmap);else productHud.sourceDeveloping(shot,source);
            }});
            event("develop_preview_copy","role="+(graded?"graded":"source")+" ms="+(SystemClock.elapsedRealtime()-start)+" posted="+posted);
        }catch(RuntimeException e){developEnabledThisShot=false;event("develop_preview_disabled",e.toString());}
        catch(OutOfMemoryError e){developEnabledThisShot=false;event("develop_preview_disabled",e.toString());}
        finally{if(!posted){if(ownedSource!=null)ownedSource.release();DevelopingPreview.recycle(ownedBitmap);}}
    }
    private void verifyPairPayloads(){workerActive=true;try{
        long start=SystemClock.elapsedRealtime();
        if(!PhotoFiles.completeJpeg(originalFile)||!PhotoFiles.completeJpeg(gradedFile))throw new IOException("paired JPEG payload incomplete");
        event("pair_payloads_verified","after_display_ms="+(SystemClock.elapsedRealtime()-start)+" both_complete=true");
        if(sourceReference!=null){
            saveReference(sourceReference,"SOURCE.PNG");saveReference(lutReview,"GRADED.PNG");
            event("source_reference_ready","original="+originalFile+" graded="+gradedFile);
            // Sony refuses a second open of the SD journal while its writer
            // remains open. Export only this finished, single-shot journal.
            closeJournal();
            try{
                File exported=RunFiles.exportAdb(run,originalFile);
                event("source_reference_exported","directory="+exported+" original="+originalFile+" graded="+gradedFile);
                message("诊断完成 · 已保存原片与 LUT 成片\n请保留此页，正在核对原片。");
            }catch(IOException e){
                android.util.Log.e("SonyPreJpeg","diagnostic_export_failed; photos already saved",e);
                event("diagnostic_export_failed",e.toString());
                message("原片与 LUT 成片均已保存\n诊断导出失败，可稍后重试。");
            }
        }
    }catch(Throwable e){failure("pair_payloads",e);}
    finally{workerActive=false;if(!active)ui.post(new Runnable(){public void run(){close();}});}}

    private void saveReference(Bitmap bitmap,String name)throws IOException{
        FileOutputStream out=new FileOutputStream(RunFiles.file(run,name));
        try{if(!bitmap.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException("reference PNG failed");}
        finally{out.close();}
    }
    private void prepareFilter()throws Exception{
        if(filter!=null)throw new IllegalStateException("previous develop filter retained");
        event("filter_setup_begin","DEFAULT_DEVELOP");
        filter=Class.forName("com.sony.scalar.hardware.CameraSequence$DefaultDevelopFilter").newInstance();
        if(!((Boolean)filter.getClass().getMethod("isSupported").invoke(filter)).booleanValue())throw new IOException("DEFAULT_DEVELOP unsupported");
        event("filter_setup_done","supported=true");
    }
    private void checkReviewClear(){
        try{
            // Reproduce the old Android empty-bitmap contract with a plain
            // ImageView; catch the old fit failure before the system handler.
            ImageView legacy=new ImageView(this);legacy.setImageBitmap(null);
            android.graphics.drawable.Drawable empty=legacy.getDrawable();
            if(empty==null)throw new IllegalStateException("legacy Android empty drawable contract differs");
            int w=empty.getIntrinsicWidth(),h=empty.getIntrinsicHeight();boolean rejected=false;
            try{ReviewGeometry.fit(w,h,review.getWidth(),review.getHeight(),1);}
            catch(IllegalArgumentException expected){rejected=true;event("legacy_review_clear_reproduced","width="+w+" height="+h+" exception="+expected);}
            if(!rejected)throw new IllegalStateException("old null-bitmap fit did not fail");
            for(int i=0;i<8;i++){
                review.setImageBitmap(lutReview);review.setImageBitmap(null);
                if(review.getDrawable()!=null)throw new IllegalStateException("clear retained a drawable");
            }
            review.setImageBitmap(lutReview);
            event("review_clear_check_passed","cycles=8 camera_opened=false");message("显示组件检查通过 · 等待下一阶段");
        }catch(Throwable e){failure("review_clear_check",e);}
    }
    private void rearm(final long shot){
        if(!active||destroyed||closed||!continuous)return;
        if(!gate.beginRearm(shot))return;
        try{
            QueuedShot q=queued;boolean released=q!=null&&q.shot==shot;
            boolean gradedDone=gradedFile!=null||gradedHandedOff||released;
            boolean originalDone=!paired()||((originalFile!=null||originalHandedOff)&&(originalFile==null||!originalFile.equals(gradedFile)));
            if(workerActive||retainedImage!=null||!gradedDone||!originalDone)
                throw new IllegalStateException("cannot rearm before the declared records complete and buffers transfer");
            observeCaptureQuality("quality_before_rearm");
            Camera.Size current=camera.getParameters().getPictureSize();
            if(current==null)throw new IOException("picture-size unavailable on rearm");
            captureGeometry.verify(current.width,current.height);
            if(!pf1Native())prepareFilter();
            rearmAt=SystemClock.elapsedRealtime();
            event("next_preview_request","from_press_ms="+(rearmAt-pressAt)+" cache_preserved=true");
            // Keep the result visible while the native live view resumes behind
            // it. Only its PreviewStart notification allows the next release.
            camera.startPreview();
            ui.postDelayed(new Runnable(){public void run(){
                if(!closed&&gate.shot()==shot&&gate.state()==PreJpegGate.State.REARMING&&(!pf1Native()||!workerActive)){
                    failure("next_preview_timeout",new IOException("Sony preview did not report ready"));
                    if(pf1Native())close();
                }
            }},5000);
        }catch(Throwable e){failure("rearm",e);if(pf1Native())close();}
    }
    private void finishRearm(long shot){
        if(!active||closed||destroyed||finishingRearm||(pf1Native()&&workerActive)||gate.shot()!=shot||gate.state()!=PreJpegGate.State.REARMING)return;
        finishingRearm=true;
        try{
            if(autoPreview!=null){autoPreview.shotFinished();return;}
            if(pf1Native())snapshotForNativeShutter(shot);
            else{setReleaseLock(false,"next_shot");completeRearm(shot);}
        }catch(Throwable e){failure("unlock_next_shot",e);}
        finally{finishingRearm=false;}
    }
    private void completeRearm(long shot){
        try{
            if(!gate.rearmed(shot))throw new IllegalStateException("capture state changed while unlocking");
            applyHalfPress(halfPressFocus.ready());
            nextReadyAt=SystemClock.elapsedRealtime();
            event("next_ready","shutter_to_ready_ms="+(nextReadyAt-pressAt)+" displayed_ms="+(displayedAt-pressAt)
                +" display_to_ready_ms="+(nextReadyAt-displayedAt)+" preview_resume_ms="+(nextReadyAt-rearmAt)+" cache_preserved=true");
            savedStatus("成片 "+seconds(displayedAt-pressAt)+" 秒 · 下张可拍 "+seconds(nextReadyAt-pressAt)+" 秒");
            QueuedShot q=queued;
            if(q!=null&&q.shot==shot){q.display=displayedAt-pressAt;q.ready=nextReadyAt-pressAt;recordQueued(q,false);}
            if(productUi())recordPair();
            maybeOpenGallery();
        }catch(Throwable e){failure("unlock_next_shot",e);}
    }
    private void showViewfinder(){
        if(!reviewing||gate.state()!=PreJpegGate.State.READY)return;
        reviewing=false;review.setVisibility(View.INVISIBLE);review.setImageBitmap(null);
        ui.removeCallbacks(hideReviewStatus);status.setVisibility(View.VISIBLE);status.setText("按快门拍照 · "+captureQualityDisplay());
        clearOriginalReview();if(productHud!=null){status.setVisibility(View.GONE);productLive();}
        event("viewfinder_revealed","since_ready_ms="+(SystemClock.elapsedRealtime()-nextReadyAt));
    }
    private void productLive(){
        if(productHud==null)return;
        boolean entering=!productHud.mode.equals("live");
        // A confirmation from the previous shot never carries into a new view.
        if(entering){focusFeedback.clear();productHud.focusState=PhotoHud.FOCUS_NONE;productHud.focusFrames=new java.util.ArrayList<int[]>();}
        productHud.setVisibility(View.VISIBLE);productHud.mode="live";
        productHud.qualityLabel=captureQualityDisplay();
        productHud.liveExposure=controls==null?"自动曝光":controls.modeName();
        fillControls();
        productHud.detail=productHud.liveExposure;
        productHud.footer="";productHud.progress="";
        if(previewIsolationProbe()&&isolationBarrier!=null)
            productHud.showPersistentLiveHint(isolationBarrier.captureReady()
                ?"隔离测试：原色已恢复 · 按快门拍一张"
                :"隔离测试：快门关闭 · 中央键准备拍摄");
        else if(autoPreview!=null){
            if(autoPreview.state()==AutoPreviewGate.State.PREVIEW)
                productHud.showPersistentLiveHint(controls!=null?controls.hint():"近似色彩预览 · 半按对焦，按下拍摄");
            else if(autoPreview.state()==AutoPreviewGate.State.WAITING||autoPreview.state()==AutoPreviewGate.State.RESTORING)
                productHud.showPersistentLiveHint("正在准备拍摄 · 请保持半按");
            else if(autoPreview.ready())productHud.showLiveHint("已恢复拍摄原色 · 按下快门拍摄");
        }
        else if(entering&&productHud.liveInfoVisible&&controls!=null)productHud.showLiveHint(controls.hint());
        if(!settingsNoticeShown&&settingsNotice.length()>0){
            settingsNoticeShown=true;productHud.showSettingsNotice(settingsNotice,settingsNoticeFooter);
            event("settings_notice",settingsNotice);
        }
        productHud.update();
        syncHistogram();
    }
    private void openControls()throws Exception{
        CameraControlDriver driver=new CameraControlDriver(cameraEx,camera,pf1Native());ControlLog log=new ControlLog();
        android.content.SharedPreferences memory=getSharedPreferences("viewfinder_controls",0);
        Boolean dial=CameraInputs.modeDial();
        // Unknown means the app offers mode selection; a dial event turns it off.
        physicalDial=Boolean.TRUE.equals(dial);
        // Read before any session write: the white balance shift records the
        // native preset's pair from it.
        Map<String,String> before=driver.read();
        event("control_parameters",controlParameters(before));
        NativeSettings.Pending nativeExposure=NativeSettings.Pending.decode(memory.getString(NATIVE_EXPOSURE,null),memory.getString(LEFT_EXPOSURE,null));
        NativeSettings.Pending nativeFocus=NativeSettings.Pending.decode(memory.getString(NATIVE_FOCUS,null),memory.getString(LEFT_FOCUS,null));
        NativeSettings.Pending nativeShift=NativeSettings.Pending.decode(memory.getString(NATIVE_WB_SHIFT,null),memory.getString(LEFT_WB_SHIFT,null));
        NativeSettings.Pending nativeOptions=NativeSettings.Pending.decode(memory.getString(NATIVE_OPTIONS,null),memory.getString(LEFT_OPTIONS,null));
        NativeSettings.Pending nativeBase=NativeSettings.Pending.decode(memory.getString(NATIVE_BASE,null),memory.getString(LEFT_BASE,null));
        if(nativeExposure!=null||nativeFocus!=null||nativeShift!=null||nativeOptions!=null||nativeBase!=null)
            event("native_settings_pending","exposure="+(nativeExposure!=null)+" focus="+(nativeFocus!=null)+" wb_shift="+(nativeShift!=null)+" options="+(nativeOptions!=null)+" base="+(nativeBase!=null));
        exposure=new ManualExposure(driver,log);
        try{exposure.open(ManualExposure.Memory.decode(memory.getString("exposure",null)),physicalDial,nativeExposure);}
        catch(Exception error){throw new IOException("exposure setting failed",error);}
        focus=new FocusControls(driver,log,pf1Native());
        try{focus.open(FocusControls.Memory.decode(memory.getString("focus",null)),nativeFocus);}
        catch(Exception error){event("focus_unavailable",cause(error).toString());try{focus.close();}catch(Exception ignored){}focus=null;}
        // The shift is optional: a body without it, or a refused write, never
        // blocks the camera or the white balance list.
        wbShift=new WhiteBalanceShift(driver,log);
        try{
            if(wbShift.open(before,WhiteBalanceShift.Memory.decode(memory.getString(WB_SHIFT,null)),nativeShift))
                try{wbShift.follow();}catch(Exception error){event("wb_shift_error","open "+cause(error));}
        }catch(RuntimeException error){event("wb_shift_unavailable",cause(error).toString());wbShift=null;}
        // Metering and ISO AUTO limits are optional too: read after the
        // exposure session opened (intelligent auto may report a forced
        // metering mode); a body that advertises none of them is never written.
        exposureOptions=new ExposureOptions(driver,log);
        try{if(!exposureOptions.open(ExposureOptions.Memory.decode(memory.getString(OPTIONS,null)),nativeOptions))exposureOptions=null;}
        catch(Exception error){event("exposure_options_unavailable",cause(error).toString());exposureOptions=null;}
        // 拍摄底色 (owner 2026-12-03): after the exposure session opened (Sony
        // inhibits the style in auto / scene modes, run here as P) and before
        // the colour preview snapshots its protected baseline (the preview
        // session opens only after the preview starts). Optional: a body
        // without the keys, or a refused write, never blocks the camera.
        captureBase=new CaptureBaseLook(driver,log);
        String baseMode=CaptureBaseLook.mode(getIntent().getStringExtra(CaptureBaseLook.EXTRA));
        try{
            captureBase.open(baseMode,nativeBase,NativeSettings.decode(memory.getString(REQUESTED_BASE,null)),new CaptureBaseLook.Store(){
                public boolean save(Map<String,String> original,Map<String,String> left,Map<String,String> requested){
                    android.content.SharedPreferences.Editor edit=getSharedPreferences("viewfinder_controls",0).edit();
                    if(original==null)edit.remove(NATIVE_BASE).remove(LEFT_BASE).remove(REQUESTED_BASE);
                    else edit.putString(NATIVE_BASE,NativeSettings.encode(original))
                        .putString(LEFT_BASE,NativeSettings.encode(left))
                        .putString(REQUESTED_BASE,NativeSettings.encode(requested));
                    boolean saved=edit.commit();
                    if(!saved)event("native_settings_error","base commit failed");
                    return saved;
                }
            });
        }catch(Exception error){event("capture_base_unavailable",cause(error).toString());}
        controlDriver=driver;saveNativeSettings();
        // Power zoom (M1, 2026-12-03): the app drives the zoom lever only on a
        // body that has one (Sony's "device.zoom.lever", or on API10 a
        // fixed-lens DSC- with power zoom); the lens ring is the camera's
        // only on fixed-lens DSC- bodies that report it. An E-mount body with
        // a PZ lens keeps Sony's own lever and ring handling.
        Boolean zoomLever=CameraInputs.zoomLever();
        int maxZoomSpeed=driver.maxZoomSpeed();
        boolean leverBody=ZoomControl.leverBody(zoomLever,maxZoomSpeed,captureModel)&&maxZoomSpeed>0;
        boolean ownsRing=ZoomControl.cameraOwnsRing(Boolean.TRUE.equals(CameraInputs.has(ControlLayout.RING_STATUS)),captureModel);
        this.zoomGauge=ZoomControl.gauge(maxZoomSpeed);
        final int zoomSpeed=maxZoomSpeed;
        final CameraControlDriver zoomDriver=driver;
        zoomControl=leverBody?new ZoomControl(new ZoomControl.Drive(){
            public int maxSpeed(){return zoomSpeed;}
            public void start(int direction,int speed)throws Exception{zoomDriver.startZoom(direction,speed);}
            public void stop()throws Exception{zoomDriver.stopZoom();}
        },log):null;
        controls=new ViewfinderControls(exposure,focus,new ControlLayout(CameraInputs.rotary(),ownsRing),physicalDial,controlHost);
        controls.whiteBalanceShift(wbShift);
        controls.exposureOptions(exposureOptions);
        controls.grid(CompositionGrid.decode(memory.getString(GRID,null)));
        histogramEnabled=HistogramGate.decode(memory.getString(HistogramGate.PREFERENCE,null));controls.histogram(histogramEnabled);
        if(productHud!=null)productHud.histogramEnabled=histogramEnabled;
        event("controls_ready","inputs="+CameraInputs.describe()+" zoom_lever="+zoomLever+" max_zoom_speed="+maxZoomSpeed+" power_zoom="+leverBody+" zoom_gauge="+zoomGauge+" ring_owned="+ownsRing
            +" physical_dial="+dial+" grid="+controls.grid().key+" histogram="+HistogramGate.encode(histogramEnabled)+" "+exposure.state()+(focus==null?"":" "+focus.state())
            +(wbShift==null||!wbShift.available()?" wb_shift=none":" wb_shift="+wbShift.value())
            +(exposureOptions==null?" options=none":" "+exposureOptions.state())
            +" capture_base="+(captureBase==null?"none":captureBase.mode()+(captureBase.owned()?"/owned":"")));
        registerModeDial();
        if(physicalDial){
            int position=CameraInputs.dialPosition();
            event("mode_dial_position","code="+position+" name="+ControlLayout.dialName(position)+" status="+CameraInputs.dialStatus()+" origin=open");
            if(position>=0&&ControlLayout.dialMode(position)!=exposure.mode())controls.dialChanged(position);
        }
    }
    /** Exposure/focus keys only; no image data or identity. */
    private static String controlParameters(Map<String,String> p){
        StringBuilder s=new StringBuilder();
        for(Map.Entry<String,String> e:p.entrySet()){
            String k=e.getKey();
            if(k.contains("scene-mode")||k.contains("iso")||k.contains("aperture")||k.contains("shutter")||k.contains("exposure")
                    ||k.contains("whitebalance")||k.contains("balance")||k.contains("color-temperture")||k.contains("focus")||k.contains("face")||k.contains("af-")||k.contains("ae-")
                    ||k.contains("metering")||k.contains("shooting-preview")||k.contains("drive"))
                s.append(k).append('=').append(e.getValue()).append(';');
        }
        return s.toString();
    }
    private void registerModeDial(){
        if(modeDialReceiver!=null)return;
        modeDialReceiver=new android.content.BroadcastReceiver(){
            @Override public void onReceive(android.content.Context c,android.content.Intent intent){
                event("mode_dial_broadcast",String.valueOf(intent.getAction())+" extras="+(intent.getExtras()==null?"":intent.getExtras().keySet()));
                dialMoved();
            }
        };
        android.content.IntentFilter filter=new android.content.IntentFilter();
        // A6300 reports the dial as key events; this specific action is a
        // fallback. Generic hardware-state broadcasts (lens, HDMI, USB) must
        // not be mistaken for a dial and remove the app's mode row.
        filter.addAction("com.sony.scalar.hardware.action.MODE_DIAL_CHANGED");
        try{registerReceiver(modeDialReceiver,filter);}catch(RuntimeException e){modeDialReceiver=null;event("mode_dial_receiver_error",e.toString());}
    }
    private void unregisterModeDial(){
        if(modeDialReceiver==null)return;
        try{unregisterReceiver(modeDialReceiver);}catch(RuntimeException ignored){}
        modeDialReceiver=null;
    }
    private void dialMoved(){
        if(closing||controls==null)return;
        if(!physicalDial){physicalDial=true;controls.physicalDial(true);event("physical_dial_detected","source=event");}
        dialSyncRetries=0;ui.removeCallbacks(syncDial);
        // Sony applies the new position asynchronously; read it shortly after.
        ui.postDelayed(syncDial,150);
    }
    /** Dials may run while half-pressed; lists and settings only in live view. */
    private boolean controlsAdjustable(boolean held){
        if(controls==null||!active||closed||reviewing||workerActive||gate.state()!=PreJpegGate.State.READY||(pf1Native()&&pf1Shutter.switching()))return false;
        if(autoPreview==null)return true;
        AutoPreviewGate.State state=autoPreview.state();
        return state==AutoPreviewGate.State.PREVIEW||(held&&state==AutoPreviewGate.State.READY);
    }
    private boolean uiMotion(){return getIntent().getBooleanExtra(UiMotion.EXTRA_ENABLED,true);}
    /** The HUD may animate only while nothing captures or changes the
     * preview: a list in live view, or the review's 原片 / LUT 成片 switch. */
    private final PhotoHud.Steady hudSteady=new PhotoHud.Steady(){public boolean steady(){
        if(!active||closed||gallery!=null||workerActive||gate.state()!=PreJpegGate.State.READY)return false;
        return reviewing||controlsAdjustable(false);
    }};
    /** Lever released, or a flick shorter than the drive's minimum run. */
    private void scheduleZoomStop(long delay,long now){
        ui.removeCallbacks(zoomStop);
        if(delay<=0)stopZoomNow(now);else ui.postDelayed(zoomStop,delay);
    }
    private void stopZoomNow(long now){
        ui.removeCallbacks(zoomStop);
        if(zoomControl==null)return;
        try{zoomControl.stopNow(now);}catch(Exception error){event("zoom_stop_error",cause(error).toString());}
    }
    private void fillControls(){
        if(productHud==null||controls==null)return;
        fillReadouts();
        productHud.shiftGrid=controls.shiftGrid();
        productHud.panelTitle=controls.title();productHud.panelRows=controls.rowLabels();productHud.panelValues=controls.rowValues();
        productHud.panelSelected=controls.selected();productHud.panelHint=controls.panelHint();
        productHud.afVisible=controls.afVisible();productHud.afEditing=controls.afEditing();
        productHud.afX=controls.afX();productHud.afY=controls.afY();
        productHud.grid=controls.grid();
    }
    /** The edge readouts only. A camera readout (shutter, aperture, auto
     * ISO) changes nothing in an open list, so its rows are not rebuilt. */
    private void fillReadouts(){
        if(productHud==null||controls==null)return;
        productHud.liveMode=controls.modeLabel();
        productHud.liveIso=controls.isoText(productHud.readout.autoIso);
        productHud.liveCompensation=controls.compensationText();
        productHud.liveWhiteBalance=controls.whiteBalanceText();
        productHud.liveWhiteBalanceShift=controls.whiteBalanceShiftText();
    }
    /** A camera readout changed: the edge readouts, nothing else. */
    private void refreshReadouts(){
        if(productHud==null||closed)return;
        fillReadouts();
        if(productHud.mode.equals("live")){productHud.liveExposure=controls==null?"自动曝光":controls.modeName();productHud.detail=productHud.liveExposure;}
        productHud.update();
    }
    /** After a user change only: show the verified aperture/shutter before
     * telemetry reports it. Never on telemetry refreshes, which would put a
     * stale value over one the camera changed itself (zoom aperture). */
    private void showUserExposure(){
        if(productHud==null||exposure==null)return;
        Map<String,String> p=exposure.parameters();
        if(p!=null){
            ManualExposure.Mode mode=exposure.mode();
            if(mode==ManualExposure.Mode.A||mode==ManualExposure.Mode.M){int v=ManualExposure.number(p.get("aperture"));if(v>0)productHud.readout.aperture=v;}
            if(mode==ManualExposure.Mode.S||mode==ManualExposure.Mode.M){
                int n=ManualExposure.number(p.get("shutter-speed-nume")),d=ManualExposure.number(p.get("shutter-speed-deno"));
                if(n>0&&d>0){productHud.readout.shutterNumerator=n;productHud.readout.shutterDenominator=d;}
            }
        }
    }
    private void refreshControls(){
        if(productHud==null||closed)return;
        fillControls();
        if(productHud.mode.equals("live")){productHud.liveExposure=controls==null?"自动曝光":controls.modeName();productHud.detail=productHud.liveExposure;}
        productHud.update();
    }
    private final CameraHistogram.Host histogramHost=new CameraHistogram.Host(){
        public boolean wants(){return HistogramGate.drawn(histogramEnabled,productHud!=null&&productHud.liveInfoVisible,idleLive());}
        public void updated(){if(productHud!=null&&!closed)productHud.histogramChanged();}
        public void event(String name,String detail){PreJpegProbeActivity.this.event(name,detail);}
    };
    /** Live view on screen with nothing in progress. */
    private boolean idleLive(){
        return productHud!=null&&!closed&&active&&!reviewing&&gallery==null&&"live".equals(productHud.mode)&&gate.state()==PreJpegGate.State.READY;
    }
    /** Coalesced: state changes in one pass of the UI loop settle first, so
     * a half-press out of review never registers and clears in a row. */
    private void syncHistogram(){ui.removeCallbacks(histogramSync);ui.post(histogramSync);}
    /** UI thread: register or clear the listener as {@link HistogramGate} says. */
    private void applyHistogram(){
        ui.removeCallbacks(histogramSync);
        CameraHistogram h=liveHistogram;if(closing||h==null||productHud==null)return;
        boolean colored=autoPreview!=null;
        boolean want=HistogramGate.wanted(histogramEnabled,h.supported(),!closed&&active&&cameraEx!=null&&gate.state()!=PreJpegGate.State.FAILED,
            productHud.liveInfoVisible,gallery!=null,idleLive(),colored,
            colored&&autoPreview.state()==AutoPreviewGate.State.PREVIEW&&!autoPreview.held(),h.registered());
        if(want)h.register();
        else if(h.registered()){h.unregister();productHud.liveHistogram.clear();productHud.histogramChanged();}
        else if(!idleLive()&&productHud.liveHistogram.valid()){productHud.liveHistogram.clear();productHud.histogramChanged();}
    }
    /** UI thread, before the camera leaves the composing state: clear now. */
    private void suspendHistogram(){
        ui.removeCallbacks(histogramSync);
        if(liveHistogram!=null&&liveHistogram.registered())liveHistogram.unregister();
        if(productHud!=null&&productHud.liveHistogram.valid()){productHud.liveHistogram.clear();productHud.histogramChanged();}
    }
    /** The review image on screen (graded or original) sets the review histogram. */
    private void reviewHistogram(Bitmap shown){
        if(productHud==null)return;
        if(!histogramEnabled){productHud.reviewHistogram.clear();return;}
        long begin=SystemClock.elapsedRealtime();
        boolean ok=HistogramGraphics.sample(shown,productHud.reviewHistogram);
        if(!reviewHistogramLogged){reviewHistogramLogged=true;
            event("review_histogram","valid="+ok+" size="+(shown==null||shown.isRecycled()?"none":shown.getWidth()+"x"+shown.getHeight())+" ms="+(SystemClock.elapsedRealtime()-begin));}
        productHud.update();
    }
    private boolean reviewHistogramLogged;
    private void showFocus(){
        if(closed||destroyed||productHud==null)return;
        FocusFeedback.State state=focusFeedback.state();
        int next=state==FocusFeedback.State.LOCKED?PhotoHud.FOCUS_LOCKED:state==FocusFeedback.State.FAILED?PhotoHud.FOCUS_FAILED:PhotoHud.FOCUS_NONE;
        if(next==productHud.focusState&&next!=PhotoHud.FOCUS_LOCKED)return;
        productHud.focusState=next;productHud.focusFrames=focusFeedback.lockedFrames();
        if(productHud.mode.equals("live"))productHud.invalidate();
    }
    /** Native settings stay on disk until a session restores them; see
     * {@link NativeSettings}. Written once the session has recorded them,
     * then what the app leaves in the camera follows every change. */
    private static final String GRID="grid";
    private static final String NATIVE_EXPOSURE="native_exposure",LEFT_EXPOSURE="left_exposure",NATIVE_FOCUS="native_focus",LEFT_FOCUS="left_focus";
    /** White balance shift: native pair per preset, what the app left, and
     * the app's own per-preset pairs. */
    private static final String NATIVE_WB_SHIFT="native_wb_shift",LEFT_WB_SHIFT="left_wb_shift",WB_SHIFT="wb_shift";
    /** Metering mode and ISO AUTO limits: native values, what the app left,
     * and the user's choices. */
    private static final String NATIVE_OPTIONS="native_exposure_options",LEFT_OPTIONS="left_exposure_options",OPTIONS="exposure_options";
    /** 拍摄底色: the user's Creative Style / Picture Effect and what the app left. */
    private static final String NATIVE_BASE="native_capture_base",LEFT_BASE="left_capture_base",REQUESTED_BASE="requested_capture_base";
    /** The Picture Profile hint is shown once per install. */
    private static final String PICTURE_PROFILE_HINT="picture_profile_hint";
    private static final long LEFT_SAVE_DELAY_MS=1000;
    private CameraControlDriver controlDriver;
    private final Runnable saveLeftSettings=new Runnable(){public void run(){saveLeftSettings(true);}};
    private void saveNativeSettings(){
        android.content.SharedPreferences.Editor edit=getSharedPreferences("viewfinder_controls",0).edit();
        Map<String,String> e=exposure==null?null:exposure.original(),f=focus==null?null:focus.original();
        if(e!=null)edit.putString(NATIVE_EXPOSURE,NativeSettings.encode(e));else edit.remove(NATIVE_EXPOSURE).remove(LEFT_EXPOSURE);
        if(f!=null)edit.putString(NATIVE_FOCUS,NativeSettings.encode(f));else edit.remove(NATIVE_FOCUS).remove(LEFT_FOCUS);
        Map<String,String> w=wbShift==null?null:wbShift.original();
        if(w!=null)edit.putString(NATIVE_WB_SHIFT,NativeSettings.encode(w));
        Map<String,String> o=exposureOptions==null?null:exposureOptions.original();
        if(o!=null)edit.putString(NATIVE_OPTIONS,NativeSettings.encode(o));
        if(!edit.commit())event("native_settings_error","commit failed");
        saveLeftSettings(false);
    }
    /** Records what the app currently leaves in the camera, and native
     * aperture/shutter first seen since the last save. */
    private void saveLeftSettings(boolean async){
        if(controlDriver==null||exposure==null)return;
        Map<String,String> e=exposure.original(),f=focus==null?null:focus.original();
        if(e==null&&f==null)return;
        Map<String,String> now,leftExposure;
        try{now=controlDriver.read();leftExposure=e==null?null:exposure.left();}
        catch(Exception error){event("native_settings_error","read "+cause(error));return;}
        android.content.SharedPreferences.Editor edit=getSharedPreferences("viewfinder_controls",0).edit();
        if(e!=null)edit.putString(NATIVE_EXPOSURE,NativeSettings.encode(e)).putString(LEFT_EXPOSURE,NativeSettings.encode(leftExposure));
        if(f!=null)edit.putString(LEFT_FOCUS,NativeSettings.encode(NativeSettings.project(now,f.keySet())));
        Map<String,String> w=wbShift==null?null:wbShift.original();
        if(w!=null)edit.putString(NATIVE_WB_SHIFT,NativeSettings.encode(w)).putString(LEFT_WB_SHIFT,NativeSettings.encode(wbShift.left()));
        Map<String,String> o=exposureOptions==null?null:exposureOptions.original();
        if(o!=null)edit.putString(NATIVE_OPTIONS,NativeSettings.encode(o)).putString(LEFT_OPTIONS,NativeSettings.encode(NativeSettings.project(now,o.keySet())));
        if(async)edit.apply();else if(!edit.commit())event("native_settings_error","commit failed");
    }
    /** After an exit restore: a part that matched is done; a part that did
     * not keeps its native values and records what stayed in the camera. */
    private void finishNativeSettings(Map<String,String> nativeExposure,Map<String,String> leftExposure,boolean exposureRestored,Map<String,String> nativeFocus,boolean focusRestored,
            Map<String,String> nativeShift,Map<String,String> leftShift,boolean shiftRestored,Map<String,String> nativeOptions,boolean optionsRestored){
        Map<String,String> now=null;
        if((!focusRestored&&nativeFocus!=null)||(!optionsRestored&&nativeOptions!=null))
            try{now=controlDriver.read();}catch(Exception error){event("native_settings_error","read "+cause(error));}
        android.content.SharedPreferences.Editor edit=getSharedPreferences("viewfinder_controls",0).edit();
        if(exposureRestored||nativeExposure==null)edit.remove(NATIVE_EXPOSURE).remove(LEFT_EXPOSURE);
        else if(leftExposure!=null)edit.putString(NATIVE_EXPOSURE,NativeSettings.encode(nativeExposure)).putString(LEFT_EXPOSURE,NativeSettings.encode(leftExposure));
        if(focusRestored||nativeFocus==null)edit.remove(NATIVE_FOCUS).remove(LEFT_FOCUS);
        else if(now!=null)edit.putString(LEFT_FOCUS,NativeSettings.encode(NativeSettings.project(now,nativeFocus.keySet())));
        // An unsupported shift never stored anything; an earlier session's
        // record stays for a session that can restore it.
        if(nativeShift!=null){
            if(shiftRestored)edit.remove(NATIVE_WB_SHIFT).remove(LEFT_WB_SHIFT);
            else if(leftShift!=null)edit.putString(NATIVE_WB_SHIFT,NativeSettings.encode(nativeShift)).putString(LEFT_WB_SHIFT,NativeSettings.encode(leftShift));
        }
        // A body without the options never stored anything; an earlier
        // session's record stays for a session that can restore it.
        if(nativeOptions!=null){
            if(optionsRestored)edit.remove(NATIVE_OPTIONS).remove(LEFT_OPTIONS);
            else if(now!=null)edit.putString(NATIVE_OPTIONS,NativeSettings.encode(nativeOptions)).putString(LEFT_OPTIONS,NativeSettings.encode(NativeSettings.project(now,nativeOptions.keySet())));
        }
        if(!edit.commit())event("native_settings_error","commit failed");
        if(!exposureRestored||!focusRestored||!shiftRestored||!optionsRestored)
            event("native_settings_kept","exposure="+!exposureRestored+" focus="+!focusRestored+" wb_shift="+!shiftRestored+" options="+!optionsRestored);
    }
    /** Picture Profile bodies get the PP hint once (the app cannot read PP). */
    private boolean pictureProfileHintDue(){
        if(!CaptureBaseLook.pictureProfileBody(captureModel))return false;
        android.content.SharedPreferences prefs=getSharedPreferences("viewfinder_controls",0);
        if(prefs.getBoolean(PICTURE_PROFILE_HINT,false))return false;
        prefs.edit().putBoolean(PICTURE_PROFILE_HINT,true).commit();
        event("picture_profile_hint","model="+captureModel);
        return true;
    }
    private void saveControlMemory(){
        if(exposure==null||!exposure.ready())return;
        try{exposure.refresh();}catch(Exception error){event("control_memory_error","refresh "+cause(error));}
        android.content.SharedPreferences.Editor edit=getSharedPreferences("viewfinder_controls",0).edit();
        edit.putString("exposure",exposure.memory().encode());
        if(focus!=null)edit.putString("focus",focus.memory().encode());
        if(wbShift!=null&&wbShift.available())edit.putString(WB_SHIFT,wbShift.memory().encode());
        if(exposureOptions!=null)edit.putString(OPTIONS,exposureOptions.memory().encode());
        if(!edit.commit())event("control_memory_error","commit failed");
    }
    private void clearOriginalReview(){showingOriginal=false;}
    private void maybeOpenGallery(){
        writingChanged();
        if(!playbackRequested||!productUi()||!active||closed||workerActive||pendingReceipts!=0||writing()||queued!=null||gate.state()!=PreJpegGate.State.READY||(pf1Native()&&pf1Shutter.switching())
                ||gallery!=null||(autoPreview!=null&&(autoPreview.state()!=AutoPreviewGate.State.PREVIEW||autoPreview.held())))return;
        playbackRequested=false;
        openGallery();
    }
    /** UI thread, READY with nothing left to write. The coloured preview has
     * already locked the release and stopped DirectShutter; an original-colour
     * session does the same here. Live view keeps running under the history. */
    private void openGallery(){
        suspendHistogram();
        // The lever belongs to the photo from here on; a lens still moving
        // would never see its 645 release because the browser takes it.
        stopZoomNow(SystemClock.uptimeMillis());
        halfPressHeld=false;applyHalfPress(halfPressFocus.pause(false));focusSummary.clear();
        try{if(autoPreview==null)holdShutter();}catch(Throwable e){failure("gallery_shutter",e);return;}
        galleryOpenedAt=SystemClock.elapsedRealtime();cataloguedAtOpen=catalogued;ui.removeCallbacks(unfiredPress);
        if(controls!=null)controls.closePanel(); // also drops a pending list write
        reviewing=false;clearOriginalReview();review.setVisibility(View.INVISIBLE);review.setImageBitmap(null);
        if(productHud!=null){productHud.hideLiveHint();productHud.setVisibility(View.INVISIBLE);}
        if(productHud!=null)productHud.finishMotion();
        gallery=new GalleryBrowser(this,galleryHost,GALLERY_CACHE_BYTES,false,"MENU 返回 LUT 库",uiMotion());
        page.addView(gallery.view(),new FrameLayout.LayoutParams(-1,-1));
        if(productHud!=null)gallery.pixelAspect(productHud.pixelAspect);
        GalleryBrowser.Seed seed=null;
        if(playbackOffset==0&&lastShotFile!=null&&lutReview!=null&&!lutReview.isRecycled())try{
            Bitmap copy=lutReview.copy(Bitmap.Config.ARGB_8888,false);if(copy!=null)seed=new GalleryBrowser.Seed(lastShotFile,copy,lastShotLut);
        }catch(OutOfMemoryError e){event("gallery_seed_skipped",e.toString());}
        gallery.resume(false);gallery.open(null,playbackOffset,galleryPhotos,seed);
        Runtime heap=Runtime.getRuntime();
        event("gallery_open","offset="+playbackOffset+" kept="+(galleryPhotos!=null)+" seed="+(seed!=null)+" camera_open=true preview="+(autoPreview==null?"original:"+galleryShutter:autoPreview.state().toString())
            +" heap_used="+(heap.totalMemory()-heap.freeMemory())+" heap_max="+heap.maxMemory());
    }
    /** Half-press/PLAY: back to the viewfinder. MENU: leave for the library,
     * history still on screen while the camera is released. */
    private void galleryLeft(boolean capture){
        GalleryBrowser g=gallery;if(g==null)return;
        event("gallery_left","capture="+capture+" read_in_flight="+g.reading()+" shown_ms="+(SystemClock.elapsedRealtime()-galleryOpenedAt));
        java.util.List<PhotoCatalog.Pair> listed=g.photos();if(listed!=null)galleryPhotos=listed;
        if(!capture){onBackPressed();return;}
        closeGallery();
        if(closing||closed||gate.state()!=PreJpegGate.State.READY)return;
        try{resumeShutter();}catch(Throwable e){failure("gallery_shutter",e);return;}
        if(productHud!=null){productHud.setVisibility(View.VISIBLE);productLive();}
    }
    /** Delete confirmed in the history. On the ILCE-7M2 4.01 Sony's deleteImage
     * did not return while this process held the camera and the history kept
     * every key: the reporter had to restart (issue #11). It returned 0.3 s
     * after the camera was released. So release it, as the PLAY handoff did
     * before 2026-11-22, and let the library delete from GalleryActivity,
     * which never opens the camera. Half-press there reopens capture. */
    private boolean galleryDelete(final PhotoCatalog.Pair pair){
        if(gallery==null||closing||closed)return false;
        event("gallery_delete_handoff","graded="+pair.graded.getName()+" original="+(pair.original!=null)+" shown_ms="+(SystemClock.elapsedRealtime()-galleryOpenedAt));
        boolean accepted=close(new Runnable(){public void run(){
            if(destroyed)return;
            setResult(RESULT_OK,new android.content.Intent().putExtra("open_gallery",true).putExtra("pair_id",pair.id).putExtra("delete_pair",pair.id));
            finish();
        }});
        if(!accepted)event("gallery_delete_busy","worker="+workerActive+" busy="+gate.busy()+" store_rpc="+storeRpcActive);
        return accepted;
    }
    private void shotCatalogued(PhotoCatalog.Pair pair){
        catalogued++;lastShotFile=pair.graded;lastShotLut=pair.lut;
        if(galleryPhotos==null)return;
        for(PhotoCatalog.Pair kept:galleryPhotos)if(kept.id.equals(pair.id))return; // a listing already read it
        // Same order as PhotoCatalog.list(): newest-first by photo path.
        int at=0;String path=pair.orderPath();
        while(at<galleryPhotos.size()&&galleryPhotos.get(at).orderPath().compareTo(path)>0)at++;
        galleryPhotos.add(at,pair);
    }
    private void closeGallery(){
        GalleryBrowser g=gallery;if(g==null)return;
        gallery=null;page.removeView(g.view());g.destroy();
    }
    /** Original-colour sessions run DirectShutter in READY. Browsing must not
     * expose a frame: lock the release and stop DirectShutter, as the coloured
     * preview does (AutoPreviewGate), and restart both on return. */
    private void holdShutter()throws Exception{
        if(pf1Native()&&pf1Shutter.software()){
            // Software shutter: nothing fires without a take call, and keys go to the history.
            galleryShutterResume=false;galleryShutter=SHUTTER_HELD;event("gallery_shutter_held","software_shutter=true");return;
        }
        if(!pf1Native())setReleaseLock(true,"gallery_hold");
        galleryShutterResume=false;
        if(!directShutterRunning){galleryShutter=SHUTTER_HELD;event("gallery_shutter_held","direct_shutter=false");return;}
        galleryShutter=SHUTTER_STOPPING;final Object owner=cameraEx;
        stopDirectShutter(new Runnable(){public void run(){
            if(closed||cameraEx!=owner||galleryShutter!=SHUTTER_STOPPING)return;
            galleryShutter=SHUTTER_HELD;event("gallery_shutter_held","direct_shutter=stopped");
            if(galleryShutterResume)try{resumeShutter();}catch(Throwable e){failure("gallery_shutter",e);}
        }});
        ui.postDelayed(new Runnable(){public void run(){
            if(!closed&&cameraEx==owner&&galleryShutter==SHUTTER_STOPPING)failure("gallery_shutter",new IOException("DirectShutter did not report stopped"));
        }},5000);
    }
    private void resumeShutter()throws Exception{
        // Still stopping: restart once the stop is acknowledged.
        if(galleryShutter==SHUTTER_STOPPING){galleryShutterResume=true;return;}
        if(galleryShutter!=SHUTTER_HELD)return;
        galleryShutter=SHUTTER_LIVE;galleryShutterResume=false;
        if(pf1Native()&&pf1Shutter.software()){event("gallery_shutter_live","software_shutter=true");return;}
        if(!directShutterRunning)startDirectShutter();
        if(!pf1Native())setReleaseLock(false,"gallery_resume");
        event("gallery_shutter_live","direct_shutter=true release_unlocked="+!pf1Native());
    }
    private void compareOriginal(boolean original){
        if(!reviewing||gate.state()!=PreJpegGate.State.READY||productHud==null)return;
        long begin=SystemClock.elapsedRealtime();
        if(closed||sourceReference==null||sourceReference.isRecycled()||lutReview==null||lutReview.isRecycled()){
            event("review_compare_skipped","closed="+closed+" reference="+(sourceReference!=null));return;}
        showingOriginal=original;setShotReview(original?sourceReference:lutReview);reviewHistogram(original?sourceReference:lutReview);
        productHud.setVisibility(View.VISIBLE);productHud.original=original;productHud.detail="";productHud.update();
        event("review_compare","role="+(original?"original":"graded")+" switch_ms="+(SystemClock.elapsedRealtime()-begin)+" jpeg_decode=false");
    }
    private void recordPair(){
        if(selectedLut==null||gradedFile==null||(paired()&&originalFile==null&&!originalHandedOff)||recordedPairShot==gate.shot())return;
        recordedPairShot=gate.shot();
        writeReceipt(originalFile,gradedFile,selectedLut,Math.max(0,displayedAt-pressAt),Math.max(0,nextReadyAt-pressAt));
    }
    private void writeReceipt(final File original,final File graded,final LutLibrary.Entry lut,final long display,final long ready){
        pendingReceipts++;
        work.post(new Runnable(){public void run(){try{
            final PhotoCatalog.Pair pair=new PhotoCatalog(ProductFiles.photos(),sd).save(original,graded,lut.name,lut.size,display,ready,ReviewLoader.capturedAt(original!=null?original:graded));
            event("pair_catalogued","original="+original+" graded="+graded);
            ui.post(new Runnable(){public void run(){shotCatalogued(pair);}});
        }catch(final IOException e){event("catalog_failed",e.toString());ui.post(new Runnable(){public void run(){lastShotFile=null;if(!destroyed&&productHud!=null){productHud.detail="照片已保存在 DCIM；回看记录保存失败";productHud.update();}}});}
        finally{ui.post(new Runnable(){public void run(){pendingReceipts--;maybeOpenGallery();if(stopAfterStore||exitAfterWrites)finishAfterWrites();exitProductProcess();}});}}});
    }
    /** Set once a session in this process has released the camera and every receipt. */
    private static volatile boolean priorSessionReleased;
    /** Auto power-off pauses and closes the session, but the camera may wake into
     * the library without destroying the paused screen, so this process outlives
     * it (A6300 2.01, 2026-11-17). Vendor RAW setup needs a fresh process: once the
     * old session released everything, hand the entry back to the library to
     * relaunch and end this process. */
    private void restartStaleProcess(){
        event("stale_capture_process","prior_released="+priorSessionReleased);
        if(!priorSessionReleased){
            status=new TextView(this);status.setText("上次拍摄还没有结束。\n请返回 LUT 库，关机再开机后重试。");setContentView(status);return;
        }
        setResult(Activity.RESULT_FIRST_USER,new android.content.Intent().putExtra("restart_capture",true).putExtra("lut_id",getIntent().getStringExtra("lut_id")));
        finish();
        ui.post(new Runnable(){public void run(){SupportDiagnostics.close();android.os.Process.killProcess(android.os.Process.myPid());}});
    }
    private void exitProductProcess(){
        // No camera handles or receipt writes may outlive the isolated process.
        // Finishing it makes the next entry satisfy the established fresh-JNI guard.
        if(productUi()&&closeComplete&&!cleanupFailed&&pendingReceipts==0)priorSessionReleased=true;
        if(productUi()&&destroyed&&closeComplete&&!cleanupFailed&&pendingReceipts==0){
            if(thread!=null)thread.quit();
            SupportDiagnostics.close();
            android.os.Process.killProcess(android.os.Process.myPid());
        }
    }
    private void stopDirectShutter(Runnable stopped)throws Exception{
        final long token=directShutterStop.request(stopped);
        if(token==0)return; // gallery or colour preview already requested the stop
        final Object owner=cameraEx;
        final String type="com.sony.scalar.hardware.CameraEx$DirectShutterStoppedCallback";
        try{
            Object callback=listener(type,new InvocationHandler(){public Object invoke(Object p,Method m,Object[] args){
                if(m.getDeclaringClass()==Object.class)return objectMethod(p,m,args);
                final String thread=Thread.currentThread().getName();
                final boolean onUi=android.os.Looper.myLooper()==ui.getLooper();
                Runnable acknowledge=new Runnable(){public void run(){
                    if(cameraEx!=owner)return;
                    Runnable done=directShutterStop.acknowledge(token);
                    if(done==null)return;
                    directShutterRunning=false;
                    event("direct_shutter_stopped","callback_thread="+thread+" ui_looper="+onUi);
                    done.run();
                }};
                if(onUi)acknowledge.run();else ui.post(acknowledge);
                return null;
            }});
            cameraType.getMethod("stopDirectShutter",Class.forName(type)).invoke(owner,callback);
        }catch(Exception error){
            directShutterStop.abandon();
            throw error;
        }
    }

    /** CameraEx.EventHandler posts the acknowledgement on its opening looper.
     * Keep the UI looper free and the release locked while stopping. */
    private void handBackShutter(){
        final long start=SystemClock.elapsedRealtime();
        if(!directShutterRunning){finishHandBack(false,true,start);return;}
        try{if(!pf1Native())setReleaseLock(true,"handback_lock");}
        catch(Throwable error){event("shutter_handback_error","lock "+cause(error));}
        final Runnable timeout=new Runnable(){public void run(){finishHandBack(true,false,start);}};
        ui.postDelayed(timeout,1000);
        try{
            stopDirectShutter(new Runnable(){public void run(){
                ui.removeCallbacks(timeout);
                finishHandBack(true,true,start);
            }});
        }catch(Throwable error){
            ui.removeCallbacks(timeout);
            event("shutter_handback_error","stop "+cause(error));
            finishHandBack(true,false,start);
        }
    }
    private void finishHandBack(boolean wasRunning,boolean stopped,long start){
        directShutterStop.abandon();
        shutterWasRunning=wasRunning;shutterStopped=stopped;
        shutterStopWaitMs=SystemClock.elapsedRealtime()-start;
        handBackComplete=true;
        // Allow any shutter/RAW notification already queued on the opening
        // looper to establish ownership before detaching its store listeners.
        if(wasRunning)ui.post(new Runnable(){public void run(){completeClose();}});
        else completeClose();
    }
    private void unlockForRelease(){
        boolean unlocked=false;
        // An unconfirmed stop can still expose. Only unlock on acknowledgement.
        if(shutterStopped&&!pf1Native())try{setReleaseLock(false,"release");unlocked=true;}
        catch(Throwable error){event("shutter_handback_error","unlock "+cause(error));}
        event("shutter_handback","direct_shutter_was_running="+shutterWasRunning+" stopped="+shutterStopped
            +" release_unlocked="+unlocked+" wait_ms="+shutterStopWaitMs);
    }
    private void release(Object value){if(value!=null)try{
        Method valid=value.getClass().getMethod("isValid");if(((Boolean)valid.invoke(value)).booleanValue())value.getClass().getMethod("release").invoke(value);
    }catch(Throwable e){cleanupFailed=true;event("release_error",cause(e).toString());}}
    /** Sony's APS-C crop keys, when this body exposes any (older A7 bodies may not). */
    private static String apscParameters(Camera.Parameters p){
        StringBuilder out=new StringBuilder();String flat=p.flatten();
        if(flat!=null)for(String pair:flat.split(";"))if(pair.toLowerCase(java.util.Locale.US).contains("apsc")){if(out.length()>0)out.append(',');out.append(pair);}
        return out.length()==0?"none":out.toString();
    }
    private static String zoomValues(Camera.Parameters p){StringBuilder s=new StringBuilder();
        for(String key:ZOOM_KEYS)s.append(key).append('=').append(p.get(key)).append(' ');
        return s.append("zoom=").append(p.get("zoom")).toString();}
    private boolean captureBusy(){
        return workerActive||storeRpcActive||gate.busy()||(storeCompletion!=null&&storeCompletion.pending());
    }
    private void close(){
        if(closing)completeClose();else close(null);
    }
    private boolean close(Runnable completion){
        stopZoomNow(SystemClock.uptimeMillis());
        if(closing||closed||captureBusy())return false;
        closing=true;active=false;afterClose=completion;
        if(controls!=null)controls.cancelPending();
        ui.removeCallbacks(applySelection);
        applyHalfPress(halfPressFocus.close());
        if(pf1Native()){
            clearNativeExposureTimeout();
            if(pf1StopTimeout!=null)ui.removeCallbacks(pf1StopTimeout);
            if(pf1Shutter.takeEnded())cancelNativeTake("close");
        }
        if(sequence!=null||(pf1Native()&&cameraEx!=null))handBackShutter();
        else finishHandBack(false,true,SystemClock.elapsedRealtime());
        return true;
    }
    private void completeClose(){
        if(closed||!handBackComplete||captureBusy())return;
        if(productUi()){recordPair();recordQueued(queued,true);}
        focusSummary.clear();
        closed=true;ui.removeCallbacks(storeWatchdog);
        if(storeObserverThread!=null)storeObserverThread.quit();
        if((recoveryDetached||afterClose!=null)&&review!=null)review.stopDisplayTracking();
        ui.removeCallbacks(retrySurface);surfaceWaitStarted=-1;
        if(storeCompletion!=null)storeCompletion.cancel();
        if(storeIndex!=null){storeIndex.close();storeIndex=null;}
        if(storeEvents!=null)try{storeEvents.close();storeEvents=null;}catch(Exception e){event("store_listener_close_error",cause(e).toString());}
        if(autoPreview!=null)autoPreview.close();
        if(isolationBarrier!=null)isolationBarrier.fail();
        ui.removeCallbacks(unfiredPress);
        if(isolationPreview!=null)try{isolationPreview.close();event("isolation_closed","baseline_restored=true");}
            catch(Exception e){event("isolation_restore_error",cause(e).toString());}
        if(productHud!=null){productHud.endDeveloping();productHud.finishMotion();productHud.logMotion();}
        ui.removeCallbacks(histogramSync);
        if(liveHistogram!=null){liveHistogram.close();liveHistogram=null;}
        if(telemetry!=null){telemetry.close();telemetry=null;}
        if(zoomTelemetry!=null){zoomTelemetry.close();zoomTelemetry=null;}
        if(focusNotifications!=null){focusNotifications.close();focusNotifications=null;}
        if(pf1Native()){restorePictureReview();unlockForRelease();}
        release(retainedImage);retainedImage=null;
        if(filter!=null)try{filter.getClass().getMethod("release").invoke(filter);}catch(Throwable e){cleanupFailed=true;event("filter_release_error",cause(e).toString());}filter=null;
        for(Object value:new Object[]{sequence,cameraEx})if(value!=null){
            if(value==cameraEx&&exposure!=null){
                ui.removeCallbacks(syncDial);ui.removeCallbacks(applySelection);ui.removeCallbacks(unfiredPress);ui.removeCallbacks(saveLeftSettings);
                if(controls!=null)controls.cancelPending();
                unregisterModeDial();saveControlMemory();controls=null;zoomControl=null;
                Map<String,String> nativeFocus=focus==null?null:focus.original(),leftExposure=null;
                boolean focusRestored=true,exposureRestored=true;
                if(focus!=null)try{focus.close();event("focus_restored","original settings readback matched");}
                catch(Exception e){focusRestored=false;event("focus_restore_error",cause(e).toString());}
                focus=null;
                // Metering and ISO AUTO limits go back while the camera is
                // still in P/A/S/M: the exposure restore may leave it in a
                // mode (intelligent auto) that refuses these writes.
                boolean optionsRestored=true;Map<String,String> nativeOptions=null;
                if(exposureOptions!=null){
                    try{exposureOptions.close();event("exposure_options_restored","original settings readback matched");}
                    catch(Exception e){optionsRestored=false;event("exposure_options_restore_error",cause(e).toString());}
                    nativeOptions=exposureOptions.original();
                }
                exposureOptions=null;
                // 拍摄底色 goes back after the colour preview restored its
                // baseline (closed above) and while the camera is still in
                // P/A/S/M: the style first, then its details, then the effect.
                if(captureBase!=null){
                    try{
                        if(captureBase.owned()){
                            captureBase.close();
                            event("capture_base_restored","original settings readback matched");
                        }
                    }catch(Exception e){event("capture_base_restore_error",cause(e).toString());}
                }
                captureBase=null;
                try{exposure.close();event("exposure_restored","original settings readback matched");}
                catch(Exception e){exposureRestored=false;event("exposure_restore_error",cause(e).toString());
                    try{leftExposure=exposure.left();}catch(Exception error){event("native_settings_error","read "+cause(error));}}
                // After close: a native value first seen while restoring counts.
                Map<String,String> nativeExposure=exposure.original();
                exposure=null;
                // After the exposure restore put the native preset back: the
                // shift restores each preset it changed, that preset last.
                boolean shiftRestored=true;Map<String,String> nativeShift=null,leftShift=null;
                if(wbShift!=null&&wbShift.available()){
                    try{wbShift.close();event("wb_shift_restored","original settings readback matched");}
                    catch(Exception e){shiftRestored=false;event("wb_shift_restore_error",cause(e).toString());}
                    nativeShift=wbShift.original();leftShift=wbShift.left();
                }
                wbShift=null;
                if(controlDriver!=null)finishNativeSettings(nativeExposure,leftExposure,exposureRestored,nativeFocus,focusRestored,nativeShift,leftShift,shiftRestored,nativeOptions,optionsRestored);
                controlDriver=null;
            }
            if(value==cameraEx&&!originalZoom.isEmpty()){
                try{
                    Camera.Parameters restore=camera.getParameters();for(Map.Entry<String,String> entry:originalZoom.entrySet())restore.set(entry.getKey(),entry.getValue());
                    event("zoom_restore_begin",originalZoom.toString());camera.setParameters(restore);
                    event("zoom_restore_done",zoomValues(camera.getParameters()));originalZoom.clear();
                }catch(Throwable e){event("zoom_restore_error",cause(e).toString());}
            }
            if(value==cameraEx&&captureSetup!=null)try{
                captureSetup.close();
                if(captureSetup.restoredQuality())event("quality_restored","original JPEG readback matched");
                captureSetup=null;event("capture_settings_restored","capture format verified on close");
            }catch(Exception e){event("capture_settings_restore_error",cause(e).toString());}
            if(value==sequence)unlockForRelease();
            try{
            event("release_begin",value.getClass().getName());value.getClass().getMethod("release").invoke(value);event("release_done",value.getClass().getName());
            if(value==cameraEx&&previewDriver!=null)previewDriver.cameraReleased();
            }catch(Throwable e){cleanupFailed=true;event("close_error",cause(e).toString());}
        }
        sequence=null;cameraEx=null;camera=null;
        if(pf1Engine!=0){Native.destroy(pf1Engine);pf1Engine=0;}
        if(lutCache!=0){Native.releaseDeviceLut(lutCache);lutCache=0;}
        if(lutReview!=null){if(review!=null)review.setImageBitmap(null);lutReview.recycle();lutReview=null;}
        clearOriginalReview();
        if(sourceReference!=null){sourceReference.recycle();sourceReference=null;}
        event("closed","journal_write_ms="+journalWriteMs());closeJournal();if(destroyed&&thread!=null&&pendingReceipts==0)thread.quit();
        if(recoveryFence!=null&&!cleanupFailed)try{recoveryFence.released();}catch(IOException error){cleanupFailed=true;android.util.Log.w("SonyPreJpeg","recovery_fence_retained",error);}
        closeComplete=true;
        Runnable completion=afterClose;afterClose=null;
        if(completion!=null)completion.run();
        else if(resumedDuringClose&&!destroyed){active=true;resumeClosed();}
        exitProductProcess();
    }
    private void finishCapture(){
        if(destroyed)return;
        if(closeComplete){finish();return;}
        Runnable finishWhenReleased=new Runnable(){public void run(){if(!destroyed)finish();}};
        if(closing){
            if(afterClose==null)afterClose=finishWhenReleased;
        }else if(!close(finishWhenReleased))finish();
    }
    private void resumeClosed(){
        if(startupFailure==null){
            if(gate.state()!=PreJpegGate.State.FAILED)setResult(RESULT_OK);
            finish();
        }else if(review!=null)try{review.startDisplayTracking();review.showGraphicsOutput();}
        catch(Exception e){android.util.Log.e("SonyPreJpeg","error_display_resume_failed",e);}
    }
    @Override protected void onResume(){super.onResume();
        if(closing&&!closeComplete){resumedDuringClose=true;return;}
        active=true;
        if(recoveryDetached&&storeCompletion!=null&&storeCompletion.pending()){showStoreRecovery();return;}
        // Closed while paused (standby, power switch): close() only succeeds when
        // idle, so unless the session had failed this is a normal end. Without a
        // result the library showed 拍摄会话意外结束 after a power cycle on
        // ILCE-7R 3.20, which resumed this page instead of opening the library
        // (NAS a7r1 report, beta.3: the session had logged closed at 480.6 s).
        if(closed){resumeClosed();return;}
        if(productUi())SonyAppPolicy.register(this);
        if(review!=null)try{review.startDisplayTracking();}catch(Exception e){failure("display_geometry",e);close();return;}
        if(preparePending){
            preparePending=false;
            // Claim ownership on the UI thread before the worker is queued;
            // onPause must not release resources between its guard and startup.
            workerActive=true;
            if(!work.post(new Runnable(){public void run(){prepare();}})){
                workerActive=false;failure("prepare_worker",new IOException("capture preparation worker unavailable"));close();return;
            }
        }
        open();
    }
    private void lifecycle(String stage){
        event("activity_"+stage,"finishing="+isFinishing()+" state="+gate.state()+" closed="+closed+" closing="+closing+" store_pending="+(storeCompletion!=null&&storeCompletion.pending())+" receipts="+pendingReceipts);
    }
    @Override protected void onStop(){if(productUi())lifecycle("stop");super.onStop();}
    @Override protected void onPause(){
        if(productUi())lifecycle("pause");
        if(productUi()&&storeCompletion!=null&&storeCompletion.pending()){
            storeCompletion.requestStop();stopAfterStore=true;recoveryDetached=true;
        }
        resumedDuringClose=false;
        halfPressHeld=false;
        applyHalfPress(halfPressFocus.pause(gate.busy()));
        if(gallery!=null)gallery.pause();
        if(productHud!=null)productHud.finishMotion(); // no frame timer survives a pause
        active=false;ui.removeCallbacks(exitRetry);ui.removeCallbacks(applySelection);if(controls!=null)controls.cancelPending();ui.removeCallbacks(retrySurface);surfaceWaitStarted=-1;ui.removeCallbacks(hideReviewStatus);ui.removeCallbacks(processingTick);ui.removeCallbacks(restoreGraphics);if(review!=null&&!recoveryDetached)review.stopDisplayTracking();close();super.onPause();}
    @Override protected void onDestroy(){if(productUi())lifecycle("destroy");destroyed=true;closeGallery();close();if(closeComplete&&thread!=null&&pendingReceipts==0)thread.quit();
        if(Thread.getDefaultUncaughtExceptionHandler()==exceptionHandler)Thread.setDefaultUncaughtExceptionHandler(previousExceptionHandler);
        super.onDestroy();exitProductProcess();}
    @Override public void onBackPressed(){
        if(closing&&!closeComplete)return;
        // A shot in progress or a background write finishes first; an overdue
        // store keeps the recovery path below.
        if(pf1Native()&&(gate.busy()||workerActive||pendingReceipts!=0)){
            exitAfterWrites=true;
            return;
        }
        if(queuedStores&&(writing()||workerActive||gate.busy())&&storeCompletion!=null
                &&!storeCompletion.overdue(storeCompletion.token(),SystemClock.elapsedRealtime())){
            if(!exitAfterWrites)event("exit_requested","writing="+writing()+" busy="+(workerActive||gate.busy()));
            exitAfterWrites=true;
            if(productHud!=null&&!workerActive&&!gate.busy()){productHud.hideLiveHint();productHud.mode="error";productHud.detail="正在写入照片";
                productHud.progress="写完后自动返回 LUT 库。";productHud.footer="请保持相机开机";productHud.update();}
            return;
        }
        if(storeCompletion!=null&&storeCompletion.pending()){
            storeCompletion.requestStop();stopAfterStore=true;
            if(productUi()&&recoveryFence!=null&&storeCompletion.overdue(storeCompletion.token(),SystemClock.elapsedRealtime())){
                recoveryDetached=true;recoverySnapshot("return_to_library");
                // Finish the screen only. Native worker and retained buffers
                // stay alive; the library's persistent fence blocks reopening.
                setResult(Activity.RESULT_FIRST_USER,new android.content.Intent().putExtra("capture_recovery",true).putExtra("exit_app",exitApp));finish();return;
            }
            if(productHud!=null){productHud.mode="error";productHud.detail="正在结束此次拍摄";
                productHud.progress="正在确认已提交照片的保存。\n确认后返回 LUT 库。";productHud.footer="请保持相机开机";productHud.update();}
            return;
        }
        if(!workerActive&&!gate.busy()){
        if(startupFailure==null&&gate.state()!=PreJpegGate.State.FAILED)setDoneResult();
        finishCapture();
    }}
    public void surfaceCreated(SurfaceHolder h){if(h==holder){surfaceGate.created();event("surface_created","");open();}}
    public void surfaceChanged(SurfaceHolder h,int f,int w,int height){if(h==holder){surfaceGate.changed();event("surface_changed","width="+w+" height="+height);open();}}
    public void surfaceDestroyed(SurfaceHolder h){if(h==holder){
        if(recoveryDetached){surfaceGate.destroyed();return;}
        surfaceGate.destroyed();ui.removeCallbacks(retrySurface);event("surface_destroyed","");
        if(!surfaceGate.started()){
            // Precision/display changes can recreate the surface before the
            // camera has opened. Wait for the replacement instead of closing
            // an otherwise valid, still-preparing capture session.
            open();return;
        }
        if(!closing&&!closed&&active&&gate.shot()==0&&gate.state()!=PreJpegGate.State.FAILED)
            failure("preview_surface_lost",new IOException("preview surface lost after camera open"));
        close();
    }}
    @Override public boolean dispatchKeyEvent(KeyEvent e){int key=e.getKeyCode(),scan=e.getScanCode();
        if(closing&&!closeComplete)return true;
        // The shutter comes first: a half or full press lands every overlay
        // animation and removes its frame timer before anything else runs.
        if(productHud!=null&&(UiKeys.shutter(e)||key==KeyEvent.KEYCODE_FOCUS)){productHud.finishMotion();if(gallery!=null)gallery.finishMotion();}
        // A lever still driving the lens stops on the next unrelated press:
        // the lever's own 645 release can be lost when a key follows quickly.
        if(productUi()&&zoomControl!=null&&zoomControl.running()&&e.getAction()==KeyEvent.ACTION_DOWN
                &&ZoomControl.key(scan)==ZoomControl.NONE&&ZoomControl.key(key)==ZoomControl.NONE)
            stopZoomNow(SystemClock.uptimeMillis());
        if(productUi()&&UiKeys.modeDial(e)){
            // Sony applies the PASM dial itself. Leaving the key to the
            // framework can close a third-party app; follow the readback.
            if(e.getAction()==KeyEvent.ACTION_DOWN){event("mode_dial_key","key="+key+" scan="+scan);dialMoved();}
            return true;
        }
        // Leaving (e.g. the playback handoff): the camera, review bitmaps and
        // controls are already released. Keys queued while close() ran must not
        // reach them. Error pages close without finishing and keep their keys.
        if(productUi()&&closed&&isFinishing()){
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)event("key_after_close","key="+key+" scan="+scan);
            return true;
        }
        if(productUi()&&gallery!=null){
            boolean press=e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0&&(UiKeys.shutter(e)||key==KeyEvent.KEYCODE_FOCUS);
            if(!press||gallery.deleting())return gallery.dispatchKey(e)||super.dispatchKeyEvent(e);
            // A half or full press leaves the history, then counts as that
            // press below: the coloured preview restores capture colours, as
            // from a shot's review. Original colour: DirectShutter restarts
            // now, so this press itself is not a shot.
            event("gallery_shutter_key","key="+key+" scan="+scan+" read_in_flight="+gallery.reading());
            gallery.leave(true);
            if(gallery!=null||autoPreview==null)return true;
        }
        // Trash key: safe exit to the native camera. The history above keeps
        // it (its delete is DOWN; in native playback the key deletes a photo).
        if(productUi()&&UiKeys.exit(e)){
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)event("exit_key","key="+key+" scan="+scan+" state="+gate.state());
            else if(e.getAction()==KeyEvent.ACTION_UP)requestAppExit("trash_key");
            return true;
        }
        if(productUi()&&zoomControl!=null){
            int lever=ZoomControl.key(scan);if(lever==ZoomControl.NONE)lever=ZoomControl.key(key);
            if(lever!=ZoomControl.NONE){
                // 645 normally arrives on the lever's release, but firmware also
                // pairs the centre code with ACTION_UP; accept it either way.
                if(lever==ZoomControl.RELEASE){
                    long now=SystemClock.uptimeMillis();scheduleZoomStop(zoomControl.release(now),now);
                }else if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
                    long now=SystemClock.uptimeMillis();
                    if((controls==null||!controls.panelOpen())&&controlsAdjustable(false)){
                        ui.removeCallbacks(zoomStop);
                        // A confirmed ISO/WB/option value still waiting for its
                        // 250 ms write goes to the camera before the lens moves.
                        if(controls!=null&&controls.writePending()){
                            ui.removeCallbacks(applySelection);selectionRetries=0;
                            String what=controls.pendingState();controls.flush();event("control_write",what+" before=zoom");
                        }
                        try{zoomControl.press(lever,now);ui.postDelayed(zoomStop,ZoomControl.MAX_RUN_MS);}
                        catch(Exception error){event("zoom_error","press "+cause(error));}
                    }else event("zoom_ignored","gate="+gate.state()+" panel="+(controls!=null&&controls.panelOpen()));
                }else if(e.getAction()==KeyEvent.ACTION_UP){
                    long now=SystemClock.uptimeMillis();scheduleZoomStop(zoomControl.release(now),now);
                }
                return true;
            }
        }
        if(productUi()&&controls!=null&&e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0
                &&(UiKeys.shutter(e)||key==KeyEvent.KEYCODE_FOCUS)&&(controls.panelOpen()||controls.writePending())){
            // The highlighted value goes to the camera before the press is handled.
            ui.removeCallbacks(applySelection);controls.shutter(controlsAdjustable(true));
        }
        if(key==518||scan==518||key==KeyEvent.KEYCODE_CAMERA){
            // A held button may still be waiting for focus; judge the press only once it is released.
            if(e.getAction()==KeyEvent.ACTION_UP){fullPressHeld=false;if(!pf1Native())watchUnfiredPress();}
            else if(e.getRepeatCount()==0){fullPressHeld=true;ui.removeCallbacks(unfiredPress);}
        }
        boolean half=key==516||scan==516||key==KeyEvent.KEYCODE_FOCUS;
        boolean halfUp=key==772||scan==772||(half&&e.getAction()==KeyEvent.ACTION_UP);
        boolean halfDown=half&&e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0;
        if(halfUp){
            halfPressHeld=false;
            boolean ready=gate.state()==PreJpegGate.State.READY;
            applyHalfPress(halfPressFocus.s1Up(ready));
            if(ready)focusSummary.clear();
        }else if(halfDown)halfPressHeld=true;
        if(automaticNativePreview()&&(UiKeys.shutter(e)||key==KeyEvent.KEYCODE_FOCUS||key==772||scan==772||key==774||scan==774)){
            if(autoPreview==null){
                if(gate.state()!=PreJpegGate.State.READY)return true;
            }else{
                event("auto_preview_key","key="+key+" scan="+scan+" action="+e.getAction()+" state="+autoPreview.state()
                    +" age_ms="+(SystemClock.uptimeMillis()-e.getEventTime()));
                if(halfUp){autoPreview.release();return true;}
                if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0&&(half||key==518||scan==518||key==KeyEvent.KEYCODE_CAMERA)){
                    if(gate.state()==PreJpegGate.State.READY){
                        // The release is locked in the coloured preview: clear
                        // the histogram listener before restore and restart.
                        showViewfinder();suspendHistogram();autoPreview.press();productLive();
                    }
                }
                if(!autoPreview.ready())return true;
            }
        }
        if(previewIsolationProbe()&&(isolationBarrier==null||!isolationBarrier.captureReady())){
            if(UiKeys.shutter(e)){
                if(e.getAction()==KeyEvent.ACTION_DOWN)event("isolation_shutter_blocked","key="+key+" direct_shutter=false");
                return true;
            }
            if(UiKeys.key(e)==UiKeys.OK){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)prepareIsolationCapture();return true;
            }
        }
        if(productUi()){
            int action=UiKeys.key(e);
            if(action==UiKeys.PLAY){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
                    event("playback_key","key="+key+" scan="+scan+" state="+gate.state());
                    playbackOffset=0;playbackRequested=true;maybeOpenGallery();
                }
                return true;
            }
            int dial=UiKeys.dial(e);
            if(reviewing&&(dial!=0||action==UiKeys.LEFT||action==UiKeys.RIGHT||action==UiKeys.OK||action==UiKeys.UP||action==UiKeys.DOWN)){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&(dial!=0||e.getRepeatCount()==0)){
                    int turn=dial!=0?dial:action==UiKeys.RIGHT?1:action==UiKeys.LEFT?-1:0;
                    if(turn<0){playbackOffset=1;playbackRequested=true;maybeOpenGallery();}
                    else if(action==UiKeys.OK)compareOriginal(!showingOriginal);
                    else if(action==UiKeys.UP&&gate.state()==PreJpegGate.State.READY)
                        productHud.setVisibility(productHud.getVisibility()==View.VISIBLE?View.INVISIBLE:View.VISIBLE);
                }
                return true;
            }
            ControlLayout.Input rotary=UiKeys.rotary(e);
            if(rotary!=null&&controls!=null){
                if(controls.cameraOwns(rotary))return true;
                if(e.getAction()==KeyEvent.ACTION_DOWN){
                    if(controlsAdjustable(!controls.panelOpen()))controls.rotate(rotary,UiKeys.rotaryDirection(e));
                    else event("control_ignored","rotary="+rotary+" gate="+gate.state()+" preview="+(autoPreview==null?"none":autoPreview.state()));
                }
                return true;
            }
            if(action==UiKeys.BACK&&e.getAction()==KeyEvent.ACTION_UP&&consumeBackRelease){consumeBackRelease=false;return true;}
            if(controls!=null&&controls.panelOpen()&&action!=UiKeys.NONE){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&(e.getRepeatCount()==0||action!=UiKeys.OK&&action!=UiKeys.BACK)){
                    // MENU closes the list; its release must not also leave the viewfinder.
                    if(action==UiKeys.BACK)consumeBackRelease=true;
                    if(controlsAdjustable(false))controls.press(action);else controls.closePanel();
                }
                return true;
            }
            if(action==UiKeys.UP){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0&&gate.state()==PreJpegGate.State.READY){
                    productHud.liveInfoVisible=!productHud.liveInfoVisible;productHud.hideLiveHint();productHud.update();
                    event("viewfinder_info","visible="+productHud.liveInfoVisible);
                    applyHistogram();
                }
                return true;
            }
            if(action==UiKeys.LEFT||action==UiKeys.RIGHT||action==UiKeys.OK||action==UiKeys.DOWN){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0&&controls!=null){
                    if(controlsAdjustable(false))controls.press(action);
                    else event("control_ignored","action="+action+" gate="+gate.state()+" preview="+(autoPreview==null?"none":autoPreview.state()));
                }
                return true;
            }
        }
        if(key==KeyEvent.KEYCODE_BACK||key==KeyEvent.KEYCODE_MENU||scan==514){if(e.getAction()==KeyEvent.ACTION_UP)onBackPressed();return true;}
        boolean shutter=scan==516||scan==517||scan==518||key==516||key==517||key==518||key==KeyEvent.KEYCODE_CAMERA
            ||(half&&halfPressFocus.driver==HalfPressFocus.Driver.APP);
        if(shutter){
            boolean full=scan==518||key==518||key==KeyEvent.KEYCODE_CAMERA;
            if(e.getAction()==KeyEvent.ACTION_UP){
                if(full&&pf1Native()&&pf1Shutter.software())return true;
                return super.dispatchKeyEvent(e);
            }
            if(pf1Native()&&pf1Shutter.switching())return true;
            if(gate.state()!=PreJpegGate.State.READY)return true;
            if(continuous)showViewfinder();
            boolean live=pf1Native()?pf1Shutter.live(directShutterRunning):directShutterRunning;
            if(pf1Native()&&(!active||!live||exitAfterWrites))return true;
            if(halfDown&&active&&live&&halfPressFocus.needsRequest())
                applyHalfPress(halfPressFocus.s1Down(focusMode()));
            if(productHud!=null)productHud.hideLiveHint();
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0&&full){
                if(active&&live&&halfPressFocus.driver==HalfPressFocus.Driver.APP){
                    String mode=halfPressFocus.needsRequest()?focusMode():null;
                    applyHalfPress(halfPressFocus.s2Down(halfPressHeld,mode));
                }
                arm("physical_full_press");
                if(pf1Native()&&pf1Shutter.software()){takeNativePicture();return true;}
            }
        }
        return super.dispatchKeyEvent(e);
    }
}

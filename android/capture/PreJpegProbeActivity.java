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
    private LutLibrary.Entry selectedLut;
    private PhotoHud productHud;
    private volatile boolean developEnabledThisShot;
    private ManualExposure exposure;
    private FocusControls focus;
    private int focusViewPattern=FocusTarget.NORMAL_VIEW;
    private WhiteBalanceShift wbShift;
    private WhiteBalanceKelvin wbKelvin;
    private ExposureOptions exposureOptions;
    /** 拍摄底色 (Creative Style / Picture Effect under the LUT); null when the body has neither. */
    private CaptureBaseLook captureBase;
    private ViewfinderControls controls;
    private ZoomControl zoomControl;
    private ZoomTelemetry zoomTelemetry;
    private boolean zoomGauge;
    private final Runnable zoomStop=new Runnable(){public void run(){stopZoomNow(SystemClock.uptimeMillis());}};
    private boolean consumeBackRelease;
    private CameraInputs.ModeDial modeDial;
    private int pendingDialPosition=-1;
    private android.content.BroadcastReceiver modeDialReceiver;
    private int dialSyncRetries;
    private final class ControlLog implements ManualExposure.Log,FocusControls.Log,WhiteBalanceShift.Log,ExposureOptions.Log,CaptureBaseLook.Log,ZoomControl.Log {
        public void log(String name,String detail){event(name,detail);}
    }
    private final ViewfinderControls.Host controlHost=new ViewfinderControls.Host(){
        public void changed(){
            cachedShotParameters=null; // the next shot reads the changed settings
            showUserExposure();refreshControls();
            ui.removeCallbacks(saveLeftSettings);if(!closed)ui.postDelayed(saveLeftSettings,LEFT_SAVE_DELAY_MS);
        }
        public void hint(String text){if(productHud!=null&&!closed){productHud.showLiveHint(text);}}
        public void failed(String where,Exception error){
            Throwable root=cause(error);event("control_error",where+" "+root);
            if(productHud!=null&&!closed)productHud.showLiveHint(I18n.f("设置未生效：%s",root.getMessage()==null?root.getClass().getSimpleName():root.getMessage()));
        }
        public void kelvinMoved(){
            if(productHud==null||closed)return;
            boolean showedKelvin=productHud.liveKelvin;
            fillReadouts();
            productHud.kelvinValue=controls.shownKelvin();
            productHud.kelvinPanelText=controls.kelvinLabel();
            if(showedKelvin==productHud.liveKelvin)productHud.kelvinChanged();else productHud.update();
        }
        public void selectionMoved(){
            // UI first: the moved highlight is drawn with this key; the camera
            // write (parameter reads and write: up to about a second on the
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
        public void evDialSettled(){
            ui.removeCallbacks(saveLeftSettings);
            saveLeftSettings(false);
        }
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
        public boolean magnifierAvailable(){return focusMagnifier!=null&&focusMagnifier.supported();}
        public void magnify(){
            if(focusMagnifier!=null&&!focusMagnifier.start()&&liveView.waiting()&&productHud!=null)productHud.showLiveHint(I18n.t("正在恢复取景…"));
        }
    };
    /** Trailing pause after the latest UI-first control adjustment. */
    static final long SELECTION_SETTLE_MS=250;
    private int selectionRetries;
    private final Runnable applySelection=new Runnable(){public void run(){
        if(controls==null||closed||!controls.writePending())return;
        if(gallery!=null||!controlsAdjustable()){
            // A software selection times out after 2 s. The new physical
            // dial position still belongs to the body once capture/review ends.
            if(selectionRetries<8)selectionRetries++;
            else if(controls.selectionPending()){
                event("control_write_dropped",controls.pendingState()+" gate="+gate.state());
                controls.cancelPending();
            }
            if(controls.writePending()&&active)ui.postDelayed(this,SELECTION_SETTLE_MS);
            return;
        }
        selectionRetries=0;
        String what=controls.pendingState();long start=SystemClock.uptimeMillis();
        controls.flush();
        event("control_write",what+" ms="+(SystemClock.uptimeMillis()-start));
    }};
    /** The body's focus mode dial, or a lens that changed the mode: never
     * write or read camera settings during a capture; follow when it ends. */
    private boolean focusDialMoved,focusModeReported;
    private int focusDialPosition=-1,focusSyncRetries;
    private final Runnable syncFocusMode=new Runnable(){public void run(){
        if(closed||focus==null||controls==null)return;
        if(gallery!=null||!controlsAdjustable()){
            if(!active)return;
            // The gallery may stay open for long; a turned dial still counts after it.
            if(gallery!=null||focusSyncRetries++<240)ui.postDelayed(this,250);else event("focus_sync_abandoned","state="+gate.state());
            return;
        }
        focusSyncRetries=0;String before=focus.focusMode();
        try{
            if(focusDialMoved){
                String position=CameraInputs.focusDialMode();
                if(position==null)position=CameraInputs.focusDialMode(focusDialPosition);
                focusDialMoved=false;
                if(position!=null)focus.followDial(position);
            }else if(focusModeReported)focus.refreshSensor();
        }catch(Exception error){event("focus_sync_error",cause(error).toString());}
        focusModeReported=false;
        if(before==null?focus.focusMode()!=null:!before.equals(focus.focusMode()))controls.focusModeMoved();
    }};
    private void focusModeMoved(){
        focusSyncRetries=0;ui.removeCallbacks(syncFocusMode);
        ui.postDelayed(syncFocusMode,150);
    }
    private final Runnable syncDial=new Runnable(){public void run(){
        if(closed||controls==null)return;
        if(workerActive||gate.state()!=PreJpegGate.State.READY){
            // Never write camera settings during a capture/transition; follow later.
            if(dialSyncRetries++<40)ui.postDelayed(this,250);else event("dial_sync_deferred_abandoned","state="+gate.state());
            return;
        }
        dialSyncRetries=0;
        int reported=CameraInputs.reportedDialPosition();
        observeModeDial(pendingDialPosition,reported);
        int position=pendingDialPosition>=0?pendingDialPosition:CameraInputs.dialPosition(reported);
        pendingDialPosition=-1;
        if(!modeDial.physical())return;
        event("mode_dial_position","code="+position+" name="+ControlLayout.dialName(position)+" status="+CameraInputs.dialStatus());
        controls.dialChanged(position);
        cachedShotParameters=null;
    }};
    private CaptureSetup captureSetup;
    private CameraExposureDriver captureParameters;
    private volatile CaptureShotParameters cachedShotParameters;
    private CaptureGeometry captureGeometry=new CaptureGeometry(6000,4000);
    private CaptureGeometry sensorMaximum, developedGeometry, logicalOutputSize, reviewGeometry;
    private String advertisedSizes, captureApsc;
    private String formatReadback="", formatMatches="", formatTag="";
    private CaptureMemoryMap.Selection captureMap;
    private final CaptureSurfaceGate surfaceGate=new CaptureSurfaceGate();
    private long surfaceWaitStarted=-1;
    private final Runnable retrySurface=new Runnable(){public void run(){open();}};
    private CaptureJpegQuality captureQuality;
    private boolean shotFormatVerified;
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
        long token=storeCompletion.token();
        if(storeCompletion.overdue(token,SystemClock.elapsedRealtime())){
            // The confirmation thread normally ends the wait itself; it cannot
            // while a read of the card does not return.
            if(productUi()&&(queuedStores||paired())&&storeCompletion.handOffOverdue(token,SystemClock.elapsedRealtime())){
                event("store_wait_ended","by=watchdog observer_last_ms="+storeObserverAt);
                if(queuedStores)queuedHandedOff(token);else pairHandedOff(token,gate.shot());
                return;
            }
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
        cancelShutter(I18n.t("相机没有释放快门 · 请重新按下快门"));
    }};
    private void watchUnfiredPress(){
        ui.removeCallbacks(unfiredPress);
        if(shutterNoticed||productHud==null||gate.state()!=PreJpegGate.State.ARMED)return;
        long wait=ShutterConfirmation.waitMs(productHud.readout.shutterNumerator,productHud.readout.shutterDenominator);
        if(wait>0)ui.postDelayed(unfiredPress,wait);
    }
    private CaptureTelemetry telemetry;
    private final FocusFeedback focusFeedback=new FocusFeedback();
    private final ShutterKeyTrace shutterKeys=new ShutterKeyTrace(new ShutterKeyTrace.Log(){
        public void log(String name,String detail){event(name,detail);}
    });
    private final FocusJournal focusJournal=new FocusJournal(new ControlLog());
    private FocusNotifications focusNotifications;
    private CameraFocusMagnifier focusMagnifier;
    private FocusModeWatch focusModeWatch;
    private boolean halfPressHeld;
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
    /** Live view is really back, not only requested; see {@link LiveViewReturn}. */
    private final LiveViewReturn liveView=new LiveViewReturn();
    private boolean liveViewHint;
    private AutoReviewEnd autoReviewEnd;
    private final Runnable liveViewCheck=new Runnable(){public void run(){checkLiveView(false);}};
    private HandlerThread thread;private Handler work;
    private SurfaceHolder holder;private TextView status;
    private Object cameraEx,sequence,filter;private Camera camera;
    private final DirectShutter directShutter=new DirectShutter();
    private Runnable finishOnRelease;
    private boolean closeAwaitingShutter, shutterStopTimedOut;
    private long menuDownAt=-1, menuExitAt=-1;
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
    /** ＋RAW: makes and places the Lightroom sidecars (LightroomLook) off
     * the capture and work threads. */
    private java.util.concurrent.ExecutorService lookWriter;
    /** Adobe profile name of the style this shot is developed with, or null. */
    private volatile String shotBase;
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
     * entry and no prediction, so every queued store is handed off.
     * "no_receipt": the named protocol, but its receipts and index entries never
     * arrive, so every store ends by the named hand-off. */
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
        final long shot,pressedAt;final LutLibrary.Entry lut;final String base;volatile long token; // token: diagnostics only
        volatile File file;volatile boolean failed,handedOff;long display=-1,ready=-1;boolean recorded;
        QueuedShot(long shot,long pressedAt,LutLibrary.Entry lut,String base){this.shot=shot;this.pressedAt=pressedAt;this.lut=lut;this.base=base;}
    }
    /** The released shot whose store is unconfirmed or whose record is unwritten. */
    private volatile QueuedShot queued;
    /** The last shot whose storeImage returned: the camera has the photo. */
    private volatile long queuedHandedOver=-1;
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
        if(controls!=null)controls.closePanel(true);
        onBackPressed();
        // A shot without background writes ignores MENU until it ends; retry.
        if(!isFinishing()&&finishOnRelease==null&&!exitAfterWrites&&!stopAfterStore)ui.postDelayed(exitRetry,500);
    }
    private final Runnable exitRetry=new Runnable(){public void run(){if(exitApp&&active)requestAppExit("retry");}};
    private void setDoneResult(){
        if(!exitApp&&menuExitAt<0){setResult(RESULT_OK);return;}
        setResult(RESULT_OK,new android.content.Intent().putExtra("exit_app",exitApp).putExtra("capture_menu_uptime",menuExitAt));
    }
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
    private boolean lutApplied,fuseSourceReference;
    /** Descriptor token the LUT must find before mapping the retained image. */
    private String lutDescriptor;
    private CaptureGeometry reviewCrop;
    private Bitmap sourceReference;
    private final int[] gradedReviewBins=new int[LumaHistogram.BINS],sourceReviewBins=new int[LumaHistogram.BINS];
    private PhotoFiles photoFiles;
    private Object retainedImage;private long lutCache;private Bitmap lutReview;
    /** PROP_VERSION_PLATFORM rule for Scale/Crop outputs; unknown until read (= not allowed). */
    private volatile FilterStorePolicy filterStore=FilterStorePolicy.forPlatform(null);
    /** This shot's Sony filter output, if CapturePrescale produced one. */
    private volatile Object filterOutputImage;
    private final SonyCapturePrescale prescale = new SonyCapturePrescale(){
        public boolean releaseImage(Object image){return PreJpegProbeActivity.this.release(image);}
        public long now(){return SystemClock.elapsedRealtime();}
        public void event(String name,String detail){PreJpegProbeActivity.this.event(name,detail);}
    };
    private File originalFile,gradedFile;
    /** Legacy +原片: that store was handed off unconfirmed (CaptureStoreCompletion.handOff). */
    private boolean originalHandedOff,gradedHandedOff;
    private ReviewView review;private boolean awaitFirstFrame;
    private long displayedAt,nextReadyAt,rearmAt;private boolean finishingRearm,reviewing;
    private boolean reviewClearCheck;
    private Thread.UncaughtExceptionHandler previousExceptionHandler,exceptionHandler;
    private final Map<String,String> originalZoom=new LinkedHashMap<String,String>();
    private final java.util.Set<String> zoomCapabilities=new java.util.HashSet<String>();
    private static final String[] ZOOM_KEYS=CaptureSetup.DIGITAL_ZOOM;
    private long pressAt,rawAt,storeAt;private String timingOrigin="unset";
    private FileOutputStream journal;private boolean journalClosed;private long journalMs,journalAtPress;
    private boolean processingVisible,awaitProcessingFrame,lutGrading;private String processingText;
    private final CaptureProgress processingProgress=new CaptureProgress();
    private final Runnable processingTick=new Runnable(){public void run(){
        if(!active||destroyed||!processingVisible||lutGrading)return;
        if(productHud!=null){productHud.setVisibility(View.VISIBLE);productHud.mode="processing";productHud.detail=processingText;productHud.processingStage=processingProgress.stage();productHud.progress=elapsedText();
            productHud.footer=(paired()?I18n.t("正在保存原片与成片"):rawPaired()?I18n.t("正在保存成片与 RAW"):I18n.t("正在保存成片"))+I18n.t("，请保持相机开机");productHud.update();status.setVisibility(View.GONE);}
        else status.setText(processingText+"\n"+elapsedText());
        // Updating the hidden legacy TextView would request a new layout and
        // defeat the product HUD's partial redraw while the negative is still.
        ui.postDelayed(this,250);
    }};
    private String elapsedText(){long tenths=(SystemClock.elapsedRealtime()-pressAt)/100;return (tenths/10)+"."+(tenths%10)+I18n.t(" 秒");}
    /** Replaces processingTick during LUT grading (3-9 s on several bodies):
     * the seconds go on, so the page does not look frozen; the rest stays still. */
    private final Runnable gradingTick=new Runnable(){public void run(){
        if(!active||destroyed||!processingVisible||!lutGrading)return;
        if(productHud!=null)productHud.gradingProgress(elapsedText());
        else status.setText(processingText+"\n"+elapsedText());
        ui.postDelayed(this,DevelopTimeline.GRADING_TICK_MS);
    }};
    private final Runnable restoreGraphics=new Runnable(){public void run(){
        // Quick capture has no processing page, but the capture can mute the
        // graphics plane its status dot and readouts are drawn on just the same.
        if(!active||closed||destroyed||!(processingVisible||quickCaptureActive()&&gate.busy()))return;
        try{
            review.showGraphicsOutput();awaitProcessingFrame=processingVisible;status.invalidate();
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
        @Override protected boolean tracksVideoRect(){return productUi();}
        @Override protected void viewPatternChanged(int pattern){
            focusViewPattern=pattern;
            focusFeedback.viewPattern(pattern);
            if(focus!=null){focus.viewPattern(pattern);refreshFocusTarget();}
            if(focusMagnifier!=null){focusMagnifier.viewPattern(pattern);showFocusMagnifier();}
            showFocus();
        }
        @Override protected void videoRectChanged(int left,int top,int right,int bottom){
            if(productHud!=null)productHud.videoRect(left,top,right,bottom);
        }
        @Override protected void displayFailed(Exception e){failure("display_geometry",e);}
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);
            if(reviewClearCheck&&getWidth()>0&&getHeight()>0){
                reviewClearCheck=false;post(new Runnable(){public void run(){checkReviewClear();}});
            }
            if(awaitFirstFrame&&getDrawable()!=null){
                awaitFirstFrame=false;final long shownAt=SystemClock.elapsedRealtime();
                final long shot=gate.shot();displayedAt=shownAt;
                if(nextReadyAt>0&&gate.state()==PreJpegGate.State.READY)
                    savedStatus(I18n.f("成片 %s 秒 · 下张可拍 %s 秒",seconds(shownAt-pressAt),seconds(nextReadyAt-pressAt)));
                else
                    savedStatus(I18n.f("成片 %s 秒",seconds(shownAt-pressAt))+(continuous?I18n.t(" · 正在准备下一张"):paired()?I18n.t(" · 已保存原片 + LUT"):rawPaired()?I18n.t(" · 已保存 LUT 成片 + RAW"):I18n.t(" · 已保存 LUT 成片")));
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

    private void event(String name,String detail){event(name,detail,false);}
    private void event(String name,String detail,boolean beforePreviewStop){
        String line=SystemClock.elapsedRealtime()+" "+name+" "+detail+" shot="+gate.shot();
        android.util.Log.i("SonyPreJpeg",line);
        if(productUi()){
            SupportDiagnostics.event(name,detail+" shot="+gate.shot(),beforePreviewStop);
            return;
        }
        writeProbeJournal(line);
    }
    private synchronized void writeProbeJournal(String line){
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
        if(quickCaptureActive()){
            if(stage==CaptureProgress.Stage.CAPTURE)quickCaptureLive();
            if(productHud!=null)productHud.setQuickCaptureStatus(QuickCaptureMode.statusFor(true,stage,true,false));
            return;
        }
        if(!processingVisible){
            processingVisible=true;ui.removeCallbacks(hideReviewStatus);
            status.setLayoutParams(new FrameLayout.LayoutParams(-1,-1));
            status.setBackgroundColor(0xff181818);status.setGravity(Gravity.CENTER);status.setTextSize(UiText.size(24));
            status.setSingleLine(false);status.setMaxLines(3);status.setVisibility(View.VISIBLE);
        }
        ui.removeCallbacks(processingTick);processingTick.run();
    }});}
    private void endProcessing(){
        boolean wasVisible=processingVisible;
        lutGrading=false;ui.removeCallbacks(gradingTick);
        if(productHud!=null)productHud.endDeveloping();
        processingVisible=false;awaitProcessingFrame=false;ui.removeCallbacks(processingTick);ui.removeCallbacks(restoreGraphics);
        if(!wasVisible)return;
        status.setLayoutParams(new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        status.setBackgroundColor(0xb0000000);status.setGravity(Gravity.LEFT|Gravity.CENTER_VERTICAL);status.setTextSize(UiText.size(17));
    }
    private void message(final String value){ui.post(new Runnable(){public void run(){if(!destroyed){
        ui.removeCallbacks(hideReviewStatus);status.setVisibility(View.VISIBLE);status.setSingleLine(false);status.setMaxLines(3);status.setText(value);
        if(productHud!=null){status.setVisibility(View.GONE);
            if(gate.state()==PreJpegGate.State.READY&&!reviewing)productLive();
            else if(gate.busy()){productHud.mode="processing";productHud.detail=value.startsWith("接口等待")?I18n.t("保存时间较长，请继续等待"):value;productHud.progress="";productHud.update();}
        }
    }}});}
    private void savedStatus(String value){
        endProcessing();
        ui.removeCallbacks(hideReviewStatus);status.setSingleLine(true);status.setVisibility(View.VISIBLE);status.setText(value);
        if(productHud!=null){status.setVisibility(View.GONE);productHud.setVisibility(View.VISIBLE);productHud.mode="review";productHud.original=showingOriginal;
            productHud.detail="";
            productHud.footer=I18n.t("←→ / 拨轮翻图  ● 对照  ↑ 信息  半按继续");productHud.progress="";productHud.update();
        }else ui.postDelayed(hideReviewStatus,3500);
    }
    private static Throwable cause(Throwable e){while(e.getCause()!=null)e=e.getCause();return e;}
    private void failure(final String where,final Throwable e){
        // A missing/invalid receipt is not permission to release a source that
        // the encoder may still hold. Keep read-only confirmation alive.
        if(storeCompletion!=null&&storeCompletion.pending()){
            event("store_recovery_error",where+" "+cause(e));showStoreRecovery();
            // Raised once the store has ended, if the shot is still where it
            // stopped. Dropped until v0.12.4-beta.3, which left a shot "in
            // progress" that never ended: no next shot and no way out by MENU.
            final long shot=gate.shot();final PreJpegGate.State state=gate.state();
            if(queuedStores&&!where.startsWith("store_")&&state!=PreJpegGate.State.READY)ui.post(new Runnable(){public void run(){
                if(deferredFailure!=null&&deferredShot==shot)return;
                deferredFailure=where;deferredError=e;deferredShot=shot;deferredState=state;
                if(!storeCompletion.pending())storeSettled();
            }});
            return;
        }
        final CaptureStartupError friendly=CaptureStartupError.from(e);
        if(productUi())SupportDiagnostics.failure(where,e);
        android.util.Log.e("SonyPreJpeg","failure stage="+where,e);
        if(productUi()&&gate.shot()==0){
            startupFailure="阶段："+where+"\n"+cause(e).toString();

        }
        event("failed",where+" "+cause(e));gate.fail();message(I18n.f("测试停止：%s\n请保留当前页面，读取日志。",where));
        ui.post(new Runnable(){public void run(){
            // A Java key filter cannot block the firmware's direct shutter.
            if(!closed&&sequence!=null&&directShutter.running())try{
                sequenceType.getMethod("setReleaseLock",boolean.class).invoke(sequence,true);
            }catch(Exception lockError){event("failure_lock_error",cause(lockError).toString());}
            endProcessing();closeGallery();
            if(productHud!=null){status.setVisibility(View.GONE);productHud.setVisibility(View.VISIBLE);productHud.mode="error";productHud.detail=startupFailure!=null?friendly.title:I18n.t("拍摄未完成");
                String[] outcome=startupFailure!=null?null:shotOutcome();
                productHud.progress=startupFailure!=null?friendly.message():outcome[0];
                productHud.footer=startupFailure!=null?I18n.t("MENU 返回 → MENU 设置 → 导出诊断日志"):I18n.t("MENU 返回 LUT 库后重试");
                if(startupFailure!=null)setResult(Activity.RESULT_FIRST_USER,new android.content.Intent().putExtra("startup_failure",friendly.message()).putExtra("startup_title",friendly.title).putExtra("startup_diagnostic",true));
                // Without a result the library showed 拍摄会话意外结束 with P-mode/HDR advice,
                // which does not fit a shot that failed after develop (A6300 2026-11-29).
                else setResult(Activity.RESULT_FIRST_USER,new android.content.Intent().putExtra("shot_failure",outcome[1]));
                productHud.update();}
            if(active&&review!=null)try{review.showGraphicsOutput();}catch(Exception x){android.util.Log.e("SonyPreJpeg","error_graphics_restore_failed",x);}
        }});
    }
    /** What of a failed shot reached the card: {HUD line, library dialog text}. */
    private String[] shotOutcome(){
        if(failureRecordsStored>0)return failureRecordsGraded?new String[]{I18n.t("照片已存到卡上"),I18n.t("照片已存到卡上。")}
            :new String[]{I18n.t("这张已存为未调色的照片"),I18n.t("这张没能完成调色，已存为未调色的照片。")};
        if(gradedFile!=null||gradedHandedOff||queuedHandedOver==gate.shot())return new String[]{I18n.t("照片已存到卡上"),I18n.t("照片已存到卡上。")};
        if(originalFile!=null||originalHandedOff)return new String[]{I18n.t("原片已保存"),I18n.t("原片已保存，成片没有保存。")};
        return new String[]{I18n.t("请返回 LUT 库重新进入拍摄"),I18n.t("这张照片可能没有保存，请在回放中确认。")};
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
            message(I18n.t("显示组件检查 · 不打开拍摄接口"));return;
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
        if(!"legacy".equals(storeTest)&&!"unidentified".equals(storeTest)&&!"no_receipt".equals(storeTest))storeTest=null;
        if(saveRaw&&(!lutSession()||saveOriginal)){
            status=new TextView(this);status.setText(I18n.t("RAW 只能和成片一起保存，不能同时保存原片 JPEG。"));setContentView(status);return;
        }
        if(alternateOverlap&&(!continuous||!overlapOriginal)){
            status=new TextView(this);status.setText(I18n.t("交替测速需要开启连续保存重叠测试。"));setContentView(status);return;
        }
        if((overlapOriginal&&!lutSession())||(verifyPayloads&&lutSession()&&!paired())||(sourceReferenceEnabled&&(!paired()||!verifyPayloads||continuous))){
            status=new TextView(this);status.setText(I18n.t("原片对照仅用于单张诊断；保存重叠仅用于双文件 LUT 流程。"));setContentView(status);return;
        }
        if(continuous&&(!lutSession()||initOnly)){
            status=new TextView(this);status.setText(I18n.t("连续拍摄仅用于已验证的双文件 LUT 流程。"));setContentView(status);return;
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
            status=new TextView(this);status.setText(I18n.t("此保存组合尚未开放测试。\n正常拍摄请打开 LUT Camera。"));setContentView(status);return;
        }
        if(getIntent().getBooleanExtra("restore_smart_zoom",false)&&(!"preview".equals(phase)||!initOnly)){
            status=new TextView(this);status.setText(I18n.t("设置恢复仅允许在无拍摄的预览检查中执行。"));setContentView(status);return;
        }
        if((!"preview".equals(phase)&&!"handoff".equals(phase)&&!develops())||token==null||token.length()<8
                ||(!"defaults".equals(initStage)&&!"configured".equals(initStage))
                ||(!initOnly&&!"configured".equals(initStage))
                ||token.equals(getPreferences(0).getString("entered",null))
                ||!getPreferences(0).edit().putString("entered",token).commit()){
            status=new TextView(this);status.setText(I18n.t("单次测试已结束或缺少测试标识。\n正常拍照请打开 LUT Camera。"));setContentView(status);return;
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
        status=new StatusView();status.setTextSize(UiText.size(17));status.setMaxLines(3);status.setTextColor(Color.WHITE);
        status.setBackgroundColor(0xb0000000);status.setPadding(8,3,8,3);status.setText(I18n.t("检测相机拍摄接口…"));
        frame.addView(status,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        if(productUi()){productHud=new PhotoHud(this);frame.addView(productHud,new FrameLayout.LayoutParams(-1,-1));status.setVisibility(View.GONE);
            // 界面动效 comes with the Intent (LibraryActivity.launchCapture); this process reads no preference file for it.
            productHud.motion(uiMotion());productHud.steady=hudSteady;
            loadingStep(CaptureOpenSteps.PREPARE);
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
            savedStatus(I18n.t("已保存的 LUT 成片"));
            event("review_loaded","file="+file+" bitmap="+bitmap.getWidth()+"x"+bitmap.getHeight()+" camera_opened=false");
        }});
    }catch(Throwable e){failure("review_file",e);}
    }
    private String captureModel,captureFirmware;
    private void prepare(){captureWorkerTid=android.os.Process.myTid();try{
        if(closed||destroyed)return;
        if(productUi()){
            recoveryFence=CaptureRecoveryFence.local(getFilesDir());
            if(recoveryFence.blocked())throw new IOException(I18n.t("上一张照片仍在保存核验，请先返回 LUT 库"));
        }
        sd=Environment.getExternalStorageDirectory();run=productUi()?null:RunFiles.create(sd);event("prepare","phase="+phase+" save_original="+saveOriginal+" save_raw="+saveRaw+" grading_mode="+GradingMode.logValue(fastGrading())+" quick_capture="+QuickCaptureMode.logValue(quickCapture())+" init_only="+initOnly+" init_stage="+initStage+" run="+run+" pid="+android.os.Process.myPid()+" fresh_session="+getIntent().getBooleanExtra("fresh_session",false)+" continuous="+continuous+" verify_payloads="+verifyPayloads+" overlap_original="+overlapOriginal+" source_reference="+sourceReferenceEnabled+" probe_token="+getIntent().getStringExtra("probe_token"));
        if(!initOnly)photoFiles=new PhotoFiles(sd,"handoff".equals(phase)?PhotoFiles.Format.ARW:PhotoFiles.Format.JPEG,!develops());
        Class<?> props=Class.forName("com.sony.scalar.sysutil.ScalarProperties");Method get=props.getMethod("getString",String.class);
        String memory=(String)get.invoke(null,"device.memory"),pixels=(String)get.invoke(null,"mem.rawimage.size.in.mega.pixel");
        event("platform","memory="+memory+" pixels="+pixels);
        for(String field:new String[]{"PROP_MODEL_NAME","PROP_VERSION_PLATFORM"})try{
            String value=String.valueOf(get.invoke(null,props.getField(field).get(null)));
            if("PROP_MODEL_NAME".equals(field))captureModel=value;
            if("PROP_VERSION_PLATFORM".equals(field))filterStore=FilterStorePolicy.forPlatform(value);
            event("platform_property",field+"="+value);
        }catch(Exception unavailable){event("platform_property",field+" unavailable="+cause(unavailable));}
        event("filter_store_policy",filterStore.describe());
        try{captureFirmware=String.valueOf(props.getMethod("getFirmwareVersion").invoke(null));event("firmware",captureFirmware);}
        catch(Exception unavailable){event("firmware","unavailable="+cause(unavailable));}
        File map;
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
        cameraType=Class.forName("com.sony.scalar.hardware.CameraEx");sequenceType=Class.forName("com.sony.scalar.hardware.CameraSequence");
        rawType=Class.forName("com.sony.scalar.hardware.CameraSequence$RawData");imageType=Class.forName("com.sony.scalar.graphics.OptimizedImage");
        if(develops())checkPostCaptureApi();
        if(lutSession()&&!initOnly)event("device_memory_api",Native.devicePreflight());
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
                event("lut_source_verified","ms="+(SystemClock.elapsedRealtime()-loadStart));
                event("lut_load_begin","workers="+captureMap.workers()+" cache_mib="+captureMap.cacheMiB());
                lutCache=Native.prepareDeviceLutBudget(lut.getPath(),LutBinaryCache.binary(lut).getPath(),selectedLut.id,captureMap.workers(),captureMap.cacheMiB());
            }else lutCache=Native.prepareDeviceLut(lut.getPath(),4);
            event("lut_load",Native.deviceLutLoadInfo(lutCache)+" source_and_load_ms="+(SystemClock.elapsedRealtime()-loadStart));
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
        if(gate.state()==PreJpegGate.State.FAILED||finishOnRelease!=null){ui.removeCallbacks(retrySurface);return;} // failed, or MENU already leaving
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
        openSteps.start();
    }
    /** Opening runs in steps, each its own message, so the loading card can
     * show the one under way; the order of the camera calls is unchanged.
     * Keys and lifecycle events now arrive between steps (CaptureOpenSteps). */
    private final CaptureOpenSteps openSteps=new CaptureOpenSteps(new CaptureOpenSteps.Host(){
        public boolean stopped(){return closed||destroyed||!active||finishOnRelease!=null||gate.state()==PreJpegGate.State.FAILED;}
        public void run(int step)throws Exception{
            switch(step){
                case CaptureOpenSteps.CAMERA:openCamera();break;
                case CaptureOpenSteps.FORMAT:openCapture();break;
                // The camera's own picture review ("自动检视") stays as the user set
                // it. Switched off, the firmware returns to live view 0.1-0.2 s
                // after the shutter, before either record is stored; left on, only
                // after the graded store (ILCE-6300 2.01, 2026-11-16).
                // v0.10.1-beta.1 switched it off for the session.
                case CaptureOpenSteps.CONTROLS:if(productUi())openControls();break;
                default:startCamera();
            }
        }
        public void show(int step){loadingStep(step);}
        public void post(Runnable next){ui.post(next);}
        public void interrupted(int next){
            event("open_interrupted","next_step="+next+" closed="+closed+" active="+active+" leaving="+(finishOnRelease!=null)+" state="+gate.state());
            // MENU closes once its notice is drawn, a pause or lost surface
            // already has; anything else must not leave the camera open.
            if(finishOnRelease==null)close();
        }
        public void failed(Throwable e){failure("open",e);close();}
    });
    /** The loading card before the first live frame: the step under way. No
     * percentage: how long each step takes differs from body to body. */
    private void loadingStep(int step){
        if(productHud==null||!productHud.mode.equals("loading"))return;
        String text;
        switch(step){
            case CaptureOpenSteps.CAMERA:text=I18n.t("正在打开相机");break;
            case CaptureOpenSteps.FORMAT:text=I18n.t("正在设置照片尺寸与画质");break;
            case CaptureOpenSteps.CONTROLS:text=I18n.t("正在载入曝光、对焦与白平衡");break;
            case CaptureOpenSteps.PREVIEW:text=I18n.t("正在启动取景");break;
            case CaptureOpenSteps.SEQUENCE:text=I18n.t("即将就绪");break;
            default:text=I18n.t("正在准备拍摄");
        }
        productHud.loading(text,step,CaptureOpenSteps.SHOWN);
    }
    /** Read by one opening step for the next, as when they were one block: no extra camera read. */
    private Camera.Parameters openParameters;
    private void openCamera()throws Exception{
        // Start EE after listener registration so its readiness event is not
        // lost during open(). Retain the user's existing shooting settings.
        event("camera_api_lookup","CameraEx.OpenOptions");
        event("camera_open_begin","preview=false inherit_setting=default");
        cameraEx=CameraExposureDriver.openWithoutPreview(cameraType);
        camera=(Camera)cameraType.getMethod("getNormalCamera").invoke(cameraEx);Camera.Parameters p=camera.getParameters();Camera.Size size=p.getPictureSize();
        if(productUi())initialCaptureSettings=new CameraExposureDriver(camera).read();
        event("camera_parameters","drive="+p.get("drive-mode")+" storage="+p.get("storage-fmt")+" hdr="+p.get("hdr-mode")+" effect="+p.get("picture-effect")+" scene="+p.get("scene-mode")+" jpeg_quality="+p.get("jpeg-quality")+" size="+(size==null?"null":size.width+"x"+size.height)
            +" color_mode="+p.get("color-mode")+" contrast="+p.get("contrast")+" saturation="+p.get("saturation")+" sharpness="+p.get("sharpness")
            +" picture_effect="+p.get("picture-effect")+" dro_mode="+p.get("dro-mode")+" dro_level="+p.get("dro-level")+" pro_color_mode="+p.get("pro-color-mode"));
        event("camera_zoom",zoomValues(p));
        event("camera_capabilities","drive="+p.get("drive-mode-values")+" sizes="+p.get("picture-size-values")
            +" quality="+p.get("jpeg-quality-values")+" apsc="+apscParameters(p));
        openParameters=p;
    }
    private void openCapture()throws Exception{
        Camera.Parameters p=openParameters;Camera.Size size=p.getPictureSize();
        if(productUi()){
            PhotoFormat advertised=new PhotoFormat(initialCaptureSettings,null,filterStore);
            sensorMaximum=advertised.nativeMaximum;
            if(sensorMaximum==null||sensorMaximum.area()>captureMap.entry.pixels*1100000L)
                throw new IOException("picture-size: invalid sensor maximum "+sensorMaximum);
            event("capture_settings_begin","single/jpeg sensor_max="+sensorMaximum);
            openCaptureSetup(true);
            captureGeometry=captureSetup.target();
            p=camera.getParameters();size=p.getPictureSize();
        }
        if(!"single".equals(p.get("drive-mode"))||!"jpeg".equals(p.get("storage-fmt")))throw new IOException("probe requires existing single/JPEG settings");
        if(size==null)throw new IOException("picture-size unavailable");
        captureGeometry.verify(size.width,size.height);
        advertisedSizes=p.get("picture-size-values");developedGeometry=captureGeometry;
        if(photoFiles!=null)photoFiles.expect(captureGeometry);
        if(lutSession()&&!initOnly){
            if(quickCaptureActive()){
                event("review_buffers_skipped","reason=quick_capture geometry="+captureGeometry);
            }else{
                prepareReviewBuffers(captureGeometry);
                event("review_buffers_ready","geometry="+captureGeometry+" review="+captureGeometry.reviewWidth()+"x"+captureGeometry.reviewHeight());
            }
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
                if(!"false".equals(value)){originalZoom.put(key,value);if(!productUi())p.set(key,"false");}}
            if(!originalZoom.isEmpty()){
                event("zoom_disable_begin",originalZoom.toString());
                if(productUi()){
                    originalZoom.clear();
                    captureSetup.disableDigitalZoom(CameraExposureDriver.snapshot(p));
                }else camera.setParameters(p);
                event("zoom_disable_done",zoomValues(camera.getParameters()));
            }
        }
        // Multi Frame NR makes the main firmware capture a multi-frame
        // burst, and the RAW callback sequence is then refused (see
        // CaptureSetup.MULTI_FRAME_NR). Off for the session, back on exit.
        if(productUi()&&captureSetup!=null){
            Map<String,String> now=captureParameters.read();
            if("true".equals(now.get(CaptureSetup.MULTI_FRAME_NR))){
                event("multi_frame_nr_disable_begin",singleExposureState(now));
                try{captureSetup.disableMultiFrameNr(now);event("multi_frame_nr_disable_done",singleExposureState(captureParameters.read()));}
                catch(Exception refused){event("multi_frame_nr_disable_error",cause(refused).toString());}
            }
        }
        if(managedJpegQuality()){
            if(captureSetup==null)openCaptureSetup(false);
            captureQuality=captureSetup.configureQuality(!productUi());
            event("quality_capabilities","values="+captureQuality.advertised);
            event("quality_configured",captureQuality.detail());
        }
        openParameters=p;
    }
    private void startCamera()throws Exception{
        Camera.Parameters p=openParameters;openParameters=null;
        registerCameraListeners();
        if(productUi()){
            autoReviewEnd=new AutoReviewEnd(cameraEx);
            event("auto_review_end",autoReviewEnd.available()?"available=true":"available=false reason="+autoReviewEnd.reason());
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
            focusFeedback.clear();focusFeedback.viewPattern(focusViewPattern);
            focusNotifications=new FocusNotifications(ui,focusFeedback,new FocusNotifications.Observer(){
                public void changed(){showFocus();}
                public void areasChanged(FocusCameraInfo.Areas areas){
                    if(focus!=null){focus.areasChanged(areas);refreshFocusTarget();}
                    if(areas!=null&&(focus==null||areas.mode!=null&&areas.mode.equals(focus.area())))
                        focusFeedback.areas(areas.mode,areas.enabled);
                }
            },focusJournal);
            focusNotifications.open(cameraEx);
            focusMagnifier=new CameraFocusMagnifier(ui,new CameraFocusMagnifier.Host(){
                public boolean allowed(){
                    return !closed&&!destroyed&&controlsAdjustable()&&gallery==null&&!reviewing
                        &&(controls==null||!controls.panelOpen());
                }
                public boolean live(){return active&&!closed&&gate.state()==PreJpegGate.State.READY&&!liveView.waiting();}
                // As Sony's own app: MF at any time, DMF only while half-pressed,
                // never by itself on an adapter's separate phase sensor.
                public boolean ringAllowed(){
                    if(focus==null||focus.phaseSensor())return false;
                    return focus.isManual()||focus.isDmf()&&(halfPressHeld||Boolean.TRUE.equals(CameraInputs.halfPressed()));
                }
                public boolean dmf(){return focus!=null&&focus.isDmf();}
                public void changed(){showFocusMagnifier();}
            },focusJournal);
            focusMagnifier.open(cameraEx,current,focusViewPattern,productHud.captureAspect,
                !CameraInputs.flag(CameraInputs.MF_OPERATION),!CameraInputs.flag(CameraInputs.PREVIEW_MAGNIFICATION));
            focusModeWatch=new FocusModeWatch(ui,new FocusModeWatch.Observer(){
                public void reported(String focusMode,String afMode){
                    if(closed||focus==null||!focus.modeDiffers(focusMode,afMode))return;
                    focusModeReported=true;focusModeMoved();
                }
            });
            String unwatched=focusModeWatch.open(cameraEx);
            if(unwatched!=null)event("focus_mode_watch","unavailable="+unwatched);
            liveHistogram=new CameraHistogram(ui,productHud.liveHistogram,histogramHost);
            // A capability key: the parameters read at open are current for it.
            liveHistogram.open(cameraEx,p.get("preview-analize-supported"));
        }
        event("preview_request_begin","");camera.setPreviewDisplay(holder);camera.startPreview();event("preview_request_done","");
        ui.postDelayed(new Runnable(){public void run(){if(!closed&&gate.state()==PreJpegGate.State.NEW){
            failure("preview_start_timeout",new IOException("no native preview notification; RAW registration skipped"));close();
        }}},5000);
    }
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
        PhotoFormat.Choice preference=product?new PhotoFormat.Choice(getIntent().getStringExtra(PhotoFormat.ASPECT),
            getIntent().getStringExtra(PhotoFormat.SIZE),getIntent().getStringExtra(PhotoFormat.QUALITY)):null;
        captureParameters=new CameraExposureDriver(camera);
        captureSetup=new CaptureSetup(captureParameters,product?sensorMaximum:captureGeometry,journal,preference,filterStore);
        captureSetup.open(product,pending);
        if(captureSetup.recoveryIssue()!=null)event("capture_settings_recovery_deferred",captureSetup.recoveryIssue());
    }

    private void observeCaptureQuality(String stage,Map<String,String> parameters)throws Exception{
        if(captureQuality==null)return;
        captureQuality=captureSetup.observeQuality(parameters);
        if(productUi())updateFormatReadback(parameters,captureSetup.target());
        event(stage,captureQuality.detail());
    }

    private void updateFormatReadback(Map<String,String> parameters,CaptureGeometry target){
        captureGeometry=target;
        captureApsc=parameters.get(PhotoFormat.APS_C);
        advertisedSizes=parameters.get("picture-size-values");
        CaptureGeometry logical=PhotoFormat.readbackDimensions(parameters);
        logicalOutputSize=logical!=null&&logical.withinSensor(sensorMaximum,advertisedSizes)?logical:null;
        if(logicalOutputSize!=null&&!logicalOutputSize.listed(advertisedSizes))
            advertisedSizes=advertisedSizes==null?logicalOutputSize.toString():advertisedSizes+","+logicalOutputSize;
        formatReadback=PhotoFormat.describe(parameters);
        formatMatches=captureSetup.formatMatch(parameters)+" logical_picture_size="+logicalOutputSize;
        CaptureGeometry framing=logicalOutputSize==null?target:logicalOutputSize;
        formatTag=captureSetup.formatTag(parameters,framing);
        if(productHud!=null)productHud.captureAspect=framing.aspect();
        if(focusMagnifier!=null)focusMagnifier.aspect(framing.aspect());
    }

    private void prepareReviewBuffers(CaptureGeometry geometry){
        if(quickCaptureActive())return;
        if(geometry.same(reviewGeometry))return;
        if(reviewGeometry!=null&&geometry.reviewWidth()==reviewGeometry.reviewWidth()
                &&geometry.reviewHeight()==reviewGeometry.reviewHeight())return;
        Bitmap graded=Bitmap.createBitmap(geometry.reviewWidth(),geometry.reviewHeight(),Bitmap.Config.ARGB_8888);
        Bitmap original=null;
        try{
            if(sourceReferenceEnabled||productUi())
                original=Bitmap.createBitmap(geometry.reviewWidth(),geometry.reviewHeight(),Bitmap.Config.ARGB_8888);
        }catch(OutOfMemoryError error){graded.recycle();throw error;}
        final Bitmap oldGraded=lutReview,oldSource=sourceReference;
        lutReview=graded;sourceReference=original;reviewGeometry=geometry;
        if(oldGraded!=null||oldSource!=null)ui.post(new Runnable(){public void run(){
            DevelopingPreview.recycle(oldGraded);DevelopingPreview.recycle(oldSource);
        }});
    }

    private String captureQualityDisplay(){
        if(captureQuality==null)return I18n.t("JPEG 跟随相机");
        return formatTag.isEmpty()?captureQuality.display():formatTag+" · JPEG "+CaptureJpegQuality.label(captureQuality.actual);
    }
    private void onPreviewStarted(){
        event("preview_started","state="+gate.state());
        liveView.notice();ui.post(liveViewCheck);
        if(productUi())ui.post(new Runnable(){public void run(){if(!closed)loadingStep(CaptureOpenSteps.SEQUENCE);}});
        if(productUi()&&review!=null)ui.post(new Runnable(){public void run(){
            if(!closed)review.refreshVideoRect();
        }});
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
            configureSequence();
        }});
    }
    private void initComplete(String scope){
        event("init_done","scope="+scope+" shutter_enabled=false");message(I18n.t("初始化验证完成\n未触发拍摄，正在退出测试。"));
        ui.postDelayed(new Runnable(){public void run(){close();finish();}},1500);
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
            Object rawListener=listener(callback.getName(),new InvocationHandler(){public Object invoke(Object proxy,Method method,Object[] args){
                if(method.getDeclaringClass()==Object.class)return objectMethod(proxy,method,args);
                if(method.getName().equals("onShutterSequence"))receiveRaw(args[0]);return null;
            }});
            // Match ImagingAdapterImpl.prepare(): first default registration and
            // unlock. The device wrapper disables the old mode before the second
            // callback registration. Keep both calls visible in the SD journal.
            Object defaults=optionsType.newInstance();
            optionsType.getMethod("setOption",String.class,boolean.class).invoke(defaults,"AUTO_RELEASE_LOCK_ENABLED",true);
            if(productUi())event("sequence_preconditions",singleExposureState(captureParameters!=null?captureParameters.read():CameraExposureDriver.snapshot(camera.getParameters())));
            event("default_register_begin","no memory map; automatic release lock; shutter disabled");
            registerDefaults(callback,optionsType,rawListener,defaults);
            gate.defaultRegistered();event("default_register_done","");
            event("default_unlock_begin","");sequenceType.getMethod("setReleaseLock",boolean.class).invoke(sequence,false);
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
            boolean checkSize=managedJpegQuality();
            boolean showSettings=productUi();
            if(captureQuality!=null||checkSize||showSettings){
                Camera.Parameters registered=camera.getParameters();
                Map<String,String> snapshot=captureQuality!=null||showSettings?CameraExposureDriver.snapshot(registered):null;
                observeCaptureQuality("quality_after_register",snapshot);
                if(checkSize){
                    Camera.Size registeredSize=registered.getPictureSize();
                    if(registeredSize==null)throw new IOException("picture-size unavailable after registration");
                    captureGeometry.verify(registeredSize.width,registeredSize.height);
                }
                if(showSettings){
                    cacheShotParameters(snapshot);
                    event("capture_settings_ready","single/jpeg/"+captureGeometry+" requested {"
                        +captureSetup.requestedFormat()+"} readback {"+formatReadback+"} "+formatMatches);
                    settingsNotice=CaptureSettingsNotice.between(initialCaptureSettings,snapshot,captureQuality);
                }
            }
            if(showSettings){
                initialCaptureSettings=null;
                // 拍摄底色: what the standard look changed for this session.
                String baseNotice=captureBase==null?"":captureBase.notice();
                if(baseNotice.length()>0)settingsNotice=settingsNotice.length()>0?settingsNotice+" · "+baseNotice:I18n.f("已自动调整：%s",baseNotice);
                // The footer ("restored on exit") only when something was adjusted.
                settingsNoticeFooter=settingsNotice.length()>0?I18n.t(PhotoHud.SETTINGS_NOTICE_FOOTER):"";
                String followHint=captureBase==null?"":captureBase.followHint();
                if(followHint.length()>0)settingsNotice+=(settingsNotice.length()>0?" · ":"")+followHint;
                if(pictureProfileHintDue())settingsNotice+=(settingsNotice.length()>0?" · ":"")+I18n.t(CaptureBaseLook.PICTURE_PROFILE_HINT);
            }
            event("configured_unlock_begin","");sequenceType.getMethod("setReleaseLock",boolean.class).invoke(sequence,false);event("configured_unlock_done","");
            if(initOnly){gate.registered(true);initComplete("raw_registration");return;}
            if(develops())prepareFilter();
            gate.registered(false);startDirectShutter();
            sequenceType.getMethod("setReleaseLock",boolean.class).invoke(sequence,false);
            event("ready","phase="+phase+" continuous="+continuous+" direct_shutter="+directShutter.running());
            if(lutSession()){
                String files=paired()?I18n.t("原片与成片分别保存"):rawPaired()?I18n.t("保存成片与 RAW"):I18n.t("保存 LUT 成片");
                message(I18n.t("按快门拍照")+" · "+files+" · "+captureGeometry+" · "+captureQualityDisplay());
            }else message(("handoff".equals(phase)?I18n.t("接口验证 1：RAW 交还相机保存"):
                (managedJpegQuality()?I18n.t("单张 EXTRA FINE 保存验证"):I18n.t("接口验证 2：索尼显影后直接保存")))
                +I18n.t("\n请正常半按对焦、全按拍一张。\n本次不添加 LUT。"));
            maybeOpenGallery();
        }catch(Throwable e){failure("configure_sequence",e);close();}
    }
    /** The first, default registration of Sony's RAW callback sequence. Sony
     * refuses it (RuntimeException "setShutterSequenceCallbackMode failed")
     * when the body is set to capture more than one exposure per release:
     * av-cam's SetSpecialSequence requires the capture manager in single
     * capture. The refusal leaves the camera as it was (the client restores
     * its own state), so the remedy runs in process: log what decides the
     * capture mode, switch off a Multi Frame NR still on (journaled, back on
     * exit), and register once more. A second refusal names the settings. */
    private void registerDefaults(Class<?> callback,Class<?> optionsType,Object rawListener,Object defaults)throws Exception{
        Method register=sequenceType.getMethod("setShutterSequenceCallback",callback,optionsType);
        try{register.invoke(sequence,rawListener,defaults);return;}
        catch(java.lang.reflect.InvocationTargetException refused){
            Throwable first=refused.getCause()==null?refused:refused.getCause();
            if(!(first instanceof RuntimeException))throw refused;
            Map<String,String> now=captureParameters!=null?captureParameters.read():CameraExposureDriver.snapshot(camera.getParameters());
            event("sequence_refused",first+" "+singleExposureState(now));
            String remedy="none";
            if(productUi()&&captureSetup!=null&&"true".equals(now.get(CaptureSetup.MULTI_FRAME_NR))){
                try{if(captureSetup.disableMultiFrameNr(now))remedy="multi_frame_nr_off";}
                catch(Exception error){event("multi_frame_nr_disable_error",cause(error).toString());}
            }
            event("default_register_retry","remedy="+remedy);
            try{register.invoke(sequence,rawListener,defaults);event("default_register_recovered","remedy="+remedy);}
            catch(java.lang.reflect.InvocationTargetException again){
                Map<String,String> after=captureParameters!=null?captureParameters.read():CameraExposureDriver.snapshot(camera.getParameters());
                throw new IOException("RAW sequence refused: single exposure capture required; "+singleExposureState(after),
                    again.getCause()==null?again:again.getCause());
            }
        }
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
                    // CameraEx.ShutterListener: OK=0, CANCELED=1, ERROR=2.
                    if(status==0){arm("shutter_callback");shutterNoticed=true;ui.removeCallbacks(unfiredPress);}
                    else if(status==1)cancelShutter(I18n.t("拍摄已取消 · 可重新半按对焦后拍摄"));
                    else failure("shutter",new IOException("status "+status));
                }else onPreviewStarted();return null;
            }});
            cameraType.getMethod("set"+kind,Class.forName(name)).invoke(cameraEx,value);
        }
        storeEvents=new CaptureStoreEvents(owner,new CaptureStoreEvents.Sink(){
            public void named(final int receiptId,final String directory,final String file){
                if(closed||cameraEx!=owner)return;
                if(failureRecords){event("failure_record_receipt","receipt_id="+receiptId+" file="+file);return;}
                if(storeTest!=null){event("named_receipt_ignored","store_test="+storeTest+" file="+file);return;}
                final QueuedShot queuedFile=queuedStores?queued:null;
                final long shot=queuedFile==null?gate.shot():queuedFile.shot,at=SystemClock.elapsedRealtime();
                final long pressed=queuedFile==null?pressAt:queuedFile.pressedAt;
                final long token=storeCompletion==null?0:storeCompletion.token();
                storeObserver.post(new Runnable(){public void run(){
                    if(closed||(!queuedStores&&shot!=gate.shot())){event("stale_store_ignored","event_shot="+shot+" file="+file);return;}
                    event("stored_notification","receipt_id="+receiptId+" dir="+directory+" file="+file+" token="+token+" state="+gate.state()
                        +" shot_of_file="+shot+" from_press_ms="+(at-pressed));
                    try{if(photoFiles.knownStore(directory,file)){event("duplicate_store_ignored","file="+file);return;}}
                    catch(IOException e){failure("store_path",e);return;}
                    if(storeCompletion!=null&&storeCompletion.owedReceipt()){lateReceipt(directory,file);return;}
                    if(storeCompletion!=null){
                        try{storeCompletion.notified(token,directory,file);pollStore(token,shot);}
                        catch(Exception error){event("store_receipt_rejected",cause(error).toString());showStoreRecovery();}
                    }else work.post(new Runnable(){public void run(){verifyStored(directory,file,at);}});
                }});
            }
            public void failed(Throwable error){if(!closed&&cameraEx==owner&&!failureRecords)failure("store_notification",error);}
        });
        final boolean namedReceipt=storeEvents.hasNamedReceipt()&&(storeTest==null||"no_receipt".equals(storeTest));
        if(!initOnly&&develops()){
            storeIndex=new CaptureStoreIndex(this,sd);
            CaptureStoreCompletion.Registration registration=storeIndex;
            if("unidentified".equals(storeTest)||"no_receipt".equals(storeTest))registration=new CaptureStoreCompletion.Registration(){
                public void begin()throws Exception{storeIndex.begin();}
                public PhotoIndex.Entry saved(){return null;}
                public void accepted(File file)throws Exception{storeIndex.accepted(file);}
            };
            storeCompletion=new CaptureStoreCompletion(photoFiles,registration,namedReceipt);
            event("store_validation","jpeg_header_and_tail");
        }
        queuedStores=productUi()&&develops()&&lutSession()&&!paired()&&storeCompletion!=null;
        event("store_queue","enabled="+queuedStores+(storeCompletion!=null?" hand_off_ms="+(namedReceipt?CaptureStoreCompletion.NAMED_HANDOFF_MS:CaptureStoreCompletion.HANDOFF_MS)+" limit_ms="+CaptureStoreCompletion.HANDOFF_LIMIT_MS:""));
        event("store_protocol",(namedReceipt?"named_store_complete_with_index_recovery":"index_and_complete_file; overlap_original=false")+(storeTest==null?"":" store_test="+storeTest+" receipt_available="+storeEvents.hasNamedReceipt()));
    }
    private void storeToCamera(Class<?> type,Object image,boolean releaseSource,CaptureGeometry inputGeometry)throws Exception{
        final long shot=gate.shot();
        final long token;
        final Method store;
        try{
            // Last line of the platform rule: before PF 2.10 a Sony filter
            // output never reaches storeImage (CapturePrescale never makes one).
            filterStore.checkStore(image!=null&&image==filterOutputImage);
            store=sequenceType.getMethod("storeImage",type,boolean.class);
            if(recoveryFence!=null)recoveryFence.acquire();
            // Snapshot only at submission. The next shot can develop while
            // this store is pending, but cannot replace its expected sizes.
            if(productUi()&&photoFiles!=null)photoFiles.expect(inputGeometry,captureGeometry,logicalOutputSize);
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
        try{store.invoke(sequence,image,releaseSource);}
        finally{
            storeCallStage="store_returned";storeRpcActive=false;
            if(storeCompletion!=null){
                storeCompletion.rpcReturned(token,SystemClock.elapsedRealtime());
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
                    if(lutSession())verifyPairStore(file,confirmedAt,receipt.geometry);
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
                event("store_confirmed_invalid","file="+error.file+" sof="+error.geometry+" bytes="+error.file.length());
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
            .append(" stage=").append(storeCallStage)
            .append(" wait=").append(storeRpcActive?"native_store_not_returned":"store_returned_awaiting_verification").append(" shot=").append(gate.shot()).append(" state=").append(gate.state()).append(" rpc_active=").append(storeRpcActive)
            .append(" disk_confirmed=").append(storeCompletion!=null&&storeCompletion.confirmed())
            .append(' ').append(storeCompletion==null?"confirmation=none":storeCompletion.diagnostics())
            .append(' ').append(storeIndex==null?"index_worker=none":storeIndex.diagnostics())
            .append(" observer_last_ms=").append(storeObserverAt).append(" detached=").append(recoveryDetached).append('\n');
        try{detail.append(Native.deviceLutStage()).append(' ');}catch(Throwable ignored){/* diagnostics only */}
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
            if(productHud!=null){productHud.mode="error";
                // A store call that has not returned is the camera's own save
                // still running; after it returns the app is only verifying.
                productHud.detail=stopAfterStore?I18n.t("正在结束此次拍摄"):storeRpcActive?I18n.t("相机仍在保存照片"):I18n.t("正在核验照片保存");
                String stage=storeCompletion.stage();
                productHud.progress=storeRpcActive?I18n.t("正在等待相机完成保存。")
                    :stage.equals("index_error")?I18n.t("照片索引查询失败，正在重试。")
                    :stage.equals("file_error")?I18n.t("照片读取失败，正在重试。")
                    :stage.equals("await_notification")?I18n.t("正在等待相机保存完成通知。")
                    :stage.equals("await_index")||stage.equals("index_query")?I18n.t("正在等待相机照片索引更新。")
                    :I18n.t("正在检查已保存照片的完整性。");
                productHud.footer=storeCompletion.overdue(storeCompletion.token(),SystemClock.elapsedRealtime())?I18n.t("MENU 返回 LUT 库，后台继续核验"):I18n.t("MENU 完成本次保存后返回");productHud.update();}
        }});
    }
    private void cancelShutter(String hint){
        ui.removeCallbacks(unfiredPress);
        if(gate.state()!=PreJpegGate.State.ARMED){
            event("shutter_cancel_ignored","state="+gate.state());return;
        }
        try{
            // Match Sony ImagingAdapterImpl.enableNextCapture: release the
            // automatic shutter lock after cancellation, retaining the filter.
            sequenceType.getMethod("setReleaseLock",boolean.class).invoke(sequence,false);
            if(!gate.cancelShutter())return;
            liveView.canceled();
            // With the previous shot's review still on, checkLiveView below does it later.
            if(focusMagnifier!=null&&!liveView.waiting())focusMagnifier.onLiveView();
            endProcessing();reviewing=false;clearOriginalReview();
            review.setImageBitmap(null);review.setVisibility(View.INVISIBLE);
            if(active)review.showGraphicsOutput();
            if(productHud!=null){status.setVisibility(View.GONE);productLive();
                productHud.detail=hint;productHud.showLiveHint(productHud.detail);productHud.update();}
            else{status.setText(I18n.t("拍摄已取消 · 可重新拍摄"));status.setVisibility(View.VISIBLE);}
            event("shutter_canceled","ready=true filter_preserved=true");
            checkLiveView(false); // the refused press keeps its own hint
            maybeOpenGallery();
        }catch(Throwable e){failure("cancel_recovery",e);}
    }
    private void arm(String origin){
        if(gate.arm()){
        if(focusMagnifier!=null)focusMagnifier.onCaptureArmed();
        liveView.armed();ui.removeCallbacks(liveViewCheck);liveViewHint=false;
        shutterNoticed=false;
        final long shot=gate.shot();processingProgress.begin(shot);pressAt=SystemClock.elapsedRealtime();timingOrigin=origin;journalAtPress=journalWriteMs();
        reviewHistogramLogged=false;shotFormatVerified=false;
        originalFile=null;gradedFile=null;originalHandedOff=false;gradedHandedOff=false;displayedAt=0;nextReadyAt=0;awaitFirstFrame=false;lutApplied=false;
        // Bodies with the completed-store callback grade while the original is
        // being written: pixel-checked on ILCE-6300 2.01, and the A7R II port of
        // this engine has run the same way for all its users (ILCE-7RM2 4.01).
        overlapThisShot=paired()&&overlapOriginal&&storeEvents!=null&&storeEvents.hasNamedReceipt()&&storeTest==null
                &&(!alternateOverlap||shot%2==0);
        event("armed","origin="+origin+" lut_cache_reused="+(shot>1)+" overlap_original="+overlapThisShot+" quick_capture="+QuickCaptureMode.logValue(quickCaptureActive()));
        ui.post(new Runnable(){public void run(){if(shot==gate.shot()){clearOriginalReview();reviewing=false;review.setVisibility(View.INVISIBLE);review.setImageBitmap(null);}}});
        developEnabledThisShot=!quickCaptureActive()&&productUi()&&uiMotion()&&getIntent().getBooleanExtra("develop_animation",true)
                &&(!getIntent().getBooleanExtra("develop_animation_alternate",false)||shot%2==1);
        if(productHud!=null){
            productHud.hideLiveHint();productHud.liveHistogram.clear();
            if(quickCaptureActive())productHud.setQuickCaptureStatus(QuickCaptureMode.STATUS_GRADING);
            else productHud.beginDeveloping(shot,developEnabledThisShot);
        }
        event("develop_animation_mode","enabled="+developEnabledThisShot);
        processing(CaptureProgress.Stage.CAPTURE,I18n.t("正在拍摄"));
        ui.postDelayed(new Runnable(){public void run(){if(gate.busyShot(shot)){
            if(stopAfterStore)return;
            if(storeCompletion!=null&&storeCompletion.pending()){showStoreRecovery();return;}
            endProcessing();
            if(active&&review!=null)try{review.showGraphicsOutput();}catch(Exception e){android.util.Log.e("SonyPreJpeg","timeout_graphics_restore_failed",e);}
            event("timeout","state="+gate.state());message("接口等待超过 25 秒\n请保留当前页面，读取日志。"); // matched by startsWith("接口等待"); the HUD shows 保存时间较长
        }}},25000);
    }}
    private void receiveRaw(final Object raw){
        try{
            shotBase=null;
            // RAW delivery is itself evidence of a physical exposure. Some
            // bodies can omit/reorder the earlier key/shutter notification.
            if(gate.state()==PreJpegGate.State.READY)arm("raw_callback_without_shutter_notice");
            gate.raw();rawAt=SystemClock.elapsedRealtime();event("raw_received","from_press_ms="+(rawAt-pressAt));workerActive=true;
            CaptureGeometry targetThisShot=null,nativeTierThisShot=null;
            if(productUi()){
                CaptureShotParameters cached=cachedShotParameters;
                if(cached!=null&&cached.valid){
                    shotBase=cached.shotBase;
                    shotFormatVerified=true;
                    targetThisShot=cached.target;
                    if(cached.target.same(logicalOutputSize))nativeTierThisShot=cached.nativeTier;
                    // The snapshot's shutter speed is the one at its reading; the
                    // camera moves it between shots, so log the metered values too.
                    event("develop_settings","source=cached "+cached.developSettings
                        +(productHud==null?"":" metered {"+productHud.readout.state()+"}"));
                    event("photo_format","source=cached requested {"+captureSetup.requestedFormat()+"} readback {"+formatReadback+"} "+formatMatches);
                }else{
                    try{
                        Map<String,String> parameters=new CameraExposureDriver(camera).read();
                        CaptureShotParameters fresh=CaptureShotParameters.from(parameters,sensorMaximum);
                        shotBase=fresh.shotBase;
                        if(fresh.valid){
                            if(captureQuality!=null)observeCaptureQuality("quality_at_raw",parameters);
                            else updateFormatReadback(parameters,fresh.target);
                            shotFormatVerified=true;
                            targetThisShot=fresh.target;
                            if(fresh.target.same(logicalOutputSize))nativeTierThisShot=fresh.nativeTier;
                            cachedShotParameters=fresh;
                            event("develop_settings",fresh.developSettings);
                        }else event("photo_format_readback_unavailable","out_of_bounds="+fresh.outOfBounds);
                    }catch(Exception error){event("photo_format_readback_unavailable",error.toString());}
                    event("photo_format","source=live requested {"+captureSetup.requestedFormat()+"} readback {"+formatReadback+"} "+formatMatches);
                }
            }
            processing(develops()?CaptureProgress.Stage.DEVELOP:CaptureProgress.Stage.SAVE,develops()?I18n.t("正在显影"):I18n.t("正在保存原片"));
            // RAW delivery confirms exposure is complete. Follow Sony's
            // progress-layout protocol: draw first, restore graphics 300ms later.
            ui.post(new Runnable(){public void run(){ui.removeCallbacks(restoreGraphics);ui.postDelayed(restoreGraphics,300);}});
            final CaptureGeometry target=targetThisShot,nativeTier=nativeTierThisShot;
            work.post(new Runnable(){public void run(){process(raw,target,nativeTier);}});
        }catch(Throwable e){
            // A rejected callback still transfers RAW ownership to us. Release
            // it so camera teardown cannot wait forever for an orphaned buffer.
            release(raw);event("unexpected_raw",cause(e).toString());
            if(gate.state()!=PreJpegGate.State.FAILED)failure("raw_state",e);
        }
    }
    private void cacheShotParameters(Map<String,String> snapshot){
        try{
            CaptureShotParameters prepared=CaptureShotParameters.from(snapshot,sensorMaximum);
            if(prepared.valid){
                if(captureQuality==null)updateFormatReadback(snapshot,prepared.target);
                cachedShotParameters=prepared;
                event("develop_settings","source=cached "+prepared.developSettings);
            }else{
                cachedShotParameters=null;
                event("photo_format_readback_unavailable","stage=register out_of_bounds="+prepared.outOfBounds);
            }
        }catch(Exception error){
            cachedShotParameters=null;
            event("photo_format_readback_unavailable","stage=register "+error);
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
            if(image==filterOutputImage&&!filterStore.allowed){
                event("failure_records_skipped","where="+where+" filter_output=true "+filterStore.describe());return false;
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
    private void process(Object raw,CaptureGeometry prescaleTarget,CaptureGeometry nativeTier){
        Object image=null, originalImage=null;
        boolean rawTransferred=false,imageTransferred=false,filterOutput=false;
        storesIssued=0;filterOutputImage=null;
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
                Method execute=f.getClass().getMethod("execute"),getOutput=f.getClass().getMethod("getOutput");
                long executeAt=SystemClock.elapsedRealtime();
                if(!((Boolean)execute.invoke(f)).booleanValue())throw new IOException("develop returned false");
                long outputAt=SystemClock.elapsedRealtime();
                image=getOutput.invoke(f);if(image==null)throw new IOException("develop returned no image");
                long doneAt=SystemClock.elapsedRealtime();
                event("develop_done","ms="+(doneAt-begin)+" setup_ms="+(executeAt-begin)
                    +" execute_ms="+(outputAt-executeAt)+" output_ms="+(doneAt-outputAt)
                    +" raw_valid="+rawType.getMethod("isValid").invoke(raw));
                f.getClass().getMethod("release").invoke(f);filter=null;
                int w=((Integer)imageType.getMethod("getWidth").invoke(image)).intValue(),h=((Integer)imageType.getMethod("getHeight").invoke(image)).intValue();
                int format=((Integer)imageType.getMethod("getImageFormat").invoke(image)).intValue();
                event("image","width="+w+" height="+h+" format="+format+" "+Native.deviceInfo(image));
                if(failAfterDevelop)throw new IOException("store_test=fail_after_develop: forced failure after develop");
                if(format!=0)throw new IOException("unexpected developed image format");
                Native.deviceValidateUyvy(image,w,h);
                lutDescriptor=null;
                if(productUi()){
                    String described=Native.deviceDescriptor(image,w,h);
                    lutDescriptor=CapturePrescale.descriptor(described);
                    event("image_descriptor","role=developed "+described);
                }
                CaptureGeometry developed=productUi()
                    ?captureGeometry.developed(w,h,sensorMaximum,advertisedSizes,captureApsc)
                    :captureGeometry.developed(w,h,advertisedSizes);
                developedGeometry=developed;
                event("developed_geometry","requested="+captureGeometry+" developed="+developed
                    +" matches_readback="+developed.same(captureGeometry));
                reviewCrop=null;
                if(productUi()&&lutSession()){
                    // RAW saving is coupled to the developer's record. With or
                    // without "+原片" the shot continues on one Sony slot: the
                    // original is stored from this same buffer (release=false)
                    // and then graded in place, as for the L tier.
                    CapturePrescale.Result prepared=CapturePrescale.apply(prescale,image,developed,prescaleTarget,nativeTier,rawPaired(),filterStore);
                    if(prepared.image!=image){lutDescriptor=prepared.descriptor;filterOutput=true;filterOutputImage=prepared.image;}
                    image=prepared.image;
                    developedGeometry=prepared.size;
                    String targetAspect=PhotoFormat.aspectOf(prescaleTarget);
                    if(nativeTier!=null&&targetAspect!=null&&prescaleTarget.fits(developedGeometry)
                            && !targetAspect.equals(PhotoFormat.aspectOf(developedGeometry)))reviewCrop=prescaleTarget;
                    event("lut_region","input="+developedGeometry+" review="+(reviewCrop==null?developedGeometry:reviewCrop)
                        +" grade=full raw_store="+rawPaired());
                }
                if(lutSession())prepareReviewBuffers(reviewCrop==null?developedGeometry:reviewCrop);
                if(!productUi()&&photoFiles!=null)photoFiles.expect(developed);
                // A shared original store and an exported diagnostic reference
                // need a snapshot before Sony receives the source.
                fuseSourceReference=sourceReference!=null&&!sourceReferenceEnabled&&(!paired()||originalImage!=null);
                if(sourceReference!=null&&!fuseSourceReference){
                    long referenceAt=SystemClock.elapsedRealtime();
                    Native.devicePreview(image,sourceReference,reviewCropWidth(),reviewCropHeight(),reviewSampleStep(),
                        productUi()?sourceReviewBins:null);
                    event("source_reference_snapshot","ms="+(SystemClock.elapsedRealtime()-referenceAt)+" source=lut_input_before_store sample="+sourceReference.getWidth()+"x"+sourceReference.getHeight());
                }
                publishDevelopPreview(false,image);
                if(paired()){
                    gate.savingOriginal();retainedImage=image;storeAt=SystemClock.elapsedRealtime();
                    // Original preservation prepares grading; only the graded
                    // file's store is the final SAVE milestone in the product UI.
                    processing(CaptureProgress.Stage.GRADE,productUi()?I18n.t("正在准备调色"):I18n.t("正在保存原片"));
                    // The original is stored from the shot's only buffer and
                    // kept (release_source=false) for in-place grading. The
                    // source reference and review preview were sampled above.
                    boolean transferOriginal=originalImage!=null;
                    Object original=transferOriginal?originalImage:image;
                    event("store_begin","type=YC role=original release_source="+transferOriginal);
                    originalImage=null;
                    // The file Sony writes has the size of this buffer.
                    storeToCamera(imageType,original,transferOriginal,developedGeometry);
                }else if(lutSession()){
                    // No original: grade the developed buffer in place, then
                    // hand it to Sony as the session's single record.
                    retainedImage=image;applyRetainedLut("developed_no_original");retainedImage=null;
                    if(queuedStores)awaitPreviousStore();
                    gate.saving();storeAt=SystemClock.elapsedRealtime();
                    processing(CaptureProgress.Stage.SAVE,rawPaired()?I18n.t("正在保存成片与 RAW"):I18n.t("正在保存成片"));
                    event("store_begin","type=YC role=graded release_source=true original=skipped raw_file_store="+rawPaired()+" queued="+queuedStores);
                    QueuedShot q=queuedStores?new QueuedShot(gate.shot(),pressAt,selectedLut,shotBase):null;
                    if(q!=null)synchronized(storeTurn){queued=q;}
                    imageTransferred=true;
                    try{storeToCamera(imageType,image,true,developedGeometry);}
                    catch(Exception error){if(q!=null)synchronized(storeTurn){if(queued==q)queued=null;}throw error;}
                    if(q!=null){
                        q.token=storeCompletion.token();
                        if(!rawTransferred){release(raw);rawTransferred=true;}
                        releaseQueued(q,filterOutput);
                        return;
                    }
                }else{
                    gate.saving();storeAt=SystemClock.elapsedRealtime();event("store_begin","type=YC release_source=true");
                    processing(CaptureProgress.Stage.SAVE,I18n.t("正在保存原片"));
                    imageTransferred=true;
                    storeToCamera(imageType,image,true,developedGeometry);
                }
            }else{
                gate.saving();storeAt=SystemClock.elapsedRealtime();event("store_begin","type=RAW release_source=true");rawTransferred=true;
                storeToCamera(rawType,raw,true,developedGeometry);
            }
            event("store_accepted","call_ms="+(SystemClock.elapsedRealtime()-storeAt));
            // Explicit experiment: CreateStream replies from CaptureDevExit
            // after encode/sort. The original completed-file event still gates
            // the second store. Never issue concurrent stores on this sequence.
            if(paired()&&overlapThisShot&&!stopAfterStore)applyRetainedLut("store_return_before_file_confirmation");
        }catch(Throwable e){
            // The declared record cannot be stored over an unconfirmed one: let
            // the previous photo end first (bounded, see handOff).
            if(queuedStores&&!imageTransferred)try{awaitPreviousStore();}catch(Exception previous){event("failure_records_wait",cause(previous).toString());}
            Object recoveryImage=originalImage==null?image:originalImage;
            if(!imageTransferred&&completeDeclaredRecords(recoveryImage,"process")){
                if(recoveryImage==originalImage)originalImage=null;
                else{imageTransferred=true;if(retainedImage==image)retainedImage=null;}
            }
            failure("process",e);
        }
        finally{
            release(originalImage);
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
        message(I18n.f("验证成功：%s 原片已保存\n保存 %s 秒；核验 %s 秒\n请保留此页，读取测试结果。",expected,Double.toString((notifiedAt-pressAt)/1000.0),Double.toString(total/1000.0)));
        // Keep the one-shot release lock until this probe exits; no second shot.
        if(!active)ui.post(new Runnable(){public void run(){close();}});
    }catch(Throwable e){failure("verify",e);}}
    /** Work thread, after storeImage returned: show the result and allow the
     * next shot while Sony writes the card. */
    private void releaseQueued(final QueuedShot q,boolean filterOutput){
        long at=SystemClock.elapsedRealtime();queuedHandedOver=q.shot;
        event("store_accepted","call_ms="+(at-storeAt)+" queued=true token="+q.token+" from_press_ms="+(at-pressAt)+" written="+(q.file!=null)+" filter_output="+filterOutput);
        // Buffers are already released/transferred on this work thread; clear
        // workerActive before posting so UI can overlap rearm with first draw.
        workerActive=false;
        gate.saved();
        ui.post(new Runnable(){public void run(){
            writingChanged();
            if(!active||destroyed){close();return;}
            try{endProcessing();long start=SystemClock.elapsedRealtime();
                event("preview_stop_begin","shot="+q.shot+" written="+(q.file!=null)+" handed_off="+q.handedOff);
                camera.stopPreview();long stopped=SystemClock.elapsedRealtime();
                event("preview_stop_done","ms="+(stopped-start));
                if(quickCaptureActive()){
                    if(productHud!=null)productHud.setQuickCaptureStatus(QuickCaptureMode.STATUS_SAVING);
                    event("quick_capture_rearm","shot="+q.shot+" stop_preview_ms="+(stopped-start)+" written="+(q.file!=null)+" handed_off="+q.handedOff);
                    rearm(q.shot);
                }else{
                    review.setImageBitmap(lutReview);reviewing=true;awaitFirstFrame=true;review.setVisibility(View.VISIBLE);review.invalidate();reviewHistogram(lutReview);
                    android.util.Log.i("SonyPreJpeg","review_setup stop_preview_ms="+(stopped-start)+" view_ms="+(SystemClock.elapsedRealtime()-stopped)+" queued=true");
                    if(continuous&&!verifyPayloads)rearm(q.shot);
                }
            }catch(Throwable e){failure("show_review",e);}
        }});
    }
    /** Work thread: one unconfirmed store at a time. The next shot has already
     * been captured, developed and graded; only its store waits. */
    private void awaitPreviousStore()throws InterruptedException,IOException{
        QueuedShot q=queued;if(q==null||q.file!=null||q.handedOff)return;
        long begin=SystemClock.elapsedRealtime();
        processing(CaptureProgress.Stage.SAVE,I18n.t("正在等待上一张写入"));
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
        event("graded_saved","file="+file+" sof="+receipt.geometry+" bytes="+file.length()+" queued=true shot_of_file="+q.shot+" current_shot="+gate.shot());
        ui.post(new Runnable(){public void run(){
            writingChanged();recordQueued(q,false);
            if(!active||destroyed){close();return;}
            storeSettled();
            if(stopAfterStore||exitAfterWrites)finishAfterWrites();
            maybeOpenGallery();
        }});
    }
    /** Confirmation thread (or the UI watchdog, when that thread does not come
     * back): nothing identified the queued store's file in time. The camera
     * writes it as it writes any shot; the app stops waiting. Only a named
     * receipt that still comes gives it a history record. */
    private void queuedHandedOff(long token){
        final QueuedShot q=queued;
        String detail="token="+token+" "+storeCompletion.diagnostics();
        if(q==null||q.file!=null){
            // storeImage itself failed: the shot already left the queue.
            event("store_handed_off","unmatched "+detail);
            ui.post(new Runnable(){public void run(){
                if(!active||destroyed){close();return;}
                storeSettled();if(stopAfterStore||exitAfterWrites)finishAfterWrites();
            }});return;
        }
        if(storeEvents!=null&&storeEvents.hasNamedReceipt()&&storeTest==null)synchronized(awaitingReceipt){awaitingReceipt.add(q);}
        synchronized(storeTurn){q.handedOff=true;storeTurn.notifyAll();}
        event("store_handed_off","shot_of_file="+q.shot+" current_shot="+gate.shot()+" "+detail);
        ui.post(new Runnable(){public void run(){
            writingChanged();recordQueued(q,false);
            if(!active||destroyed){close();return;}
            storeSettled();
            if(stopAfterStore||exitAfterWrites)finishAfterWrites();
            maybeOpenGallery();
        }});
    }
    /** Handed-off shots whose named receipt may still come, oldest first. */
    private final java.util.LinkedList<QueuedShot> awaitingReceipt=new java.util.LinkedList<QueuedShot>();
    /** Confirmation thread, named receipts: the camera finished a photo this
     * session had stopped waiting for. It gets its history record after all. */
    private void lateReceipt(String directory,String name){
        final QueuedShot q;synchronized(awaitingReceipt){q=awaitingReceipt.isEmpty()?null:awaitingReceipt.removeFirst();}
        final File file;
        try{file=photoFiles.named(directory,name);photoFiles.accepted(file);if(storeIndex!=null)storeIndex.accepted(file);}
        catch(Exception error){event("late_receipt_rejected",cause(error).toString());return;}
        event("late_receipt","file="+file+" shot_of_file="+(q==null?"none":String.valueOf(q.shot)));
        if(q!=null)ui.post(new Runnable(){public void run(){
            if(!closed&&q.lut!=null)writeReceipt(null,file,q.lut,q.base,Math.max(0,q.display),Math.max(0,q.ready));
        }});
    }
    /** UI thread: the pending store ended, confirmed or handed off. The page about
     * the slow save goes, and a failure that had to wait for the store is raised. */
    private void storeSettled(){
        boolean notice=recoveryNoticeShown;recoveryNoticeShown=false;
        String where=deferredFailure;Throwable error=deferredError;deferredFailure=null;deferredError=null;
        if(where!=null&&!closed&&gate.shot()==deferredShot&&gate.state()==deferredState){failure(where,error);return;}
        if(gate.state()!=PreJpegGate.State.READY||stopAfterStore||exitAfterWrites||finishOnRelease!=null)return;
        // The slow-save page of quick capture ends with the save it was about.
        if(quickCaptureActive())quickCaptureLive();
        else if(notice&&productHud!=null&&productHud.mode.equals("error")){if(reviewing)showViewfinder();else productLive();}
    }
    /** A failure while a store was still pending, with the shot and state it left. */
    private String deferredFailure;private Throwable deferredError;private long deferredShot;private PreJpegGate.State deferredState;
    /** Confirmation thread, +原片: nothing identified this store's file
     * in time. The pair goes on as if confirmed, without that file: a handed-off
     * original still gets its graded store, a handed-off graded file no record. */
    private void pairHandedOff(long token,final long shot){
        event("store_handed_off","role="+(gate.state()==PreJpegGate.State.ORIGINAL_SAVING?"original":"graded")+" token="+token+" "+storeCompletion.diagnostics());
        work.post(new Runnable(){public void run(){
            if(closed||shot!=gate.shot())return;
            verifyPairStore(null,SystemClock.elapsedRealtime(),null);
        }});
    }
    /** UI thread. A record needs the confirmed file and the shot's timing; a
     * forced record (session closing) writes without the ready time. A
     * handed-off shot has no file: it only leaves the queue. */
    private void recordQueued(QueuedShot q,boolean force){
        // The confirmation may land after the next shot replaced `queued`.
        if(q==null||q.recorded||(q.file==null&&!q.handedOff)||q.lut==null||(q.ready<0&&!force))return;
        q.recorded=true;synchronized(storeTurn){if(queued==q)queued=null;}
        if(q.file==null){event("receipt_skipped","shot_of_file="+q.shot+" handed_off=true lightroom_sidecar="+(rawPaired()?"unknown_file":"none"));return;}
        writeReceipt(null,q.file,q.lut,q.base,Math.max(0,q.display),Math.max(0,q.ready));
    }
    private boolean writing(){QueuedShot q=queued;return q!=null&&q.file==null&&!q.handedOff;}
    private void writingChanged(){
        if(productHud==null)return;
        productHud.writing=writing()?(playbackRequested?I18n.t("写入中 · 写完打开相册"):I18n.t("写入中")):"";productHud.invalidate();
    }
    private void finishAfterWrites(){
        if(closed||workerActive||gate.busy()||writing()||pendingReceipts!=0)return;
        event("exit_after_writes","stop_after_store="+stopAfterStore);
        if(finishOnRelease!=null)close();else finishCapture();
    }
    /** A confirmed file, or null for a store handed off unconfirmed (legacy). */
    private void verifyPairStore(File file,long confirmedAt,CaptureGeometry savedGeometry){workerActive=true;try{
        boolean original=gate.state()==PreJpegGate.State.ORIGINAL_SAVING;
        if(!original&&gate.state()!=PreJpegGate.State.SAVING)throw new IOException("unexpected pair store in "+gate.state());
        if(file!=null)photoFiles.accepted(file);
        event(original?"original_saved":"graded_saved","file="+(file==null?"none handed_off=true":file+" sof="+savedGeometry+" bytes="+file.length())+" from_press_ms="+(confirmedAt-pressAt)+" store_ms="+(confirmedAt-storeAt));
        if(original){
            originalFile=file;originalHandedOff=file==null;gate.originalSaved();
            // RECORD_COUNT=2 was declared before exposure. Even a MENU/stop
            // request must drain its second record before leaving the sequence.
            if(stopAfterStore)event("capture_finishing_pair","stop requested; completing declared second record");
            if(!lutApplied)applyRetainedLut(file==null?"original_handed_off":"original_file_confirmed");
            gate.savingGraded();storeAt=SystemClock.elapsedRealtime();event("store_begin","type=YC role=graded release_source=true");
            processing(CaptureProgress.Stage.SAVE,I18n.t("正在保存成片"));
            Object image=retainedImage;retainedImage=null;
            storeToCamera(imageType,image,true,developedGeometry);
            event("store_accepted","role=graded call_ms="+(SystemClock.elapsedRealtime()-storeAt));
        }else{
            if(paired()&&((originalFile==null&&!originalHandedOff)||(file!=null&&file.equals(originalFile))))throw new IOException("graded save did not preserve distinct original");
            gradedFile=file;gradedHandedOff=file==null;gate.saved();event("pair_saved","shutter_to_saved_ms="+(confirmedAt-pressAt));
            ui.post(new Runnable(){public void run(){
                if(stopAfterStore){recordPair();finishCapture();return;}
                if(!active||destroyed){close();return;}
                try{endProcessing();long start=SystemClock.elapsedRealtime();camera.stopPreview();long stopped=SystemClock.elapsedRealtime();
                    if(quickCaptureActive()){
                        if(productHud!=null)productHud.setQuickCaptureStatus(QuickCaptureMode.STATUS_SAVING);
                        event("quick_capture_rearm","shot="+gate.shot()+" stop_preview_ms="+(stopped-start)+" queued=false");
                        rearm(gate.shot());
                    }else{
                        review.setImageBitmap(lutReview);reviewing=true;awaitFirstFrame=true;review.setVisibility(View.VISIBLE);review.invalidate();reviewHistogram(lutReview);
                        android.util.Log.i("SonyPreJpeg","review_setup stop_preview_ms="+(stopped-start)+" view_ms="+(SystemClock.elapsedRealtime()-stopped));
                    }
                }
                catch(Throwable e){failure("show_review",e);}
            }});
        }
    }catch(Throwable e){
        if(retainedImage!=null&&completeDeclaredRecords(retainedImage,"pair_store"))retainedImage=null;
        failure("pair_store",e);
    }
    finally{workerActive=false;if(!active&&!gate.busy())ui.post(new Runnable(){public void run(){close();}});}}
    private void setLutGrading(final boolean grading){
        final long shot=gate.shot();
        ui.post(new Runnable(){public void run(){
            if(destroyed||closed||shot!=gate.shot())return;
            lutGrading=grading;ui.removeCallbacks(gradingTick);
            if(grading){
                ui.removeCallbacks(processingTick);
                if(productHud!=null)productHud.setLutGrading(true);
                if(active&&processingVisible)ui.postDelayed(gradingTick,DevelopTimeline.GRADING_TICK_MS);
            }else{
                if(productHud!=null)productHud.setLutGrading(false);
                if(active&&processingVisible){ui.removeCallbacks(processingTick);processingTick.run();}
            }
        }});
    }
    private void applyRetainedLut(String trigger)throws Exception{
        if(lutApplied)throw new IllegalStateException("LUT applied twice");
        if(retainedImage==null||!((Boolean)imageType.getMethod("isValid").invoke(retainedImage)).booleanValue())
            throw new IOException("retained YC invalid before LUT");
        event("lut_begin","trigger="+trigger+" original_confirmed="+(originalFile!=null)+" no_jpeg_decode=true grading_mode="+GradingMode.logValue(fastGrading())+" quick_capture="+QuickCaptureMode.logValue(quickCaptureActive()));
        long start=SystemClock.elapsedRealtime();processing(CaptureProgress.Stage.GRADE,I18n.t("正在应用 LUT"));
        setLutGrading(true);
        String stats;
        try{
            boolean skipReview=quickCaptureActive();
            stats=Native.deviceLutReviewRegion(retainedImage,lutCache,skipReview?null:lutReview,
                (!skipReview&&fuseSourceReference)?sourceReference:null,skipReview?0:reviewCropWidth(),skipReview?0:reviewCropHeight(),
                skipReview?1:reviewSampleStep(),(!skipReview&&productUi())?gradedReviewBins:null,
                (!skipReview&&productUi()&&fuseSourceReference)?sourceReviewBins:null,lutDescriptor,fastGrading());
        }finally{
            setLutGrading(false);
        }
        lutApplied=true;
        if(!quickCaptureActive()&&fuseSourceReference)event("source_reference_snapshot","source=fused_lut_input sample="
            +sourceReference.getWidth()+"x"+sourceReference.getHeight());
        event("lut_done","wall_ms="+(SystemClock.elapsedRealtime()-start)+" "+stats);
        publishDevelopPreview(true,null);
    }
    private int reviewCropWidth(){return reviewCrop==null?0:reviewCrop.width;}
    private int reviewCropHeight(){return reviewCrop==null?0:reviewCrop.height;}
    private int reviewSampleStep(){
        if(lutReview==null)return 1;
        return LumaHistogram.sampleStep(lutReview.getWidth(),lutReview.getHeight(),HistogramGraphics.MAX_SAMPLES);
    }
    // UI receives an owned thumbnail. Source animation starts before grading,
    // while the full comparison bitmap is filled by the grading workers.
    private void publishDevelopPreview(final boolean graded,Object image){
        if(!developEnabledThisShot)return;
        final long shot=gate.shot();long start=SystemClock.elapsedRealtime();
        final float aspect=(reviewCrop==null?developedGeometry:reviewCrop).aspect();
        DevelopingPreview.Source ownedSource=null;Bitmap ownedBitmap=null;boolean posted=false;
        try{
            if(graded)ownedBitmap=DevelopingPreview.thumbnail(lutReview);
            else if(fuseSourceReference){
                Bitmap thumbnail=DevelopingPreview.allocateThumbnail(lutReview);
                try{
                    Native.devicePreview(image,thumbnail,reviewCropWidth(),reviewCropHeight(),1,null);
                }catch(Exception error){
                    thumbnail.recycle();
                    developEnabledThisShot=false;
                    event("develop_preview_disabled",error.toString());
                    return;
                }catch(OutOfMemoryError error){
                    thumbnail.recycle();
                    throw error;
                }
                ownedSource=DevelopingPreview.fromOwnedThumbnail(thumbnail);
            }else ownedSource=DevelopingPreview.createSource(sourceReference);
            final DevelopingPreview.Source source=ownedSource;final Bitmap bitmap=ownedBitmap;
            posted=ui.post(new Runnable(){public void run(){
                if(!active||destroyed||closed||shot!=gate.shot()||productHud==null){
                    if(source!=null)source.release();DevelopingPreview.recycle(bitmap);return;
                }
                productHud.developedAspect=aspect;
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
                message(I18n.t("诊断完成 · 已保存原片与 LUT 成片\n请保留此页，正在核对原片。"));
            }catch(IOException e){
                android.util.Log.e("SonyPreJpeg","diagnostic_export_failed; photos already saved",e);
                event("diagnostic_export_failed",e.toString());
                message(I18n.t("原片与 LUT 成片均已保存\n诊断导出失败，可稍后重试。"));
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
            event("review_clear_check_passed","cycles=8 camera_opened=false");message(I18n.t("显示组件检查通过 · 等待下一阶段"));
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
            // The product validates the current format on RAW delivery using the
            // same snapshot that plans grading. Retry failed readback here,
            // and keep the strict diagnostic check.
            if(!productUi()||!shotFormatVerified){
                Camera.Parameters parameters=camera.getParameters();
                if(captureQuality!=null)observeCaptureQuality("quality_before_rearm",CameraExposureDriver.snapshot(parameters));
                Camera.Size current=parameters.getPictureSize();
                if(current==null)throw new IOException("picture-size unavailable on rearm");
                captureGeometry.verify(current.width,current.height);
            }
            prepareFilter();rearmAt=SystemClock.elapsedRealtime();
            event("next_preview_request","from_press_ms="+(rearmAt-pressAt)+" cache_preserved=true");
            // Keep the result visible while the native live view resumes behind
            // it. Only its PreviewStart notification allows the next release.
            camera.startPreview();
            ui.postDelayed(new Runnable(){public void run(){
                if(!closed&&gate.shot()==shot&&gate.state()==PreJpegGate.State.REARMING)
                    failure("next_preview_timeout",new IOException("Sony preview did not report ready"));
            }},5000);
        }catch(Throwable e){failure("rearm",e);}
    }
    private void finishRearm(long shot){
        if(!active||closed||destroyed||finishingRearm||gate.shot()!=shot||gate.state()!=PreJpegGate.State.REARMING)return;
        finishingRearm=true;
        try{
            sequenceType.getMethod("setReleaseLock",boolean.class).invoke(sequence,false);
            completeRearm(shot);
        }catch(Throwable e){failure("unlock_next_shot",e);}
        finally{finishingRearm=false;}
    }
    private void completeRearm(long shot){
        try{
            if(!gate.rearmed(shot))throw new IllegalStateException("capture state changed while unlocking");
            nextReadyAt=SystemClock.elapsedRealtime();
            liveView.rearmed(nextReadyAt);
            if(quickCaptureActive()){
                displayedAt=nextReadyAt;
                event("next_ready","shutter_to_ready_ms="+(nextReadyAt-pressAt)+" displayed_ms="+(nextReadyAt-pressAt)
                    +" display_to_ready_ms=0 preview_resume_ms="+(nextReadyAt-rearmAt)+" cache_preserved=true quick_capture=quick");
                if(productHud!=null){
                    status.setVisibility(View.GONE);
                    quickCaptureLive();
                    productHud.setQuickCaptureStatus(QuickCaptureMode.STATUS_SAVING); // green once checkLiveView agrees
                }
                syncHistogram();
            }else{
                long shownAt=displayedAt>0?displayedAt:nextReadyAt;
                long displayToReady=displayedAt>0?Math.max(0,nextReadyAt-displayedAt):0;
                event("next_ready","shutter_to_ready_ms="+(nextReadyAt-pressAt)+" displayed_ms="+(shownAt-pressAt)
                    +" display_to_ready_ms="+displayToReady+" preview_resume_ms="+(nextReadyAt-rearmAt)+" cache_preserved=true");
                savedStatus(I18n.f("成片 %s 秒 · 下张可拍 %s 秒",seconds(shownAt-pressAt),seconds(nextReadyAt-pressAt)));
            }
            endAutoReview();
            long shownAt=displayedAt>0?displayedAt:nextReadyAt;
            QueuedShot q=queued;
            if(q!=null&&q.shot==shot){q.display=shownAt-pressAt;q.ready=nextReadyAt-pressAt;recordQueued(q,false);}
            if(productUi())recordPair();
            maybeOpenGallery();
            checkLiveView(false);
        }catch(Throwable e){failure("unlock_next_shot",e);}
    }
    /** UI thread, shutter unlocked, this shot's records handed to the camera: end
     * the camera's review of it, as a half press would. Not when live view is
     * already back (review off in the menu, or a half press), and not when the
     * session is about to end or open the history: those paths stay as they were. */
    private void endAutoReview(){
        AutoReviewEnd end=autoReviewEnd;
        if(end==null||!end.available()||liveView.back()||exitAfterWrites||stopAfterStore||finishOnRelease!=null||playbackRequested)return;
        long begin=SystemClock.elapsedRealtime();
        String refused=end.cancel();long now=SystemClock.elapsedRealtime();
        event("auto_review_cancel","sent="+(refused==null)+" call_ms="+(now-begin)+" since_request_ms="+(begin-rearmAt)+" writing="+writing()+(refused==null?"":" reason="+refused));
    }
    /** UI thread. Says that the next shot can be taken only once live view is
     * really back; until then the quick capture dot stays yellow and a viewfinder
     * opened by a half press says that live view is returning.
     * @param pressed a shutter key asked for the viewfinder just now */
    private void checkLiveView(boolean pressed){
        ui.removeCallbacks(liveViewCheck);
        if(closed||destroyed||!active||gate.state()!=PreJpegGate.State.READY)return;
        long now=SystemClock.elapsedRealtime();
        String source=liveView.settle(now);
        if(source!=null){
            event("live_view_returned","source="+source+" since_ready_ms="+(now-nextReadyAt)+" from_press_ms="+(now-pressAt));
            if(focusMagnifier!=null)focusMagnifier.onLiveView();
        }
        boolean waiting=liveView.waiting();
        if(waiting)ui.postDelayed(liveViewCheck,liveView.fallbackIn(now));
        if(productHud==null||gallery!=null||!productHud.mode.equals("live"))return;
        if(quickCaptureActive())productHud.setQuickCaptureStatus(waiting?QuickCaptureMode.STATUS_SAVING:QuickCaptureMode.STATUS_READY);
        else if(waiting&&pressed){liveViewHint=true;productHud.showPersistentLiveHint(I18n.t("正在恢复取景…"));}
        else if(!waiting&&liveViewHint){liveViewHint=false;productHud.hideLiveHint();}
    }
    private void showViewfinder(){
        if(!reviewing||gate.state()!=PreJpegGate.State.READY)return;
        reviewing=false;review.setVisibility(View.INVISIBLE);review.setImageBitmap(null);
        ui.removeCallbacks(hideReviewStatus);status.setVisibility(View.VISIBLE);status.setText(I18n.t("按快门拍照")+" · "+captureQualityDisplay());
        clearOriginalReview();if(productHud!=null){status.setVisibility(View.GONE);productLive();}
        checkLiveView(true);
        event("viewfinder_revealed","since_ready_ms="+(SystemClock.elapsedRealtime()-nextReadyAt));
    }
    /** See {@link QuickCaptureMode#restoresLive}. */
    private void quickCaptureLive(){
        if(productHud==null||!QuickCaptureMode.restoresLive(productHud.mode,exitAfterWrites||stopAfterStore||finishOnRelease!=null))return;
        event("quick_capture_live","from="+productHud.mode);productLive();
    }
    private void productLive(){
        if(productHud==null)return;
        boolean entering=!productHud.mode.equals("live");
        // A confirmation from the previous shot never carries into a new view.
        if(entering){
            focusFeedback.clear();productHud.focusState=PhotoHud.FOCUS_NONE;productHud.focusFrames=new java.util.ArrayList<int[]>();
            if(focusMagnifier==null||!focusMagnifier.active()){
                productHud.focusMagActive=false;productHud.focusMagLabel="";productHud.focusMagHint="";
            }
        }
        productHud.setVisibility(View.VISIBLE);productHud.mode="live";
        productHud.quickCaptureStatus=QuickCaptureMode.statusFor(quickCaptureActive(),null,gate.busy(),gate.state()==PreJpegGate.State.REARMING||liveView.waiting());
        productHud.qualityLabel=captureQualityDisplay();
        productHud.liveExposure=controls==null?I18n.t("自动曝光"):controls.modeName();
        fillControls();
        productHud.detail=productHud.liveExposure;
        productHud.footer="";productHud.progress="";
        if(entering&&productHud.liveInfoVisible&&controls!=null)productHud.showLiveHint(controls.hint());
        if(!settingsNoticeShown&&settingsNotice.length()>0){
            settingsNoticeShown=true;productHud.showSettingsNotice(settingsNotice,settingsNoticeFooter);
            event("settings_notice",settingsNotice);
        }
        prepareLightroomLook();
        productHud.update();
        syncHistogram();
    }
    private void openControls()throws Exception{
        CameraControlDriver driver=new CameraControlDriver(cameraEx,camera);ControlLog log=new ControlLog();
        final android.content.SharedPreferences memory=getSharedPreferences("viewfinder_controls",0);
        CameraInputs.ModePositions modePositions=CameraInputs.modePositions();
        CameraInputs.EvStatus evStatus=CameraInputs.evStatus();
        modeDial=new CameraInputs.ModeDial(modePositions,
            modePositions.error?CameraInputs.has(ControlLayout.MODE_DIAL):null,CameraInputs.reportedDialPosition());
        pendingDialPosition=-1;
        boolean physicalDial=modeDial.physical();
        // Read before any session write: the white balance shift records the
        // native preset's pair from it.
        Map<String,String> before=driver.readKelvin();
        event("control_parameters",controlParameters(before));
        NativeSettings.Pending nativeExposure=NativeSettings.Pending.decode(memory.getString(NATIVE_EXPOSURE,null),memory.getString(LEFT_EXPOSURE,null));
        NativeSettings.Pending nativeFocus=NativeSettings.Pending.decode(memory.getString(NATIVE_FOCUS,null),memory.getString(LEFT_FOCUS,null));
        Map<String,String> requestedKelvin=NativeSettings.decode(memory.getString(REQUESTED_KELVIN,null));
        NativeSettings.Pending nativeShift=WhiteBalanceKelvin.recoverShift(before,
            NativeSettings.Pending.decode(memory.getString(NATIVE_WB_SHIFT,null),memory.getString(LEFT_WB_SHIFT,null)),requestedKelvin);
        NativeSettings.Pending nativeOptions=NativeSettings.Pending.decode(memory.getString(NATIVE_OPTIONS,null),memory.getString(LEFT_OPTIONS,null));
        NativeSettings.Pending nativeBase=NativeSettings.Pending.decode(memory.getString(NATIVE_BASE,null),memory.getString(LEFT_BASE,null));
        if(nativeExposure!=null||nativeFocus!=null||nativeShift!=null||nativeOptions!=null||nativeBase!=null)
            event("native_settings_pending","exposure="+(nativeExposure!=null)+" focus="+(nativeFocus!=null)+" wb_shift="+(nativeShift!=null)+" options="+(nativeOptions!=null)+" base="+(nativeBase!=null));
        wbKelvin=new WhiteBalanceKelvin(driver,log,new WhiteBalanceKelvin.Store(){
            public boolean save(Map<String,String> original,Map<String,String> left,Map<String,String> requested){
                android.content.SharedPreferences.Editor edit=memory.edit();
                if(original==null)edit.remove(NATIVE_KELVIN).remove(LEFT_KELVIN).remove(REQUESTED_KELVIN);
                else{
                    edit.putString(NATIVE_KELVIN,NativeSettings.encode(original)).putString(LEFT_KELVIN,NativeSettings.encode(left));
                    if(requested==null)edit.remove(REQUESTED_KELVIN);
                    else edit.putString(REQUESTED_KELVIN,NativeSettings.encode(requested));
                    saveWhiteBalanceCheckpoint(memory,edit);
                }
                return edit.commit();
            }
            public boolean remember(int kelvin){return memory.edit().putInt(WB_KELVIN,kelvin).commit();}
        },before,memory.getInt(WB_KELVIN,0),
            NativeSettings.Pending.decode(memory.getString(NATIVE_KELVIN,null),memory.getString(LEFT_KELVIN,null)),
            requestedKelvin);
        exposure=new ManualExposure(driver,log);
        exposure.whiteBalanceKelvin(wbKelvin.available());
        try{exposure.open(ManualExposure.Memory.decode(memory.getString("exposure",null)),physicalDial,nativeExposure,evStatus==null?null:evStatus.position());}
        catch(Exception error){throw new IOException("exposure setting failed",error);}
        int focusAspect=FocusTarget.aspectCode(PhotoFormat.aspectOf(logicalOutputSize==null?captureGeometry:logicalOutputSize));
        focus=new FocusControls(driver,log,new FocusCameraInfo(cameraEx,log,focusJournal),focusAspect,focusViewPattern);
        focus.body(CameraInputs.hasFocusDial(),CameraInputs.flag(CameraInputs.MF_OPERATION));
        try{focus.open(FocusControls.Memory.decode(memory.getString("focus",null)),nativeFocus);}
        catch(Exception error){event("focus_unavailable",cause(error).toString());try{focus.close();}catch(Exception ignored){}focus=null;}
        try{wbKelvin.captureNative(exposure.whiteBalance());}
        catch(Exception error){event("wb_kelvin_error","native "+cause(error));}
        // The shift is optional: a body without it, or a refused write, never
        // blocks the camera or the white balance list.
        wbShift=new WhiteBalanceShift(driver,log);
        try{
            if(wbShift.open(before,WhiteBalanceShift.Memory.decode(memory.getString(WB_SHIFT,null)),nativeShift))
                try{wbShift.follow();}catch(Exception error){event("wb_shift_error","open "+cause(error));}
        }catch(RuntimeException error){event("wb_shift_unavailable",cause(error).toString());wbShift=null;}
        try{wbKelvin.follow(exposure.whiteBalance());}
        catch(Exception error){event("wb_kelvin_error","open "+cause(error));}
        // Metering and ISO AUTO limits are optional too: read after the
        // exposure session opened (intelligent auto may report a forced
        // metering mode); a body that advertises none of them is never written.
        exposureOptions=new ExposureOptions(driver,log);
        try{if(!exposureOptions.open(ExposureOptions.Memory.decode(memory.getString(OPTIONS,null)),nativeOptions))exposureOptions=null;}
        catch(Exception error){event("exposure_options_unavailable",cause(error).toString());exposureOptions=null;}
        // 拍摄底色 (owner 2026-12-03): after the exposure session opened (Sony
        // inhibits the style in auto / scene modes, so apply it in P).
        // A body without the keys, or a refused write, can still start capture.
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
        controls.whiteBalanceKelvin(wbKelvin);
        controls.exposureOptions(exposureOptions);
        controls.grid(CompositionGrid.decode(memory.getString(GRID,null)));
        histogramEnabled=HistogramGate.decode(memory.getString(HistogramGate.PREFERENCE,null));controls.histogram(histogramEnabled);
        if(productHud!=null)productHud.histogramEnabled=histogramEnabled;
        event("controls_ready","inputs="+CameraInputs.describe()+" zoom_lever="+zoomLever+" max_zoom_speed="+maxZoomSpeed+" power_zoom="+leverBody+" zoom_gauge="+zoomGauge+" ring_owned="+ownsRing
            +" physical_dial="+physicalDial+" grid="+controls.grid().key+" histogram="+HistogramGate.encode(histogramEnabled)+" "+exposure.state()+(focus==null?"":" "+focus.state())
            +" wb_kelvin="+wbKelvin.state()
            +(wbShift==null||!wbShift.available()?" wb_shift=none":" wb_shift="+wbShift.value())
            +(exposureOptions==null?" options=none":" "+exposureOptions.state())
            +" capture_base="+(captureBase==null?"none":captureBase.mode()+(captureBase.owned()?"/owned":""))
            +" "+CameraInputs.capabilities(modePositions,evStatus,cameraEx.getClass()));
        registerModeDial();
        if(physicalDial){
            int position=CameraInputs.dialPosition();
            event("mode_dial_position","code="+position+" name="+ControlLayout.dialName(position)+" status="+CameraInputs.dialStatus()+" origin=open");
            if(position>=0&&ControlLayout.dialMode(position)!=exposure.mode())controls.dialChanged(position);
        }
    }
    /** Exposure/focus keys only; no image data or identity. */
    /** Settings that decide whether the body captures a single exposure per
     * release (the only mode Sony's RAW callback sequence accepts), plus the
     * values they force. Logged before registering and on a refused one. */
    static final String[] SINGLE_EXPOSURE_KEYS={CaptureSetup.MULTI_FRAME_NR,"mulit-shoot-nr-iso","long-exposure-nr","drive-mode","self-timer",
        "bracket-mode","exposure-bracket-mode","hdr-mode","picture-effect","scene-mode","anti-blur","motion-shot","storage-fmt","apsc-mode",
        "smart-zoom","super-resolution-zoom","precision-zoom"};
    static String singleExposureState(Map<String,String> p){
        StringBuilder s=new StringBuilder();
        for(String key:SINGLE_EXPOSURE_KEYS)if(p.get(key)!=null)s.append(key).append('=').append(p.get(key)).append(' ');
        return s.toString().trim();
    }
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
                dialMoved(-1);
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
    private void observeModeDial(int positionEvent,int reported){
        boolean wasPhysical=modeDial.physical();
        modeDial.observe(positionEvent,reported);
        if(!wasPhysical&&modeDial.physical()){
            controls.physicalDialDetected();
            event("physical_dial_detected","source="+(positionEvent>=0?"position_key":"status_change"));
        }
    }
    private void dialMoved(int code){
        if(controls==null||closed)return;
        if(ControlLayout.modePosition(code)){
            pendingDialPosition=code;
            observeModeDial(code,-1);
        }else{
            // Catch a known change before the user can select a software mode.
            // Read again after the firmware has had time to update status.
            observeModeDial(-1,CameraInputs.reportedDialPosition());
        }
        dialSyncRetries=0;ui.removeCallbacks(syncDial);
        // Sony applies the new position asynchronously; read it shortly after.
        ui.postDelayed(syncDial,150);
    }
    /** Dials may run while half-pressed; lists and settings only in live view. */
    private boolean controlsAdjustable(){
        return controls!=null&&active&&!closed&&!reviewing&&!workerActive&&gate.state()==PreJpegGate.State.READY;
    }
    private boolean uiMotion(){return getIntent().getBooleanExtra(UiMotion.EXTRA_ENABLED,true);}
    /** 极速调色 comes with the Intent (LibraryActivity.launchCapture); this process reads no preference file for it. */
    private boolean fastGrading(){return getIntent().getBooleanExtra(GradingMode.EXTRA_FAST,false);}
    /** 极速抓拍 comes with the Intent (LibraryActivity.launchCapture); this process reads no preference file for it. */
    private boolean quickCapture(){return getIntent().getBooleanExtra(QuickCaptureMode.EXTRA_QUICK,false);}
    /** Quick Capture skips developing/review only for single/RAW continuous product sessions (never +原片 or diagnostic verification). */
    private boolean quickCaptureActive(){
        return quickCapture()&&productUi()&&continuous&&!paired()&&!verifyPayloads&&!sourceReferenceEnabled;
    }
    /** The HUD may animate only while nothing captures or changes the
     * preview: a list in live view, or the review's 原片 / LUT 成片 switch. */
    private final PhotoHud.Steady hudSteady=new PhotoHud.Steady(){public boolean steady(){
        if(!active||closed||gallery!=null||workerActive||gate.state()!=PreJpegGate.State.READY)return false;
        return reviewing||controlsAdjustable();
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
        productHud.kelvinRange=controls.kelvinRange();
        productHud.kelvinValue=controls.shownKelvin();
        productHud.kelvinPanelText=controls.kelvinLabel();
        productHud.panelTitle=controls.title();productHud.panelRows=controls.rowLabels();productHud.panelValues=controls.rowValues();
        productHud.panelSelected=controls.selected();productHud.panelHint=controls.panelHint();
        productHud.afTarget=controls.afTarget();productHud.afEditing=controls.afEditing();
        productHud.liveFocusMode=controls.focusModeText();
        if(focus!=null&&focus.isManual()&&focusFeedback.state()!=FocusFeedback.State.NONE){
            focusFeedback.clear();showFocus();
        }
        if(focusMagnifier!=null&&focusMagnifier.active()&&(focus==null||!focus.supportsManualRing()))
            focusMagnifier.stop("mode_changed");
        productHud.liveShortcut=controls.liveHint();
        if(focus!=null&&!focusFeedback.sameArea(focus.area())){
            focusFeedback.areas(focus.area(),focus.frames());
            showFocus();
        }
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
        productHud.liveKelvin=controls.showingKelvin();
    }
    /** A camera readout changed: the edge readouts, nothing else. */
    private void refreshReadouts(){
        if(productHud==null||closed)return;
        fillReadouts();
        if(productHud.mode.equals("live")){productHud.liveExposure=controls==null?I18n.t("自动曝光"):controls.modeName();productHud.detail=productHud.liveExposure;}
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
        if(productHud.mode.equals("live")){productHud.liveExposure=controls==null?I18n.t("自动曝光"):controls.modeName();productHud.detail=productHud.liveExposure;}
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
        CameraHistogram h=liveHistogram;if(h==null||productHud==null)return;
        boolean want=HistogramGate.wanted(histogramEnabled,h.supported(),!closed&&active&&cameraEx!=null&&gate.state()!=PreJpegGate.State.FAILED,
            productHud.liveInfoVisible,gallery!=null,idleLive(),h.registered());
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
        boolean ok=productHud.reviewHistogram.fromReview(shown==sourceReference?sourceReviewBins:gradedReviewBins);
        if(!reviewHistogramLogged){reviewHistogramLogged=true;
            event("review_histogram","valid="+ok+" size="+(shown==null||shown.isRecycled()?"none":shown.getWidth()+"x"+shown.getHeight())+" ms="+(SystemClock.elapsedRealtime()-begin));}
        productHud.update();
    }
    private boolean reviewHistogramLogged;
    private void refreshFocusTarget(){
        if(closed||destroyed||productHud==null||controls==null)return;
        productHud.afTarget=controls.afTarget();
        if(productHud.mode.equals("live"))productHud.invalidate();
    }
    private void showFocusMagnifier(){
        if(closed||destroyed||productHud==null)return;
        boolean on=focusMagnifier!=null&&focusMagnifier.active();
        productHud.focusMagActive=on;
        if(on){
            productHud.focusMagHalfWidth=focusMagnifier.halfWidth();
            productHud.focusMagHalfHeight=focusMagnifier.halfHeight();
            productHud.focusMagX=focusMagnifier.displayX();
            productHud.focusMagY=focusMagnifier.displayY();
            productHud.focusMagLabel=focusMagnifier.label();
            productHud.focusMagHint=focusMagnifier.movable()?I18n.t("↑↓←→ 移动 · ● 切换倍率 · MENU 退出"):I18n.t("● 切换倍率 · MENU 退出");
        }else{
            productHud.focusMagLabel="";
            productHud.focusMagHint="";
        }
        if(productHud.mode.equals("live"))productHud.invalidate();
    }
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
    private static final String WB_KELVIN="wb_kelvin",NATIVE_KELVIN="native_wb_kelvin",
        LEFT_KELVIN="left_wb_kelvin",REQUESTED_KELVIN="requested_wb_kelvin";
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
    /** Include the WB mode and offsets in the same durable checkpoint as
     * a Kelvin write. Other exposure keys keep their regular snapshots. */
    private void saveWhiteBalanceCheckpoint(android.content.SharedPreferences memory,android.content.SharedPreferences.Editor edit){
        if(exposure!=null){
            Map<String,String> original=exposure.original();
            if(original!=null&&exposure.whiteBalance()!=null){
                Map<String,String> left=NativeSettings.decode(memory.getString(LEFT_EXPOSURE,null));
                left.put(WhiteBalanceShift.WB,exposure.whiteBalance());
                edit.putString(NATIVE_EXPOSURE,NativeSettings.encode(original)).putString(LEFT_EXPOSURE,NativeSettings.encode(left));
            }
        }
        if(wbShift!=null&&wbShift.available()){
            edit.putString(NATIVE_WB_SHIFT,NativeSettings.encode(wbShift.original()))
                .putString(LEFT_WB_SHIFT,NativeSettings.encode(wbShift.left()));
        }
    }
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
        // The native side too: a focus mode dial moves it during a session.
        if(f!=null)edit.putString(NATIVE_FOCUS,NativeSettings.encode(f)).putString(LEFT_FOCUS,NativeSettings.encode(NativeSettings.project(now,f.keySet())));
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
        try{exposure.settlePendingStep();}catch(Exception error){event("control_memory_error","refresh "+cause(error));}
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
        if(!playbackRequested||!productUi()||!active||closed||finishOnRelease!=null||closeAwaitingShutter||workerActive||pendingReceipts!=0||writing()||queued!=null||gate.state()!=PreJpegGate.State.READY
                ||gallery!=null)return;
        playbackRequested=false;
        openGallery();
    }
    /** Locks the shutter while history is over the running viewfinder. */
    private void openGallery(){
        suspendHistogram();
        liveView.reset();ui.removeCallbacks(liveViewCheck);liveViewHint=false;
        // The lever belongs to the photo from here on; a lens still moving
        // would never see its 645 release because the browser takes it.
        stopZoomNow(SystemClock.uptimeMillis());
        if(focusMagnifier!=null)focusMagnifier.stop("gallery");
        try{holdShutter();}catch(Throwable e){failure("gallery_shutter",e);return;}
        galleryOpenedAt=SystemClock.elapsedRealtime();cataloguedAtOpen=catalogued;ui.removeCallbacks(unfiredPress);
        if(controls!=null)controls.closePanel(); // also drops a pending list write
        reviewing=false;clearOriginalReview();review.setVisibility(View.INVISIBLE);review.setImageBitmap(null);
        if(productHud!=null){productHud.hideLiveHint();productHud.setVisibility(View.INVISIBLE);}
        if(productHud!=null)productHud.finishMotion();
        gallery=new GalleryBrowser(this,galleryHost,GALLERY_CACHE_BYTES,false,I18n.t("MENU 返回 LUT 库"),uiMotion());
        page.addView(gallery.view(),new FrameLayout.LayoutParams(-1,-1));
        if(productHud!=null)gallery.pixelAspect(productHud.pixelAspect);
        GalleryBrowser.Seed seed=null;
        if(playbackOffset==0&&lastShotFile!=null&&lutReview!=null&&!lutReview.isRecycled())try{
            Bitmap copy=lutReview.copy(Bitmap.Config.ARGB_8888,false);if(copy!=null)seed=new GalleryBrowser.Seed(lastShotFile,copy,lastShotLut);
        }catch(OutOfMemoryError e){event("gallery_seed_skipped",e.toString());}
        gallery.resume(false);gallery.open(null,playbackOffset,galleryPhotos,seed);
        Runtime heap=Runtime.getRuntime();
        event("gallery_open","offset="+playbackOffset+" kept="+(galleryPhotos!=null)+" seed="+(seed!=null)+" camera_open=true shutter="+galleryShutter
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
        if(closed||gate.state()!=PreJpegGate.State.READY)return;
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
        if(gallery==null||closed||!canClose())return false;
        event("gallery_delete_handoff","graded="+pair.graded.getName()+" original="+(pair.original!=null)+" shown_ms="+(SystemClock.elapsedRealtime()-galleryOpenedAt));
        finishOnRelease=new Runnable(){public void run(){
            setResult(RESULT_OK,new android.content.Intent().putExtra("open_gallery",true).putExtra("pair_id",pair.id).putExtra("delete_pair",pair.id));
            finish();
        }};
        close();return true;
    }
    /** UI thread, in record order. */
    private void shotCatalogued(PhotoCatalog.Pair pair){
        catalogued++;lastShotFile=pair.graded;lastShotLut=pair.lut;
        if(galleryPhotos==null)return;
        for(PhotoCatalog.Pair kept:galleryPhotos)if(kept.id.equals(pair.id))return; // a listing already read it
        // Same order as PhotoCatalog.list(): newest-first by photo path.
        int at=0;String path=pair.graded.getPath();
        while(at<galleryPhotos.size()&&galleryPhotos.get(at).graded.getPath().compareTo(path)>0)at++;
        galleryPhotos.add(at,pair);
    }
    private void closeGallery(){
        GalleryBrowser g=gallery;if(g==null)return;
        gallery=null;page.removeView(g.view());g.destroy();
    }
    /** Original-colour sessions run DirectShutter in READY. Browsing must not
     * expose a frame: lock the release and stop DirectShutter until return. */
    private void holdShutter()throws Exception{
        sequenceType.getMethod("setReleaseLock",boolean.class).invoke(sequence,true);
        galleryShutterResume=false;
        if(!directShutter.running()){galleryShutter=SHUTTER_HELD;event("gallery_shutter_held","direct_shutter=false");return;}
        galleryShutter=SHUTTER_STOPPING;final Object owner=cameraEx;
        stopDirectShutter(new Runnable(){public void run(){
            if(closed||closeAwaitingShutter||cameraEx!=owner||galleryShutter!=SHUTTER_STOPPING)return;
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
        if(!directShutter.running())startDirectShutter();
        sequenceType.getMethod("setReleaseLock",boolean.class).invoke(sequence,false);
        event("gallery_shutter_live","direct_shutter=true release_unlocked=true");
    }
    private void compareOriginal(boolean original){
        if(!reviewing||gate.state()!=PreJpegGate.State.READY||productHud==null)return;
        long begin=SystemClock.elapsedRealtime();
        if(closed||sourceReference==null||sourceReference.isRecycled()||lutReview==null||lutReview.isRecycled()){
            event("review_compare_skipped","closed="+closed+" reference="+(sourceReference!=null));return;}
        showingOriginal=original;review.setImageBitmap(original?sourceReference:lutReview);reviewHistogram(original?sourceReference:lutReview);
        productHud.setVisibility(View.VISIBLE);productHud.original=original;productHud.detail="";productHud.update();
        event("review_compare","role="+(original?"original":"graded")+" switch_ms="+(SystemClock.elapsedRealtime()-begin)+" jpeg_decode=false");
    }
    private void recordPair(){
        if(selectedLut==null||gradedFile==null||(paired()&&originalFile==null&&!originalHandedOff)||recordedPairShot==gate.shot())return;
        recordedPairShot=gate.shot();
        long shownAt=displayedAt>0?displayedAt:nextReadyAt;
        writeReceipt(originalFile,gradedFile,selectedLut,shotBase,Math.max(0,shownAt-pressAt),Math.max(0,nextReadyAt-pressAt));
    }
    private void writeReceipt(final File original,final File graded,final LutLibrary.Entry lut,final String base,final long display,final long ready){
        if(rawPaired())prepareLightroomLook(); // no live view since: start it now
        pendingReceipts++;
        work.post(new Runnable(){public void run(){try{
            long taken=ReviewLoader.capturedAt(original!=null?original:graded);
            if(rawPaired())writeLightroomSidecar(graded,lut,taken,base);
            final PhotoCatalog.Pair pair=new PhotoCatalog(ProductFiles.photos(),sd).save(original,graded,lut.name,lut.size,display,ready,taken);
            event("pair_catalogued","original="+original+" graded="+graded);
            ui.post(new Runnable(){public void run(){shotCatalogued(pair);}});
        }catch(final IOException e){event("catalog_failed",e.toString());ui.post(new Runnable(){public void run(){lastShotFile=null;if(!destroyed&&productHud!=null){productHud.detail=I18n.t("照片已保存在 DCIM；回看记录保存失败");productHud.update();}}});}
        finally{ui.post(new Runnable(){public void run(){receiptDone();}});}}});
    }
    private void receiptDone(){pendingReceipts--;maybeOpenGallery();if(stopAfterStore||exitAfterWrites)finishAfterWrites();exitProductProcess();}
    /** ＋RAW, once live view is up: makes the LUT's Lightroom look on a
     * low-priority thread, usually before the first shot needs it. */
    private void prepareLightroomLook(){
        if(lookWriter!=null||!productUi()||!rawPaired()||selectedLut==null||closed)return;
        final LutLibrary.Entry lut=selectedLut;
        lookWriter=java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory(){public Thread newThread(Runnable r){
            Thread t=new Thread(r,"lightroom-look");t.setDaemon(true);t.setPriority(Thread.MIN_PRIORITY);return t;}});
        lookWriter.execute(new Runnable(){public void run(){
            long begin=SystemClock.elapsedRealtime();
            try{File cached=lightroomLook(lut);event("lightroom_look_ready","file="+cached.getName()+" ms="+(SystemClock.elapsedRealtime()-begin));}
            catch(Throwable e){event("lightroom_look_failed",e.toString());}
        }});
    }
    private static File lightroomLook(LutLibrary.Entry lut)throws Exception{
        File cached=LightroomLook.cached(ProductFiles.looks(),lut.id,lut.name);
        return cached.isFile()&&cached.length()>0?cached:LightroomLook.prepare(ProductFiles.looks(),LutBinaryCache.compiled(lut),lut.id,lut.name);
    }
    /** Work thread, with the photo's receipt: notes that this photo needs a
     * sidecar (.XMP beside the same-numbered ARW), then lets the low-priority
     * thread write it. Nothing waits for that thread: when this process ends
     * first, the LUT library finishes the noted ones. A failure costs only
     * the sidecar, never the photo. */
    private void writeLightroomSidecar(final File graded,final LutLibrary.Entry lut,long taken,final String base){
        final LightroomPending pending=new LightroomPending(ProductFiles.looks(),sd);boolean noted=false;
        try{pending.add(graded,taken,lut.id,lut.name,base);noted=true;}
        catch(Throwable e){event("lightroom_note_failed","photo="+graded.getName()+" "+e);}
        final boolean retried=noted;
        try{lookWriter.execute(new Runnable(){public void run(){
            try{LightroomLook.place(lightroomLook(lut),graded,base);pending.done(graded);
                event("lightroom_sidecar","photo="+graded.getName()+" placed=true base="+base);}
            catch(Throwable e){event("lightroom_sidecar_failed","photo="+graded.getName()+" noted="+retried+" "+e);
                ui.post(new Runnable(){public void run(){if(!closed&&productHud!=null)productHud.showLiveHint(I18n.t("Lightroom 用的 XMP 还没写好，照片不受影响"));}});}
        }});}catch(RuntimeException e){event("lightroom_sidecar_deferred","photo="+graded.getName()+" noted="+noted+" "+e);}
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
            status=new TextView(this);status.setText(I18n.t("上次拍摄还没有结束。\n请返回 LUT 库，关机再开机后重试。"));setContentView(status);return;
        }
        setResult(Activity.RESULT_FIRST_USER,new android.content.Intent().putExtra("restart_capture",true).putExtra("lut_id",getIntent().getStringExtra("lut_id")));
        finish();
        ui.post(new Runnable(){public void run(){SupportDiagnostics.close();android.os.Process.killProcess(android.os.Process.myPid());}});
    }
    private void exitProductProcess(){
        // No camera handles or receipt writes may outlive the isolated process.
        // Finishing it makes the next entry satisfy the established fresh-JNI guard.
        if(productUi()&&closed&&!cleanupFailed&&pendingReceipts==0)priorSessionReleased=true;
        if(closed&&finishOnRelease!=null&&!destroyed&&(pendingReceipts==0||cleanupFailed)){
            Runnable completed=finishOnRelease;finishOnRelease=null;completed.run();
        }
        // After a failed release too: this process can do nothing more about it, and
        // its end lets the library go on (CaptureRecoveryFence).
        if(productUi()&&destroyed&&closed&&pendingReceipts==0){
            if(thread!=null)thread.quit();
            SupportDiagnostics.close();
            android.os.Process.killProcess(android.os.Process.myPid());
        }
    }
    private void startDirectShutter()throws Exception{
        cameraType.getMethod("startDirectShutter").invoke(cameraEx);
        directShutter.started();
    }
    private void stopDirectShutter(Runnable done)throws Exception{
        directShutter.stop(new DirectShutter.Stop(){public void request(final Runnable acknowledged)throws Exception{
            final Object owner=cameraEx;
            final String type="com.sony.scalar.hardware.CameraEx$DirectShutterStoppedCallback";
            Object callback=listener(type,new InvocationHandler(){public Object invoke(Object p,Method m,Object[] args){
                if(m.getDeclaringClass()==Object.class)return objectMethod(p,m,args);
                shutterAckDelivered=true;
                ui.post(new Runnable(){public void run(){if(!closed&&cameraEx==owner)acknowledged.run();}});
                return null;
            }});
            shutterAckDelivered=false;
            cameraType.getMethod("stopDirectShutter",Class.forName(type)).invoke(owner,callback);
        }},done);
    }

    /** Sony CameraEx delivers the stop acknowledgement on the looper that
     * opened it. Leave that looper free, as Sony's SpinalExecutor does. */
    private void beginShutterHandback(){
        closeAwaitingShutter=true;
        shutterStopStarted=SystemClock.elapsedRealtime();
        try{
            if(recoveryFence!=null)recoveryFence.acquire();
        }catch(IOException error){event("shutter_handback_error","fence "+error);}
        try{
            sequenceType.getMethod("setReleaseLock",boolean.class).invoke(sequence,true);
            ui.postDelayed(shutterStopTimeout,1000);
            stopDirectShutter(new Runnable(){public void run(){
                shutterStopEnded=SystemClock.elapsedRealtime();
                ui.removeCallbacks(shutterStopTimeout);
                close();
            }});
        }catch(Exception error){
            event("shutter_handback_error","stop "+cause(error));
            shutterStopTimeout.run();
        }
    }
    private long shutterStopStarted=-1, shutterStopEnded=-1;
    /** Set on the delivering thread before the acknowledgement is reposted. */
    private volatile boolean shutterAckDelivered;
    /** Sony's acknowledgement is queued on the looper that opened CameraEx
     * (this UI looper). Blocking here cannot run it, but can see it queued. */
    private ShutterAckWait.Probe shutterAckProbe(){
        final Object owner=cameraEx;
        if(owner==null)return null;
        try{
            Field field=null;
            for(Class<?> c=owner.getClass();c!=null&&field==null;c=c.getSuperclass())
                for(Field f:c.getDeclaredFields())if(Handler.class.isAssignableFrom(f.getType())&&f.getType().getName().endsWith("$EventHandler")){field=f;break;}
            if(field==null)return null;
            field.setAccessible(true);
            final Handler handler=(Handler)field.get(owner);
            if(handler==null||handler.getLooper()!=Looper.myLooper())return null;
            return new ShutterAckWait.Probe(){public boolean acknowledged(){
                return shutterAckDelivered||handler.hasMessages(ShutterAckWait.SONY_ACK_WHAT);
            }};
        }catch(Throwable error){event("shutter_handback_probe_error",cause(error).toString());return null;}
    }
    private static final ShutterAckWait.Clock UI_CLOCK=new ShutterAckWait.Clock(){
        public long now(){return SystemClock.elapsedRealtime();}
        public void sleep(long ms){SystemClock.sleep(ms);}
    };
    /** Power-off and standby pause this page and stop it about 0.2 s later;
     * Sony starts shutting the camera down once onStop returns (momo ILCE-7
     * beta.6: the acknowledgement arrived after onStop and the first CameraEx
     * call of close() never returned). A pending handback therefore finishes
     * before onPause returns, and at the latest inside onStop. MENU exit
     * still closes asynchronously before finish(), so it never waits here. */
    private void settleShutterHandback(String stage,boolean last){
        if(!closeAwaitingShutter||closed)return;
        long waitStart=SystemClock.elapsedRealtime();
        ShutterAckWait.Outcome outcome=ShutterAckWait.await(shutterAckProbe(),UI_CLOCK,shutterStopStarted<0?waitStart:shutterStopStarted,ShutterAckWait.BUDGET_MS);
        event("shutter_handback_sync","stage="+stage+" outcome="+outcome+" blocked_ms="+(SystemClock.elapsedRealtime()-waitStart)
            +" since_stop_ms="+(shutterStopStarted<0?-1:SystemClock.elapsedRealtime()-shutterStopStarted));
        if(outcome==ShutterAckWait.Outcome.ACKNOWLEDGED)shutterStopEnded=SystemClock.elapsedRealtime();
        ShutterAckWait.settle(outcome,directShutter,shutterStopTimeout,last);
    }
    private final Runnable shutterStopTimeout=new Runnable(){public void run(){
        if(closed)return;
        shutterStopTimedOut=true;
        shutterStopEnded=SystemClock.elapsedRealtime();
        close();
    }};
    private void handBackShutter(){
        boolean stopped=!directShutter.running(),unlocked=false;
        long unlockAt=SystemClock.elapsedRealtime();
        // Never unlock a still-live DirectShutter during cleanup.
        if(stopped)try{sequenceType.getMethod("setReleaseLock",boolean.class).invoke(sequence,false);unlocked=true;}
        catch(Exception error){event("shutter_handback_error","unlock "+cause(error));}
        // A stop Sony did not acknowledge within the limit keeps the release lock
        // but is no reason to refuse the next session: the two releases below
        // still run, and 18 of 18 field sessions that followed one in the same
        // boot opened the camera again and 8 took a photo (ILCE-7, 7M2, 7SM2, NEX-6).
        // From v0.12.3-beta.5 to v0.12.4-beta.3 it locked the library until a cold boot.
        event("shutter_handback","direct_shutter_was_running="+(shutterStopStarted>=0)+" stopped="+stopped
            +" release_unlocked="+unlocked+" wait_ms="+(shutterStopStarted<0?0:shutterStopEnded-shutterStopStarted)
            +" unlock_ms="+(SystemClock.elapsedRealtime()-unlockAt));
    }
    private boolean release(Object value){
        if(value==null)return true;
        try{
            Method valid=value.getClass().getMethod("isValid");
            if(((Boolean)valid.invoke(value)).booleanValue())value.getClass().getMethod("release").invoke(value);
            return true;
        }catch(Throwable e){
            cleanupFailed=true;event("release_error",cause(e).toString());
            return false;
        }
    }
    /** Sony's APS-C crop keys, when this body exposes any (older A7 bodies may not). */
    private static String apscParameters(Camera.Parameters p){
        StringBuilder out=new StringBuilder();String flat=p.flatten();
        if(flat!=null)for(String pair:flat.split(";"))if(pair.toLowerCase(java.util.Locale.US).contains("apsc")){if(out.length()>0)out.append(',');out.append(pair);}
        return out.length()==0?"none":out.toString();
    }
    private static String zoomValues(Camera.Parameters p){StringBuilder s=new StringBuilder();
        for(String key:ZOOM_KEYS)s.append(key).append('=').append(p.get(key)).append(' ');
        return s.append("zoom=").append(p.get("zoom")).toString();}
    private boolean canClose(){
        return !workerActive&&!storeRpcActive&&!gate.busy()&&(storeCompletion==null||!storeCompletion.pending());
    }
    private void close(){
        if(closed)return;
        stopZoomNow(SystemClock.uptimeMillis());
        if(!canClose())return;
        if(sequence!=null&&directShutter.running()&&!shutterStopTimedOut){
            if(!closeAwaitingShutter)beginShutterHandback();
            return;
        }
        if(productUi()){recordPair();recordQueued(queued,true);}
        closed=true;closeAwaitingShutter=false;cachedShotParameters=null;liveView.reset();ui.removeCallbacks(liveViewCheck);ui.removeCallbacks(shutterStopTimeout);ui.removeCallbacks(storeWatchdog);
        if(storeObserverThread!=null)storeObserverThread.quit();
        if(recoveryDetached&&review!=null)review.stopDisplayTracking();
        ui.removeCallbacks(retrySurface);surfaceWaitStarted=-1;
        if(storeCompletion!=null)storeCompletion.cancel();
        if(storeIndex!=null){storeIndex.close();storeIndex=null;}
        if(storeEvents!=null)try{storeEvents.close();storeEvents=null;}catch(Exception e){event("store_listener_close_error",cause(e).toString());}
        if(productHud!=null){productHud.endDeveloping();productHud.finishMotion();productHud.logMotion();}
        ui.removeCallbacks(histogramSync);
        if(liveHistogram!=null){liveHistogram.close();liveHistogram=null;}
        if(telemetry!=null){telemetry.close();telemetry=null;}
        if(zoomTelemetry!=null){zoomTelemetry.close();zoomTelemetry=null;}
        if(focusMagnifier!=null){focusMagnifier.close();focusMagnifier=null;}
        ui.removeCallbacks(syncFocusMode);
        if(focusModeWatch!=null){focusModeWatch.close();focusModeWatch=null;}
        if(focusNotifications!=null){focusNotifications.close();focusNotifications=null;}
        release(retainedImage);retainedImage=null;
        if(filter!=null)try{filter.getClass().getMethod("release").invoke(filter);}catch(Throwable e){cleanupFailed=true;event("filter_release_error",cause(e).toString());}filter=null;
        for(Object value:new Object[]{sequence,cameraEx})if(value!=null){
            if(value==cameraEx&&exposure!=null){
                ui.removeCallbacks(syncDial);ui.removeCallbacks(applySelection);ui.removeCallbacks(unfiredPress);ui.removeCallbacks(saveLeftSettings);
                unregisterModeDial();
                if(exposure.hasEvDial()){
                    CameraInputs.EvStatus status=CameraInputs.evStatus();
                    Integer position=status==null?null:status.position();
                    if(position!=null&&exposure.followEvDial(position.intValue())&&controls!=null)controls.cancelPending();
                }
                if(controls!=null)controls.flushEvOnClose();
                saveControlMemory();controls=null;zoomControl=null;
                controlDriver.beginRestore();
                boolean modeChanged=exposure.sceneMayHaveChanged();
                Map<String,String> nativeFocus=focus==null?null:focus.original(),leftExposure=null;
                boolean focusRestored=true,exposureRestored=true;
                if(focus!=null)try{focus.close(modeChanged);event("focus_restored","original settings readback matched");}
                catch(Exception e){focusRestored=false;event("focus_restore_error",cause(e).toString());}
                focus=null;
                // Metering and ISO AUTO limits go back while the camera is
                // still in P/A/S/M: the exposure restore may leave it in a
                // mode (intelligent auto) that refuses these writes.
                boolean optionsRestored=true;Map<String,String> nativeOptions=null;
                if(exposureOptions!=null){
                    try{exposureOptions.close(modeChanged);event("exposure_options_restored","original settings readback matched");}
                    catch(Exception e){optionsRestored=false;event("exposure_options_restore_error",cause(e).toString());}
                    nativeOptions=exposureOptions.original();
                }
                exposureOptions=null;
                // Restore 拍摄底色 while still in P/A/S/M: style, details, then effect.
                if(captureBase!=null){
                    try{
                        if(captureBase.owned()){
                            captureBase.close(modeChanged);
                            event("capture_base_restored","original settings readback matched");
                        }
                    }catch(Exception e){event("capture_base_restore_error",cause(e).toString());}
                }
                captureBase=null;
                boolean kelvinRestored=true,kelvinSelected=false;
                if(wbKelvin!=null)try{kelvinSelected=wbKelvin.restoreSlot();}
                catch(Exception e){kelvinRestored=false;event("wb_kelvin_restore_error",cause(e).toString());}
                try{exposure.close(kelvinSelected||!kelvinRestored);event("exposure_restored","original settings readback matched");}
                catch(Exception e){exposureRestored=false;event("exposure_restore_error",cause(e).toString());
                    try{leftExposure=exposure.left();}catch(Exception error){event("native_settings_error","read "+cause(error));}}
                // After close: a native value first seen while restoring counts.
                Map<String,String> nativeExposure=exposure.original();
                boolean verifyShift=modeChanged||kelvinSelected||!kelvinRestored||exposure.whiteBalanceMayHaveChanged()
                    ||(wbKelvin!=null&&wbKelvin.changedNative());
                exposure=null;
                // After the exposure restore put the native preset back: the
                // shift restores each preset it changed, that preset last.
                boolean shiftRestored=true;Map<String,String> nativeShift=null,leftShift=null;
                if(wbShift!=null&&wbShift.available()){
                    try{wbShift.close(verifyShift);event("wb_shift_restored","original settings readback matched");}
                    catch(Exception e){shiftRestored=false;event("wb_shift_restore_error",cause(e).toString());}
                    nativeShift=wbShift.original();leftShift=wbShift.left();
                }
                wbShift=null;
                if(wbKelvin!=null&&kelvinRestored&&exposureRestored&&shiftRestored)try{wbKelvin.finishRestore();}
                catch(Exception e){event("wb_kelvin_restore_error",cause(e).toString());}
                wbKelvin=null;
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
                captureParameters.beginRestore();
                captureSetup.close();
                if(captureSetup.restoredQuality())event("quality_restored","original JPEG readback matched");
                captureSetup=null;event("capture_settings_restored","capture format verified on close");
            }catch(Exception e){event("capture_settings_restore_error",cause(e).toString());}
            if(value==sequence)handBackShutter();
            try{
            event("release_begin",value.getClass().getName());value.getClass().getMethod("release").invoke(value);event("release_done",value.getClass().getName());
            }catch(Throwable e){cleanupFailed=true;event("close_error",cause(e).toString());}
        }
        sequence=null;cameraEx=null;camera=null;
        if(lutCache!=0){Native.releaseDeviceLut(lutCache);lutCache=0;}
        if(lutReview!=null){if(review!=null)review.setImageBitmap(null);lutReview.recycle();lutReview=null;}
        clearOriginalReview();
        if(sourceReference!=null){sourceReference.recycle();sourceReference=null;}
        if(lookWriter!=null)lookWriter.shutdown(); // queued sidecars still finish; the thread then ends
        event("closed","journal_write_ms="+journalWriteMs());closeJournal();if(destroyed&&thread!=null&&pendingReceipts==0)thread.quit();
        if(recoveryFence!=null)try{
            if(cleanupFailed)recoveryFence.acquire();else recoveryFence.released();
        }catch(IOException error){cleanupFailed=true;android.util.Log.w("SonyPreJpeg","recovery_fence_retained",error);}
        exitProductProcess();
    }
    @Override protected void onResume(){super.onResume();active=true;
        if(closeAwaitingShutter){
            if(productUi()&&finishOnRelease==null&&startupFailure==null)finishCapture();
            return;
        }
        if(recoveryDetached&&storeCompletion!=null&&storeCompletion.pending()){showStoreRecovery();return;}
        // Closed while paused (standby, power switch): close() only succeeds when
        // idle, so unless the session had failed this is a normal end. Without a
        // result the library showed 拍摄会话意外结束 after a power cycle on
        // ILCE-7R 3.20, which resumed this page instead of opening the library
        // (NAS a7r1 report, beta.3: the session had logged closed at 480.6 s).
        if(closed&&startupFailure==null){if(gate.state()!=PreJpegGate.State.FAILED)setResult(RESULT_OK);finish();return;}
        if(closed&&startupFailure!=null){
            if(review!=null)try{review.startDisplayTracking();review.showGraphicsOutput();}
            catch(Exception e){android.util.Log.e("SonyPreJpeg","error_display_resume_failed",e);}
            return;
        }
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
        event("activity_"+stage,"finishing="+isFinishing()+" state="+gate.state()+" closed="+closed+" store_pending="+(storeCompletion!=null&&storeCompletion.pending())+" receipts="+pendingReceipts);
    }
    @Override protected void onStop(){
        if(productUi()){lifecycle("stop");settleShutterHandback("stop",true);}
        super.onStop();
    }
    @Override protected void onPause(){
        if(productUi())lifecycle("pause");
        if(productUi()&&storeCompletion!=null&&storeCompletion.pending()){
            storeCompletion.requestStop();stopAfterStore=true;recoveryDetached=true;
        }
        if(gallery!=null)gallery.pause();
        if(productHud!=null)productHud.finishMotion(); // no frame timer survives a pause
        active=false;ui.removeCallbacks(exitRetry);ui.removeCallbacks(applySelection);ui.removeCallbacks(retrySurface);surfaceWaitStarted=-1;ui.removeCallbacks(hideReviewStatus);ui.removeCallbacks(processingTick);ui.removeCallbacks(gradingTick);ui.removeCallbacks(restoreGraphics);if(review!=null&&!recoveryDetached)review.stopDisplayTracking();close();
        if(productUi())settleShutterHandback("pause",false);
        super.onPause();}
    @Override protected void onDestroy(){if(productUi())lifecycle("destroy");destroyed=true;closeGallery();close();if(closed&&thread!=null&&pendingReceipts==0)thread.quit();
        if(Thread.getDefaultUncaughtExceptionHandler()==exceptionHandler)Thread.setDefaultUncaughtExceptionHandler(previousExceptionHandler);
        super.onDestroy();exitProductProcess();}
    @Override public void onBackPressed(){
        // A shot in progress or a background write finishes first; an overdue
        // store keeps the recovery path below.
        if(queuedStores&&(writing()||workerActive||gate.busy())&&storeCompletion!=null
                &&!storeCompletion.overdue(storeCompletion.token(),SystemClock.elapsedRealtime())){
            if(!exitAfterWrites)event("exit_requested","writing="+writing()+" busy="+(workerActive||gate.busy()));
            exitAfterWrites=true;
            if(productHud!=null&&!workerActive&&!gate.busy()){productHud.hideLiveHint();productHud.mode="error";productHud.detail=I18n.t("正在写入照片");
                productHud.progress=I18n.t("写完后自动返回 LUT 库。");productHud.footer=I18n.t("请保持相机开机");productHud.update();}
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
            if(productHud!=null){productHud.mode="error";productHud.detail=I18n.t("正在结束此次拍摄");
                productHud.progress=I18n.t("正在确认已提交照片的保存。\n确认后返回 LUT 库。");productHud.footer=I18n.t("请保持相机开机");productHud.update();}
            return;
        }
        if(!workerActive&&!gate.busy())finishCapture();
    }
    private void finishCapture(){
        if(!productUi()||closed){
            if(startupFailure==null&&gate.state()!=PreJpegGate.State.FAILED)setDoneResult();
            finish();return;
        }
        if(finishOnRelease!=null)return;
        exitAfterWrites=true;
        finishOnRelease=new Runnable(){public void run(){
            if(startupFailure==null&&gate.state()!=PreJpegGate.State.FAILED)setDoneResult();
            event("capture_finish","menu_elapsed_ms="+menuElapsed());
            finish();
        }};
        ui.removeCallbacks(applySelection);
        if(page==null||!active){close();return;}
        // Start close after the acknowledgment was drawn. A short fallback
        // covers a detached or obscured surface which never gets drawn.
        final Runnable closeNow=new Runnable(){public void run(){close();}};
        TextView feedback=new TextView(this){
            private boolean drawn;
            @Override protected void onDraw(Canvas canvas){
                super.onDraw(canvas);
                if(drawn)return;
                drawn=true;event("capture_exit_drawn","menu_elapsed_ms="+menuElapsed());
                ui.removeCallbacks(closeNow);ui.post(closeNow);
            }
        };
        feedback.setText(exitApp?I18n.t("正在退出应用…"):I18n.t("正在返回 LUT 库…"));
        feedback.setTextColor(Color.WHITE);feedback.setTextSize(UiText.size(17));
        feedback.setBackgroundColor(0xe0191b20);
        feedback.setPadding(12,6,12,6);
        page.addView(feedback,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        ui.postDelayed(closeNow,80);
    }
    private long menuElapsed(){return menuExitAt<0?-1:SystemClock.uptimeMillis()-menuExitAt;}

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
        if(!closed&&active&&gate.shot()==0&&gate.state()!=PreJpegGate.State.FAILED)
            failure("preview_surface_lost",new IOException("preview surface lost after camera open"));
        close();
    }}
    @Override public boolean dispatchKeyEvent(KeyEvent e){int key=e.getKeyCode(),scan=e.getScanCode();
        if(productUi()&&(finishOnRelease!=null||closeAwaitingShutter))return true;
        String shutterEdge=ShutterKeyTrace.edge(key,scan,e.getAction()==KeyEvent.ACTION_DOWN,e.getRepeatCount());
        if("S1_DOWN".equals(shutterEdge))halfPressHeld=true;else if("S1_UP".equals(shutterEdge))halfPressHeld=false;
        // Live view only, bounded, read-only: never changes how S1/S2 act.
        if(productUi()&&!closed&&gallery==null&&shutterKeys!=null)
            shutterKeys.key(key,scan,e.getAction()==KeyEvent.ACTION_DOWN,e.getRepeatCount(),SystemClock.uptimeMillis(),
                String.valueOf(gate.state()),String.valueOf(focusFeedback.state()));
        // The shutter comes first: a half or full press lands every overlay
        // animation and removes its frame timer before anything else runs.
        if(productHud!=null&&(UiKeys.shutter(e)||key==KeyEvent.KEYCODE_FOCUS)){productHud.finishMotion();if(gallery!=null)gallery.finishMotion();}
        // A lever still driving the lens stops on the next unrelated press:
        // the lever's own 645 release can be lost when a key follows quickly.
        if(productUi()&&zoomControl!=null&&zoomControl.running()&&e.getAction()==KeyEvent.ACTION_DOWN
                &&UiKeys.key(e)!=UiKeys.BACK&&!UiKeys.exit(e)
                &&ZoomControl.key(scan)==ZoomControl.NONE&&ZoomControl.key(key)==ZoomControl.NONE)
            stopZoomNow(SystemClock.uptimeMillis());
        int modeKey=productUi()?UiKeys.modeKey(e):0;
        if(modeKey!=0){
            // Consume Sony's mode keys before the framework can leave the app.
            if(e.getAction()==KeyEvent.ACTION_DOWN){
                ManualExposure.Mode requested=ControlLayout.selectionMode(modeKey);
                if(requested!=null){
                    if(e.getRepeatCount()==0&&controlsAdjustable())controls.selectMode(requested);
                }else if(modeKey!=ControlLayout.MODE_CHANGE){
                    event("mode_dial_key","key="+key+" scan="+scan);
                    dialMoved(modeKey);
                }
            }
            return true;
        }
        // Leaving (e.g. the playback handoff): the camera, review bitmaps and
        // controls are already released. Keys queued while close() ran must not
        // reach them. Error pages close without finishing and keep their keys.
        if(productUi()&&closed&&isFinishing()){
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)event("key_after_close","key="+key+" scan="+scan);
            return true;
        }
        if(productUi()&&focus!=null&&focus.modeDial()&&(CameraInputs.focusDialKey(scan)||CameraInputs.focusDialKey(key))){
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
                event("focus_dial_key","key="+key+" scan="+scan);
                if(focusMagnifier!=null)focusMagnifier.stop("focus_dial");
                focusDialMoved=true;focusDialPosition=CameraInputs.focusDialKey(scan)?scan:key;
                focusModeMoved();
            }
            return true;
        }
        if(productUi()&&controls!=null&&exposure.hasEvDial()&&(scan==CameraInputs.EV_DIAL||key==CameraInputs.EV_DIAL)){
            if(e.getAction()==KeyEvent.ACTION_DOWN){
                CameraInputs.EvStatus status=CameraInputs.evStatus();
                Integer position=status==null?null:status.position();
                if(position!=null)controls.evDialMoved(position.intValue());
            }
            return true;
        }
        if(productUi()&&gallery!=null){
            boolean press=e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0&&(UiKeys.shutter(e)||key==KeyEvent.KEYCODE_FOCUS);
            if(!press||gallery.deleting())return gallery.dispatchKey(e)||super.dispatchKeyEvent(e);
            // This press leaves history and restarts DirectShutter for the next press.
            event("gallery_shutter_key","key="+key+" scan="+scan+" read_in_flight="+gallery.reading());
            gallery.leave(true);
            return true;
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
                    if((controls==null||!controls.panelOpen())&&controlsAdjustable()){
                        if(focusMagnifier!=null&&focusMagnifier.active())focusMagnifier.stop("zoom");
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
        if(productUi()&&focusMagnifier!=null&&focusMagnifier.active()){
            // Both edges, as Sony's MfAssistKeyHandler: framing comes back.
            if("S1_DOWN".equals(shutterEdge))focusMagnifier.stop("shutter_s1");
            else if("S1_UP".equals(shutterEdge))focusMagnifier.stop("s1_up");
        }
        if(productUi()&&controls!=null&&e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0
                &&(UiKeys.shutter(e)||key==KeyEvent.KEYCODE_FOCUS)&&(controls.panelOpen()||controls.writePending())){
            // The highlighted value goes to the camera before the press is handled.
            controls.shutter(controlsAdjustable());
        }
        if(key==518||scan==518||key==KeyEvent.KEYCODE_CAMERA){
            // A held button may still be waiting for focus; judge the press only once it is released.
            if(e.getAction()==KeyEvent.ACTION_UP){fullPressHeld=false;watchUnfiredPress();}
            else if(e.getRepeatCount()==0){fullPressHeld=true;ui.removeCallbacks(unfiredPress);}
        }
        if(productUi()&&gate.state()!=PreJpegGate.State.READY
                &&(UiKeys.shutter(e)||key==KeyEvent.KEYCODE_FOCUS||key==772||scan==772||key==774||scan==774))return true;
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
                    if(controlsAdjustable())controls.rotate(rotary,UiKeys.rotaryDirection(e));
                    else event("control_ignored","rotary="+rotary+" gate="+gate.state());
                }
                return true;
            }
            if(!reviewing&&controls!=null&&!controls.panelOpen()&&UiKeyActions.fn(key,scan))action=UiKeyActions.FN;
            if(action==UiKeys.BACK&&e.getAction()==KeyEvent.ACTION_UP&&consumeBackRelease){consumeBackRelease=false;return true;}
            if(!reviewing&&focusMagnifier!=null&&focusMagnifier.active()&&(controls==null||!controls.panelOpen())){
                if(action==UiKeys.BACK||key==KeyEvent.KEYCODE_BACK||key==KeyEvent.KEYCODE_MENU||scan==514){
                    if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
                        consumeBackRelease=true;
                        focusMagnifier.stop("menu");
                    }
                    return true;
                }
                if(action==UiKeys.OK){
                    if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)focusMagnifier.cycleLevel();
                    return true;
                }
                if(action==UiKeys.UP||action==UiKeys.DOWN||action==UiKeys.LEFT||action==UiKeys.RIGHT){
                    if(e.getAction()==KeyEvent.ACTION_DOWN){
                        int dx=action==UiKeys.LEFT?-1:action==UiKeys.RIGHT?1:0;
                        int dy=action==UiKeys.UP?-1:action==UiKeys.DOWN?1:0;
                        focusMagnifier.pan(dx,dy);
                    }
                    return true;
                }
                if(action==UiKeyActions.FN&&e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)
                    focusMagnifier.stop("fn");
            }
            if(controls!=null&&controls.panelOpen()&&action!=UiKeys.NONE){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&(e.getRepeatCount()==0||controls.repeats(action))){
                    // MENU closes the list; its release must not also leave the viewfinder.
                    if(action==UiKeys.BACK)consumeBackRelease=true;
                    if(controlsAdjustable())controls.press(action,e.getRepeatCount()>0);else controls.closePanel();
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
            if(action==UiKeys.LEFT||action==UiKeys.RIGHT||action==UiKeys.OK||action==UiKeys.DOWN||action==UiKeyActions.FN){
                if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0&&controls!=null){
                    if(controlsAdjustable())controls.press(action);
                    else event("control_ignored","action="+action+" gate="+gate.state());
                }
                return true;
            }
        }
        if(key==KeyEvent.KEYCODE_BACK||key==KeyEvent.KEYCODE_MENU||scan==514){
            if(productUi()&&e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
                menuDownAt=e.getEventTime();
                event("capture_menu_down","key="+key+" scan="+scan+" dispatch_ms="+(SystemClock.uptimeMillis()-menuDownAt));
            }
            if(e.getAction()==KeyEvent.ACTION_UP){
                menuExitAt=menuDownAt<0?e.getDownTime():menuDownAt;
                menuDownAt=-1;
                event("capture_menu_up","menu_elapsed_ms="+menuElapsed());
                onBackPressed();
            }
            return true;
        }
        boolean shutter=scan==516||scan==517||scan==518||key==516||key==517||key==518||key==KeyEvent.KEYCODE_CAMERA;
        if(shutter){
            if(e.getAction()==KeyEvent.ACTION_UP)return super.dispatchKeyEvent(e);
            if(gate.state()!=PreJpegGate.State.READY)return true;
            // Any shutter key ends the camera's own picture review.
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)liveView.halfPressed(SystemClock.elapsedRealtime());
            if(continuous)showViewfinder();
            if(productHud!=null)productHud.hideLiveHint();
            checkLiveView(true);
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0&&(scan==518||key==518||key==KeyEvent.KEYCODE_CAMERA))arm("physical_full_press");
        }
        return super.dispatchKeyEvent(e);
    }
}

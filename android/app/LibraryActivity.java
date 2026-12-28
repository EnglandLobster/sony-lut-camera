package io.github.englandlobster.lutcamera;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.*;
import android.view.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/** Product entry point. File and preview work stay off the UI thread. */
public final class LibraryActivity extends Activity {
    private static final int CAPTURE_REQUEST=1,GALLERY_REQUEST=2;
    private final Handler ui=new Handler();
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private CameraPage page;private LutLibrary library;private PhotoCatalog catalog;private LutPreview previews;
    private List<LutLibrary.Entry> luts=new ArrayList<LutLibrary.Entry>();
    private List<PhotoCatalog.Pair> photos=new ArrayList<PhotoCatalog.Pair>();
    private List<File> imports=new ArrayList<File>();private List<String> importResults=new ArrayList<String>();
    /** Names (and folder) of the last scan the camera lists but cannot open. */
    private List<String> closedNames=new ArrayList<String>();private String closedFolder;
    private final LutLibrary.Verifier verifier=new LutLibrary.Verifier(){public int inspect(File file,String contentId)throws Exception{return LutBinaryCache.inspect(file,contentId);}};
    private final PreviewRequest previewRequests=new PreviewRequest();
    private String mode="loading",previous="library",notice="",previewId="",importFocusId,optionsFocus;private int selection;private boolean busy,destroyed,importDone;
    private String diagnosticExport="";
    private boolean displayStarted,exiting;private String selectedId;
    private LutLibrary.Entry deleteEntry;
    private boolean capturePending,captureAway;
    private final Set<String> builtinIds=new HashSet<String>();private String defaultId;
    /** Library filters (left column of the home screen): built-in catalog
     * groups, favourites and recently used LUTs from LutCollections. */
    private final Map<String,String> builtinGroups=new LinkedHashMap<String,String>();
    private LutCollections collections;
    private LutCategories categories=new LutCategories(new ArrayList<LutLibrary.Entry>(),builtinGroups,new ArrayList<String>(),new ArrayList<String>());
    /** Home screen focus: category sidebar / LUT list (Scheme C). */
    private final LibraryHome home=new LibraryHome(categories);
    private SonyAppPolicy.ExitRequest exitRequest;
    private final Runnable exitTimeout=new Runnable(){public void run(){
        if(!destroyed&&exiting&&displayStarted){
            if(exitRequest!=null)exitRequest.cancel();
            exiting=false;android.util.Log.e("LutUI","native_exit_not_acknowledged");
            page.busy=false;
            showExitFailure(I18n.t("相机未响应退出请求，可重试或打开测试连接。"));
        }
    }};
    private long createdAt,fontMs;
    @Override public void onCreate(Bundle state){super.onCreate(state);createdAt=SystemClock.elapsedRealtime();LightroomLook.temporary=".TL~";
        if(state!=null){capturePending=state.getBoolean("capture_pending");captureAway=state.getBoolean("capture_away");}
        try{UiFont.get(this);fontMs=SystemClock.elapsedRealtime()-createdAt;}catch(RuntimeException e){android.util.Log.e("LutLibrary","font_failed",e);android.widget.TextView error=new android.widget.TextView(this);error.setText("Font could not load. Please update LUT Camera.\nMENU: Exit");setContentView(error);return;}
        UiText.use(textSize());page=new CameraPage(this);setContentView(page);
        dropFilterOnlyFormat("home");
        page.motion(motionEnabled());
        // Test switch: am start … --ez motion_probe true logs onDraw allocations per animation.
        if(getIntent().getBooleanExtra("motion_probe",false))page.probeAllocations();
        page.tap=new CameraPage.Tap(){public void select(int row){selection=row;render();action();}};
        page.homeTap=new CameraPage.HomeTap(){
            public void category(int row){if(!busy&&mode.equals("library"))homeResult(home.tapCategory(row));}
            public void lut(int row){if(!busy&&mode.equals("library"))homeResult(home.tapLut(row));}
            public void preview(){if(!busy&&mode.equals("library"))homeResult(home.tapPreview());}
            public void action(int row){if(!busy&&mode.equals("library"))homeResult(home.tapAction(row));}
        };
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);initializeLibrary();
    }
    private void initializeLibrary(){
        previewRequests.next();previewId="";if(page!=null)page.clearPreview();if(previews!=null){previews.clear();previews=null;}
        mode="loading";runTask(I18n.t("正在打开 LUT 库"),new Task(){public void run()throws Exception{
            long t0=SystemClock.elapsedRealtime();
            // Before anything below creates the library folder: it tells an
            // earlier version's card from a new user's.
            language=UiLanguage.decide(LibraryActivity.this);I18n.use(language.language);
            openSettingsCopy();
            previews=new LutPreview(LibraryActivity.this);long t1=SystemClock.elapsedRealtime();
            library=new LutLibrary(ProductFiles.library());catalog=new PhotoCatalog(ProductFiles.photos(),Environment.getExternalStorageDirectory());long t2=SystemClock.elapsedRealtime();
            library.retireBuiltinSamples(ProductFiles.builtins());long t3=SystemClock.elapsedRealtime();
            try{library.purgeDeleted();}catch(IOException e){android.util.Log.w("LutLibrary","deleted_entry_cleanup_pending",e);}
            long t4=SystemClock.elapsedRealtime();
            builtinIds.clear();builtinGroups.clear();defaultId=null;
            for(BuiltinLuts.Entry entry:BuiltinLuts.read(getAssets().open("CATALOG.JSN"))){String id=installBuiltin(entry);builtinIds.add(id);builtinGroups.put(id,entry.group);if(entry.selected)defaultId=id;}
            long t5=SystemClock.elapsedRealtime();
            selectedId=library.selectedId();if(library.find(selectedId)==null)selectedId=defaultId;luts=library.entries();
            // Favourites and recent LUTs are read here, off the UI thread;
            // ids of LUTs deleted elsewhere drop out of both lists.
            collections=new LutCollections(library);
            try{collections.prune(ids(luts));}catch(IOException e){android.util.Log.w("LutLibrary","collections_prune_failed",e);}
            long t6=SystemClock.elapsedRealtime();
            // Templates of deleted LUTs go; those a waiting photo needs stay.
            pruneLightroom();
            SupportDiagnostics.event("library_open","luts="+luts.size()+" since_create_ms="+(t0-createdAt)+" font_ms="+fontMs+" reference_ms="+(t1-t0)+" open_ms="+(t2-t1)
                +" retire_ms="+(t3-t2)+" purge_ms="+(t4-t3)+" builtins_ms="+(t5-t4)+" select_ms="+(t6-t5)+" total_ms="+(t6-t0));
        }},new Runnable(){public void run(){openRetried=false;
            finishLightroom();
            // Restored settings (openSettingsCopy) count from the first page on.
            page.motion(motionEnabled());UiText.use(textSize());
            if(language.ask){pickLanguage();return;}
            libraryOpened();}});
    }
    private LanguageChoice language;
    private void pruneLightroom(){
        Set<String> keep=lightroom().keys();for(LutLibrary.Entry e:luts)keep.add(LightroomLook.key(e.id,e.name));
        LightroomLook.prune(ProductFiles.looks(),keep);
    }
    private static LightroomPending lightroom(){return new LightroomPending(ProductFiles.looks(),Environment.getExternalStorageDirectory());}
    private int finishLightroom(final LutLibrary lib,String only){
        return lightroom().finish(new LightroomPending.Tables(){public File compiled(String id)throws Exception{LutLibrary.Entry e=lib.find(id);return e==null?null:LutBinaryCache.compiled(e);}},
            new LightroomPending.Times(){public long taken(File photo){return ReviewLoader.capturedAt(photo);}},only,
            new LightroomPending.Log(){public void log(String name,String detail){SupportDiagnostics.event(name,detail);}});
    }
    /** ＋RAW: writes the Lightroom sidecars the capture process had no time
     * for. Off the library's own queue, so LUT previews never wait for it. */
    private void finishLightroom(){
        final LutLibrary lib=library;if(lib==null)return;
        Thread t=new Thread("lightroom-pending"){public void run(){
            try{if(lib.current())finishLightroom(lib,null);}catch(Throwable e){SupportDiagnostics.event("lightroom_pending_failed",e.toString());}
        }};
        t.setDaemon(true);t.setPriority(Thread.MIN_PRIORITY);t.start();
    }
    private void libraryOpened(){mode="library";refreshCategories();home.open(categories,selectedId);render();requestPreview();
        if(reopenNotice){reopenNotice=false;showNotice(I18n.t("LUT 库已重新打开"),I18n.t("存储卡已更换或格式化，刚才的操作没有完成。内置 LUT 已恢复，请重新选择后再试。"));}
        if(showingCaptureRecovery)requireReleasedCapture();
    }
    /** A new user who has not chosen yet: the language page before the library. */
    private void pickLanguage(){
        mode="language";selection=Math.max(0,java.util.Arrays.asList(I18n.CHOICES).indexOf(I18n.current()));
        SupportDiagnostics.event("ui_language_page","current="+I18n.current());render();
    }
    private void chooseLanguage(String value){
        boolean saved=UiLanguage.save(this,value);I18n.use(value);
        SupportDiagnostics.event("ui_language","value="+value+" first_start=true saved="+saved);
        libraryOpened();
        if(!saved)showNotice(I18n.t("设置未保存"),I18n.t("请检查后重试。"));
    }
    /** Shows why the library reopened once it is open again. */
    private boolean reopenNotice;
    /** A real card change found while the library was opening reopens it
     * once; the notice says so only after that open succeeded. */
    private boolean openRetried;
    /** The card was formatted or replaced while this activity stayed alive:
     * Sony resumes the old LibraryActivity (onResume, no onCreate) after the
     * user formats the card in the native menu or swaps it. The cached list,
     * choice, favourites and photo receipts belong to the old card, so the
     * library opens again from the card (folders, built-in LUTs, lists). */
    private void reopenLibrary(String origin,boolean notify){
        SupportDiagnostics.restoreSd();
        String evidence=library==null?"none":library.evidence();
        SupportDiagnostics.event("library_reopen","reason=card_changed origin="+origin+" mode="+mode+" "+evidence);
        android.util.Log.w("LutLibrary","library_reopen reason=card_changed origin="+origin+" "+evidence);
        reopenNotice=notify;deleteEntry=null;importFocusId=null;
        imports=new ArrayList<File>();importResults=new ArrayList<String>();closedNames=new ArrayList<String>();closedFolder=null;photos=new ArrayList<PhotoCatalog.Pair>();
        initializeLibrary();
    }
    private String installBuiltin(BuiltinLuts.Entry item)throws Exception{
        LutLibrary.Entry existing=library.find(item.sha256);
        if(existing!=null){if(existing.size!=item.grid)throw new IOException(I18n.t("内置 LUT 阶数不符"));return existing.id;}
        File builtins=ProductFiles.builtins();LutLibrary.ensureDirectory(builtins);
        File input=Assets.extract(new File(getApplicationInfo().sourceDir),item.asset,builtins);
        LutLibrary.Entry entry=library.importFile(input,item.name,item.source,verifier).entry;
        if(!entry.id.equals(item.sha256)||entry.size!=item.grid)throw new IOException(I18n.t("内置 LUT 与内容清单不符"));return entry.id;
    }
    private static List<String> ids(List<LutLibrary.Entry> entries){List<String> ids=new ArrayList<String>();for(LutLibrary.Entry e:entries)ids.add(e.id);return ids;}
    /** Rebuilds the filters from the library and lists in memory. */
    private void refreshCategories(){
        List<String> none=new ArrayList<String>();
        categories=new LutCategories(luts,builtinGroups,collections==null?none:collections.favorites(),collections==null?none:collections.recent());
        home.fixed(builtinIds);
    }
    /** New filters for the home screen. The category stays while it has
     * LUTs, else 全部 (its last LUT removed or unfavourited); keepId stays
     * highlighted when it is still listed, else the row position is kept. */
    private void rebuildHome(String keepId){refreshCategories();home.update(categories,selectedId,keepId);}
    /** The LUT that MENU actions apply to: the highlighted LUT, or the
     * current LUT when the list is empty. */
    private LutLibrary.Entry highlighted(){
        LutLibrary.Entry entry=home.highlighted();if(entry!=null)return entry;
        for(LutLibrary.Entry e:luts)if(e.id.equals(selectedId))return e;
        return luts.isEmpty()?null:luts.get(0);
    }
    /** Applies a LibraryHome key/dial/tap result on the home screen. */
    private void homeResult(int result){
        if(result==LibraryHome.CAPTURE){LutLibrary.Entry entry=home.highlighted();if(entry!=null)startCapture(entry);return;}
        // The highlighted LUT's actions (→): favourite, plus delete for imports.
        if(result==LibraryHome.FAVORITE){toggleFavorite();return;}
        if(result==LibraryHome.DELETE){deleteRequest();return;}
        if(result!=LibraryHome.MOVED)return;
        if(!home.group().equals(groupShown))SupportDiagnostics.event("lut_group","group="+home.group()+" luts="+home.shown().size());
        render();requestPreview();
    }
    /** The category last drawn, to log group switches once. */
    private String groupShown;
    private void toggleFavorite(){
        final LutLibrary.Entry entry=highlighted();if(entry==null||collections==null)return;
        if(busy)return;
        // A small list file: the home screen stays up (no 处理中 page) while
        // it is written off the UI thread; keys wait for it.
        busy=true;page.busy=true;
        io.execute(new Runnable(){public void run(){
            try{
                boolean now=collections.toggleFavorite(entry.id);SupportDiagnostics.event("lut_favorite","lut_id="+entry.id+" value="+now);
                ui.post(new Runnable(){public void run(){if(destroyed)return;busy=false;page.busy=false;
                    // Unfavouriting inside 收藏 keeps the place in that group; the
                    // group itself disappears (→ 全部) once it is empty.
                    rebuildHome(entry.id);libraryPage();}});
            }catch(final Exception e){SupportDiagnostics.failure("lut_favorite",e);android.util.Log.e("LutLibrary","favorite_failed",e);
                ui.post(new Runnable(){public void run(){if(destroyed)return;busy=false;page.busy=false;
                    if(LibraryChangedException.caused(e)){reopenLibrary("favorite",true);return;}
                    showNotice(I18n.t("收藏未保存"),explain(e));}});}
        }});
    }
    interface Task {void run()throws Exception;}
    /** Owner decisions 2026-11-20: most users want the graded JPEG only;
     * the original JPEG or the camera RAW is saved only when chosen. */
    static final String CAPTURE_OPTIONS="capture_options",SAVE_MODE="save_mode",LEGACY_SAVE_ORIGINAL="save_original";
    static final String SAVE_GRADED="graded",SAVE_WITH_ORIGINAL="original",SAVE_WITH_RAW="raw";
    private String saveMode(){
        android.content.SharedPreferences prefs=getSharedPreferences(CAPTURE_OPTIONS,0);
        String mode=prefs.getString(SAVE_MODE,null);
        if(mode==null)return prefs.getBoolean(LEGACY_SAVE_ORIGINAL,false)?SAVE_WITH_ORIGINAL:SAVE_GRADED;
        return mode.equals(SAVE_WITH_ORIGINAL)||mode.equals(SAVE_WITH_RAW)?mode:SAVE_GRADED;
    }
    private boolean saveOriginal(){return saveMode().equals(SAVE_WITH_ORIGINAL);}
    private boolean saveRaw(){return saveMode().equals(SAVE_WITH_RAW);}
    private static String saveModeBadge(String mode){return mode.equals(SAVE_WITH_ORIGINAL)?I18n.t("＋原片"):mode.equals(SAVE_WITH_RAW)?I18n.t("＋RAW"):I18n.t("仅成片");}
    private void cycleSaveMode(){
        String mode=saveMode(),next=mode.equals(SAVE_GRADED)?SAVE_WITH_ORIGINAL:mode.equals(SAVE_WITH_ORIGINAL)?SAVE_WITH_RAW:SAVE_GRADED;
        if(!getSharedPreferences(CAPTURE_OPTIONS,0).edit().putString(SAVE_MODE,next).remove(LEGACY_SAVE_ORIGINAL).commit()){showNotice(I18n.t("设置未保存"),I18n.t("请检查后重试。"));return;}
        SupportDiagnostics.event("save_mode","value="+next);settingChanged();
        render();
    }
    /** The settings' copy on the card (SettingsCopy): off the UI thread, before
     * the first page. A failure only means that no copy was used. */
    private void openSettingsCopy(){
        try{
            SettingsCopy copy=SettingsStore.copy();
            String result=cardReady()?copy.open(new SettingsStore(this)):"action=none card=not_mounted";
            if(copy.restored())dropFilterOnlyFormat("settings_copy");
            SupportDiagnostics.event("settings_copy",result);
        }catch(Exception e){SupportDiagnostics.failure("settings_copy",e);}
    }
    private static boolean cardReady(){return Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState());}
    /** UI thread, after the camera saved a changed setting. The change is
     * numbered at once; the card is written in the background, and only for the
     * latest of several quick changes. */
    private void settingChanged(){
        final SettingsStore store=new SettingsStore(this);
        try{SettingsCopy.stamp(store);}catch(IOException e){SupportDiagnostics.failure("settings_copy",e);return;}
        final String newest=store.history().get(0);
        io.execute(new Runnable(){public void run(){
            try{
                if(!cardReady()||!newest.equals(store.history().get(0)))return;
                SettingsCopy copy=SettingsStore.copy();boolean written=copy.write(store);
                SupportDiagnostics.event("settings_copy","action=write written="+written+(written?"":" card="+copy.cardState()));
            }catch(Exception e){SupportDiagnostics.failure("settings_copy",e);}
        }});
    }
    private static final String PHOTO_FORMAT="照片规格";
    private PhotoFormat formats;
    private FormatRow formatRow;

    private enum FormatRow {
        ASPECT(PhotoFormat.ASPECT,"画幅比例"),
        SIZE(PhotoFormat.SIZE,"照片像素"),
        QUALITY(PhotoFormat.QUALITY,"JPEG 画质");

        final String key,title;
        FormatRow(String key,String title){this.key=key;this.title=title;}
        List<String> values(PhotoFormat formats,PhotoFormat.Choice choice){
            switch(this){
                case ASPECT:return formats.aspects;
                case SIZE:return formats.sizes(choice.aspect);
                default:return formats.qualityOptions();
            }
        }
        String value(PhotoFormat.Choice choice){
            return this==ASPECT?choice.aspect:this==SIZE?choice.size:choice.quality;
        }
        String label(PhotoFormat formats,PhotoFormat.Choice choice,String value){
            if(this==SIZE)return formats.sizeOption(choice.aspect,value);
            if(this==QUALITY)return PhotoFormat.HIGHEST_QUALITY.equals(value)?I18n.t("本机最高"):CaptureJpegQuality.label(value);
            return value;
        }
    }

    private PhotoFormat.Choice photoFormat(){
        android.content.SharedPreferences prefs=getSharedPreferences(PhotoFormat.OPTIONS,0);
        return new PhotoFormat.Choice(prefs.getString(PhotoFormat.ASPECT,null),
            prefs.getString(PhotoFormat.SIZE,null),prefs.getString(PhotoFormat.QUALITY,null));
    }

    /** Before PF 2.10 only the native aspect at L is offered (M/S would need
     * ScaleImageFilter, another aspect CropImageFilter). A size or aspect
     * kept from beta.4–beta.8 is dropped so it resolves to native L; the
     * capture process resolves under the same rule regardless. */
    private void dropFilterOnlyFormat(String where){
        FilterStorePolicy policy=FilterStorePolicy.current();
        if(policy.allowed)return;
        android.content.SharedPreferences prefs=getSharedPreferences(PhotoFormat.OPTIONS,0);
        if(!prefs.contains(PhotoFormat.ASPECT)&&!prefs.contains(PhotoFormat.SIZE))return;
        String aspect=prefs.getString(PhotoFormat.ASPECT,null),size=prefs.getString(PhotoFormat.SIZE,null);
        boolean saved=prefs.edit().remove(PhotoFormat.ASPECT).remove(PhotoFormat.SIZE).commit();
        SupportDiagnostics.event("photo_format_restricted","where="+where+" dropped_aspect="+aspect+" dropped_size="+size+" saved="+saved+" "+policy.describe());
    }

    private void openPhotoFormat(){
        if(!requireReleasedCapture())return;
        dropFilterOnlyFormat("photo_format");
        runTask(I18n.t("正在读取照片规格"),new Task(){public void run()throws Exception{
            try{formats=new PhotoFormat(CameraExposureDriver.readFormats(),null,FilterStorePolicy.current());}
            catch(Exception error){formats=null;SupportDiagnostics.failure("photo_format_capabilities",error);}
            catch(LinkageError error){formats=null;SupportDiagnostics.failure("photo_format_capabilities",error);}
        }},new Runnable(){public void run(){mode="photo_format";selection=0;render();}});
    }

    private List<FormatRow> formatRows(PhotoFormat.Choice choice){
        List<FormatRow> rows=new ArrayList<FormatRow>();
        // Before PF 2.10 the fixed aspect and L size are listed with the notice.
        boolean fixed=!formats.filterStore.allowed;
        for(FormatRow row:FormatRow.values()){
            int count=row.values(formats,choice).size();
            if(count>1||fixed&&count==1&&row!=FormatRow.QUALITY)rows.add(row);
        }
        return rows;
    }

    private void formatPage(List<CameraPage.Row> rows){
        page.section=I18n.t(PHOTO_FORMAT);page.title=I18n.t(PHOTO_FORMAT);page.subtitle="";page.note="";
        PhotoFormat.Choice choice=formats==null?null:formats.menuChoice(photoFormat());
        if(formats!=null&&!formats.filterStore.allowed)page.note=I18n.t(FilterStorePolicy.NOTICE);
        if(choice==null||!formats.variable(choice)&&formatRows(choice).isEmpty()){
            page.empty=formats==null?I18n.t("未能读取相机照片规格"):I18n.t("当前相机没有可选档位");
            page.footer=I18n.t("MENU 返回");return;
        }
        if(mode.equals("photo_format")){
            for(FormatRow row:formatRows(choice))
                rows.add(new CameraPage.Row(I18n.t(row.title),"",row.label(formats,choice,row.value(choice))));
        }else{
            page.title=I18n.t(formatRow.title);
            for(String value:formatRow.values(formats,choice))
                rows.add(new CameraPage.Row(formatRow.label(formats,choice,value),"",
                    value.equals(formatRow.value(choice))?I18n.t("当前"):""));
        }
    }

    private void formatAction(){
        if(formats==null||page.rows.isEmpty())return;
        PhotoFormat.Choice choice=formats.menuChoice(photoFormat());
        if(mode.equals("photo_format")){
            formatRow=formatRows(choice).get(selection);
            selection=Math.max(0,formatRow.values(formats,choice).indexOf(formatRow.value(choice)));
            mode="photo_format_choice";render();return;
        }
        String value=formatRow.values(formats,choice).get(selection);
        PhotoFormat.Choice defaults=formats.menuChoice(new PhotoFormat.Choice(choice.aspect,null,null));
        android.content.SharedPreferences.Editor edit=getSharedPreferences(PhotoFormat.OPTIONS,0).edit();
        if(formatRow==FormatRow.ASPECT)
            defaults=formats.menuChoice(new PhotoFormat.Choice(null,null,null));
        if(value.equals(formatRow.value(defaults)))edit.remove(formatRow.key);
        else edit.putString(formatRow.key,value);
        if(!edit.commit()){showNotice(I18n.t("设置未保存"),I18n.t("请检查后重试。"));return;}
        SupportDiagnostics.event("photo_format_option",formatRow.key+"="+value);settingChanged();
        closeFormatChoice();
    }

    private void closeFormatChoice(){
        mode="photo_format";
        selection=Math.max(0,formatRows(formats.menuChoice(photoFormat())).indexOf(formatRow));
        render();
    }

    /** 拍摄底色 (应用设置, owner 2026-12-03): standard by default, so the
     * LUT sees the standard look; 跟随相机 keeps the camera's own. */
    private String captureBase(){return CaptureBaseLook.mode(getSharedPreferences(CaptureBaseLook.OPTIONS,0).getString(CaptureBaseLook.OPTION_KEY,null));}
    private void cycleCaptureBase(){
        String next=CaptureBaseLook.next(captureBase());
        if(!getSharedPreferences(CaptureBaseLook.OPTIONS,0).edit().putString(CaptureBaseLook.OPTION_KEY,next).commit()){showNotice(I18n.t("设置未保存"),I18n.t("请检查后重试。"));return;}
        SupportDiagnostics.event("capture_base","value="+next);settingChanged();
        render();
    }
    /** Ids of the app settings rows on screen (LibraryHome.SETTINGS order). */
    private final List<String> optionIds=new ArrayList<String>();
    /** 语言 / Language (应用设置): saved in the camera, with a copy on the card. The new language is
     * kept, then this page is drawn again in it at once; the gallery and the
     * capture screen (Intent extra) open in it. Nothing else is reloaded. */
    private void cycleLanguage(){
        String next=I18n.next(I18n.current());
        if(!UiLanguage.save(this,next)){showNotice(I18n.t("设置未保存"),I18n.t("请检查后重试。"));return;}
        I18n.use(next);
        SupportDiagnostics.event("ui_language","value="+next);
        render();
    }
    /** 字体大小 (应用设置): 标准 by default. */
    private String textSize(){return textSize(this);}
    static String textSize(android.content.Context c){return c.getSharedPreferences(UiText.OPTIONS,0).getString(UiText.OPTION,UiText.STANDARD);}
    private void cycleTextSize(){
        String next=UiText.next();
        if(!getSharedPreferences(UiText.OPTIONS,0).edit().putString(UiText.OPTION,next).commit()){showNotice(I18n.t("设置未保存"),I18n.t("请检查后重试。"));return;}
        UiText.use(next);SupportDiagnostics.event("ui_text_size","value="+next);settingChanged();
        page.finishMotion();render();
    }
    /** System dialogs keep their own small print otherwise. */
    private static void readable(android.app.AlertDialog dialog){
        android.view.View message=dialog.findViewById(android.R.id.message);
        if(UiText.large()&&message instanceof android.widget.TextView)
            ((android.widget.TextView)message).setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,((android.widget.TextView)message).getTextSize()*1.25f);
    }
    /** 界面动效 (应用设置): on by default; off draws every change at once. */
    private boolean motionEnabled(){return getSharedPreferences(UiMotion.OPTIONS,0).getBoolean(UiMotion.OPTION_ENABLED,true);}
    private void toggleMotion(){
        boolean next=!motionEnabled();
        if(!getSharedPreferences(UiMotion.OPTIONS,0).edit().putBoolean(UiMotion.OPTION_ENABLED,next).commit()){showNotice(I18n.t("设置未保存"),I18n.t("请检查后重试。"));return;}
        SupportDiagnostics.event("ui_motion","value="+next);settingChanged();
        page.motion(next);render();
    }
    /** 极速调色 (应用设置): off by default (bit-exact lossless); on uses the 128x128x64 delta table. */
    private boolean fastGradingEnabled(){return getSharedPreferences(GradingMode.OPTIONS,0).getBoolean(GradingMode.OPTION_FAST,false);}
    private void toggleFastGrading(){
        boolean next=!fastGradingEnabled();
        if(!getSharedPreferences(GradingMode.OPTIONS,0).edit().putBoolean(GradingMode.OPTION_FAST,next).commit()){showNotice(I18n.t("设置未保存"),I18n.t("请检查后重试。"));return;}
        SupportDiagnostics.event("grading_mode","value="+GradingMode.logValue(next));settingChanged();
        render();
    }
    /** 极速抓拍 (应用设置): off by default; on skips developing/review and stays on live view with status dot. */
    private boolean quickCaptureEnabled(){return getSharedPreferences(QuickCaptureMode.OPTIONS,0).getBoolean(QuickCaptureMode.OPTION_QUICK,false);}
    private void toggleQuickCapture(){
        boolean next=!quickCaptureEnabled();
        if(!getSharedPreferences(QuickCaptureMode.OPTIONS,0).edit().putBoolean(QuickCaptureMode.OPTION_QUICK,next).commit()){showNotice(I18n.t("设置未保存"),I18n.t("请检查后重试。"));return;}
        SupportDiagnostics.event("quick_capture","value="+QuickCaptureMode.logValue(next));settingChanged();
        render();
    }
    /** How far a page is from the home screen, for the direction of its entry. */
    private static int depth(String mode){return mode.equals("library")?0:mode.equals("options")?1:mode.equals("photo_format_choice")?3:2;}
    /** The page drawn last, to play an entry only when the page changes. */
    private String shownMode;
    private void pageShown(){
        if(shownMode!=null&&!shownMode.equals(mode)&&!shownMode.equals("loading"))page.pageTransition(depth(mode)>depth(shownMode)?1:-1);
        shownMode=mode;
    }
    private void runTask(String label,final Task task,final Runnable complete){if(busy)return;busy=true;page.busy=true;page.home=null;page.title=label;page.subtitle="";page.rows=new ArrayList<CameraPage.Row>();page.empty=label;page.note="";page.footer=I18n.t("处理中");page.invalidate();
        io.execute(new Runnable(){public void run(){try{task.run();ui.post(new Runnable(){public void run(){if(destroyed)return;busy=false;page.busy=false;complete.run();}});}
            catch(final Exception e){SupportDiagnostics.failure("library_operation",e);android.util.Log.e("LutLibrary","operation_failed",e);ui.post(new Runnable(){public void run(){if(destroyed)return;busy=false;page.busy=false;
                // Opening the library itself never loops: one automatic reopen,
                // then its notice retries on OK.
                if(LibraryChangedException.caused(e)&&!mode.equals("loading")){reopenLibrary("task",true);return;}
                // A change seen while opening loses nothing of the user's, so
                // the retry says "reopened" only when an earlier task's
                // reopen already promised it (never on a first open).
                if(LibraryChangedException.caused(e)&&!openRetried){openRetried=true;reopenLibrary("loading",reopenNotice);return;}
                reopenNotice=false;
                showNotice(I18n.t("操作未完成"),explain(e));}});}}});
    }
    static String explain(Exception e){
        if(LibraryChangedException.caused(e))return I18n.t(LibraryChangedException.MESSAGE);
        String text=e.getMessage();if(text==null)text=e.getClass().getSimpleName();
        if(text.contains("truncated")||text.contains("too many cube rows"))return I18n.t("数据行数与阶数不符，请重新导出 CUBE");
        if(text.contains("1D / combined"))return I18n.t("只支持独立 3D LUT，请导出为 3D CUBE");
        if(text.contains("cube size"))return I18n.t("支持 2–65 阶 3D LUT，请检查 LUT_3D_SIZE");
        if(text.contains("domain"))return I18n.t("输入范围无效，请检查 DOMAIN 或 LUT_3D_INPUT_RANGE");
        if(text.contains("video range"))return I18n.t("不支持视频范围 LUT，请改用全范围 3D CUBE");
        if(text.contains("cube data row")||text.contains("cube output"))return I18n.t("CUBE 数值格式不正确，请重新导出");
        StorageFault storage=StorageFault.of(e);if(storage!=null)return storage.line();
        // A missing folder or file on the card ("path (No such file or
        // directory)" on API10, ENOENT later): never show the raw path.
        if(e instanceof FileNotFoundException||text.contains("ENOENT")||text.contains("No such file or directory"))
            return I18n.t("存储卡上找不到需要的文件或文件夹，存储卡可能已更换、格式化或没有插好。请返回后重试，仍不行请关机再开机。");
        return LutLibrary.label(text);
    }
    private void showNotice(String title,String detail){previous=mode.equals("notice")?previous:mode;mode="notice";selection=0;notice=detail;render();page.title=title;page.invalidate();}
    private void render(){if(destroyed||busy)return;List<CameraPage.Row> rows=new ArrayList<CameraPage.Row>();
        page.home=null;page.section=mode.equals("library")?I18n.t("LUT 库")+" · "+luts.size():"LUT CAMERA";page.title=I18n.t("选择你的色彩");page.subtitle=I18n.t("方向键 / 拨轮选择 · 中央键开始拍摄");page.empty=I18n.t("还没有 LUT");
        page.note=saveOriginal()?I18n.t("原片与成片分别保存"):saveRaw()?I18n.t("LUT 成片 + RAW"):I18n.t("保存 LUT 成片");page.footer=I18n.t("↑↓ 选择   ● 确认   MENU 返回");
        page.emptyDetail=I18n.t("MENU → 导入 LUT");
        if(mode.equals("library")){
            page.section=I18n.t("LUT 库");page.title=I18n.t(home.group());page.home=homeView();groupShown=home.group();
            page.selected=home.index();page.rows=rows;page.setContentDescription(I18n.t("LUT 库")+" · "+I18n.t(home.group()));pageShown();page.invalidate();
            SupportDiagnostics.event("ui_page","mode=library pane="+home.pane()+" group="+home.group()+" selection="+home.index()+" rows="+home.shown().size()+(home.pane()==LibraryHome.Pane.ACTIONS?" action="+home.action()+"/"+home.actions().size():""));
            StringBuilder groups=new StringBuilder();for(String g:home.groups()){if(groups.length()>0)groups.append('/');groups.append(g);}
            android.util.Log.i("LutUI","page_ready mode=library pane="+home.pane()+" group="+home.group()+" selection="+home.index()+" rows="+home.shown().size()+(home.pane()==LibraryHome.Pane.ACTIONS?" action="+home.action()+"/"+home.actions().size():"")+" groups="+groups);
            return;
        }else if(mode.equals("language")){
            page.section="LUT CAMERA";page.title=I18n.pickerTitle();page.subtitle=I18n.pickerSubtitle();
            for(String language:I18n.CHOICES)rows.add(new CameraPage.Row(I18n.nativeName(language),I18n.nativeDetail(language),I18n.pickerCurrent(language)));
            page.note=I18n.pickerNote();page.footer=I18n.pickerFooter();
        }else if(mode.equals("import")){
            page.section=I18n.t("导入 LUT");page.title=I18n.t("加入新的色彩");page.subtitle=I18n.t("将 .cube / .cub 文件放入 SD 卡根目录的 LUTS 文件夹");
            rows.add(new CameraPage.Row(I18n.t("扫描 LUTS 文件夹"),I18n.t("检查文件并显示可导入的 LUT"),I18n.t("扫描")));
            rows.add(new CameraPage.Row(I18n.t("返回 LUT 库"),I18n.t("已导入的色彩可以继续使用"),I18n.t("返回")));
            page.note=I18n.t("支持 2–65³ 独立 3D CUBE · 不覆盖导入源文件");page.footer=I18n.t("↑↓ 选择   ● 确认   MENU 返回");
        }else if(mode.equals("files")){
            page.section=I18n.t("导入 LUT");page.title=importDone?I18n.t("导入完成"):I18n.f("发现 %d 个 LUT",imports.size());page.subtitle=importDone?notice:I18n.t("可全部导入，也可只选择其中一个");
            if(imports.isEmpty()&&needsRename()){page.title=I18n.t("找到了 LUT，但名字相机打不开");page.subtitle=I18n.t("LUT 本身没有问题，改个名字就能导入");}
            rows.add(new CameraPage.Row(importDone?(importFocusId==null?I18n.t("返回 LUT 库"):I18n.t("使用导入的 LUT")):imports.isEmpty()?I18n.t("重新扫描"):I18n.t("全部导入"),importDone?I18n.t("返回后已定位到新增色彩"):I18n.t("完整校验后加入卡内 LUT 库"),importDone?I18n.t("完成"):I18n.t("导入")));
            for(int i=0;i<imports.size();i++){String result=importResults.get(i);boolean bad=result.startsWith("失败");rows.add(new CameraPage.Row(imports.get(i).getName(),I18n.parts(result),bad?I18n.t("查看原因"):result.equals("等待导入")?I18n.t("导入"):I18n.t("已处理"),!bad));}
            if(needsRename())rows.add(new CameraPage.Row(closedNames.isEmpty()?I18n.t("LUT 文件夹要先改名"):I18n.f("%d 个 LUT 要先改名",closedNames.size()),closedSummary(),I18n.t("怎么改"),false));
            page.note=importDone?I18n.t("新增、重复和失败文件已分别核对"):notice;page.footer=I18n.t("↑↓ 选择   ● 确认   → 重扫   MENU 返回");
        }else if(mode.equals("rename")){
            page.section=I18n.t("导入 LUT");page.title=I18n.t("改个名字就能导入");page.subtitle=I18n.t("相机只能打开很短的大写文件名，LUT 内容不用改");
            if(closedFolder!=null)rows.add(new CameraPage.Row(I18n.f("文件夹 %s",closedFolder),I18n.t("把文件夹名改成全部大写的 LUTS"),I18n.t("文件夹")));
            rows.add(new CameraPage.Row(I18n.t("用网页自动改名"),I18n.t("手机或电脑打开 lutcamera.com/rename，选文件，下载后放回卡上"),I18n.t("推荐")));
            rows.add(new CameraPage.Row(I18n.t("或者自己改名"),I18n.t("最多 8 个大写字母或数字，结尾 .CUB，例如 FUJI3513.CUB"),I18n.t("手动")));
            for(String name:closedNames)rows.add(new CameraPage.Row(name,I18n.t("相机打不开这个名字"),"",false));
            page.note=I18n.t("改名后把卡放回相机，重新扫描");page.footer=I18n.t("● 重新扫描   MENU 返回");
        }else if(mode.equals("gallery")){
            page.section=I18n.t("照片");page.title=I18n.t("拍过的色彩");page.subtitle=I18n.t("LUT 成片 · 保存方式选「＋原片」时可对照原片");page.empty=I18n.t("还没有照片");page.emptyDetail=I18n.t("拍下第一张照片后，在这里回看");
            SimpleDateFormat date=new SimpleDateFormat("MM.dd  HH:mm",Locale.CHINA);
            for(PhotoCatalog.Pair p:photos)rows.add(new CameraPage.Row(p.lut,(p.time>946684800000L?date.format(new Date(p.time)):I18n.t("日期未设置"))+" · "+p.graded.getName(),p.grid+"³"));
            page.note=I18n.f("%d 张照片 · 仅列出本应用拍摄的内容",photos.size());page.footer=I18n.t("↑↓ 选择   ● 打开   MENU 返回");
        }else if(mode.equals("options")){
            page.section=I18n.t("设置");page.title=diagnosticExport.length()==0?I18n.t("应用设置"):I18n.t("日志包已导出");
            page.subtitle=diagnosticExport.length()==0?"LUT Camera · "+version():I18n.t("SD 卡 / SONYLUT / DIAG / REPORT.ZIP");
            // App settings only (owner 2026-12-02 after the A6300 test): the
            // highlighted LUT's own actions are behind → on the home screen.
            // Rows show the current language; optionIds keep the Chinese ids
            // the actions compare, so switching the language never moves them.
            optionIds.clear();
            for(String item:LibraryHome.SETTINGS){
                String title=I18n.t(item);
                if(item.equals(LibraryHome.LANGUAGE))rows.add(new CameraPage.Row(I18n.settingTitle(),I18n.settingDetail(),I18n.settingValue()));
                else if(item.equals(LibraryHome.TEXT_SIZE))rows.add(new CameraPage.Row(title,I18n.t("LUT 库、设置和拍摄画面一起变"),UiText.large()?I18n.t("大"):I18n.t("标准")));
                else if(item.equals("导入 LUT"))rows.add(new CameraPage.Row(title,I18n.t("从 SD 卡 LUTS 文件夹加入色彩"),I18n.t("打开")));
                else if(item.equals("应用内相册"))rows.add(new CameraPage.Row(title,I18n.t("本应用拍摄的照片 · 也可按 PLAY 键"),I18n.t("打开")));
                else if(item.equals("保存方式"))rows.add(new CameraPage.Row(title,saveOriginal()?I18n.t("另存一张未调色的 JPEG 原片"):saveRaw()?I18n.t("另存 RAW（同编号 ARW），附 Lightroom 用的 XMP"):I18n.t("只存 LUT 成片，出片最快、最省空间"),saveModeBadge(saveMode())));
                else if(item.equals(PHOTO_FORMAT))rows.add(new CameraPage.Row(title,I18n.t("画幅比例、照片像素和 JPEG 画质"),I18n.t("打开")));
                else if(item.equals("拍摄底色"))rows.add(new CameraPage.Row(title,CaptureBaseLook.modeDetail(captureBase()),CaptureBaseLook.modeLabel(captureBase())));
                else if(item.equals("极速调色"))rows.add(new CameraPage.Row(title,fastGradingEnabled()?I18n.t("L2 紧凑 3D YUV 查表，显著提速（轻微色度近似）"):I18n.t("逐像素无损精确调色（与原版一致）"),fastGradingEnabled()?I18n.t("开"):I18n.t("关")));
                else if(item.equals("极速抓拍"))rows.add(new CameraPage.Row(title,quickCaptureEnabled()?I18n.t("跳过显影与回看，留在取景器（红/黄/绿状态点）"):I18n.t("标准显影与成片回看"),quickCaptureEnabled()?I18n.t("开"):I18n.t("关")));
                else if(item.equals("界面动效"))rows.add(new CameraPage.Row(title,motionEnabled()?I18n.t("焦点滑动、右栏展开和页面过渡"):I18n.t("所有画面立即切换，不播放过渡"),motionEnabled()?I18n.t("开"):I18n.t("关")));
                else if(item.equals("导出诊断日志"))rows.add(new CameraPage.Row(title,I18n.t("出问题后导出日志包，交给开发者分析"),I18n.t("导出")));
                else if(item.equals("使用说明"))rows.add(new CameraPage.Row(title,I18n.t("色彩输入、按键和保存方式"),I18n.t("查看")));
                else if(item.equals("退出应用"))rows.add(new CameraPage.Row(title,I18n.t("回到相机原生拍摄界面"),I18n.t("退出")));
                else continue;
                optionIds.add(item);
            }
            if(SonyAppPolicy.hasDebugHelper(this)){rows.add(new CameraPage.Row(I18n.t("测试连接"),I18n.t("打开已安装的相机调试工具"),I18n.t("打开")));optionIds.add("测试连接");}
            if(optionsFocus!=null){int at=optionIds.indexOf(optionsFocus);if(at>=0)selection=at;optionsFocus=null;}
            page.note=I18n.t("机内完整 3D LUT 直出 · 支持机型见 README");page.footer=I18n.t("↑↓ 选择   ● 确认   MENU 返回");
        }else if(mode.equals("delete_confirm")){
            page.section=I18n.t("删除 LUT");page.title=deleteEntry.name;page.subtitle=I18n.t("确定从 LUT 库删除这个色彩？");
            rows.add(new CameraPage.Row(I18n.t("取消"),I18n.t("保留这个 LUT"),I18n.t("返回")));
            rows.add(new CameraPage.Row(I18n.t("删除这个 LUT"),I18n.t("连同它的预览缓存和取景设置一起删除"),I18n.t("删除")));
            page.note=I18n.t("已拍照片不受影响 · SD 卡 LUTS 文件夹里的源文件不会被删除，可重新导入");page.footer=I18n.t("↑↓ 选择   ● 确认   MENU 返回");
        }else if(mode.equals("diagnostics")){
            page.section=I18n.t("诊断日志");page.title=diagnosticExport.length()==0?I18n.t("导出问题记录"):I18n.t("日志包已导出");
            page.subtitle=diagnosticExport.length()==0?I18n.t("自动保留最近的启动、拍摄和错误记录"):I18n.t("SD 卡 / SONYLUT / DIAG / REPORT.ZIP");
            rows.add(new CameraPage.Row(I18n.t("导出日志包"),I18n.t("将 REPORT.ZIP 发给开发者，并描述问题发生前的操作"),I18n.t("导出")));
            rows.add(new CameraPage.Row(I18n.t("返回 LUT 库"),I18n.t("继续选择或拍摄"),I18n.t("返回")));
            page.note=I18n.t("不包含照片或 LUT 文件，不会自动上传");page.footer=I18n.t("↑↓ 选择   ● 确认   MENU 返回");
        }else if(mode.equals("photo_format")||mode.equals("photo_format_choice")){
            formatPage(rows);
        }else if(mode.equals("exit_error")){
            page.section=I18n.t("退出应用");page.title=I18n.t("退出未完成");page.subtitle=notice;
            rows.add(new CameraPage.Row(I18n.t("重试退出"),I18n.t("重新结束当前应用会话"),I18n.t("重试")));
            if(SonyAppPolicy.hasDebugHelper(this))rows.add(new CameraPage.Row(I18n.t("打开测试连接"),I18n.t("恢复连接以便检查与修复"),I18n.t("打开")));
            rows.add(new CameraPage.Row(I18n.t("返回 LUT 库"),I18n.t("已有照片和 LUT 保持不变"),I18n.t("返回")));
            page.note="";page.footer=I18n.t("↑↓ 选择   ● 确认   MENU 返回");
        }else if(mode.equals("help")){
            page.section=I18n.t("使用说明");page.title=I18n.t("四步，把色彩带进照片");page.subtitle=I18n.t("选择 LUT → 半按对焦 → 全按拍摄 → 回看成片");
            rows.add(new CameraPage.Row(I18n.t("使用普通照片 LUT"),I18n.t("输入是索尼显影后的 8 位图像；Log LUT 需先适配"),I18n.t("输入")));
            rows.add(new CameraPage.Row(I18n.t("自动曝光与亮度"),I18n.t("取景时按 ↓ 调曝光补偿；M 档需使用自动 ISO"),I18n.t("拍摄")));
            rows.add(saveOriginal()?new CameraPage.Row(I18n.t("一次快门，两张 JPEG"),I18n.t("原片和 LUT 成片都保存在 DCIM"),I18n.t("保存"))
                :saveRaw()?new CameraPage.Row(I18n.t("一次快门，LUT 成片 + RAW"),I18n.t("旁附 XMP，可在 Lightroom 套用此 LUT；颜色与成片相近"),I18n.t("保存"))
                :new CameraPage.Row(I18n.t("一次快门，一张 LUT 成片"),I18n.t("需要原片或 RAW：MENU → 保存方式"),I18n.t("保存")));
            rows.add(CaptureBaseLook.MODE_FOLLOW.equals(captureBase())?new CameraPage.Row(I18n.t("拍摄底色：跟随相机"),I18n.t("相机的创意风格、照片效果会叠加在成片里"),I18n.t("底色"))
                :new CameraPage.Row(I18n.t("拍摄底色：标准"),I18n.t("拍摄时临时用标准风格、关照片效果，退出恢复；PP 需在相机里关闭"),I18n.t("底色")));
            rows.add(new CameraPage.Row(I18n.t("分组与 LUT 选项"),I18n.t("← 左栏分组；选中 LUT 按 → 收藏或删除导入的 LUT"),I18n.t("分组")));
            rows.add(new CameraPage.Row(I18n.t("快速对照与继续拍摄"),saveOriginal()?I18n.t("左右翻图，中央键对照，半按返回取景"):I18n.t("左右翻图，半按返回取景"),I18n.t("回看")));
            rows.add(new CameraPage.Row(I18n.t("删除键退出"),I18n.t("拍摄页和 LUT 库按删除键，安全返回原生拍摄"),I18n.t("退出")));
            page.note=I18n.t("效果参考图不是实时取景");page.footer=I18n.t("MENU 返回");
        }else{
            page.section=I18n.t("提示");page.title=I18n.t("请检查后重试");page.subtitle=notice;page.note=I18n.t("已有 LUT 和照片均已保留");
            rows.add(new CameraPage.Row(previous.equals("loading")?I18n.t("重试"):I18n.t("返回"),notice,I18n.t("确认")));rows.add(new CameraPage.Row(I18n.t("导出诊断日志"),I18n.t("将问题记录保存到 SD 卡"),I18n.t("导出")));page.footer=previous.equals("loading")?I18n.t("● 重试   MENU 退出"):I18n.t("● 返回   MENU 返回");
        }
        selection=UiList.clamp(selection,rows.size());page.rows=rows;page.selected=selection;page.setContentDescription(page.title);pageShown();page.invalidate();
        SupportDiagnostics.event("ui_page","mode="+mode+" selection="+selection+" rows="+rows.size());
        android.util.Log.i("LutUI","page_ready mode="+mode+" selection="+selection+" rows="+rows.size());
    }
    /** Scheme C home screen content for CameraPage. */
    private CameraPage.Home homeView(){
        CameraPage.Home view=new CameraPage.Home();
        boolean categoriesFocused=home.pane()==LibraryHome.Pane.CATEGORIES;
        for(String g:home.groups())view.categories.add(new CameraPage.Row(g.equals(LutCategories.FAVORITES)?"★ "+I18n.t(g):I18n.t(g),"",Integer.toString(home.count(g))));
        view.category=home.groupIndex();view.categoryFocus=categoriesFocused;
        List<LutLibrary.Entry> shown=home.shown();
        for(LutLibrary.Entry e:shown)view.luts.add(new CameraPage.Row((home.favorite(e.id)?"★ ":"")+e.name,I18n.t(home.groupOf(e))+" · "+e.size+"³",e.id.equals(selectedId)?I18n.t("当前"):""));
        view.selected=home.index();view.group=home.group();
        view.pill=saveModeBadge(saveMode());
        view.status=(categoriesFocused?I18n.t("选择分组"):home.pane()==LibraryHome.Pane.ACTIONS?I18n.t("LUT 选项"):I18n.t("选择 LUT"))+" · "+I18n.f("共 %d 个",luts.size());
        LutLibrary.Entry entry=home.highlighted();
        if(entry!=null)view.info=new CameraPage.Row((home.favorite(entry.id)?"★ ":"")+entry.name,I18n.t(home.groupOf(entry))+" · "+I18n.parts(entry.source),I18n.f("%d³ 网格",entry.size)+(entry.id.equals(selectedId)?I18n.t(" · 当前所选"):""));
        view.empty=I18n.t("还没有 LUT");view.emptyDetail=I18n.t("MENU → 导入 LUT");
        boolean actionsFocused=home.pane()==LibraryHome.Pane.ACTIONS;view.actionsFocus=actionsFocused;
        // Built for every highlighted LUT: the rows fade out after ← / MENU.
        if(entry!=null){
            boolean favorite=home.favorite(entry.id);
            for(int a:home.actions()){
                if(a==LibraryHome.FAVORITE)view.actions.add(new CameraPage.Row(favorite?I18n.t("取消收藏"):I18n.pick("收藏","Favorite"),favorite?I18n.t("移出「★ 收藏」分组"):I18n.t("加入「★ 收藏」分组"),""));
                else if(a==LibraryHome.DELETE)view.actions.add(new CameraPage.Row(I18n.t("删除此 LUT"),I18n.t("自己导入的 LUT · 照片不受影响"),""));
            }
            view.action=home.action();
        }
        if(luts.isEmpty()){view.hint=I18n.t("MENU 设置 → 导入 LUT");view.counter="";}
        else if(categoriesFocused){view.hint=I18n.t("↑↓ 切换分组   →/● 进入列表   MENU 设置");view.counter=(home.groupIndex()+1)+" / "+home.groups().size();}
        else if(actionsFocused){view.hint=I18n.t("↑↓ 选择   ● 确认   ←/MENU 返回列表");view.counter=(home.action()+1)+" / "+home.actions().size();}
        else{view.hint=I18n.t("● 拍摄 · ← 分组 · → LUT选项 · MENU 设置");view.counter=shown.isEmpty()?"":(home.index()+1)+" / "+shown.size();}
        return view;
    }
    private String version(){try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(Exception e){return I18n.t("UI 预览");}}
    private void libraryPage(){mode="library";render();requestPreview();}
    private void requestPreview(){
        if(!mode.equals("library")||previews==null)return;
        // An empty list keeps the reference photo of the last LUT shown.
        final LutLibrary.Entry entry=home.highlighted();if(entry==null||entry.id.equals(previewId))return;previewId=entry.id;final long token=previewRequests.next();
        Bitmap cached=previews.cached(entry.id);
        if(cached!=null){previews.pin(entry.id);page.showPreview(cached);return;}
        page.previewLoading=true;page.previewMessage=I18n.t("效果参考");page.clearPreview();
        io.execute(new Runnable(){public void run(){
            if(!previewRequests.current(token))return;
            try{final Bitmap rendered=previews.render(entry);ui.post(new Runnable(){public void run(){
                if(destroyed||!previewRequests.current(token)){rendered.recycle();return;}
                if(previews.store(entry.id,rendered)){previews.pin(entry.id);page.showPreview(rendered);}
            }});}catch(final Exception e){ui.post(new Runnable(){public void run(){if(!destroyed&&previewRequests.current(token)){page.previewLoading=false;page.previewMessage=I18n.t("预览不可用");page.invalidate();android.util.Log.w("LutUI","lut_preview_failed",e);}}});}
        }});
    }
    private void scan(){mode="files";selection=0;runTask(I18n.t("正在扫描 SD 卡"),new Task(){public void run()throws Exception{
        library.verify();
        LutLibrary.CardScan card=LutLibrary.scanCard(Environment.getExternalStorageDirectory());
        imports=card.files;closedNames=card.closed;closedFolder=card.folder;
        SupportDiagnostics.event("lut_scan","files="+imports.size()+" name_refused="+closedNames.size()+" folder_refused="+closedFolder);
        try{library.pruneScanIndex(imports);}catch(Exception e){android.util.Log.w("LutLibrary","scan_index_prune_failed",e);}
        importResults=new ArrayList<String>();for(File f:imports)importResults.add("等待导入");importDone=false;importFocusId=null;
    }},new Runnable(){public void run(){notice=imports.isEmpty()?I18n.t("未找到文件：请将 .cube / .cub 直接放入根目录 LUTS 或 LUT 文件夹"):I18n.t("支持 .cube / .cub；TITLE 将作为显示名称");
        // Nothing to import but names to fix: the explanation is one press away.
        if(imports.isEmpty()&&needsRename()){notice="";selection=1;}render();}});}
    /** LUTs (or their folder) are on the card under a name the camera will not open. */
    private boolean needsRename(){return closedFolder!=null||!closedNames.isEmpty();}
    private String closedSummary(){
        StringBuilder all=new StringBuilder(closedFolder==null?"":I18n.f("文件夹 %s",closedFolder));
        for(String name:closedNames){if(all.length()>0)all.append(" · ");all.append(name);}
        return all.toString();
    }
    private void importFiles(final int index){runTask(I18n.t("正在校验并导入 LUT"),new Task(){public void run()throws Exception{
        int added=0,existing=0,failed=0;importFocusId=null;
        for(int i=0;i<imports.size();i++){if(index>=0&&i!=index)continue;
            final String fileName=imports.get(i).getName();final String position=(i+1)+" / "+imports.size();
            ui.post(new Runnable(){public void run(){if(!destroyed&&busy){page.subtitle=position;page.empty=fileName;page.footer=I18n.t("正在导入，请勿取出 SD 卡");page.invalidate();}}});
            // Importing all skips files the scan index has seen unchanged
            // (name, length, mtime). Choosing one file always reads it in full,
            // so a replaced file that kept all three can still be imported.
            LutLibrary.Entry known=index<0?library.findImported(imports.get(i)):null;
            if(known!=null){if(importFocusId==null)importFocusId=known.id;importResults.set(i,"已存在 · "+known.name);existing++;continue;}
            try{LutLibrary.Imported result=library.importFile(imports.get(i),null,"自定义 LUT",verifier);
                try{library.noteImported(imports.get(i),result.entry.id);}catch(Exception noteError){android.util.Log.w("LutLibrary","scan_index_note_failed",noteError);}
                if(importFocusId==null)importFocusId=result.entry.id;
                importResults.set(i,(result.added?"已导入 · ":"已存在 · ")+result.entry.name);if(result.added)added++;else existing++;
            }catch(Exception e){if(LibraryChangedException.caused(e))throw e; // the whole library reopens
                failed++;importResults.set(i,"失败 · "+explain(e));android.util.Log.w("LutLibrary","import_failed "+imports.get(i).getName(),e);}
        }
        luts=library.entries();notice=I18n.f("新增 %d · 已存在 %d · 失败 %d",added,existing,failed);importDone=index<0;
    }},new Runnable(){public void run(){if(index>=0&&importFocusId!=null){selectedId=importFocusId;rebuildHome(importFocusId);home.reveal(importFocusId);libraryPage();}else{rebuildHome(null);selection=0;render();}}});}
    private void finishImport(){if(importFocusId!=null)selectedId=importFocusId;rebuildHome(importFocusId);if(importFocusId!=null)home.reveal(importFocusId);libraryPage();}
    private void gallery(){mode="gallery";selection=0;runTask(I18n.t("正在打开照片"),new Task(){public void run()throws Exception{
        // The receipts folder goes with the library on a format; reopening
        // builds a new PhotoCatalog for the card in the camera now.
        if(library==null)throw new LibraryChangedException("photos");
        library.verify();
        photos=catalog.list();}},new Runnable(){public void run(){render();}});}
    private void openGallery(String pairId){openGallery(pairId,0);}
    private boolean showingCaptureRecovery;
    /** The last session's process ended without closing the camera. */
    private boolean recoveryOwnerEnded;
    private String recoveryLogged="";
    private boolean captureRecoveryBlocked(){
        try{
            CaptureRecoveryFence fence=CaptureRecoveryFence.local(getFilesDir());
            boolean blocked=fence.blocked();
            if(fence.cleared().length()>0){
                recoveryOwnerEnded=true;
                String last=fence.cleared().replace('\n',' ');
                SupportDiagnostics.event("capture_fence_cleared","owner_process=ended last={"+(last.length()>600?last.substring(0,600):last)+"}");
            }else if(blocked){
                // One line per change, not one per 3 s look.
                String state=fence.describe();int at=state.indexOf(" last=");
                String key=at<0?state:state.substring(0,at);
                if(!key.equals(recoveryLogged)){recoveryLogged=key;SupportDiagnostics.event("capture_fence_held",state);}
            }else recoveryLogged="";
            return blocked;
        }
        catch(Exception error){android.util.Log.w("LutLibrary","capture_recovery_record_unavailable",error);return true;}
    }
    private boolean requireReleasedCapture(){
        if(!captureRecoveryBlocked())return true;
        showingCaptureRecovery=true;
        if(mode.equals("loading"))mode="library";
        // One line on the notice page: the action comes first so a cut keeps it.
        showNotice(I18n.t("上一张照片仍在核验"),I18n.t("稍候会自动恢复；一直不恢复时，等存储灯熄灭后关机再开机。"));return false;
    }
    private void openGallery(String pairId,int offset){openGallery(pairId,offset,null);}
    /** deletePair: delete this pair once listed (confirmed in capture's history). */
    private void openGallery(String pairId,int offset,String deletePair){if(!requireReleasedCapture())return;
        startActivityForResult(new Intent(this,GalleryActivity.class).putExtra("pair_id",pairId).putExtra("page_offset",offset).putExtra("delete_pair",deletePair),GALLERY_REQUEST);}
    private void startCapture(final LutLibrary.Entry entry){
        if(!requireReleasedCapture())return;
        // Capture never waits for an animation: land everything, stop the frame timer.
        page.finishMotion();
        selectedId=entry.id;home.current(entry.id);
        runTask(I18n.f("正在准备 %s",entry.name),new Task(){public void run()throws Exception{
            SupportDiagnostics.event("capture_requested","lut_id="+entry.id+" grid="+entry.size);
            library.select(entry.id);
            // 常用: a list that cannot be written must not stop capture.
            if(collections!=null)try{collections.noteUsed(entry.id);}catch(IOException e){android.util.Log.w("LutLibrary","recent_note_failed",e);}
        }},new Runnable(){public void run(){
            launchCapture(entry);
        }});
    }
    private void launchCapture(LutLibrary.Entry entry){
        if(!requireReleasedCapture())return;
            capturePending=true;captureAway=false;
        dropFilterOnlyFormat("capture");
        PhotoFormat.Choice format=photoFormat();
            // 常用 changed; the list shows the capture LUT on return.
            mode="library";rebuildHome(entry.id);home.reveal(entry.id);render();page.finishMotion();startActivityForResult(new Intent(LibraryActivity.this,PhotoActivity.class).putExtra("lut_id",entry.id).putExtra("lut_dir",entry.file.getParent())
                    .putExtra("develop_animation",getIntent().getBooleanExtra("develop_animation",true))
                    .putExtra("develop_animation_alternate",getIntent().getBooleanExtra("develop_animation_alternate",false))
                    .putExtra("save_original",saveOriginal())
                    .putExtra("save_raw",saveRaw())
                    .putExtra(PhotoFormat.ASPECT,format.aspect)
                    .putExtra(PhotoFormat.SIZE,format.size)
                    .putExtra(PhotoFormat.QUALITY,format.quality)
                    // 界面动效 for the capture process: it never reads the preference file.
                    .putExtra(UiMotion.EXTRA_ENABLED,motionEnabled())
                    // 字体大小 for the capture process, like 界面动效.
                    .putExtra(UiText.EXTRA,UiText.value())
                    // 极速调色 for the capture process, like 界面动效.
                    .putExtra(GradingMode.EXTRA_FAST,fastGradingEnabled())
                    // 极速抓拍 for the capture process, like 界面动效.
                    .putExtra(QuickCaptureMode.EXTRA_QUICK,quickCaptureEnabled())
                    // 拍摄底色 for the capture process, like 界面动效.
                    .putExtra(CaptureBaseLook.EXTRA,captureBase())
                    // 语言 for the capture process, like 界面动效.
                    .putExtra(I18n.EXTRA,I18n.current())
                    .putExtra("motion_probe",getIntent().getBooleanExtra("motion_probe",false))
                    .putExtra("store_test",getIntent().getStringExtra("store_test")),CAPTURE_REQUEST);
    }
    private int captureRestarts;
    /** The capture screen found its process left over from a session that auto
     * power-off ended; it has exited, so relaunching gets a fresh process. Once only. */
    private void restartCapture(String lutId){
        SupportDiagnostics.event("capture_restart","attempt="+(captureRestarts+1));
        int index=-1;for(int i=0;i<luts.size();i++)if(luts.get(i).id.equals(lutId))index=i;
        if(captureRestarts++>=1||index<0){captureRestarts=0;showNotice(I18n.t("无法进入拍摄"),I18n.t("请关机再开机后重试。"));return;}
        final LutLibrary.Entry entry=luts.get(index);
        ui.postDelayed(new Runnable(){public void run(){if(!destroyed)launchCapture(entry);}},500);
    }
    private void deleteRequest(){
        if(luts.isEmpty())return;LutLibrary.Entry entry=highlighted();
        if(builtinIds.contains(entry.id)){showNotice(I18n.t("内置 LUT 不能删除"),I18n.f("%s 是应用自带的色彩，每次打开都会自动恢复，只能删除自己导入的 LUT。",entry.name));return;}
        deleteEntry=entry;mode="delete_confirm";selection=0;render();
    }
    private void deleteLut(){
        if(!requireReleasedCapture())return;final LutLibrary.Entry entry=deleteEntry;
        runTask(I18n.f("正在删除 %s",entry.name),new Task(){public void run()throws Exception{
            SupportDiagnostics.event("lut_delete","lut_id="+entry.id);
            // Its photos still waiting for a Lightroom sidecar get it first.
            finishLightroom(library,entry.id);
            library.remove(entry.id);
            if(entry.id.equals(selectedId)){selectedId=defaultId;if(defaultId!=null)library.select(defaultId);}
            luts=library.entries();
            pruneLightroom();
            if(collections!=null)try{collections.prune(ids(luts));}catch(IOException e){android.util.Log.w("LutLibrary","collections_prune_failed",e);}
        }},new Runnable(){public void run(){
            // The next LUT takes the deleted one's row; an emptied group → 全部.
            deleteEntry=null;previewId="";rebuildHome(null);libraryPage();
        }});
    }
    private long captureMenuAt=-1;
    private boolean libraryDrawn;
    private long captureMenuElapsed(){return android.os.SystemClock.uptimeMillis()-captureMenuAt;}
    private void logLibraryInteractive(){
        if(captureMenuAt<0||!libraryDrawn||!hasWindowFocus()||busy)return;
        SupportDiagnostics.event("capture_library_interactive","menu_elapsed_ms="+captureMenuElapsed());
        captureMenuAt=-1;
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused)logLibraryInteractive();
    }

    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);
        if(request==CAPTURE_REQUEST){capturePending=false;captureAway=false;finishLightroom();
            captureMenuAt=data==null?-1:data.getLongExtra("capture_menu_uptime",-1);
            libraryDrawn=false;
            // Trash key in shooting: the session has closed; leave through the
            // same native exit as MENU → 退出应用 once this screen resumes.
            if(data!=null&&data.getBooleanExtra("exit_app",false)){pendingExit=true;SupportDiagnostics.event("exit_from_capture","");}
            if(data!=null&&data.getBooleanExtra("capture_recovery",false)){requireReleasedCapture();return;}
            if(data!=null&&data.getBooleanExtra("restart_capture",false)){restartCapture(data.getStringExtra("lut_id"));return;}
            captureRestarts=0;
        }
        if(request==CAPTURE_REQUEST&&data!=null&&data.hasExtra("startup_failure")){
            mode="library";render();requestPreview();
            String detail=data.getStringExtra("startup_failure");
            if(data.getBooleanExtra("startup_diagnostic",false))detail+=I18n.t("\n\n返回后：MENU → 导出诊断日志");
            readable(new android.app.AlertDialog.Builder(this).setTitle(data.getStringExtra("startup_title"))
                .setMessage(detail).setPositiveButton(I18n.t("返回 LUT 库"),null).show());return;
        }
        if(request==CAPTURE_REQUEST&&data!=null&&data.hasExtra("shot_failure")){
            android.util.Log.w("LutLibrary","capture_shot_failure_notice");
            mode="library";render();requestPreview();
            readable(new android.app.AlertDialog.Builder(this).setTitle(I18n.t("拍摄未完成"))
                .setMessage(data.getStringExtra("shot_failure")+I18n.t("\n\n可以重新进入拍摄。\n若反复出现，请按 MENU → 导出诊断日志。"))
                .setPositiveButton(I18n.t("返回 LUT 库"),null).show());return;
        }
        if(request==CAPTURE_REQUEST&&result==RESULT_CANCELED){showInterruptedCapture();return;}
        if(result!=RESULT_OK||data==null)return;
        if(request==CAPTURE_REQUEST&&data.getBooleanExtra("open_gallery",false))
            openGallery(data.getStringExtra("pair_id"),data.getIntExtra("page_offset",0),data.getStringExtra("delete_pair"));
        else if(request==GALLERY_REQUEST&&data.getBooleanExtra("return_capture",false)){mode="library";home.reveal(selectedId);LutLibrary.Entry entry=home.highlighted();if(entry!=null)startCapture(entry);}
    }
    private void action(){if(busy)return;
        if(mode.equals("library")){homeResult(home.key(UiKeys.OK));
        }else if(mode.equals("language")){chooseLanguage(I18n.CHOICES[UiList.clamp(selection,I18n.CHOICES.length)]);
        }else if(mode.equals("import")){if(selection==0)scan();else libraryPage();
        }else if(mode.equals("files")){if(selection==0){if(importDone)finishImport();else if(!imports.isEmpty())importFiles(-1);else scan();}
            else if(selection>imports.size()){mode="rename";selection=0;render();}
            else if(importResults.get(selection-1).startsWith("失败"))showNotice(I18n.t("这个文件未能导入"),I18n.parts(importResults.get(selection-1)));else if(!importDone)importFiles(selection-1);
        }else if(mode.equals("rename")){scan();
        }else if(mode.equals("gallery")){if(!photos.isEmpty())openGallery(photos.get(selection).id);
        }else if(mode.equals("options")){
            if(selection>=optionIds.size())return;String row=optionIds.get(selection);
            if(row.equals("导入 LUT")){mode="import";selection=0;}else if(row.equals("使用说明")){mode="help";selection=0;}
            else if(row.equals("应用内相册")){gallery();return;}else if(row.equals("退出应用")){exitToCamera();return;}
            else if(row.equals("测试连接")){openDebugHelper();return;}
            else if(row.equals("保存方式")){cycleSaveMode();return;}
            else if(row.equals(PHOTO_FORMAT)){openPhotoFormat();return;}
            else if(row.equals("拍摄底色")){cycleCaptureBase();return;}
            else if(row.equals("极速调色")){toggleFastGrading();return;}
            else if(row.equals("极速抓拍")){toggleQuickCapture();return;}
            else if(row.equals("界面动效")){toggleMotion();return;}
            else if(row.equals("导出诊断日志")){exportDiagnostics();return;}
            else if(row.equals(LibraryHome.LANGUAGE)){cycleLanguage();return;}
            else if(row.equals(LibraryHome.TEXT_SIZE)){cycleTextSize();return;}
            render();
        }else if(mode.equals("photo_format")||mode.equals("photo_format_choice")){formatAction();
        }else if(mode.equals("delete_confirm")){if(selection==1)deleteLut();else libraryPage();
        }else if(mode.equals("diagnostics")){if(selection==0)exportDiagnostics();else libraryPage();
        }else if(mode.equals("exit_error")){if(selection==0)exitToCamera();else if(selection==1&&SonyAppPolicy.hasDebugHelper(this))openDebugHelper();else libraryPage();
        }else if(mode.equals("help")){mode="options";optionsFocus="使用说明";render();
        }else if(mode.equals("notice")){if(selection==1){exportDiagnostics();return;}if(previous.equals("loading")){initializeLibrary();return;}mode=previous;selection=0;render();}
    }
    private void exportDiagnostics(){
        final String returnMode=mode;final int returnSelection=selection;
        runTask(I18n.t("正在导出诊断日志"),new Task(){public void run()throws Exception{
            try{diagnosticExport=SupportDiagnostics.exportReport().getName();}
            catch(IOException error){throw new IOException(I18n.t("无法导出到 SD 卡，请检查写保护和剩余空间后重试。"),StorageFault.at(Environment.getExternalStorageDirectory(),error));}
        }},new Runnable(){public void run(){
            mode=returnMode.equals("options")?"options":"diagnostics";
            selection=returnMode.equals("options")?returnSelection:1;render();
        }});
    }
    private void exitToCamera(){
        if(!requireReleasedCapture())return;
        if(exiting||busy)return;exiting=true;previewRequests.next();
        if(page!=null){page.busy=true;page.home=null;page.title=I18n.t("正在返回相机");page.subtitle=I18n.t("正在结束应用会话");page.invalidate();}
        exitRequest=new SonyAppPolicy.ExitRequest(this,new SonyAppPolicy.ExitListener(){public void failed(Exception e){
            exiting=false;ui.removeCallbacks(exitTimeout);android.util.Log.e("LutUI","native_exit_failed",e);
            if(page!=null){page.busy=false;showExitFailure(explain(e));}
        }});
        ui.postDelayed(exitTimeout,12000);exitRequest.start();
    }
    private boolean pendingExit;
    /** Retried while a save is still being verified or the library is busy. */
    private final Runnable runPendingExit=new Runnable(){public void run(){
        if(destroyed||!pendingExit)return;
        boolean blocked=captureRecoveryBlocked();
        if(blocked||busy){if(blocked)requireReleasedCapture();ui.removeCallbacks(this);ui.postDelayed(this,3000);return;}
        pendingExit=false;exitToCamera();
    }};
    private void showExitFailure(String detail){mode="exit_error";selection=0;notice=detail;render();}
    private void openDebugHelper(){
        if(!requireReleasedCapture())return;
        try{SonyAppPolicy.openDebugHelper(this);}
        catch(RuntimeException error){android.util.Log.e("LutUI","debug_helper_start_failed",error);showExitFailure(I18n.t("测试连接未能打开，请检查安装状态。"));}
    }
    @Override public void onBackPressed(){if(exiting)return;if(page==null){exitToCamera();return;}if(busy)return;if(mode.equals("library")){
            // MENU closes the LUT actions first; on the list or sidebar it opens the app settings.
            if(home.key(UiKeys.BACK)==LibraryHome.MOVED){render();requestPreview();return;}
            diagnosticExport="";mode="options";selection=0;render();}
        else if(mode.equals("language"))exitToCamera();
        else if(mode.equals("photo_format_choice"))closeFormatChoice();
        else if(mode.equals("photo_format")){mode="options";optionsFocus=PHOTO_FORMAT;render();}
        else if(mode.equals("rename")){mode="files";selection=1+imports.size();render();}
        else if(mode.equals("notice")){if(previous.equals("loading"))exitToCamera();else action();}else if(mode.equals("help")){mode="options";optionsFocus="使用说明";render();}else libraryPage();}
    /** wrap: a new press of ↑ / ↓ runs on from the last row to the first and back.
     * Not where the other end deletes something. */
    private void moveSelection(int delta,boolean wrap){if(page.rows.isEmpty())return;selection=UiList.step(selection,delta,page.rows.size(),wrap&&!mode.equals("delete_confirm"));render();}
    @Override public boolean dispatchKeyEvent(KeyEvent e){if(UiKeys.modeDial(e))return true; // Sony owns the PASM dial; never let it close the app.
        if(UiKeys.exit(e)){if(!exiting&&e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){SupportDiagnostics.event("exit_key","screen=library key="+e.getKeyCode()+" scan="+e.getScanCode());exitToCamera();}return true;}
        if(exiting)return true;int key=UiKeys.key(e),dial=UiKeys.dial(e);if(key==UiKeys.NONE&&dial==0)return super.dispatchKeyEvent(e);if(e.getAction()!=KeyEvent.ACTION_DOWN)return true;if(page==null){if(key==UiKeys.BACK)exitToCamera();return true;}
        page.keyPressed(); // a page entry in flight ends here; the key acts at once
        if(busy)return true;
        if(key==UiKeys.PLAY){if(!mode.equals("language"))openGallery(null);}
        else if(mode.equals("library")){
            // Home screen (Scheme C): ←/→ move between the category sidebar
            // and the LUT list; ↑↓ and the dials move inside the focused pane.
            if(dial!=0)homeResult(home.dial(dial));
            else if(key==UiKeys.UP||key==UiKeys.DOWN)homeResult(home.key(key,e.getRepeatCount()>0));
            else if(e.getRepeatCount()==0){if(key==UiKeys.BACK)onBackPressed();else homeResult(home.key(key));}
        }
        else if(dial!=0)moveSelection(dial,false);
        else if(key==UiKeys.UP||key==UiKeys.DOWN)moveSelection(key==UiKeys.UP?-1:1,e.getRepeatCount()==0);
        else if(e.getRepeatCount()==0){if(key==UiKeys.BACK)onBackPressed();else if(key==UiKeys.OK)action();
            else if(key==UiKeys.RIGHT&&mode.equals("files"))scan();}
        return true;
    }
    private void showInterruptedCapture(){
        SupportDiagnostics.event("capture_interrupted","capture returned without a normal result");
        android.util.Log.w("LutLibrary","capture_interrupted_notice");
        if(page!=null&&!busy){mode="library";render();requestPreview();}
        readable(new android.app.AlertDialog.Builder(this).setTitle(I18n.t("拍摄会话意外结束"))
            .setMessage(I18n.t("相机未能正常完成拍摄会话。\n\n请先设为 P 模式、关闭 HDR，再重新进入。\n若仍发生，请按 MENU → 导出诊断日志。"))
            .setPositiveButton(I18n.t("返回 LUT 库"),null).show());
    }
    @Override protected void onSaveInstanceState(Bundle state){
        state.putBoolean("capture_pending",capturePending);state.putBoolean("capture_away",captureAway);super.onSaveInstanceState(state);
    }
    private final Runnable recoveryRefresh=new Runnable(){public void run(){
        if(destroyed)return;
        if(captureRecoveryBlocked()){ui.postDelayed(this,3000);return;}
        if(showingCaptureRecovery){showingCaptureRecovery=false;showNotice(I18n.t("保存会话已结束"),
            recoveryOwnerEnded?I18n.t("可重新进入拍摄。上次拍摄中途结束，最后一张请在回放中确认。"):I18n.t("已完成核验和清理，可重新进入拍摄。"));recoveryOwnerEnded=false;}
        SonyAppPolicy.register(LibraryActivity.this);
        if(page!=null&&!displayStarted)try{page.startDisplayTracking();displayStarted=true;}catch(Exception error){android.util.Log.w("LutLibrary","display_resume_after_recovery",error);}
    }};
    @Override protected void onResume(){super.onResume();
        if(captureMenuAt>=0)SupportDiagnostics.event("capture_library_resume","menu_elapsed_ms="+captureMenuElapsed());
        if(pendingExit){ui.removeCallbacks(runPendingExit);ui.post(runPendingExit);}
        if(captureRecoveryBlocked()){ui.removeCallbacks(recoveryRefresh);ui.postDelayed(recoveryRefresh,3000);requireReleasedCapture();return;}

        if(capturePending&&captureAway){capturePending=false;captureAway=false;showInterruptedCapture();}
if(exiting&&page!=null){page.busy=false;exiting=false;render();}exiting=false;SonyAppPolicy.register(this);
        // Formatted or replaced card while this activity stayed alive, e.g.
        // 退出应用 → native format → open again (see reopenLibrary).
        if(page!=null&&!busy&&!pendingExit&&library!=null&&!capturePending&&library.cardChanged())reopenLibrary("resume",false);
        if(page!=null)try{page.startDisplayTracking();displayStarted=true;}catch(ClassNotFoundException e){android.util.Log.i("LutLibrary","non-Sony UI preview");}catch(Exception e){showNotice(I18n.t("屏幕初始化失败"),explain(e));}
        if(captureMenuAt>=0&&page!=null&&!pendingExit)page.onNextDraw(new Runnable(){public void run(){
            if(captureMenuAt<0)return;
            libraryDrawn=true;
            SupportDiagnostics.event("capture_library_drawn","menu_elapsed_ms="+captureMenuElapsed()+" mode="+mode);
            logLibraryInteractive();
        }});
    }
    @Override protected void onStop(){SupportDiagnostics.lifecycle(this,"stop");super.onStop();}
    @Override protected void onPause(){SupportDiagnostics.lifecycle(this,"pause");ui.removeCallbacks(recoveryRefresh);ui.removeCallbacks(runPendingExit);if(capturePending)captureAway=true;ui.removeCallbacks(exitTimeout);if(exitRequest!=null)exitRequest.cancel();if(exiting)android.util.Log.i("LutUI","native_exit_activity_paused");if(page!=null)page.finishMotion();if(displayStarted){page.stopDisplayTracking();displayStarted=false;}super.onPause();}
    @Override protected void onDestroy(){SupportDiagnostics.lifecycle(this,"destroy");destroyed=true;previewRequests.next();io.shutdown();ui.removeCallbacksAndMessages(null);if(page!=null){page.finishMotion();page.clearPreview();}if(previews!=null)previews.clear();super.onDestroy();}
}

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
    private final LutLibrary.Verifier verifier=new LutLibrary.Verifier(){public int inspect(File file,String contentId)throws Exception{return LutBinaryCache.inspect(file,contentId);}};
    private final PreviewRequest previewRequests=new PreviewRequest();
    private String mode="loading",previous="library",notice="",previewId="",importFocusId,optionsFocus;private int selection;private boolean busy,destroyed,importDone;
    private String diagnosticExport="";
    private boolean displayStarted,exiting;private String selectedId;
    private LutLibrary.Entry previewEntry,deleteEntry;
    private final Set<String> builtinIds=new HashSet<String>();private String defaultId;
    /** Library filters (left column of the home screen): built-in catalog
     * groups, favourites and recently used LUTs from LutCollections. */
    private final Map<String,String> builtinGroups=new LinkedHashMap<String,String>();
    private LutCollections collections;
    private LutCategories categories=new LutCategories(new ArrayList<LutLibrary.Entry>(),builtinGroups,new ArrayList<String>(),new ArrayList<String>());
    /** Home screen focus: category sidebar / LUT list (Scheme C). */
    private final LibraryHome home=new LibraryHome(categories);
    private NativePreviewProfile fittedPreview;
    private PreviewProfileStore.Choice previewChoice;
    private String fitError="";
    private boolean previewForCapture,capturePending,captureAway;
    private SonyAppPolicy.ExitRequest exitRequest;
    private final Runnable exitTimeout=new Runnable(){public void run(){
        if(!destroyed&&exiting&&displayStarted){
            if(exitRequest!=null)exitRequest.cancel();
            exiting=false;android.util.Log.e("LutUI","native_exit_not_acknowledged");
            page.busy=false;
            showExitFailure("相机未响应退出请求，可重试或打开测试连接。");
        }
    }};
    private long createdAt,fontMs;
    @Override public void onCreate(Bundle state){super.onCreate(state);createdAt=SystemClock.elapsedRealtime();
        if(state!=null){capturePending=state.getBoolean("capture_pending");captureAway=state.getBoolean("capture_away");}
        // A recreated instance that never got to enter (destroyed while the
        // library was still loading) still owes this launch its direct entry.
        autoEnterPending=state==null||!state.getBoolean("auto_enter_done");autoEnterTrigger=state==null?"create":"recreate";
        noteBoot(getIntent(),"create");if(!capturePending)readEntryGuard("create");
        registerSuspend();
        try{UiFont.get(this);fontMs=SystemClock.elapsedRealtime()-createdAt;}catch(RuntimeException e){android.util.Log.e("LutLibrary","font_failed",e);android.widget.TextView error=new android.widget.TextView(this);error.setText("Font could not load. Please update LUT Camera.\nMENU: Exit");setContentView(error);return;}
        page=new CameraPage(this);setContentView(page);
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
        mode="loading";runTask("正在打开 LUT 库",new Task(){public void run()throws Exception{
            long t0=SystemClock.elapsedRealtime();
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
            SupportDiagnostics.event("library_open","luts="+luts.size()+" since_create_ms="+(t0-createdAt)+" font_ms="+fontMs+" reference_ms="+(t1-t0)+" open_ms="+(t2-t1)
                +" retire_ms="+(t3-t2)+" purge_ms="+(t4-t3)+" builtins_ms="+(t5-t4)+" select_ms="+(t6-t5)+" total_ms="+(t6-t0));
        }},new Runnable(){public void run(){mode="library";refreshCategories();home.open(categories,selectedId);render();requestPreview();
            if(reopenNotice){reopenNotice=false;showNotice("LUT 库已重新打开","存储卡已更换或格式化，刚才的操作没有完成。内置 LUT 已恢复，请重新选择后再试。");}
            if(showingCaptureRecovery)requireReleasedCapture();else autoEnterCapture();}});
    }
    /** Shows why the library reopened once it is open again. */
    private boolean reopenNotice;
    /** The card was formatted or replaced while this activity stayed alive:
     * Sony resumes the old LibraryActivity (onResume, no onCreate) after the
     * user formats the card in the native menu or swaps it. The cached list,
     * choice, favourites and photo receipts belong to the old card, so the
     * library opens again from the card (folders, built-in LUTs, lists). */
    private void reopenLibrary(String origin,boolean notify){
        SupportDiagnostics.restoreSd();
        SupportDiagnostics.event("library_reopen","reason=card_changed origin="+origin+" mode="+mode);
        android.util.Log.w("LutLibrary","library_reopen reason=card_changed origin="+origin);
        reopenNotice=notify;previewEntry=null;deleteEntry=null;importFocusId=null;
        imports=new ArrayList<File>();importResults=new ArrayList<String>();photos=new ArrayList<PhotoCatalog.Pair>();
        initializeLibrary();
    }
    private String installBuiltin(BuiltinLuts.Entry item)throws Exception{
        LutLibrary.Entry existing=library.find(item.sha256);
        if(existing!=null){if(existing.size!=item.grid)throw new IOException("内置 LUT 阶数不符");return existing.id;}
        File builtins=ProductFiles.builtins();LutLibrary.ensureDirectory(builtins);
        File input=Assets.extract(new File(getApplicationInfo().sourceDir),item.asset,builtins);
        LutLibrary.Entry entry=library.importFile(input,item.name,item.source,verifier).entry;
        if(!entry.id.equals(item.sha256)||entry.size!=item.grid)throw new IOException("内置 LUT 与内容清单不符");return entry.id;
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
        // The highlighted LUT's actions (→): 收藏, 取景方式, 删除.
        if(result==LibraryHome.FAVORITE){toggleFavorite();return;}
        if(result==LibraryHome.PREVIEW){previewSettings();return;}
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
                    showNotice("收藏未保存",explain(e));}});}
        }});
    }
    interface Task {void run()throws Exception;}
    /** Owner decisions 2026-11-20: most users want the graded JPEG only;
     * the original JPEG or the camera RAW is saved only when chosen. */
    private static final String CAPTURE_OPTIONS="capture_options",SAVE_MODE="save_mode",LEGACY_SAVE_ORIGINAL="save_original";
    static final String SAVE_GRADED="graded",SAVE_WITH_ORIGINAL="original",SAVE_WITH_RAW="raw";
    private String saveMode(){
        android.content.SharedPreferences prefs=getSharedPreferences(CAPTURE_OPTIONS,0);
        String mode=prefs.getString(SAVE_MODE,null);
        if(mode==null)return prefs.getBoolean(LEGACY_SAVE_ORIGINAL,false)?SAVE_WITH_ORIGINAL:SAVE_GRADED;
        return mode.equals(SAVE_WITH_ORIGINAL)||mode.equals(SAVE_WITH_RAW)?mode:SAVE_GRADED;
    }
    private boolean saveOriginal(){return saveMode().equals(SAVE_WITH_ORIGINAL);}
    private boolean saveRaw(){return saveMode().equals(SAVE_WITH_RAW);}
    private static String saveModeBadge(String mode){return mode.equals(SAVE_WITH_ORIGINAL)?"＋原片":mode.equals(SAVE_WITH_RAW)?"＋RAW":"仅成片";}
    private void cycleSaveMode(){
        String mode=saveMode(),next=mode.equals(SAVE_GRADED)?SAVE_WITH_ORIGINAL:mode.equals(SAVE_WITH_ORIGINAL)?SAVE_WITH_RAW:SAVE_GRADED;
        if(!getSharedPreferences(CAPTURE_OPTIONS,0).edit().putString(SAVE_MODE,next).remove(LEGACY_SAVE_ORIGINAL).commit()){showNotice("设置未保存","请检查后重试。");return;}
        SupportDiagnostics.event("save_mode","value="+next);
        render();
    }
    /** 拍摄底色 (应用设置, owner 2026-12-03): standard by default, so the
     * LUT sees the standard look; 跟随相机 keeps the camera's own. */
    private String captureBase(){return CaptureBaseLook.mode(getSharedPreferences(CaptureBaseLook.OPTIONS,0).getString(CaptureBaseLook.OPTION_KEY,null));}
    private void cycleCaptureBase(){
        String next=CaptureBaseLook.next(captureBase());
        if(!getSharedPreferences(CaptureBaseLook.OPTIONS,0).edit().putString(CaptureBaseLook.OPTION_KEY,next).commit()){showNotice("设置未保存","请检查后重试。");return;}
        SupportDiagnostics.event("capture_base","value="+next);
        render();
    }
    /** 界面动效 (应用设置): on by default; off draws every change at once. */
    private boolean motionEnabled(){return getSharedPreferences(UiMotion.OPTIONS,0).getBoolean(UiMotion.OPTION_ENABLED,true);}
    private void toggleMotion(){
        boolean next=!motionEnabled();
        if(!getSharedPreferences(UiMotion.OPTIONS,0).edit().putBoolean(UiMotion.OPTION_ENABLED,next).commit()){showNotice("设置未保存","请检查后重试。");return;}
        SupportDiagnostics.event("ui_motion","value="+next);
        page.motion(next);render();
    }
    /** How far a page is from the home screen, for the direction of its entry. */
    private static int depth(String mode){return mode.equals("library")?0:mode.equals("options")?1:2;}
    /** The page drawn last, to play an entry only when the page changes. */
    private String shownMode;
    private void pageShown(){
        if(shownMode!=null&&!shownMode.equals(mode)&&!shownMode.equals("loading"))page.pageTransition(depth(mode)>depth(shownMode)?1:-1);
        shownMode=mode;
    }
    private void runTask(String label,final Task task,final Runnable complete){if(busy)return;busy=true;page.busy=true;page.home=null;page.title=label;page.subtitle="";page.rows=new ArrayList<CameraPage.Row>();page.empty=label;page.note="";page.footer="处理中";page.invalidate();
        io.execute(new Runnable(){public void run(){try{task.run();ui.post(new Runnable(){public void run(){if(destroyed)return;busy=false;page.busy=false;complete.run();}});}
            catch(final Exception e){SupportDiagnostics.failure("library_operation",e);android.util.Log.e("LutLibrary","operation_failed",e);ui.post(new Runnable(){public void run(){if(destroyed)return;busy=false;page.busy=false;
                // Opening the library itself never loops: its notice retries on OK.
                if(LibraryChangedException.caused(e)&&!mode.equals("loading")){reopenLibrary("task",true);return;}
                showNotice("操作未完成",explain(e));}});}}});
    }
    static String explain(Exception e){
        if(LibraryChangedException.caused(e))return LibraryChangedException.MESSAGE;
        String text=e.getMessage();if(text==null)text=e.getClass().getSimpleName();
        if(text.contains("truncated")||text.contains("too many cube rows"))return "数据行数与阶数不符，请重新导出 CUBE";
        if(text.contains("1D / combined"))return "只支持独立 3D LUT，请导出为 3D CUBE";
        if(text.contains("cube size"))return "支持 2–65 阶 3D LUT，请检查 LUT_3D_SIZE";
        if(text.contains("domain"))return "输入范围无效，请检查 DOMAIN_MIN / MAX";
        if(text.contains("cube data row")||text.contains("cube output"))return "CUBE 数值格式不正确，请重新导出";
        // API10 reports "path (No space left on device)", later releases ENOSPC.
        if(text.contains("ENOSPC")||text.contains("No space left on device"))return "存储空间不足，请检查 SD 卡剩余空间";
        if(text.contains("EROFS")||text.contains("Read-only file system"))return "存储卡处于只读状态，请检查写保护开关";
        // A missing folder or file on the card ("path (No such file or
        // directory)" on API10, ENOENT later): never show the raw path.
        if(e instanceof FileNotFoundException||text.contains("ENOENT")||text.contains("No such file or directory"))
            return "存储卡上找不到需要的文件或文件夹，存储卡可能已更换、格式化或没有插好。请返回后重试，仍不行请关机再开机。";
        return LutLibrary.label(text);
    }
    private void showNotice(String title,String detail){previous=mode.equals("notice")?previous:mode;mode="notice";selection=0;notice=detail;render();page.title=title;page.invalidate();}
    private void render(){if(destroyed||busy)return;List<CameraPage.Row> rows=new ArrayList<CameraPage.Row>();
        page.home=null;page.section=mode.equals("library")?"LUT 库 · "+luts.size():"LUT CAMERA";page.title="选择你的色彩";page.subtitle="方向键 / 拨轮选择 · 中央键开始拍摄";page.empty="还没有 LUT";
        page.note=saveOriginal()?"全尺寸 · 原片与成片分别保存":saveRaw()?"全尺寸 · LUT 成片 + RAW":"全尺寸 · 保存 LUT 成片";page.footer="↑↓ 选择   ● 确认   MENU 返回";
        page.emptyDetail="MENU → 导入 LUT";
        if(mode.equals("library")){
            page.section="LUT 库";page.title=home.group();page.home=homeView();groupShown=home.group();
            page.selected=home.index();page.rows=rows;page.setContentDescription("LUT 库 · "+home.group());pageShown();page.invalidate();
            SupportDiagnostics.event("ui_page","mode=library pane="+home.pane()+" group="+home.group()+" selection="+home.index()+" rows="+home.shown().size()+(home.pane()==LibraryHome.Pane.ACTIONS?" action="+home.action()+"/"+home.actions().size():""));
            StringBuilder groups=new StringBuilder();for(String g:home.groups()){if(groups.length()>0)groups.append('/');groups.append(g);}
            android.util.Log.i("LutUI","page_ready mode=library pane="+home.pane()+" group="+home.group()+" selection="+home.index()+" rows="+home.shown().size()+(home.pane()==LibraryHome.Pane.ACTIONS?" action="+home.action()+"/"+home.actions().size():"")+" groups="+groups);
            return;
        }else if(mode.equals("import")){
            page.section="导入 LUT";page.title="加入新的色彩";page.subtitle="将 .cube / .cub 文件放入 SD 卡根目录的 LUTS 文件夹";
            rows.add(new CameraPage.Row("扫描 LUTS 文件夹","检查文件并显示可导入的 LUT","扫描"));
            rows.add(new CameraPage.Row("返回 LUT 库","已导入的色彩可以继续使用","返回"));
            page.note="支持 2–65³ 独立 3D CUBE · 不覆盖导入源文件";page.footer="↑↓ 选择   ● 确认   MENU 返回";
        }else if(mode.equals("files")){
            page.section="导入 LUT";page.title=importDone?"导入完成":"发现 "+imports.size()+" 个 LUT";page.subtitle=importDone?notice:"可全部导入，也可只选择其中一个";
            rows.add(new CameraPage.Row(importDone?(importFocusId==null?"返回 LUT 库":"使用导入的 LUT"):imports.isEmpty()?"重新扫描":"全部导入",importDone?"返回后已定位到新增色彩":"完整校验后加入卡内 LUT 库",importDone?"完成":"导入"));
            for(int i=0;i<imports.size();i++){String result=importResults.get(i);boolean bad=result.startsWith("失败");rows.add(new CameraPage.Row(imports.get(i).getName(),result,bad?"查看原因":result.equals("等待导入")?"导入":"已处理",!bad));}
            page.note=importDone?"新增、重复和失败文件已分别核对":notice;page.footer="↑↓ 选择   ● 确认   → 重扫   MENU 返回";
        }else if(mode.equals("gallery")){
            page.section="照片";page.title="拍过的色彩";page.subtitle="LUT 成片 · 保存方式选「＋原片」时可对照原片";page.empty="还没有照片";page.emptyDetail="拍下第一张照片后，在这里回看";
            SimpleDateFormat date=new SimpleDateFormat("MM.dd  HH:mm",Locale.CHINA);
            for(PhotoCatalog.Pair p:photos)rows.add(new CameraPage.Row(p.lut,(p.time>946684800000L?date.format(new Date(p.time)):"日期未设置")+" · "+p.graded.getName(),p.grid+"³"));
            page.note=photos.size()+" 张照片 · 仅列出本应用拍摄的内容";page.footer="↑↓ 选择   ● 打开   MENU 返回";
        }else if(mode.equals("options")){
            page.section="设置";page.title=diagnosticExport.length()==0?"应用设置":"日志包已导出";
            page.subtitle=diagnosticExport.length()==0?"LUT Camera · "+version():"SD 卡 / SONYLUT / DIAG / REPORT.ZIP";
            // App settings only (owner 2026-12-02 after the A6300 test): the
            // highlighted LUT's own actions are behind → on the home screen.
            for(String item:LibraryHome.SETTINGS){
                if(item.equals("导入 LUT"))rows.add(new CameraPage.Row(item,"从 SD 卡 LUTS 文件夹加入色彩","打开"));
                else if(item.equals("应用内相册"))rows.add(new CameraPage.Row(item,"本应用拍摄的照片 · 也可按 PLAY 键","打开"));
                else if(item.equals("保存方式"))rows.add(new CameraPage.Row(item,saveOriginal()?"另存一张未调色的 JPEG 原片":saveRaw()?"另存相机 RAW（同编号 ARW），用电脑软件后期":"只存 LUT 成片，出片最快、最省空间",saveModeBadge(saveMode())));
                else if(item.equals("拍摄底色"))rows.add(new CameraPage.Row(item,CaptureBaseLook.modeDetail(captureBase()),CaptureBaseLook.modeLabel(captureBase())));
                else if(item.equals("界面动效"))rows.add(new CameraPage.Row(item,motionEnabled()?"焦点滑动、右栏展开和页面过渡":"所有画面立即切换，不播放过渡",motionEnabled()?"开":"关"));
                else if(item.equals("打开时直接拍摄"))rows.add(new CameraPage.Row(item,directCapture()?"打开应用即用上次的 LUT 拍摄，MENU 回到 LUT 库":"打开应用先显示 LUT 库",directCapture()?"开":"关"));
                else if(item.equals("开机回到应用"))rows.add(new CameraPage.Row(item,powerOnSetting()?(unfinishedEntry!=null?"上次拍摄未正常返回，本次开机不回到应用":"在应用里关机，再开机直接回到应用"):"关机再开机回到相机原生界面",powerOnSetting()?"开":"关"));
                else if(item.equals("导出诊断日志"))rows.add(new CameraPage.Row(item,"出问题后导出日志包，交给开发者分析","导出"));
                else if(item.equals("使用说明"))rows.add(new CameraPage.Row(item,"色彩输入、按键和保存方式","查看"));
                else if(item.equals("退出应用"))rows.add(new CameraPage.Row(item,"回到相机原生拍摄界面","退出"));
            }
            if(SonyAppPolicy.hasDebugHelper(this))rows.add(new CameraPage.Row("测试连接","打开已安装的相机调试工具","打开"));
            if(optionsFocus!=null){for(int i=0;i<rows.size();i++)if(rows.get(i).title.equals(optionsFocus))selection=i;optionsFocus=null;}
            page.note="当前验证机型 Sony A6300";page.footer="↑↓ 选择   ● 确认   MENU 返回";
        }else if(mode.equals("delete_confirm")){
            page.section="删除 LUT";page.title=deleteEntry.name;page.subtitle="确定从 LUT 库删除这个色彩？";
            rows.add(new CameraPage.Row("取消","保留这个 LUT","返回"));
            rows.add(new CameraPage.Row("删除这个 LUT","连同它的预览缓存和取景设置一起删除","删除"));
            page.note="已拍照片不受影响 · SD 卡 LUTS 文件夹里的源文件不会被删除，可重新导入";page.footer="↑↓ 选择   ● 确认   MENU 返回";
        }else if(mode.equals("diagnostics")){
            page.section="诊断日志";page.title=diagnosticExport.length()==0?"导出问题记录":"日志包已导出";
            page.subtitle=diagnosticExport.length()==0?"自动保留最近的启动、拍摄和错误记录":"SD 卡 / SONYLUT / DIAG / REPORT.ZIP";
            rows.add(new CameraPage.Row("导出日志包","将 REPORT.ZIP 发给开发者，并描述问题发生前的操作","导出"));
            rows.add(new CameraPage.Row("返回 LUT 库","继续选择或拍摄","返回"));
            page.note="不包含照片或 LUT 文件，不会自动上传";page.footer="↑↓ 选择   ● 确认   MENU 返回";
        }else if(mode.equals("preview_options")||mode.equals("preview_warning")||mode.equals("preview_error")){
            page.section="取景预览";page.title=previewEntry.name;page.subtitle=mode.equals("preview_warning")?"预览与成片可能有较明显差异":mode.equals("preview_error")?"近似预览暂未生成":"只改变取景方式，不改变照片效果";
            boolean enabled=previewChoice==null||previewChoice.enabled;
            rows.add(new CameraPage.Row(mode.equals("preview_error")?"重新生成近似预览":mode.equals("preview_warning")?"继续使用近似预览":"近似色彩预览",mode.equals("preview_error")?fitError:"使用机内自动拟合的矩阵与曲线",previewChoice!=null&&enabled?"当前":"选择"));
            rows.add(new CameraPage.Row(mode.equals("preview_warning")||mode.equals("preview_error")?"使用原色取景拍摄":"原色取景","照片仍应用完整 LUT",previewChoice!=null&&!enabled?"当前":"选择"));
            rows.add(new CameraPage.Row("返回 LUT 库","保留当前选择","返回"));
            page.note=previewChoice==null?"预览偏好无法读取，请重新选择":fittedPreview!=null&&fittedPreview.largeError()?"近似效果差异较大，仍可自由选择使用":"半按对焦时恢复原色 · 成片使用完整 LUT";
            page.footer="↑↓ 选择   ● 确认   MENU 返回";
        }else if(mode.equals("exit_error")){
            page.section="退出应用";page.title="退出未完成";page.subtitle=notice;
            rows.add(new CameraPage.Row("重试退出","重新结束当前应用会话","重试"));
            if(SonyAppPolicy.hasDebugHelper(this))rows.add(new CameraPage.Row("打开测试连接","恢复连接以便检查与修复","打开"));
            rows.add(new CameraPage.Row("返回 LUT 库","已有照片和 LUT 保持不变","返回"));
            page.note="";page.footer="↑↓ 选择   ● 确认   MENU 返回";
        }else if(mode.equals("help")){
            page.section="使用说明";page.title="四步，把色彩带进照片";page.subtitle="选择 LUT → 半按对焦 → 全按拍摄 → 回看成片";
            rows.add(new CameraPage.Row("使用普通照片 LUT","输入是索尼显影后的 8 位图像；Log LUT 需先适配","输入"));
            rows.add(new CameraPage.Row("自动曝光与亮度","取景时左右键 / 拨轮调 EV，中央键归零","拍摄"));
            rows.add(saveOriginal()?new CameraPage.Row("一次快门，两张 JPEG","原片和 LUT 成片都保存在 DCIM","保存")
                :saveRaw()?new CameraPage.Row("一次快门，LUT 成片 + RAW","RAW 是同编号的 ARW，不带 LUT 色彩","保存")
                :new CameraPage.Row("一次快门，一张 LUT 成片","需要原片或 RAW：MENU → 保存方式","保存"));
            rows.add(CaptureBaseLook.MODE_FOLLOW.equals(captureBase())?new CameraPage.Row("拍摄底色：跟随相机","相机的创意风格、照片效果会叠加在成片里","底色")
                :new CameraPage.Row("拍摄底色：标准","拍摄时临时用标准风格、关照片效果，退出恢复；PP 需在相机里关闭","底色"));
            rows.add(new CameraPage.Row("分组与 LUT 选项","← 左栏分组；选中 LUT 按 → 收藏、取景方式、删除","分组"));
            rows.add(new CameraPage.Row("快速对照与继续拍摄",saveOriginal()?"左右翻图，中央键对照，半按返回取景":"左右翻图，半按返回取景","回看"));
            rows.add(new CameraPage.Row("删除键退出","拍摄页和 LUT 库按删除键，安全返回原生拍摄","退出"));
            page.note="效果参考图不是实时取景；成片保留本机全尺寸";page.footer="MENU 返回";
        }else{
            page.section="提示";page.title="请检查后重试";page.subtitle=notice;page.note="已有 LUT 和照片均已保留";
            rows.add(new CameraPage.Row(previous.equals("loading")?"重试":"返回",notice,"确认"));rows.add(new CameraPage.Row("导出诊断日志","将问题记录保存到 SD 卡","导出"));page.footer=previous.equals("loading")?"● 重试   MENU 退出":"● 返回   MENU 返回";
        }
        selection=UiList.clamp(selection,rows.size());page.rows=rows;page.selected=selection;page.setContentDescription(page.title);pageShown();page.invalidate();
        SupportDiagnostics.event("ui_page","mode="+mode+" selection="+selection+" rows="+rows.size());
        android.util.Log.i("LutUI","page_ready mode="+mode+" selection="+selection+" rows="+rows.size());
    }
    /** Scheme C home screen content for CameraPage. */
    private CameraPage.Home homeView(){
        CameraPage.Home view=new CameraPage.Home();
        boolean categoriesFocused=home.pane()==LibraryHome.Pane.CATEGORIES;
        for(String g:home.groups())view.categories.add(new CameraPage.Row(g.equals(LutCategories.FAVORITES)?"★ "+g:g,"",Integer.toString(home.count(g))));
        view.category=home.groupIndex();view.categoryFocus=categoriesFocused;
        List<LutLibrary.Entry> shown=home.shown();
        for(LutLibrary.Entry e:shown)view.luts.add(new CameraPage.Row((home.favorite(e.id)?"★ ":"")+e.name,home.groupOf(e)+" · "+e.size+"³",e.id.equals(selectedId)?"当前":""));
        view.selected=home.index();view.group=home.group();
        view.pill=saveModeBadge(saveMode());
        view.status=(categoriesFocused?"选择分组":home.pane()==LibraryHome.Pane.ACTIONS?"LUT 选项":"选择 LUT")+" · 共 "+luts.size()+" 个";
        LutLibrary.Entry entry=home.highlighted();
        if(entry!=null)view.info=new CameraPage.Row((home.favorite(entry.id)?"★ ":"")+entry.name,home.groupOf(entry)+" · "+entry.source,entry.size+"³ 网格"+(entry.id.equals(selectedId)?" · 当前所选":""));
        view.empty="还没有 LUT";view.emptyDetail="MENU → 导入 LUT";
        boolean actionsFocused=home.pane()==LibraryHome.Pane.ACTIONS;view.actionsFocus=actionsFocused;
        // Built for every highlighted LUT: the rows fade out after ← / MENU.
        if(entry!=null){
            boolean favorite=home.favorite(entry.id);
            for(int a:home.actions()){
                if(a==LibraryHome.FAVORITE)view.actions.add(new CameraPage.Row(favorite?"取消收藏":"收藏",favorite?"移出「★ 收藏」分组":"加入「★ 收藏」分组",""));
                else if(a==LibraryHome.PREVIEW)view.actions.add(new CameraPage.Row("取景方式","近似色彩或原色 · 只改这个 LUT",""));
                else if(a==LibraryHome.DELETE)view.actions.add(new CameraPage.Row("删除此 LUT","自己导入的 LUT · 照片不受影响",""));
            }
            view.action=home.action();
        }
        if(luts.isEmpty()){view.hint="MENU 设置 → 导入 LUT";view.counter="";}
        else if(categoriesFocused){view.hint="↑↓ 切换分组   →/● 进入列表   MENU 设置";view.counter=(home.groupIndex()+1)+" / "+home.groups().size();}
        else if(actionsFocused){view.hint="↑↓ 选择   ● 确认   ←/MENU 返回列表";view.counter=(home.action()+1)+" / "+home.actions().size();}
        else{view.hint="● 拍摄 · ← 分组 · → LUT选项 · MENU 设置";view.counter=shown.isEmpty()?"":(home.index()+1)+" / "+shown.size();}
        return view;
    }
    private String version(){try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(Exception e){return "UI 预览";}}
    private void libraryPage(){mode="library";render();requestPreview();}
    private void requestPreview(){
        if(!mode.equals("library")||previews==null)return;
        // An empty list keeps the reference photo of the last LUT shown.
        final LutLibrary.Entry entry=home.highlighted();if(entry==null||entry.id.equals(previewId))return;previewId=entry.id;final long token=previewRequests.next();
        Bitmap cached=previews.cached(entry.id);
        if(cached!=null){previews.pin(entry.id);page.showPreview(cached);return;}
        page.previewLoading=true;page.previewMessage="效果参考";page.clearPreview();
        io.execute(new Runnable(){public void run(){
            if(!previewRequests.current(token))return;
            try{final Bitmap rendered=previews.render(entry);ui.post(new Runnable(){public void run(){
                if(destroyed||!previewRequests.current(token)){rendered.recycle();return;}
                if(previews.store(entry.id,rendered)){previews.pin(entry.id);page.showPreview(rendered);}
            }});}catch(final Exception e){ui.post(new Runnable(){public void run(){if(!destroyed&&previewRequests.current(token)){page.previewLoading=false;page.previewMessage="预览不可用";page.invalidate();android.util.Log.w("LutUI","lut_preview_failed",e);}}});}
        }});
    }
    private void scan(){mode="files";selection=0;runTask("正在扫描 SD 卡",new Task(){public void run()throws Exception{
        library.verify();
        imports=LutLibrary.scanImports(Environment.getExternalStorageDirectory());
        try{library.pruneScanIndex(imports);}catch(Exception e){android.util.Log.w("LutLibrary","scan_index_prune_failed",e);}
        importResults=new ArrayList<String>();for(File f:imports)importResults.add("等待导入");importDone=false;importFocusId=null;
    }},new Runnable(){public void run(){notice=imports.isEmpty()?"未找到文件：请将 .cube / .cub 直接放入根目录 LUTS 或 LUT 文件夹":"支持 .cube / .cub；TITLE 将作为显示名称";render();}});}
    private void importFiles(final int index){runTask("正在校验并导入 LUT",new Task(){public void run()throws Exception{
        int added=0,existing=0,failed=0;importFocusId=null;
        for(int i=0;i<imports.size();i++){if(index>=0&&i!=index)continue;
            final String fileName=imports.get(i).getName();final String position=(i+1)+" / "+imports.size();
            ui.post(new Runnable(){public void run(){if(!destroyed&&busy){page.subtitle=position;page.empty=fileName;page.footer="正在导入，请勿取出 SD 卡";page.invalidate();}}});
            // Importing all skips files the scan index has seen unchanged
            // (name, length, mtime). Choosing one file always reads it in full,
            // so a replaced file that kept all three can still be imported.
            LutLibrary.Entry known=index<0?library.findImported(imports.get(i)):null;
            if(known!=null){if(importFocusId==null)importFocusId=known.id;importResults.set(i,"已存在 · "+known.name);existing++;continue;}
            try{LutLibrary.Imported result=library.importFile(imports.get(i),null,"自定义 LUT",verifier);
                try{library.noteImported(imports.get(i),result.entry.id);}catch(Exception noteError){android.util.Log.w("LutLibrary","scan_index_note_failed",noteError);}
                if(importFocusId==null)importFocusId=result.entry.id;
                // Preview fitting runs when capture is first prepared for this
                // LUT (startCapture → PreviewFitting.ensure), not here.
                importResults.set(i,(result.added?"已导入 · ":"已存在 · ")+result.entry.name);if(result.added)added++;else existing++;
            }catch(Exception e){if(LibraryChangedException.caused(e))throw e; // the whole library reopens
                failed++;importResults.set(i,"失败 · "+explain(e));android.util.Log.w("LutLibrary","import_failed "+imports.get(i).getName(),e);}
        }
        luts=library.entries();notice="新增 "+added+" · 已存在 "+existing+" · 失败 "+failed;importDone=index<0;
    }},new Runnable(){public void run(){if(index>=0&&importFocusId!=null){selectedId=importFocusId;rebuildHome(importFocusId);home.reveal(importFocusId);libraryPage();}else{rebuildHome(null);selection=0;render();}}});}
    private void finishImport(){if(importFocusId!=null)selectedId=importFocusId;rebuildHome(importFocusId);if(importFocusId!=null)home.reveal(importFocusId);libraryPage();}
    private void gallery(){mode="gallery";selection=0;runTask("正在打开照片",new Task(){public void run()throws Exception{
        // The receipts folder goes with the library on a format; reopening
        // builds a new PhotoCatalog for the card in the camera now.
        if(library==null||!library.current())throw new LibraryChangedException("photos");
        photos=catalog.list();}},new Runnable(){public void run(){render();}});}
    private void openGallery(String pairId){openGallery(pairId,0);}
    private boolean showingCaptureRecovery;
    private boolean captureRecoveryBlocked(){
        try{return CaptureRecoveryFence.local(getFilesDir()).blocked();}
        catch(Exception error){android.util.Log.w("LutLibrary","capture_recovery_record_unavailable",error);return true;}
    }
    private boolean requireReleasedCapture(){
        if(!captureRecoveryBlocked())return true;
        showingCaptureRecovery=true;
        if(mode.equals("loading"))mode="library";
        // One line on the notice page: the action comes first so a cut keeps it.
        showNotice("上一张照片仍在核验","稍候会自动恢复；一直不恢复时，等存储灯熄灭后关机再开机。");return false;
    }
    private void openGallery(String pairId,int offset){openGallery(pairId,offset,null);}
    /** deletePair: delete this pair once listed (confirmed in capture's history). */
    private void openGallery(String pairId,int offset,String deletePair){if(!requireReleasedCapture())return;
        startActivityForResult(new Intent(this,GalleryActivity.class).putExtra("pair_id",pairId).putExtra("page_offset",offset).putExtra("delete_pair",deletePair),GALLERY_REQUEST);ownActivityAway=true;}
    /* 打开时直接拍摄: a new library, or Sony bringing this one back to the
     * front (A7 II OFF/ON resumes it without onCreate), opens straight into
     * shooting with the last LUT. Not after MENU from shooting, the photos or
     * the helper; never after an entry that did not come back (entry guard). */
    private boolean autoEnterPending,resumedNow,stoppedSinceResume,suspendedSinceResume,ownActivityAway;
    private String autoEnterTrigger="",bootKind="launcher";
    /** State of a capture entry that never came back, read at create/reopen. */
    private String unfinishedEntry;
    private CaptureEntryGuard entryGuard;
    private CaptureEntryGuard entryGuard(){if(entryGuard==null)entryGuard=new CaptureEntryGuard(ProductFiles.captureEntry(),new File(getFilesDir(),"capture_entry"));return entryGuard;}
    private final Runnable tryAutoEnter=new Runnable(){public void run(){autoEnterCapture();}};
    private boolean directCapture(){return getSharedPreferences(CAPTURE_OPTIONS,0).getBoolean(DirectCapturePolicy.DIRECT_CAPTURE,DirectCapturePolicy.DIRECT_DEFAULT);}
    private boolean powerOnSetting(){return getSharedPreferences(CAPTURE_OPTIONS,0).getBoolean(DirectCapturePolicy.POWER_ON_RETURN,DirectCapturePolicy.POWER_ON_DEFAULT);}
    private void noteBoot(Intent intent,String origin){
        String factor=intent==null?null:intent.getStringExtra(DirectCapturePolicy.EXTRA_BOOT_FACTOR);bootKind=DirectCapturePolicy.bootKind(factor);
        SupportDiagnostics.event("boot_factor","value="+factor+" kind="+bootKind+" origin="+origin);
    }
    private void readEntryGuard(String origin){
        String line=entryGuard().read();unfinishedEntry=CaptureEntryGuard.state(line);
        if(line!=null)SupportDiagnostics.event("capture_entry_guard","step=found origin="+origin+" "+line);
        updatePowerOnReturn();
    }
    private void updatePowerOnReturn(){SonyAppPolicy.powerOnReturn=DirectCapturePolicy.powerOnReturn(powerOnSetting(),unfinishedEntry!=null);}
    private LutLibrary.Entry directEntry(){
        for(LutLibrary.Entry e:luts)if(e.id.equals(selectedId))return e;
        return luts.isEmpty()?null:highlighted();
    }
    private void autoEnterCapture(){
        if(!autoEnterPending||destroyed)return;
        // Waits for the loaded list and the foreground; onResume and the
        // load both try again.
        if(page!=null&&(mode.equals("loading")||busy||!resumedNow))return;
        autoEnterPending=false;
        boolean startupFailed=page==null||(mode.equals("notice")&&previous.equals("loading"));
        LutLibrary.Entry entry=startupFailed?null:directEntry();
        String reason=DirectCapturePolicy.skipReason(directCapture(),startupFailed,unfinishedEntry,captureRecoveryBlocked(),exiting||pendingExit||capturePending,
            mode.equals("library")&&!showingCaptureRecovery,entry!=null);
        if(reason!=null){
            SupportDiagnostics.event("direct_capture_skipped","reason="+reason+" trigger="+autoEnterTrigger+" boot="+bootKind+" mode="+mode);
            // Shown once: the library is on screen, the next open may enter again.
            if(unfinishedEntry!=null&&page!=null){boolean cleared=entryGuard().clear();unfinishedEntry=null;SupportDiagnostics.event("capture_entry_guard","step=cleared_after_skip cleared="+cleared);updatePowerOnReturn();}
            return;
        }
        SupportDiagnostics.event("direct_capture","trigger="+autoEnterTrigger+" boot="+bootKind+" lut_id="+entry.id+(entry.id.equals(selectedId)?" source=last":" source=highlighted"));
        startCapture(entry);
    }
    private void toggleDirectCapture(){
        boolean next=!directCapture();
        if(!getSharedPreferences(CAPTURE_OPTIONS,0).edit().putBoolean(DirectCapturePolicy.DIRECT_CAPTURE,next).commit()){showNotice("设置未保存","请检查后重试。");return;}
        SupportDiagnostics.event("direct_capture_option","value="+next);render();
    }
    private void togglePowerOnReturn(){
        boolean next=!powerOnSetting();
        if(!getSharedPreferences(CAPTURE_OPTIONS,0).edit().putBoolean(DirectCapturePolicy.POWER_ON_RETURN,next).commit()){showNotice("设置未保存","请检查后重试。");return;}
        SupportDiagnostics.event("power_on_return_option","value="+next+" entry_unfinished="+(unfinishedEntry!=null));
        updatePowerOnReturn();SonyAppPolicy.register(this);render();
    }
    /** Power switch OFF / standby while the library is in front: nothing is
     * held open here (journals open-append-close); log it for the next open. */
    private android.content.BroadcastReceiver suspendReceiver;
    private void registerSuspend(){
        try{
            suspendReceiver=new android.content.BroadcastReceiver(){@Override public void onReceive(android.content.Context c,Intent intent){
                suspendedSinceResume=true;
                SupportDiagnostics.event("power_off_cleanup","step=library_suspend mode="+mode+" capture_pending="+capturePending+" resumed="+resumedNow);
                SupportDiagnostics.flushPending();
            }};
            registerReceiver(suspendReceiver,new android.content.IntentFilter(SupportDiagnostics.SONY_SUSPEND));
        }catch(Throwable error){suspendReceiver=null;android.util.Log.w("LutLibrary","suspend_receiver_unavailable",error);}
    }
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);
        if(Intent.ACTION_MAIN.equals(intent.getAction())&&!capturePending){noteBoot(intent,"new_intent");autoEnterPending=true;autoEnterTrigger="new_intent";readEntryGuard("new_intent");}
    }
    private void startCapture(final LutLibrary.Entry entry){
        if(!requireReleasedCapture())return;
        // Capture never waits for an animation: land everything, stop the frame timer.
        page.finishMotion();
        final boolean previewSupported=NativePreviewCapability.available();
        selectedId=entry.id;home.current(entry.id);
        previewEntry=entry;previewForCapture=true;fitError="";fittedPreview=null;
        runTask("正在准备 "+entry.name,new Task(){public void run()throws Exception{
            SupportDiagnostics.event("capture_requested","lut_id="+entry.id+" grid="+entry.size);
            library.select(entry.id);
            // 常用: a list that cannot be written must not stop capture.
            if(collections!=null)try{collections.noteUsed(entry.id);}catch(IOException e){android.util.Log.w("LutLibrary","recent_note_failed",e);}
            previewChoice=PreviewProfileStore.choice(entry);
            if(previewSupported&&previewChoice.enabled)try{SupportDiagnostics.event("preview_fit_begin","");fittedPreview=PreviewFitting.ensure(entry);SupportDiagnostics.event("preview_fit_ready","");}catch(Exception e){SupportDiagnostics.failure("preview_fit",e);fitError=explain(e);android.util.Log.w("SonyPreviewFit","prepare_failed",e);}
        }},new Runnable(){public void run(){
            if(previewSupported&&previewChoice.enabled&&fittedPreview==null){mode="preview_error";selection=0;render();return;}
            if(previewSupported&&previewChoice.enabled&&fittedPreview.largeError()&&previewChoice.acknowledged<fittedPreview.fitVersion){mode="preview_warning";selection=0;render();return;}
            launchCapture(entry);
        }});
    }
    private void launchCapture(LutLibrary.Entry entry){
        if(!requireReleasedCapture())return;
            capturePending=true;captureAway=false;ownActivityAway=true;
            // Entry guard: on the card before shooting starts; capture removes
            // it once it closed cleanly, so a hang or power loss leaves it.
            long markStart=SystemClock.elapsedRealtime();boolean marked=entryGuard().mark("entering",entry.id,System.currentTimeMillis());
            SupportDiagnostics.event("capture_entry_guard","step=marked written="+marked+" ms="+(SystemClock.elapsedRealtime()-markStart)+" lut_id="+entry.id);
            // 常用 changed; the list shows the capture LUT on return.
            mode="library";rebuildHome(entry.id);home.reveal(entry.id);render();page.finishMotion();startActivityForResult(new Intent(LibraryActivity.this,PhotoActivity.class).putExtra("lut_id",entry.id).putExtra("lut_dir",entry.file.getParent())
                    .putExtra("develop_animation",getIntent().getBooleanExtra("develop_animation",true))
                    .putExtra("develop_animation_alternate",getIntent().getBooleanExtra("develop_animation_alternate",false))
                    .putExtra("save_original",saveOriginal())
                    .putExtra("save_raw",saveRaw())
                    // 界面动效 for the capture process: it never reads the preference file.
                    .putExtra(UiMotion.EXTRA_ENABLED,motionEnabled())
                    // 拍摄底色 for the capture process, like 界面动效.
                    .putExtra(CaptureBaseLook.EXTRA,captureBase())
                    .putExtra("motion_probe",getIntent().getBooleanExtra("motion_probe",false))
                    .putExtra(DirectCapturePolicy.EXTRA_POWER_ON,SonyAppPolicy.powerOnReturn)
                    .putExtra("store_test",getIntent().getStringExtra("store_test")),CAPTURE_REQUEST);
    }
    /** A capture result that says how the session ended (not an interruption). */
    private static boolean knownCaptureResult(Intent data){
        if(data==null)return false;
        for(String key:new String[]{"shot_failure","capture_recovery","restart_capture","exit_app","open_gallery"})if(data.hasExtra(key))return true;
        return false;
    }
    private int captureRestarts;
    /** The capture screen found its process left over from a session that auto
     * power-off ended; it has exited, so relaunching gets a fresh process. Once only. */
    private void restartCapture(String lutId){
        SupportDiagnostics.event("capture_restart","attempt="+(captureRestarts+1));
        int index=-1;for(int i=0;i<luts.size();i++)if(luts.get(i).id.equals(lutId))index=i;
        if(captureRestarts++>=1||index<0){captureRestarts=0;showNotice("无法进入拍摄","请关机再开机后重试。");return;}
        final LutLibrary.Entry entry=luts.get(index);
        ui.postDelayed(new Runnable(){public void run(){if(!destroyed)launchCapture(entry);}},500);
    }
    private void previewSettings(){
        if(luts.isEmpty())return;previewForCapture=false;previewEntry=highlighted();fitError="";fittedPreview=null;
        runTask("正在读取预览设置",new Task(){public void run()throws Exception{
            library.verify();
            try{previewChoice=PreviewProfileStore.choice(previewEntry);}catch(IOException damaged){previewChoice=null;notice="预览偏好无法读取，请重新选择";}
            try{fittedPreview=PreviewProfileStore.load(previewEntry);}catch(IOException e){fitError=explain(e);}
        }},new Runnable(){public void run(){mode="preview_options";selection=0;render();}});
    }
    private void deleteRequest(){
        if(luts.isEmpty())return;LutLibrary.Entry entry=highlighted();
        if(builtinIds.contains(entry.id)){showNotice("内置 LUT 不能删除",entry.name+" 是应用自带的色彩，每次打开都会自动恢复，只能删除自己导入的 LUT。");return;}
        deleteEntry=entry;mode="delete_confirm";selection=0;render();
    }
    private void deleteLut(){
        if(!requireReleasedCapture())return;final LutLibrary.Entry entry=deleteEntry;
        runTask("正在删除 "+entry.name,new Task(){public void run()throws Exception{
            SupportDiagnostics.event("lut_delete","lut_id="+entry.id);
            library.remove(entry.id);
            if(entry.id.equals(selectedId)){selectedId=defaultId;if(defaultId!=null)library.select(defaultId);}
            luts=library.entries();
            if(collections!=null)try{collections.prune(ids(luts));}catch(IOException e){android.util.Log.w("LutLibrary","collections_prune_failed",e);}
        }},new Runnable(){public void run(){
            // The next LUT takes the deleted one's row; an emptied group → 全部.
            deleteEntry=null;previewId="";rebuildHome(null);libraryPage();
        }});
    }
    private void choosePreview(final boolean enabled){
        final boolean capture=previewForCapture;fitError="";
        runTask(enabled?"正在准备近似预览":"正在保存取景方式",new Task(){public void run()throws Exception{
            library.verify(); // VIEWA.CFG / the fit go into the entry folder
            if(enabled)try{fittedPreview=PreviewFitting.ensure(previewEntry);}catch(Exception e){fitError=explain(e);return;}
            PreviewProfileStore.choose(previewEntry,enabled,fittedPreview==null?0:fittedPreview.fitVersion);
            previewChoice=PreviewProfileStore.choice(previewEntry);
        }},new Runnable(){public void run(){
            if(fitError.length()>0){mode="preview_error";selection=0;render();return;}
            if(capture)launchCapture(previewEntry);else{mode="preview_options";selection=enabled?0:1;render();}
        }});
    }
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);
        if(request==CAPTURE_REQUEST){capturePending=false;captureAway=false;
            // Entry guard: a normal return clears it; a startup failure or a
            // session that ended without a result keeps the library next open.
            String entryState=data!=null&&data.hasExtra("startup_failure")?"startup_failed":result==RESULT_CANCELED&&!knownCaptureResult(data)?"interrupted":null;
            if(entryState!=null){entryGuard().mark(entryState,selectedId,System.currentTimeMillis());unfinishedEntry=entryState;}
            else{entryGuard().clear();unfinishedEntry=null;}
            SupportDiagnostics.event("capture_entry_guard","step=capture_returned result="+result+" kept="+entryState);
updatePowerOnReturn();
            // Capture closed itself on a pause (power switch OFF, standby) and
            // Sony brought it back: count it as an open, like a resumed library.
            if(entryState==null&&result==RESULT_OK&&data!=null&&data.getBooleanExtra("closed_while_paused",false)){autoEnterPending=true;autoEnterTrigger="power_resume";ownActivityAway=false;}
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
            if(data.getBooleanExtra("startup_diagnostic",false))detail+="\n\n返回后：MENU → 导出诊断日志";
            new android.app.AlertDialog.Builder(this).setTitle(data.getStringExtra("startup_title"))
                .setMessage(detail).setPositiveButton("返回 LUT 库",null).show();return;
        }
        if(request==CAPTURE_REQUEST&&data!=null&&data.hasExtra("shot_failure")){
            android.util.Log.w("LutLibrary","capture_shot_failure_notice");
            mode="library";render();requestPreview();
            new android.app.AlertDialog.Builder(this).setTitle("拍摄未完成")
                .setMessage(data.getStringExtra("shot_failure")+"\n\n可以重新进入拍摄。\n若反复出现，请按 MENU → 导出诊断日志。")
                .setPositiveButton("返回 LUT 库",null).show();return;
        }
        if(request==CAPTURE_REQUEST&&result==RESULT_CANCELED){showInterruptedCapture();return;}
        if(result!=RESULT_OK||data==null)return;
        if(request==CAPTURE_REQUEST&&data.getBooleanExtra("open_gallery",false))
            openGallery(data.getStringExtra("pair_id"),data.getIntExtra("page_offset",0),data.getStringExtra("delete_pair"));
        else if(request==GALLERY_REQUEST&&data.getBooleanExtra("return_capture",false)){mode="library";home.reveal(selectedId);LutLibrary.Entry entry=home.highlighted();if(entry!=null)startCapture(entry);}
    }
    private void action(){if(busy)return;
        if(mode.equals("library")){homeResult(home.key(UiKeys.OK));
        }else if(mode.equals("import")){if(selection==0)scan();else libraryPage();
        }else if(mode.equals("files")){if(selection==0){if(importDone)finishImport();else if(!imports.isEmpty())importFiles(-1);else scan();}
            else if(importResults.get(selection-1).startsWith("失败"))showNotice("这个文件未能导入",importResults.get(selection-1));else if(!importDone)importFiles(selection-1);
        }else if(mode.equals("gallery")){if(!photos.isEmpty())openGallery(photos.get(selection).id);
        }else if(mode.equals("options")){
            String row=page.rows.get(selection).title;
            if(row.equals("导入 LUT")){mode="import";selection=0;}else if(row.equals("使用说明")){mode="help";selection=0;}
            else if(row.equals("应用内相册")){gallery();return;}else if(row.equals("退出应用")){exitToCamera();return;}
            else if(row.equals("测试连接")){openDebugHelper();return;}
            else if(row.equals("保存方式")){cycleSaveMode();return;}
            else if(row.equals("拍摄底色")){cycleCaptureBase();return;}
            else if(row.equals("界面动效")){toggleMotion();return;}
            else if(row.equals("打开时直接拍摄")){toggleDirectCapture();return;}
            else if(row.equals("开机回到应用")){togglePowerOnReturn();return;}
            else if(row.equals("导出诊断日志")){exportDiagnostics();return;}
            render();
        }else if(mode.equals("delete_confirm")){if(selection==1)deleteLut();else libraryPage();
        }else if(mode.equals("diagnostics")){if(selection==0)exportDiagnostics();else libraryPage();
        }else if(mode.equals("preview_options")||mode.equals("preview_warning")||mode.equals("preview_error")){
            if(selection==2)libraryPage();else choosePreview(selection==0);
        }else if(mode.equals("exit_error")){if(selection==0)exitToCamera();else if(selection==1&&SonyAppPolicy.hasDebugHelper(this))openDebugHelper();else libraryPage();
        }else if(mode.equals("help")){mode="options";optionsFocus="使用说明";render();
        }else if(mode.equals("notice")){if(selection==1){exportDiagnostics();return;}if(previous.equals("loading")){initializeLibrary();return;}mode=previous;selection=0;render();}
    }
    private void exportDiagnostics(){
        final String returnMode=mode;final int returnSelection=selection;
        runTask("正在导出诊断日志",new Task(){public void run()throws Exception{
            try{diagnosticExport=SupportDiagnostics.exportReport().getName();}
            catch(IOException error){throw new IOException("无法导出到 SD 卡，请检查写保护和剩余空间后重试。",error);}
        }},new Runnable(){public void run(){
            mode=returnMode.equals("options")?"options":"diagnostics";
            selection=returnMode.equals("options")?returnSelection:1;render();
        }});
    }
    private void exitToCamera(){
        if(!requireReleasedCapture())return;
        if(exiting||busy)return;exiting=true;previewRequests.next();
        if(page!=null){page.busy=true;page.home=null;page.title="正在返回相机";page.subtitle="正在结束应用会话";page.invalidate();}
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
        try{SonyAppPolicy.openDebugHelper(this);ownActivityAway=true;}
        catch(RuntimeException error){android.util.Log.e("LutUI","debug_helper_start_failed",error);showExitFailure("测试连接未能打开，请检查安装状态。");}
    }
    @Override public void onBackPressed(){if(exiting)return;if(page==null){exitToCamera();return;}if(busy)return;if(mode.equals("library")){
            // MENU closes the LUT actions first; on the list or sidebar it opens the app settings.
            if(home.key(UiKeys.BACK)==LibraryHome.MOVED){render();requestPreview();return;}
            diagnosticExport="";mode="options";selection=0;render();}
        else if(mode.equals("notice")){if(previous.equals("loading"))exitToCamera();else action();}else if(mode.equals("help")){mode="options";optionsFocus="使用说明";render();}else libraryPage();}
    private void moveSelection(int delta){if(page.rows.isEmpty())return;selection=UiList.move(selection,delta,page.rows.size());render();}
    @Override public boolean dispatchKeyEvent(KeyEvent e){if(UiKeys.modeDial(e))return true; // Sony owns the PASM dial; never let it close the app.
        if(UiKeys.exit(e)){if(!exiting&&e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){SupportDiagnostics.event("exit_key","screen=library key="+e.getKeyCode()+" scan="+e.getScanCode());exitToCamera();}return true;}
        if(exiting)return true;int key=UiKeys.key(e),dial=UiKeys.dial(e);if(key==UiKeys.NONE&&dial==0)return super.dispatchKeyEvent(e);if(e.getAction()!=KeyEvent.ACTION_DOWN)return true;if(page==null){if(key==UiKeys.BACK)exitToCamera();return true;}
        page.keyPressed(); // a page entry in flight ends here; the key acts at once
        if(busy)return true;
        if(key==UiKeys.PLAY){openGallery(null);}
        else if(mode.equals("library")){
            // Home screen (Scheme C): ←/→ move between the category sidebar
            // and the LUT list; ↑↓ and the dials move inside the focused pane.
            if(dial!=0)homeResult(home.dial(dial));
            else if(key==UiKeys.UP||key==UiKeys.DOWN)homeResult(home.key(key));
            else if(e.getRepeatCount()==0){if(key==UiKeys.BACK)onBackPressed();else homeResult(home.key(key));}
        }
        else if(dial!=0)moveSelection(dial);
        else if(key==UiKeys.UP||key==UiKeys.DOWN)moveSelection(key==UiKeys.UP?-1:1);
        else if(e.getRepeatCount()==0){if(key==UiKeys.BACK)onBackPressed();else if(key==UiKeys.OK)action();
            else if(key==UiKeys.RIGHT&&mode.equals("files"))scan();}
        return true;
    }
    private void showInterruptedCapture(){
        SupportDiagnostics.event("capture_interrupted","capture returned without a normal result");
        android.util.Log.w("LutLibrary","capture_interrupted_notice");
        if(page!=null&&!busy){mode="library";render();requestPreview();}
        new android.app.AlertDialog.Builder(this).setTitle("拍摄会话意外结束")
            .setMessage("相机未能正常完成拍摄会话。\n\n请先设为 P 模式、关闭 HDR，再重新进入。\n若仍发生，请按 MENU → 导出诊断日志。")
            .setPositiveButton("返回 LUT 库",null).show();
    }
    @Override protected void onSaveInstanceState(Bundle state){
        state.putBoolean("capture_pending",capturePending);state.putBoolean("auto_enter_done",!autoEnterPending);state.putBoolean("capture_away",captureAway);super.onSaveInstanceState(state);
    }
    private final Runnable recoveryRefresh=new Runnable(){public void run(){
        if(destroyed)return;
        if(captureRecoveryBlocked()){ui.postDelayed(this,3000);return;}
        if(showingCaptureRecovery){showingCaptureRecovery=false;showNotice("保存会话已结束","已完成核验和清理，可重新进入拍摄。");}
        SonyAppPolicy.register(LibraryActivity.this);
        if(page!=null&&!displayStarted)try{page.startDisplayTracking();displayStarted=true;}catch(Exception error){android.util.Log.w("LutLibrary","display_resume_after_recovery",error);}
    }};
    @Override protected void onResume(){super.onResume();resumedNow=true;
        // Brought back to the front by Sony (stopped or suspended since the
        // last resume) without this app having opened capture or photos.
        boolean reopened=(stoppedSinceResume||suspendedSinceResume)&&!ownActivityAway&&!capturePending&&!pendingExit;
        String reopenTrigger=exiting?"reopen_after_exit":suspendedSinceResume&&!stoppedSinceResume?"wake":"reopen";
        stoppedSinceResume=false;suspendedSinceResume=false;ownActivityAway=false;
        if(reopened&&!autoEnterPending){autoEnterPending=true;autoEnterTrigger=reopenTrigger;readEntryGuard(reopenTrigger);}
        if(autoEnterPending){ui.removeCallbacks(tryAutoEnter);ui.post(tryAutoEnter);}
        if(pendingExit){ui.removeCallbacks(runPendingExit);ui.post(runPendingExit);}
        if(captureRecoveryBlocked()){ui.removeCallbacks(recoveryRefresh);ui.postDelayed(recoveryRefresh,3000);requireReleasedCapture();return;}

        if(capturePending&&captureAway){capturePending=false;captureAway=false;
            // No result at all (capture process died): keep the library next open.
            boolean marked=entryGuard().mark("interrupted",selectedId,System.currentTimeMillis());unfinishedEntry="interrupted";updatePowerOnReturn();
            SupportDiagnostics.event("capture_entry_guard","step=capture_lost kept=interrupted written="+marked);
            showInterruptedCapture();}
if(exiting&&page!=null){page.busy=false;exiting=false;render();}exiting=false;SonyAppPolicy.register(this);
        // Formatted or replaced card while this activity stayed alive, e.g.
        // 退出应用 → native format → open again (see reopenLibrary).
        if(page!=null&&!busy&&!pendingExit&&library!=null&&!capturePending&&!library.current())reopenLibrary("resume",false);
        if(page!=null)try{page.startDisplayTracking();displayStarted=true;}catch(ClassNotFoundException e){android.util.Log.i("LutLibrary","non-Sony UI preview");}catch(Exception e){showNotice("屏幕初始化失败",explain(e));}}
    @Override protected void onStop(){SupportDiagnostics.lifecycle(this,"stop");stoppedSinceResume=true;super.onStop();}
    @Override protected void onPause(){SupportDiagnostics.lifecycle(this,"pause");resumedNow=false;ui.removeCallbacks(tryAutoEnter);ui.removeCallbacks(recoveryRefresh);ui.removeCallbacks(runPendingExit);if(capturePending)captureAway=true;ui.removeCallbacks(exitTimeout);if(exitRequest!=null)exitRequest.cancel();if(exiting)android.util.Log.i("LutUI","native_exit_activity_paused");if(page!=null)page.finishMotion();if(displayStarted){page.stopDisplayTracking();displayStarted=false;}super.onPause();}
    @Override protected void onDestroy(){SupportDiagnostics.lifecycle(this,"destroy");if(suspendReceiver!=null){try{unregisterReceiver(suspendReceiver);}catch(RuntimeException ignored){}suspendReceiver=null;}destroyed=true;previewRequests.next();io.shutdown();ui.removeCallbacksAndMessages(null);if(page!=null){page.finishMotion();page.clearPreview();}if(previews!=null)previews.clear();super.onDestroy();}
}

package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Build;
import android.os.Looper;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;

/** API10 emulator, for review only: the real PhotoHud (capture screen,
 * review, gallery) drawn with the real UIFONT.TTF in Chinese and in English,
 * in both text sizes (字体大小),
 * at 640×480 (4:3 LCD) and 720×480 (3:2 LCD), saved as PNGs to compare the
 * two languages side by side. The text is the app's own I18n text; the
 * camera itself cannot run on the emulator.
 *
 * app_process … UiLanguageShots /data/local/tmp/lang-shots */
public final class UiLanguageShots {
    static Context context;static File out;static int saved;

    public static void main(String[] args){
        try{run(args);}catch(Throwable e){e.printStackTrace(System.out);System.out.println("FAIL_UI_LANGUAGE_SHOTS "+e);System.out.flush();System.exit(1);}
        System.exit(0);
    }
    static void run(String[] args)throws Exception{
        if(Build.VERSION.SDK_INT!=10)throw new IllegalStateException("requires the API10 emulator");
        Looper.prepareMainLooper();
        Class<?> at=Class.forName("android.app.ActivityThread");
        Object thread=at.getMethod("systemMain").invoke(null);
        Context system=(Context)at.getMethod("getSystemContext").invoke(thread);
        context=system.createPackageContext("io.github.englandlobster.lutcamera",0);
        out=new File(args.length>0?args[0]:"/data/local/tmp/lang-shots");out.mkdirs();
        try{
            for(String language:new String[]{I18n.ZH,I18n.EN}){
                I18n.use(language);
                for(int width:new int[]{640,720})for(String size:new String[]{UiText.STANDARD,UiText.LARGE}){
                    UiText.use(size);scenes(language,width);
                }
            }
        }finally{I18n.use(I18n.ZH);UiText.use(null);}
        System.out.println("PASS_UI_LANGUAGE_SHOTS "+saved+" PNGs in "+out);
    }

    static PhotoHud live(){
        PhotoHud h=new PhotoHud(context);h.motion(false);
        h.mode="live";h.name="Kodak Portra400";h.qualityLabel=CaptureJpegQualityLabel();
        h.liveMode="A";h.liveIso="ISO 1600";h.liveCompensation="-0.3 EV";h.liveWhiteBalance="AWB";
        h.readout.shutterNumerator=1;h.readout.shutterDenominator=60;h.readout.aperture=280;h.readout.battery=86;
        h.pixelAspect=1;return h;
    }
    static String CaptureJpegQualityLabel(){return "JPEG "+I18n.t("超精细")+I18n.t(" · 本机最高画质");}
    static String[] t(String... zh){String[] r=new String[zh.length];for(int i=0;i<zh.length;i++)r[i]=I18n.t(zh[i]);return r;}

    static void scenes(String language,int width)throws Exception{
        String tag=language+"-"+width+(UiText.large()?"-large":"");
        // Live view: dial hint, settings notice, writing badge, histogram, grid.
        PhotoHud h=live();
        h.grid=CompositionGrid.THIRDS;h.writing=I18n.t("写入中");h.liveWhiteBalanceShift="A2 G1";
        h.histogramEnabled=true;
        h.showSettingsNotice(I18n.f("已自动调整：%s",I18n.f("%s → 单张",I18n.t("连拍"))+" · "+I18n.f("画质 → %s",I18n.t("超精细"))));
        h.showPersistentLiveHint(I18n.t("前拨轮")+" "+I18n.t("光圈")+" · "+I18n.t("后拨轮")+" "+I18n.t("快门")+" · "+I18n.t("← 白平衡 · → ISO · ")+I18n.t("↓ 设置"));
        shot(h,width,tag+"-live");
        // Shooting settings list with values.
        h=live();h.panelTitle=I18n.t("拍摄设置");
        h.panelRows=t("曝光补偿","移动对焦点","对焦区域","人脸优先","测光模式","ISO AUTO 下限","ISO AUTO 上限","ISO AUTO 最低快门","网格线","直方图");
        h.panelValues=new String[]{"+0.3 EV","",I18n.t("扩展自由点"),I18n.t("开"),I18n.t("整个屏幕平均"),"100","6400",I18n.t("标准"),I18n.t("九宫格＋对角线"),I18n.t("开")};
        h.panelSelected=4;h.panelHint=I18n.t("● 选择 · ←→ 快速切换 · MENU 返回");
        shot(h,width,tag+"-settings");
        // Lower rows of the same list.
        h.panelSelected=8;h.panelHint=I18n.t("↑↓ 选择 · ● 确认并移动对焦点 · MENU 返回");shot(h,width,tag+"-settings-end");
        // White balance list.
        h=live();h.panelTitle=I18n.t("白平衡");
        h.panelRows=new String[]{"AWB",I18n.t("日光"),I18n.t("阴影"),I18n.t("阴天"),I18n.t("白炽灯"),I18n.t("荧光灯 暖白"),I18n.t("荧光灯 冷白"),I18n.t("荧光灯 昼白"),I18n.t("荧光灯 日光"),I18n.t("闪光灯"),I18n.t("色温"),I18n.t("水下自动")};
        h.panelValues=null;h.panelSelected=6;h.panelHint=I18n.t("↑↓ 预览 · → 偏移 · ← 归零 · MENU 取消");
        shot(h,width,tag+"-wb");
        // White balance shift grid and the colour temperature card.
        h=live();h.panelTitle=I18n.t("白平衡");h.shiftGrid=new int[]{2,-1,-7,7,-7,7};h.panelHint=I18n.t("方向键／拨轮调整 · ● 确认 · MENU 取消");h.liveWhiteBalanceShift="A2 M1";
        shot(h,width,tag+"-shift");
        h=live();h.liveKelvin=true;h.kelvinRange=new WhiteBalanceKelvin.Range(2500,9900,100);h.kelvinValue=5600;h.kelvinPanelText="5600K";h.liveWhiteBalance="5600K";h.liveWhiteBalanceShift="A2 G1";h.liveFocusMode="AF-C";
        h.panelHint=I18n.t("↑↓／拨轮调节 · → 偏移");shot(h,width,tag+"-kelvin");
        // Focus magnifier, wide values, quick capture dot.
        h=live();h.focusMagActive=true;h.focusMagHalfWidth=147;h.focusMagHalfHeight=147;h.focusMagLabel="DMF ×6.8";h.focusMagHint=I18n.t("↑↓←→ 移动 · ● 切换倍率 · MENU 退出");shot(h,width,tag+"-magnify");
        h=live();h.quickCaptureStatus=QuickCaptureMode.STATUS_SAVING;h.liveFocusMode="AF-S";h.liveIso="ISO 25600";h.liveWhiteBalance=I18n.t("荧光灯 日光");h.liveWhiteBalanceShift="B7 M7";h.readout.shutterDenominator=8000;h.readout.battery=100;
        h.showPersistentLiveHint(I18n.t("正在恢复取景…"));shot(h,width,tag+"-quick");
        // Exposure mode choice (bodies without a mode dial).
        h=live();h.panelTitle=I18n.t("曝光模式");h.panelRows=t("P 程序自动","A 光圈优先","S 快门优先","M 手动曝光");h.panelValues=null;h.panelSelected=3;
        h.panelHint=I18n.t("↑↓ 选择 · ● 确认 · MENU 返回");shot(h,width,tag+"-mode");
        // Focus failed chip and a live hint.
        h=live();h.focusState=PhotoHud.FOCUS_FAILED;h.focusFrames=new ArrayList<int[]>();
        h.showLiveHint(I18n.f("转盘档位 %s 不可用 · 按 P 档拍摄",I18n.t("全景")));shot(h,width,tag+"-hint");
        // Loading card before live view, first and longest step and the last one.
        h=new PhotoHud(context);h.motion(false);h.pixelAspect=1;h.name="Kodak Portra400";
        h.loading(I18n.t("正在准备拍摄"),CaptureOpenSteps.PREPARE,CaptureOpenSteps.SHOWN);shot(h,width,tag+"-loading1");
        h.loading(I18n.t("正在载入曝光、对焦与白平衡"),CaptureOpenSteps.CONTROLS,CaptureOpenSteps.SHOWN);shot(h,width,tag+"-loading4");
        h.loading(I18n.t("即将就绪"),CaptureOpenSteps.SEQUENCE,CaptureOpenSteps.SHOWN);shot(h,width,tag+"-loading6");
        // Processing.
        h=new PhotoHud(context);h.motion(false);h.pixelAspect=1;h.mode="processing";h.name="Kodak Portra400";
        h.detail=I18n.t("正在应用 LUT");h.processingStage=CaptureProgress.Stage.GRADE;h.progress="1.8"+I18n.t(" 秒");
        h.footer=I18n.t("正在保存原片与成片")+I18n.t("，请保持相机开机");shot(h,width,tag+"-processing");
        // Store check (an error-style page, as showStoreRecovery draws it).
        h=new PhotoHud(context);h.motion(false);h.pixelAspect=1;h.mode="error";h.name="Kodak Portra400";
        h.detail=I18n.t("正在核验照片保存");h.progress=I18n.t("正在等待相机照片索引更新。");h.footer=I18n.t("MENU 返回 LUT 库，后台继续核验");shot(h,width,tag+"-verify");
        // Start-up error, the longest guidance text.
        CaptureStartupError error=CaptureStartupError.from(new RuntimeException("Picture size not supported: setPictureSize"));
        h=new PhotoHud(context);h.motion(false);h.pixelAspect=1;h.mode="error";h.name="Kodak Portra400";
        h.detail=error.title;h.progress=error.message();h.footer=I18n.t("MENU 返回 → MENU 设置 → 导出诊断日志");shot(h,width,tag+"-error");
        // beta.11: the body refused single-frame capture (Multi Frame NR still on).
        error=CaptureStartupError.from(new RuntimeException("RAW sequence refused multi-shoot-nr=true"));
        h=new PhotoHud(context);h.motion(false);h.pixelAspect=1;h.mode="error";h.name="Kodak Portra400";
        h.detail=error.title;h.progress=error.message();h.footer=I18n.t("MENU 返回 → MENU 设置 → 导出诊断日志");shot(h,width,tag+"-error-mfnr");
        // Storage: the body is full, and the case that cannot be told apart.
        String[] faults={"write failed: ENOSPC [/data/data/app/cache]","write failed: ENOSPC","open failed: EROFS [/storage/sdcard0/A]"};
        for(int i=0;i<faults.length;i++){
            error=CaptureStartupError.from(new java.io.IOException(faults[i]));
            h=new PhotoHud(context);h.motion(false);h.pixelAspect=1;h.mode="error";h.name="Kodak Portra400";
            h.detail=error.title;h.progress=error.message();h.footer=I18n.t("MENU 返回 → MENU 设置 → 导出诊断日志");shot(h,width,tag+"-error-storage"+i);
        }
        // Review after a shot.
        h=new PhotoHud(context);h.motion(false);h.pixelAspect=1;h.mode="review";h.name="Kodak Portra400";h.tag="";
        h.detail=I18n.f("成片 %s 秒 · 下张可拍 %s 秒","3.912","4.405");h.footer=I18n.t("←→ / 拨轮翻图  ● 对照  ↑ 信息  半按继续");h.hasOriginal=true;h.original=false;
        shot(h,width,tag+"-review");
        // Gallery with the delete confirmation.
        h=new PhotoHud(context);h.motion(false);h.pixelAspect=1;h.reviewPanel=true;h.screen="gallery";h.mode="review";h.name="Fuji C200";h.tag="";
        h.detail="DSC04087.JPG";h.footer=I18n.t("←→ / 拨轮翻图  ● 对照  ↑ 信息  ↓ 删除  半按拍摄");h.hasOriginal=true;h.original=true;
        shot(h,width,tag+"-gallery");
        h.panelTitle=I18n.t("删除这张照片？");h.panelRows=t("取消","删除");h.panelValues=null;h.panelSelected=0;h.panelHint=I18n.t("成片与同编号 RAW 一起删除，不能恢复");
        shot(h,width,tag+"-gallery-delete");
        // Gallery empty state.
        h=new PhotoHud(context);h.motion(false);h.pixelAspect=1;h.mode="error";h.name=I18n.t("照片");h.detail=I18n.t("还没有照片");
        h.progress=I18n.t("拍下第一张照片后，在这里回看");h.footer=I18n.t("MENU 返回 LUT 库")+I18n.t("  半按拍摄");shot(h,width,tag+"-gallery-empty");
    }

    static void shot(PhotoHud hud,int width,String name)throws Exception{
        hud.layout(0,0,width,480);
        Bitmap b=Bitmap.createBitmap(width,480,Bitmap.Config.ARGB_8888);
        b.eraseColor(0xff3a4650); // stands in for live view
        hud.draw(new Canvas(b));
        FileOutputStream stream=new FileOutputStream(new File(out,name+".png"));
        try{b.compress(Bitmap.CompressFormat.PNG,100,stream);}finally{stream.close();}
        b.recycle();saved++;
    }
}

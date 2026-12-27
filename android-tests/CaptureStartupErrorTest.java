package io.github.englandlobster.lutcamera;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
public final class CaptureStartupErrorTest {
    static void check(boolean yes){if(!yes)throw new AssertionError();}
    public static void main(String[] args){
        CaptureStartupError map=CaptureStartupError.from(new IOException("当前内存布局尚未适配：unknown/24"));
        check(map.title.equals("当前机型尚未适配"));
        check(CaptureStartupError.from(new IOException("camera memory map missing: example/42")).title.equals("未找到机内拍摄配置"));
        check(CaptureStartupError.from(new IOException("invalid camera memory map header")).title.equals("机内拍摄配置异常"));
        check(CaptureStartupError.from(new InvocationTargetException(new NoSuchMethodException("vendor.open"))).title.equals("相机接口不兼容"));
        check(CaptureStartupError.from(new IllegalStateException("device memory API missing: mapSharedMemory")).title.equals("相机接口不兼容"));
        check(CaptureStartupError.from(new IOException("unsupported capture setting: picture-size")).title.equals("无法设置照片尺寸"));
        check(CaptureStartupError.from(new IOException("capture HDR enabled: auto")).action.contains("关闭自动 HDR"));
        check(CaptureStartupError.from(new IOException("capture setting rejected: storage-fmt")).action.contains("JPEG"));
        check(CaptureStartupError.from(new IOException("capture setting rejected: drive-mode")).action.contains("单张"));
        check(CaptureStartupError.from(new IOException("automatic exposure setting failed",new RuntimeException("setParameters failed"))).action.contains("模式转盘设为 P"));
        check(CaptureStartupError.from(new IOException("EXTRA FINE setting failed",new RuntimeException("setParameters failed"))).action.contains("额外精细"));
        check(CaptureStartupError.from(new IOException("EXTRA FINE not advertised")).title.equals("相机未提供 EXTRA FINE"));
        check(CaptureStartupError.from(new IOException("preview surface callbacks unavailable")).title.equals("取景界面尚未就绪"));
        check(CaptureStartupError.from(new IOException("JPEG quality changed: expected=50 actual=25")).title.equals("无法设置 JPEG 画质"));
        check(CaptureStartupError.from(new OutOfMemoryError()).title.equals("相机可用内存不足"));
        check(CaptureStartupError.from(new IOException("DCIM directory unavailable")).title.equals("无法访问照片目录"));
        CaptureStartupError refused=CaptureStartupError.from(new IOException("RAW sequence refused: single exposure capture required; multi-shoot-nr=true long-exposure-nr=false drive-mode=single storage-fmt=jpeg picture-effect=off",new RuntimeException("setShutterSequenceCallbackMode failed")));
        check(refused.title.equals("相机未接受单张拍摄")&&refused.reason.contains("多帧降噪")&&refused.action.contains("多帧降噪"));
        check(CaptureStartupError.from(new IOException("RAW sequence refused: single exposure capture required; multi-shoot-nr=false drive-mode=single")).reason.contains("一次快门拍多张"));
        // A 2 MB file did not fit the body's small RAM disk: the card is not to blame.
        CaptureStartupError body=CaptureStartupError.from(new IOException("write failed: ENOSPC (No space left on device) [/data/data/io.github.englandlobster.lutcamera/cache]"));
        check(body.title.equals("相机机身内部空间不足")&&body.reason.contains("和存储卡无关")&&!body.action.contains("存储卡"));
        check(CaptureStartupError.from(new RuntimeException("camera memory map",new IOException("/data/data/app/cache/MAP.TMP (No space left on device)"))).title.equals("相机机身内部空间不足"));
        check(CaptureStartupError.from(new IOException("/mnt/sdcard/SONYLUT/A.DAT (No space left on device)")).title.equals("存储卡满了"));
        check(CaptureStartupError.from(new IOException("/storage/sdcard0/SONYLUT/A.DAT: open failed: EROFS (Read-only file system)")).title.equals("存储卡被写保护了"));
        check(CaptureStartupError.from(new IOException("write failed: ENOSPC (No space left on device)")).reason.contains("分不清"));
        check(CaptureStartupError.from(new IOException("open failed: EACCES (Permission denied)")).reason.contains("分不清"));
        check(CaptureStartupError.from(new IOException("SD folder unavailable")).title.equals("没有读到存储卡"));
        CaptureStartupError unknown=CaptureStartupError.from(new IOException("unknown vendor failure"));
        check(unknown.title.equals("未能开始拍摄")&&!unknown.message().contains("unknown vendor"));
        check(unknown.action.contains("MENU"));
        System.out.println("PASS readable startup guidance: nested vendor errors, platform, parameters, surface failures, memory, body / card / unknown storage and unknown failures");
    }
}

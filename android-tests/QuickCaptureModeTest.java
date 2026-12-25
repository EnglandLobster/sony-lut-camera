package io.github.englandlobster.lutcamera;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** Verifies the Quick Capture (极速抓拍) setting, status-dot state mapping,
 * and process-isolation wiring across LibraryActivity, PreJpegProbeActivity,
 * and PhotoHud. */
public final class QuickCaptureModeTest {
    public static void main(String[] args)throws Exception{
        require("ui_options".equals(QuickCaptureMode.OPTIONS),"shares ui_options preference file");
        require("quick_capture".equals(QuickCaptureMode.OPTION_QUICK),"stable preference key");
        require("quick_capture".equals(QuickCaptureMode.EXTRA_QUICK),"stable intent extra");
        require("quick".equals(QuickCaptureMode.logValue(true)),"quick log label");
        require("standard".equals(QuickCaptureMode.logValue(false)),"standard log label");

        require(QuickCaptureMode.statusFor(false,CaptureProgress.Stage.CAPTURE,true,false)==QuickCaptureMode.STATUS_OFF,"inactive quick capture draws no dot");
        require(QuickCaptureMode.statusFor(true,null,false,false)==QuickCaptureMode.STATUS_READY,"idle -> green ready");
        require(QuickCaptureMode.statusFor(true,CaptureProgress.Stage.CAPTURE,true,false)==QuickCaptureMode.STATUS_GRADING,"capture -> red");
        require(QuickCaptureMode.statusFor(true,CaptureProgress.Stage.DEVELOP,true,false)==QuickCaptureMode.STATUS_GRADING,"develop -> red");
        require(QuickCaptureMode.statusFor(true,CaptureProgress.Stage.GRADE,true,false)==QuickCaptureMode.STATUS_GRADING,"grade -> red");
        require(QuickCaptureMode.statusFor(true,CaptureProgress.Stage.SAVE,true,false)==QuickCaptureMode.STATUS_SAVING,"save -> yellow");
        require(QuickCaptureMode.statusFor(true,null,true,true)==QuickCaptureMode.STATUS_SAVING,"rearming -> yellow");
        require(QuickCaptureMode.dotColor(QuickCaptureMode.STATUS_OFF)==0,"off color");
        require(QuickCaptureMode.dotColor(QuickCaptureMode.STATUS_READY)==QuickCaptureMode.COLOR_READY,"green color");
        require(QuickCaptureMode.dotColor(QuickCaptureMode.STATUS_GRADING)==QuickCaptureMode.COLOR_GRADING,"red color");
        require(QuickCaptureMode.dotColor(QuickCaptureMode.STATUS_SAVING)==QuickCaptureMode.COLOR_SAVING,"yellow color");

        require(QuickCaptureMode.restoresLive("error",false),"a slow-save page is taken down");
        require(QuickCaptureMode.restoresLive("processing",false),"the 25 s notice page is taken down");
        require(!QuickCaptureMode.restoresLive("live",false),"live view is left alone");
        require(!QuickCaptureMode.restoresLive("error",true),"the leaving page stays");

        String library=read("android/app/LibraryActivity.java");
        require(library.contains("getBoolean(QuickCaptureMode.OPTION_QUICK,false)"),"quick capture defaults off");
        require(library.contains("putExtra(QuickCaptureMode.EXTRA_QUICK,quickCaptureEnabled())"),"library hands off quick capture via Intent");

        String capture=read("android/capture/PreJpegProbeActivity.java");
        require(capture.contains("getBooleanExtra(QuickCaptureMode.EXTRA_QUICK,false)"),"capture reads quick capture from Intent only");
        require(!capture.contains("QuickCaptureMode.OPTIONS"),"capture process never opens QuickCaptureMode preference file");
        require(!capture.contains("QuickCaptureMode.OPTION_QUICK"),"capture process never reads QuickCaptureMode preference key");
        require(capture.contains("quick_capture_rearm"),"capture logs quick_capture_rearm");

        String ready=capture.substring(capture.indexOf("private void completeRearm("));
        ready=ready.substring(0,ready.indexOf("private void showViewfinder("));
        require(ready.contains("quickCaptureLive();"),"the next ready shot returns to live view");
        String graphics=capture.substring(capture.indexOf("Runnable restoreGraphics="));
        graphics=graphics.substring(0,graphics.indexOf("showGraphicsOutput()"));
        require(graphics.contains("quickCaptureActive()"),"graphics output is restored after the exposure as in the standard flow");

        String hud=read("android/ui/PhotoHud.java");
        require(hud.contains("setQuickCaptureStatus("),"PhotoHud exposes partial-invalidate status dot setter");
        require(hud.contains("quickDotDirty"),"PhotoHud caches dirty rect for status dot");

        String jni=read("native/device_memory.cpp");
        require(jni.contains("graded?&review.target:nullptr"),"JNI allows null graded review bitmap for quick capture");

        System.out.println("PASS QuickCaptureModeTest");
    }

    private static String read(String relative)throws Exception{
        return new String(Files.readAllBytes(Paths.get(relative)),StandardCharsets.UTF_8);
    }

    private static void require(boolean ok,String message){
        if(!ok)throw new AssertionError(message);
    }
}

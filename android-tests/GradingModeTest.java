package io.github.englandlobster.lutcamera;

import java.io.File;
import java.io.FileInputStream;
import java.util.Arrays;

/** Cross-process wiring and defaults for 极速调色 (Fast grading). */
public final class GradingModeTest {
    public static void main(String[] args) throws Exception {
        check(GradingMode.OPTIONS.equals(UiMotion.OPTIONS),"极速调色 lives in ui_options with 界面动效");
        check(!GradingMode.OPTION_FAST.equals(UiMotion.OPTION_ENABLED)&&GradingMode.OPTION_FAST.equals("fast_grading"),"own preference key");
        check(!GradingMode.EXTRA_FAST.equals(UiMotion.EXTRA_ENABLED)&&GradingMode.EXTRA_FAST.equals("fast_grading"),"own Intent extra");
        check("fast".equals(GradingMode.logValue(true))&&"lossless".equals(GradingMode.logValue(false)),"log tokens");
        check(Arrays.asList(LibraryHome.SETTINGS).contains("极速调色"),"MENU → 应用设置 lists 极速调色");
        String library=source("android/app/LibraryActivity.java"),capture=source("android/capture/PreJpegProbeActivity.java");
        if(library!=null&&capture!=null){
            check(library.contains("getBoolean(GradingMode.OPTION_FAST,false)"),"default is off (lossless)");
            check(library.contains(".putExtra(GradingMode.EXTRA_FAST,fastGradingEnabled())"),"library forwards extra to capture");
            check(capture.contains("getBooleanExtra(GradingMode.EXTRA_FAST,false)"),"capture reads extra, default false");
            check(!capture.contains("GradingMode.OPTIONS")&&!capture.contains("GradingMode.OPTION_FAST"),"capture never reads preference file directly");
            check(capture.contains("grading_mode=\"+GradingMode.logValue(fastGrading())"),"capture logs grading_mode");
        }
        System.out.println("PASS GradingMode: default off, shared ui_options, Intent-only capture IPC, log tokens");
    }

    private static String source(String path) throws Exception {
        File file=new File(path);
        if(!file.isFile())return null;
        byte[] data=new byte[(int)file.length()];
        FileInputStream in=new FileInputStream(file);
        try{int read=0;while(read<data.length){int n=in.read(data,read,data.length-read);if(n<0)break;read+=n;}}finally{in.close();}
        return new String(data,"UTF-8");
    }

    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
}

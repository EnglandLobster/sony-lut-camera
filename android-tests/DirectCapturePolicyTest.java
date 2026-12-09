package io.github.englandlobster.lutcamera;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;

/** 打开时直接拍摄, the capture entry guard and 开机回到应用's resume keys. */
public final class DirectCapturePolicyTest {
    private static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
    public static void main(String[] args)throws Exception{
        check(DirectCapturePolicy.skipReason(true,false,null,false,false,true,true)==null,"enters with a LUT in the idle library");
        check("disabled".equals(DirectCapturePolicy.skipReason(false,false,null,false,false,true,true)),"setting off");
        check("startup_failed".equals(DirectCapturePolicy.skipReason(true,true,null,false,false,true,true)),"library failed to open");
        check("previous_capture_entering".equals(DirectCapturePolicy.skipReason(true,false,"entering",false,false,true,true)),"entry never came back");
        check("previous_capture_interrupted".equals(DirectCapturePolicy.skipReason(true,false,"interrupted",false,false,true,true)),"session ended without a result");
        check("writes_pending".equals(DirectCapturePolicy.skipReason(true,false,null,true,false,true,true)),"a save still being verified");
        check("exiting".equals(DirectCapturePolicy.skipReason(true,false,null,false,true,true,true)),"native exit in progress");
        check("not_library".equals(DirectCapturePolicy.skipReason(true,false,null,false,false,false,true)),"a notice on screen");
        check("no_lut".equals(DirectCapturePolicy.skipReason(true,false,null,false,false,true,false)),"no LUT chosen");
        check(DirectCapturePolicy.DIRECT_DEFAULT&&!DirectCapturePolicy.POWER_ON_DEFAULT,"defaults: direct on, power-on return off");

        String[] apo=DirectCapturePolicy.resumeKeys(false);
        check(!Arrays.asList(apo).contains("KEY_POWER_SLIDE_PON")&&Arrays.asList(apo).contains("KEY_RELEASE_APO")&&apo.length==7,"APO keys only by default");
        String[] pon=DirectCapturePolicy.resumeKeys(true);
        check(pon.length==8&&pon[0].equals("KEY_POWER_SLIDE_PON")&&Arrays.asList(pon).containsAll(Arrays.asList(apo)),"power-on return adds KEY_POWER_SLIDE_PON");
        check(!Arrays.asList(pon).contains("KEY_PLAY_PON"),"PLAY power-on stays Sony playback");
        check(DirectCapturePolicy.powerOnReturn(true,false)&&!DirectCapturePolicy.powerOnReturn(true,true)&&!DirectCapturePolicy.powerOnReturn(false,false),"no power-on return after an unfinished entry");
        check(DirectCapturePolicy.bootKind("KEY_POWER_SLIDE_PON").equals("power_on")&&DirectCapturePolicy.bootKind("KEY_RELEASE_APO").equals("wake")
            &&DirectCapturePolicy.bootKind(null).equals("launcher")&&DirectCapturePolicy.bootKind("x").equals("launcher"),"boot factor kinds");

        File dir=new File("out/product-ui-tests/entry-guard");deleteTree(dir);
        File sd=new File(dir,"SD/SONYLUT/DIAG/CAPENTRY.TXT"),local=new File(dir,"data/capture_entry");
        CaptureEntryGuard guard=new CaptureEntryGuard(sd,local);
        check(guard.read()==null&&CaptureEntryGuard.state(null)==null,"no marker at first");
        check(guard.mark("entering","abc",42)&&sd.isFile()&&!local.exists(),"marker goes to the card");
        check("entering".equals(CaptureEntryGuard.state(guard.read()))&&guard.read().contains("lut=abc"),"marker read back");
        check(guard.clear()&&guard.read()==null,"normal return clears it");
        // Card not writable: the marker falls back to the private directory.
        File blocked=new File(dir,"blocked");new FileOutputStream(blocked).close();
        CaptureEntryGuard fallback=new CaptureEntryGuard(new File(blocked,"CAPENTRY.TXT"),local);
        check(fallback.mark("interrupted",null,1)&&local.isFile()&&"interrupted".equals(CaptureEntryGuard.state(fallback.read())),"fallback copy");
        check(fallback.clear()&&fallback.read()==null,"fallback cleared");
        check("unknown".equals(CaptureEntryGuard.state("garbage")),"unparseable marker still counts");
        System.out.println("DirectCapturePolicyTest passed");
    }
    private static void deleteTree(File f){File[] c=f.listFiles();if(c!=null)for(File x:c)deleteTree(x);f.delete();}
}

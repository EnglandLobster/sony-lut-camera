package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.nio.file.Files;
import java.io.File;
import java.util.*;

public final class CaptureSetupTest {
    static class Driver implements ParameterDriver {
        final Map<String,String> values=new LinkedHashMap<String,String>();
        final List<Map<String,String>> patches=new ArrayList<Map<String,String>>();
        boolean reject,partial;int writes;
        Driver(){values.put("drive-mode","burst");values.put("drive-mode-values","single,burst,bracket");
            values.put("storage-fmt","raw+jpeg");values.put("picture-size","3008x2000");
            values.put("picture-size-values","6000x4000,3008x2000");values.put("jpeg-quality","50");values.put("whitebalance","daylight");}
        public Map<String,String> read(){return new LinkedHashMap<String,String>(values);}
        public void write(Map<String,String> patch)throws Exception{
            patches.add(new LinkedHashMap<String,String>(patch));
            writes++;if(partial){values.put("drive-mode",patch.get("drive-mode"));throw new IOException("vendor partially rejected");}
            values.putAll(patch);if(reject)values.put("picture-size","3008x2000");
        }
    }
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception {
        Driver d=new Driver();Map<String,String> baseline=d.read();CaptureSetup setup=new CaptureSetup(d);
        for(String hdr:new String[]{"on","auto"}){
            d.values.put("hdr-mode",hdr);boolean blocked=false;try{setup.open();}catch(IOException expected){blocked=expected.getMessage().contains("HDR");}
            check(blocked&&d.writes==0,"HDR blocked before modifying camera settings");
        }
        d.values.put("hdr-mode","off");d.values.put("picture-effect","hdr-art");
        boolean hdrArtBlocked=false;try{setup.open();}catch(IOException expected){hdrArtBlocked=true;}
        check(hdrArtBlocked&&d.writes==0,"HDR art blocked before modifying settings");
        d.values.remove("hdr-mode");d.values.remove("picture-effect");
        setup.open();check("single".equals(d.values.get("drive-mode"))&&"jpeg".equals(d.values.get("storage-fmt"))&&"6000x4000".equals(d.values.get("picture-size")),"RAW/burst/small input normalized");
        check("daylight".equals(d.values.get("whitebalance")),"unrelated field preserved");
        check(!d.patches.get(0).containsKey(CaptureJpegQuality.KEY),"format normalization has no quality write");
        setup.close();check(d.read().equals(baseline),"original settings restored");
        check(!d.patches.get(1).containsKey(CaptureJpegQuality.KEY),"format restore leaves inherited quality alone");
        d.partial=true;boolean failed=false;try{setup.open();}catch(IOException e){failed=true;}
        check(failed,"partial vendor failure surfaced");d.partial=false;setup.close();check(d.read().equals(baseline),"partial write rollback");
        d.reject=true;failed=false;try{setup.open();}catch(IOException e){failed=true;}
        check(failed,"readback mismatch surfaced");d.reject=false;setup.close();check(d.read().equals(baseline),"mismatch rollback");
        d.values.put("picture-size-values","3008x2000");int writes=d.writes;failed=false;
        try{setup.open();}catch(IOException e){failed=true;}check(failed&&d.writes==writes,"unsupported size rejected before writing");
        d.values.put("drive-mode","single");d.values.put("storage-fmt","jpeg");d.values.put("picture-size","6000x4000");
        d.values.remove("picture-size-values");setup.open();setup.close();check(d.writes==writes,"already-correct session untouched");
        contextualFormatRecovery();
        nativeRawJpegQuality();
        File sd=Files.createTempDirectory("capture-diagnostics-").toFile();
        try{
            CaptureDiagnostics report=new CaptureDiagnostics(sd);report.append("platform memory=unknown");report.append("camera_open_begin");report.failure(new IOException("unsupported camera"));
            File file=new File(sd,"SONYLUT/DIAG/INIT.TXT");String log=new String(Files.readAllBytes(file.toPath()),"UTF-8");
            check(log.contains("camera_open_begin")&&log.contains("IOException: unsupported camera"),"last stage and error persisted");
            char[] many=new char[70000];Arrays.fill(many,'x');report.append(new String(many));report.append("extra");check(file.length()<=CaptureDiagnostics.MAX_BYTES,"bounded diagnostic");
            new CaptureDiagnostics(sd).append("new attempt");check(new String(Files.readAllBytes(file.toPath()),"UTF-8").equals("new attempt\n"),"attempt reset");
        }finally{delete(sd);}
        System.out.println("PASS capture startup: inherited RAW/burst/size, rollback on partial writes and readback mismatch, unsupported settings, bounded persistent diagnostics");
    }
    private static void nativeRawJpegQuality()throws Exception{
        Driver d=new Driver();
        d.values.put("storage-fmt","jpeg");
        d.values.put("jpeg-quality-values","25,50,95");
        Map<String,String> baseline=d.read();
        CaptureSetup nativeShot=new CaptureSetup(d,new CaptureGeometry(6000,4000),null,true);
        nativeShot.open(true,null,CaptureSetup.RAW_JPEG);
        check(nativeShot.configureQuality(false).actual.equals("95"),"native RAW+JPEG quality tier applied");
        nativeShot.close();
        check(d.read().equals(baseline)&&nativeShot.restoredQuality(),"native RAW+JPEG quality and format restored");
    }
    private static void contextualFormatRecovery() throws Exception {
        final CaptureSetup.Recovery[] record = new CaptureSetup.Recovery[1];
        CaptureSetup.Journal journal = new CaptureSetup.Journal() {
            public boolean save(CaptureSetup.Recovery recovery) {
                record[0] = recovery;
                return true;
            }
        };
        Driver d = new Driver();
        d.values.remove(CaptureJpegQuality.KEY);
        Map<String,String> nativeSettings = d.read();
        CaptureSetup abandoned = new CaptureSetup(d, new CaptureGeometry(6000,4000), journal);
        abandoned.open(true, null);
        check(record[0] != null && record[0].left.get("storage-fmt").equals("jpeg"), "format write recorded while JPEG quality absent");
        check(abandoned.configureQuality(false).display().equals("JPEG 跟随相机"), "missing quality does not block format setup");
        CaptureSetup restarted = new CaptureSetup(d, new CaptureGeometry(6000,4000), journal);
        restarted.open(true, record[0]);
        restarted.close();
        check(d.read().equals(nativeSettings) && record[0] == null, "format recovery with no quality key");
        for (Map<String,String> patch : d.patches)
            check(!patch.containsKey(CaptureJpegQuality.KEY), "format-only journal must never introduce a quality key");
    }
    static void delete(File f){File[] children=f.listFiles();if(children!=null)for(File child:children)delete(child);f.delete();}
}

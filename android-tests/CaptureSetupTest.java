package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.nio.file.Files;
import java.io.File;
import java.util.*;

public final class CaptureSetupTest {
    static class Driver implements ParameterDriver {
        final Map<String,String> values=new LinkedHashMap<String,String>();
        final List<Map<String,String>> patches=new ArrayList<Map<String,String>>();
        boolean reject,partial;int reads,writes;
        Driver(){values.put("drive-mode","burst");values.put("drive-mode-values","single,burst,bracket");
            values.put("storage-fmt","raw+jpeg");values.put("picture-size","3008x2000");
            values.put("picture-size-values","6000x4000,3008x2000");values.put("jpeg-quality","50");values.put("whitebalance","daylight");}
        public Map<String,String> read(){reads++;return new LinkedHashMap<String,String>(values);}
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
        d.values.remove("picture-size-values");setup.open();
        int reads=d.reads;setup.close();check(d.writes==writes&&d.reads==reads,"already-correct close does no camera I/O");
        contextualFormatRecovery();
        batchedClose();
        multiFrameNr();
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
    private static void batchedClose() throws Exception {
        final CaptureSetup.Recovery[] record = new CaptureSetup.Recovery[1];
        CaptureSetup.Journal journal = new CaptureSetup.Journal() {
            public boolean save(CaptureSetup.Recovery recovery) {
                record[0] = recovery;
                return true;
            }
        };
        final String zoom = "smart-zoom";
        class CheckedDriver extends Driver {
            boolean refuseZoom, refuseBatch;
            @Override public void write(Map<String,String> patch)throws Exception {
                if(patch.containsKey(zoom)&&"true".equals(patch.get(zoom))){
                    check(record[0]!=null&&"true".equals(record[0].requested.get(zoom)),
                        "restore intent must be durable before camera write");
                    if(refuseBatch&&patch.containsKey(CaptureJpegQuality.KEY)){
                        values.put(CaptureJpegQuality.KEY,patch.get(CaptureJpegQuality.KEY));
                        throw new IOException("partial batch");
                    }
                    if(refuseZoom)return;
                }
                super.write(patch);
            }
        }
        for(int scenario=0;scenario<3;scenario++){
            CheckedDriver d=new CheckedDriver();
            d.values.put("drive-mode","single");
            d.values.put("storage-fmt","jpeg");
            d.values.put("picture-size","6000x4000");
            d.values.put("jpeg-quality-values","95,50,25");
            d.values.put(zoom,"true");
            Map<String,String> baseline=d.read();
            CaptureGeometry size=new CaptureGeometry(6000,4000);
            CaptureSetup setup=new CaptureSetup(d,size,journal);
            setup.open();
            setup.disableDigitalZoom(d.read());
            setup.configureQuality(false);
            check("false".equals(d.values.get(zoom))&&"95".equals(d.values.get("jpeg-quality")),"session overrides active");
            if(scenario==2){
                d.refuseZoom=true;
                try{setup.close();throw new AssertionError("unverified batch cleared");}
                catch(IOException expected){
                    check(record[0]!=null&&"false".equals(record[0].left.get(zoom)),"mismatch retains journal");
                }
                d.refuseZoom=false;
                CaptureSetup reopened=new CaptureSetup(d,size,journal);
                reopened.open(true,record[0]);
                reopened.close();
            }else{
                d.refuseBatch=scenario==1;
                int reads=d.reads,writes=d.writes;
                setup.close();
                if(scenario==0)
                    check(d.writes==writes+1&&d.reads==reads+2&&d.patches.get(writes).size()==2,
                        "one batch, one pre-write snapshot and one final readback");
                else
                    check(d.writes==writes+1&&d.patches.get(writes).equals(Collections.singletonMap(zoom,"true")),
                        "partial batch retries only the outstanding zoom key");
            }
            check(d.values.equals(baseline)&&record[0]==null,"verified native format, quality and zoom restored");
        }
    }

    /** ILCE-7M2 NAS 298007 (beta.10): Multi Frame NR on → the RAW sequence is
     * refused. Session turns it off, the native value is journaled, restored
     * last (after drive/storage), and a session killed in between hands it
     * back on the next open. Bodies without the key are never written. */
    private static void multiFrameNr() throws Exception {
        final CaptureSetup.Recovery[] record = new CaptureSetup.Recovery[1];
        CaptureSetup.Journal journal = new CaptureSetup.Journal() {
            public boolean save(CaptureSetup.Recovery recovery) { record[0] = recovery; return true; }
        };
        final String key = CaptureSetup.MULTI_FRAME_NR;
        CaptureGeometry size = new CaptureGeometry(6000,4000);
        // Normal session.
        Driver d = new Driver();
        d.values.put(key, "true");
        Map<String,String> baseline = d.read();
        CaptureSetup setup = new CaptureSetup(d, size, journal);
        setup.open();
        check(setup.disableMultiFrameNr(d.read()) && "false".equals(d.values.get(key)), "multi frame NR off for the session");
        check(record[0] != null && "true".equals(record[0].original.get(key)), "native multi frame NR journaled");
        check(!setup.disableMultiFrameNr(d.read()), "already off: no second write");
        int before = d.patches.size();
        setup.close();
        List<Map<String,String>> closing = d.patches.subList(before, d.patches.size());
        check(closing.get(closing.size()-1).equals(Collections.singletonMap(key, "true")), "multi frame NR restored on its own, last");
        for (Map<String,String> patch : closing.subList(0, closing.size()-1)) check(!patch.containsKey(key), "format restore does not carry multi frame NR");
        check(d.values.equals(baseline) && record[0] == null, "native settings restored, journal cleared");
        // Killed session: the next open restores the native value.
        d = new Driver();
        d.values.put(key, "true");
        baseline = d.read();
        CaptureSetup abandoned = new CaptureSetup(d, size, journal);
        abandoned.open(true, null);
        abandoned.disableMultiFrameNr(d.read());
        check("false".equals(d.values.get(key)) && record[0] != null, "left off with a pending record");
        CaptureSetup next = new CaptureSetup(d, size, journal);
        next.open(true, record[0]);
        next.close();
        check(d.values.equals(baseline) && record[0] == null, "pending multi frame NR handed back after a killed session");
        // A value the user changed natively since is kept.
        d = new Driver();
        d.values.put(key, "true");
        abandoned = new CaptureSetup(d, size, journal);
        abandoned.open(true, null);
        abandoned.disableMultiFrameNr(d.read());
        CaptureSetup.Recovery stale = record[0];
        d.values.put(key, "true"); // user turned it on again in the native camera
        next = new CaptureSetup(d, size, journal);
        next.open(true, stale);
        check(next.disableMultiFrameNr(d.read()), "re-enabled natively: off again for this session");
        next.close();
        check("true".equals(d.values.get(key)), "native choice restored");
        // No key (PF1 NEX) or off: nothing written for it.
        d = new Driver();
        setup = new CaptureSetup(d, size, journal);
        setup.open();
        check(!setup.disableMultiFrameNr(d.read()), "absent key ignored");
        setup.close();
        for (Map<String,String> patch : d.patches) check(!patch.containsKey(key), "absent key never written");
        // Refused write is surfaced with the record kept.
        d = new Driver() {
            @Override public void write(Map<String,String> patch) throws Exception {
                if ("false".equals(patch.get(key))) { patches.add(new LinkedHashMap<String,String>(patch)); return; }
                super.write(patch);
            }
        };
        d.values.put(key, "true");
        setup = new CaptureSetup(d, size, journal);
        setup.open();
        boolean refused = false;
        try { setup.disableMultiFrameNr(d.read()); } catch (IOException expected) { refused = expected.getMessage().contains("multi frame NR"); }
        check(refused, "refused disable reported");
        setup.close();
        check("true".equals(d.values.get(key)) && record[0] == null, "refused disable leaves native value");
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

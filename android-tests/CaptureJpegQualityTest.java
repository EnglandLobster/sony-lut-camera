package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class CaptureJpegQualityTest {
    private static final String QUALITY = CaptureJpegQuality.KEY;
    private static final String VALUES = CaptureJpegQuality.VALUES;
    private static final String FORMAT = "storage-fmt";
    private static final CaptureGeometry NEX = new CaptureGeometry(4912, 3264);

    private static final class SavedJournal implements CaptureSetup.Journal {
        CaptureSetup.Recovery pending;
        boolean reject;
        public boolean save(CaptureSetup.Recovery value) {
            if (reject) return false;
            pending = value == null ? null : CaptureSetup.Recovery.decode(
                NativeSettings.encode(value.original), NativeSettings.encode(value.left),
                NativeSettings.encode(value.requested), value.jpegOriginal);
            return true;
        }
    }

    private static final class CameraMap implements ParameterDriver {
        final Map<String,String> values = new LinkedHashMap<String,String>();
        final List<Map<String,String>> writes = new ArrayList<Map<String,String>>();
        final SavedJournal journal = new SavedJournal();
        String refused, substitute;
        boolean failAfterApply, dieAfterApply;
        boolean modeDependent;
        int reads;
        String nativeFormat, nativeQuality, jpegQuality, jpegValues;

        CameraMap(String advertised, String quality) {
            values.put("drive-mode", "single");
            values.put("drive-mode-values", "single,burst,bracket,speed-prior-burst");
            values.put(FORMAT, "jpeg");
            values.put("picture-size", "4912x3264");
            values.put("picture-size-values", "4912x3264,4912x2760,3568x2368,3568x2000,2448x1624,2448x1376");
            values.put("scene-mode", "aperture-priority");
            set(QUALITY, quality);
            set(VALUES, advertised);
        }

        void set(String key, String value) {
            if (value == null) values.remove(key);
            else values.put(key, value);
        }

        public Map<String,String> read() {
            reads++;
            return new LinkedHashMap<String,String>(values);
        }

        public void write(Map<String,String> patch) throws IOException {
            writes.add(new LinkedHashMap<String,String>(patch));
            String from = values.get(FORMAT);
            for (Map.Entry<String,String> entry : patch.entrySet()) {
                String key = entry.getKey(), value = entry.getValue();
                if (QUALITY.equals(key)) {
                    check(!patch.containsKey(FORMAT), "quality uses the observed mode context");
                    check(journal.pending != null, "quality write has a durable recovery record");
                    check(value.equals(journal.pending.requested.get(QUALITY)), "journal includes intended quality");
                    if (value.equals(refused)) {
                        if (substitute != null) set(key, substitute);
                        throw new IOException("vendor refused " + value);
                    }
                }
                set(key, value);
            }
            if (modeDependent && !from.equals(values.get(FORMAT))) {
                boolean jpeg = "jpeg".equals(values.get(FORMAT));
                set(QUALITY, jpeg ? jpegQuality : nativeQuality);
                set(VALUES, jpeg ? jpegValues : null);
            }
            if (dieAfterApply) throw new SimulatedDeath();
            if (failAfterApply) throw new IOException("vendor reported failure after applying");
        }

        CaptureSetup enter(boolean strict) throws Exception {
            CaptureSetup setup = new CaptureSetup(this, NEX, journal);
            setup.open(true, journal.pending);
            setup.configureQuality(strict);
            return setup;
        }

        void resetCalls() {
            writes.clear();
        }

        void raw(String mode, String nativeValue, String jpegValue, String advertised) {
            nativeFormat = mode;
            nativeQuality = nativeValue;
            jpegQuality = jpegValue;
            jpegValues = advertised;
            modeDependent = true;
            set(FORMAT, nativeFormat);
            set(QUALITY, nativeQuality);
            set(VALUES, null);
        }
    }

    private static final class SimulatedDeath extends Error {}

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void selection() {
        for (String bad : new String[]{null, "", " , \t", "195,100,9 5,50x,050"}) {
            CameraMap camera = new CameraMap(bad, "50");
            CaptureJpegQuality choice = new CaptureJpegQuality(camera.read(), "50", "preserved", false);
            check(choice.highest == null && !choice.canPromote() && !choice.verifiedHighest(), "unknown table " + bad);
            check(choice.display().equals("JPEG 精细"), "Fine label survives absent table");
        }
        CameraMap camera = new CameraMap("25, 95,broken,50,95", "25");
        check(new CaptureJpegQuality(camera.read(), "25", "preserved", false).highest.equals("95"), "tier priority");
        camera.set(VALUES, "25,50");
        check(new CaptureJpegQuality(camera.read(), "25", "preserved", false).highest.equals("50"), "Fine is highest");
        camera.set(VALUES, "25,195");
        check(new CaptureJpegQuality(camera.read(), "25", "preserved", false).verifiedHighest(), "Standard only");
    }

    /** Exercise the recorded PF 1.1 map through registration, two shots and close. */
    private static void legacySession(int records, boolean raw, String inherited) throws Exception {
        CameraMap camera = new CameraMap(null, inherited);
        CaptureSetup setup = camera.enter(false);
        PreJpegGate gate = new PreJpegGate();
        gate.preview();
        gate.registering();
        gate.defaultRegistered();
        gate.defaultUnlocked();
        gate.configuring();
        CaptureJpegQuality state = setup.observeQuality();
        check(!state.owned && state.actual.equals(inherited), "PF 1.1 is ready with inherited tier");
        gate.registered(false);
        for (int shot=0; shot<2; shot++) {
            gate.arm();
            gate.raw();
            int beforeShotRead = camera.reads;
            check(setup.observeQuality(camera.read()).actual.equals(inherited), "quality checked at RAW delivery");
            if (records == 2) {
                gate.savingOriginal();
                gate.originalSaved();
                gate.savingGraded();
            } else {
                gate.saving();
            }
            gate.saved();
            check(gate.beginRearm(gate.shot()), "rearm after " + records + " JPEG record(s), RAW=" + raw);
            check(gate.rearmed(gate.shot()), "next shot ready");
            check(camera.reads == beforeShotRead + 1, "format and quality share the RAW read; rearm makes no read");
        }
        setup.close();
        check(camera.writes.isEmpty() && camera.journal.pending == null, "zero quality writes on PF 1.1");
    }

    private static void modernSession() throws Exception {
        CameraMap camera = new CameraMap("95,50,25", "50");
        CaptureSetup setup = camera.enter(false);
        check(setup.observeQuality().verifiedHighest() && setup.observeQuality().owned, "promotion verified");
        camera.set(QUALITY, "25");
        CaptureJpegQuality changed = setup.observeQuality();
        check(changed.status.equals("changed_by_camera") && !changed.verifiedHighest(), "rearm reports firmware drift");
        check(camera.writes.size() == 1, "no quality write on rearm");
        setup.close();
        check("50".equals(camera.values.get(QUALITY)) && setup.restoredQuality() && camera.journal.pending == null,
              "verified native restore");

        camera = new CameraMap("50,25", "25");
        setup = camera.enter(false);
        check(setup.observeQuality().actual.equals("50"), "Fine promotion");
        setup.close();
        check("25".equals(camera.values.get(QUALITY)), "Standard restored");

        for (String inherited : new String[]{null, "80", "95"}) {
            camera = new CameraMap("50,25", inherited);
            setup = camera.enter(false);
            check(!setup.observeQuality().owned && !setup.observeQuality().verifiedHighest(), "unknown or contradictory prior value");
            setup.close();
            check(camera.writes.isEmpty(), "no downgrade or unwritable prior value");
        }
        camera = new CameraMap("95,50,25", "95");
        setup = camera.enter(false);
        check(setup.observeQuality().verifiedHighest() && !setup.observeQuality().owned, "equal tier verified without ownership");
        setup.close();
        check(camera.writes.isEmpty(), "already highest is a no-op");
    }

    private static void formatContext() throws Exception {
        for (String mode : new String[]{"raw", "rawjpeg"}) {
            for (String advertised : new String[]{null, "95,50,25"}) {
                CameraMap camera = new CameraMap(null, null);
                camera.raw(mode, mode.equals("raw") ? null : "25", "50", advertised);
                Map<String,String> original = camera.read();
                CaptureSetup setup = camera.enter(false);
                check(setup.observeQuality().actual.equals(advertised == null ? "50" : "95"), "fresh post-format capabilities");
                check(!camera.writes.get(0).containsKey(QUALITY), "format change omits quality patch");
                setup.close();
                check(camera.read().equals(original), "native RAW format and contextual value restored");
                check(camera.journal.pending == null, "verified format restoration clears journal");
                if (advertised == null) check(camera.writes.size() == 2, "mode change alone does not write quality");
                else check(camera.writes.size() == 4 && camera.writes.get(2).get(QUALITY).equals("50"),
                    "restore JPEG baseline before switching back to RAW");
            }
        }
    }

    private static void refusedWrites() throws Exception {
        CameraMap camera = new CameraMap("95,50,25", "50");
        camera.journal.reject = true;
        CaptureSetup setup = camera.enter(false);
        check(setup.observeQuality().status.equals("journal_unavailable") && camera.writes.isEmpty(),
            "commit failure skips optional mutation");
        setup.close();

        for (String substitute : new String[]{null, "25"}) {
            camera = new CameraMap("95,50,25", "50");
            camera.refused = "95";
            camera.substitute = substitute;
            setup = camera.enter(false);
            check(setup.observeQuality().actual.equals("50") && !setup.observeQuality().owned, "refusal rolled back");
            setup.close();
            check(camera.journal.pending == null, "settled refusal clears journal on exit");
        }

        camera = new CameraMap("95,50,25", "50");
        camera.failAfterApply = true;
        setup = camera.enter(false);
        check(setup.observeQuality().verifiedHighest(), "readback wins over late RPC failure");
        camera.failAfterApply = false;
        camera.refused = "50";
        boolean failed = false;
        try { setup.close(); } catch (IOException expected) { failed = true; }
        check(failed && camera.journal.pending != null && !setup.restoredQuality(), "restore mismatch keeps the record");
        camera.refused = null;
        setup.close();
        check(camera.journal.pending == null, "successful retry clears the record");
    }

    private static void recovery() throws Exception {
        CameraMap camera = new CameraMap("95,50,25", "50");
        CaptureSetup crashed = new CaptureSetup(camera, NEX, camera.journal);
        crashed.open(true, null);
        camera.dieAfterApply = true;
        try {
            crashed.configureQuality(false);
            throw new AssertionError("missing process-death event");
        } catch (SimulatedDeath expected) {}
        camera.dieAfterApply = false;
        check(camera.journal.pending.requested.get(QUALITY).equals("95"), "prewrite record covers death before readback");
        CaptureSetup restarted = camera.enter(false);
        restarted.close();
        check(camera.values.get(QUALITY).equals("50") && camera.journal.pending == null, "crash recovers original tier");

        camera = new CameraMap(null, null);
        camera.raw("rawjpeg", "25", "50", "95,50,25");
        camera.enter(false);
        camera.resetCalls();
        // Same integer in a different storage mode is a different state.
        camera.set(FORMAT, "raw");
        camera.nativeQuality = "95";
        CaptureSetup recovered = camera.enter(false);
        recovered.close();
        check(camera.writes.get(0).get(FORMAT).equals("jpeg") && camera.values.get(FORMAT).equals("raw"),
            "native storage edit is preserved; matching quality alone cannot adopt");

        camera = new CameraMap("95,50,25", "50");
        camera.enter(false);
        camera.set(QUALITY, "25");
        camera.set(VALUES, null);
        camera.resetCalls();
        camera.enter(false).close();
        check(camera.writes.isEmpty() && camera.values.get(QUALITY).equals("25"), "native quality edit is preserved");

        camera = new CameraMap("95,50,25", "50");
        camera.values.put("drive-mode", "bracket");
        camera.enter(false);
        camera.values.put("drive-mode", "burst");
        camera.enter(false).close();
        check(camera.values.get("drive-mode").equals("burst") && camera.values.get(QUALITY).equals("50"),
            "recover application quality while preserving a later native drive change");

        camera = new CameraMap("95,50,25", "50");
        camera.enter(false);
        camera.refused = "50";
        CaptureSetup deferred = camera.enter(false);
        check(deferred.recoveryIssue() != null && deferred.observeQuality().actual.equals("95"),
            "a rejected prior restore keeps native JPEG capture available");
        deferred.close();
        check(camera.journal.pending != null, "failed recovery survives another session");
        camera.refused = null;
        camera.enter(false).close();
        check(camera.values.get(QUALITY).equals("50") && camera.journal.pending == null,
            "the next successful recovery retains the original baseline");

        camera = new CameraMap("95,50,25", "50");
        camera.enter(false);
        camera.set(QUALITY, null);
        camera.resetCalls();
        CaptureSetup unknown = camera.enter(false);
        check(unknown.observeQuality().display().equals("JPEG 跟随相机"), "unreadable setting keeps capture usable");
        unknown.close();
        check(camera.writes.isEmpty() && camera.journal.pending != null, "unreadable tuple keeps prior recovery record");
    }

    private static void diagnostic() throws Exception {
        CameraMap camera = new CameraMap(null, "50");
        boolean unavailable = false;
        try { camera.enter(true); }
        catch (IOException expected) { unavailable = expected.getMessage().contains("EXTRA FINE not advertised"); }
        check(unavailable && camera.writes.isEmpty(), "strict diagnostic skips missing advertisement");

        camera = new CameraMap("95,50,25", "50");
        CaptureSetup setup = camera.enter(true);
        camera.set(QUALITY, "50");
        boolean changed = false;
        try { setup.observeQuality(); }
        catch (IOException expected) { changed = expected.getMessage().contains("EXTRA FINE"); }
        check(changed, "strict diagnostic rejects drift");
        setup.close();
    }

    public static void main(String[] args) throws Exception {I18n.force("zh");
        selection();
        legacySession(1, false, "50");
        legacySession(1, true, "25");
        legacySession(2, false, "50");
        modernSession();
        formatContext();
        refusedWrites();
        recovery();
        diagnostic();
        System.out.println("PASS JPEG session: recorded PF 1.1 map, rearm, three save flows, reversible tiers, RAW context and crash recovery");
    }
}

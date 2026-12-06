package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Owns the temporary capture format and its optional JPEG quality change. */
final class CaptureSetup {
    private static final String STORAGE = "storage-fmt";
    private static final String JPEG = "jpeg";
    static final String RAW_JPEG = "rawjpeg";
    private static final String DRIVE = "drive-mode";
    private static final String SIZE = "picture-size";
    private static final String QUALITY = CaptureJpegQuality.KEY;
    private static final String[] KEYS = {DRIVE, STORAGE, SIZE, QUALITY};

    interface Journal {
        boolean save(Recovery recovery);
    }

    /** Both sides of a write stay on disk until a fresh readback settles it. */
    static final class Recovery {
        final Map<String,String> original, left, requested;
        final String jpegOriginal;

        Recovery(Map<String,String> original, Map<String,String> left,
                 Map<String,String> requested, String jpegOriginal) {
            this.original = original;
            this.left = left;
            this.requested = requested == null ? java.util.Collections.<String,String>emptyMap() : requested;
            this.jpegOriginal = jpegOriginal;
        }

        static Recovery decode(String original, String left, String requested, String jpegOriginal) {
            NativeSettings.Pending pending = NativeSettings.Pending.decode(original, left);
            return pending == null ? null : new Recovery(pending.original, pending.left,
                NativeSettings.decode(requested), jpegOriginal);
        }
    }

    private final ParameterDriver driver;
    private final CaptureGeometry geometry;
    private final Journal journal;
    private final boolean nativeJpegCapture;
    private final Map<String,String> required = new LinkedHashMap<String,String>();
    private Map<String,String> original;
    private Map<String,String> left;
    private String jpegOriginal;
    private boolean strict;
    private boolean journalActive;
    private boolean journalDeferred;
    private boolean restorePending;
    private boolean restoredQuality;
    private String recoveryIssue;
    private CaptureJpegQuality quality;

    CaptureSetup(ParameterDriver driver) {
        this(driver, new CaptureGeometry(6000,4000), null);
    }

    CaptureSetup(ParameterDriver driver, CaptureGeometry geometry) {
        this(driver, geometry, null);
    }

    CaptureSetup(ParameterDriver driver, CaptureGeometry geometry, Journal journal) {
        this(driver,geometry,journal,false);
    }

    CaptureSetup(ParameterDriver driver,CaptureGeometry geometry,Journal journal,boolean nativeJpegCapture) {
        this.driver = driver;
        this.geometry = geometry;
        this.journal = journal;
        this.nativeJpegCapture = nativeJpegCapture;
    }

    void open() throws Exception {
        open(true, null);
    }

    void open(boolean normalize, Recovery pending) throws Exception {
        open(normalize,pending,JPEG);
    }

    void open(boolean normalize, Recovery pending,String storage) throws Exception {
        if (original != null) throw new IllegalStateException("capture settings already opened");
        Map<String,String> current = driver.read();
        if (pending != null) current = recover(current, pending);
        String hdr = current.get("hdr-mode"), effect = current.get("picture-effect");
        if (normalize && ((hdr != null && !"off".equals(hdr)) || "hdr-art".equals(effect)))
            throw new IOException("capture HDR enabled: hdr-mode=" + hdr + " picture-effect=" + effect);

        required.put(DRIVE, "single");
        required.put(STORAGE, storage);
        required.put(SIZE, geometry.toString());
        if (normalize) {
            for (Map.Entry<String,String> setting : required.entrySet()) {
                String key = setting.getKey(), value = setting.getValue(), old = current.get(key);
                if (old == null) throw new IOException("missing capture parameter: " + key);
                // Sony does not consistently advertise storage-fmt-values.
                if (!value.equals(old) && !STORAGE.equals(key) && !listed(current.get(key+"-values"), value))
                    throw new IOException("unsupported capture setting: " + key + "=" + value);
            }
        } else {
            verify(current, required, "probe requires existing capture format: ");
        }
        original = snapshot(current);
        left = original;
        Map<String,String> patch = differences(current, required);
        if (patch.isEmpty()) return;
        restorePending = true;
        try {
            write(current, patch, false);
            verify(driver.read(), required, "capture setting rejected: ");
        } catch (Exception error) {
            throw new IOException("capture settings single/"+(JPEG.equals(storage)?"JPEG":"RAW+JPEG")+"/"+geometry+" failed",error);
        }
    }

    private Map<String,String> recover(Map<String,String> current, Recovery pending) throws Exception {
        Map<String,String> now = snapshot(current);
        if (awaitingQuality(now, pending)) {
            journalDeferred = true;
            recoveryIssue = "native JPEG quality unavailable";
            return current;
        }
        journalActive = journal != null;
        original = new LinkedHashMap<String,String>(now);
        left = now;

        // Storage and JPEG quality travel together. Drive and size can be
        // attributed independently if the user changed one of them later.
        if (pending.original.containsKey(STORAGE) &&
                (sameContext(now, pending.left) || sameContext(now, pending.requested))) {
            original.put(STORAGE, pending.original.get(STORAGE));
            String value = pending.original.get(QUALITY);
            if (value == null) original.remove(QUALITY);
            else original.put(QUALITY, value);
            jpegOriginal = pending.jpegOriginal;
        }
        for (String key : new String[]{DRIVE, SIZE}) {
            String value = now.get(key), nativeValue = pending.original.get(key);
            if (value != null && nativeValue != null &&
                    (value.equals(pending.left.get(key)) || value.equals(pending.requested.get(key))))
                original.put(key, nativeValue);
        }
        try {
            if (original.equals(now) && jpegOriginal == null) clearJournal();
            else {
                restorePending = true;
                close();
                return driver.read();
            }
        } catch (Exception error) {
            // Keep unresolved native settings for another session, but let a
            // readable camera continue without another optional quality write.
            journalDeferred = true;
            journalActive = false;
            restorePending = false;
            jpegOriginal = null;
            recoveryIssue = error.toString();
            return driver.read();
        }
        return current;
    }

    String recoveryIssue() {
        return recoveryIssue;
    }

    CaptureJpegQuality configureQuality(boolean strict) throws Exception {
        this.strict = strict;
        Map<String,String> current = driver.read();
        verify(current, required, "capture format changed: ");
        String baseline = current.get(QUALITY);
        quality = new CaptureJpegQuality(current, baseline, "preserved", false);
        if (strict && !CaptureJpegQuality.EXTRA_FINE.equals(quality.highest))
            throw new IOException("EXTRA FINE not advertised; diagnostic skipped");
        if (!quality.canPromote()) return checkDiagnostic();

        String target = quality.highest;
        jpegOriginal = baseline;
        Exception refused = null;
        try {
            if (!write(current, single(QUALITY, target), true)) {
                jpegOriginal = null;
                quality = new CaptureJpegQuality(current, baseline, "journal_unavailable", false);
                return checkDiagnostic();
            }
        } catch (Exception error) {
            refused = error;
        }
        Map<String,String> actual = driver.read();
        verify(actual, required, "capture format changed: ");
        if (target.equals(actual.get(QUALITY))) {
            quality = new CaptureJpegQuality(actual, baseline, "applied", true);
            return checkDiagnostic();
        }

        if (!baseline.equals(actual.get(QUALITY))) {
            try {
                restoreJpeg(actual);
            } catch (Exception error) {
                // Keep the last proven write on disk. A further retry can run on close.
                refused = error;
            }
        } else {
            jpegOriginal = null;
            settle(actual);
        }
        actual = driver.read();
        verify(actual, required, "capture format changed: ");
        quality = new CaptureJpegQuality(actual, baseline, jpegOriginal == null ? "refused" : "rollback_pending",
            jpegOriginal != null);
        if (strict) throw new IOException("JPEG quality setting failed: EXTRA FINE; " + quality.detail(), refused);
        return quality;
    }

    CaptureJpegQuality observeQuality() throws Exception {
        Map<String,String> actual = driver.read();
        verify(actual, required, "capture format changed: ");
        boolean changed = !same(quality.actual, actual.get(QUALITY));
        if (restorePending && !snapshot(actual).equals(left)) settle(actual);
        quality = new CaptureJpegQuality(actual, quality.original, changed ? "changed_by_camera" : quality.status,
            jpegOriginal != null);
        return checkDiagnostic();
    }

    private CaptureJpegQuality checkDiagnostic() throws IOException {
        if (strict && !CaptureJpegQuality.EXTRA_FINE.equals(quality.actual))
            throw new IOException("JPEG quality setting failed: EXTRA FINE; " + quality.detail());
        return quality;
    }

    void close() throws Exception {
        if (!restorePending) {
            original = null;
            return;
        }
        Map<String,String> current = driver.read();
        if (jpegOriginal != null) {
            restoreJpeg(current);
            current = driver.read();
        }
        Map<String,String> format = new LinkedHashMap<String,String>(original);
        format.remove(QUALITY);
        Map<String,String> patch = differences(current, format);
        if (!patch.isEmpty()) {
            write(current, patch, false);
            current = driver.read();
        }
        verify(current, format, "capture restore differs: ");
        String nativeQuality = original.get(QUALITY);
        if (!same(nativeQuality, current.get(QUALITY)) && jpegContext(current.get(STORAGE))
                && current.containsKey(QUALITY)
                && new CaptureJpegQuality(current, nativeQuality, "restoring", true).canRestore(nativeQuality)) {
            write(current, single(QUALITY, nativeQuality), false);
            current = driver.read();
            verify(current, format, "capture restore differs: ");
            restoredQuality = same(nativeQuality, current.get(QUALITY));
        }
        if (!same(nativeQuality, current.get(QUALITY)))
            throw new IOException("JPEG quality restore differs: expected=" + original.get(QUALITY)
                + " actual=" + current.get(QUALITY));
        clearJournal();
        restorePending = false;
        original = null;
    }

    boolean restoredQuality() {
        return restoredQuality;
    }

    private boolean jpegContext(String storage) {
        return JPEG.equals(storage)||(nativeJpegCapture&&RAW_JPEG.equals(storage));
    }

    private void restoreJpeg(Map<String,String> current) throws Exception {
        String storage=current.get(STORAGE);
        if (!jpegContext(storage))
            throw new IOException("JPEG quality restore needs the original JPEG context");
        String expected = jpegOriginal;
        if (!expected.equals(current.get(QUALITY))) {
            if (!new CaptureJpegQuality(current, expected, "restoring", true).canRestore(expected))
                throw new IOException("JPEG quality restore tier unavailable: " + expected);
            Exception rejected = null;
            try {
                write(current, single(QUALITY, expected), false);
            } catch (Exception error) {
                rejected = error;
            }
            current = driver.read();
            if (!storage.equals(current.get(STORAGE)) || !expected.equals(current.get(QUALITY)))
                throw new IOException("JPEG quality restore differs: expected=" + expected + " actual=" + current.get(QUALITY), rejected);
        }
        restoredQuality = true;
        jpegOriginal = null;
        settle(current);
    }

    /**
     * Save the planned state before touching the camera. Optional writes require
     * a committed record. Mandatory format changes still have in-process rollback.
     */
    private boolean write(Map<String,String> current, Map<String,String> patch, boolean optional) throws Exception {
        Map<String,String> before = snapshot(current);
        Map<String,String> requested = new LinkedHashMap<String,String>(before);
        requested.putAll(patch);
        boolean saved = save(before, requested);
        if (optional && journal != null && !saved) return false;
        restorePending = true;
        try {
            driver.write(patch);
        } catch (Exception error) {
            try { settle(driver.read()); }
            catch (Exception ignored) { /* Keep the committed pre-write record. */ }
            throw error;
        }
        settle(driver.read());
        return true;
    }

    private void settle(Map<String,String> current) {
        // A temporarily unreadable value cannot supersede the last recovery state.
        if (jpegOriginal != null && jpegContext(current.get(STORAGE)) && current.get(QUALITY) == null) return;
        left = snapshot(current);
        save(left, null);
    }

    private boolean save(Map<String,String> before, Map<String,String> requested) {
        if (journalDeferred) return false;
        if (journal == null) return true;
        boolean saved = journal.save(new Recovery(original, before, requested, jpegOriginal));
        journalActive |= saved;
        return saved;
    }

    private void clearJournal() throws IOException {
        if (journalActive && !journal.save(null))
            throw new IOException("capture settings recovery record could not be cleared");
        journalActive = false;
    }

    private boolean awaitingQuality(Map<String,String> now, Recovery recovery) {
        if (now.containsKey(QUALITY)) return false;
        for (Map<String,String> state : Arrays.asList(recovery.left, recovery.requested)) {
            if (sameMode(now, state) && (state.containsKey(QUALITY) ||
                    (recovery.jpegOriginal != null && jpegContext(now.get(STORAGE)))))
                return true;
        }
        return false;
    }

    private static boolean sameContext(Map<String,String> first, Map<String,String> second) {
        return sameMode(first, second) && same(first.get(QUALITY), second.get(QUALITY));
    }

    private static boolean sameMode(Map<String,String> first, Map<String,String> second) {
        String mode = first.get(STORAGE);
        return mode != null && second != null && mode.equals(second.get(STORAGE));
    }

    private static Map<String,String> snapshot(Map<String,String> current) {
        return NativeSettings.project(current, Arrays.asList(KEYS));
    }

    private static Map<String,String> single(String key, String value) {
        Map<String,String> patch = new LinkedHashMap<String,String>();
        patch.put(key, value);
        return patch;
    }

    private static Map<String,String> differences(Map<String,String> current, Map<String,String> target) {
        Map<String,String> patch = new LinkedHashMap<String,String>();
        for (Map.Entry<String,String> setting : target.entrySet())
            if (!setting.getValue().equals(current.get(setting.getKey())))
                patch.put(setting.getKey(), setting.getValue());
        return patch;
    }

    private static boolean same(String left, String right) {
        return left == null ? right == null : left.equals(right);
    }

    private static boolean listed(String values, String expected) {
        if (values == null) return false;
        for (String value : values.split(",")) if (expected.equals(value.trim())) return true;
        return false;
    }

    private static void verify(Map<String,String> actual, Map<String,String> expected, String message) throws IOException {
        for (Map.Entry<String,String> setting : expected.entrySet())
            if (!setting.getValue().equals(actual.get(setting.getKey())))
                throw new IOException(message + setting.getKey());
    }
}

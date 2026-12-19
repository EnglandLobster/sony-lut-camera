package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Owns the temporary capture format and its optional JPEG quality change. */
final class CaptureSetup {
    private static final String STORAGE = "storage-fmt";
    private static final String JPEG = "jpeg";
    private static final String DRIVE = "drive-mode";
    private static final String SIZE = PhotoFormat.PICTURE;
    private static final String[] DIMENSIONS = {PhotoFormat.ASPECT, PhotoFormat.SIZE, SIZE};
    private static final String QUALITY = CaptureJpegQuality.KEY;
    static final String[] DIGITAL_ZOOM = {"smart-zoom","super-resolution-zoom","precision-zoom"};
    /** Multi Frame NR (ISO menu → 多帧降噪). The camera then captures a
     * multi-frame burst per release: the main firmware puts its capture
     * manager in VALUEID_CAP_MULTI_SHOT_NR (libObj enum index 0x14; av-cam
     * counts 4 frames, 12 at level High), and av-cam's SetSpecialSequence
     * accepts the RAW callback sequence only in VALUEID_CAP_SINGLE (0).
     * setShutterSequenceCallback then fails with
     * "setShutterSequenceCallbackMode failed" on every entry until the
     * setting changes (ILCE-7M2 4.01, NAS 298007, beta.10, 2026-12-19:
     * long-exposure-nr reads false, which Sony forces while Multi Frame NR is
     * on). Boolean key on every PF2 firmware (CameraEx.ParametersModifier
     * get/setMultiShootNRMode, V1); absent on PF1 (NEX), left alone there. */
    static final String MULTI_FRAME_NR = "multi-shoot-nr";
    private static final String[] KEYS = {DRIVE, STORAGE, PhotoFormat.ASPECT, PhotoFormat.SIZE, SIZE, QUALITY,
        DIGITAL_ZOOM[0], DIGITAL_ZOOM[1], DIGITAL_ZOOM[2], MULTI_FRAME_NR};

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
    private final PhotoFormat.Choice preference;
    private final FilterStorePolicy filterStore;
    private final Map<String,String> requestedFormat = new LinkedHashMap<String,String>();
    private CaptureGeometry target;
    private String defaultAspect;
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
        this(driver, geometry, journal, null, FilterStorePolicy.forPlatform(null));
    }

    /** A product preference is resolved under the body's filter store rule:
     * before PF 2.10 only the native aspect at L is ever written. */
    CaptureSetup(ParameterDriver driver, CaptureGeometry geometry, Journal journal, PhotoFormat.Choice preference,
                 FilterStorePolicy filterStore) {
        if (filterStore == null) throw new IllegalArgumentException("filter store policy required");
        this.driver = driver;
        this.geometry = geometry;
        this.journal = journal;
        this.preference = preference;
        this.filterStore = filterStore;
        target = geometry;
    }

    void disableDigitalZoom(Map<String,String> observed) throws Exception {
        Map<String,String> patch = new LinkedHashMap<String,String>();
        for (String key : DIGITAL_ZOOM)
            if ("true".equals(observed.get(key))) patch.put(key, "false");
        if (patch.isEmpty()) return;
        // A deferred older record must survive. Use the same in-process
        // rollback as mandatory format normalization in that recovery case.
        Map<String,String> current = writeObserved(observed, patch, !journalDeferred, null);
        if (current == null) throw new IOException("digital zoom recovery record unavailable");
        verify(current, patch, "digital zoom disable differs: ");
    }

    /** Turns Multi Frame NR off for the session; the native value is in the
     * recovery record and comes back on close. Returns false when the body
     * has no such setting or it is already off. A refused write is reported
     * to the caller: the RAW sequence registration that follows is what
     * decides whether capture can start. */
    boolean disableMultiFrameNr(Map<String,String> observed) throws Exception {
        if (!"true".equals(observed.get(MULTI_FRAME_NR))) return false;
        Map<String,String> patch = single(MULTI_FRAME_NR, "false");
        Map<String,String> current = writeObserved(observed, patch, !journalDeferred, null);
        if (current == null) throw new IOException("multi frame NR recovery record unavailable");
        verify(current, patch, "multi frame NR disable differs: ");
        return true;
    }

    void open() throws Exception {
        open(true, null);
    }

    void open(boolean normalize, Recovery pending) throws Exception {
        if (original != null) throw new IllegalStateException("capture settings already opened");
        Map<String,String> current = driver.read();
        if (pending != null) current = recover(current, pending);
        String hdr = current.get("hdr-mode"), effect = current.get("picture-effect");
        if (normalize && ((hdr != null && !"off".equals(hdr)) || "hdr-art".equals(effect)))
            throw new IOException("capture HDR enabled: hdr-mode=" + hdr + " picture-effect=" + effect);

        required.put(DRIVE, "single");
        required.put(STORAGE, JPEG);
        if (preference == null) required.put(SIZE, geometry.toString());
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
        if (!patch.isEmpty()) {
            restorePending = true;
            try {
                write(current, patch, false);
                current = driver.read();
                verify(current, required, "capture setting rejected: ");
            } catch (Exception error) {
                throw new IOException("capture settings single/JPEG/" + geometry + " failed", error);
            }
        }
        if (preference != null) configureDimensions(current);
    }

    private void configureDimensions(Map<String,String> current) throws Exception {
        PhotoFormat capabilities = new PhotoFormat(current, geometry, filterStore);
        PhotoFormat.Choice choice = capabilities.resolve(preference);
        defaultAspect = capabilities.resolve(new PhotoFormat.Choice(null, null, null)).aspect;
        Map<String,String> planned = capabilities.patch(choice);
        requestedFormat.putAll(planned);
        CaptureGeometry dimensions = capabilities.dimensions(choice.aspect, choice.size);
        if (dimensions != null) requestedFormat.put(SIZE, dimensions.toString());
        else if (planned.isEmpty()) requestedFormat.put(SIZE, current.get(SIZE));
        requestedFormat.put(PhotoFormat.ASPECT, choice.aspect);
        requestedFormat.put(PhotoFormat.SIZE, choice.size);
        requestedFormat.put(PhotoFormat.APS_C, current.get(PhotoFormat.APS_C));
        Map<String,String> changes = differences(current, planned);
        if (!changes.isEmpty()) {
            try {
                if (!write(current, changes, true, dimensions))
                    recoveryIssue = "photo format change deferred: recovery journal unavailable";
            } catch (Exception rejected) {
                // A body may reject this combination in the active shooting mode.
                // The actual readback is the only geometry used for capture.
                recoveryIssue = "photo format request rejected: " + rejected;
            }
            current = driver.read();
        }
        readTarget(current);
    }

    private void readTarget(Map<String,String> current) throws IOException {
        target = CaptureGeometry.parse(current.get(SIZE));
        if (geometry != null && !target.withinSensor(geometry,current.get(SIZE+"-values")))
            throw new IOException("picture-size exceeds sensor bounds: " + target + " sensor=" + geometry);
    }

    CaptureGeometry target() { return target; }
    String requestedFormat() { return PhotoFormat.describe(requestedFormat); }

    String formatMatch(Map<String,String> current) {
        return "aspect_match="+matchesRequest(current,PhotoFormat.ASPECT)
            +" size_match="+matchesRequest(current,PhotoFormat.SIZE)
            +" picture_match="+matchesRequest(current,SIZE)
            +" quality_match="+matchesRequest(current,QUALITY);
    }

    private String matchesRequest(Map<String,String> current,String key) {
        String requested=requestedFormat.get(key);
        String actual=current.get(key);
        return requested==null||actual==null?"unknown":Boolean.toString(requested.equals(actual));
    }

    String formatTag(Map<String,String> current,CaptureGeometry actual) {
        if (preference == null) return "";
        String aspect = PhotoFormat.aspectOf(actual);
        String size = current.get(PhotoFormat.SIZE);
        if (size == null && actual.toString().equals(requestedFormat.get(SIZE))) size = requestedFormat.get(PhotoFormat.SIZE);
        String tier = PhotoFormat.sizeLabel(size);
        boolean compact = aspect != null && !aspect.equals(defaultAspect);
        compact |= !tier.isEmpty() && !PhotoFormat.LARGE.equals(size);
        compact |= preference.size != null || preference.aspect != null;
        return compact ? (tier.isEmpty() ? "" : tier + " · ") + (aspect == null ? actual : aspect) : "";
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

        // Storage and JPEG quality travel together. The two logical size
        // controls and picture-size also belong to a single readback.
        boolean jointFormat = pending.original.containsKey(PhotoFormat.ASPECT) || pending.original.containsKey(PhotoFormat.SIZE);
        boolean ownedDimensions = jointFormat && (sameDimensions(now, pending.left, pending.original)
                || sameDimensions(now, pending.requested, pending.original)
                || pendingLogicalWrite(current, pending));
        if (pending.original.containsKey(STORAGE) && (!jointFormat || ownedDimensions) &&
                (sameContext(now, pending.left) || sameContext(now, pending.requested))) {
            original.put(STORAGE, pending.original.get(STORAGE));
            String value = pending.original.get(QUALITY);
            if (value == null) original.remove(QUALITY);
            else original.put(QUALITY, value);
            jpegOriginal = pending.jpegOriginal;
        }
        if (ownedDimensions) {
            for (String key : DIMENSIONS)
                if (pending.original.containsKey(key)) original.put(key, pending.original.get(key));
        }
        for (String key : jointFormat ? new String[]{DRIVE} : new String[]{DRIVE, SIZE}) {
            String value = now.get(key), nativeValue = pending.original.get(key);
            if (value != null && nativeValue != null &&
                    (value.equals(pending.left.get(key)) || value.equals(pending.requested.get(key)))) {
                original.put(key, nativeValue);
                if (SIZE.equals(key) && !nativeValue.equals(value)) {
                    // Old records do not know which logical keys belonged to
                    // the old picture-size. Let the body derive those again.
                    original.remove(PhotoFormat.SIZE);
                    original.remove(PhotoFormat.ASPECT);
                }
            }
        }
        for (String key : RESTORED_LAST) {
            String live = now.get(key);
            String nativeValue = pending.original.get(key);
            if (live != null && nativeValue != null &&
                    (live.equals(pending.left.get(key)) || live.equals(pending.requested.get(key))))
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
        String target = quality.requested(!strict && preference != null ? preference.quality : null);
        requestedFormat.put(QUALITY, target == null ? baseline : target);
        if (target == null || target.equals(baseline) || !quality.canRestore(baseline)) return checkDiagnostic();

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
        if (preference != null) readTarget(actual);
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
        return observeQuality(driver.read());
    }

    CaptureJpegQuality observeQuality(Map<String,String> actual) throws Exception {
        verify(actual, required, "capture format changed: ");
        if (preference != null) readTarget(actual);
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
        boolean jpegContext = JPEG.equals(original.get(STORAGE));
        Map<String,String> zoom = NativeSettings.project(original, Arrays.asList(DIGITAL_ZOOM));
        if (!jpegContext) {
            // The temporary JPEG tier belongs to the JPEG context. Restore
            // it before switching back to RAW, where it may be hidden.
            if (jpegOriginal != null) current = restoreJpeg(current);
            Map<String,String> patch = differences(current, zoom);
            if (!patch.isEmpty()) current = writeObserved(current, patch, false, null);
            verify(current, zoom, "digital zoom restore differs: ");
        }
        Map<String,String> multiFrame = NativeSettings.project(original, Arrays.asList(MULTI_FRAME_NR));
        Map<String,String> format = new LinkedHashMap<String,String>(original);
        format.remove(QUALITY);
        for (String key : DIGITAL_ZOOM) format.remove(key);
        format.remove(MULTI_FRAME_NR);
        boolean logical = format.containsKey(PhotoFormat.ASPECT) || format.containsKey(PhotoFormat.SIZE);
        if (logical) {
            // Drive/storage may load a different set of advertised sizes.
            Map<String,String> mode = differences(current, NativeSettings.project(format, Arrays.asList(DRIVE, STORAGE)));
            if (!mode.isEmpty()) current = writeObserved(current, mode, false, null);
        }
        Map<String,String> patch = differences(current, format);
        if (logical) patch.remove(SIZE);
        if (!patch.isEmpty()) current = writeObserved(current, patch, false, logical ? parseSize(format.get(SIZE)) : null);
        if (logical && format.containsKey(SIZE) && !same(format.get(SIZE), current.get(SIZE))) {
            if (!listed(current.get(SIZE+"-values"), format.get(SIZE)))
                throw new IOException("native picture-size is unavailable: " + format.get(SIZE));
            current = writeObserved(current, single(SIZE, format.get(SIZE)), false, null);
        }

        verify(current, format, "capture restore differs: ");
        String nativeQuality = original.get(QUALITY);
        if (jpegContext) {
            jpegOriginal = jpegOriginal == null ? null : nativeQuality;
            current = restoreJpegAndZoom(current, nativeQuality, zoom);
            verify(current, zoom, "digital zoom restore differs: ");
        }
        verify(current, format, "capture restore differs: ");
        if (!same(nativeQuality, current.get(QUALITY)))
            throw new IOException("JPEG quality restore differs: expected=" + nativeQuality
                + " actual=" + current.get(QUALITY));
        // Last: Multi Frame NR needs the native drive and storage around it.
        Map<String,String> multiFramePatch = differences(current, multiFrame);
        if (!multiFramePatch.isEmpty()) current = writeObserved(current, multiFramePatch, false, null);
        verify(current, multiFrame, "multi frame NR restore differs: ");
        clearJournal();
        restorePending = false;
        original = null;
    }

    /** Quality and digital zoom can share a write within the same settled
     * JPEG format. Bodies that reject the combination keep the separate
     * verified writes. No retry is needed for keys already applied. */
    private Map<String,String> restoreJpegAndZoom(Map<String,String> current, String nativeQuality,
                                                  Map<String,String> zoom) throws Exception {
        Map<String,String> zoomPatch = differences(current, zoom);
        boolean qualityDiffers = !same(nativeQuality, current.get(QUALITY));
        if (qualityDiffers && nativeQuality != null && !zoomPatch.isEmpty()
                && new CaptureJpegQuality(current, nativeQuality, "restoring", true).canRestore(nativeQuality)) {
            zoomPatch.put(QUALITY, nativeQuality);
            try {
                current = writeObserved(current, zoomPatch, false, null);
            } catch (Exception rejected) {
                current = driver.read();
            }
        }
        zoomPatch = differences(current, zoom);
        if (!zoomPatch.isEmpty()) current = writeObserved(current, zoomPatch, false, null);
        if (nativeQuality != null && (jpegOriginal != null || !same(nativeQuality, current.get(QUALITY)))) {
            jpegOriginal = nativeQuality;
            current = restoreJpeg(current);
        }
        return current;
    }

    boolean restoredQuality() {
        return restoredQuality;
    }

    private Map<String,String> restoreJpeg(Map<String,String> current) throws Exception {
        if (!JPEG.equals(current.get(STORAGE)))
            throw new IOException("JPEG quality restore needs the original JPEG context");
        String expected = jpegOriginal;
        if (!expected.equals(current.get(QUALITY))) {
            if (!new CaptureJpegQuality(current, expected, "restoring", true).canRestore(expected))
                throw new IOException("JPEG quality restore tier unavailable: " + expected);
            Exception rejected = null;
            try {
                current = writeObserved(current, single(QUALITY, expected), false, null);
            } catch (Exception error) {
                rejected = error;
                current = driver.read();
            }
            if (!JPEG.equals(current.get(STORAGE)) || !expected.equals(current.get(QUALITY)))
                throw new IOException("JPEG quality restore differs: expected=" + expected + " actual=" + current.get(QUALITY), rejected);
        }
        restoredQuality = true;
        jpegOriginal = null;
        return current;
    }

    /**
     * Save the planned state before touching the camera. Optional writes require
     * a committed record. Mandatory format changes still have in-process rollback.
     */
    private boolean write(Map<String,String> current, Map<String,String> patch, boolean optional) throws Exception {
        return write(current, patch, optional, null);
    }

    private boolean write(Map<String,String> current, Map<String,String> patch, boolean optional,
                          CaptureGeometry expectedDimensions) throws Exception {
        return writeObserved(current, patch, optional, expectedDimensions) != null;
    }

    private Map<String,String> writeObserved(Map<String,String> current, Map<String,String> patch, boolean optional,
                                            CaptureGeometry expectedDimensions) throws Exception {
        Map<String,String> before = snapshot(current);
        Map<String,String> requested = new LinkedHashMap<String,String>(before);
        requested.putAll(patch);
        if (expectedDimensions != null) requested.put(SIZE, expectedDimensions.toString());
        boolean saved = save(before, requested);
        if (optional && journal != null && !saved) return null;
        restorePending = true;
        try {
            driver.write(patch);
        } catch (Exception error) {
            try { settle(driver.read()); }
            catch (Exception ignored) { /* Keep the committed pre-write record. */ }
            throw error;
        }
        Map<String,String> after = driver.read();
        settle(after);
        return after;
    }

    private void settle(Map<String,String> current) {
        // A temporarily unreadable value cannot supersede the last recovery state.
        if (jpegOriginal != null && JPEG.equals(current.get(STORAGE)) && current.get(QUALITY) == null) return;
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

    private static boolean awaitingQuality(Map<String,String> now, Recovery recovery) {
        if (now.containsKey(QUALITY)) return false;
        for (Map<String,String> state : Arrays.asList(recovery.left, recovery.requested)) {
            if (sameMode(now, state) && (state.containsKey(QUALITY) ||
                    (recovery.jpegOriginal != null && JPEG.equals(now.get(STORAGE)))))
                return true;
        }
        return false;
    }

    private static boolean sameDimensions(Map<String,String> current, Map<String,String> candidate,
                                          Map<String,String> original) {
        for (String key : DIMENSIONS)
            if (original.containsKey(key) && (candidate.get(key) == null || !same(current.get(key), candidate.get(key))))
                return false;
        return true;
    }

    private static boolean pendingLogicalWrite(Map<String,String> current, Recovery pending) {
        // In the pre-write crash window, a logical write can derive a
        // different numeric size (for example with APS-C Auto).
        boolean logicalChanged = false;
        for (String key : new String[]{PhotoFormat.ASPECT, PhotoFormat.SIZE}) {
            String target = pending.requested.get(key);
            if (target == null) continue;
            if (!target.equals(current.get(key))) return false;
            logicalChanged |= !target.equals(pending.left.get(key));
        }
        String value=current.get(SIZE);
        CaptureGeometry dimensions=parseSize(value);
        return logicalChanged && dimensions!=null && listed(current.get(SIZE+"-values"),value)
            && (current.get(PhotoFormat.ASPECT)==null || current.get(PhotoFormat.ASPECT).equals(PhotoFormat.aspectOf(dimensions)));
    }

    private static CaptureGeometry parseSize(String value) {
        try { return CaptureGeometry.parse(value); }
        catch (IOException ignored) { return null; }
    }

    private static boolean sameContext(Map<String,String> first, Map<String,String> second) {
        return sameMode(first, second) && same(first.get(QUALITY), second.get(QUALITY));
    }

    private static boolean sameMode(Map<String,String> first, Map<String,String> second) {
        String mode = first.get(STORAGE);
        return mode != null && second != null && mode.equals(second.get(STORAGE));
    }

    /** Keys restored on their own, after the format: digital zoom and Multi Frame NR. */
    private static final String[] RESTORED_LAST = {DIGITAL_ZOOM[0], DIGITAL_ZOOM[1], DIGITAL_ZOOM[2], MULTI_FRAME_NR};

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

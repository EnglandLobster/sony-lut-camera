package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class CapturePrescaleTest {
    private static final CaptureGeometry FULL = new CaptureGeometry(7952, 5304);
    private static final CaptureGeometry M = new CaptureGeometry(5168, 3448);
    private static final CaptureGeometry S = new CaptureGeometry(3984, 2656);
    private static final CaptureGeometry WIDE = new CaptureGeometry(7952, 4472);
    private static final CaptureGeometry M_WIDE = new CaptureGeometry(5168, 2912);
    private static final CaptureGeometry S_WIDE = new CaptureGeometry(3984, 2240);
    private static final CaptureGeometry M_FOUR_THREE = new CaptureGeometry(4592, 3448);
    private static final CaptureGeometry M_SQUARE = new CaptureGeometry(3448, 3448);
    /** A6300 2.01 reports PROP_VERSION_PLATFORM 2.15: Scale/Crop outputs allowed. */
    private static final FilterStorePolicy MODERN = FilterStorePolicy.forPlatform("2.15");

    private static final class Image {
        final CaptureGeometry size;
        int releases;

        Image(CaptureGeometry size) { this.size = size; }
    }

    private static final class Camera implements CapturePrescale.Camera {
        final Image developed;

        Camera() { this(FULL); }
        Camera(CaptureGeometry source) { developed = new Image(source); }
        final List<FakeFilter> filters = new ArrayList<FakeFilter>();
        final List<Image> outputs = new ArrayList<Image>();
        String failure, event, detail;
        boolean failCrop;
        /** Throw OutOfMemoryError from this event or from the clock after the first release. */
        String throwOnEvent;
        boolean clockFailsAfterRelease;
        int clockReads, peakLive = 1;

        public CapturePrescale.Filter open(CapturePrescale.Step step) throws IOException {
            if (step.crop && !filters.isEmpty())
                check(developed.releases == 1, "developed slot freed before even opening the crop filter");
            FakeFilter filter = new FakeFilter(step);
            if (filter.fault("missing")) throw new NoClassDefFoundError("Sony filter missing");
            if (filter.fault("create")) throw new IOException("constructor");
            filters.add(filter);
            return filter;
        }

        public String validate(Object output, Object input, CaptureGeometry expected) throws IOException {
            FakeFilter filter = filters.get(filters.size() - 1);
            check(input == filter.source && ((Image) input).releases == 0, "live filter source validated");
            expected.verify(((Image) output).size.width, ((Image) output).size.height);
            for (String invalid : new String[]{"format", "alignment", "bounds", "alias_memory"})
                if (filter.fault(invalid)) throw new IOException(invalid);
            return "out_format=0 out_canvas=" + expected + " out_target=" + expected + "+0+0 out_mem=100 desc=d"
                + outputs.indexOf(output);
        }

        /** An injected failure leaves the image owned (not released). */
        public boolean releaseImage(Object image) {
            if (image == developed && "release_source".equals(failure)) return false;
            if (image != developed && "release_scaled".equals(failure) && !((Image) image).size.same(developed.size)
                    && outputs.indexOf(image) == 0 && outputs.size() > 1) return false;
            check(++((Image) image).releases == 1, "double image release");
            return true;
        }

        void checkSlots(int expected) {
            int live = developed.releases == 0 ? 1 : 0;
            for (Image output : outputs) if (output.releases == 0) live++;
            peakLive = Math.max(peakLive, live);
            check(live == expected && peakLive <= 2, "expected " + expected + " live slots, got " + live);
        }

        public long now() {
            if (clockFailsAfterRelease && developed.releases > 0) throw new OutOfMemoryError("clock after release");
            return ++clockReads;
        }

        public void event(String name, String fields) {
            if (name.equals(throwOnEvent)) { throwOnEvent = null; throw new OutOfMemoryError(name); }
            check(event == null, "one prescale outcome per shot");
            event = name;
            detail = fields;
        }

        private final class FakeFilter implements CapturePrescale.Filter {
            final CapturePrescale.Step step;
            Image source, input, output;
            boolean outputClaimed;
            int clears, releases;

            FakeFilter(CapturePrescale.Step step) { this.step = step; }

            boolean fault(String point) { return step.crop == failCrop && point.equals(failure); }

            public boolean isSupported() { return !fault("unsupported"); }

            public void configure(CapturePrescale.Step requested) throws IOException {
                check(requested == step, "same stage used to open and configure");
                if (fault("configure")) throw new IOException("configure");
            }

            public void setSource(Object input) throws IOException {
                source = (Image) input;
                this.input = source;
                if (fault("source")) throw new IOException("setSource");
            }

            public boolean execute() throws IOException {
                check(source.releases == 0, "live source at execute");
                checkSlots(1);
                if (fault("execute_exception")) throw new IOException("execute");
                if (fault("memory")) throw new OutOfMemoryError("execute");
                if (fault("execute_false")) return false;
                output = new Image(fault("wrong_size") ? FULL : step.size);
                outputs.add(output);
                checkSlots(2);
                return true;
            }

            public Object getOutput() throws IOException {
                if (fault("null")) return null;
                if (fault("alias_source")) return source;
                if (fault("output_exception")) throw new IOException("getOutput");
                outputClaimed = true;
                return output;
            }

            public void clearSources() throws IOException {
                check(++clears == 1 && releases == 0, "clear sources before release");
                source = null;
                if (fault("clear")) throw new IOException("clearSources");
            }

            public void release() throws IOException {
                check(++releases == 1 && clears == 1, "filter released once even if clearing failed");
                if (output != null && !outputClaimed) releaseImage(output);
                if (fault("release")) throw new IOException("release");
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void skipped(CaptureGeometry source, CaptureGeometry target, CaptureGeometry nativeTier,
                                boolean raw, String reason) {
        Camera camera = new Camera(source);
        Image developed = camera.developed;
        CapturePrescale.Result result = CapturePrescale.apply(camera, developed, source, target, nativeTier, raw, MODERN);
        check(result.image == developed && result.size.same(source) && result.descriptor == null, "unchanged " + reason);
        check(!result.sourceConsumed, "shared source");
        check(camera.filters.isEmpty() && camera.clockReads == 0 && developed.releases == 0, "no filter work");
        check(camera.event.equals("prescale_skipped") && camera.detail.contains("reason=" + reason), reason);
        camera.checkSlots(1);
        camera.releaseImage(result.image);
        camera.checkSlots(0);
    }

    private static void transformed(CaptureGeometry source, CaptureGeometry target, CaptureGeometry nativeTier,
                                    boolean scale, boolean crop, int left, int top) {
        Camera camera = new Camera(source);
        Image developed = camera.developed;
        CapturePrescale.Result result = CapturePrescale.apply(camera, developed, source, target, nativeTier, false, MODERN);
        Image graded = (Image) result.image;
        check(graded != developed && graded.size.same(target) && result.size.same(target), "exact LUT/store target");
        check(result.sourceConsumed && developed.releases == 1 && graded.releases == 0,
            "developed released inside apply; one live result");
        check(camera.filters.size() == (scale && crop ? 2 : 1), "exact filter count");
        Image cropInput = developed;
        if (scale) {
            Camera.FakeFilter first = camera.filters.get(0);
            CaptureGeometry expected = crop ? nativeTier : target;
            check(!first.step.crop && first.input == developed && first.step.size.same(expected), "scale developer output first");
            cropInput = first.output;
            check(first.output.releases == (crop ? 1 : 0), "scaled intermediate released only when followed by crop");
        }
        if (crop) {
            Camera.FakeFilter last = camera.filters.get(camera.filters.size() - 1);
            check(last.step.crop && last.input == cropInput && last.output == graded, "crop is final");
            check(last.step.left == left && last.step.top == top && last.step.size.same(target), "centered aligned exact crop");
        }
        for (Camera.FakeFilter filter : camera.filters) check(filter.releases == 1, "filter released");
        check(camera.event.equals("prescale_done") && camera.detail.contains("dst=" + target)
            && camera.detail.contains("jpeg=" + target), "actual output and JPEG size logged");
        check(camera.detail.contains("scale_ms=" + (scale ? 1 : 0)) && camera.detail.contains("crop_ms=" + (crop ? 1 : 0)),
            "both execution times logged");
        check(camera.detail.contains("single_slot=true"), "single slot logged");
        check(("d" + camera.outputs.indexOf(graded)).equals(result.descriptor), "LUT expects the validated output's descriptor");
        camera.checkSlots(1);
        camera.releaseImage(graded);
        camera.checkSlots(0);
        check(camera.peakLive == 2, "filters reached exactly two live slots");
    }

    private static void fallback(String fault, boolean crop, CaptureGeometry target, CaptureGeometry nativeTier) {
        Camera camera = new Camera();
        camera.failure = fault;
        camera.failCrop = crop;
        CapturePrescale.Result result = CapturePrescale.apply(camera, camera.developed, FULL, target, nativeTier, false, MODERN);
        boolean releaseFailed = fault.equals("release_source");
        // A developed image that could not be released stays the shot's only
        // image: the scaled output is dropped instead, never two live slots.
        boolean useScaled = !releaseFailed && crop && !nativeTier.same(FULL);
        CaptureGeometry fallbackSize = useScaled ? nativeTier : FULL;
        Image fallback = useScaled ? camera.filters.get(0).output : camera.developed;
        check(result.image == fallback && result.size.same(fallbackSize) && fallback.releases == 0,
            "grade and save the last validated buffer after " + fault);
        check(result.sourceConsumed == useScaled && camera.developed.releases == (useScaled ? 1 : 0), "fallback ownership");
        String stage = releaseFailed ? "release_source:" : crop ? "crop:" : "scale:";
        check(camera.detail.contains("source_consumed=" + useScaled), "fallback ownership logged");
        check(camera.event.equals("prescale_fallback") && camera.detail.contains("reason=" + stage)
            && camera.detail.contains("dst=" + fallbackSize) && camera.detail.contains("jpeg=" + target), "fallback diagnostic");
        boolean executed = !releaseFailed && !fault.equals("missing") && !fault.equals("create") && !fault.equals("unsupported")
            && !fault.equals("configure") && !fault.equals("source");
        boolean scaled = releaseFailed || useScaled || !crop && executed;
        check(camera.detail.contains("scale_ms=" + (scaled ? 1 : 0))
            && camera.detail.contains("crop_ms=" + (crop && executed ? 1 : 0)), "fallback timings include failed execute");
        if (releaseFailed) check(camera.filters.size() == 1, "unconfirmed release prevented opening crop");
        for (Camera.FakeFilter filter : camera.filters) check(filter.releases == 1, "released filter on " + fault);
        for (Image output : camera.outputs) if (output != fallback) check(output.releases == 1, "released output on " + fault);
        camera.checkSlots(1);
        camera.failure = null;
        camera.releaseImage(fallback);
        camera.checkSlots(0);
    }

    /** Two stages: the crop succeeded but the scaled intermediate could not
     * be released. Keep that intermediate, drop the crop output: one slot. */
    private static void releaseScaledFails() {
        Camera camera = new Camera();
        camera.failure = "release_scaled";
        CapturePrescale.Result result = CapturePrescale.apply(camera, camera.developed, FULL, S_WIDE, S, false, MODERN);
        Image scaled = camera.outputs.get(0), cropped = camera.outputs.get(1);
        check(result.image == scaled && result.size.same(S) && result.sourceConsumed && "d0".equals(result.descriptor), "scaled intermediate kept with its descriptor");
        check(cropped.releases == 1 && camera.developed.releases == 1 && scaled.releases == 0, "crop output dropped");
        check(camera.detail.contains("reason=release_scaled:"), "release failure logged");
        camera.checkSlots(1);
        camera.failure = null;
        camera.releaseImage(scaled);
        camera.checkSlots(0);
    }

    /** Crop only (L 16:9): the developed source could not be released after
     * the crop; the developed image stays the only slot. */
    private static void cropOnlyReleaseFails() {
        Camera camera = new Camera();
        camera.failure = "release_source";
        CapturePrescale.Result result = CapturePrescale.apply(camera, camera.developed, FULL, WIDE, FULL, false, MODERN);
        check(result.image == camera.developed && result.size.same(FULL) && !result.sourceConsumed, "developed kept");
        check(camera.outputs.get(0).releases == 1, "crop output dropped");
        camera.checkSlots(1);
        camera.failure = null;
        camera.releaseImage(camera.developed);
        camera.checkSlots(0);
    }

    /**
     * One "+原片" shot as PreJpegProbeActivity.process runs it: prescale, the
     * original stored from the result with release_source=false, graded in
     * place, then stored with release_source=true. Each store must find a
     * free Sony slot (one live image) and expect the buffer's own size.
     */
    private static void pairedShot(CaptureGeometry target, CaptureGeometry nativeTier, String label, String fault) {
        Camera camera = new Camera();
        camera.failure = fault;
        CapturePrescale.Result result = CapturePrescale.apply(camera, camera.developed, FULL, target, nativeTier, false, MODERN);
        Image image = (Image) result.image;
        camera.checkSlots(1);
        check(image.releases == 0, label + ": live buffer for both stores");
        // Original store, release_source=false: expected SOF is the buffer size.
        CaptureGeometry originalGeometry = result.size;
        check(originalGeometry.same(image.size), label + ": original verified against the stored buffer");
        if (fault == null) check(image.size.same(target), label + ": original has the requested size");
        camera.checkSlots(1);
        // Graded in place, then the final store hands the slot to Sony.
        camera.failure = null;
        if (image == camera.developed && camera.developed.releases == 0) camera.releaseImage(image);
        else if (image != camera.developed) camera.releaseImage(image);
        camera.checkSlots(0);
        check(camera.peakLive <= 2, label + ": never more than one extra slot");
    }

    /** Before PF 2.10 (or with no readable version) no Sony filter is ever
     * opened: the developed buffer is the store, whatever the target. */
    private static void disabled(String platform, CaptureGeometry target, CaptureGeometry nativeTier, boolean raw) {
        Camera camera = new Camera();
        Image developed = camera.developed;
        FilterStorePolicy policy = FilterStorePolicy.forPlatform(platform);
        check(!policy.allowed, platform + " must not store filter outputs");
        CapturePrescale.Result result = CapturePrescale.apply(camera, developed, FULL, target, nativeTier, raw, policy);
        check(result.image == developed && result.size.same(FULL) && !result.sourceConsumed && result.descriptor == null,
            platform + " " + target + ": developed buffer unchanged");
        check(camera.filters.isEmpty() && camera.outputs.isEmpty() && camera.clockReads == 0 && developed.releases == 0,
            platform + " " + target + ": no ScaleImageFilter/CropImageFilter constructed");
        String reason = FilterStorePolicy.parse(platform) == null ? "platform_pf_unknown" : "platform_pf";
        check("prescale_disabled".equals(camera.event) && camera.detail.contains("reason=" + reason + " ")
            && camera.detail.contains("platform=" + platform)
            && camera.detail.contains("needed=" + (target != null && !target.same(FULL))), "capability event: " + camera.detail);
        camera.checkSlots(1);
        camera.releaseImage(developed);
        camera.checkSlots(0);
        Camera noPolicy = new Camera();
        check(CapturePrescale.apply(noPolicy, noPolicy.developed, FULL, target, nativeTier, raw, null).image == noPolicy.developed
            && noPolicy.filters.isEmpty() && noPolicy.event.equals("prescale_disabled"), "missing policy is not a bypass");
    }

    /** An allocation failure after a confirmed release (the success report,
     * or the clock) must return the live final output: never the consumed
     * developed image or released intermediate, and never release the output. */
    private static void failsAfterRelease(CaptureGeometry target, CaptureGeometry nativeTier, boolean clock, String label) {
        Camera camera = new Camera();
        if (clock) camera.clockFailsAfterRelease = true;
        else camera.throwOnEvent = "prescale_done";
        CapturePrescale.Result result = CapturePrescale.apply(camera, camera.developed, FULL, target, nativeTier, false, MODERN);
        Image output = camera.outputs.get(camera.outputs.size() - 1);
        check(result.image == output && output.releases == 0 && output.size.same(target) && result.size.same(target),
            label + ": live final output returned");
        check(result.sourceConsumed && camera.developed.releases == 1, label + ": developed released exactly once");
        for (Image other : camera.outputs) if (other != output) check(other.releases == 1, label + ": intermediate released once");
        check(("d" + camera.outputs.indexOf(output)).equals(result.descriptor), label + ": descriptor of the live output");
        if (!clock) check("prescale_fallback".equals(camera.event) && camera.detail.contains("reason=report:"), label + ": logged");
        else check(camera.event == null, label + ": log lines that need the clock are dropped, not thrown");
        camera.checkSlots(1);
        camera.releaseImage(output);
        camera.checkSlots(0);
    }

    public static void main(String[] args) {I18n.force("zh");
        check("0123abcd".equals(CapturePrescale.descriptor("out_mem=1 desc=0123abcd")), "trailing token");
        check("ff".equals(CapturePrescale.descriptor("desc=ff canvas=1x1")), "leading token");
        check(CapturePrescale.descriptor("out_mem=1") == null && CapturePrescale.descriptor(null) == null
            && CapturePrescale.descriptor("desc= x") == null, "missing token");
        skipped(FULL, FULL, null, false, "already_target");
        skipped(M, M, null, false, "already_target");
        skipped(S, M, null, false, "no_same_aspect_scale");
        skipped(FULL, null, null, false, "no_same_aspect_scale");
        skipped(FULL, M_WIDE, M, true, "raw_store");
        skipped(FULL, M_WIDE, null, false, "no_same_aspect_scale");
        skipped(FULL, M_WIDE, S, false, "no_same_aspect_scale");

        transformed(FULL, M, null, true, false, 0, 0);
        transformed(FULL, S, null, true, false, 0, 0);
        transformed(FULL, WIDE, FULL, false, true, 0, 416);
        transformed(FULL, WIDE, null, false, true, 0, 416);
        transformed(FULL, M_WIDE, M, true, true, 0, 268);
        transformed(FULL, S_WIDE, S, true, true, 0, 208);
        transformed(FULL, M_FOUR_THREE, M, true, true, 288, 0);
        transformed(FULL, M_SQUARE, M, true, true, 860, 0);
        transformed(FULL, new CaptureGeometry(7072,5304), FULL, false, true, 440, 0);
        transformed(FULL, new CaptureGeometry(5304,5304), FULL, false, true, 1324, 0);
        // Some native tiers and JPEG targets are independently rounded by Sony.
        CaptureGeometry compact = new CaptureGeometry(5184,3888);
        transformed(compact, new CaptureGeometry(3648,2052), new CaptureGeometry(3648,2736), true, true, 0, 342);
        transformed(compact, new CaptureGeometry(3888,3888), compact, false, true, 648, 0);
        transformed(compact, new CaptureGeometry(3640,2048), new CaptureGeometry(3648,2736), true, true, 4, 344);
        for (String fault : new String[]{"missing", "create", "unsupported", "configure", "source",
                "execute_false", "execute_exception", "memory", "null", "alias_source",
                "output_exception", "wrong_size", "format", "alignment", "bounds", "alias_memory", "clear", "release"}) {
            fallback(fault, false, M_WIDE, M);
            fallback(fault, true, M_WIDE, M);
        }
        fallback("execute_false", true, S_WIDE, S);
        fallback("execute_false", true, M_FOUR_THREE, M);
        fallback("unsupported", true, M_SQUARE, M);
        fallback("execute_false", true, WIDE, FULL);
        fallback("release_source", true, M_WIDE, M);
        fallback("release_source", false, M_WIDE, M);
        releaseScaledFails();
        cropOnlyReleaseFails();
        // "+原片" x {L, M, S} x {3:2, 16:9}, A7R II / RX1R II 42 MP tiers.
        pairedShot(FULL, null, "L 3:2", null);
        pairedShot(WIDE, FULL, "L 16:9", null);
        pairedShot(M, null, "M 3:2", null);
        pairedShot(M_WIDE, M, "M 16:9", null);
        pairedShot(S, null, "S 3:2", null);
        pairedShot(S_WIDE, S, "S 16:9", null);
        for (String fault : new String[]{"release_source", "release_scaled"}) {
            pairedShot(S, null, "S 3:2 " + fault, fault);
            pairedShot(S_WIDE, S, "S 16:9 " + fault, fault);
            pairedShot(M_WIDE, M, "M 16:9 " + fault, fault);
            pairedShot(WIDE, FULL, "L 16:9 " + fault, fault);
        }
        // PF < 2.10 and unreadable versions: no filter, for every target.
        for (String platform : new String[]{"2.3", "2.4", "2.6", "2.7", "1.1", null, "", "2", "2.x", "2.10.1"})
            for (CaptureGeometry target : new CaptureGeometry[]{FULL, M, S, WIDE, M_WIDE, S_WIDE, M_FOUR_THREE, M_SQUARE, null}) {
                disabled(platform, target, target == null || target.same(FULL) || PhotoFormat.aspectOf(target).equals("3:2") ? null : M, false);
                disabled(platform, target, M, true);
            }
        for (boolean clock : new boolean[]{false, true}) {
            failsAfterRelease(S, null, clock, "S scale");
            failsAfterRelease(WIDE, FULL, clock, "L 16:9 crop");
        }
        // With a scale before the crop, a failing clock already fails the crop
        // stage (covered by fallback); the report failure follows both releases.
        failsAfterRelease(S_WIDE, S, false, "S 16:9 scale+crop");
        failsAfterRelease(M_SQUARE, M, false, "M 1:1 scale+crop");
        System.out.println("PASS platform gate: no Sony filter before PF 2.10; allocation failure after release keeps the live output");
        System.out.println("PASS single-slot prescale, exact aligned crops, +原片 from the scaled buffer and validated-buffer fallback");
    }
}

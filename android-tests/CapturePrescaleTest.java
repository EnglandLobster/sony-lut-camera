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
        int clockReads;

        public CapturePrescale.Filter open(CapturePrescale.Step step) throws IOException {
            FakeFilter filter = new FakeFilter(step);
            if (filter.fault("missing")) throw new NoClassDefFoundError("Sony filter missing");
            if (filter.fault("create")) throw new IOException("constructor");
            filters.add(filter);
            return filter;
        }

        public String validate(Object output, Object original, Object input,
                               CaptureGeometry expected) throws IOException {
            FakeFilter filter = filters.get(filters.size() - 1);
            check(original == developed && developed.releases == 0, "developer output retained through validation");
            check(input == filter.source && ((Image) input).releases == 0, "live filter source validated");
            expected.verify(((Image) output).size.width, ((Image) output).size.height);
            for (String invalid : new String[]{"format", "alignment", "bounds", "alias_memory"})
                if (filter.fault(invalid)) throw new IOException(invalid);
            return "out_format=0 out_canvas=" + expected + " out_target=" + expected + "+0+0 out_mem=100";
        }

        public void releaseImage(Object image) {
            check(++((Image) image).releases == 1, "double image release");
        }

        public long now() { return ++clockReads; }

        public void event(String name, String fields) {
            check(event == null, "one prescale outcome per shot");
            event = name;
            detail = fields;
        }

        private final class FakeFilter implements CapturePrescale.Filter {
            final CapturePrescale.Step step;
            Image source, input, output;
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
                if (fault("execute_exception")) throw new IOException("execute");
                if (fault("memory")) throw new OutOfMemoryError("execute");
                return !fault("execute_false");
            }

            public Object getOutput() throws IOException {
                if (fault("null")) return null;
                if (fault("alias_source")) return source;
                if (fault("output_exception")) throw new IOException("getOutput");
                if (fault("alias_developed")) return developed;
                output = new Image(fault("wrong_size") ? FULL : step.size);
                outputs.add(output);
                return output;
            }

            public void clearSources() throws IOException {
                check(++clears == 1 && releases == 0, "clear sources before release");
                source = null;
                if (fault("clear")) throw new IOException("clearSources");
            }

            public void release() throws IOException {
                check(++releases == 1 && clears == 1, "filter released once even if clearing failed");
                if (fault("release")) throw new IOException("release");
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void skipped(CaptureGeometry source, CaptureGeometry target, CaptureGeometry nativeTier,
                                boolean raw, String reason) {
        Camera camera = new Camera();
        Image developed = new Image(source);
        CapturePrescale.Result result = CapturePrescale.apply(camera, developed, source, target, nativeTier, raw);
        check(result.image == developed && result.size.same(source), "unchanged " + reason);
        check(camera.filters.isEmpty() && camera.clockReads == 0 && developed.releases == 0, "no filter work");
        check(camera.event.equals("prescale_skipped") && camera.detail.contains("reason=" + reason), reason);
    }

    private static void transformed(CaptureGeometry source, CaptureGeometry target, CaptureGeometry nativeTier,
                                    boolean scale, boolean crop, int left, int top) {
        Camera camera = new Camera(source);
        Image developed = camera.developed;
        CapturePrescale.Result result = CapturePrescale.apply(camera, developed, source, target, nativeTier, false);
        Image graded = (Image) result.image;
        check(graded != developed && graded.size.same(target) && result.size.same(target), "exact LUT/store target");
        check(developed.releases == 0 && graded.releases == 0, "original and final output remain live");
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
        camera.releaseImage(graded);
        camera.releaseImage(developed);
    }

    private static void fallback(String fault, boolean crop, CaptureGeometry target, CaptureGeometry nativeTier) {
        Camera camera = new Camera();
        camera.failure = fault;
        camera.failCrop = crop;
        CapturePrescale.Result result = CapturePrescale.apply(camera, camera.developed, FULL, target, nativeTier, false);
        check(result.image == camera.developed && result.size.same(FULL) && camera.developed.releases == 0,
            "grade and save the original developer buffer after " + fault);
        check(camera.event.equals("prescale_fallback") && camera.detail.contains("reason=" + (crop ? "crop:" : "scale:"))
            && camera.detail.contains("dst=" + FULL) && camera.detail.contains("jpeg=" + target), "fallback diagnostic");
        boolean executed = !fault.equals("missing") && !fault.equals("create") && !fault.equals("unsupported")
            && !fault.equals("configure") && !fault.equals("source");
        boolean scaled = crop ? !nativeTier.same(FULL) : executed;
        check(camera.detail.contains("scale_ms=" + (scaled ? 1 : 0))
            && camera.detail.contains("crop_ms=" + (crop && executed ? 1 : 0)), "fallback timings include failed execute");
        for (Camera.FakeFilter filter : camera.filters) check(filter.releases == 1, "released filter on " + fault);
        for (Image output : camera.outputs) check(output.releases == 1, "released output on " + fault);
    }

    public static void main(String[] args) {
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
        transformed(FULL, new CaptureGeometry(3984,2240), S, true, true, 0, 208);
        CaptureGeometry mFourThree = new CaptureGeometry(4592,3448);
        CaptureGeometry mSquare = new CaptureGeometry(3448,3448);
        transformed(FULL, mFourThree, M, true, true, 288, 0);
        transformed(FULL, mSquare, M, true, true, 860, 0);
        transformed(FULL, new CaptureGeometry(7072,5304), FULL, false, true, 440, 0);
        transformed(FULL, new CaptureGeometry(5304,5304), FULL, false, true, 1324, 0);
        // Some native tiers and JPEG targets are independently rounded by Sony.
        CaptureGeometry compact = new CaptureGeometry(5184,3888);
        transformed(compact, new CaptureGeometry(3648,2052), new CaptureGeometry(3648,2736), true, true, 0, 342);
        transformed(compact, new CaptureGeometry(3888,3888), compact, false, true, 648, 0);
        transformed(compact, new CaptureGeometry(3640,2048), new CaptureGeometry(3648,2736), true, true, 4, 344);
        for (String fault : new String[]{"missing", "create", "unsupported", "configure", "source",
                "execute_false", "execute_exception", "memory", "null", "alias_source", "alias_developed",
                "output_exception", "wrong_size", "format", "alignment", "bounds", "alias_memory", "clear", "release"}) {
            fallback(fault, false, M_WIDE, M);
            fallback(fault, true, M_WIDE, M);
        }
        fallback("execute_false", true, mFourThree, M);
        fallback("unsupported", true, mSquare, M);
        fallback("execute_false", true, WIDE, FULL);
        System.out.println("PASS scale then crop, exact aligned output, stage timings and original-buffer fallback");
    }
}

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
        final Image developed = new Image(FULL);
        final List<FakeFilter> filters = new ArrayList<FakeFilter>();
        final List<Image> outputs = new ArrayList<Image>();
        String failingStage, failure, event, detail;
        int clockReads;

        public CapturePrescale.Filter open(CapturePrescale.Step step) throws IOException {
            if (fault(step, "missing")) throw new NoClassDefFoundError("Sony filter missing");
            if (fault(step, "create")) throw new IOException("constructor");
            FakeFilter filter = new FakeFilter(step);
            filters.add(filter);
            return filter;
        }

        public String validate(Object output, Object original, Object input,
                               CaptureGeometry expected) throws IOException {
            check(original == developed && developed.releases == 0, "original retained through validation");
            check(((Image) input).releases == 0, "filter source retained through validation");
            expected.verify(((Image) output).size.width, ((Image) output).size.height);
            for (String invalid : new String[]{"format", "alignment", "bounds", "alias_memory"})
                if (fault(filters.get(filters.size()-1).step, invalid)) throw new IOException(invalid);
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

        boolean fault(CapturePrescale.Step step, String point) {
            return step.name.equals(failingStage) && point.equals(failure);
        }

        private final class FakeFilter implements CapturePrescale.Filter {
            final CapturePrescale.Step step;
            Image source;
            int clears, releases;

            FakeFilter(CapturePrescale.Step step) { this.step = step; }

            public boolean isSupported() { return !fault(step, "unsupported"); }

            public void configure(CapturePrescale.Step requested) throws IOException {
                check(requested == step, "same stage configured as opened");
                if (fault(step, "configure")) throw new IOException("configure");
            }

            public void setSource(Object input) throws IOException {
                source = (Image) input;
                if (fault(step, "source")) throw new IOException("setSource");
            }

            public boolean execute() throws IOException {
                check(source.releases == 0, "live source at execute");
                if (fault(step, "execute_exception")) throw new IOException("execute");
                if (fault(step, "memory")) throw new OutOfMemoryError("execute");
                return !fault(step, "execute_false");
            }

            public Object getOutput() throws IOException {
                if (fault(step, "null")) return null;
                if (fault(step, "alias_source")) return source;
                if (fault(step, "alias_original")) return developed;
                if (fault(step, "output_exception")) throw new IOException("getOutput");
                Image output = new Image(fault(step, "wrong_size") ? FULL : step.size);
                outputs.add(output);
                return output;
            }

            public void clearSources() throws IOException {
                check(++clears == 1 && releases == 0, "clear sources before release");
                source = null;
                if (fault(step, "clear")) throw new IOException("clearSources");
            }

            public void release() throws IOException {
                check(++releases == 1 && clears == 1, "filter released once even if clearing failed");
                if (fault(step, "release")) throw new IOException("release");
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void skipped(CaptureGeometry source, CaptureGeometry target, boolean raw, String reason) {
        Camera camera = new Camera();
        Image developed = new Image(source);
        check(CapturePrescale.apply(camera, developed, source, target, raw) == developed, "unchanged " + reason);
        check(camera.filters.isEmpty() && camera.clockReads == 0 && developed.releases == 0, "no filter work");
        check(camera.event.equals("prescale_skipped") && camera.detail.contains("reason=" + reason), reason);
    }

    private static void transformed(CaptureGeometry target, int left, int top, CaptureGeometry cropSize,
                                    boolean scale) {
        Camera camera = new Camera();
        Image graded = (Image) CapturePrescale.apply(camera, camera.developed, FULL, target, false);
        check(graded != camera.developed && graded.size.same(target), "exact LUT size " + target);
        // The paired store can still submit the untouched full-size developer
        // output while the independent output belongs to the LUT and preview.
        check(camera.developed.size.same(FULL) && camera.developed.releases == 0, "ungraded original remains live");
        check(graded.releases == 0, "transferred result remains live");
        check(camera.filters.size() == (cropSize == null || !scale ? 1 : 2), "filter count");
        if (cropSize != null) {
            CapturePrescale.Step crop = camera.filters.get(0).step;
            check(crop.crops() && crop.size.same(cropSize) && crop.left == left && crop.top == top,
                "centered crop " + target + " actual=" + crop.left + "," + crop.top + " " + crop.size);
            check(crop.left % 2 == 0 && crop.size.width % 2 == 0, "even UYVY x and width");
        }
        if (scale) {
            CapturePrescale.Step last = camera.filters.get(camera.filters.size()-1).step;
            check(!last.crops() && last.size.same(target), "scale to exact readback");
        }
        for (Camera.FakeFilter filter : camera.filters) check(filter.releases == 1, "filter released");
        for (Image image : camera.outputs) check(image.releases == (image == graded ? 0 : 1), "temporary released");
        check(camera.event.equals("prescale_done") && camera.detail.contains("dst=" + target)
            && camera.detail.contains("out_format=0 out_canvas=" + target), "valid output logged");
        if (cropSize == null) check(camera.detail.contains("crop_ms=0"), "no crop time");
        if (!scale) check(camera.detail.contains("scale_ms=0"), "no scale time");
        camera.releaseImage(graded);
        camera.releaseImage(camera.developed);
    }

    private static void fallback(String stage, String fault) {
        Camera camera = new Camera();
        camera.failingStage = stage;
        camera.failure = fault;
        Object result = CapturePrescale.apply(camera, camera.developed, FULL, M_WIDE, false);
        check(result == camera.developed && camera.developed.releases == 0, "safe fallback " + stage + "/" + fault);
        check(camera.event.equals("prescale_fallback") && camera.detail.contains("reason=" + stage + ":"), "fallback diagnostic");
        for (Camera.FakeFilter filter : camera.filters) check(filter.releases == 1, "released filter on " + fault);
        for (Image output : camera.outputs) check(output.releases == 1, "released output on " + fault);
    }

    public static void main(String[] args) {
        skipped(FULL, FULL, false, "already_target");
        skipped(M, M, false, "already_target");
        skipped(S, M, false, "would_upscale");
        skipped(FULL, null, false, "readback_unavailable");
        skipped(FULL, M, true, "raw_store");
        transformed(M, 0, 0, null, true);
        transformed(S, 0, 0, null, true);
        transformed(WIDE, 0, 416, WIDE, false);
        transformed(M_WIDE, 0, 412, new CaptureGeometry(7952, 4480), true);
        transformed(new CaptureGeometry(7072, 5304), 440, 0, new CaptureGeometry(7072, 5304), false);
        transformed(new CaptureGeometry(5304, 5304), 1324, 0, new CaptureGeometry(5304, 5304), false);
        for (String stage : new String[]{"crop", "scale"})
            for (String fault : new String[]{"missing", "create", "unsupported", "configure", "source",
                    "execute_false", "execute_exception", "memory", "null", "alias_source", "alias_original",
                    "output_exception", "wrong_size", "format", "alignment", "bounds", "alias_memory",
                    "clear", "release"}) fallback(stage, fault);
        System.out.println("PASS capture prescale geometry, fallback, ownership, original and RAW policy");
    }
}

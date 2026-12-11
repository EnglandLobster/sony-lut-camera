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
        String failure, event, detail;
        int clockReads;

        public CapturePrescale.Filter open() throws IOException {
            if (fault("missing")) throw new NoClassDefFoundError("Sony filter missing");
            if (fault("create")) throw new IOException("constructor");
            FakeFilter filter = new FakeFilter();
            filters.add(filter);
            return filter;
        }

        public String validate(Object output, Object input,
                               CaptureGeometry expected) throws IOException {
            check(input == developed && developed.releases == 0, "native developed buffer is the scale input");
            check(((Image) input).releases == 0, "filter source retained through validation");
            expected.verify(((Image) output).size.width, ((Image) output).size.height);
            for (String invalid : new String[]{"format", "alignment", "bounds", "alias_memory"})
                if (fault(invalid)) throw new IOException(invalid);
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

        boolean fault(String point) {
            return point.equals(failure);
        }

        private final class FakeFilter implements CapturePrescale.Filter {
            CaptureGeometry size;
            Image source;
            int clears, releases;

            public boolean isSupported() { return !fault("unsupported"); }

            public void configure(CaptureGeometry requested) throws IOException {
                size = requested;
                if (fault("configure")) throw new IOException("configure");
            }

            public void setSource(Object input) throws IOException {
                source = (Image) input;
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
                Image output = new Image(fault("wrong_size") ? FULL : size);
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
        check(CapturePrescale.apply(camera, developed, source, target, nativeTier, raw) == developed, "unchanged " + reason);
        check(camera.filters.isEmpty() && camera.clockReads == 0 && developed.releases == 0, "no filter work");
        check(camera.event.equals("prescale_skipped") && camera.detail.contains("reason=" + reason), reason);
    }

    private static void scaled(CaptureGeometry target, CaptureGeometry nativeTier, CaptureGeometry expected) {
        Camera camera = new Camera();
        Image graded = (Image) CapturePrescale.apply(camera, camera.developed, FULL, target, nativeTier, false);
        check(graded != camera.developed && graded.size.same(expected), "same-aspect LUT input " + target);
        check(camera.developed.releases == 0 && graded.releases == 0, "original and scale output remain live");
        check(camera.filters.size() == 1 && camera.filters.get(0).releases == 1, "exactly one scale filter");
        check(camera.event.equals("prescale_done") && camera.detail.contains("dst=" + expected)
            && camera.detail.contains("jpeg=" + target), "actual scale output and planned JPEG logged");
        camera.releaseImage(graded);
        camera.releaseImage(camera.developed);
    }

    private static void fallback(String fault) {
        Camera camera = new Camera();
        camera.failure = fault;
        Object result = CapturePrescale.apply(camera, camera.developed, FULL, M_WIDE, M, false);
        check(result == camera.developed && camera.developed.releases == 0, "safe fallback " + fault);
        check(camera.event.equals("prescale_fallback") && camera.detail.contains("reason=scale:"), "fallback diagnostic");
        if ("execute_false".equals(fault)) check(camera.detail.contains("after 1ms"), "failed operation timed separately");
        for (Camera.FakeFilter filter : camera.filters) check(filter.releases == 1, "released filter on " + fault);
        for (Image output : camera.outputs) check(output.releases == 1, "released output on " + fault);
    }

    public static void main(String[] args) {
        skipped(FULL, FULL, null, false, "already_scale_size");
        skipped(M, M, null, false, "already_scale_size");
        skipped(S, M, null, false, "no_same_aspect_scale");
        skipped(FULL, null, null, false, "no_same_aspect_scale");
        skipped(FULL, M, null, true, "raw_store");
        skipped(FULL, WIDE, FULL, false, "already_scale_size");
        skipped(FULL, M_WIDE, null, false, "no_same_aspect_scale");
        scaled(M, null, M);
        scaled(S, null, S);
        scaled(M_WIDE, M, M);
        scaled(new CaptureGeometry(3984,2240), S, S);

        CaptureGeometry compact = new CaptureGeometry(5184,3888);
        check(CapturePrescale.scaleSize(compact,new CaptureGeometry(3648,2052),new CaptureGeometry(3648,2736))
            .same(new CaptureGeometry(3648,2736)), "4:3 compact scales to the native tier");
        check(CapturePrescale.gradeCrop(M, M_WIDE, M, false), "grade the verified M 16:9 crop");
        check(CapturePrescale.gradeCrop(FULL, WIDE, FULL, false), "grade the L 16:9 crop without filtering");
        check(CapturePrescale.gradeCrop(compact, new CaptureGeometry(3888,3888), compact, false), "compact square crop");
        check(!CapturePrescale.gradeCrop(FULL, M_WIDE, M, false), "failed scale grades full input");
        check(!CapturePrescale.gradeCrop(M, M_WIDE, M, true), "RAW-associated buffers grade fully");
        check(!CapturePrescale.gradeCrop(compact, new CaptureGeometry(3888,2916),compact,false), "resize on both axes grades fully");
        for (String fault : new String[]{"missing", "create", "unsupported", "configure", "source",
                "execute_false", "execute_exception", "memory", "null", "alias_source",
                "output_exception", "wrong_size", "format", "alignment", "bounds", "alias_memory",
                "clear", "release"}) fallback(fault);
        System.out.println("PASS single native-aspect scale, ROI eligibility, original ownership and fallback");
    }
}

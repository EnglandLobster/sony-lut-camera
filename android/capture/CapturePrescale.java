package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;

/** Optional camera-side transform of the valid UYVY area, before grading. */
final class CapturePrescale {
    interface Filter {
        boolean isSupported() throws Exception;
        void setSource(Object image) throws Exception;
        void configure(Step step) throws Exception;
        boolean execute() throws Exception;
        Object getOutput() throws Exception;
        void clearSources() throws Exception;
        void release() throws Exception;
    }

    interface Camera {
        Filter open(Step step) throws Exception;
        String validate(Object output, Object developed, Object input, CaptureGeometry expected) throws Exception;
        void releaseImage(Object image);
        long now();
        void event(String name, String detail);
    }

    static final class Result {
        final Object image;
        final CaptureGeometry size;

        Result(Object image, CaptureGeometry size) {
            this.image = image;
            this.size = size;
        }
    }

    static final class Step {
        final boolean crop;
        final CaptureGeometry size;
        final int left, top;
        private Object output;
        private String info;
        private long executeMs;

        Step(boolean crop, CaptureGeometry input, CaptureGeometry size) {
            this.crop = crop;
            this.size = size;
            left = crop ? ((input.width - size.width) / 2) & ~1 : 0;
            top = crop ? ((input.height - size.height) / 2) & ~1 : 0;
        }
    }

    /** The dimensions to reach before cropping, from the negotiated native-aspect tier. */
    private static CaptureGeometry scaleSize(CaptureGeometry source, CaptureGeometry target,
                                             CaptureGeometry nativeTier) {
        if (target == null || !target.fits(source)) return null;
        String aspect = PhotoFormat.aspectOf(source);
        String targetAspect = PhotoFormat.aspectOf(target);
        if (aspect == null || targetAspect == null) return null;
        if (aspect.equals(targetAspect)) return target;
        if (nativeTier != null && nativeTier.fits(source) && target.fits(nativeTier)
                && aspect.equals(PhotoFormat.aspectOf(nativeTier))) return nativeTier;
        if (nativeTier == null && (target.width == source.width || target.height == source.height)) return source;
        return null;
    }

    /** The caller retains the developed image. A different result is independently owned. */
    static Result apply(Camera camera, Object image, CaptureGeometry source, CaptureGeometry target,
                        CaptureGeometry nativeTier, boolean savesRaw) {
        Result original = new Result(image, source);
        CaptureGeometry scaleSize = scaleSize(source, target, nativeTier);
        if (savesRaw || scaleSize == null || target.same(source)) {
            String reason = savesRaw ? "raw_store" : scaleSize == null ? "no_same_aspect_scale" : "already_target";
            camera.event("prescale_skipped", "reason=" + reason + " src=" + source + " dst=" + target);
            return original;
        }

        Step scale = scaleSize.same(source) ? null : new Step(false, source, scaleSize);
        Step crop = target.same(scaleSize) ? null : new Step(true, scaleSize, target);
        Object accepted = null;
        long start = camera.now();
        String stage = "scale";
        try {
            if (scale != null) execute(camera, scale, image, image);
            if (crop != null) {
                stage = "crop";
                execute(camera, crop, image, scale == null ? image : scale.output);
            }
            Step last = crop == null ? scale : crop;
            Result result = new Result(last.output, target);
            camera.event("prescale_done", "src=" + source + " dst=" + target + " jpeg=" + target
                + timings(camera, start, scale, crop) + " " + last.info);
            accepted = result.image;
            return result;
        } catch (Exception | LinkageError | OutOfMemoryError error) {
            Throwable cause = error instanceof InvocationTargetException && error.getCause() != null
                ? error.getCause() : error;
            camera.event("prescale_fallback", "reason=" + stage + ":" + cause + " src=" + source
                + " dst=" + source + " jpeg=" + target + timings(camera, start, scale, crop));
            // Firmware applies the negotiated JPEG format to the original developer output.
            return original;
        } finally {
            if (crop != null && crop.output != null && crop.output != accepted) camera.releaseImage(crop.output);
            if (scale != null && scale.output != null && scale.output != accepted) camera.releaseImage(scale.output);
        }
    }

    private static String timings(Camera camera, long start, Step scale, Step crop) {
        return " scale_ms=" + (scale == null ? 0 : scale.executeMs) + " crop_ms=" + (crop == null ? 0 : crop.executeMs)
            + " total_ms=" + (camera.now() - start);
    }

    private static void execute(Camera camera, Step step, Object developed, Object input) throws Exception {
        Filter filter = camera.open(step);
        try {
            if (!filter.isSupported()) throw new IOException("unsupported");
            filter.configure(step);
            filter.setSource(input);
            long start = camera.now();
            try {
                if (!filter.execute()) throw new IOException("execute returned false");
            } finally {
                step.executeMs = camera.now() - start;
            }
            Object candidate = filter.getOutput();
            if (candidate == null || candidate == input || candidate == developed)
                throw new IOException("no independent output");
            step.output = candidate;
            step.info = camera.validate(candidate, developed, input, step.size);
        } finally {
            try { filter.clearSources(); }
            finally { filter.release(); }
        }
    }
}

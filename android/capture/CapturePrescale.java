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
        String validate(Object output, Object developed, Object source, CaptureGeometry expected) throws Exception;
        void releaseImage(Object image);
        long now();
        void event(String name, String detail);
    }

    static final class Step {
        final String name;
        final CaptureGeometry size;
        final int left, top;

        Step(String name, CaptureGeometry size, int left, int top) {
            this.name = name;
            this.size = size;
            this.left = left;
            this.top = top;
        }

        boolean crops() { return "crop".equals(name); }
    }

    private static final class Output {
        final Object image;
        final String info;
        final long executeMs;

        Output(Object image, String info, long executeMs) {
            this.image = image;
            this.info = info;
            this.executeMs = executeMs;
        }
    }

    private static Step crop(CaptureGeometry source, CaptureGeometry target) {
        String aspect = PhotoFormat.aspectOf(target);
        long cross = (long) source.width * target.height - (long) source.height * target.width;
        // Sony's readback sizes are padded/rounded within each advertised ratio.
        if (cross == 0 || (aspect != null && aspect.equals(PhotoFormat.aspectOf(source)))) return null;
        int width = source.width, height = source.height;
        if (cross > 0) width = (height * target.width / target.height) & ~1;
        else height = width * target.height / target.width;
        int left = ((source.width - width) / 2) & ~1;
        int top = (source.height - height) / 2;
        return new Step("crop", new CaptureGeometry(width, height), left, top);
    }

    /**
     * The caller retains the developed image on every path. A different return
     * value is an independently owned image ready for preview, LUT and store.
     */
    static Object apply(Camera camera, Object image, CaptureGeometry source,
                        CaptureGeometry target, boolean savesRaw) {
        if (target == null || !target.fits(source) || target.same(source) || savesRaw) {
            String reason = target == null ? "readback_unavailable" : !target.fits(source) ? "would_upscale"
                : target.same(source) ? "already_target" : "raw_store";
            camera.event("prescale_skipped", "reason=" + reason + " src=" + source + " dst=" + target);
            return image;
        }

        Output cropped = null, scaled = null;
        boolean completed = false;
        long start = camera.now(), cropMs = 0, scaleMs = 0;
        String stage = "plan";
        try {
            Step crop = crop(source, target);
            CaptureGeometry size = crop == null ? source : crop.size;
            if (!target.fits(size)) throw new IOException("crop would require upscaling");
            if (crop != null) {
                stage = "crop";
                cropped = execute(camera, crop, image, image);
                cropMs = cropped.executeMs;
            }
            if (!target.same(size)) {
                stage = "scale";
                scaled = execute(camera, new Step(stage, target, 0, 0), image,
                    cropped == null ? image : cropped.image);
                scaleMs = scaled.executeMs;
                if (cropped != null) {
                    Object intermediate = cropped.image;
                    cropped = null;
                    camera.releaseImage(intermediate);
                }
            }
            Output result = scaled == null ? cropped : scaled;
            camera.event("prescale_done", "src=" + source + " dst=" + target + " crop_ms=" + cropMs
                + " scale_ms=" + scaleMs + " total_ms=" + (camera.now() - start) + " " + result.info);
            completed = true;
            return result.image;
        } catch (Exception | LinkageError | OutOfMemoryError error) {
            Throwable cause = error instanceof InvocationTargetException && error.getCause() != null
                ? error.getCause() : error;
            camera.event("prescale_fallback", "reason=" + stage + ":" + cause + " src=" + source + " dst=" + target);
            return image;
        } finally {
            if (cropped != null && !completed) camera.releaseImage(cropped.image);
            if (scaled != null && !completed) camera.releaseImage(scaled.image);
        }
    }

    private static Output execute(Camera camera, Step step, Object developed, Object source) throws Exception {
        Filter filter = camera.open(step);
        Object output = null;
        boolean accepted = false;
        try {
            String info;
            long elapsed;
            try {
                if (!filter.isSupported()) throw new IOException("unsupported");
                filter.configure(step);
                filter.setSource(source);
                long start = camera.now();
                if (!filter.execute()) throw new IOException("execute returned false");
                elapsed = camera.now() - start;
                Object candidate = filter.getOutput();
                if (candidate == null) throw new IOException("no output");
                if (candidate == source || candidate == developed) throw new IOException("output is a source image");
                output = candidate;
                info = camera.validate(output, developed, source, step.size);
            } finally {
                try { filter.clearSources(); }
                finally { filter.release(); }
            }
            Output result = new Output(output, info, elapsed);
            accepted = true;
            return result;
        } finally {
            if (!accepted && output != null) camera.releaseImage(output);
        }
    }
}

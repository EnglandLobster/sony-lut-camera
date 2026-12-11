package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;

/** Optional camera-side transform of the valid UYVY area, before grading. */
final class CapturePrescale {
    interface Filter {
        boolean isSupported() throws Exception;
        void setSource(Object image) throws Exception;
        void configure(CaptureGeometry size) throws Exception;
        boolean execute() throws Exception;
        Object getOutput() throws Exception;
        void clearSources() throws Exception;
        void release() throws Exception;
    }

    interface Camera {
        Filter open() throws Exception;
        String validate(Object output, Object source, CaptureGeometry expected) throws Exception;
        void releaseImage(Object image);
        long now();
        void event(String name, String detail);
    }

    static CaptureGeometry scaleSize(CaptureGeometry source, CaptureGeometry target,
                                             CaptureGeometry sameAspectTier) {
        if (target == null || !target.fits(source)) return null;
        String aspect = PhotoFormat.aspectOf(source);
        if (aspect == null) return null;
        if (aspect.equals(PhotoFormat.aspectOf(target))) return target;
        // Keep the Sony input in its native aspect and match the JPEG tier.
        // Require a same-tier table entry and a crop along a single axis.
        if (sameAspectTier != null && sameAspectTier.fits(source) && target.fits(sameAspectTier)
                && aspect.equals(PhotoFormat.aspectOf(sameAspectTier))
                && (target.width == sameAspectTier.width || target.height == sameAspectTier.height))
            return sameAspectTier;
        return null;
    }

    /** The logical table must describe an actual one-axis crop at this tier. */
    static boolean gradeCrop(CaptureGeometry input, CaptureGeometry jpeg,
                             CaptureGeometry sameAspectTier, boolean savesRaw) {
        return !savesRaw && input.same(sameAspectTier) && jpeg != null && !jpeg.same(input)
            && jpeg.fits(input) && (jpeg.width == input.width || jpeg.height == input.height);
    }

    /** Returns the source on every failure, or an independently owned scale output. */
    static Object apply(Camera camera, Object image, CaptureGeometry source, CaptureGeometry target,
                        CaptureGeometry sameAspectTier, boolean savesRaw) {
        CaptureGeometry scale = scaleSize(source, target, sameAspectTier);
        if (savesRaw || scale == null || scale.same(source)) {
            String reason = savesRaw ? "raw_store" : scale == null ? "no_same_aspect_scale" : "already_scale_size";
            camera.event("prescale_skipped", "reason=" + reason + " src=" + source + " dst=" + target);
            return image;
        }

        Object output = null;
        long start = camera.now();
        try {
            Filter filter = camera.open();
            String info;
            long executeMs;
            try {
                if (!filter.isSupported()) throw new IOException("unsupported");
                filter.configure(scale);
                filter.setSource(image);
                long executeAt = camera.now();
                boolean success = filter.execute();
                executeMs = camera.now() - executeAt;
                if (!success) throw new IOException("execute returned false after " + executeMs + "ms");
                Object candidate = filter.getOutput();
                if (candidate == null || candidate == image) throw new IOException("no independent output");
                output = candidate;
                info = camera.validate(output, image, scale);
            } finally {
                try { filter.clearSources(); }
                finally { filter.release(); }
            }
            camera.event("prescale_done", "src=" + source + " dst=" + scale + " jpeg=" + target
                + " scale_ms=" + executeMs + " total_ms=" + (camera.now() - start) + " " + info);
            return output;
        } catch (Exception | LinkageError | OutOfMemoryError error) {
            if (output != null) camera.releaseImage(output);
            Throwable cause = error instanceof InvocationTargetException && error.getCause() != null
                ? error.getCause() : error;
            camera.event("prescale_fallback", "reason=scale:" + cause + " src=" + source + " dst=" + scale
                + " total_ms=" + (camera.now() - start));
            return image;
        }
    }

}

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
        String validate(Object output, Object input, CaptureGeometry expected) throws Exception;
        boolean releaseImage(Object image);
        long now();
        void event(String name, String detail);
    }

    static final class Result {
        final Object image;
        final CaptureGeometry size;
        /** True when apply released the developed source: the result is the
         * only Sony image slot this shot still holds. */
        final boolean sourceConsumed;
        /** Descriptor token validated for a stage output; null for the
         * unchanged developed image (validated after develop instead). */
        final String descriptor;

        Result(Object image, CaptureGeometry size, boolean sourceConsumed, String descriptor) {
            this.image = image;
            this.size = size;
            this.sourceConsumed = sourceConsumed;
            this.descriptor = descriptor;
        }
    }

    /** The "desc=" token of a validation or descriptor summary, else null. */
    static String descriptor(String info) {
        if (info == null) return null;
        int at = info.indexOf("desc=");
        if (at < 0) return null;
        int end = info.indexOf(' ', at);
        String token = info.substring(at + 5, end < 0 ? info.length() : end);
        return token.length() == 0 ? null : token;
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

    /**
     * Scale (and crop) the developed image, holding at most one extra Sony
     * slot at a time. A successful stage releases its input before the next
     * stage or any store, so "+原片" saves the original from the same scaled
     * buffer before grading it in place (RX1R II beta.6: keeping the developed
     * original next to the scaled image left no slot for storeImage, which
     * never returned). Sony encodes the buffer it is given (A7R II
     * m-3x2.TXT), so skipping the prescale would save full-size files.
     *
     * A body whose platform may not store a filter output (before PF 2.10)
     * never opens a Sony filter here: the developed image is returned as is
     * (prescale_disabled). Its format menu offers the native aspect at L only.
     *
     * Ownership: the returned image is owned by the caller. When it differs
     * from the input, the input was released here; when release fails the
     * input is kept and the stage output is released instead, so the caller
     * never holds two slots and never sees a released image. Each Result is
     * built before the release it follows, and the shot's live image changes
     * by plain assignment right after a confirmed release, so no allocation
     * failure can leave a consumed image as the fallback.
     */
    static Result apply(Camera camera, Object image, CaptureGeometry source, CaptureGeometry target,
                        CaptureGeometry nativeTier, boolean savesRaw, FilterStorePolicy filterStore) {
        Result fallback = new Result(image, source, false, null);
        if (filterStore == null || !filterStore.allowed) {
            camera.event("prescale_disabled", "reason=" + (filterStore == null ? "platform_pf_unknown" : filterStore.reason())
                + " platform=" + (filterStore == null ? null : filterStore.platform)
                + " needed=" + (target != null && !target.same(source)) + " src=" + source + " dst=" + target);
            return fallback;
        }
        CaptureGeometry scaleSize = scaleSize(source, target, nativeTier);
        if (savesRaw || scaleSize == null || target.same(source)) {
            String reason = savesRaw ? "raw_store" : scaleSize == null ? "no_same_aspect_scale" : "already_target";
            camera.event("prescale_skipped", "reason=" + reason + " src=" + source + " dst=" + target);
            return fallback;
        }

        Step scale = scaleSize.same(source) ? null : new Step(false, source, scaleSize);
        Step crop = target.same(scaleSize) ? null : new Step(true, scaleSize, target);

        Object accepted = null;
        long start = camera.now();
        String stage = "scale";
        try {
            if (scale != null) {
                execute(camera, scale, image);
                Result scaled = new Result(scale.output, scaleSize, true, descriptor(scale.info));
                // Sony needs a free slot even to attempt the crop, and the
                // store needs one too. Only a successful release hands the
                // shot over to the validated scale output.
                stage = "release_source";
                if (!camera.releaseImage(image)) throw new IOException("developed release failed");
                fallback = scaled;
                image = null;
            }
            if (crop != null) {
                stage = "crop";
                execute(camera, crop, fallback.image);
                Result cropped = new Result(crop.output, target, true, descriptor(crop.info));
                if (scale != null) {
                    stage = "release_scaled";
                    if (!camera.releaseImage(scale.output)) throw new IOException("scaled release failed");
                    scale.output = null;
                } else {
                    stage = "release_source";
                    if (!camera.releaseImage(fallback.image)) throw new IOException("developed release failed");
                }
                fallback = cropped;
            }
            Step last = crop == null ? scale : crop;
            accepted = fallback.image;
            stage = "report";
            camera.event("prescale_done", "src=" + source + " dst=" + target + " jpeg=" + target
                + timings(camera, start, scale, crop) + " " + last.info + " single_slot=true");
            return fallback;
        } catch (Exception | LinkageError | OutOfMemoryError error) {
            accepted = fallback.image;
            try {
                Throwable cause = error instanceof InvocationTargetException && error.getCause() != null
                    ? error.getCause() : error;
                camera.event("prescale_fallback", "reason=" + stage + ":" + cause + " src=" + source
                    + " dst=" + fallback.size + " jpeg=" + target + timings(camera, start, scale, crop)
                    + " source_consumed=" + fallback.sourceConsumed);
            } catch (Throwable ignored) {
                // The ownership result matters more than its log line.
            }
            return fallback;
        } finally {
            // Every stage output not handed to the caller is released exactly once.
            if (crop != null && crop.output != null && crop.output != accepted) camera.releaseImage(crop.output);
            if (scale != null && scale.output != null && scale.output != accepted) camera.releaseImage(scale.output);
        }
    }

    private static String timings(Camera camera, long start, Step scale, Step crop) {
        return " scale_ms=" + (scale == null ? 0 : scale.executeMs) + " crop_ms=" + (crop == null ? 0 : crop.executeMs)
            + " total_ms=" + (camera.now() - start);
    }

    private static void execute(Camera camera, Step step, Object input) throws Exception {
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
            if (candidate == null || candidate == input)
                throw new IOException("no independent output");
            step.output = candidate;
            step.info = camera.validate(candidate, input, step.size);
        } finally {
            try { filter.clearSources(); }
            finally { filter.release(); }
        }
    }
}

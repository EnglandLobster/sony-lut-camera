package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.Map;

/** Immutable per-session snapshot of camera format, quality readback inputs and
 * Lightroom base look. Cached once after RAW sequence registration so shutter
 * delivery ({@code receiveRaw}) does not issue a synchronous camera IPC on the
 * hot capture path; falls back to a live read when invalidated or unavailable. */
final class CaptureShotParameters {
    private static final String[] DEVELOP_KEYS = {
        "scene-mode", "iso-sensitivity", "shutter-speed-nume", "shutter-speed-deno",
        "color-mode", "contrast", "saturation", "sharpness", "picture-effect",
        "dro-mode", "dro-level", "long-exposure-nr", "lens-correction-shading-whole"
    };

    final boolean valid;
    final String shotBase;
    final CaptureGeometry target;
    final CaptureGeometry nativeTier;
    final String developSettings;
    final String outOfBounds;

    private CaptureShotParameters(boolean valid, String shotBase, CaptureGeometry target,
                                  CaptureGeometry nativeTier, String developSettings, String outOfBounds) {
        this.valid = valid;
        this.shotBase = shotBase;
        this.target = target;
        this.nativeTier = nativeTier;
        this.developSettings = developSettings;
        this.outOfBounds = outOfBounds;
    }

    static CaptureShotParameters from(Map<String,String> parameters, CaptureGeometry sensorMaximum) throws IOException {
        if (parameters == null) throw new IOException("camera parameters unavailable");
        String base = LightroomLook.baseProfile(parameters.get(CaptureBaseLook.COLOR),
            parameters.get(CaptureBaseLook.EFFECT));
        CaptureGeometry target = CaptureGeometry.parse(parameters.get(PhotoFormat.PICTURE));
        String sizes = parameters.get("picture-size-values");
        if (!target.withinSensor(sensorMaximum, sizes)) {
            return new CaptureShotParameters(false, base, null, null, "", target.toString());
        }
        CaptureGeometry logical = PhotoFormat.readbackDimensions(parameters);
        CaptureGeometry validLogical = logical != null && logical.withinSensor(sensorMaximum, sizes) ? logical : null;
        CaptureGeometry nativeTier = target.same(validLogical)
            ? PhotoFormat.sameAspectTier(parameters, sensorMaximum) : null;
        return new CaptureShotParameters(true, base, target, nativeTier, developSettings(parameters), null);
    }

    static String developSettings(Map<String,String> parameters) {
        StringBuilder detail = new StringBuilder();
        for (String key : DEVELOP_KEYS) {
            String value = parameters.get(key);
            if (value != null) detail.append(key).append('=').append(value).append(' ');
        }
        return detail.toString().trim();
    }
}

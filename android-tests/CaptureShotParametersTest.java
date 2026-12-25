package io.github.englandlobster.lutcamera;

import java.util.LinkedHashMap;
import java.util.Map;

public final class CaptureShotParametersTest {
    private static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }

    private static Map<String,String> sample(String pictureSize, String aspect, String size, String color, String effect) {
        Map<String,String> p = new LinkedHashMap<String,String>();
        p.put("picture-size", pictureSize);
        p.put("picture-size-values", "6000x4000,4240x2832,3008x2000,6000x3376,4240x2400,3008x1688");
        p.put("image-aspect", aspect);
        p.put("image-size", size);
        p.put("image-pixel-size-l-3-2", "6000x4000");
        p.put("image-pixel-size-m-3-2", "4240x2832");
        p.put("image-pixel-size-l-16-9", "6000x3376");
        p.put("image-pixel-size-m-16-9", "4240x2400");
        p.put("color-mode", color);
        p.put("picture-effect", effect);
        p.put("scene-mode", "aperture-priority");
        p.put("dro-mode", "auto");
        return p;
    }

    public static void main(String[] args) throws Exception {
        CaptureGeometry sensor = new CaptureGeometry(6000, 4000);

        CaptureShotParameters standard = CaptureShotParameters.from(
            sample("6000x4000", "3:2", "large", "standard", "off"), sensor);
        check(standard.valid, "3:2 L valid");
        check("Camera Standard".equals(standard.shotBase), "standard base profile");
        check(standard.target.same(new CaptureGeometry(6000, 4000)), "target 6000x4000");
        check(standard.nativeTier.same(new CaptureGeometry(6000, 4000)), "native tier 3:2 L");
        check(standard.developSettings.contains("color-mode=standard")
            && standard.developSettings.contains("dro-mode=auto"), "develop settings preserved");

        CaptureShotParameters crop16x9M = CaptureShotParameters.from(
            sample("4240x2400", "16:9", "midium", "vivid", "off"), sensor);
        check(crop16x9M.valid, "16:9 M valid");
        check("Camera Vivid".equals(crop16x9M.shotBase), "vivid base profile");
        check(crop16x9M.target.same(new CaptureGeometry(4240, 2400)), "target 16:9 M");
        check(crop16x9M.nativeTier.same(new CaptureGeometry(4240, 2832)), "same-aspect native tier 3:2 M");

        CaptureShotParameters effectOn = CaptureShotParameters.from(
            sample("6000x4000", "3:2", "large", "standard", "toy-camera"), sensor);
        check(effectOn.valid && effectOn.shotBase == null, "picture effect clears Adobe base profile");

        CaptureShotParameters outOfBounds = CaptureShotParameters.from(
            sample("7952x5304", "3:2", "large", "standard", "off"), sensor);
        check(!outOfBounds.valid && "7952x5304".equals(outOfBounds.outOfBounds)
            && outOfBounds.target == null && outOfBounds.nativeTier == null, "out-of-bounds rejected cleanly");

        String capture = new String(java.nio.file.Files.readAllBytes(
            java.nio.file.Paths.get("android/capture/PreJpegProbeActivity.java")), "UTF-8");
        String changed = capture.substring(capture.indexOf("ViewfinderControls.Host(){"));
        changed = changed.substring(0, changed.indexOf("public void hint("));
        check(changed.contains("cachedShotParameters=null;"), "a control change drops the snapshot");
        check(capture.contains("event(\"develop_settings\",\"source=cached \"+cached.developSettings"),
            "every shot records its settings");

        System.out.println("PASS_CAPTURE_SHOT_PARAMETERS");
    }
}

package io.github.englandlobster.lutcamera;

import java.util.HashMap;
import java.util.Map;

public final class CaptureSettingsNoticeTest {
    static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {I18n.force("zh");
        Map<String,String> before = new HashMap<String,String>(), after = new HashMap<String,String>();
        before.put("storage-fmt", "rawjpeg");
        before.put("drive-mode", "burst");
        before.put("jpeg-quality", "25");
        after.put("storage-fmt", "jpeg");
        after.put("drive-mode", "single");
        after.put("jpeg-quality", "50");
        CaptureJpegQuality applied = new CaptureJpegQuality(after, "25", "applied", true);
        String message = CaptureSettingsNotice.between(before, after, applied);
        check(message.contains("RAW+JPEG → JPEG") && message.contains("连拍 → 单张") && message.contains("画质 → 精细"), message);
        CaptureJpegQuality inherited = new CaptureJpegQuality(after, "50", "preserved", false);
        check(!CaptureSettingsNotice.between(before, after, inherited).contains("画质"), "no claim of changing inherited JPEG tier");
        check(CaptureSettingsNotice.between(after, after, inherited).isEmpty(), "unchanged settings must not prompt");
        after.put("storage-fmt", "rawjpeg");
        check(!CaptureSettingsNotice.between(before, after, null).contains("RAW"), "failed switch must not claim success");
        after.remove("jpeg-quality");
        check(!CaptureSettingsNotice.between(before, after, applied).contains("画质"), "unverified readback must not claim success");
        System.out.println("PASS capture notice: changed, verified JPEG tier and format only");
    }
}

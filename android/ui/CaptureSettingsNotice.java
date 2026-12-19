package io.github.englandlobster.lutcamera;

import java.util.Map;

/** Explain only settings actually changed and read back for this session. */
final class CaptureSettingsNotice {
    static String between(Map<String,String> before,Map<String,String> after,CaptureJpegQuality quality){
        StringBuilder changes=new StringBuilder();
        if(changed(before,after,"storage-fmt")&&"jpeg".equals(after.get("storage-fmt")))
            add(changes,("rawjpeg".equals(before.get("storage-fmt"))?"RAW+JPEG":"RAW")+" → JPEG");
        if(changed(before,after,"drive-mode")&&"single".equals(after.get("drive-mode")))
            add(changes,I18n.f("%s → 单张","burst".equals(before.get("drive-mode"))?I18n.t("连拍"):I18n.t("包围曝光")));
        if(changed(before,after,"picture-size"))add(changes,I18n.f("尺寸 → %s",after.get("picture-size")));
        if(changed(before,after,"scene-mode")&&"program-auto".equals(after.get("scene-mode")))add(changes,I18n.t("曝光 → P 自动"));
        if(quality!=null&&quality.owned&&"applied".equals(quality.status)
                &&quality.actual.equals(after.get(CaptureJpegQuality.KEY)))
            add(changes,I18n.f("画质 → %s",CaptureJpegQuality.label(quality.actual)));
        return changes.length()==0?"":I18n.f("已自动调整：%s",changes);
    }
    private static boolean changed(Map<String,String> before,Map<String,String> after,String key){
        return before.get(key)!=null&&after.get(key)!=null&&!before.get(key).equals(after.get(key));
    }
    private static void add(StringBuilder text,String value){if(text.length()>0)text.append(" · ");text.append(value);}
}

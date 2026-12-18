package io.github.englandlobster.lutcamera;

/** Language lookup and the text relations the UI logic relies on. */
public final class I18nTest {
    private static void check(boolean yes, String message) {
        if (!yes) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        I18n.force("zh");
        check(I18n.t("返回 LUT 库").equals("返回 LUT 库"), "zh returns the source string");
        check(I18n.t("unknown text").equals("unknown text"), "zh returns unknown strings");

        I18n.force("es-ES");
        check(I18n.language().equals("es"), "es-ES maps to Spanish");
        check(I18n.t("返回 LUT 库").equals("Volver a Biblioteca LUT"), "Spanish translation");
        I18n.force("en-GB");
        check(I18n.language().equals("en"), "en-GB maps to English");
        check(I18n.t("返回 LUT 库").equals("Back to LUT library"), "English translation");
        I18n.force("fr");
        check(I18n.language().equals("en"), "unsupported languages fall back to English");
        check(I18n.t("返回 LUT 库").equals("Back to LUT library"), "fallback uses the English table");
        check(I18n.t("no such source string").equals("no such source string"), "unknown strings pass through");
        I18n.force("zh-CN");
        check(I18n.language().equals("zh"), "zh-CN maps to Chinese");
        check(I18n.t("返回 LUT 库").equals("返回 LUT 库"), "zh-CN returns the source string");

        for (String language : new String[]{"en", "es"}) {
            I18n.force(language);
            check(I18n.t("失败 · ").startsWith(I18n.t("失败")), language + ": failed prefix");
            check(I18n.t("接口等待超过 25 秒\n请保留当前页面，读取日志。").startsWith(I18n.t("接口等待")), language + ": wait prefix");
            check(I18n.t("当前内存布局尚未适配：diagnostic ").contains(I18n.t("内存布局尚未适配")), language + ": layout fragment");
            for (String source : new String[]{"返回 LUT 库", "LUT 库", "选择你的色彩", "导出诊断日志"}) {
                String text = I18n.t(source);
                check(!text.equals(source), language + ": untranslated " + source);
                for (int i = 0; i < text.length(); i++) {
                    char c = text.charAt(i);
                    check(c < 0x3400 || c > 0x9fff, language + ": CJK left in " + text);
                }
            }
        }
    }
}

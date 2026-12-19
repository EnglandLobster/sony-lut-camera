package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Sony's JPEG quality codes describe discrete tiers, not JPEG percentages. */
final class CaptureJpegQuality {
    static final String KEY = "jpeg-quality";
    static final String VALUES = "jpeg-quality-values";
    static final String EXTRA_FINE = "95";
    private static final String FINE = "50";
    private static final String STANDARD = "25";

    final String advertised;
    final String highest;
    final String original;
    final String actual;
    final String source;
    final String status;
    final boolean owned;
    private final List<String> tiers = new ArrayList<String>();

    CaptureJpegQuality(Map<String,String> current, String original, String status, boolean owned) {
        this.original = original;
        this.status = status;
        this.owned = owned;
        actual = current.get(KEY);
        advertised = current.get(VALUES);
        if (advertised != null) {
            for (String item : advertised.split(",")) {
                String token = item.trim();
                if (known(token) && !tiers.contains(token)) tiers.add(token);
            }
        }
        highest = tiers.contains(EXTRA_FINE) ? EXTRA_FINE
            : tiers.contains(FINE) ? FINE : tiers.contains(STANDARD) ? STANDARD : null;
        source = highest != null ? "advertised" : advertised == null ? "missing" : "no_known_tiers";
    }

    /** A tier is writable only when this same list also permits restoring the current value. */
    boolean canPromote() {
        return highest != null && tiers.contains(actual) && !highest.equals(actual);
    }

    boolean canRestore(String value) {
        return tiers.contains(value);
    }

    String requested(String preference) {
        return canRestore(preference) ? preference : highest;
    }

    boolean verifiedHighest() {
        return highest != null && highest.equals(actual);
    }

    String display() {
        return "JPEG " + label(actual) + (verifiedHighest() ? I18n.t(" · 本机最高画质") : "");
    }

    String detail() {
        return "source=" + source + " values=" + advertised + " original=" + original
            + " actual=" + actual + " highest=" + highest + " status=" + status + " owned=" + owned;
    }

    private static boolean known(String value) {
        return EXTRA_FINE.equals(value) || FINE.equals(value) || STANDARD.equals(value);
    }

    static String label(String value) {
        if (EXTRA_FINE.equals(value)) return I18n.t("超精细");
        if (FINE.equals(value)) return I18n.t("精细");
        if (STANDARD.equals(value)) return I18n.t("标准");
        return I18n.t("跟随相机");
    }
}

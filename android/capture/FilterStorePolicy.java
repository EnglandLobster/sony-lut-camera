package io.github.englandlobster.lutcamera;

/**
 * Whether this body may hand a Sony image-filter output (ScaleImageFilter
 * for M/S, CropImageFilter for a cross-aspect format) to storeImage.
 *
 * The rule follows Sony's platform version (ScalarProperties
 * PROP_VERSION_PLATFORM, firmware backup id 0x01660024), never a model
 * name. Bodies before 2.10 are the first PMCA BIONZ X generation: A7/A7R
 * and A5000 2.3, A6000/HX60/HX400 2.4, A7S/RX100 III 2.6, A5100 2.7.
 * momo's A6000 3.21 (PF 2.4) rebooted the whole camera while Sony was
 * writing a scaled store, about one shot in five, with no camera call in
 * that window (beta.8 REPORT-3); no pre-2.10 body has positive evidence
 * of storing a Scale output. From 2.10 (A7 II) on, M/S has worked (A7R II
 * 2.14, RX1R II 2.14, A6300 2.15).
 *
 * Versions are compared as numbers: "2.4" is older than "2.10". A missing
 * or unreadable version is treated as old: native size and aspect only.
 */
final class FilterStorePolicy {
    static final int MIN_MAJOR = 2, MIN_MINOR = 10;
    static final String MINIMUM = MIN_MAJOR + "." + MIN_MINOR;
    /** Shown on the photo format page where the body cannot shrink or crop. */
    static final String NOTICE = I18n.t("当前机身固件仅支持原生画幅与尺寸，已停用缩小/裁切以保证稳定");

    /** The raw PROP_VERSION_PLATFORM text, or null when unavailable. */
    final String platform;
    /** True only for a parsed platform version at or above 2.10. */
    final boolean allowed;

    private FilterStorePolicy(String platform, boolean allowed) {
        this.platform = platform;
        this.allowed = allowed;
    }

    static FilterStorePolicy forPlatform(String platform) {
        int[] version = parse(platform);
        return new FilterStorePolicy(platform, version != null && atLeast(version, MIN_MAJOR, MIN_MINOR));
    }

    /** The running body's policy; a body without Sony properties gets the safe one. */
    static FilterStorePolicy current() {
        String platform = null;
        try {
            Class<?> props = Class.forName("com.sony.scalar.sysutil.ScalarProperties");
            Object key = props.getField("PROP_VERSION_PLATFORM").get(null);
            Object value = props.getMethod("getString", String.class).invoke(null, key);
            platform = value == null ? null : value.toString();
        } catch (Throwable unavailable) {
            platform = null;
        }
        return forPlatform(platform);
    }

    /** {major, minor} for exactly "major.minor" in decimal digits, else null. */
    static int[] parse(String platform) {
        if (platform == null) return null;
        String text = platform.trim();
        int dot = text.indexOf('.');
        if (dot <= 0 || dot != text.lastIndexOf('.') || dot == text.length() - 1) return null;
        int major = number(text.substring(0, dot)), minor = number(text.substring(dot + 1));
        return major < 0 || minor < 0 ? null : new int[]{major, minor};
    }

    private static int number(String digits) {
        if (digits.length() == 0 || digits.length() > 4) return -1;
        int value = 0;
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') return -1;
            value = value * 10 + (c - '0');
        }
        return value;
    }

    static boolean atLeast(int[] version, int major, int minor) {
        return version[0] > major || (version[0] == major && version[1] >= minor);
    }

    /** Log reason: platform_pf (older than 2.10), platform_pf_unknown, or allowed. */
    String reason() {
        if (allowed) return "allowed";
        return parse(platform) == null ? "platform_pf_unknown" : "platform_pf";
    }

    String describe() {
        return "platform=" + platform + " filter_output_store=" + allowed + " reason=" + reason() + " min=" + MINIMUM;
    }

    /** storeToCamera's last check: a filter output never reaches storeImage here. */
    void checkStore(boolean filterOutput) {
        if (filterOutput && !allowed)
            throw new IllegalStateException("filter output store refused: " + describe());
    }
}

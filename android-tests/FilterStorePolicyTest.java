package io.github.englandlobster.lutcamera;

/** PROP_VERSION_PLATFORM is compared as major.minor numbers, never as text. */
public final class FilterStorePolicyTest {
    private static void check(boolean yes, String message) {
        if (!yes) throw new AssertionError(message);
    }

    private static void allowed(String platform, boolean expected) {
        FilterStorePolicy policy = FilterStorePolicy.forPlatform(platform);
        check(policy.allowed == expected, "platform " + platform + " allowed=" + expected);
        check(policy.describe().contains("filter_output_store=" + expected) && policy.describe().contains("min=2.10"), policy.describe());
        boolean refused = false;
        try { policy.checkStore(true); } catch (IllegalStateException error) { refused = true; }
        check(refused == !expected, platform + ": storeToCamera assertion");
        policy.checkStore(false);
    }

    public static void main(String[] args) throws Exception {I18n.force("zh");
        // String order would put "2.4" after "2.10".
        check("2.4".compareTo("2.10") > 0, "the trap this rule avoids");
        for (String old : new String[]{"2.3", "2.4", "2.6", "2.7", "2.9", "1.1", "1.10", "0.99", "2.09"}) allowed(old, false);
        for (String modern : new String[]{"2.10", "2.14", "2.15", "2.16", "2.17", "2.100", "3.0", "3.1", "10.0", " 2.10 ", "02.10", "2.010"})
            allowed(modern, true);
        for (String invalid : new String[]{null, "", " ", "2", "2.", ".10", "2.10.1", "2.x", "x.10", "-2.10", "2.-1", "+2.10",
                "2,10", "2.1 0", "\uff12.10", "2.10a", "99999.1", "unavailable", "null"}) {
            allowed(invalid, false);
            check(FilterStorePolicy.parse(invalid) == null, "unparsed " + invalid);
            check(FilterStorePolicy.forPlatform(invalid).reason().equals("platform_pf_unknown"), "unknown reason " + invalid);
        }
        int[] v = FilterStorePolicy.parse("2.14");
        check(v[0] == 2 && v[1] == 14, "parsed 2.14");
        check(FilterStorePolicy.forPlatform("2.4").reason().equals("platform_pf"), "old platform reason");
        check(FilterStorePolicy.forPlatform("2.15").reason().equals("allowed"), "allowed reason");
        check(FilterStorePolicy.NOTICE.contains("原生画幅与尺寸") && FilterStorePolicy.NOTICE.contains("缩小/裁切"), "notice text");

        // current(): the host fixture stands in for Sony's ScalarProperties;
        // without it (stock Android, API10 emulator) the safe policy applies.
        Class<?> props;
        try { props = Class.forName("com.sony.scalar.sysutil.ScalarProperties"); } catch (ClassNotFoundException absent) { props = null; }
        if (props == null || !hasPlatformField(props)) {
            FilterStorePolicy current = FilterStorePolicy.current();
            check(!current.allowed && current.platform == null && current.reason().equals("platform_pf_unknown"), "no Sony properties: not allowed");
        } else {
            for (String[] row : new String[][]{{"2.4", "false"}, {"2.15", "true"}, {"2.10", "true"}, {"2.7", "false"}, {null, "false"}}) {
                props.getField("platform").set(null, row[0]);
                FilterStorePolicy current = FilterStorePolicy.current();
                check(current.allowed == Boolean.parseBoolean(row[1]) && (row[0] == null ? current.platform == null : row[0].equals(current.platform)),
                    "current() reads PROP_VERSION_PLATFORM " + row[0]);
            }
            props.getField("platformFails").set(null, true);
            check(!FilterStorePolicy.current().allowed, "unreadable property: not allowed");
            props.getField("platformFails").set(null, false);
            props.getField("platform").set(null, null);
        }
        System.out.println("PASS filter store policy: numeric PF major.minor, 2.10 threshold, unknown/invalid refused, store assertion");
    }

    private static boolean hasPlatformField(Class<?> props) {
        try { props.getField("platform"); return true; } catch (NoSuchFieldException absent) { return false; }
    }
}

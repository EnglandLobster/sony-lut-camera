package com.sony.scalar.sysutil;

/** Host fixture for the Sony reflection boundary. */
public final class ScalarProperties {
    public static final String PROP_VERSION_PLATFORM = "version.platform";
    public static int[] positions;
    public static boolean fail;
    /** Value returned for PROP_VERSION_PLATFORM (FilterStorePolicyTest). */
    public static String platform;
    public static boolean platformFails;

    /** Integer properties of the body under test; a missing one throws, as on platform 1.x. */
    public static final java.util.Map<String,Integer> ints=new java.util.HashMap<String,Integer>();
    public static int getInt(String name){
        Integer value=ints.get(name);
        if(value==null)throw new UnsupportedOperationException(name);
        return value.intValue();
    }

    public static int[] getIntArray(String name){
        if(!"input.mode.sw.mode.list".equals(name))throw new AssertionError(name);
        if(fail)throw new UnsupportedOperationException("mode list unavailable");
        return positions;
    }

    public static String getString(String name){
        if(!PROP_VERSION_PLATFORM.equals(name))throw new AssertionError(name);
        if(platformFails)throw new UnsupportedOperationException("platform unavailable");
        return platform;
    }
}

package com.sony.scalar.sysutil;

/** Host fixture for the Sony reflection boundary. */
public final class ScalarProperties {
    public static int[] positions;
    public static boolean fail;

    public static int[] getIntArray(String name){
        if(!"input.mode.sw.mode.list".equals(name))throw new AssertionError(name);
        if(fail)throw new UnsupportedOperationException("mode list unavailable");
        return positions;
    }
}

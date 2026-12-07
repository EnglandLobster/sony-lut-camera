package com.sony.scalar.sysutil;

/** Host fixture with the public fields and method signatures used by firmware. */
public final class ScalarInput {
    public static KeyStatus mode,ev;

    public static final class KeyStatus {
        public final int valid,status;
        public KeyStatus(int valid,int status){this.valid=valid;this.status=status;}
    }
    public static KeyStatus getKeyStatus(int scan){
        if(scan==572)return mode;
        if(scan==620)return ev;
        return null;
    }
    public static int getKeyLogicCode(int scan,int page,int category){
        throw new AssertionError("diagnostics must only look up the method");
    }
}

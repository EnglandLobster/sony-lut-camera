package io.github.englandlobster.lutcamera;

import java.util.Arrays;
import java.util.Map;

public final class NativeSettingsTest {
    public static void main(String[] args){
        // An old or mixed record can include unknown keys and an unencodable
        // matrix payload. Capture settings still adopt only the keys they own.
        NativeSettings.Pending old=NativeSettings.Pending.decode(
            "rgb-matrix-mode=false;rgb-matrix=1,0,0,0,1,0,0,0,1;gamma=baseline;exposure-compensation=0;",
            "rgb-matrix-mode=true;rgb-matrix=1,2,3;gamma=legacy;exposure-compensation=2;");
        Map<String,String> camera=NativeSettings.decode("exposure-compensation=2;rgb-matrix-mode=false;");
        if(old==null||!NativeSettings.adopt(camera,old,"exposure-compensation").equals(Arrays.asList("exposure-compensation=2->0"))
                ||!"0".equals(camera.get("exposure-compensation"))||!"false".equals(camera.get("rgb-matrix-mode"))
                ||camera.containsKey("gamma"))throw new AssertionError("legacy record blocked or escaped scoped recovery: "+camera);
        if(NativeSettings.Pending.decode("rgb-matrix=1,2,3;broken","rgb-matrix=3,2,1;broken")!=null)
            throw new AssertionError("unsupported matrix-only data became a transaction");
        System.out.println("NativeSettingsTest passed: old preview tokens tolerate scoped recovery");
    }
}

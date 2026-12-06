package io.github.englandlobster.lutcamera;

/** Sony's hardware generation is independent of the model and firmware version. */
final class CameraPlatform {
    static boolean nativeJpeg(){
        try{
            Class<?> properties=Class.forName("com.sony.scalar.sysutil.ScalarProperties");
            String version=(String)properties.getMethod("getString",String.class)
                .invoke(null,properties.getField("PROP_VERSION_PLATFORM").get(null));
            return Pf1ShutterProtocol.path(version)==Pf1ShutterProtocol.Path.NATIVE_JPEG;
        }catch(Exception unavailable){return false;}
        catch(LinkageError unavailable){return false;}
    }
}

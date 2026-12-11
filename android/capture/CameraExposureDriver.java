package io.github.englandlobster.lutcamera;
import android.hardware.Camera;
import java.util.LinkedHashMap;
import java.util.Map;

/** Sony CameraEx extends the normal Camera.Parameters map with ISO and metering. */
final class CameraExposureDriver implements ParameterDriver {
    private final Camera camera;
    private boolean restoring;
    private Camera.Parameters observed;
    CameraExposureDriver(Camera camera){this.camera=camera;}
    static Object openWithoutPreview(Class<?> cameraEx) throws Exception {
        Class<?> optionsType=Class.forName("com.sony.scalar.hardware.CameraEx$OpenOptions");
        Object options=optionsType.newInstance();
        optionsType.getMethod("setPreview",boolean.class).invoke(options,false);
        return cameraEx.getMethod("open",int.class,optionsType).invoke(null,0,options);
    }

    static Map<String,String> readFormats() throws Exception {
        Class<?> type=Class.forName("com.sony.scalar.hardware.CameraEx");
        Object owner=openWithoutPreview(type);
        try {
            return snapshot(((Camera)type.getMethod("getNormalCamera").invoke(owner)).getParameters());
        } finally {
            type.getMethod("release").invoke(owner);
        }
    }

    // On close there is one caller. The full Parameters object just read for
    // a verified patch is also its write base, avoiding a second Sony GET.
    void beginRestore(){restoring=true;}
    void invalidateWriteBase(){observed=null;}
    public Map<String,String> read(){
        Camera.Parameters p=camera.getParameters();
        if(restoring)observed=p;
        return snapshot(p);
    }
    static Map<String,String> snapshot(Camera.Parameters parameters){
        Map<String,String> result=new LinkedHashMap<String,String>();
        for(String item:parameters.flatten().split(";")){
            int i=item.indexOf('=');if(i>0)result.put(item.substring(0,i),item.substring(i+1));
        }
        return result;
    }
    public void write(Map<String,String> patch){
        Camera.Parameters p=observed;
        observed=null;
        if(p==null)p=camera.getParameters();
        for(Map.Entry<String,String> e:patch.entrySet())p.set(e.getKey(),e.getValue());
        camera.setParameters(p);
    }
}

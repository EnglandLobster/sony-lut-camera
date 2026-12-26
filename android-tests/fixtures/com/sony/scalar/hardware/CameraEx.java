package com.sony.scalar.hardware;

import android.hardware.Camera;
import android.util.Pair;
import java.util.ArrayList;
import java.util.List;

/** Fixture for the reflection boundary: the signatures all 20 firmware
 * images share. Subclasses take methods' effects away; {@link Bare} has none. */
public class CameraEx {
    public interface PreviewMagnificationListener {
        void onChanged(boolean on,int ratio,int level,Pair<Integer,Integer> position,CameraEx camera);
        void onInfoUpdated(boolean ring,Pair<Integer,Integer> focus,CameraEx camera);
    }
    public interface SettingChangedListener {
        void onChanged(int[] types,Camera.Parameters parameters,CameraEx camera);
    }
    public final List<String> calls=new ArrayList<String>();
    public PreviewMagnificationListener magnification;
    public SettingChangedListener settings;
    public Camera.Parameters supported;
    public boolean refuseListener,failStart,failStop;

    public void setPreviewMagnificationListener(PreviewMagnificationListener value){
        if(refuseListener)throw new RuntimeException("native_setCallback failed");
        magnification=value;
        // Sony keeps listeners in fields; collections would call these.
        if(value!=null&&(value.hashCode()==0&&!value.equals(value)||value.toString()==null))throw new AssertionError("listener identity");
    }
    public void setPreviewMagnification(int level,Pair<Integer,Integer> position){
        calls.add("start "+level+" "+position.first+","+position.second);
        if(failStart)throw new RuntimeException("setPreviewMagnification failed");
    }
    public void stopPreviewMagnification(){
        calls.add("stop");
        if(failStop)throw new RuntimeException("stopPreviewMagnification failed");
    }
    public Camera.Parameters getSupportedParameters(int mode){calls.add("supported "+mode);return supported;}
    public void setSettingChangedListener(SettingChangedListener value){settings=value;}

    /** A body whose CameraEx has none of this. */
    public static final class Bare {}
}

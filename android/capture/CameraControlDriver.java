package io.github.englandlobster.lutcamera;

import android.hardware.Camera;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

/** CameraEx-backed exposure and focus primitives. All calls run on the UI
 * thread that owns the capture session. The pure session classes verify
 * resulting values; this driver chooses Sony's write path. */
final class CameraControlDriver implements ManualExposure.Driver,FocusControls.Driver,WhiteBalanceShift.Driver,WhiteBalanceKelvin.Driver,ExposureOptions.Driver,ExposureOptions.BatchedRestore,CaptureBaseLook.Driver {
    private final Object cameraEx;
    private final Camera camera;
    private final CameraExposureDriver parameters;

    CameraControlDriver(Object cameraEx,Camera camera){
        this.cameraEx=cameraEx;this.camera=camera;parameters=new CameraExposureDriver(camera);
    }
    void beginRestore(){parameters.beginRestore();}
    public Map<String,String> read(){return parameters.read();}
    public void write(Map<String,String> patch){parameters.write(patch);}

    public void stepAperture(int direction)throws Exception{invoke(direction>0?"incrementAperture":"decrementAperture");}
    public void stepShutter(int direction)throws Exception{invoke(direction>0?"incrementShutterSpeed":"decrementShutterSpeed");}

    /** Sony's power-zoom primitives. The speed must not exceed
     * ParametersModifier.getMaxZoomSpeed(); 0 means the body has no power
     * zoom. Direction follows CameraEx.ZOOM_DIRECTION_TELE/WIDE. */
    int maxZoomSpeed(){
        try{return maxZoomSpeed(camera.getParameters());}
        catch(Throwable first){
            try{return maxZoomSpeed((Camera.Parameters)cameraEx.getClass().getMethod("createEmptyParameters").invoke(cameraEx));}
            catch(Throwable e){return 0;}
        }
    }
    private int maxZoomSpeed(Camera.Parameters p)throws Exception{
        if(p==null)return 0;
        Object modifier=cameraEx.getClass().getMethod("createParametersModifier",Camera.Parameters.class).invoke(cameraEx,p);
        Object value=modifier.getClass().getMethod("getMaxZoomSpeed").invoke(modifier);
        return value==null?0:((Integer)value).intValue();
    }
    void startZoom(int direction,int speed)throws Exception{
        try{cameraEx.getClass().getMethod("startZoom",int.class,int.class).invoke(cameraEx,Integer.valueOf(direction),Integer.valueOf(speed));}
        catch(NoSuchMethodException e){throw new UnsupportedOperationException("CameraEx.startZoom unavailable",e);}
        catch(java.lang.reflect.InvocationTargetException e){throw cause(e);}
    }
    void stopZoom()throws Exception{
        try{cameraEx.getClass().getMethod("stopZoom").invoke(cameraEx);}
        catch(NoSuchMethodException e){throw new UnsupportedOperationException("CameraEx.stopZoom unavailable",e);}
        catch(java.lang.reflect.InvocationTargetException e){throw cause(e);}
    }
    private static Exception cause(java.lang.reflect.InvocationTargetException e){
        Throwable cause=e.getCause();
        return cause instanceof Exception?(Exception)cause:e;
    }
    public void pause(int ms)throws InterruptedException{Thread.sleep(ms);}
    public long millis(){return android.os.SystemClock.uptimeMillis();}
    private void invoke(String name)throws Exception{
        parameters.invalidateWriteBase();
        try{cameraEx.getClass().getMethod(name).invoke(cameraEx);}
        catch(NoSuchMethodException e){throw new UnsupportedOperationException("CameraEx."+name+" unavailable",e);}
    }

    public void setIso(final int iso)throws Exception{
        try{
            write(one("iso-sensitivity",Integer.toString(iso)));
            if(Integer.toString(iso).equals(read().get("iso-sensitivity")))return;
        }catch(RuntimeException e){android.util.Log.w("LutControls","iso_parameters_failed iso="+iso+" "+e);}
        // Sony's own ISO controller commits through an empty Parameters
        // object and ParametersModifier; some bodies ignore the bare key.
        modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
            m.getClass().getMethod("setISOSensitivity",int.class).invoke(m,Integer.valueOf(iso));
        }});
    }
    public Map<String,String> readKelvin(){return read();}

    public Map<String,String> setWhiteBalanceKelvin(final int kelvin,final Map<String,String> desired)throws Exception{
        return writeTemperature(kelvin,desired.get(WhiteBalanceShift.LB),desired.get(WhiteBalanceShift.CC));
    }
    private Map<String,String> writeTemperature(final int kelvin,final String ab,final String gm)throws Exception{
        final Map<String,String> keys=one(WhiteBalanceKelvin.KEY,Integer.toString(kelvin));
        if(ab!=null)keys.put(WhiteBalanceShift.LB,ab);
        if(gm!=null)keys.put(WhiteBalanceShift.CC,gm);
        try{
            modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
                // Sony's detail write leaves the already active preset in
                // place. Include both axes in the same transaction.
                m.getClass().getMethod("setColorTemperatureForWhiteBalance",int.class).invoke(m,Integer.valueOf(kelvin));
                if(ab!=null)p.set(WhiteBalanceShift.LB,ab);
                if(gm!=null)p.set(WhiteBalanceShift.CC,gm);
            }});
            Map<String,String> after=readKelvin();
            if(WhiteBalanceKelvin.MODE.equals(after.get(WhiteBalanceShift.WB))
                &&WhiteBalanceKelvin.number(after.get(WhiteBalanceKelvin.KEY))==kelvin
                &&WhiteBalanceKelvin.sameShift(keys,after))return after;
        }catch(Exception e){android.util.Log.w("LutControls","wb_kelvin_modifier "+root(e));}
        keys.put(WhiteBalanceShift.WB,WhiteBalanceKelvin.MODE);
        write(keys);
        return readKelvin();
    }

    /** Full-parameter write first, as for ISO; then Sony's own path, an empty
     * Parameters object with ParametersModifier.setLightBalanceForWhiteBalance
     * and setColorCompensationForWhiteBalance (WhiteBalanceController.setValue
     * writes the preset and both values together this way). The caller
     * verifies by readback. */
    public void setWhiteBalanceShift(final String preset,final int ab,final int gm)throws Exception{
        String lb=Integer.toString(ab),cc=Integer.toString(gm);
        try{
            Map<String,String> patch=new LinkedHashMap<String,String>();
            if(preset!=null)patch.put(WhiteBalanceShift.WB,preset);
            patch.put(WhiteBalanceShift.LB,lb);patch.put(WhiteBalanceShift.CC,cc);
            write(patch);
            Map<String,String> after=read();
            if((preset==null||preset.equals(after.get(WhiteBalanceShift.WB)))&&lb.equals(after.get(WhiteBalanceShift.LB))&&cc.equals(after.get(WhiteBalanceShift.CC)))return;
            android.util.Log.w("LutControls","wb_shift_parameters_unapplied preset="+preset+" ab="+ab+" gm="+gm
                +" actual="+after.get(WhiteBalanceShift.WB)+" "+after.get(WhiteBalanceShift.LB)+"/"+after.get(WhiteBalanceShift.CC));
        }catch(RuntimeException e){android.util.Log.w("LutControls","wb_shift_parameters_failed preset="+preset+" ab="+ab+" gm="+gm+" "+e);}
        modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
            if(preset!=null)p.setWhiteBalance(preset);
            m.getClass().getMethod("setLightBalanceForWhiteBalance",int.class).invoke(m,Integer.valueOf(ab));
            m.getClass().getMethod("setColorCompensationForWhiteBalance",int.class).invoke(m,Integer.valueOf(gm));
        }});
    }
    /** Metering mode, ISO AUTO limits and minimum shutter: the full-parameter
     * write first, as for ISO; then Sony's own path, an empty Parameters
     * object with ParametersModifier.setMeteringMode / setISOAutoMin /
     * setISOAutoMax / setIsoAutoMinShutterSpeedMode /
     * setIsoAutoMinShutterSpeedValue(Pair(nume, deno)) (Sony's
     * MeteringController writes metering this way). Those methods exist only
     * on bodies that advertise the keys (A6300-generation sony.cameraex);
     * ExposureOptions never asks for a part the camera does not advertise.
     * The caller verifies by readback. */
    public void setMeteringMode(final String mode)throws Exception{
        if(writeKeys(one(ExposureOptions.METERING,mode)))return;
        modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
            m.getClass().getMethod("setMeteringMode",String.class).invoke(m,mode);
        }});
    }
    public void setIsoAutoRange(final int min,final int max)throws Exception{
        Map<String,String> patch=new LinkedHashMap<String,String>();
        patch.put(ExposureOptions.ISO_MIN,Integer.toString(min));patch.put(ExposureOptions.ISO_MAX,Integer.toString(max));
        if(writeKeys(patch))return;
        modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
            m.getClass().getMethod("setISOAutoMin",int.class).invoke(m,Integer.valueOf(min));
            m.getClass().getMethod("setISOAutoMax",int.class).invoke(m,Integer.valueOf(max));
        }});
    }
    // Both settings use the same PASM context. The caller checks one readback
    // and falls back to the individual paths for older firmware.
    public void restoreMeteringAndIsoRange(final String mode,final int min,final int max)throws Exception{
        modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
            m.getClass().getMethod("setMeteringMode",String.class).invoke(m,mode);
            m.getClass().getMethod("setISOAutoMin",int.class).invoke(m,Integer.valueOf(min));
            m.getClass().getMethod("setISOAutoMax",int.class).invoke(m,Integer.valueOf(max));
        }});
    }
    public void setIsoAutoMinShutter(final String mode,final int nume,final int deno)throws Exception{
        final boolean speed=nume>0&&deno>0;
        Map<String,String> patch=new LinkedHashMap<String,String>();
        patch.put(ExposureOptions.SHUTTER_MODE,mode);
        if(speed){patch.put(ExposureOptions.SHUTTER_NUME,Integer.toString(nume));patch.put(ExposureOptions.SHUTTER_DENO,Integer.toString(deno));}
        if(writeKeys(patch))return;
        modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
            m.getClass().getMethod("setIsoAutoMinShutterSpeedMode",String.class).invoke(m,mode);
            if(speed)m.getClass().getMethod("setIsoAutoMinShutterSpeedValue",android.util.Pair.class)
                .invoke(m,new android.util.Pair<Integer,Integer>(Integer.valueOf(nume),Integer.valueOf(deno)));
        }});
    }
    /** 拍摄底色: Creative Style, its details and Picture Effect. The
     * full-parameter write first, as for ISO; then Sony's own path, an empty
     * Parameters object with ParametersModifier.setColorMode / setContrast /
     * setSaturation / setSharpness / setPictureEffect (Sony's
     * CreativeStyleController writes the style and its details this way).
     * All 20 firmware images have these methods; CaptureBaseLook only asks
     * for parts the body advertises and verifies by readback. */
    public void setColorMode(final String mode)throws Exception{
        if(writeKeys(one(CaptureBaseLook.COLOR,mode)))return;
        modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
            m.getClass().getMethod("setColorMode",String.class).invoke(m,mode);
        }});
    }
    public void setStyleDetails(final Map<String,Integer> details)throws Exception{
        Map<String,String> patch=new LinkedHashMap<String,String>();
        for(Map.Entry<String,Integer> e:details.entrySet())patch.put(e.getKey(),e.getValue().toString());
        if(writeKeys(patch))return;
        modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
            for(Map.Entry<String,Integer> e:details.entrySet()){
                String name=e.getKey().equals(CaptureBaseLook.CONTRAST)?"setContrast":e.getKey().equals(CaptureBaseLook.SATURATION)?"setSaturation":"setSharpness";
                m.getClass().getMethod(name,int.class).invoke(m,e.getValue());
            }
        }});
    }
    public void setPictureEffect(final String effect)throws Exception{
        if(writeKeys(one(CaptureBaseLook.EFFECT,effect)))return;
        modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
            m.getClass().getMethod("setPictureEffect",String.class).invoke(m,effect);
        }});
    }
    /** Full-parameter write; true when every key reads back as written. */
    private boolean writeKeys(Map<String,String> patch){
        try{
            write(patch);
            Map<String,String> after=read();
            for(Map.Entry<String,String> e:patch.entrySet())
                if(!e.getValue().equals(after.get(e.getKey()))){
                    android.util.Log.w("LutControls","option_parameters_unapplied "+patch+" actual "+e.getKey()+"="+after.get(e.getKey()));
                    return false;
                }
            return true;
        }catch(RuntimeException e){android.util.Log.w("LutControls","option_parameters_failed "+patch+" "+e);return false;}
    }
    /** focus-mode and af-mode in one write, as Sony's FocusModeController
     * does; the caller verifies by readback. */
    public void setFocusMode(final String focusMode,final String afMode)throws Exception{
        Map<String,String> patch=new LinkedHashMap<String,String>();
        patch.put("focus-mode",focusMode);
        if(afMode!=null)patch.put("af-mode",afMode);
        if(writeKeys(patch))return;
        // Two-pass full-parameter fallback: some firmware requires switching
        // focus-mode to "auto" before accepting a new af-mode value.
        if(afMode!=null){
            try{
                write(one("focus-mode",focusMode));
                if(writeKeys(one("af-mode",afMode))&&focusMode.equals(read().get("focus-mode")))return;
            }catch(RuntimeException e){android.util.Log.w("LutControls","focus_mode_twopass_failed "+patch+" "+e);}
        }
        try{
            modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
                p.setFocusMode(focusMode);
                if(afMode!=null)m.getClass().getMethod("setAutoFocusMode",String.class).invoke(m,afMode);
            }});
            Map<String,String> after=read();
            if(focusMode.equals(after.get("focus-mode"))&&(afMode==null||afMode.equals(after.get("af-mode"))))return;
        }catch(Exception e){android.util.Log.w("LutControls","focus_mode_modifier_failed "+patch+" "+root(e));}
        if(afMode!=null){
            modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{p.setFocusMode(focusMode);}});
            modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
                m.getClass().getMethod("setAutoFocusMode",String.class).invoke(m,afMode);
            }});
        }
    }
    /** Tries Sony's write paths in order and keeps the first one whose
     * readback shows the area (and flexible-spot point) applied.
     *
     * The point always travels as the focus-point-x/y keys in Sony's
     * -1000..1000 frame space. ParametersModifier.setFocusPoint is not used:
     * on the A6300 it does not take that space (only the centre agrees), so
     * an off-centre point never applied (2026-11-12). A6300 2026-11-13: the
     * full-parameter write committed every point and the exit restore; the
     * empty-parameter keys were mostly refused, and with setFocusAreaMode in
     * the same write the point jumped to -1000,-1000. */
    public void setFocusArea(final String area,final int x,final int y)throws Exception{
        Map<String,String> before=read();
        final boolean flex=FocusTarget.flexible(area)&&before.get("focus-point-x")!=null&&before.get("focus-point-y")!=null;
        StringBuilder attempts=new StringBuilder();
        // The modifier path moved a flexible spot to -1000,-1000 on the
        // A6300; it is only tried for areas without a point.
        for(int path=0;path<(flex?2:3);path++){
            String name=path==0?"parameters":path==1?"keys":"keys_modifier";
            // Switching to a flexible spot, Sony applies the area and drops
            // the point of the same write (A6300 2026-11-13); a second write
            // from inside flex-spot then takes the point.
            for(int pass=0;pass<2;pass++){
                try{writeFocus(path,area,x,y,flex);}
                catch(Exception e){
                    attempts.append(name).append('=').append(root(e)).append("; ");
                    android.util.Log.w("LutControls","focus_area_path_failed path="+name+" area="+area+" x="+x+" y="+y+" "+root(e));
                    break;
                }
                Map<String,String> after=read();
                String problem=FocusControls.verify(area,x,y,before,after);
                if(problem==null){
                    android.util.Log.i("LutControls","focus_area_committed path="+name+" pass="+pass+" area="+area+" requested="+x+","+y
                        +" actual="+after.get("focus-point-x")+","+after.get("focus-point-y"));
                    return;
                }
                attempts.append(name).append('=').append(problem).append("; ");
                android.util.Log.w("LutControls","focus_area_path_unapplied path="+name+" pass="+pass+" "+problem);
                if(!(flex&&area.equals(after.get("focus-area-type"))))break;
            }
        }
        throw new IOException("focus area commit failed: "+area+" "+x+","+y+" "+attempts.toString().trim());
    }
    private void writeFocus(int path,final String area,final int x,final int y,final boolean flex)throws Exception{
        if(path==0){
            Map<String,String> patch=new LinkedHashMap<String,String>();
            patch.put("focus-area-type",area);
            if(flex){patch.put("focus-point-x",Integer.toString(x));patch.put("focus-point-y",Integer.toString(y));}
            write(patch);return;
        }
        final boolean useModifier=path==2;
        modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
            if(useModifier)m.getClass().getMethod("setFocusAreaMode",String.class).invoke(m,area);
            p.set("focus-area-type",area);
            if(flex){p.set("focus-point-x",Integer.toString(x));p.set("focus-point-y",Integer.toString(y));}
        }});
    }
    private static Throwable root(Throwable e){while(e.getCause()!=null)e=e.getCause();return e;}
    public void setFaceDetection(final String mode)throws Exception{
        try{
            modify(new Patch(){public void apply(Object m,Camera.Parameters p)throws Exception{
                m.getClass().getMethod("setFaceDetectionMode",String.class).invoke(m,mode);
            }});
            if(mode.equals(read().get("face-detection-mode")))return;
        }catch(NoSuchMethodException e){android.util.Log.w("LutControls","face_modifier_unavailable",e);}
        write(one("face-detection-mode",mode));
    }

    private interface Patch { void apply(Object modifier,Camera.Parameters empty) throws Exception; }
    private void modify(Patch patch)throws Exception{
        parameters.invalidateWriteBase();
        Method empty=cameraEx.getClass().getMethod("createEmptyParameters");
        Camera.Parameters p=(Camera.Parameters)empty.invoke(cameraEx);
        if(p==null)throw new IOException("createEmptyParameters returned null");
        Object m=cameraEx.getClass().getMethod("createParametersModifier",Camera.Parameters.class).invoke(cameraEx,p);
        p.set("isEmptyParameters","1");
        try{patch.apply(m,p);}catch(java.lang.reflect.InvocationTargetException e){
            Throwable cause=e.getCause();if(cause instanceof Exception)throw (Exception)cause;throw e;
        }
        try{m.getClass().getMethod("tryIgnoreInhibit").invoke(m);}catch(NoSuchMethodException ignored){}
        camera.setParameters(p);
    }
    private static Map<String,String> one(String key,String value){
        Map<String,String> p=new LinkedHashMap<String,String>();p.put(key,value);return p;
    }
}

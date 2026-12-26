package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Focus area, flexible-spot AF point and the camera's own face-priority AF.
 * Pure: no Android types. Point movement is local; the camera is written once
 * on confirm. Face priority only toggles Sony's face-detection-mode; the app
 * never requests the vendor face-frame overlay (on the A7R II that overlay
 * cancelled the direct shutter) and never draws a face box. */
final class FocusControls {
    interface Driver extends ParameterDriver {
        /** Commit focus-mode (auto/dmf/manual) and optional af-mode (af-s/af-a/af-c). */
        void setFocusMode(String focusMode,String afMode) throws Exception;
        /** Commit area and point; Sony quantizes to its AF grid. */
        void setFocusArea(String area,int x,int y) throws Exception;
        void setFaceDetection(String mode) throws Exception;
    }
    interface Log { void log(String name,String detail); }
    static final String FLEX="flex-spot";
    static final String FOCUS_AUTO="auto",MODE_AF_S="af-s",MODE_AF_A="af-a",MODE_AF_C="af-c",MODE_DMF="dmf",MODE_MF="manual";
    static final int STEP=100,LIMIT=FocusTarget.LIMIT;

    private final Driver driver;
    private final Log log;
    private final FocusCameraInfo cameraInfo;
    private final int aspect;
    private int viewPattern;
    private FocusCameraInfo.Areas queried,notified;
    private Map<String,String> original;
    private final List<String> areas=new ArrayList<String>();
    private final List<String> focusModes=new ArrayList<String>();
    private String focusMode,area,face,editArea;
    private boolean faceAvailable,hasPointCoordinates,editing,restorePending;
    private int x,y,editX,editY;
    /** The mode the user picked in this app; null follows the camera. */
    private String chosenMode;
    /** This session wrote focus-mode/af-mode, so exit puts them back. */
    private boolean modeWritten;
    private boolean modeDial,wheelFocus;

    FocusControls(Driver driver,Log log){this(driver,log,null,-1,FocusTarget.NORMAL_VIEW);}
    FocusControls(Driver driver,Log log,FocusCameraInfo cameraInfo,int aspect,int viewPattern){
        this.driver=driver;this.log=log;this.cameraInfo=cameraInfo;this.aspect=aspect;this.viewPattern=viewPattern;
    }
    /** What the body itself decides, asked before open().
     * @param modeDial a focus mode dial (ScalarInput 597: RX1R II, RX10
     *     series) sets the mode; Sony's own app then offers no mode menu
     * @param wheelFocus manual focus is driven by the rear wheel through
     *     CameraEx focus drive, not by a ring (ui.mf.operation=1: HX60).
     *     This app uses the wheel for exposure, so MF/DMF would leave the
     *     user without any way to focus and are not offered */
    void body(boolean modeDial,boolean wheelFocus){this.modeDial=modeDial;this.wheelFocus=wheelFocus;}

    static final class Memory {
        String mode,area,face;int x=Integer.MIN_VALUE,y=Integer.MIN_VALUE;
        String encode(){
            StringBuilder s=new StringBuilder();
            if(mode!=null)s.append("mode=").append(mode).append(';');
            if(area!=null)s.append("area=").append(area).append(';');
            if(face!=null)s.append("face=").append(face).append(';');
            if(x!=Integer.MIN_VALUE&&y!=Integer.MIN_VALUE)s.append("point=").append(x).append(',').append(y).append(';');
            return s.toString();
        }
        static Memory decode(String text){
            Memory m=new Memory();if(text==null)return m;
            for(String item:text.split(";")){
                int at=item.indexOf('=');if(at<=0)continue;
                String key=item.substring(0,at),value=item.substring(at+1);
                try{
                    if(key.equals("mode")&&validMode(value))m.mode=value;
                    else if(key.equals("area")&&value.matches("[a-z0-9-]{1,40}"))m.area=value;
                    else if(key.equals("face")&&(value.equals("auto")||value.equals("off")))m.face=value;
                    else if(key.equals("point")){
                        String[] xy=value.split(",");
                        if(xy.length==2){m.x=clamp(Integer.parseInt(xy[0]));m.y=clamp(Integer.parseInt(xy[1]));}
                    }
                }catch(RuntimeException ignored){}
            }
            return m;
        }
    }
    Memory memory(){
        Memory m=new Memory();m.mode=chosenMode;m.area=area;m.face=faceAvailable?face:null;
        if(hasPointCoordinates){m.x=x;m.y=y;}
        return m;
    }

    private static boolean validMode(String v){
        return MODE_AF_S.equals(v)||MODE_AF_A.equals(v)||MODE_AF_C.equals(v)||MODE_DMF.equals(v)||MODE_MF.equals(v)||FOCUS_AUTO.equals(v);
    }
    static String readFocusMode(Map<String,String> p){
        if(p==null)return null;
        String fm=p.get("focus-mode");
        if(MODE_DMF.equals(fm)||MODE_MF.equals(fm))return fm;
        if(FOCUS_AUTO.equals(fm)){
            String am=p.get("af-mode");
            if(am!=null&&am.length()>0&&!"movie".equals(am))return am;
            return FOCUS_AUTO;
        }
        return fm;
    }
    /** The modes this body can be switched to: none to choose from when a
     * dial decides, no MF/DMF without a ring to focus with. A mode the
     * camera is already in always stays listed. */
    private List<String> bodyModes(Map<String,String> p,String current){
        List<String> out=modeValues(p.get("focus-mode-values"),p.get("af-mode-values"),current);
        if(modeDial)out.clear();
        if(wheelFocus){
            if(!MODE_MF.equals(current))out.remove(MODE_MF);
            if(!MODE_DMF.equals(current))out.remove(MODE_DMF);
        }
        return out;
    }
    static List<String> modeValues(String focusModeCsv,String afModeCsv,String current){
        List<String> fm=values(focusModeCsv),am=values(afModeCsv),out=new ArrayList<String>();
        if(fm.contains(FOCUS_AUTO)){
            boolean addedAf=false;
            for(String candidate:new String[]{MODE_AF_S,MODE_AF_A,MODE_AF_C})
                if(am.contains(candidate)){out.add(candidate);addedAf=true;}
            if(!addedAf){
                if(current!=null&&(MODE_AF_S.equals(current)||MODE_AF_A.equals(current)||MODE_AF_C.equals(current)))out.add(current);
                else out.add(FOCUS_AUTO);
            }
        }
        if(fm.contains(MODE_DMF))out.add(MODE_DMF);
        if(fm.contains(MODE_MF))out.add(MODE_MF);
        if(current!=null&&validMode(current)&&!out.contains(current))out.add(0,current);
        return out;
    }
    static String targetFocusMode(String unified){
        return MODE_DMF.equals(unified)||MODE_MF.equals(unified)?unified:FOCUS_AUTO;
    }
    static String targetAfMode(String unified){
        return MODE_AF_S.equals(unified)||MODE_AF_A.equals(unified)||MODE_AF_C.equals(unified)?unified:null;
    }

    static int clamp(int v){return Math.max(-LIMIT,Math.min(LIMIT,v));}
    private static int number(String v){try{return Integer.parseInt(v);}catch(RuntimeException e){return 0;}}
    private static List<String> values(String csv){
        List<String> out=new ArrayList<String>();
        if(csv!=null)for(String v:csv.split(",")){v=v.trim();if(v.length()>0&&!out.contains(v))out.add(v);}
        return out;
    }
    /** Sony Picture Effect+ FocusAreaController groups, with the firmware's
     * zone values: the image sensor (contrast / on-sensor phase) offers
     * multi, semi-multi (区 Zone), center and flexible spots; a separate phase
     * sensor (LA-EA2/EA4 adapter, 15/19 points) offers wide, semiwide (区),
     * spot and local. "local" is that sensor's 局部 (Local) point, not 区:
     * every body with E-mount optics in the NAS logs refused it (A7, A7 II,
     * A7R II, A7S II; A6300 2026-11-13). libcamera of all 20 firmwares knows
     * semi-multi/semiwide and none knows "zone"; no logged body advertised
     * either in focus-area-type-values, so 区 is offered only where the camera
     * lists it. */
    private static final List<String> PHASE_AREAS=java.util.Arrays.asList("wide","semiwide","spot","local");
    private static final List<String> CONTRAST_AREAS=java.util.Arrays.asList("multi","semi-multi","center");
    /** UNKNOWN keeps the camera's current area and resolves to its group;
     * an area of neither group stays the only choice, so the row cannot
     * send an area this lens may not support. */
    static FocusCameraInfo.Sensor resolveSensor(FocusCameraInfo.Sensor sensor,String current){
        if(sensor!=FocusCameraInfo.Sensor.UNKNOWN)return sensor;
        if(PHASE_AREAS.contains(current))return FocusCameraInfo.Sensor.PHASE;
        if(CONTRAST_AREAS.contains(current)||FocusTarget.flexible(current))return FocusCameraInfo.Sensor.CONTRAST;
        return FocusCameraInfo.Sensor.UNKNOWN;
    }
    static List<String> areaValues(String csv,FocusCameraInfo.Sensor sensor,String current){
        FocusCameraInfo.Sensor resolved=resolveSensor(sensor,current);
        if(resolved==FocusCameraInfo.Sensor.UNKNOWN){
            List<String> out=new ArrayList<String>();
            if(current!=null&&values(csv).contains(current))out.add(current);
            return out;
        }
        List<String> out=areaValues(csv,resolved==FocusCameraInfo.Sensor.PHASE);
        if(current!=null&&!out.contains(current)&&values(csv).contains(current)
                &&(resolved==FocusCameraInfo.Sensor.PHASE?PHASE_AREAS.contains(current):!PHASE_AREAS.contains(current)))out.add(0,current);
        return out;
    }
    private static List<String> areaValues(String csv,boolean independentSensor){
        List<String> advertised=values(csv),out=new ArrayList<String>();
        List<String> members=independentSensor?PHASE_AREAS:CONTRAST_AREAS;
        for(String value:members)if(advertised.contains(value))out.add(value);
        if(!independentSensor)for(String value:advertised)if(FocusTarget.flexible(value))out.add(value);
        return out;
    }
    private void log(String name,String detail){if(log!=null)log.log(name,detail);}

    void open(Memory remembered)throws Exception{open(remembered,null);}
    private static final String[] NATIVE_KEYS={"focus-mode","af-mode","focus-area-type","focus-point-x+focus-point-y","face-detection-mode"};
    /** @param pending native settings an earlier session did not restore, or null */
    void open(Memory remembered,NativeSettings.Pending pending)throws Exception{
        if(original!=null)throw new IllegalStateException("focus session already entered");
        Map<String,String> p=driver.read();
        Map<String,String> saved=new LinkedHashMap<String,String>();
        for(String key:new String[]{"focus-mode","af-mode","focus-area-type","focus-point-x","focus-point-y","face-detection-mode"})
            if(p.get(key)!=null)saved.put(key,p.get(key));
        List<String> adopted=NativeSettings.adopt(saved,pending,NATIVE_KEYS);
        if(!adopted.isEmpty())log("focus_native_recovered",adopted.toString());
        chosenMode=remembered.mode;modeWritten=false;
        for(String key:adopted)if(key.startsWith("focus-mode=")||key.startsWith("af-mode="))modeWritten=true;
        original=saved;restorePending=!adopted.isEmpty();
        focusMode=readFocusMode(p);
        // The dial is the user's own setting; an older record never beats it.
        if(modeDial){modeWritten=false;keepNativeMode(p);}
        focusModes.clear();focusModes.addAll(bodyModes(p,focusMode));
        area=p.get("focus-area-type");
        FocusCameraInfo.Lens lens=cameraInfo==null?new FocusCameraInfo.Lens(null,null):cameraInfo.lens();
        sensor=lens.sensor();lensType=lens.type;
        areas.clear();areas.addAll(areaValues(p.get("focus-area-type-values"),sensor,area));
        hasPointCoordinates=p.get("focus-point-x")!=null&&p.get("focus-point-y")!=null;
        x=clamp(number(p.get("focus-point-x")));y=clamp(number(p.get("focus-point-y")));
        List<String> faces=values(p.get("face-detection-mode-values"));
        face=p.get("face-detection-mode");
        faceAvailable=face!=null&&faces.contains("auto")&&faces.contains("off");
        List<String> skipped=new ArrayList<String>();
        // Restore non-manual focus mode first so AF area/point writes are not
        // inhibited; switch into manual last so remembered AF area still applies.
        // A lens without contacts cannot autofocus: keep the camera's mode.
        if(lens.absent&&remembered.mode!=null&&!MODE_MF.equals(remembered.mode)){
            skipped.add("mode_no_lens");
        }else if(remembered.mode!=null&&!MODE_MF.equals(remembered.mode)&&focusModes.contains(remembered.mode)&&!remembered.mode.equals(focusMode))
            try{applyMode(remembered.mode);}catch(Exception e){skipped.add("mode");log("focus_restore_skipped","mode "+e);}
        if(remembered.face!=null&&faceAvailable&&!remembered.face.equals(face))
            try{setFace("auto".equals(remembered.face));}catch(Exception e){skipped.add("face");log("focus_restore_skipped","face "+e);}
        if(remembered.area!=null&&areas.contains(remembered.area)&&!remembered.area.equals(area))
            try{
                if(FocusTarget.flexible(remembered.area)&&remembered.x!=Integer.MIN_VALUE){x=remembered.x;y=remembered.y;}
                setArea(remembered.area);
            }catch(Exception e){skipped.add("area");log("focus_restore_skipped","area "+e);}
        else if(flexible()&&pointAvailable()&&remembered.x!=Integer.MIN_VALUE&&(remembered.x!=x||remembered.y!=y))
            try{commit(area,remembered.x,remembered.y);}catch(Exception e){skipped.add("point");log("focus_restore_skipped","point "+e);}
        if(MODE_MF.equals(remembered.mode)&&focusModes.contains(MODE_MF)&&!MODE_MF.equals(focusMode))
            try{applyMode(MODE_MF);}catch(Exception e){skipped.add("mode");log("focus_restore_skipped","mode "+e);}
        if(queried==null)refreshTarget();
        log("focus_open",state()+" modes="+focusModes+" areas="+areas+" face_values="+faces+" skipped="+skipped
            +" chosen="+chosenMode+" mode_dial="+modeDial+" wheel_focus="+wheelFocus
            +" lens_type="+lens.type+" lens_absent="+lens.absent+" phase_shift_sensor="+lens.phaseShiftSensor
            +" sensor="+sensor+" resolved="+resolveSensor(sensor,area));
    }
    private FocusCameraInfo.Sensor sensor=FocusCameraInfo.Sensor.UNKNOWN;
    private String lensType;
    /** A lens or mode change can change the AF sensor and the advertised
     * areas; re-read both before the area row is offered again. */
    void refreshSensor(){
        if(original==null||editing)return;
        try{
            Map<String,String> p=driver.read();
            FocusCameraInfo.Lens lens=cameraInfo==null?new FocusCameraInfo.Lens(null,null):cameraInfo.lens();
            String currentMode=readFocusMode(p);
            List<String> nextModes=bodyModes(p,currentMode);
            String current=p.get("focus-area-type");
            List<String> next=areaValues(p.get("focus-area-type-values"),lens.sensor(),current);
            boolean changed=lens.sensor()!=sensor||!next.equals(areas)||(current!=null&&!current.equals(area))
                ||!nextModes.equals(focusModes)||(currentMode!=null&&!currentMode.equals(focusMode));
            if(!changed)return;
            sensor=lens.sensor();lensType=lens.type;
            focusModes.clear();focusModes.addAll(nextModes);
            if(currentMode!=null)focusMode=currentMode;
            areas.clear();areas.addAll(next);
            if(current!=null&&!current.equals(area)){area=current;notified=null;}
            refreshTarget();
            log("focus_sensor_changed","lens_type="+lensType+" phase_shift_sensor="+lens.phaseShiftSensor
                +" sensor="+sensor+" resolved="+resolveSensor(sensor,area)+" mode="+focusMode+" modes="+focusModes+" area="+area+" areas="+areas);
        }catch(Exception e){log("focus_sensor_refresh_error",String.valueOf(e));}
    }

    /** The native settings exit restores; null outside a session. */
    Map<String,String> original(){return original==null?null:new LinkedHashMap<String,String>(original);}
    List<String> focusModes(){return new ArrayList<String>(focusModes);}
    String focusMode(){return focusMode;}
    /** The settings row: more than one mode to switch between. */
    boolean modeSelectable(){return focusModes.size()>1;}
    /** The HUD names the mode where the row or a dial can change it. */
    boolean showsMode(){return focusMode!=null&&(modeDial||modeSelectable());}
    boolean modeDial(){return modeDial;}
    boolean wheelFocus(){return wheelFocus;}
    /** LA-EA2/EA4: Sony's own app never magnifies by itself on the
     * adapter's separate phase sensor. */
    boolean phaseSensor(){return resolveSensor(sensor,area)==FocusCameraInfo.Sensor.PHASE;}
    boolean isDmf(){return MODE_DMF.equals(focusMode);}
    boolean isManual(){return MODE_MF.equals(focusMode);}
    boolean supportsManualRing(){return isDmf()||isManual();}
    List<String> areas(){return new ArrayList<String>(areas);}
    String area(){return area;}
    boolean faceAvailable(){return faceAvailable;}
    boolean face(){return "auto".equals(face);}
    boolean pointAvailable(){
        if(!hasPointCoordinates)return false;
        if(flexible())return true;
        for(String value:areas)if(FocusTarget.flexible(value))return true;
        return false;
    }
    boolean editing(){return editing;}
    int x(){return editing?editX:x;}
    int y(){return editing?editY:y;}
    boolean flexible(){return FocusTarget.flexible(area);}

    /** Areas are kept as Sony reports them (NORMAL_VIEW) and converted once,
     * at target()/FocusFeedback, for the current view pattern. */
    private void refreshTarget(){
        String targetArea=editing?editArea:area;
        queried=cameraInfo!=null&&targetArea!=null?cameraInfo.getFocusAreaInfos(aspect,FocusTarget.NORMAL_VIEW,targetArea):null;
    }
    void viewPattern(int pattern){
        if(viewPattern==pattern)return;
        viewPattern=pattern;
        refreshTarget();
    }
    void areasChanged(FocusCameraInfo.Areas frames){
        if(frames!=null&&frames.mode!=null&&frames.mode.equals(area))notified=frames;
        refreshTarget();
    }
    /** AF frames of the current area in NORMAL_VIEW; FocusFeedback mirrors them. */
    List<int[]> frames(){
        if(notified!=null&&notified.mode.equals(area))return notified.enabled;
        return queried!=null&&queried.mode.equals(area)?queried.enabled:null;
    }
    FocusTarget target(){
        if(isManual())return null;
        FocusCameraInfo.Areas listener=notified!=null&&notified.mode.equals(area)?notified.inView(viewPattern):null;
        FocusCameraInfo.Areas query=queried==null?null:queried.inView(viewPattern);
        FocusTarget.Rect range=query!=null&&query.rangeByIndex!=null&&query.rangeByIndex.inVideo()?query.rangeByIndex
            :listener==null?null:listener.rangeByIndex;
        return FocusTarget.resolve(editing?editArea:area,x(),y(),query==null?null:query.coverage,query==null?null:query.spotSize,
            listener==null?null:listener.centerByIndex,range,face());
    }

    /** SettingChangedListener types: TYPE_FOCUS_MODE 2, TYPE_AUTO_FOCUS_MODE 8. */
    static boolean modeChange(Object types){
        if(!(types instanceof int[]))return false;
        for(int type:(int[])types)if(type==2||type==8)return true;
        return false;
    }
    /** True when the camera reports another mode than the one shown (lens
     * AF/MF switch, lens change). Compares only; no camera access. */
    boolean modeDiffers(String cameraFocusMode,String cameraAfMode){
        if(original==null||cameraFocusMode==null)return false;
        Map<String,String> p=new LinkedHashMap<String,String>();
        p.put("focus-mode",cameraFocusMode);p.put("af-mode",cameraAfMode);
        return !readFocusMode(p).equals(focusMode);
    }
    /** The user turned the focus mode dial. Sony's own app applies the
     * position itself; from here on it is also what exit leaves behind. */
    void followDial(String mode)throws Exception{
        if(original==null||!modeDial||!validMode(mode))return;
        try{
            if(!mode.equals(readFocusMode(driver.read())))driver.setFocusMode(targetFocusMode(mode),targetAfMode(mode));
        }finally{
            Map<String,String> now=driver.read();
            String actual=readFocusMode(now);
            if(actual!=null)focusMode=actual;
            keepNativeMode(now);
            String actualArea=now.get("focus-area-type");
            if(actualArea!=null&&!actualArea.equals(area)){area=actualArea;notified=null;}
            refreshTarget();
            log("focus_dial","position="+mode+" mode="+focusMode);
        }
    }
    private void keepNativeMode(Map<String,String> now){
        for(String key:new String[]{"focus-mode","af-mode"})if(now.get(key)!=null)original.put(key,now.get(key));
    }

    /** The user picks a focus mode; it is remembered once the camera took it. */
    void setFocusMode(String value)throws Exception{applyMode(value);chosenMode=value;}
    /** Switch focus mode (AF-S / AF-A / AF-C / DMF / MF). A mode the body
     * refuses for this session is removed from the list so the row skips it. */
    private void applyMode(String value)throws Exception{
        if(!focusModes.contains(value))throw new IOException("unsupported focus mode "+value);
        String fm=targetFocusMode(value),am=targetAfMode(value);
        restorePending=true;modeWritten=true;
        try{
            driver.setFocusMode(fm,am);
            Map<String,String> after=driver.read();
            String actual=readFocusMode(after);
            if(!value.equals(actual))throw new IOException("focus mode readback "+actual+" expected "+value);
            focusMode=actual;
            String actualArea=after.get("focus-area-type");
            if(actualArea!=null&&!actualArea.equals(area)){area=actualArea;notified=null;}
            refreshTarget();
            log("focus_mode","mode="+focusMode+" focus_mode="+after.get("focus-mode")+" af_mode="+after.get("af-mode")+" area="+area);
        }catch(Exception e){
            Map<String,String> now=null;try{now=driver.read();}catch(Exception ignored){}
            String actual=readFocusMode(now);
            if(value.equals(actual)){
                focusMode=actual;refreshTarget();
                log("focus_mode","mode="+focusMode+" recovered=true");
                return;
            }
            if(!value.equals(focusMode))focusModes.remove(value);
            if(actual!=null&&validMode(actual)&&!actual.equals(value)&&!actual.equals(focusMode)){
                focusMode=actual;
                if(!focusModes.contains(actual))focusModes.add(0,actual);
                refreshTarget();
            }
            log("focus_mode_rejected",value+" "+root(e)+" modes="+focusModes+" now="+actual);
            throw new IOException(I18n.f("相机不接受对焦模式「%s」，已从列表移除",modeLabel(value)));
        }
    }

    /** A camera that refuses an area for this session loses it from the
     * list, so the row does not stop on it again. */
    void setArea(String value)throws Exception{
        if(!areas.contains(value))throw new IOException("unsupported focus area "+value);
        try{commit(value,x,y);}
        catch(Exception e){
            // Only an area the camera never switched to leaves the list; a
            // flexible spot whose point lagged is still a usable area.
            Map<String,String> now=null;try{now=driver.read();}catch(Exception ignored){}
            String actual=now==null?null:now.get("focus-area-type");
            // Keep the camera's real point, not a remembered one that was
            // never applied.
            if(now!=null&&hasPointCoordinates){x=clamp(number(now.get("focus-point-x")));y=clamp(number(now.get("focus-point-y")));}
            if(value.equals(actual)){
                if(!actual.equals(area))notified=null;
                area=actual;
                refreshTarget();
                log("focus_area_point_unapplied",value+" "+root(e));
                throw new IOException(I18n.t("对焦区域已切换，对焦点未更新"));
            }
            if(!value.equals(area))areas.remove(value);
            // A refused write can still move the camera (NEX-6: wide refused,
            // readback multi from local): follow what it holds, so the row,
            // the idle target and the exit restore describe the real area.
            if(actual!=null&&!actual.equals(value)&&!actual.equals(area)){
                area=actual;notified=null;
                if(!areas.contains(actual))areas.add(0,actual);
                refreshTarget();
            }
            log("focus_area_rejected",value+" "+root(e)+" areas="+areas+" now="+actual);
            throw new IOException(I18n.f("相机不接受对焦区域「%s」，已从列表移除",areaLabel(value)));
        }
    }
    private static Throwable root(Throwable e){while(e.getCause()!=null)e=e.getCause();return e;}
    void setFace(boolean on)throws Exception{
        if(!faceAvailable)throw new IOException("face detection unavailable");
        String value=on?"auto":"off";
        restorePending=true;
        driver.setFaceDetection(value);
        String actual=driver.read().get("face-detection-mode");
        if(!value.equals(actual))throw new IOException("face detection readback "+actual+" expected "+value);
        face=value;
    }
    private void commit(String value,int px,int py)throws Exception{
        Map<String,String> before=driver.read();
        restorePending=true;
        driver.setFocusArea(value,px,py);
        Map<String,String> p=driver.read();
        String problem=verify(value,px,py,before,p);
        if(problem!=null)throw new IOException(problem);
        if(hasPointCoordinates){x=clamp(number(p.get("focus-point-x")));y=clamp(number(p.get("focus-point-y")));}
        if(!value.equals(area))notified=null;
        area=value;
        refreshTarget();
        log("focus_area","area="+area+" x="+x+" y="+y);
    }
    /** Null when the camera kept the area and, for a flexible spot, the
     * point. Sony rounds to its AF grid and stops at its own frame edge
     * (which may lie inside -1000..1000). Each requested axis must land
     * within one step of the request, or stop short of it while moving
     * toward the frame edge; an axis may stay pinned at that edge only when
     * another requested axis moved. A reversed axis always fails. Axes that
     * were not requested do not count either way. */
    static String verify(String area,int px,int py,Map<String,String> before,Map<String,String> after){
        String actual=after.get("focus-area-type");
        if(!area.equals(actual))return "focus area readback "+actual+" expected "+area;
        if(!FocusTarget.flexible(area)||before.get("focus-point-x")==null||before.get("focus-point-y")==null)return null;
        int bx=number(before.get("focus-point-x")),by=number(before.get("focus-point-y"));
        boolean askX=px!=bx,askY=py!=by;
        if(!askX&&!askY)return null;
        if(after.get("focus-point-x")==null||after.get("focus-point-y")==null)return "AF point readback unavailable";
        int ax=number(after.get("focus-point-x")),ay=number(after.get("focus-point-y"));
        int x=askX?axis(px,bx,ax):AXIS_UNASKED,y=askY?axis(py,by,ay):AXIS_UNASKED;
        boolean moved=x==AXIS_APPLIED||y==AXIS_APPLIED;
        boolean failed=x==AXIS_WRONG||y==AXIS_WRONG;
        if(moved&&!failed)return null;
        return "AF point readback "+ax+","+ay+" requested "+px+","+py+" before "+bx+","+by;
    }
    private static final int AXIS_UNASKED=0,AXIS_APPLIED=1,AXIS_PINNED=2,AXIS_WRONG=3;
    /** One requested axis: applied (near the request, or stopped short of it
     * on the way out toward Sony's edge), pinned (unchanged, request lies
     * further out), or wrong (reversed, overshot, or moved inward short). */
    private static int axis(int requested,int before,int actual){
        boolean outward=Math.abs(requested)>Math.abs(actual);
        if(actual==before)return outward?AXIS_PINNED:AXIS_WRONG;
        if(Math.abs(actual-requested)<=STEP)return AXIS_APPLIED;
        boolean toward=requested>before?actual>before&&actual<requested:actual<before&&actual>requested;
        return toward&&outward?AXIS_APPLIED:AXIS_WRONG;
    }

    // ---- point editing ------------------------------------------------------------
    void beginPoint(){
        if(!pointAvailable())return;
        editArea=area;
        if(!flexible())for(String value:areas)if(FocusTarget.flexible(value)){editArea=value;break;}
        if(!FocusTarget.flexible(editArea))return;
        editing=true;editX=x;editY=y;
        if(!editArea.equals(area))refreshTarget();
    }
    /** Local only; false at the frame edge. */
    boolean movePoint(int dx,int dy){
        if(!editing)return false;
        int nx=clamp(editX+dx*STEP),ny=clamp(editY+dy*STEP);
        if(nx==editX&&ny==editY)return false;
        editX=nx;editY=ny;return true;
    }
    void centerPoint(){if(editing){editX=0;editY=0;}}
    /** On failure editing stays open at the requested point so the user
     * can adjust and confirm again; the detail goes to the log only. */
    void confirmPoint()throws Exception{
        if(!editing)return;
        int rx=editX,ry=editY;
        try{commit(editArea,rx,ry);}
        catch(Exception e){
            log("af_point_failed","requested="+rx+","+ry+" "+root(e));
            throw new IOException(I18n.t("对焦点未保存，请移动后再按 ●"));
        }
        editing=false;
        log("af_point","requested="+rx+","+ry+" x="+x+" y="+y+" area="+area);
    }
    void cancelPoint(){
        if(!editing)return;
        editing=false;
        if(!editArea.equals(area))refreshTarget();
    }

    static String modeLabel(String value){
        if(value==null)return "--";
        if(MODE_AF_S.equals(value))return "AF-S";
        if(MODE_AF_A.equals(value))return "AF-A";
        if(MODE_AF_C.equals(value))return "AF-C";
        if(MODE_DMF.equals(value))return "DMF";
        if(MODE_MF.equals(value))return "MF";
        if(FOCUS_AUTO.equals(value))return "AF";
        if("neighbor".equals(value))return "SMF"; // Sony's 半手动 on ring-less bodies
        return value;
    }
    static String areaLabel(String value){
        if(value==null)return "--";
        if(value.equals("multi")||value.equals("wide"))return I18n.t("广域");
        if(value.equals("semi-multi")||value.equals("semiwide")||value.equals("zone"))return I18n.t("区");
        if(value.equals("local"))return I18n.t("局部");
        if(FocusTarget.centered(value))return I18n.t("中间");
        if(value.equals(FLEX))return I18n.t("自由点");
        if(value.equals("flex-spot-s"))return I18n.t("自由点 S");
        if(value.equals("flex-spot-m"))return I18n.t("自由点 M");
        if(value.equals("flex-spot-l"))return I18n.t("自由点 L");
        if(value.equals("expand-flex-spot")||value.equals("expanded-flex-spot"))return I18n.t("扩展自由点");
        return value;
    }
    String state(){return "mode="+focusMode+" area="+area+" x="+x+" y="+y+" face="+face+" point="+pointAvailable()+" face_available="+faceAvailable;}

    private static boolean differs(Map<String,String> saved,Map<String,String> now,String key){
        return saved.get(key)!=null&&!saved.get(key).equals(now.get(key));
    }
    void close()throws Exception{close(false);}
    void close(boolean sceneMayHaveChanged)throws Exception{
        editing=false;if(original==null)return;
        Map<String,String> saved=original;original=null;
        if(!restorePending&&!sceneMayHaveChanged)return;
        Map<String,String> now=driver.read();
        StringBuilder differs=new StringBuilder();
        // Focus mode goes back only when this app changed it. Each part is
        // restored on its own: a lens switched to MF refuses the mode, and
        // that must not keep the area and face setting from going back.
        // Area and face first need an AF mode; the user's own mode is last.
        String savedFocusMode=saved.get("focus-mode"),savedAfMode=saved.get("af-mode");
        boolean mode=modeWritten&&savedFocusMode!=null;
        if(mode){
            boolean afChanged=savedAfMode!=null&&!savedAfMode.equals(now.get("af-mode"));
            boolean leaveManual=MODE_MF.equals(now.get("focus-mode"))&&(!MODE_MF.equals(savedFocusMode)
                ||differs(saved,now,"face-detection-mode")||differs(saved,now,"focus-area-type")
                ||differs(saved,now,"focus-point-x")||differs(saved,now,"focus-point-y"));
            if(afChanged||leaveManual){
                try{driver.setFocusMode(FOCUS_AUTO,savedAfMode);}
                catch(Exception e){log("focus_mode_restore_error",FOCUS_AUTO+" "+root(e));}
                now=driver.read();
                if(differs(saved,now,"af-mode"))differs.append("af-mode ");
            }
        }
        String savedFace=saved.get("face-detection-mode");
        if(savedFace!=null&&!savedFace.equals(now.get("face-detection-mode"))){
            try{driver.setFaceDetection(savedFace);}catch(Exception e){log("focus_face_restore_error",root(e).toString());}
            now=driver.read();
            if(!savedFace.equals(now.get("face-detection-mode")))differs.append("face-detection-mode ");
        }
        String savedArea=saved.get("focus-area-type");
        boolean pointChanged=saved.get("focus-point-x")!=null&&saved.get("focus-point-y")!=null&&(!saved.get("focus-point-x").equals(now.get("focus-point-x"))
            ||!saved.get("focus-point-y").equals(now.get("focus-point-y")));
        if(savedArea!=null&&(!savedArea.equals(now.get("focus-area-type"))||pointChanged)){
            int sx=number(saved.get("focus-point-x")),sy=number(saved.get("focus-point-y"));
            // Sony keeps the flexible-spot point while another area is active;
            // put it back first so the native camera's next flexible spot is
            // where the user left it.
            if(pointChanged&&!FocusTarget.flexible(savedArea)&&pointAvailable()){
                for(String flex:areas)if(FocusTarget.flexible(flex)){
                    try{driver.setFocusArea(flex,sx,sy);}catch(Exception e){log("focus_point_restore_skipped",root(e).toString());}
                    break;
                }
            }
            try{driver.setFocusArea(savedArea,sx,sy);}catch(Exception e){log("focus_area_restore_error",root(e).toString());}
            now=driver.read();
            if(!savedArea.equals(now.get("focus-area-type")))differs.append("focus-area-type ");
            if(pointChanged&&hasPointCoordinates&&(!saved.get("focus-point-x").equals(now.get("focus-point-x"))
                    ||!saved.get("focus-point-y").equals(now.get("focus-point-y"))))differs.append("focus-point ");
            log("focus_close","area="+now.get("focus-area-type")+" point="+now.get("focus-point-x")+","+now.get("focus-point-y")
                +" saved="+savedArea+" "+sx+","+sy);
        }
        if(mode&&!savedFocusMode.equals(now.get("focus-mode"))){
            try{driver.setFocusMode(savedFocusMode,FOCUS_AUTO.equals(savedFocusMode)?savedAfMode:null);}
            catch(Exception e){log("focus_mode_restore_error",savedFocusMode+" "+root(e));}
            now=driver.read();
            if(!savedFocusMode.equals(now.get("focus-mode")))differs.append("focus-mode ");
        }
        if(mode)log("focus_mode_close","mode="+readFocusMode(now)+" saved="+savedFocusMode+"/"+savedAfMode);
        if(differs.length()>0)throw new IOException("focus restore differs: "+differs.toString().trim());
    }
}

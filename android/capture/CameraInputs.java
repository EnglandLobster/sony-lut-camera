package io.github.englandlobster.lutcamera;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Asks Sony's ScalarInput which rotary controls and PASM dial a body has.
 * Sony's own app framework decides key availability from
 * ScalarInput.getKeyStatus(code).valid; null means the camera would not say. */
final class CameraInputs {
    private CameraInputs(){}
    static Boolean has(int code){
        try{
            Object value=keyStatus(code);
            if(value==null)return null;
            return Boolean.valueOf(value.getClass().getField("valid").getInt(value)==1);
        }catch(Throwable e){return null;}
    }
    static final int EV_DIAL=620;
    private static final String INPUT="com.sony.scalar.sysutil.ScalarInput";
    private static final String PROPERTIES="com.sony.scalar.sysutil.ScalarProperties";

    private static Object keyStatus(int code)throws Exception{
        return Class.forName(INPUT).getMethod("getKeyStatus",int.class).invoke(null,code);
    }

    /** Keep the raw status even for an invalid key, for field diagnostics. */
    static final class EvStatus {
        final int valid,raw;
        EvStatus(int valid,int raw){this.valid=valid;this.raw=raw;}
        Integer position(){return valid==1?Integer.valueOf((raw&512)!=0?-(raw-512):raw):null;}
    }
    static EvStatus evStatus(){
        try{
            Object value=keyStatus(EV_DIAL);
            if(value==null)return null;
            Class<?> type=value.getClass();
            return new EvStatus(type.getField("valid").getInt(value),type.getField("status").getInt(value));
        }catch(Exception e){return null;}
        catch(LinkageError e){return null;}
    }

    static final class ModePositions {
        final int[] values;
        final boolean error;
        ModePositions(int[] values,boolean error){this.values=values;this.error=error;}
        String describe(){return error?"error":Arrays.toString(values).replace(" ","");}
    }
    static ModePositions modePositions(){
        try{
            Class<?> type=Class.forName(PROPERTIES);
            return new ModePositions((int[])type.getMethod("getIntArray",String.class)
                .invoke(null,"input.mode.sw.mode.list"),false);
        }catch(Exception e){return new ModePositions(null,true);}
        catch(LinkageError e){return new ModePositions(null,true);}
    }

    private static boolean hasMethod(Class<?> type,String name,Class<?>... args){
        if(type==null)return false;
        try{type.getMethod(name,args);return true;}
        catch(Exception e){return false;}
        catch(LinkageError e){return false;}
    }
    private static boolean keyLogic(){
        try{return hasMethod(Class.forName(INPUT),"getKeyLogicCode",int.class,int.class,int.class);}
        catch(Exception e){return false;}
        catch(LinkageError e){return false;}
    }
    static String capabilities(ModePositions modes,EvStatus ev,Class<?> cameraEx){
        return "mode_switch_positions="+modes.describe()
            +" ev_dial="+(ev==null?"error":"valid:"+ev.valid+",status:"+ev.raw)
            +" key_logic="+keyLogic()
            +" focus_hold_api="+(hasMethod(cameraEx,"startFocusHold")&&hasMethod(cameraEx,"stopFocusHold"));
    }
    /** Empty when the probe is unavailable (ControlLayout then assumes two). */
    static List<ControlLayout.Input> rotary(){
        List<ControlLayout.Input> found=new ArrayList<ControlLayout.Input>();
        if(Boolean.TRUE.equals(has(ControlLayout.DIAL1_STATUS)))found.add(ControlLayout.Input.DIAL1);
        if(Boolean.TRUE.equals(has(ControlLayout.DIAL2_STATUS)))found.add(ControlLayout.Input.DIAL2);
        if(Boolean.TRUE.equals(has(ControlLayout.KURU_STATUS))||Boolean.TRUE.equals(has(ControlLayout.DIAL3_STATUS)))
            found.add(ControlLayout.Input.WHEEL);
        if(Boolean.TRUE.equals(has(ControlLayout.RING_STATUS)))found.add(ControlLayout.Input.RING);
        return found;
    }
    static Integer status(int code){
        try{
            Object value=keyStatus(code);
            if(value==null||value.getClass().getField("valid").getInt(value)!=1)return null;
            return Integer.valueOf(value.getClass().getField("status").getInt(value));
        }catch(Throwable e){return null;}
    }
    /** The PASM dial position as Sony's ISV_KEY_MODE_* code, or -1 when the
     * camera does not say. The A6300 reports it as the status of
     * ISV_KEY_MODE_DIAL itself (572 status 539 with the dial on A,
     * 2026-11-12); a body exposing per-position key status is also read. */
    static int dialPosition(){
        return dialPosition(reportedDialPosition());
    }
    static int reportedDialPosition(){
        Integer dial=status(ControlLayout.MODE_DIAL);
        return dial!=null&&ControlLayout.modePosition(dial.intValue())?dial.intValue():-1;
    }
    static int dialPosition(int reported){
        if(reported>=0)return reported;
        int found=-1;
        for(int code=ControlLayout.MODE_FIRST;code<=ControlLayout.MODE_LAST;code++){
            Integer value=status(code);
            if(value!=null&&value.intValue()==1){if(found!=-1)return -1;found=code;}
        }
        return found;
    }
    /** Every valid mode-key status, for device evidence. */
    static String dialStatus(){
        StringBuilder s=new StringBuilder("572=").append(status(ControlLayout.MODE_DIAL));
        for(int code=ControlLayout.MODE_FIRST;code<=ControlLayout.MODE_LAST;code++){
            Integer value=status(code);if(value!=null)s.append(' ').append(code).append('=').append(value);
        }
        return s.toString();
    }
    /** Mode-list presence is authoritative at entry. On an unknown body
     * only explicit position events or two different valid 572 readbacks
     * establish that a physical dial is in use. */
    static final class ModeDial {
        private boolean physical;
        private int lastReported;
        ModeDial(ModePositions positions,Boolean statusValid,int reported){
            physical=positions.error?Boolean.TRUE.equals(statusValid):positions.values!=null&&positions.values.length>0;
            lastReported=reported;
        }
        boolean physical(){return physical;}
        void observe(int positionEvent,int reported){
            if(ControlLayout.modePosition(positionEvent)
                    ||(reported>=0&&lastReported>=0&&reported!=lastReported))physical=true;
            if(reported>=0)lastReported=reported;
        }
    }
    /** True when Sony reports a power-zoom lever (its own shooting app reads
     * ScalarProperties "device.zoom.lever"; 1 means present). Null when the
     * property or class is unavailable. */
    static Boolean zoomLever(){
        try{
            Class<?> type=Class.forName(PROPERTIES);
            Object value=type.getMethod("getInt",String.class).invoke(null,"device.zoom.lever");
            return Boolean.valueOf(((Integer)value).intValue()==1);
        }catch(Throwable e){return null;}
    }
    /** Sony's FocusModeController / CameraSetting read these two for the
     * same decisions; the firmware backup of 20 bodies has 1 for the HX60
     * and HX60V only, and none on platform 1.x (NEX). */
    static final String MF_OPERATION="ui.mf.operation",PREVIEW_MAGNIFICATION="ui.preview.magnification";
    static boolean flag(String property){
        try{
            Object value=Class.forName(PROPERTIES).getMethod("getInt",String.class).invoke(null,property);
            return value instanceof Integer&&((Integer)value).intValue()==1;
        }catch(Exception e){return false;}
        catch(LinkageError e){return false;}
    }
    /** ISV_KEY_AF_MF_MODE: valid only on a body with a focus mode dial. */
    static final int FOCUS_DIAL=597,FOCUS_DIAL_MF=598,FOCUS_DIAL_AF_C=599,FOCUS_DIAL_AF_S=600,FOCUS_DIAL_AF_A=601,FOCUS_DIAL_DMF=646;
    static boolean focusDialKey(int code){return code>=FOCUS_DIAL&&code<=FOCUS_DIAL_AF_A||code==FOCUS_DIAL_DMF;}
    static boolean hasFocusDial(){return Boolean.TRUE.equals(has(FOCUS_DIAL));}
    /** The dial's position as a FocusControls mode; null when not told. */
    static String focusDialMode(){
        Integer position=status(FOCUS_DIAL);
        return position==null?null:focusDialMode(position.intValue());
    }
    static String focusDialMode(int position){
        switch(position){
            case FOCUS_DIAL_MF:return FocusControls.MODE_MF;
            case FOCUS_DIAL_AF_C:return FocusControls.MODE_AF_C;
            case FOCUS_DIAL_AF_S:return FocusControls.MODE_AF_S;
            case FOCUS_DIAL_AF_A:return FocusControls.MODE_AF_A;
            case FOCUS_DIAL_DMF:return FocusControls.MODE_DMF;
            default:return null;
        }
    }
    static final int S1=516;
    /** S1 as the camera reports it now, or null. */
    static Boolean halfPressed(){
        Integer value=status(S1);
        return value==null?null:Boolean.valueOf(value.intValue()==1);
    }
    static String describe(){
        StringBuilder s=new StringBuilder();
        int[] codes={ControlLayout.DIAL1_STATUS,ControlLayout.DIAL2_STATUS,ControlLayout.KURU_STATUS,
            ControlLayout.DIAL3_STATUS,ControlLayout.RING_STATUS,ControlLayout.MODE_DIAL};
        for(int code:codes)s.append(code).append('=').append(has(code)).append(' ');
        return s.toString().trim();
    }
}

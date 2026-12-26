package io.github.englandlobster.lutcamera;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Optional Sony AF metadata. Reflection keeps CameraEx version differences
 * out of the controls and leaves the target usable on older firmware. */
final class FocusCameraInfo {
    /** AF sensor behind the lens: the camera's own contrast/imager AF
     * (multi/center/flex-spot), an adapter's separate phase sensor
     * (wide/spot/local), or not known (no LensInfo, "Unknown", a read
     * failure or a value this app has not seen). */
    enum Sensor { CONTRAST, PHASE, UNKNOWN }
    static final class Lens {
        final String type,phaseShiftSensor;
        /** The camera answered and knows no lens: none, or one without
         * contacts (A7R II with an adapted manual lens, 2026-12-20 logs). */
        final boolean absent;
        Lens(String type,String phaseShiftSensor){this(type,phaseShiftSensor,false);}
        private Lens(String type,String phaseShiftSensor,boolean absent){this.type=type;this.phaseShiftSensor=phaseShiftSensor;this.absent=absent;}
        /** Picture Effect+ FocusAreaController: "15Points"/"AF 19 points"
         * are separate phase sensors, "other" is the imager. */
        Sensor sensor(){
            if("15Points".equals(phaseShiftSensor)||"AF 19 points".equals(phaseShiftSensor))return Sensor.PHASE;
            if("other".equals(phaseShiftSensor))return Sensor.CONTRAST;
            return Sensor.UNKNOWN;
        }
        boolean independentSensor(){return sensor()==Sensor.PHASE;}
    }
    static final class Areas {
        final String mode;
        final int count;
        final FocusTarget.Rect coverage,spotSize,centerByIndex,rangeByIndex;
        final List<int[]> enabled;
        Areas(String mode,int count,FocusTarget.Rect coverage,FocusTarget.Rect spotSize,FocusTarget.Rect centerByIndex,List<int[]> enabled){
            this(mode,count,coverage,spotSize,centerByIndex,null,enabled);
        }
        Areas(String mode,int count,FocusTarget.Rect coverage,FocusTarget.Rect spotSize,FocusTarget.Rect centerByIndex,
              FocusTarget.Rect rangeByIndex,List<int[]> enabled){
            this.mode=mode;this.count=count;this.coverage=coverage;this.spotSize=spotSize;this.centerByIndex=centerByIndex;
            this.rangeByIndex=rangeByIndex;this.enabled=enabled;
        }
        String summary(){return "mode="+mode+" count="+count+" rect1="+coverage+" rect2="+spotSize+" index1="+centerByIndex+" index0="+rangeByIndex;}
        /** These rectangles, read in NORMAL_VIEW, as the given view pattern
         * shows them. Positioned rectangles mirror for the reversed
         * (flipped) monitor; the flex size descriptor does not. The single
         * conversion point for queried and notified areas alike. */
        Areas inView(int viewPattern){
            if(viewPattern!=FocusTarget.REVERSED_VIEW)return this;
            List<int[]> mirrored=new ArrayList<int[]>();
            for(int[] a:enabled)mirrored.add(new int[]{a[0],-a[3],a[2],-a[1],a[4]});
            return new Areas(mode,count,reverse(coverage),spotSize,reverse(centerByIndex),reverse(rangeByIndex),mirrored);
        }
        private static FocusTarget.Rect reverse(FocusTarget.Rect r){return r==null?null:r.horizontalReverse();}
    }

    private final Object camera;
    private final FocusControls.Log log;
    private final FocusJournal journal;
    private Method query;
    private boolean loggedAreaError,queryUnavailable;

    FocusCameraInfo(Object camera,FocusControls.Log log){this(camera,log,null);}
    FocusCameraInfo(Object camera,FocusControls.Log log,FocusJournal journal){
        this.camera=camera;this.log=log;this.journal=journal;
    }

    Lens lens(){
        try{
            Object info=camera.getClass().getMethod("getLensInfo").invoke(camera);
            if(info==null)return new Lens(null,null,true);
            return new Lens(stringField(info,"LensType"),stringField(info,"PhaseShiftSensor"));
        }catch(Exception e){log("focus_lens_unavailable",e);}
        catch(LinkageError e){log("focus_lens_unavailable",e);}
        return new Lens(null,null);
    }

    /** Picture Effect+ selects the matching mode from CameraEx's one-arg
     * table and mirrors positioned rectangles for reverse OSD. Flex size
     * is a width/height descriptor and needs no orientation transform. */
    Areas getFocusAreaInfos(int aspect,int viewPattern,String mode){
        if(queryUnavailable)return null;
        try{
            if(query==null)query=camera.getClass().getMethod("getFocusAreaInfos",int.class);
            Object modes=query.invoke(camera,aspect);
            if(modes==null)return null;
            for(int i=0;i<Array.getLength(modes);i++){
                Object info=Array.get(modes,i);
                if(info!=null&&mode.equals(stringField(info,"focusAreaMode"))){
                    Areas result=read(info,viewPattern);
                    if(journal!=null)journal.areas(result);
                    return result;
                }
            }
        }catch(NoSuchMethodException e){queryUnavailable=true;logAreaError(e);}
        catch(Exception e){logAreaError(e);}
        catch(LinkageError e){queryUnavailable=true;logAreaError(e);}
        return null;
    }

    private void logAreaError(Throwable error){
        if(!loggedAreaError){loggedAreaError=true;log("focus_target_unavailable",error);}
    }
    private void log(String name,Throwable error){
        if(log==null)return;
        while(error.getCause()!=null)error=error.getCause();
        log.log(name,error.toString());
    }

    static Areas read(Object info,int viewPattern)throws Exception{
        if(info==null)return null;
        String mode=stringField(info,"focusAreaMode");
        Object rects=info.getClass().getField("rectInfos").get(info);
        int count=rects==null?0:Array.getLength(rects);
        FocusTarget.Rect coverage=null,spotSize=null,centerByIndex=null,rangeByIndex=null;
        List<int[]> enabled=new ArrayList<int[]>();
        for(int i=0;i<count;i++){
            Object entry=Array.get(rects,i);
            if(entry==null)continue;
            Class<?> type=entry.getClass();
            int index=type.getField("index").getInt(entry);
            FocusTarget.Rect frame=rect(type.getField("rect").get(entry));
            if(frame==null)continue;
            if(i==2)spotSize=frame;
            if(viewPattern==FocusTarget.REVERSED_VIEW)frame=frame.horizontalReverse();
            if(i==1)coverage=frame;
            if(index==1)centerByIndex=frame;
            if(index==0)rangeByIndex=frame;
            if(type.getField("enable").getBoolean(entry))enabled.add(new int[]{index,frame.left,frame.top,frame.right,frame.bottom});
        }
        return new Areas(mode,count,coverage,spotSize,centerByIndex,rangeByIndex,enabled);
    }

    private static String stringField(Object o,String name)throws Exception{
        Object value=o.getClass().getField(name).get(o);
        return value==null?null:value.toString();
    }
    private static FocusTarget.Rect rect(Object o)throws Exception{
        if(o==null)return null;
        Class<?> type=o.getClass();
        return new FocusTarget.Rect(type.getField("left").getInt(o),type.getField("top").getInt(o),
            type.getField("right").getInt(o),type.getField("bottom").getInt(o));
    }
}

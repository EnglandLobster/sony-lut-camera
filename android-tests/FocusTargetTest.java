package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class FocusTargetTest {
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static FocusTarget.Rect rect(int l,int t,int r,int b){return new FocusTarget.Rect(l,t,r,b);}
    private static void edges(FocusTarget target,float l,float t,float r,float b){
        check(target!=null&&target.left(640)==l&&target.top(360)==t&&target.right(640)==r&&target.bottom(360)==b,
            "target rectangle expected "+l+","+t+","+r+","+b);
    }
    public static final class SonyRect {
        public final int left,top,right,bottom;
        SonyRect(int l,int t,int r,int b){left=l;top=t;right=r;bottom=b;}
    }
    public static final class RectInfo {
        public final int index;
        public final SonyRect rect;
        public final boolean enable=true;
        RectInfo(int index,int l,int t,int r,int b){this.index=index;rect=new SonyRect(l,t,r,b);}
    }
    public static final class AreaInfo {
        public final String focusAreaMode;
        public final RectInfo[] rectInfos;
        AreaInfo(String mode,RectInfo... entries){focusAreaMode=mode;rectInfos=entries;}
    }
    public static final class LensInfo {
        public final String LensType,PhaseShiftSensor;
        LensInfo(String type,String sensor){LensType=type;PhaseShiftSensor=sensor;}
    }
    public static final class CameraEx {
        String sensor;
        AreaInfo multi=new AreaInfo("multi");
        int aspect,calls;
        boolean fail;
        CameraEx(String sensor){this.sensor=sensor;}
        public LensInfo getLensInfo(){return new LensInfo("E-mount",sensor);}
        public AreaInfo[] getFocusAreaInfos(int aspect){
            this.aspect=aspect;calls++;
            if(fail)throw new UnsupportedOperationException("fixture");
            return new AreaInfo[]{
                multi,
                new AreaInfo("center",new RectInfo(0,-1000,-1000,1000,1000),new RectInfo(1,-200,-150,100,150)),
                new AreaInfo("flex-spot",null,new RectInfo(1,-500,-400,500,400),new RectInfo(2,2,2,206,248))};
        }
    }

    private static void geometry() {
        edges(FocusTarget.resolve("center",0,0,null,null,null),-153,-164,147,173);
        edges(FocusTarget.resolve("spot",0,0,rect(-90,-30,70,60),null,rect(-20,-20,20,20)),-90,-30,70,60);
        edges(FocusTarget.resolve("center",0,0,rect(-1200,0,10,10),null,rect(-50,-60,50,60)),-50,-60,50,60);
        for(String mode:Arrays.asList("multi","wide","local","zone",null))
            check(FocusTarget.resolve(mode,0,0,null,null,null)==null,"no idle target for "+mode);
        FocusTarget.Rect bounds=rect(-500,-400,500,400),size=rect(2,2,206,248);
        edges(FocusTarget.resolve("flex-spot-l",100,10,bounds,size,null),-2,-113,202,133);
        edges(FocusTarget.resolve("expand-flex-spot",1000,-1000,bounds,size,null),296,-400,500,-154);
        edges(FocusTarget.resolve("expanded-flex-spot",-900,900,bounds,size,null),-500,154,-296,400);
        FocusTarget fallback=FocusTarget.resolve("flex-spot",0,0,null,null,null);
        check(ViewfinderGeometry.focusCoordinate(0,640,fallback.left(640))==300
            &&ViewfinderGeometry.focusCoordinate(60,360,fallback.top(360))==220,"fallback keeps the old 20-unit half-size over 16:9");
        check(FocusTarget.aspectCode("3:2")==0&&FocusTarget.aspectCode("16:9")==1
            &&FocusTarget.aspectCode("4:3")==-1&&FocusTarget.aspectCode(null)==-1,"Sony aspect codes");
    }

    private static void reflectionAndJournal()throws Exception{
        final List<String> logged=new ArrayList<String>();
        FocusControls.Log log=new FocusControls.Log(){public void log(String name,String detail){logged.add(name+" "+detail);}};
        CameraEx ex=new CameraEx("other");
        ManualExposureTest.Camera camera=new ManualExposureTest.Camera("program-auto");
        camera.values.put("focus-area-type","center");
        FocusControls focus=new FocusControls(camera,log,new FocusCameraInfo(ex,log),1,FocusTarget.NORMAL_VIEW);
        focus.open(new FocusControls.Memory());
        check(ex.aspect==1&&ex.calls==1,"asked Sony for 16:9 on open");
        edges(focus.target(),-200,-150,100,150);
        focus.viewPattern(FocusTarget.REVERSED_VIEW);
        edges(focus.target(),-100,-150,200,150);
        focus.setArea("flex-spot");
        check(ex.calls==3,"queried after switch");
        focus.beginPoint();focus.movePoint(1,1);focus.confirmPoint();
        check(ex.calls==4&&logged.contains("focus_area area=flex-spot x=100 y=100"),"verified and logged point update");
        edges(focus.target(),-2,-23,202,223);
        focus.setArea("center");
        ex.fail=true;
        AreaInfo notice=new AreaInfo("center",new RectInfo(1,-55,-65,45,65),new RectInfo(7,-1000,-1000,1000,1000));
        FocusCameraInfo.Areas frames=FocusCameraInfo.read(notice,FocusTarget.NORMAL_VIEW);
        focus.areasChanged(frames);focus.areasChanged(frames);
        edges(focus.target(),-45,-65,55,65);
        check(ex.calls==7,"notifications also query Sony");
        int errors=0;for(String line:logged)if(line.startsWith("focus_target_unavailable"))errors++;
        check(errors==1,"reflection failure logged once");
        FocusControls unavailable=new FocusControls(camera,log,new FocusCameraInfo(new Object(),log),0,FocusTarget.NORMAL_VIEW);
        unavailable.open(new FocusControls.Memory());
        edges(unavailable.target(),-153,-164,147,173);

        logged.clear();
        FocusJournal journal=new FocusJournal(log);
        journal.areas(frames);journal.areas(frames);
        journal.start(1000);journal.done(FocusFeedback.LOCK,new int[]{1},1123);
        journal.done(FocusFeedback.CONTINUOUS,null,1200);journal.done(FocusFeedback.CONTINUOUS,null,1210);
        check(logged.size()==4&&logged.get(0).contains("mode=center count=2")
            &&logged.get(2).equals("af_done status=1 index=[1] ms=123"),"CAP journal timing, indexes, and mode/AF-C throttling: "+logged);
        for(int i=0;i<100;i++)journal.done(FocusFeedback.CLEAR,null,2000+i);
        check(logged.size()==41,"40 AF records and a compact area summary");
    }

    private static void sensorGroups()throws Exception{
        String advertised="multi,center,flex-spot,local,spot,wide";
        String[] models={"ILCE-7","ILCE-7M2","ILCE-7RM2","ILCE-7SM2","NEX-6"};
        String[] sensors={"other","Unknown",null,"other",null};
        for(int i=0;i<models.length;i++){
            ManualExposureTest.Camera camera=new ManualExposureTest.Camera("program-auto");
            camera.values.put("focus-area-type-values",advertised);
            camera.values.put("focus-area-type","flex-spot");
            camera.rejectAreas.add("wide");camera.rejectAreas.add("local");
            FocusControls controls=new FocusControls(camera,null,new FocusCameraInfo(new CameraEx(sensors[i]),null),0,4);
            controls.open(new FocusControls.Memory());
            check(controls.areas().equals(Arrays.asList("multi","center","flex-spot")),models[i]+" native lens group");
            for(String area:controls.areas())controls.setArea(area);
        }
        for(String sensor:Arrays.asList("15Points","AF 19 points")){
            ManualExposureTest.Camera camera=new ManualExposureTest.Camera("program-auto");
            camera.values.put("focus-area-type-values",advertised);
            camera.values.put("focus-area-type","wide");
            FocusControls controls=new FocusControls(camera,null,new FocusCameraInfo(new CameraEx(sensor),null),0,4);
            controls.open(new FocusControls.Memory());
            check(controls.areas().equals(Arrays.asList("wide","spot","local"))&&!controls.pointAvailable(),sensor+" phase group");
            for(String area:controls.areas())controls.setArea(area);
            check("中间".equals(FocusControls.areaLabel("spot")),"phase center label");
        }
    }

    /** Multi (广域) idle outline, Sony AFMulti: index 0 with face off only. */
    private static void multiRange()throws Exception{
        FocusTarget.Rect range=rect(-800,-600,700,600);
        edges(FocusTarget.resolve("multi",0,0,null,null,null,range,false),-800,-600,700,600);
        check(FocusTarget.resolve("multi",0,0,null,null,null,range,false).range(),"multi outline is a range layer");
        check(FocusTarget.resolve("multi",0,0,null,null,null,range,true)==null,"face=auto hides the outline");
        check(FocusTarget.resolve("multi",0,0,null,null,null,null,false)==null,"no index 0: no made-up box");
        check(FocusTarget.resolve("multi",0,0,null,null,null,rect(-1200,-600,700,600),false)==null,"index 0 outside frame space");
        check(FocusTarget.resolve("multi",0,0,null,null,null,rect(10,10,10,10),false)==null,"empty index 0");
        check(!FocusTarget.resolve("center",0,0,null,null,null,range,false).range(),"centre stays a focus target");

        CameraEx ex=new CameraEx("other");
        ex.multi=new AreaInfo("multi",new RectInfo(0,-800,-600,700,600),new RectInfo(3,-100,-100,100,100));
        ManualExposureTest.Camera camera=new ManualExposureTest.Camera("program-auto");
        camera.values.put("focus-area-type","multi");
        camera.values.put("focus-area-type-values","multi,center,flex-spot");
        camera.values.put("face-detection-mode","off");camera.values.put("face-detection-mode-values","off,auto");
        FocusControls focus=new FocusControls(camera,null,new FocusCameraInfo(ex,null),0,FocusTarget.NORMAL_VIEW);
        focus.open(new FocusControls.Memory());
        FocusTarget target=focus.target();
        edges(target,-800,-600,700,600);check(target.range(),"multi face=off: white range layer");
        focus.viewPattern(FocusTarget.REVERSED_VIEW);
        edges(focus.target(),-700,-600,800,600);
        focus.setFace(true);
        check(focus.target()==null,"multi face=auto: hidden like Sony");
        focus.setFace(false);
        ex.multi=new AreaInfo("multi",new RectInfo(3,-100,-100,100,100));
        focus.viewPattern(FocusTarget.NORMAL_VIEW);
        check(focus.target()==null,"multi without index 0: nothing drawn");
    }

    /** Flipped monitor: query and notification give the same target. */
    private static void reversedView()throws Exception{
        CameraEx ex=new CameraEx("other");
        ManualExposureTest.Camera camera=new ManualExposureTest.Camera("program-auto");
        camera.values.put("focus-area-type","center");
        FocusControls focus=new FocusControls(camera,null,new FocusCameraInfo(ex,null),0,FocusTarget.REVERSED_VIEW);
        focus.open(new FocusControls.Memory());
        edges(focus.target(),-100,-150,200,150);
        ex.fail=true;focus.viewPattern(FocusTarget.NORMAL_VIEW);focus.viewPattern(FocusTarget.REVERSED_VIEW);
        // Sony's FocusAreaListener delivers NORMAL_VIEW rectangles.
        AreaInfo notice=new AreaInfo("center",new RectInfo(1,-200,-150,100,150),new RectInfo(4,300,-50,500,150));
        FocusCameraInfo.Areas raw=FocusCameraInfo.read(notice,FocusTarget.NORMAL_VIEW);
        focus.areasChanged(raw);
        edges(focus.target(),-100,-150,200,150);
        check(focus.frames().get(1)[1]==300,"frames stay raw for FocusFeedback");
        FocusCameraInfo.Areas shown=raw.inView(FocusTarget.REVERSED_VIEW);
        FocusCameraInfo.Areas direct=FocusCameraInfo.read(notice,FocusTarget.REVERSED_VIEW);
        check(shown.enabled.get(1)[1]==-500&&shown.enabled.get(1)[3]==-300&&direct.enabled.get(1)[1]==-500
            &&shown.centerByIndex.left==direct.centerByIndex.left&&raw.inView(FocusTarget.NORMAL_VIEW)==raw,"one mirror rule for both sources");
        FocusFeedback feedback=new FocusFeedback();feedback.viewPattern(FocusTarget.REVERSED_VIEW);
        feedback.areas("multi",raw.enabled);feedback.start();feedback.done(FocusFeedback.LOCK,new int[]{4});
        int[] green=feedback.lockedFrames().get(0);
        check(green[0]==shown.enabled.get(1)[1]&&green[2]==shown.enabled.get(1)[3],"green frame and target mirror identically");
    }

    /** CONTRAST / PHASE / UNKNOWN. */
    private static void sensorTriState()throws Exception{
        check(new FocusCameraInfo.Lens(null,"15Points").sensor()==FocusCameraInfo.Sensor.PHASE
            &&new FocusCameraInfo.Lens(null,"AF 19 points").sensor()==FocusCameraInfo.Sensor.PHASE
            &&new FocusCameraInfo.Lens(null,"other").sensor()==FocusCameraInfo.Sensor.CONTRAST
            &&new FocusCameraInfo.Lens(null,"Unknown").sensor()==FocusCameraInfo.Sensor.UNKNOWN
            &&new FocusCameraInfo.Lens(null,null).sensor()==FocusCameraInfo.Sensor.UNKNOWN,"three sensor states");
        String advertised="multi,center,flex-spot,local,spot,wide";
        check(FocusControls.areaValues(advertised,FocusCameraInfo.Sensor.UNKNOWN,"wide").equals(Arrays.asList("wide","spot","local")),"unknown + phase area");
        check(FocusControls.areaValues(advertised,FocusCameraInfo.Sensor.UNKNOWN,"center").equals(Arrays.asList("multi","center","flex-spot")),"unknown + contrast area");
        check(FocusControls.areaValues(advertised+",zone",FocusCameraInfo.Sensor.UNKNOWN,"zone").equals(Arrays.asList("zone")),"unknown + other area: keep only it");
        check(FocusControls.areaValues(advertised,FocusCameraInfo.Sensor.UNKNOWN,null).isEmpty(),"unknown + no area: offer nothing");
        check(FocusControls.areaValues(advertised,FocusCameraInfo.Sensor.CONTRAST,"wide").equals(Arrays.asList("multi","center","flex-spot")),"contrast never offers phase areas");
        // A lens change (adapter with a phase sensor) refreshes the group.
        CameraEx ex=new CameraEx(null);
        ManualExposureTest.Camera camera=new ManualExposureTest.Camera("program-auto");
        camera.values.put("focus-area-type-values",advertised);camera.values.put("focus-area-type","zone");
        final List<String> logged=new ArrayList<String>();
        FocusControls.Log log=new FocusControls.Log(){public void log(String name,String detail){logged.add(name+" "+detail);}};
        FocusControls controls=new FocusControls(camera,log,new FocusCameraInfo(ex,log),0,4);
        controls.open(new FocusControls.Memory());
        check(controls.areas().isEmpty()&&controls.area().equals("zone"),"unknown sensor keeps the camera's own area");
        ex.sensor="15Points";camera.values.put("focus-area-type","wide");
        controls.refreshSensor();
        check(controls.areas().equals(Arrays.asList("wide","spot","local"))&&controls.area().equals("wide"),"lens change refreshes: "+controls.areas());
        boolean seen=false;for(String l:logged)seen|=l.startsWith("focus_sensor_changed")&&l.contains("sensor=PHASE");
        check(seen,"sensor change logged");
        int before=logged.size();controls.refreshSensor();check(logged.size()==before,"no change, no log");
    }

    public static void main(String[] args)throws Exception{I18n.force("zh");
        geometry();
        multiRange();
        reversedView();
        sensorTriState();
        reflectionAndJournal();
        sensorGroups();
        zoneAreas();
        System.out.println("FocusTargetTest passed: geometry, reflection, sensor groups and AF diagnostics");
    }

    /** beta.6 "区 disappeared": the old 区 was "local", the LA-EA phase
     * sensor's Local point, refused with E-mount optics. Real zone values
     * (semi-multi / semiwide) join their sensor group when advertised. */
    private static void zoneAreas()throws Exception{
        String logged="multi,center,flex-spot,local,spot,wide";
        check(FocusControls.areaValues(logged,FocusCameraInfo.Sensor.CONTRAST,"multi").equals(Arrays.asList("multi","center","flex-spot")),"logged bodies: no 区 to offer");
        check(FocusControls.areaValues(logged+",semi-multi,semiwide",FocusCameraInfo.Sensor.CONTRAST,"multi").equals(Arrays.asList("multi","semi-multi","center","flex-spot")),"semi-multi is the imager's 区");
        check(FocusControls.areaValues(logged+",semi-multi,semiwide",FocusCameraInfo.Sensor.PHASE,"wide").equals(Arrays.asList("wide","semiwide","spot","local")),"semiwide is the phase sensor's 区");
        check(FocusControls.areaValues(logged+",semi-multi",FocusCameraInfo.Sensor.UNKNOWN,"semi-multi").equals(Arrays.asList("multi","semi-multi","center","flex-spot")),"unknown sensor in 区 resolves to the imager group");
        check("局部".equals(FocusControls.areaLabel("local"))&&"区".equals(FocusControls.areaLabel("semi-multi"))&&"区".equals(FocusControls.areaLabel("semiwide")),"labels");
        check(FocusTarget.resolve("semi-multi",0,0,null,null,null)==null,"no made-up idle frame for 区");
        // A refused 区 leaves the list and the session follows the camera's real area.
        ManualExposureTest.Camera camera=new ManualExposureTest.Camera("program-auto");
        camera.values.put("focus-area-type-values",logged+",semi-multi");camera.values.put("focus-area-type","center");
        camera.rejectAreas.add("semi-multi");
        FocusControls controls=new FocusControls(camera,null,new FocusCameraInfo(new CameraEx("other"),null),0,4);
        controls.open(new FocusControls.Memory());
        camera.values.put("focus-area-type","multi"); // the refused write moved the body
        String error=null;try{controls.setArea("semi-multi");}catch(java.io.IOException e){error=e.getMessage();}
        check(error!=null&&error.contains("「区」")&&!controls.areas().contains("semi-multi")&&controls.area().equals("multi"),"refused 区 dropped, area follows camera: "+controls.area()+" "+controls.areas());
        controls.setArea("center");check(camera.values.get("focus-area-type").equals("center"),"other areas still work");
    }
}

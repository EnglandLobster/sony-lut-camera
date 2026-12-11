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
        final String sensor;
        int aspect,calls;
        boolean fail;
        CameraEx(String sensor){this.sensor=sensor;}
        public LensInfo getLensInfo(){return new LensInfo("E-mount",sensor);}
        public AreaInfo[] getFocusAreaInfos(int aspect){
            this.aspect=aspect;calls++;
            if(fail)throw new UnsupportedOperationException("fixture");
            return new AreaInfo[]{
                new AreaInfo("multi"),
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

    public static void main(String[] args)throws Exception{
        geometry();
        reflectionAndJournal();
        sensorGroups();
        System.out.println("FocusTargetTest passed: geometry, reflection, sensor groups and AF diagnostics");
    }
}

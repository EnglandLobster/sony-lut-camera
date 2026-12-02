package io.github.englandlobster.lutcamera;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public final class ViewfinderControlsTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    static final ControlLayout.Input D1=ControlLayout.Input.DIAL1,D2=ControlLayout.Input.DIAL2,WHEEL=ControlLayout.Input.WHEEL,RING=ControlLayout.Input.RING;
    static final ControlLayout.Action AP=ControlLayout.Action.APERTURE,SH=ControlLayout.Action.SHUTTER,EV=ControlLayout.Action.EV,ISO=ControlLayout.Action.ISO;
    static final ManualExposure.Mode P=ManualExposure.Mode.P,A=ManualExposure.Mode.A,S=ManualExposure.Mode.S,M=ManualExposure.Mode.M;

    static class Host implements ViewfinderControls.Host {
        int changed,wb,moved,grids,histograms;String hint="";String failure;CompositionGrid grid;Boolean histogram;
        /** The Activity previews at once or after a pause; hold models the pause. */
        ViewfinderControls controls;boolean hold;
        public void selectionMoved(){moved++;if(!hold&&controls!=null)controls.applySelection();}
        public void changed(){changed++;}
        public void hint(String text){hint=text;}
        public void failed(String where,Exception error){failure=where+" "+error;}
        public void whiteBalanceChanged(){wb++;}
        public void gridChanged(CompositionGrid value){grids++;grid=value;}
        public void histogramChanged(boolean enabled){histograms++;histogram=Boolean.valueOf(enabled);}
    }

    public static void main(String[] args)throws Exception{
        // Codes recorded on the A6300 (2026-11-12): top dial 525/526, control wheel 528/529.
        check(ControlLayout.input(525)==D1&&ControlLayout.direction(525)==1&&ControlLayout.direction(526)==-1,"DIAL1");
        check(ControlLayout.input(528)==D2&&ControlLayout.direction(528)==1&&ControlLayout.direction(529)==-1,"DIAL2");
        check(ControlLayout.input(522)==WHEEL&&ControlLayout.input(635)==WHEEL&&ControlLayout.input(648)==RING,"KURU/DIAL3/ring");
        check(ControlLayout.input(530)==null&&!ControlLayout.modeDial(530),"lens attach is not a control");
        check(ControlLayout.modeDial(572)&&ControlLayout.modeDial(624)&&ControlLayout.modeDial(537)&&!ControlLayout.modeDial(552),"PASM dial codes");
        check(ControlLayout.modeDial(680)&&ControlLayout.modeDial(629)&&ControlLayout.dialMode(680)==null&&ControlLayout.dialName(680).equals("HFR"),"HFR and exposure-mode keys consumed");

        // A6300/A6000: the chosen Sony-style table.
        ControlLayout two=new ControlLayout(Arrays.asList(D1,D2));
        check(two.action(P,D1,false)==EV&&two.action(P,D2,false)==EV,"P");
        check(two.action(A,D1,false)==AP&&two.action(A,D2,false)==EV,"A");
        check(two.action(S,D1,false)==SH&&two.action(S,D2,false)==EV,"S");
        check(two.action(M,D1,false)==AP&&two.action(M,D2,false)==SH,"M");
        check(two.hint(M,false).equals("拨轮 光圈 · 控制轮 快门"),two.hint(M,false));
        check(new ControlLayout(Collections.<ControlLayout.Input>emptyList()).action(A,D1,false)==AP,"unknown probe assumes two inputs");
        // A7: front/rear plus control wheel for ISO.
        ControlLayout three=new ControlLayout(Arrays.asList(WHEEL,D2,D1));
        check(three.action(M,D1,false)==AP&&three.action(M,D2,false)==SH&&three.action(M,WHEEL,false)==ISO,"A7 M");
        check(three.action(A,D2,false)==EV&&three.action(P,WHEEL,false)==ISO,"A7 A/P");
        check(three.hint(S,false).equals("前拨轮 快门 · 后拨轮 EV · 控制轮 ISO"),three.hint(S,false));
        // One control: centre switches the shared function.
        ControlLayout one=new ControlLayout(Arrays.asList(D2));
        check(one.action(A,D2,false)==AP&&one.action(A,D2,true)==EV&&one.action(M,D2,true)==SH&&one.action(P,D2,false)==EV,"single input");
        check(one.shared(M)&&!one.shared(P)&&!two.shared(M),"shared only with one input");
        // RX100: ring first, wheel second.
        ControlLayout ring=new ControlLayout(Arrays.asList(D2,RING));
        check(ring.action(A,RING,false)==AP&&ring.action(A,D2,false)==EV,"ring is primary");

        // Key routing over the host camera model.
        ManualExposureTest.Camera cam=new ManualExposureTest.Camera("manual-exposure");cam.values.put("iso-sensitivity","200");
        Map<String,String> before=cam.read();
        ManualExposure exposure=new ManualExposure(cam,null);exposure.open(new ManualExposure.Memory(),true);
        FocusControls focus=new FocusControls(cam,null);focus.open(new FocusControls.Memory());
        check(focus.areas().equals(Arrays.asList("multi","center","flex-spot","local")),"internal AF areas hidden, zone alias merged: "+focus.areas());
        check(FocusControls.areaLabel("local").equals("区"),"local is the zone area");
        Host host=new Host();
        ViewfinderControls v=new ViewfinderControls(exposure,focus,two,true,host);host.controls=v;
        v.rotate(D1,1);check(cam.values.get("aperture").equals("630"),"top dial aperture in M");
        v.rotate(D2,-1);check(cam.shutter().equals("1/60"),"wheel shutter in M");
        check(v.modeLabel().equals("M")&&v.isoText(0).equals("ISO 200"),"HUD mode/ISO");
        // ISO list: ▶ opens at the current value, ▼ previews each row on the
        // camera, centre keeps it.
        check(v.press(UiKeyActions.RIGHT)&&v.panel()==ViewfinderControls.Panel.ISO&&v.rowLabels()[v.selected()].equals("200"),"ISO list");
        check(v.panelHint().contains("实时预览")&&v.panelHint().contains("MENU 取消"),"ISO list hint "+v.panelHint());
        v.press(UiKeyActions.DOWN);
        check(cam.values.get("iso-sensitivity").equals("400")&&v.panelOpen()&&v.isoText(0).equals("ISO 400"),"ISO previewed while moving");
        v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);
        check(cam.values.get("iso-sensitivity").equals("800")&&!v.panelOpen(),"ISO applied");
        // MENU cancels: back to the value the list opened with.
        v.press(UiKeyActions.RIGHT);v.rotate(D2,-10);
        check(v.rowLabels()[v.selected()].equals("AUTO")&&cam.values.get("iso-sensitivity").equals("0"),"dial moves list to AUTO and previews it");
        v.press(UiKeyActions.BACK);check(cam.values.get("iso-sensitivity").equals("800")&&exposure.iso()==800&&!v.panelOpen(),"MENU cancels");
        // Held key: rows pass without a write until input pauses; the pause
        // previews the last row only.
        host.hold=true;int moved=host.moved,writes=cam.writes;
        v.press(UiKeyActions.RIGHT);v.press(UiKeyActions.UP);v.press(UiKeyActions.UP);
        check(host.moved==moved+2&&cam.writes==writes&&cam.values.get("iso-sensitivity").equals("800")&&v.rowLabels()[v.selected()].equals("200"),"held key defers the preview");
        v.applySelection();check(cam.values.get("iso-sensitivity").equals("200"),"pause previews the highlighted row");
        // Centre before the pause still takes the highlighted row; MENU before it writes nothing new.
        v.press(UiKeyActions.UP);v.press(UiKeyActions.OK);
        check(cam.values.get("iso-sensitivity").equals("100")&&!v.panelOpen(),"centre applies a row not yet previewed");
        v.press(UiKeyActions.RIGHT);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.BACK);v.applySelection();
        check(cam.values.get("iso-sensitivity").equals("100")&&!v.panelOpen(),"MENU before the pause keeps the value; a late preview is ignored");
        host.hold=false;
        // A previewed value stays when the shutter closes the list.
        v.press(UiKeyActions.RIGHT);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.DOWN);v.shutter();
        check(cam.values.get("iso-sensitivity").equals("800")&&exposure.iso()==800&&!v.panelOpen(),"shutter keeps the previewed ISO");
        // A row the camera refuses: reported, highlight back on the value in effect.
        v.press(UiKeyActions.RIGHT);cam.ignoreIso=true;v.press(UiKeyActions.DOWN);
        check(host.failure!=null&&host.failure.startsWith("preview_ISO")&&v.rowLabels()[v.selected()].equals("800")&&v.panelOpen(),"refused preview: "+host.failure);
        cam.ignoreIso=false;host.failure=null;v.press(UiKeyActions.BACK);
        check(cam.values.get("iso-sensitivity").equals("800"),"ISO unchanged after refused preview");
        // WB list previews too and rebases the preview baseline on each write.
        v.press(UiKeyActions.LEFT);v.press(UiKeyActions.DOWN);
        check(cam.values.get("whitebalance").equals("daylight")&&host.wb==1&&v.panelOpen(),"WB previewed and baseline rebased");
        v.press(UiKeyActions.DOWN);v.press(UiKeyActions.BACK);
        check(cam.values.get("whitebalance").equals("auto")&&host.wb==3&&!v.panelOpen(),"MENU restores WB and rebases: "+host.wb);
        host.wb=0;v.press(UiKeyActions.LEFT);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);
        check(cam.values.get("whitebalance").equals("daylight")&&host.wb==1,"WB applied and baseline rebased");
        check(v.whiteBalanceText().equals("日光"),"WB label");
        // Settings: AF point, area, face; no mode row with a physical dial.
        v.press(UiKeyActions.DOWN);
        List<String> rows=Arrays.asList(v.rowLabels());
        check(rows.equals(Arrays.asList("移动对焦点","对焦区域","人脸优先","网格线","直方图")),"settings rows "+rows);
        v.press(UiKeyActions.OK);check(v.panel()==ViewfinderControls.Panel.POINT&&v.afEditing(),"enter point editing");
        v.press(UiKeyActions.RIGHT);v.press(UiKeyActions.RIGHT);v.press(UiKeyActions.UP);v.rotate(D2,1);
        check(v.afX()==200&&v.afY()==0&&cam.values.get("focus-area-type").equals("multi"),"local movement only");
        v.press(UiKeyActions.OK);
        check(cam.values.get("focus-area-type").equals("flex-spot")&&cam.values.get("focus-point-x").equals("200")&&!v.panelOpen()&&v.afVisible(),"point committed");
        // A point the camera did not keep: stay in the editor at the request.
        cam.ignorePoint=true;
        v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);
        check(host.failure!=null&&host.failure.contains("对焦点未保存")&&v.panel()==ViewfinderControls.Panel.POINT
            &&v.afEditing()&&v.afY()==100&&cam.values.get("focus-point-y").equals("0"),"refused point keeps editor: "+host.failure);
        cam.ignorePoint=false;host.failure=null;v.press(UiKeyActions.OK);
        check(cam.values.get("focus-point-y").equals("100")&&!v.panelOpen()&&host.failure==null,"retry commits point");
        // Sony's frame edge inside -1000..1000: one axis pinned, the other moved.
        Map<String,String> b=new java.util.HashMap<String,String>(),a=new java.util.HashMap<String,String>();
        b.put("focus-area-type","flex-spot");b.put("focus-point-x","602");b.put("focus-point-y","402");
        a.putAll(b);a.put("focus-point-x","702");
        check(FocusControls.verify("flex-spot",702,502,b,a)==null,"edge-pinned axis accepted");
        check(FocusControls.verify("flex-spot",702,402,b,b)!=null,"unmoved point refused");
        check(FocusControls.verify("flex-spot",1000,402,b,a)==null,"edge rounding accepted");
        // An area the camera refuses leaves the list for this session.
        cam.rejectAreas.add("local");
        v.press(UiKeyActions.DOWN);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.RIGHT);
        check(host.failure!=null&&host.failure.contains("已从列表移除")&&!focus.areas().contains("local")
            &&cam.values.get("focus-area-type").equals("flex-spot")&&v.panel()==ViewfinderControls.Panel.SETTINGS,"refused area removed: "+host.failure);
        host.failure=null;v.press(UiKeyActions.BACK);
        v.press(UiKeyActions.DOWN);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.RIGHT);
        check(cam.values.get("face-detection-mode").equals("auto")&&v.rowValues()[2].equals("开"),"face priority on");
        v.press(UiKeyActions.UP);v.press(UiKeyActions.LEFT);check(cam.values.get("focus-area-type").equals("center"),"area cycles back");
        // Centre opens the row's option list (Sony-style); MENU leaves it unchanged.
        v.press(UiKeyActions.OK);
        check(v.panel()==ViewfinderControls.Panel.CHOICE&&"对焦区域".equals(v.title())
            &&Arrays.asList(v.rowLabels()).equals(Arrays.asList("广域","中间","自由点"))&&v.selected()==1,"area options open at current "+Arrays.asList(v.rowLabels()));
        v.press(UiKeyActions.DOWN);check(v.panelHint().contains("中键确定并移动对焦点")&&cam.values.get("focus-area-type").equals("center"),"moving in the list changes nothing yet");
        v.press(UiKeyActions.BACK);check(v.panel()==ViewfinderControls.Panel.SETTINGS&&cam.values.get("focus-area-type").equals("center")&&v.selected()==1,"MENU leaves the list unchanged");
        v.press(UiKeyActions.OK);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);
        check(cam.values.get("focus-area-type").equals("flex-spot")&&v.panel()==ViewfinderControls.Panel.POINT&&v.afEditing(),"choosing flex-spot goes to the point");
        v.press(UiKeyActions.BACK);check(v.panel()==ViewfinderControls.Panel.SETTINGS&&v.selected()==1,"MENU from the point returns to settings");
        v.press(UiKeyActions.OK);v.press(UiKeyActions.UP);v.press(UiKeyActions.OK);
        check(cam.values.get("focus-area-type").equals("center")&&v.panel()==ViewfinderControls.Panel.SETTINGS,"centre chosen, back in settings");
        check(v.panelHint().contains("中键选择")&&v.panelHint().contains("快速切换"),"settings hint "+v.panelHint());
        // Face priority through its list.
        v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);
        check(Arrays.asList(v.rowLabels()).equals(Arrays.asList("关","开"))&&v.selected()==1,"face options");
        v.press(UiKeyActions.UP);v.press(UiKeyActions.OK);check(cam.values.get("face-detection-mode").equals("off"),"face off from list");
        v.press(UiKeyActions.OK);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);check(cam.values.get("face-detection-mode").equals("auto"),"face on from list");
        // Composition grid: off by default; ←→ cycles, centre opens the list.
        v.press(UiKeyActions.DOWN);
        check(v.rowLabels()[v.selected()].equals("网格线")&&v.rowValues()[v.selected()].equals("关")&&v.grid()==CompositionGrid.OFF,"grid row off");
        v.press(UiKeyActions.RIGHT);check(v.grid()==CompositionGrid.THIRDS&&host.grid==CompositionGrid.THIRDS&&v.rowValues()[3].equals("九宫格"),"grid quick change");
        v.press(UiKeyActions.LEFT);v.press(UiKeyActions.LEFT);check(v.grid()==CompositionGrid.CENTER&&host.grids==3,"grid wraps backwards");
        v.press(UiKeyActions.OK);
        check(v.panel()==ViewfinderControls.Panel.CHOICE&&"网格线".equals(v.title())
            &&Arrays.asList(v.rowLabels()).equals(Arrays.asList("关","九宫格","九宫格＋对角线","方形网格","中心十字"))&&v.selected()==4,"grid options "+Arrays.asList(v.rowLabels()));
        v.press(UiKeyActions.UP);v.press(UiKeyActions.BACK);check(v.grid()==CompositionGrid.CENTER&&host.grids==3,"MENU leaves grid unchanged");
        v.press(UiKeyActions.OK);v.press(UiKeyActions.UP);v.press(UiKeyActions.UP);v.press(UiKeyActions.OK);
        check(v.grid()==CompositionGrid.THIRDS_DIAGONAL&&host.grid==CompositionGrid.THIRDS_DIAGONAL&&v.panel()==ViewfinderControls.Panel.SETTINGS,"grid chosen from list");
        // Histogram: on by default; ←→ toggles, centre opens 关/开.
        v.press(UiKeyActions.DOWN);
        check(v.rowLabels()[v.selected()].equals("直方图")&&v.rowValues()[v.selected()].equals("开")&&v.histogram(),"histogram row on by default");
        v.press(UiKeyActions.RIGHT);check(!v.histogram()&&Boolean.FALSE.equals(host.histogram)&&v.rowValues()[4].equals("关"),"histogram quick off");
        v.press(UiKeyActions.LEFT);check(v.histogram()&&host.histograms==2,"histogram quick on");
        v.press(UiKeyActions.OK);
        check(v.panel()==ViewfinderControls.Panel.CHOICE&&"直方图".equals(v.title())
            &&Arrays.asList(v.rowLabels()).equals(Arrays.asList("关","开"))&&v.selected()==1,"histogram options "+Arrays.asList(v.rowLabels()));
        v.press(UiKeyActions.UP);v.press(UiKeyActions.BACK);check(v.histogram()&&host.histograms==2,"MENU leaves histogram unchanged");
        v.press(UiKeyActions.OK);v.press(UiKeyActions.UP);v.press(UiKeyActions.OK);
        check(!v.histogram()&&Boolean.FALSE.equals(host.histogram)&&v.panel()==ViewfinderControls.Panel.SETTINGS&&v.selected()==4,"histogram off from list");
        v.press(UiKeyActions.OK);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);check(v.histogram()&&host.histograms==4,"histogram on from list");
        v.press(UiKeyActions.BACK);check(!v.panelOpen()&&v.grid()==CompositionGrid.THIRDS_DIAGONAL,"grid stays after closing");
        check(v.hint().endsWith("↓ 设置"),"live hint "+v.hint());
        // Centre resets EV only where it applies; shutter closes lists.
        v.press(UiKeyActions.RIGHT);v.shutter();check(!v.panelOpen(),"shutter closes list");
        check(host.failure==null,"no failures: "+host.failure);
        // Dial move followed through the controls.
        cam.dial("aperture-priority");v.dialChanged(-1);check(v.modeLabel().equals("A")&&host.hint.startsWith("A 光圈优先"),"dial hint "+host.hint);
        // A6300: Sony leaves scene-mode alone; the dial position (539=A, 538=S) drives it.
        v.dialChanged(538);check(v.modeLabel().equals("S")&&cam.values.get("scene-mode").equals("shutter-speed"),"dial position S written");
        v.dialChanged(535);check(v.modeLabel().equals("P")&&host.hint.contains("AUTO"),"AUTO position runs as P: "+host.hint);
        v.dialChanged(539);check(v.modeLabel().equals("A")&&cam.values.get("scene-mode").equals("aperture-priority"),"back to A");
        v.rotate(D2,3);check(v.compensationText().equals("+1.0 EV"),"wheel EV in A");
        v.press(UiKeyActions.OK);check(v.compensationText().equals("+0.0 EV"),"centre resets EV");
        FocusControls.Memory fm=FocusControls.Memory.decode(focus.memory().encode());
        check("center".equals(fm.area)&&"auto".equals(fm.face),"focus memory "+focus.memory().encode());
        focus.close();exposure.close();
        check(cam.values.get("focus-area-type").equals("multi")&&cam.values.get("focus-point-x").equals("0")&&cam.values.get("focus-point-y").equals("0")
            &&cam.values.get("face-detection-mode").equals("off")
            &&cam.values.get("iso-sensitivity").equals("200")&&cam.values.get("whitebalance").equals("auto"),"focus and exposure restored");

        // Sony switching to flex-spot drops the point of the same write: the
        // area is kept and stays in the list; the next point commit works.
        ManualExposureTest.Camera lag=new ManualExposureTest.Camera("program-auto");lag.dropPointOnAreaChange=true;
        FocusControls.Memory remembered=new FocusControls.Memory();remembered.area="flex-spot";remembered.x=400;remembered.y=200;
        FocusControls lf=new FocusControls(lag,null);lf.open(remembered);
        check(lf.area().equals("flex-spot")&&lf.areas().contains("flex-spot")&&lag.values.get("focus-area-type").equals("flex-spot"),"lagging point keeps area: "+lf.state());
        lf.beginPoint();lf.movePoint(1,0);lf.confirmPoint();
        check(lag.values.get("focus-point-x").equals("100"),"point commits inside flex-spot "+lag.values.get("focus-point-x"));
        lf.close();check(lag.values.get("focus-area-type").equals("multi")&&lag.values.get("focus-point-x").equals("0"),"lag restore");

        // A remembered flex point in an area the camera refuses is not kept.
        ManualExposureTest.Camera noFlex=new ManualExposureTest.Camera("program-auto");noFlex.rejectAreas.add("flex-spot");
        noFlex.values.put("focus-point-x","300");noFlex.values.put("focus-point-y","-200");
        FocusControls.Memory far=new FocusControls.Memory();far.area="flex-spot";far.x=800;far.y=800;
        FocusControls nf=new FocusControls(noFlex,null);nf.open(far);
        check(nf.x()==300&&nf.y()==-200&&nf.memory().x==300&&!nf.areas().contains("flex-spot"),"refused area keeps the camera point: "+nf.state());
        nf.close();

        // No dial: mode row present and selects P/A/S/M.
        ManualExposureTest.Camera nodial=new ManualExposureTest.Camera("program-auto");
        ManualExposure ne=new ManualExposure(nodial,null);ne.open(new ManualExposure.Memory(),false);
        ViewfinderControls nv=new ViewfinderControls(ne,null,one,false,new Host());
        nv.press(UiKeyActions.DOWN);check(Arrays.asList(nv.rowLabels()).equals(Arrays.asList("曝光模式","网格线","直方图")),"mode, grid and histogram rows");
        nv.press(UiKeyActions.RIGHT);check(nodial.values.get("scene-mode").equals("aperture-priority"),"mode row selects A");
        nv.press(UiKeyActions.OK);check(Arrays.asList(nv.rowLabels()).equals(Arrays.asList("P 程序自动","A 光圈优先","S 快门优先","M 手动曝光"))&&nv.selected()==1,"mode options");
        nv.press(UiKeyActions.DOWN);nv.press(UiKeyActions.DOWN);nv.press(UiKeyActions.OK);check(nodial.values.get("scene-mode").equals("manual-exposure"),"M from list");
        nv.press(UiKeyActions.OK);nv.press(UiKeyActions.UP);nv.press(UiKeyActions.UP);nv.press(UiKeyActions.OK);check(nodial.values.get("scene-mode").equals("aperture-priority"),"A from list");
        nv.press(UiKeyActions.BACK);nv.rotate(D2,2);check(nodial.values.get("aperture").equals("710"),"single input aperture");
        nv.press(UiKeyActions.OK);nv.rotate(D2,1);check(ne.compensationLabel().equals("+0.3 EV"),"centre switches to EV");
        ne.close();check(nodial.values.get("scene-mode").equals("program-auto"),"app mode restored");
        // Grid without focus controls on a dial body: the list still opens.
        ManualExposureTest.Camera bare=new ManualExposureTest.Camera("program-auto");
        ManualExposure be=new ManualExposure(bare,null);be.open(new ManualExposure.Memory(),true);
        Host bh=new Host();ViewfinderControls bv=new ViewfinderControls(be,null,two,true,bh);
        bv.grid(CompositionGrid.decode("square"));bv.histogram(HistogramGate.decode("off"));
        bv.press(UiKeyActions.DOWN);check(Arrays.asList(bv.rowLabels()).equals(Arrays.asList("网格线","直方图"))&&bv.rowValues()[0].equals("方形网格")
            &&bv.rowValues()[1].equals("关"),"grid and histogram only, remembered values");
        bv.press(UiKeyActions.RIGHT);check(bv.grid()==CompositionGrid.CENTER&&bh.grids==1,"grid without focus");
        be.close();
        // Stored values: unknown or missing falls back to off; lines stay in the frame.
        check(CompositionGrid.decode(null)==CompositionGrid.OFF&&CompositionGrid.decode("golden")==CompositionGrid.OFF,"grid decode fallback");
        for(CompositionGrid g:CompositionGrid.values()){
            check(CompositionGrid.decode(g.key)==g,"grid key "+g);
            for(float[] l:g.lines())for(float x:l)check(l.length==4&&x>=0&&x<=1,"grid line in frame "+g);
        }
        check(CompositionGrid.OFF.lines().length==0&&CompositionGrid.THIRDS.lines().length==4&&CompositionGrid.THIRDS_DIAGONAL.lines().length==6
            &&CompositionGrid.SQUARE.lines().length==8&&CompositionGrid.CENTER.lines().length==2,"grid line counts");
        float[][] sq=CompositionGrid.SQUARE.lines();
        check(Math.abs((sq[1][0]-sq[0][0])*3-(sq[6][1]-sq[5][1])*2)<1e-5,"square cells are square on 3:2");
        check(UiKeyActions.exit(595,0)&&UiKeyActions.exit(0,595),"trash key by key or scan code");
        check(!UiKeyActions.exit(514,514)&&!UiKeyActions.exit(207,207)&&!UiKeyActions.exit(232,232),"MENU, PLAY and centre do not exit");
        System.out.println("ViewfinderControlsTest passed: Sony dial codes, layouts, lists, live ISO/WB preview, AF point, face priority, dial follow, memory, composition grid, trash-key exit");
    }
}

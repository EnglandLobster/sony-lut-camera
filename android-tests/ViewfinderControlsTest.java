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
        public void kelvinMoved(){changed();}
        int changed,moved,soon,settled,grids,histograms,dialCheckpoints;String hint="";String failure;CompositionGrid grid;Boolean histogram;
        /** The Activity's looper: 1 = flush after the input pause, 2 = flush
         * after the next frame, 0 = nothing scheduled. Without hold every key
         * is followed by a pause (the write runs before the next key). */
        ViewfinderControls controls;boolean hold;int scheduled;
        public void selectionMoved(){moved++;scheduled=1;if(!hold)idle();}
        public void writeSoon(){soon++;scheduled=2;if(!hold)idle();}
        public void writeSettled(){settled++;scheduled=0;}
        public void evDialSettled(){dialCheckpoints++;}
        /** The scheduled flush runs (input paused / frame drawn). */
        void idle(){if(scheduled!=0&&controls!=null){scheduled=0;controls.flush();}}
        public void changed(){changed++;}
        public void hint(String text){hint=text;}
        public void failed(String where,Exception error){failure=where+" "+error;}
        public void gridChanged(CompositionGrid value){grids++;grid=value;}
        public void histogramChanged(boolean enabled){histograms++;histogram=Boolean.valueOf(enabled);}
        boolean magnifier;int magnified;
        public boolean magnifierAvailable(){return magnifier;}
        public void magnify(){check(!controls.panelOpen(),"the list closes first");magnified++;}
    }

    private static void modeSelectionAndFn()throws Exception{
        ManualExposureTest.Camera camera=new ManualExposureTest.Camera(ManualExposure.SCENE_P);
        // Keep main's P/A/M model even when firmware only lists P and S.
        camera.values.put("scene-mode-values","program-auto,shutter-speed");
        ManualExposure exposure=new ManualExposure(camera,null);
        exposure.open(new ManualExposure.Memory(),false);
        Host host=new Host();
        ViewfinderControls controls=new ViewfinderControls(exposure,null,new ControlLayout(Arrays.asList(D1,D2)),false,host);
        host.controls=controls;
        check(UiKeyActions.fn(0,520)&&UiKeyActions.fn(520,0)&&!UiKeyActions.fn(0,514),"Fn key and scan recognition");
        check(controls.press(UiKeyActions.FN)&&controls.panel()==ViewfinderControls.Panel.SETTINGS,"Fn opens settings in live view");
        check(!controls.press(UiKeyActions.FN)&&controls.panelOpen(),"Fn is not a panel action");
        controls.press(UiKeyActions.DOWN);controls.press(UiKeyActions.OK);
        check(controls.panel()==ViewfinderControls.Panel.CHOICE&&controls.rowLabels().length==4,"all P/A/S/M modes remain selectable");
        controls.physicalDialDetected();
        check(controls.panel()==ViewfinderControls.Panel.SETTINGS&&!Arrays.asList(controls.rowLabels()).contains("曝光模式"),
            "physical dial closes the software mode choice and removes its row");
        controls.dialChanged(539);
        check(exposure.mode()==A,"the physical position wins with a selector formerly open");
        check(controls.press(UiKeyActions.BACK)&&!controls.panelOpen(),"MENU closes the settings panel");
        check(!controls.press(UiKeyActions.BACK),"MENU in live view falls through to Activity exit");
        check(controls.press(UiKeyActions.DOWN)&&controls.panel()==ViewfinderControls.Panel.SETTINGS,"down still opens settings");
        controls.press(UiKeyActions.BACK);
        check(controls.press(UiKeyActions.LEFT)&&controls.panel()==ViewfinderControls.Panel.WB,"left still opens WB");
        controls.press(UiKeyActions.BACK);
        check(controls.press(UiKeyActions.RIGHT)&&controls.panel()==ViewfinderControls.Panel.ISO,"right still opens ISO");
        exposure.close();

        exposure=new ManualExposure(camera,null);
        exposure.open(new ManualExposure.Memory(),false);
        controls=new ViewfinderControls(exposure,null,new ControlLayout(Arrays.asList(D1,D2)),false,host);
        host.controls=controls;
        for(int code=628;code<=631;code++){
            ManualExposure.Mode requested=ControlLayout.selectionMode(code);
            controls.selectMode(requested);
            check(exposure.mode()==requested,"direct mode selection "+code);
        }
        controls.press(UiKeyActions.FN);
        check(Arrays.asList(controls.rowLabels()).contains("曝光模式"),"direct commands never hide the software mode selector");
        exposure.close();
    }

    private static final String EV_PARAM="exposure-compensation";
    private static final class EvCamera extends ManualExposureTest.Camera {
        final java.util.List<String> changes=new java.util.ArrayList<String>();
        int evWrites;
        EvCamera(String scene){super(scene);}
        @Override public void write(Map<String,String> patch){
            if(patch.containsKey(EV_PARAM)){
                check(!ManualExposure.SCENE_M.equals(values.get("scene-mode"))||"0".equals(values.get("iso-sensitivity")),
                    "fixed ISO M must not write EV");
                evWrites++;
                changes.add("ev="+patch.get(EV_PARAM));
            }
            if(patch.containsKey("scene-mode"))changes.add("scene="+patch.get("scene-mode"));
            super.write(patch);
        }
        @Override public void setIso(int iso){changes.add("iso="+iso);super.setIso(iso);}
    }

    private static void physicalEvDial()throws Exception{
        EvCamera camera=new EvCamera(ManualExposure.SCENE_P);
        ManualExposure.Memory memory=new ManualExposure.Memory();memory.ev=7;
        ManualExposure exposure=new ManualExposure(camera,null);
        exposure.open(memory,true,null,Integer.valueOf(-3));
        check(camera.values.get(EV_PARAM).equals("-3")&&exposure.memory().ev==Integer.MIN_VALUE,"entry reads the dial and ignores remembered EV");
        Host host=new Host();host.hold=true;
        ViewfinderControls controls=new ViewfinderControls(exposure,null,new ControlLayout(Arrays.asList(D1,D2)),true,host);
        host.controls=controls;
        int writes=camera.evWrites;
        controls.evDialMoved(2);
        check(exposure.compensationLabel().equals("+0.7 EV")&&host.changed==1&&host.scheduled==1&&camera.evWrites==writes,
            "dial detent redraws immediately and schedules without a driver write");
        controls.evDialMoved(999);
        controls.evDialMoved(-999);
        check(exposure.compensationLabel().equals("-3.0 EV")&&camera.evWrites==writes&&host.dialCheckpoints==0,
            "burst clamps at both ends and stays off the camera and disk");
        host.idle();
        check(camera.evWrites==writes+1&&camera.values.get(EV_PARAM).equals("-9")&&host.dialCheckpoints==1&&!controls.writePending(),
            "one deferred write and one checkpoint per burst");
        check(controls.liveHint().isEmpty()&&!controls.hint().contains("EV"),"locked dial hides software EV hints");
        controls.rotate(D1,1);controls.rotate(D2,1);
        check(host.hint.equals("请使用机身曝光补偿转盘")&&camera.evWrites==writes+1&&!controls.writePending(),
            "nonzero dial locks out both software EV dials");
        host.hint="";
        controls.press(UiKeyActions.OK);
        check(host.hint.equals("请使用机身曝光补偿转盘")&&camera.evWrites==writes+1,"nonzero dial locks out center EV reset");
        controls.evDialMoved(0);host.idle();
        check(camera.values.get(EV_PARAM).equals("0"),"returning to zero resets EV");
        controls.rotate(D1,2);host.idle();
        check(camera.values.get(EV_PARAM).equals("2"),"software EV is available again at zero");
        controls.press(UiKeyActions.OK);host.idle();
        check(camera.values.get(EV_PARAM).equals("0"),"center resets software EV again at zero");
        writes=camera.evWrites;
        controls.rotate(D2,2);controls.evDialMoved(-3);
        check(!controls.selectionPending()&&"-1.0 EV".equals(controls.compensationText())&&camera.evWrites==writes,
            "physical position supersedes a pending rotary target immediately");
        host.idle();
        check(camera.evWrites==writes+1&&"-3".equals(camera.values.get(EV_PARAM)),"only the physical position reaches the driver");

        controls.dialChanged(540);
        exposure.setIso(200);
        writes=camera.evWrites;
        controls.evDialMoved(99);host.idle();
        check(camera.evWrites==writes&&exposure.compensationLabel().equals("EV --"),"fixed ISO M defers EV");
        camera.changes.clear();
        controls.press(UiKeyActions.RIGHT);controls.rotate(D1,-10);
        controls.evDialMoved(8);
        check(camera.evWrites==writes&&camera.values.get("iso-sensitivity").equals("200"),"ISO and EV both wait for the input pause");
        host.idle();
        check(camera.changes.equals(Arrays.asList("iso=0","ev=8"))&&camera.values.get(EV_PARAM).equals("8"),
            "pending Auto ISO goes first, then the newest EV is written once");
        controls.press(UiKeyActions.OK);host.idle();
        exposure.setIso(200);
        controls.evDialMoved(5);host.idle();writes=camera.evWrites;
        controls.dialChanged(537);
        check(camera.evWrites==writes+1&&camera.values.get(EV_PARAM).equals("5"),"dial value applies on return to P");

        NativeSettings.Pending checkpoint=NativeSettings.Pending.decode(
            NativeSettings.encode(exposure.original()),NativeSettings.encode(exposure.left()));
        check(checkpoint.original.get(EV_PARAM).equals("5")&&checkpoint.left.get(EV_PARAM).equals("5"),"ledger records hardware EV as native");
        controls.evDialMoved(-2);
        exposure.close();
        check(camera.values.get(EV_PARAM).equals("-2"),"exit before debounce keeps latest physical EV");

        // Simulate death after the previous checkpoint and before the next pending write.
        camera.values.put(EV_PARAM,"5");
        ManualExposure reopened=new ManualExposure(camera,null);
        reopened.open(memory,true,checkpoint,Integer.valueOf(-2));
        check(camera.values.get(EV_PARAM).equals("-2"),"reopen trusts the new position over the old checkpoint and software memory");
        reopened.close();
        check(camera.values.get(EV_PARAM).equals("-2")&&reopened.original().get(EV_PARAM).equals("-2"),"crash recovery cannot restore stale EV");

        EvCamera fixed=new EvCamera(ManualExposure.SCENE_M);fixed.values.put("iso-sensitivity","200");
        exposure=new ManualExposure(fixed,null);
        exposure.open(memory,true,null,Integer.valueOf(1));
        exposure.followEvDial(-3);
        exposure.close();
        check(fixed.evWrites==0&&exposure.original().get(EV_PARAM).equals("-3"),"exit in fixed ISO M retains dial ownership without writing EV");
    }

    private static void directFocusPoint()throws Exception{
        ManualExposureTest.Camera camera=new ManualExposureTest.Camera(ManualExposure.SCENE_A);
        camera.values.put("focus-area-type","flex-spot-m");
        camera.values.put("focus-area-type-values","multi,center,flex-spot-m,local,spot,wide");
        ManualExposure exposure=new ManualExposure(camera,null);
        exposure.open(new ManualExposure.Memory(),true);
        FocusControls focus=new FocusControls(camera,null);
        focus.open(new FocusControls.Memory());
        Host host=new Host();
        ViewfinderControls two=new ViewfinderControls(exposure,focus,new ControlLayout(Arrays.asList(D1,D2)),true,host);
        check(two.liveHint().equals("● 对焦点 · ↓ EV"),"live hint fits both shortcuts");
        two.press(UiKeyActions.OK);
        check(two.panel()==ViewfinderControls.Panel.POINT&&two.afEditing(),"multi-dial Center OK enters point");
        two.press(UiKeyActions.RIGHT);two.rotate(D2,1);
        check(focus.x()==100&&focus.y()==100&&camera.values.get("focus-point-x").equals("0"),"keys/dials move locally");
        two.press(UiKeyActions.BACK);
        check(two.panel()==ViewfinderControls.Panel.NONE&&focus.x()==0,"MENU cancels to live");
        two.press(UiKeyActions.OK);two.press(UiKeyActions.UP);two.press(UiKeyActions.OK);
        check(!two.panelOpen()&&camera.values.get("focus-point-y").equals("-100"),"Center OK confirms");
        two.press(UiKeyActions.OK);two.rotate(D1,1);two.shutter(true);
        check(!two.panelOpen()&&camera.values.get("focus-point-x").equals("100"),"half-press commits before focus");
        two.press(UiKeyActions.OK);two.rotate(D1,1);two.shutter(false);
        check(!two.panelOpen()&&camera.values.get("focus-point-x").equals("100"),"unwritable half-press drops editor");

        ViewfinderControls one=new ViewfinderControls(exposure,focus,new ControlLayout(Arrays.asList(D2)),true,new Host());
        check(!one.hint().contains("● 对焦点"),"shared dial hint takes precedence");
        one.press(UiKeyActions.OK);one.rotate(D2,1);one.flush();
        check(!one.panelOpen()&&exposure.evTarget()==1,"Center OK still toggles shared dial to EV");
        focus.setArea("center");
        two.press(UiKeyActions.OK);two.flush();
        check(!two.panelOpen()&&exposure.evTarget()==0,"Center OK resets EV outside flex");
    }

    private static void softwareEvRow()throws Exception{
        for(Integer dial:Arrays.asList(null,Integer.valueOf(0))){
            EvCamera camera=new EvCamera(ManualExposure.SCENE_M);
            ManualExposure exposure=new ManualExposure(camera,null);
            exposure.open(new ManualExposure.Memory(),true,null,dial);
            Host host=new Host();host.hold=true;
            ViewfinderControls view=new ViewfinderControls(exposure,null,new ControlLayout(Arrays.asList(D1,D2)),true,host);
            host.controls=view;
            check(view.liveHint().equals("↓ EV"),"M plus Auto ISO advertises EV");
            view.press(UiKeyActions.FN);
            check(view.selected()==0&&"曝光补偿".equals(view.rowLabels()[0]),"M plus Auto ISO opens with EV first");
            int writes=camera.evWrites;
            view.press(UiKeyActions.RIGHT);view.press(UiKeyActions.RIGHT);
            check(camera.evWrites==writes&&host.scheduled==1&&"+0.7 EV".equals(view.rowValues()[view.selected()])
                &&"+0.7 EV".equals(view.compensationText()),"burst updates row and HUD before write");
            host.idle();
            check(camera.evWrites==writes+1&&"2".equals(camera.values.get(EV_PARAM)),"one debounced write");
            view.press(UiKeyActions.LEFT);
            if(dial!=null){
                view.evDialMoved(-3);
                check("由机身转盘控制".equals(view.rowValues()[view.selected()])&&"-1.0 EV".equals(view.compensationText()),"nonzero dial wins over pending software");
                view.press(UiKeyActions.RIGHT);view.press(UiKeyActions.OK);host.idle();
                check(camera.evWrites==writes+2&&"-3".equals(camera.values.get(EV_PARAM)),"read-only row wrote only the physical position");
                view.evDialMoved(0);host.idle();view.press(UiKeyActions.RIGHT);host.idle();
                check("1".equals(camera.values.get(EV_PARAM)),"software EV resumes with dial at zero");
            }else{
                view.press(UiKeyActions.BACK);
                check(camera.evWrites==writes+2&&"1".equals(camera.values.get(EV_PARAM)),"leaving settings settles EV");
            }
            exposure.setIso(200);
            view.closePanel();view.press(UiKeyActions.DOWN);
            check(!Arrays.asList(view.rowLabels()).contains("曝光补偿")&&view.liveHint().isEmpty(),"fixed ISO M hides software EV");
            view.press(UiKeyActions.BACK);view.press(UiKeyActions.OK);
            check(host.failure==null&&"1".equals(camera.values.get(EV_PARAM)),"fixed ISO M skips the live EV reset");
        }
    }

    private static void rotaryEv()throws Exception{
        EvCamera camera=new EvCamera(ManualExposure.SCENE_P);
        ManualExposure exposure=new ManualExposure(camera,null);
        exposure.open(new ManualExposure.Memory(),true);
        FocusControls focus=new FocusControls(camera,null);focus.open(new FocusControls.Memory());
        Host host=new Host();host.hold=true;
        ViewfinderControls view=new ViewfinderControls(exposure,focus,new ControlLayout(Arrays.asList(D1,D2)),true,host);
        host.controls=view;

        for(ManualExposure.Mode mode:Arrays.asList(P,A,S)){
            view.selectMode(mode);
            check(view.liveHint().equals("↓ EV")&&view.hint().endsWith("↓ EV"),mode+" advertises the EV shortcut");
            for(int key:new int[]{UiKeyActions.DOWN,UiKeyActions.FN}){
                view.press(key);
                check(view.selected()==0&&"曝光补偿".equals(view.rowLabels()[0]),mode+" opens settings with EV first");
                view.press(UiKeyActions.BACK);
            }
        }

        view.selectMode(P);
        int writes=camera.evWrites,reads=camera.reads,redraws=host.changed,moves=host.moved;
        view.rotate(D1,1);
        check("+0.3 EV".equals(view.compensationText()),"DIAL1 previews the first notch");
        view.rotate(D2,1);
        check("+0.7 EV".equals(view.compensationText()),"DIAL2 builds on the pending target");
        view.rotate(D2,2);
        check("+1.3 EV".equals(view.compensationText())&&host.changed==redraws+3&&host.moved==moves+3
            &&host.scheduled==1&&camera.evWrites==writes&&camera.reads==reads,"each turn redraws and restarts the wait without camera I/O");
        host.idle();
        check(camera.evWrites==++writes&&"4".equals(camera.values.get(EV_PARAM))&&!view.writePending(),"one camera write after the pause");

        view.rotate(D1,-3);view.shutter(true);
        check(camera.evWrites==++writes&&"1".equals(camera.values.get(EV_PARAM))&&host.scheduled==0,"shutter flushes before capture");
        view.rotate(D2,2);redraws=host.changed;view.shutter(false);
        check(camera.evWrites==writes&&host.changed==redraws+1&&"+0.3 EV".equals(view.compensationText())&&host.scheduled==0,
            "an unwritable shutter discards the target and redraws the actual EV");

        view.rotate(D2,2);view.press(UiKeyActions.OK);
        check("+0.0 EV".equals(view.compensationText())&&camera.evWrites==writes,"OK shows zero without applying the intermediate target");
        host.idle();
        check(camera.evWrites==++writes&&"0".equals(camera.values.get(EV_PARAM)),"only the reset reaches the camera");
        view.rotate(D2,-2);view.press(UiKeyActions.OK);host.idle();
        check(camera.evWrites==writes&&!view.writePending(),"OK cancels a pending target when the camera is already at zero");

        camera.changes.clear();
        view.rotate(D1,2);view.dialChanged(539);
        check(camera.changes.size()>=2&&camera.changes.subList(0,2).equals(Arrays.asList("ev=2","scene=aperture-priority")),
            "pending EV reaches the camera before the mode switch");
        writes=camera.evWrites;
        view.rotate(D2,1);view.closePanel(true);view.flushEvOnClose();
        check(camera.evWrites==writes+1&&exposure.memory().ev==3&&!view.writePending()&&host.scheduled==0&&host.failure==null,
            "close saves the last EV target in exposure memory");
        exposure.close();
        check("0".equals(camera.values.get(EV_PARAM)),"native EV is restored after memory is saved");
    }

    public static void main(String[] args)throws Exception{
        modeSelectionAndFn();
        physicalEvDial();
        directFocusPoint();
        softwareEvRow();
        rotaryEv();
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
        check(two.hint(M,false,true).equals("拨轮 光圈 · 控制轮 快门"),two.hint(M,false,true));
        check(new ControlLayout(Collections.<ControlLayout.Input>emptyList()).action(A,D1,false)==AP,"unknown probe assumes two inputs");
        // A7: front/rear plus control wheel for ISO.
        ControlLayout three=new ControlLayout(Arrays.asList(WHEEL,D2,D1));
        check(three.action(M,D1,false)==AP&&three.action(M,D2,false)==SH&&three.action(M,WHEEL,false)==ISO,"A7 M");
        check(three.action(A,D2,false)==EV&&three.action(P,WHEEL,false)==ISO,"A7 A/P");
        check(three.hint(S,false,true).equals("前拨轮 快门 · 后拨轮 EV · 控制轮 ISO"),three.hint(S,false,true));
        // One control: centre switches the shared function.
        ControlLayout one=new ControlLayout(Arrays.asList(D2));
        check(one.action(A,D2,false)==AP&&one.action(A,D2,true)==EV&&one.action(M,D2,true)==SH&&one.action(P,D2,false)==EV,"single input");
        check(one.shared(M)&&!one.shared(P)&&!two.shared(M),"shared only with one input");
        // RX100: ring first, wheel second. A fixed-lens DSC body keeps the
        // ring: its ring function is a camera setting (zoom), not an app dial.
        ControlLayout ring=new ControlLayout(Arrays.asList(D2,RING));
        check(ring.action(A,RING,false)==AP&&ring.action(A,D2,false)==EV,"ring is primary");
        ControlLayout zoomRing=new ControlLayout(Arrays.asList(D2,RING),true);
        check(zoomRing.action(A,RING,false)==ControlLayout.Action.NONE,"the DSC ring stays with the camera");
        check(zoomRing.action(A,D2,false)==AP&&zoomRing.cameraOwns(RING)&&!zoomRing.cameraOwns(D2),"wheel is the exposure input");
        check(zoomRing.hint(A,false,true).equals("拨轮 光圈 · ● 切换"),zoomRing.hint(A,false,true));

        // Key routing over the host camera model.
        ManualExposureTest.Camera cam=new ManualExposureTest.Camera("manual-exposure");cam.values.put("iso-sensitivity","200");
        Map<String,String> before=cam.read();
        ManualExposure exposure=new ManualExposure(cam,null);exposure.open(new ManualExposure.Memory(),true);
        FocusControls focus=new FocusControls(cam,null);focus.open(new FocusControls.Memory());
        check(focus.areas().equals(Arrays.asList("multi","center","flex-spot")),"independent-sensor areas hidden: "+focus.areas());
        check(FocusControls.areaLabel("local").equals("局部")&&FocusControls.areaLabel("semi-multi").equals("区")
            &&FocusControls.areaLabel("semiwide").equals("区"),"local is the phase sensor's Local point; semi-multi/semiwide are 区");
        Host host=new Host();
        ViewfinderControls v=new ViewfinderControls(exposure,focus,two,true,host);host.controls=v;
        v.rotate(D1,1);check(cam.values.get("aperture").equals("630"),"top dial aperture in M");
        v.rotate(D2,-1);check(cam.shutter().equals("1/60"),"wheel shutter in M");
        check(v.modeLabel().equals("M")&&v.isoText(0).equals("ISO 200"),"HUD mode/ISO");
        // ISO list: ▶ opens at the current value, ▼ previews each row on the
        // camera, centre keeps it.
        check(v.press(UiKeyActions.RIGHT)&&v.panel()==ViewfinderControls.Panel.ISO&&v.rowLabels()[v.selected()].equals("200"),"ISO list");
        check(v.panelHint().contains("实时预览")&&v.panelHint().contains("● 确认")&&v.panelHint().contains("MENU 取消")&&!v.panelHint().contains("中键"),"ISO list hint "+v.panelHint());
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
        host.idle();check(cam.values.get("iso-sensitivity").equals("200"),"pause previews the highlighted row");
        // Centre before the pause still takes the highlighted row; MENU before it writes nothing new.
        v.press(UiKeyActions.UP);v.press(UiKeyActions.OK);
        check(cam.values.get("iso-sensitivity").equals("200")&&!v.panelOpen()&&v.isoText(0).equals("ISO 100")&&host.scheduled==2,"centre closes at once, the row follows the frame");
        host.idle();check(cam.values.get("iso-sensitivity").equals("100")&&!v.panelOpen(),"centre applies a row not yet previewed");
        v.press(UiKeyActions.RIGHT);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.BACK);
        check(host.scheduled==0&&!v.writePending(),"MENU drops the pending preview");
        host.idle();
        check(cam.values.get("iso-sensitivity").equals("100")&&!v.panelOpen(),"MENU before the pause keeps the value; a late preview is ignored");
        host.hold=false;
        // A previewed value stays when the shutter closes the list.
        v.press(UiKeyActions.RIGHT);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.DOWN);v.shutter(true);
        check(cam.values.get("iso-sensitivity").equals("800")&&exposure.iso()==800&&!v.panelOpen(),"shutter keeps the previewed ISO");
        // A row the camera refuses: reported, highlight back on the value in effect.
        v.press(UiKeyActions.RIGHT);cam.ignoreIso=true;v.press(UiKeyActions.DOWN);
        check(host.failure!=null&&host.failure.startsWith("preview_ISO")&&v.rowLabels()[v.selected()].equals("800")&&v.panelOpen(),"refused preview: "+host.failure);
        cam.ignoreIso=false;host.failure=null;v.press(UiKeyActions.BACK);
        check(cam.values.get("iso-sensitivity").equals("800"),"ISO unchanged after refused preview");
        // WB list previews too and rebases the preview baseline on each write.
        v.press(UiKeyActions.LEFT);v.press(UiKeyActions.DOWN);
        check(cam.values.get("whitebalance").equals("daylight")&&v.panelOpen(),"WB previewed");
        v.press(UiKeyActions.DOWN);v.press(UiKeyActions.BACK);
        check(cam.values.get("whitebalance").equals("auto")&&!v.panelOpen(),"MENU restores WB");
        v.press(UiKeyActions.LEFT);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);
        check(cam.values.get("whitebalance").equals("daylight"),"WB applied");
        check(v.whiteBalanceText().equals("日光"),"WB label");
        // Settings: AF point, area, face; no mode row with a physical dial.
        v.press(UiKeyActions.DOWN);
        List<String> rows=Arrays.asList(v.rowLabels());
        check(rows.equals(Arrays.asList("移动对焦点","对焦区域","人脸优先","网格线","直方图")),"settings rows "+rows);
        v.press(UiKeyActions.OK);check(v.panel()==ViewfinderControls.Panel.POINT&&v.afEditing(),"enter point editing");
        v.press(UiKeyActions.RIGHT);v.press(UiKeyActions.RIGHT);v.press(UiKeyActions.UP);v.rotate(D2,1);
        check(focus.x()==200&&focus.y()==0&&cam.values.get("focus-area-type").equals("multi"),"local movement only");
        v.press(UiKeyActions.OK);
        check(cam.values.get("focus-area-type").equals("flex-spot")&&cam.values.get("focus-point-x").equals("200")&&!v.panelOpen()&&v.afTarget()!=null,"point committed");
        // A point the camera did not keep: stay in the editor at the request.
        cam.ignorePoint=true;
        v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);
        check(host.failure!=null&&host.failure.contains("对焦点未保存")&&v.panel()==ViewfinderControls.Panel.POINT
            &&v.afEditing()&&focus.y()==100&&cam.values.get("focus-point-y").equals("0"),"refused point keeps editor: "+host.failure);
        cam.ignorePoint=false;host.failure=null;v.press(UiKeyActions.OK);
        check(cam.values.get("focus-point-y").equals("100")&&!v.panelOpen()&&host.failure==null,"retry commits point");
        // Sony's frame edge inside -1000..1000: one axis pinned, the other moved.
        Map<String,String> b=new java.util.HashMap<String,String>(),a=new java.util.HashMap<String,String>();
        b.put("focus-area-type","flex-spot");b.put("focus-point-x","602");b.put("focus-point-y","402");
        a.putAll(b);a.put("focus-point-x","702");
        check(FocusControls.verify("flex-spot",702,502,b,a)==null,"edge-pinned axis accepted");
        check(FocusControls.verify("flex-spot",702,402,b,b)!=null,"unmoved point refused");
        check(FocusControls.verify("flex-spot",1000,402,b,a)==null,"edge rounding accepted");
        // Reversed single-axis readback: (300,0) requested from (0,0), (-300,0) read back.
        Map<String,String> o=new java.util.HashMap<String,String>(),r=new java.util.HashMap<String,String>();
        o.put("focus-area-type","flex-spot");o.put("focus-point-x","0");o.put("focus-point-y","0");
        r.putAll(o);r.put("focus-point-x","-300");
        check(FocusControls.verify("flex-spot",300,0,o,r)!=null,"reversed X refused even though Y was not requested");
        r.put("focus-point-x","0");r.put("focus-point-y","-300");
        check(FocusControls.verify("flex-spot",0,300,o,r)!=null,"reversed Y refused");
        r.put("focus-point-x","300");r.put("focus-point-y","-300");
        check(FocusControls.verify("flex-spot",300,300,o,r)!=null,"one reversed axis fails a two-axis request");
        r.put("focus-point-x","300");r.put("focus-point-y","0");
        check(FocusControls.verify("flex-spot",300,0,o,r)==null,"exact single axis accepted");
        r.put("focus-point-x","300");r.put("focus-point-y","200");
        check(FocusControls.verify("flex-spot",300,0,o,r)==null,"an unrequested axis that drifted is not judged");
        r.put("focus-point-x","900");r.put("focus-point-y","0");
        check(FocusControls.verify("flex-spot",300,0,o,r)!=null,"overshoot refused");
        r.put("focus-point-x","300");r.put("focus-point-y","0");
        Map<String,String> f=new java.util.HashMap<String,String>(o);f.put("focus-point-x","600");
        check(FocusControls.verify("flex-spot",0,0,f,r)!=null,"stopping short on the way to the centre is not an edge clamp");
        r.put("focus-point-x","0");r.put("focus-point-y","0");
        check(FocusControls.verify("flex-spot",300,300,o,r)!=null,"nothing moved: not written");
        // Cycle through the imager group without sending wide/local.
        cam.rejectAreas.add("local");cam.rejectAreas.add("wide");
        v.press(UiKeyActions.DOWN);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.RIGHT);
        check(cam.values.get("focus-area-type").equals("multi")&&host.failure==null,"flex wraps to multi");
        v.press(UiKeyActions.RIGHT);check(cam.values.get("focus-area-type").equals("center"),"multi to centre");
        v.press(UiKeyActions.DOWN);v.press(UiKeyActions.RIGHT);
        check(cam.values.get("face-detection-mode").equals("auto")&&v.rowValues()[2].equals("开"),"face priority on");
        v.press(UiKeyActions.UP);
        // Centre opens the row's option list (Sony-style); MENU leaves it unchanged.
        v.press(UiKeyActions.OK);
        check(v.panel()==ViewfinderControls.Panel.CHOICE&&"对焦区域".equals(v.title())
            &&Arrays.asList(v.rowLabels()).equals(Arrays.asList("广域","中间","自由点"))&&v.selected()==1,"area options open at current "+Arrays.asList(v.rowLabels()));
        v.press(UiKeyActions.DOWN);check(v.panelHint().contains("● 确认并移动对焦点")&&cam.values.get("focus-area-type").equals("center"),"moving in the list changes nothing yet");
        v.press(UiKeyActions.BACK);check(v.panel()==ViewfinderControls.Panel.SETTINGS&&cam.values.get("focus-area-type").equals("center")&&v.selected()==1,"MENU leaves the list unchanged");
        v.press(UiKeyActions.OK);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);
        check(cam.values.get("focus-area-type").equals("flex-spot")&&v.panel()==ViewfinderControls.Panel.POINT&&v.afEditing(),"choosing flex-spot goes to the point");
        v.press(UiKeyActions.BACK);check(v.panel()==ViewfinderControls.Panel.SETTINGS&&v.selected()==1,"MENU from the point returns to settings");
        v.press(UiKeyActions.OK);v.press(UiKeyActions.UP);v.press(UiKeyActions.OK);
        check(cam.values.get("focus-area-type").equals("center")&&v.panel()==ViewfinderControls.Panel.SETTINGS,"centre chosen, back in settings");
        check(v.panelHint().contains("● 选择")&&v.panelHint().contains("快速切换"),"settings hint "+v.panelHint());
        // Face priority through its list.
        v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);
        check(Arrays.asList(v.rowLabels()).equals(Arrays.asList("关","开"))&&v.selected()==1,"face options");
        v.press(UiKeyActions.UP);v.press(UiKeyActions.OK);check(cam.values.get("face-detection-mode").equals("off"),"face off from list");
        v.press(UiKeyActions.OK);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);check(cam.values.get("face-detection-mode").equals("auto"),"face on from list");
        // Composition grid: off by default; ←→ cycles, centre opens the list.
        v.rotate(D2,Arrays.asList(v.rowLabels()).indexOf("网格线")-v.selected());
        check(v.rowLabels()[v.selected()].equals("网格线")&&v.rowValues()[v.selected()].equals("关")&&v.grid()==CompositionGrid.OFF,"grid row off");
        v.press(UiKeyActions.RIGHT);check(v.grid()==CompositionGrid.THIRDS&&host.grid==CompositionGrid.THIRDS&&v.rowValues()[v.selected()].equals("九宫格"),"grid quick change");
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
        v.press(UiKeyActions.RIGHT);check(!v.histogram()&&Boolean.FALSE.equals(host.histogram)&&v.rowValues()[v.selected()].equals("关"),"histogram quick off");
        v.press(UiKeyActions.LEFT);check(v.histogram()&&host.histograms==2,"histogram quick on");
        v.press(UiKeyActions.OK);
        check(v.panel()==ViewfinderControls.Panel.CHOICE&&"直方图".equals(v.title())
            &&Arrays.asList(v.rowLabels()).equals(Arrays.asList("关","开"))&&v.selected()==1,"histogram options "+Arrays.asList(v.rowLabels()));
        v.press(UiKeyActions.UP);v.press(UiKeyActions.BACK);check(v.histogram()&&host.histograms==2,"MENU leaves histogram unchanged");
        v.press(UiKeyActions.OK);v.press(UiKeyActions.UP);v.press(UiKeyActions.OK);
        check(!v.histogram()&&Boolean.FALSE.equals(host.histogram)&&v.panel()==ViewfinderControls.Panel.SETTINGS&&v.rowLabels()[v.selected()].equals("直方图"),"histogram off from list");
        v.press(UiKeyActions.OK);v.press(UiKeyActions.DOWN);v.press(UiKeyActions.OK);check(v.histogram()&&host.histograms==4,"histogram on from list");
        v.press(UiKeyActions.BACK);check(!v.panelOpen()&&v.grid()==CompositionGrid.THIRDS_DIAGONAL,"grid stays after closing");
        check(v.hint().endsWith("↓ 设置"),"live hint "+v.hint());
        // Centre resets EV only where it applies; shutter closes lists.
        v.press(UiKeyActions.RIGHT);v.shutter(true);check(!v.panelOpen(),"shutter closes list");
        check(host.failure==null,"no failures: "+host.failure);
        // Dial move followed through the controls.
        cam.dial("aperture-priority");v.dialChanged(-1);check(v.modeLabel().equals("A")&&host.hint.contains("光圈"),"dial hint "+host.hint);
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

        // ---- UI first: a key redraws at once; the camera write follows ----
        {
            ManualExposureTest.Camera c=new ManualExposureTest.Camera("manual-exposure");c.values.put("iso-sensitivity","200");
            ManualExposure e=new ManualExposure(c,null);e.open(new ManualExposure.Memory(),true);
            Host h=new Host();h.hold=true;ViewfinderControls u=new ViewfinderControls(e,null,two,true,h);h.controls=u;
            u.press(UiKeyActions.RIGHT);
            int sets=c.isoSets,cw=c.writes,changed=h.changed;
            u.press(UiKeyActions.DOWN);
            check(c.isoSets==sets&&c.writes==cw&&h.changed==changed+1&&u.rowLabels()[u.selected()].equals("400")&&u.isoText(0).equals("ISO 400")
                &&u.writePending()&&h.scheduled==1&&c.values.get("iso-sensitivity").equals("200"),"key: highlight and readout at once, 0 camera writes");
            u.press(UiKeyActions.DOWN);u.press(UiKeyActions.DOWN);u.rotate(D2,1);
            check(c.isoSets==sets&&c.writes==cw&&u.rowLabels()[u.selected()].equals("3200")&&h.moved==4,"burst of 4 moves: still 0 writes");
            h.idle();
            check(c.isoSets==sets+1&&c.writes==cw&&c.values.get("iso-sensitivity").equals("3200")&&e.iso()==3200&&!u.writePending()&&u.panelOpen(),
                "burst coalesced into 1 write of the last row");
            // Quick ↓ ↓ OK: closes at once; the posted write commits the final row.
            sets=c.isoSets;
            u.press(UiKeyActions.UP);u.press(UiKeyActions.UP);u.press(UiKeyActions.OK);
            check(c.isoSets==sets&&!u.panelOpen()&&u.isoText(0).equals("ISO 800")&&h.scheduled==2&&c.values.get("iso-sensitivity").equals("3200"),"move+OK: closed, 0 writes yet");
            h.idle();check(c.isoSets==sets+1&&c.values.get("iso-sensitivity").equals("800")&&e.iso()==800&&!u.writePending(),"move+OK commits the final highlighted value");
            // A key arriving before the posted write: the commit runs first.
            sets=c.isoSets;
            u.press(UiKeyActions.RIGHT);u.press(UiKeyActions.DOWN);u.press(UiKeyActions.OK);u.press(UiKeyActions.RIGHT);
            check(c.isoSets==sets+1&&e.iso()==1600&&u.panelOpen()&&u.rowLabels()[u.selected()].equals("1600"),"next key flushes the commit first");
            u.press(UiKeyActions.BACK);
            check(h.scheduled==0&&!u.writePending()&&c.isoSets==sets+1,"MENU with nothing written schedules nothing");
            // Move, pause (written), move, MENU: the pending row is never written, the restore follows the frame.
            sets=c.isoSets;
            u.press(UiKeyActions.RIGHT);u.press(UiKeyActions.DOWN);h.idle();
            check(c.values.get("iso-sensitivity").equals("3200")&&c.isoSets==sets+1,"previewed 3200");
            u.press(UiKeyActions.DOWN);u.press(UiKeyActions.BACK);
            check(!u.panelOpen()&&u.isoText(0).equals("ISO 1600")&&h.scheduled==2&&c.isoSets==sets+1,"move+MENU: closed at once, readout back, no write yet");
            h.idle();check(c.isoSets==sets+2&&c.values.get("iso-sensitivity").equals("1600")&&e.iso()==1600&&!u.writePending(),"move+MENU restores the opening value; stale row never written");
            // Move + shutter: written before the list closes; not writable: dropped.
            sets=c.isoSets;
            u.press(UiKeyActions.RIGHT);u.press(UiKeyActions.UP);u.shutter(true);
            check(c.isoSets==sets+1&&c.values.get("iso-sensitivity").equals("800")&&!u.panelOpen()&&!u.writePending()&&h.scheduled==0,"move+shutter flushes the highlighted value");
            u.press(UiKeyActions.RIGHT);u.press(UiKeyActions.UP);u.shutter(false);
            check(c.isoSets==sets+1&&!u.panelOpen()&&!u.writePending()&&u.isoText(0).equals("ISO 800"),"shutter while not writable drops the pending row");
            // Refusals: preview snaps the highlight back; commit reports and the readout shows the camera.
            c.ignoreIso=true;
            u.press(UiKeyActions.RIGHT);u.press(UiKeyActions.DOWN);
            check(u.isoText(0).equals("ISO 1600")&&h.failure==null,"refused row shows at once");
            h.idle();
            check(h.failure!=null&&h.failure.startsWith("preview_ISO")&&u.rowLabels()[u.selected()].equals("800")&&u.panelOpen()&&u.isoText(0).equals("ISO 800"),
                "refused deferred preview snaps back: "+h.failure);
            h.failure=null;u.press(UiKeyActions.DOWN);u.press(UiKeyActions.OK);h.idle();
            check(h.failure!=null&&h.failure.startsWith("commit_ISO")&&!u.panelOpen()&&u.isoText(0).equals("ISO 800")&&e.iso()==800,"refused commit: readout shows the camera "+h.failure);
            c.ignoreIso=false;h.failure=null;
            // closePanel (exit, playback) and cancelPending (pause) drop pending writes.
            sets=c.isoSets;
            u.press(UiKeyActions.RIGHT);u.press(UiKeyActions.DOWN);u.closePanel();
            check(h.scheduled==0&&!u.writePending()&&!u.panelOpen(),"closePanel cancels the pending preview");
            u.press(UiKeyActions.RIGHT);u.press(UiKeyActions.DOWN);u.press(UiKeyActions.OK);u.closePanel();
            check(h.scheduled==0&&!u.writePending()&&u.isoText(0).equals("ISO 800"),"closePanel cancels a pending commit");
            u.press(UiKeyActions.RIGHT);u.press(UiKeyActions.DOWN);u.cancelPending();
            check(h.scheduled==0&&!u.writePending()&&u.rowLabels()[u.selected()].equals("800")&&u.panelOpen(),"cancelPending: highlight back on the value in effect");
            u.flush();h.idle();check(c.isoSets==sets&&e.iso()==800,"nothing written after close/cancel");
            u.press(UiKeyActions.BACK);
            // The PASM dial writes a pending row before following.
            u.press(UiKeyActions.RIGHT);u.press(UiKeyActions.DOWN);u.dialChanged(-1);
            check(c.isoSets==sets+1&&e.iso()==1600&&!u.writePending()&&h.scheduled==0,"dial flushes the pending row");
            u.press(UiKeyActions.BACK);u.press(UiKeyActions.BACK);
            // WB list: highlight and readout at once, no write until the pause.
            cw=c.writes;
            u.press(UiKeyActions.LEFT);u.press(UiKeyActions.DOWN);u.press(UiKeyActions.DOWN);
            check(c.writes==cw&&u.whiteBalanceText().equals(ManualExposure.whiteBalanceLabel("shade"))&&c.values.get("whitebalance").equals("auto"),
                "WB keys: readout at once, 0 writes "+u.whiteBalanceText());
            h.idle();check(c.writes==cw+1&&c.values.get("whitebalance").equals("shade"),"WB: 1 write after the pause");
            u.press(UiKeyActions.BACK);h.idle();check(c.values.get("whitebalance").equals("auto"),"WB MENU restores after the frame");
            check(h.failure==null,"no failures: "+h.failure);
            e.close();
        }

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
        nv.press(UiKeyActions.DOWN);check(Arrays.asList(nv.rowLabels()).equals(Arrays.asList("曝光补偿","曝光模式","网格线","直方图")),"mode, grid and histogram rows");
        nv.press(UiKeyActions.DOWN);nv.press(UiKeyActions.RIGHT);check(nodial.values.get("scene-mode").equals("aperture-priority"),"mode row selects A");
        nv.press(UiKeyActions.OK);check(Arrays.asList(nv.rowLabels()).equals(Arrays.asList("P 程序自动","A 光圈优先","S 快门优先","M 手动曝光"))&&nv.selected()==1,"mode options");
        nv.press(UiKeyActions.DOWN);nv.press(UiKeyActions.DOWN);nv.press(UiKeyActions.OK);check(nodial.values.get("scene-mode").equals("manual-exposure"),"M from list");
        nv.press(UiKeyActions.OK);nv.press(UiKeyActions.UP);nv.press(UiKeyActions.UP);nv.press(UiKeyActions.OK);check(nodial.values.get("scene-mode").equals("aperture-priority"),"A from list");
        nv.press(UiKeyActions.BACK);nv.rotate(D2,2);check(nodial.values.get("aperture").equals("710"),"single input aperture");
        nv.press(UiKeyActions.OK);nv.rotate(D2,1);check(nv.compensationText().equals("+0.3 EV"),"centre switches to EV");
        ne.close();check(nodial.values.get("scene-mode").equals("program-auto"),"app mode restored");
        // Grid without focus controls on a dial body: the list still opens.
        ManualExposureTest.Camera bare=new ManualExposureTest.Camera("program-auto");
        ManualExposure be=new ManualExposure(bare,null);be.open(new ManualExposure.Memory(),true);
        Host bh=new Host();ViewfinderControls bv=new ViewfinderControls(be,null,two,true,bh);
        bv.grid(CompositionGrid.decode("square"));bv.histogram(HistogramGate.decode("off"));
        bv.press(UiKeyActions.DOWN);check(Arrays.asList(bv.rowLabels()).equals(Arrays.asList("曝光补偿","网格线","直方图"))&&bv.rowValues()[1].equals("方形网格")
            &&bv.rowValues()[2].equals("关"),"grid and histogram remembered");
        bv.press(UiKeyActions.DOWN);bv.press(UiKeyActions.RIGHT);check(bv.grid()==CompositionGrid.CENTER&&bh.grids==1,"grid without focus");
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
        // ---- List window: the home screen's rule (two rows above the highlight, a full window at the end) ----
        {
            // A6300-like ISO list: AUTO and 28 values.
            StringBuilder values=new StringBuilder("0");
            for(int step:new int[]{100,125,160,200,250,320,400,500,640,800,1000,1250,1600,2000,2500,3200,4000,5000,6400,8000,10000,12800,16000,20000,25600,32000,40000,51200})values.append(',').append(step);
            ManualExposureTest.Camera c=new ManualExposureTest.Camera("manual-exposure");
            c.values.put("iso-sensitivity-values",values.toString());c.values.put("iso-sensitivity","0");
            ManualExposure e=new ManualExposure(c,null);e.open(new ManualExposure.Memory(),true);
            Host h=new Host();ViewfinderControls w=new ViewfinderControls(e,null,two,true,h);h.controls=w;
            check(w.firstVisible()==0&&w.rowCount()==0,"no list: no window");
            w.press(UiKeyActions.RIGHT);
            check(w.panel()==ViewfinderControls.Panel.ISO&&w.rowCount()==29&&w.selected()==0&&w.firstVisible()==0,"ISO list opens on AUTO at the top");
            // The first two moves move the highlight; after that the rows scroll under it.
            int[] expectedFirst={0,0,1,2,3};
            for(int i=0;i<expectedFirst.length;i++){w.press(UiKeyActions.DOWN);
                check(w.selected()==i+1&&w.firstVisible()==expectedFirst[i],"row "+(i+1)+": window starts at "+w.firstVisible());}
            check(w.selected()-w.firstVisible()==2,"two rows of context above the highlight");
            w.rotate(D2,30);
            check(w.selected()==28&&w.firstVisible()==22&&w.selected()-w.firstVisible()==6,"end of the list: a full window, highlight on its last row");
            w.press(UiKeyActions.UP);w.press(UiKeyActions.UP);w.press(UiKeyActions.UP);w.press(UiKeyActions.UP);
            check(w.selected()==24&&w.firstVisible()==22,"moving up over the last rows moves the highlight only");
            w.press(UiKeyActions.UP);check(w.selected()==23&&w.firstVisible()==21,"then the rows scroll again");
            w.rotate(D2,-60);check(w.selected()==0,"the dial stops at the top");
            w.press(UiKeyActions.UP,true);check(w.selected()==0,"a held key stops at the top");
            w.press(UiKeyActions.UP);check(w.selected()==28,"a new press goes on to the last row");
            w.press(UiKeyActions.DOWN,true);check(w.selected()==28,"a held key stops at the end");
            w.rotate(D2,1);check(w.selected()==28,"so does the dial");
            w.press(UiKeyActions.DOWN);check(w.selected()==0,"and a new press returns to the first");
            for(int row=0;row<29;row++)check(PanelMotion.windowStart(row,29)==UiList.windowStart(row,29,7,2),"shared rule at "+row);
            w.press(UiKeyActions.BACK);check(!w.panelOpen()&&w.firstVisible()==0&&w.rowCount()==0,"closed: no window");
            // Short lists (settings, options) never scroll.
            w.press(UiKeyActions.DOWN);
            check(w.panel()==ViewfinderControls.Panel.SETTINGS&&w.rowCount()<=PanelMotion.VISIBLE_ROWS&&w.firstVisible()==0,"settings fit the card");
            w.closePanel();e.close();
        }
        {   // RX1R II aperture ring in M: the top dial falls through to shutter.
            ManualExposureTest.Camera rx=new ManualExposureTest.Camera("manual-exposure");rx.ring=true;rx.aperture("200");
            ManualExposure ex=new ManualExposure(rx,null);ex.open(new ManualExposure.Memory(),true);
            Host h=new Host();ViewfinderControls vc=new ViewfinderControls(ex,null,new ControlLayout(Arrays.asList(D1,D2)),true,h);h.controls=vc;
            vc.rotate(D1,1);
            check(rx.shutter().equals("1/125")&&h.hint.startsWith("光圈由镜头控制")&&h.hint.contains("拨轮 快门"),"first turn hands the dial to shutter: "+h.hint);
            vc.rotate(D1,1);check(rx.shutter().equals("1/250"),"top dial now sets shutter in M");
            vc.rotate(D2,1);check(rx.shutter().equals("1/500"),"wheel still sets shutter");
            ex.close();
        }
        {   // Unified focus mode (AF-S / AF-A / AF-C / DMF / MF) in Settings.
            ManualExposureTest.Camera fc=new ManualExposureTest.Camera("program-auto");
            fc.values.put("focus-mode-values","auto,dmf,manual");
            fc.values.put("focus-mode","auto");
            fc.values.put("af-mode-values","af-s,af-a,af-c");
            fc.values.put("af-mode","af-c");
            ManualExposure fex=new ManualExposure(fc,null);fex.open(new ManualExposure.Memory(),true);
            FocusControls fctrl=new FocusControls(fc,null);fctrl.open(new FocusControls.Memory());
            Host fh=new Host();ViewfinderControls fv=new ViewfinderControls(fex,fctrl,two,true,fh);fh.controls=fv;
            check(fctrl.focusModes().equals(Arrays.asList("af-s","af-a","af-c","dmf","manual")),"all focus modes "+fctrl.focusModes());
            check(fctrl.focusMode().equals("af-c")&&!fctrl.isDmf()&&!fctrl.isManual()&&!fctrl.supportsManualRing(),"initial AF-C");
            fv.press(UiKeyActions.DOWN);
            check(Arrays.asList(fv.rowLabels()).containsAll(Arrays.asList("对焦模式","对焦区域","人脸优先")),"settings includes focus mode "+Arrays.asList(fv.rowLabels()));
            // Move to 对焦模式 row, quick-switch right from AF-C -> DMF.
            int fmIdx=Arrays.asList(fv.rowLabels()).indexOf("对焦模式");
            while(fv.selected()<fmIdx)fv.press(UiKeyActions.DOWN);
            check(fv.rowValues()[fv.selected()].equals("AF-C"),"shows AF-C");
            fv.press(UiKeyActions.RIGHT);
            check(fctrl.isDmf()&&fctrl.supportsManualRing()&&!fctrl.isManual()&&"dmf".equals(fc.values.get("focus-mode"))
                &&fv.rowValues()[fv.selected()].equals("DMF"),"switched to DMF "+fc.values.get("focus-mode"));
            check(Arrays.asList(fv.rowLabels()).contains("对焦区域")&&Arrays.asList(fv.rowLabels()).contains("人脸优先"),"DMF keeps AF area and face rows");
            // Open CHOICE list for 对焦模式, pick MF -> hides AF rows, disables direct focus point.
            fv.press(UiKeyActions.OK);
            check(fv.panel()==ViewfinderControls.Panel.CHOICE&&"对焦模式".equals(fv.title())
                &&Arrays.asList(fv.rowLabels()).equals(Arrays.asList("AF-S","AF-A","AF-C","DMF","MF"))&&fv.selected()==3,"focus mode choice list "+Arrays.asList(fv.rowLabels()));
            fv.press(UiKeyActions.DOWN);fv.press(UiKeyActions.OK);
            check(fctrl.isManual()&&fctrl.supportsManualRing()&&!fctrl.isDmf()&&"manual".equals(fc.values.get("focus-mode")),"MF chosen");
            check(!Arrays.asList(fv.rowLabels()).contains("对焦放大"),"no magnifier on this body, no row");
            fh.magnifier=true;fv.press(UiKeyActions.BACK);fv.press(UiKeyActions.DOWN);
            int magnify=Arrays.asList(fv.rowLabels()).indexOf("对焦放大");
            check(magnify==fmIdx+1,"MF offers the magnifier for lenses that report no ring");
            while(fv.selected()<magnify)fv.press(UiKeyActions.DOWN);
            check(fv.rowValues()[magnify].isEmpty()&&"● 放大取景 · MENU 返回".equals(fv.panelHint()),"magnifier row");
            fv.press(UiKeyActions.LEFT);check(fh.magnified==0&&fv.panelOpen(),"left does nothing on it");
            fv.press(UiKeyActions.OK);check(fh.magnified==1&&!fv.panelOpen(),"centre magnifies");
            fv.press(UiKeyActions.DOWN);while(fv.selected()<fmIdx)fv.press(UiKeyActions.DOWN);
            check(!Arrays.asList(fv.rowLabels()).contains("对焦区域")&&!Arrays.asList(fv.rowLabels()).contains("人脸优先")&&fctrl.target()==null,"MF hides AF rows and target");
            // Memory persistence for DMF.
            fv.press(UiKeyActions.LEFT);
            check(fctrl.isDmf(),"left from MF goes to DMF");
            FocusControls.Memory saved=FocusControls.Memory.decode(fctrl.memory().encode());
            check("dmf".equals(saved.mode),"DMF persisted in memory: "+fctrl.memory().encode());
            // Refused focus mode is removed from the list cleanly.
            fc.rejectFocusModes.add("auto:af-a");
            fv.press(UiKeyActions.OK);
            fv.press(UiKeyActions.UP);fv.press(UiKeyActions.UP);fv.press(UiKeyActions.OK);
            check(!fctrl.focusModes().contains("af-a")&&fctrl.isDmf()&&fh.failure!=null,"refused AF-A removed and stayed on DMF");
            // The row shows the new mode with the key; the camera is written
            // once the keys pause, so passing MF on the way never moves the lens.
            fh.hold=true;int modeWrites=fc.modeWrites;
            while(!fv.rowLabels()[fv.selected()].equals("对焦模式"))fv.press(UiKeyActions.UP);
            fv.press(UiKeyActions.RIGHT);fv.press(UiKeyActions.RIGHT);
            check("AF-S".equals(fv.rowValues()[fv.selected()])&&"AF-S".equals(fv.focusModeText())&&fctrl.isDmf()&&fc.modeWrites==modeWrites,"shown first");
            fv.shutter(true);
            check("af-s".equals(fctrl.focusMode())&&fc.modeWrites==modeWrites+1&&!fv.panelOpen(),"a press writes the shown mode before the shot");
            fh.hold=false;
            // The lens or a dial changes the mode while a list is open.
            fv.press(UiKeyActions.DOWN);fc.values.put("focus-mode","manual");fctrl.refreshSensor();fv.focusModeMoved();
            check(!fv.panelOpen()&&"MF".equals(fv.focusModeText()),"stale rows close, the label follows");
            // Close restores camera's native focus-mode and af-mode.
            fctrl.close();fex.close();
            check("auto".equals(fc.values.get("focus-mode"))&&"af-c".equals(fc.values.get("af-mode")),"native focus mode restored: "+fc.values.get("focus-mode")+"/"+fc.values.get("af-mode"));
            // Re-open with saved DMF memory restores DMF immediately.
            FocusControls fctrl2=new FocusControls(fc,null);fctrl2.open(saved);
            check(fctrl2.isDmf()&&"dmf".equals(fc.values.get("focus-mode")),"re-open restores DMF memory");
            fctrl2.close();
            check("auto".equals(fc.values.get("focus-mode"))&&"af-c".equals(fc.values.get("af-mode")),"native focus mode restored on second close");
            // Native MF: switching to DMF + changing area restores area before returning to MF.
            fc.values.put("focus-mode","manual");fc.values.put("focus-area-type","multi");fc.rejectAreaInMf=true;
            FocusControls fctrl3=new FocusControls(fc,null);fctrl3.open(new FocusControls.Memory());
            fctrl3.setFocusMode("dmf");fctrl3.setArea("center");
            fctrl3.close();
            fc.rejectAreaInMf=false;
            check("manual".equals(fc.values.get("focus-mode"))&&"multi".equals(fc.values.get("focus-area-type")),"native MF and area both restored");
        }
        System.out.println("ViewfinderControlsTest passed: Sony dial codes, layouts, lists, live ISO/WB preview, AF point, face priority, focus mode/DMF, dial follow, memory, composition grid, trash-key exit, list window rule");
    }
}

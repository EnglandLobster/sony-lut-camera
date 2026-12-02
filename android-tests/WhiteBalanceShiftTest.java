package io.github.englandlobster.lutcamera;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Host model of Sony's white balance shift keys on the exposure camera
 * model. Two bodies, because which one Sony builds is not known: one shared
 * A-B/G-M pair (what the PMCA framework's per-preset preferences suggest),
 * and one pair stored per preset that a preset change loads. */
public final class WhiteBalanceShiftTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    static final String LB=WhiteBalanceShift.LB,CC=WhiteBalanceShift.CC;
    static WhiteBalanceShift.Value v(int ab,int gm){return new WhiteBalanceShift.Value(ab,gm);}

    static final class Camera extends ManualExposureTest.Camera implements WhiteBalanceShift.Driver {
        final boolean perPreset;
        /** Per-preset body: the pair each preset holds while not selected. */
        final Map<String,String> stored=new LinkedHashMap<String,String>();
        /** Ignores shift writes; resets the shift to 0,0 on a mode change. */
        boolean ignoreShift,resetOnScene;int shiftWrites;
        Camera(boolean perPreset,boolean supported){
            super("program-auto");this.perPreset=perPreset;
            values.put(LB,"0");values.put(CC,"0");
            if(supported){
                values.put("min-"+LB,"-7");values.put("max-"+LB,"7");values.put("min-"+CC,"-7");values.put("max-"+CC,"7");
                // The separate ±32 shift mode; never written.
                values.put("white-balance-shift-lb","0");values.put("white-balance-shift-mode","false");
            }
        }
        String pair(){return values.get(LB)+"/"+values.get(CC);}
        /** The pair a preset holds, selected or not. */
        String pair(String preset){
            if(preset.equals(values.get("whitebalance")))return pair();
            String s=stored.get(preset);return s==null?"0/0":s;
        }
        @Override public void write(Map<String,String> patch){
            Map<String,String> rest=new LinkedHashMap<String,String>(patch);
            String lb=rest.remove(LB),cc=rest.remove(CC);
            String wb=values.get("whitebalance"),scene=values.get("scene-mode"),before=pair();
            super.write(rest);
            if(perPreset&&!wb.equals(values.get("whitebalance"))){
                stored.put(wb,before);
                String[] next=(stored.containsKey(values.get("whitebalance"))?stored.get(values.get("whitebalance")):"0/0").split("/");
                values.put(LB,next[0]);values.put(CC,next[1]);
            }
            if(resetOnScene&&!scene.equals(values.get("scene-mode"))){values.put(LB,"0");values.put(CC,"0");}
            if(ignoreShift)return;
            if(lb!=null)values.put(LB,lb);
            if(cc!=null)values.put(CC,cc);
        }
        public void setWhiteBalanceShift(String preset,int ab,int gm){
            shiftWrites++;
            if(Math.abs(ab)>7||Math.abs(gm)>7)throw new RuntimeException("setParameters failed");
            Map<String,String> p=new LinkedHashMap<String,String>();
            if(preset!=null)p.put("whitebalance",preset);
            p.put(LB,Integer.toString(ab));p.put(CC,Integer.toString(gm));
            write(p);
        }
    }
    static final class Log implements WhiteBalanceShift.Log {
        final StringBuilder text=new StringBuilder();
        public void log(String name,String detail){text.append(name).append(' ').append(detail).append('\n');}
    }
    /** Opens exposure and shift as the Activity does: read first, then
     * exposure, then the shift from the first read. */
    static WhiteBalanceShift open(Camera c,ManualExposure e,WhiteBalanceShift.Memory memory,NativeSettings.Pending pending,Log log)throws Exception{
        Map<String,String> before=c.read();
        e.open(new ManualExposure.Memory(),true);
        WhiteBalanceShift s=new WhiteBalanceShift(c,log);
        if(s.open(before,memory,pending))s.follow();
        return s;
    }

    public static void main(String[] args)throws Exception{
        // ---- values and labels: Sony's letters and signs ----------------------
        check(v(2,-1).label().equals("A2 G1")&&v(-1,2).label().equals("B1 M2"),"A>0 B<0, M>0 G<0");
        check(v(3,0).label().equals("A3")&&v(0,-7).label().equals("G7")&&v(0,0).label().equals(""),"zero axes omitted");
        check(v(-7,7).readout().equals("A-B: B7  G-M: M7")&&v(0,0).readout().equals("A-B: 0  G-M: 0"),"grid readout "+v(-7,7).readout());
        check(WhiteBalanceShift.Value.decode("-3/2").equals(v(-3,2))&&WhiteBalanceShift.Value.decode("x/1")==null
            &&WhiteBalanceShift.Value.decode("1")==null&&WhiteBalanceShift.Value.decode(null)==null,"value decode");
        WhiteBalanceShift.Memory mem=new WhiteBalanceShift.Memory();mem.presets.put("auto",v(2,-1));mem.presets.put("color-temp",v(-7,7));
        check(mem.encode().equals("auto=2/-1;color-temp=-7/7;"),mem.encode());
        WhiteBalanceShift.Memory back=WhiteBalanceShift.Memory.decode(mem.encode()+"Bad Preset=1/1;shade=9;;=1/1;daylight=1/-1");
        check(back.presets.equals(mem.presets.size()==2?withDaylight(mem):null),"memory round trip drops malformed "+back.encode());
        // Native records survive NativeSettings: preset keys, signed pairs.
        Map<String,String> rec=new LinkedHashMap<String,String>();rec.put("auto","-2/3");rec.put("cloudy-daylight","0/-7");
        check(NativeSettings.decode(NativeSettings.encode(rec)).equals(rec),"native pair tokens");

        // ---- unsupported body: nothing written, the WB list unchanged --------
        {
            Camera c=new Camera(false,false);Log log=new Log();
            ManualExposure e=new ManualExposure(c,null);
            WhiteBalanceShift s=open(c,e,new WhiteBalanceShift.Memory(),null,log);
            check(!s.available()&&c.shiftWrites==0&&s.original()==null&&s.left()==null,"no shift without range keys");
            check(log.text.toString().contains("wb_shift_unavailable"),"unavailable logged");
            s.close();check(c.shiftWrites==0,"close writes nothing");
            ViewfinderControlsTest.Host host=new ViewfinderControlsTest.Host();
            ViewfinderControls vc=new ViewfinderControls(e,null,new ControlLayout(Arrays.asList(ControlLayout.Input.DIAL1,ControlLayout.Input.DIAL2)),true,host);
            host.controls=vc;vc.whiteBalanceShift(s);
            vc.press(UiKeyActions.LEFT);check(vc.panel()==ViewfinderControls.Panel.WB,"WB list");
            check(vc.panelHint().equals("↑↓ 实时预览 · 中键确定 · MENU 取消"),"plain hint "+vc.panelHint());
            vc.press(UiKeyActions.RIGHT);
            check(vc.panel()==ViewfinderControls.Panel.WB&&c.values.get("whitebalance").equals("daylight"),"→ still moves the list");
            check(vc.shiftGrid()==null&&vc.whiteBalanceShiftText().equals("")&&vc.rowLabels()[0].equals("AWB"),"no shift UI");
            vc.press(UiKeyActions.BACK);
            // An empty range is no shift either.
            Camera z=new Camera(false,true);z.values.put("min-"+LB,"0");z.values.put("max-"+LB,"0");z.values.put("min-"+CC,"0");z.values.put("max-"+CC,"0");
            check(!new WhiteBalanceShift(z,null).open(z.read(),null,null),"0..0 range is unavailable");
            Camera bad=new Camera(false,true);bad.values.put(LB,"x");
            check(!new WhiteBalanceShift(bad,null).open(bad.read(),null,null),"unreadable pair is unavailable");
        }

        // ---- shared-pair body: native kept, other presets start at 0,0 --------
        {
            Camera c=new Camera(false,true);c.values.put(LB,"3");Log log=new Log();
            ManualExposure e=new ManualExposure(c,null);
            WhiteBalanceShift s=open(c,e,new WhiteBalanceShift.Memory(),null,log);
            check(s.available()&&s.value().equals(v(3,0))&&c.shiftWrites==0,"opening preset keeps the camera's own A3, nothing written");
            check(s.abMin()==-7&&s.abMax()==7&&s.gmMin()==-7&&s.gmMax()==7,"range from min/max keys");
            s.set(v(2,-1));check(c.pair().equals("2/-1")&&s.value().equals(v(2,-1)),"set writes and reads back");
            s.set(v(9,-9));check(c.pair().equals("7/-7")&&s.value().equals(v(7,-7)),"clamped to the camera range");
            s.set(v(2,-1));
            e.setWhiteBalance("daylight");s.follow();
            check(c.pair().equals("0/0")&&s.value().zero(),"another preset starts at 0,0 (Sony PMCA default)");
            s.set(v(-1,2));
            e.setWhiteBalance("auto");s.follow();
            check(c.pair().equals("2/-1"),"back to AWB: the session's AWB pair returns");
            check(s.valueFor("daylight").equals(v(-1,2))&&s.valueFor("shade").zero(),"pairs per preset");
            WhiteBalanceShift.Memory m=s.memory();
            check(m.presets.get("auto").equals(v(2,-1))&&m.presets.get("daylight").equals(v(-1,2))&&m.presets.size()==2,"memory "+m.encode());
            e.setWhiteBalance("daylight");s.follow();
            e.close();check(c.values.get("whitebalance").equals("auto"),"exposure restores the preset");
            s.close();
            check(c.values.get("whitebalance").equals("auto")&&c.pair().equals("3/0"),"native AWB A3 restored last: "+c.pair());
            check(s.original().get("auto").equals("3/0"),"original after close");
            check(!s.available(),"closed");
            check(log.text.toString().contains("wb_shift_close restored="),"close logged");

            // Next session: the remembered pairs apply; the native one is recorded first.
            Camera c2=new Camera(false,true);c2.values.put(LB,"3");
            ManualExposure e2=new ManualExposure(c2,null);
            WhiteBalanceShift s2=open(c2,e2,WhiteBalanceShift.Memory.decode(m.encode()),null,null);
            check(c2.pair().equals("2/-1")&&s2.original().get("auto").equals("3/0"),"remembered AWB pair applied over native");
            e2.close();s2.close();check(c2.pair().equals("3/0"),"and restored");
        }

        // ---- per-preset body: every touched preset restored -------------------
        {
            Camera c=new Camera(true,true);c.stored.put("daylight","-2/0");c.stored.put("shade","0/1");
            WhiteBalanceShift.Memory remembered=new WhiteBalanceShift.Memory();remembered.presets.put("daylight",v(1,1));
            ManualExposure e=new ManualExposure(c,null);
            WhiteBalanceShift s=open(c,e,remembered,null,null);
            check(c.pair().equals("0/0")&&c.shiftWrites==0,"AWB native 0,0");
            e.setWhiteBalance("daylight");s.follow();
            check(c.pair().equals("1/1"),"remembered daylight pair over its native B2");
            check(s.original().get("daylight").equals("-2/0"),"daylight native recorded on first sight");
            e.setWhiteBalance("shade");s.follow();
            check(c.pair().equals("0/0")&&s.original().get("shade").equals("0/1"),"shade starts at 0,0, native M1 recorded");
            e.setWhiteBalance("incandescent");s.follow();
            check(c.pair().equals("0/0")&&s.original().get("incandescent").equals("0/0"),"untouched preset: nothing written");
            int writes=c.shiftWrites;
            e.setWhiteBalance("auto");s.follow();
            s.set(v(-3,-2));
            check(c.shiftWrites==writes+1,"one write per change");
            Map<String,String> left=s.left();
            check(left.get("daylight").equals("1/1")&&left.get("shade").equals("0/0")&&left.get("auto").equals("-3/-2")&&left.get("incandescent").equals("0/0"),"left "+left);
            e.close();s.close();
            check(c.values.get("whitebalance").equals("auto")&&c.pair().equals("0/0"),"AWB restored and selected");
            check(c.pair("daylight").equals("-2/0")&&c.pair("shade").equals("0/1")&&c.pair("incandescent").equals("0/0"),
                "every touched preset restored: "+c.stored);
        }

        // ---- refused write, readback mismatch, mode reset ----------------------
        {
            Camera c=new Camera(false,true);ManualExposure e=new ManualExposure(c,null);
            WhiteBalanceShift s=open(c,e,new WhiteBalanceShift.Memory(),null,null);
            c.ignoreShift=true;
            try{s.set(v(2,0));check(false,"ignored write must fail");}catch(java.io.IOException expected){}
            check(s.value().zero(),"value stays the camera's");
            c.ignoreShift=false;s.set(v(2,0));
            c.resetOnScene=true;
            e.selectMode(ManualExposure.Mode.A);check(c.pair().equals("0/0"),"model: mode change resets the shift");
            s.follow();check(c.pair().equals("2/0"),"follow puts the session pair back after a mode change");
            e.close();s.close();check(c.pair().equals("0/0"),"restored");
        }

        // ---- interrupted session: leftovers adopted, unseen presets restored --
        {
            Camera c=new Camera(true,true);c.stored.put("daylight","1/0");
            ManualExposure e=new ManualExposure(c,null);
            WhiteBalanceShift s=open(c,e,new WhiteBalanceShift.Memory(),null,null);
            s.set(v(4,0));
            e.setWhiteBalance("daylight");s.follow();s.set(v(0,-3));
            e.setWhiteBalance("auto");s.follow();
            // Process killed: only the records on disk remain.
            String o=NativeSettings.encode(s.original()),l=NativeSettings.encode(s.left());
            check(o.equals("auto=0/0;daylight=1/0;")&&l.equals("auto=4/0;daylight=0/-3;"),o+" | "+l);
            NativeSettings.Pending pending=NativeSettings.Pending.decode(o,l);
            Log log=new Log();
            ManualExposure e2=new ManualExposure(c,null);
            WhiteBalanceShift s2=open(c,e2,new WhiteBalanceShift.Memory(),pending,log);
            check(s2.original().get("auto").equals("0/0")&&log.text.toString().contains("wb_shift_native_recovered preset=auto 4/0->0/0"),"leftover adopted "+log.text);
            check(c.pair().equals("0/0"),"opening preset back to its native pair at once");
            check(s2.original().get("daylight").equals("1/0")&&s2.left().get("daylight").equals("0/-3"),"unseen preset carried");
            e2.close();s2.close();
            check(c.pair("daylight").equals("1/0")&&c.values.get("whitebalance").equals("auto")&&c.pair().equals("0/0"),
                "unseen preset restored from the record, selected one last: "+c.stored+" "+c.pair());

            // Changed on the native camera since the record: kept.
            Camera n=new Camera(true,true);n.stored.put("daylight","0/2");
            NativeSettings.Pending p2=NativeSettings.Pending.decode("auto=0/0;daylight=1/0;","auto=0/0;daylight=0/-3;");
            ManualExposure e3=new ManualExposure(n,null);
            WhiteBalanceShift s3=open(n,e3,new WhiteBalanceShift.Memory(),p2,null);
            e3.close();s3.close();
            check(n.pair("daylight").equals("0/2")&&n.values.get("whitebalance").equals("auto"),"native change kept: "+n.stored);
            check(s3.original().get("daylight").equals("0/2"),"record follows the native change");
        }

        // ---- viewfinder: WB list → grid, keys, cancel, reset, HUD ----------
        {
            Camera c=new Camera(false,true);ManualExposure e=new ManualExposure(c,null);
            WhiteBalanceShift s=open(c,e,new WhiteBalanceShift.Memory(),null,null);
            ViewfinderControlsTest.Host host=new ViewfinderControlsTest.Host();
            ViewfinderControls vc=new ViewfinderControls(e,null,new ControlLayout(Arrays.asList(ControlLayout.Input.DIAL1,ControlLayout.Input.DIAL2)),true,host);
            host.controls=vc;vc.whiteBalanceShift(s);
            vc.press(UiKeyActions.LEFT);
            check(vc.panelHint().contains("→ 偏移")&&vc.panelHint().contains("← 归零")&&vc.panelHint().contains("MENU 取消"),"WB list hint "+vc.panelHint());
            vc.press(UiKeyActions.RIGHT);
            check(vc.panel()==ViewfinderControls.Panel.WB_SHIFT&&vc.title().equals("白平衡偏移 · AWB"),"→ opens the grid for AWB: "+vc.title());
            check(Arrays.equals(vc.shiftGrid(),new int[]{0,0,-7,7,-7,7}),"grid model");
            check(vc.panelHint().equals("←→ B-A · ↑↓ G-M · 中键确定 · MENU 取消"),vc.panelHint());
            int wb=host.wb;
            vc.press(UiKeyActions.RIGHT);vc.press(UiKeyActions.RIGHT);vc.press(UiKeyActions.UP);
            check(c.pair().equals("2/-1")&&vc.whiteBalanceShiftText().equals("A2 G1"),"→ amber, ↑ green, previewed live: "+c.pair());
            check(host.wb>wb,"preview baseline follows every shift write");
            vc.press(UiKeyActions.LEFT);vc.press(UiKeyActions.LEFT);vc.press(UiKeyActions.LEFT);vc.press(UiKeyActions.DOWN);vc.press(UiKeyActions.DOWN);
            check(c.pair().equals("-1/1")&&vc.whiteBalanceShiftText().equals("B1 M1"),"← blue, ↓ magenta");
            for(int i=0;i<12;i++)vc.press(UiKeyActions.DOWN);
            check(vc.shiftGrid()[1]==7&&c.pair().equals("-1/7"),"clamped at M7");
            // MENU: back to the list, pair as the grid opened.
            vc.press(UiKeyActions.BACK);
            check(vc.panel()==ViewfinderControls.Panel.WB&&c.pair().equals("0/0")&&s.memory().presets.isEmpty(),"MENU cancels the grid");
            // Dials: the first input moves A-B, the second G-M; centre keeps it.
            vc.press(UiKeyActions.RIGHT);
            vc.rotate(ControlLayout.Input.DIAL1,3);vc.rotate(ControlLayout.Input.DIAL2,-2);
            check(c.pair().equals("3/-2"),"dials move the point: "+c.pair());
            vc.press(UiKeyActions.OK);
            check(!vc.panelOpen()&&c.pair().equals("3/-2")&&s.memory().presets.get("auto").equals(v(3,-2)),"centre keeps and remembers");
            check(vc.whiteBalanceText().equals("AWB")&&vc.whiteBalanceShiftText().equals("A3 G2"),"HUD readout");
            // Held keys: no write until the pause; centre writes the last point.
            host.hold=true;
            vc.press(UiKeyActions.LEFT);vc.press(UiKeyActions.RIGHT);int moved=host.moved,writes=c.shiftWrites;
            vc.press(UiKeyActions.RIGHT);vc.press(UiKeyActions.RIGHT);vc.press(UiKeyActions.UP);
            check(c.shiftWrites==writes&&host.moved==moved+3&&vc.shiftGrid()[0]==5&&vc.shiftGrid()[1]==-3,"held keys only move the point");
            host.idle();check(c.pair().equals("5/-3")&&c.shiftWrites==writes+1,"one write when input pauses");
            vc.press(UiKeyActions.LEFT);vc.press(UiKeyActions.OK);
            check(c.pair().equals("5/-3")&&!vc.panelOpen()&&vc.whiteBalanceShiftText().equals("A4 G3")&&host.scheduled==2,"centre closes the grid at once");
            host.idle();check(c.pair().equals("4/-3")&&!vc.panelOpen(),"centre writes a pending point");
            host.hold=false;
            // List: rows show each preset's pair; ← resets the highlighted one.
            vc.press(UiKeyActions.LEFT);
            check(vc.rowLabels()[0].equals("AWB  A4 G3")&&vc.rowLabels()[1].equals("日光"),Arrays.toString(vc.rowLabels()));
            vc.press(UiKeyActions.LEFT);
            check(c.pair().equals("0/0")&&host.hint.contains("偏移已归零")&&vc.panel()==ViewfinderControls.Panel.WB,"← resets AWB to 0,0");
            vc.press(UiKeyActions.DOWN);check(c.values.get("whitebalance").equals("daylight")&&c.pair().equals("0/0"),"previewing daylight");
            // MENU on the list: preset and shifts as the list opened.
            vc.press(UiKeyActions.BACK);
            check(c.values.get("whitebalance").equals("auto")&&c.pair().equals("4/-3")&&s.memory().presets.get("auto").equals(v(4,-3)),
                "list MENU returns the preset and undoes the reset: "+c.values.get("whitebalance")+" "+c.pair());
            // The grid on another preset, kept with centre.
            vc.press(UiKeyActions.LEFT);vc.press(UiKeyActions.DOWN);vc.press(UiKeyActions.RIGHT);
            check(vc.title().equals("白平衡偏移 · 日光")&&vc.shiftGrid()[0]==0,"grid opens on the highlighted preset");
            vc.press(UiKeyActions.RIGHT);vc.press(UiKeyActions.OK);
            check(c.values.get("whitebalance").equals("daylight")&&c.pair().equals("1/0")&&s.memory().presets.get("daylight").equals(v(1,0)),"daylight A1 kept");
            // A half press closes the grid with the previewed point in effect.
            vc.press(UiKeyActions.LEFT);vc.press(UiKeyActions.RIGHT);vc.press(UiKeyActions.UP);
            vc.shutter(true);check(!vc.panelOpen()&&c.pair().equals("1/-1"),"shutter keeps the previewed point");
            // Mode change from settings: the shift follows the preset again.
            c.resetOnScene=true;
            ViewfinderControls nodial=new ViewfinderControls(e,null,new ControlLayout(Arrays.asList(ControlLayout.Input.DIAL1,ControlLayout.Input.DIAL2)),false,host);
            nodial.whiteBalanceShift(s);host.controls=nodial;
            nodial.press(UiKeyActions.DOWN);nodial.press(UiKeyActions.RIGHT);
            check(e.mode()!=ManualExposure.Mode.P&&c.values.get("whitebalance").equals("daylight")&&c.pair().equals("1/-1"),
                "mode change: preset and shift reapplied "+e.mode()+" "+c.values.get("whitebalance")+" "+c.pair());
            e.close();s.close();
            check(c.values.get("whitebalance").equals("auto")&&c.pair().equals("0/0"),"exit restores the native AWB pair");
        }
        // ---- grid: UI first, deferred coalesced writes -----------------------
        {
            Camera c=new Camera(false,true);ManualExposure e=new ManualExposure(c,null);
            WhiteBalanceShift s=open(c,e,new WhiteBalanceShift.Memory(),null,null);
            ViewfinderControlsTest.Host host=new ViewfinderControlsTest.Host();host.hold=true;
            ViewfinderControls vc=new ViewfinderControls(e,null,new ControlLayout(Arrays.asList(ControlLayout.Input.DIAL1,ControlLayout.Input.DIAL2)),true,host);
            host.controls=vc;vc.whiteBalanceShift(s);
            vc.press(UiKeyActions.LEFT);vc.press(UiKeyActions.RIGHT);
            int writes=c.shiftWrites,wb=host.wb;
            vc.press(UiKeyActions.RIGHT);
            check(c.shiftWrites==writes&&host.wb==wb&&vc.shiftGrid()[0]==1&&vc.whiteBalanceShiftText().equals("A1")&&c.pair().equals("0/0")&&host.scheduled==1,
                "grid key: dot and readout at once, 0 writes, no rebase");
            vc.press(UiKeyActions.RIGHT);vc.press(UiKeyActions.UP);vc.press(UiKeyActions.UP);vc.rotate(ControlLayout.Input.DIAL1,1);
            check(c.shiftWrites==writes&&vc.shiftGrid()[0]==3&&vc.shiftGrid()[1]==-2,"→→↑↑ + dial: still 0 writes");
            host.idle();check(c.shiftWrites==writes+1&&c.pair().equals("3/-2")&&host.wb==wb+1,"one coalesced write and one rebase");
            // Refused: the dot snaps back to the camera's pair.
            c.ignoreShift=true;vc.press(UiKeyActions.RIGHT);host.idle();
            check(host.failure!=null&&host.failure.startsWith("preview_WB_SHIFT")&&vc.shiftGrid()[0]==3&&vc.whiteBalanceShiftText().equals("A3 G2"),"refused point snaps back "+host.failure);
            c.ignoreShift=false;host.failure=null;
            // MENU: back to the list at once, the opening pair follows the frame.
            writes=c.shiftWrites;
            vc.press(UiKeyActions.DOWN);vc.press(UiKeyActions.BACK);
            check(vc.panel()==ViewfinderControls.Panel.WB&&c.shiftWrites==writes&&host.scheduled==2&&c.pair().equals("3/-2"),"grid MENU: list at once, 0 writes");
            host.idle();check(c.pair().equals("0/0")&&s.memory().presets.isEmpty(),"grid MENU restores after the frame");
            // Shutter in the grid writes the highlighted point first.
            vc.press(UiKeyActions.RIGHT);vc.press(UiKeyActions.LEFT);vc.press(UiKeyActions.DOWN);
            check(c.pair().equals("0/0"),"not written yet");
            vc.shutter(true);check(c.pair().equals("-1/1")&&!vc.panelOpen()&&!vc.writePending(),"shutter flushes the grid point");
            // closePanel drops a pending point.
            vc.press(UiKeyActions.LEFT);vc.press(UiKeyActions.RIGHT);vc.press(UiKeyActions.RIGHT);vc.closePanel();
            host.idle();check(c.pair().equals("-1/1")&&!vc.writePending(),"closePanel drops the pending point");
            check(host.failure==null,"no failures: "+host.failure);
            e.close();s.close();
        }
        System.out.println("WhiteBalanceShiftTest PASS");
    }
    private static Map<String,WhiteBalanceShift.Value> withDaylight(WhiteBalanceShift.Memory m){
        Map<String,WhiteBalanceShift.Value> out=new LinkedHashMap<String,WhiteBalanceShift.Value>(m.presets);
        out.put("daylight",v(1,-1));return out;
    }
}

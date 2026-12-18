package io.github.englandlobster.lutcamera;

import java.util.Arrays;
import java.util.Map;

public final class WhiteBalanceKelvinTest {
    private static final String MODE=WhiteBalanceKelvin.MODE,KEY=WhiteBalanceKelvin.KEY,MIN=WhiteBalanceKelvin.MIN,MAX=WhiteBalanceKelvin.MAX;
    private static final String WB=WhiteBalanceShift.WB,LB=WhiteBalanceShift.LB,CC=WhiteBalanceShift.CC;

    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    private static final class Store implements WhiteBalanceKelvin.Store {
        String original,left,requested;
        int remembered;
        boolean allow=true;
        public boolean save(Map<String,String> nativeValues,Map<String,String> observed,Map<String,String> target){
            if(!allow)return false;
            original=NativeSettings.encode(nativeValues);
            left=NativeSettings.encode(observed);
            requested=NativeSettings.encode(target);
            return true;
        }
        public boolean remember(int kelvin){remembered=kelvin;return true;}
        NativeSettings.Pending pending(){return NativeSettings.Pending.decode(original,left);}
    }
    private static final class Camera extends ManualExposureTest.Camera implements WhiteBalanceKelvin.Driver,WhiteBalanceShift.Driver {
        int kelvinWrites;
        boolean partial,hideInactive;
        Store store;
        Camera(String preset){
            super("program-auto");
            values.put(WB,preset);values.put(KEY,"2500");values.put(MIN,"2500");values.put(MAX,"9900");
            values.put(LB,"2");values.put(CC,"-1");
            for(String axis:Arrays.asList(LB,CC)){values.put("min-"+axis,"-7");values.put("max-"+axis,"7");}
        }
        int kelvin(){return WhiteBalanceKelvin.number(values.get(KEY));}
        public Map<String,String> readKelvin(){
            Map<String,String> p=read();
            if(hideInactive&&!MODE.equals(p.get(WB)))p.remove(KEY);
            return p;
        }
        public Map<String,String> setWhiteBalanceKelvin(int kelvin,Map<String,String> wb){
            check(MODE.equals(values.get(WB)),"write while the color-temp slot is active");
            check(Integer.toString(kelvin).equals(NativeSettings.decode(store.requested).get(KEY)),"journal exists before camera write");
            kelvinWrites++;
            values.put(KEY,Integer.toString(kelvin));
            // Model a body whose K setter resets both axes unless they travel with the write.
            values.put(LB,partial||wb.get(LB)==null?"0":wb.get(LB));
            values.put(CC,partial||wb.get(CC)==null?"0":wb.get(CC));
            return read();
        }
        public void setWhiteBalanceShift(String preset,int ab,int gm){
            if(preset!=null)values.put(WB,preset);
            values.put(LB,Integer.toString(ab));values.put(CC,Integer.toString(gm));
        }
    }
    private static final class Session {
        final ManualExposure exposure;
        final WhiteBalanceKelvin kelvin;
        final WhiteBalanceShift shift;
        final ViewfinderControls controls;
        final ViewfinderControlsTest.Host host=new ViewfinderControlsTest.Host();
        Session(Camera camera,Store store,NativeSettings.Pending exposurePending,NativeSettings.Pending shiftPending)throws Exception{
            camera.store=store;
            Map<String,String> first=camera.readKelvin();
            Map<String,String> wanted=NativeSettings.decode(store.requested);
            kelvin=new WhiteBalanceKelvin(camera,null,store,first,store.remembered,store.pending(),wanted);
            exposure=new ManualExposure(camera,null);exposure.whiteBalanceKelvin(kelvin.available());
            exposure.open(new ManualExposure.Memory(),true,exposurePending);
            kelvin.captureNative(exposure.whiteBalance());
            shift=new WhiteBalanceShift(camera,null);
            shift.open(first,null,WhiteBalanceKelvin.recoverShift(first,shiftPending,wanted));
            shift.follow();
            kelvin.follow(exposure.whiteBalance());
            controls=new ViewfinderControls(exposure,null,new ControlLayout(Arrays.asList(ControlLayout.Input.DIAL1,ControlLayout.Input.DIAL2)),true,host);
            controls.whiteBalanceShift(shift);controls.whiteBalanceKelvin(kelvin);
            host.controls=controls;host.hold=true;
        }
        void openEditor(){
            controls.press(UiKeyActions.LEFT);
            String[] rows=controls.rowLabels();
            int at=0;while(!rows[at].startsWith("色温"))at++;
            check(rows[at].contains("K"),"WB list shows the slot's K value");
            controls.rotate(ControlLayout.Input.DIAL2,at-controls.selected());
            controls.press(UiKeyActions.RIGHT);
            check(controls.panel()==ViewfinderControls.Panel.WB_KELVIN,"right opens color temperature");
        }
        void close()throws Exception{
            kelvin.restoreSlot();
            exposure.close();
            shift.close(kelvin.changedNative());
            kelvin.finishRestore();
        }
    }

    private static void capabilities()throws Exception{
        Camera camera=new Camera("auto");
        Map<String,String> values=camera.read();
        WhiteBalanceKelvin.Range range=WhiteBalanceKelvin.probe(values);
        check(range!=null&&range.step==100,"Sony default uses 100 K");
        check(range.move(2500,74)==9900&&range.move(9900,1)==9900&&range.move(2500,-1)==2500,"75 aligned positions with hard ends");
        values.put(WhiteBalanceKelvin.STEP,"200");values.put(MAX,"9950");
        range=WhiteBalanceKelvin.probe(values);
        check(range.move(2551,0)==2500&&range.move(2699,0)==2700&&range.move(9900,Integer.MAX_VALUE)==9900,
            "advertised step, min-relative quantization and no unaligned high detent");
        values.put(MIN,"0");check(WhiteBalanceKelvin.probe(values)==null,"nonpositive minimum");
        values.put(MIN,"9000");values.put(MAX,"8000");check(WhiteBalanceKelvin.probe(values)==null,"inverted range");
        values.remove(MAX);check(WhiteBalanceKelvin.probe(values)==null,"missing maximum");
        values.put(MAX,"garbled");check(WhiteBalanceKelvin.probe(values)==null,"invalid maximum");
        values=camera.read();values.put("whitebalance-values","auto,color-temp-extra");
        check(WhiteBalanceKelvin.probe(values)==null,"mode is an exact token");
        camera.values.remove(MIN);
        Session unsupported=new Session(camera,new Store(),null,null);
        check(!unsupported.exposure.whiteBalanceValues().contains(MODE),"unsupported mode hidden from selectable presets");
        unsupported.controls.press(UiKeyActions.LEFT);unsupported.controls.press(UiKeyActions.RIGHT);
        check(unsupported.controls.panel()==ViewfinderControls.Panel.WB_SHIFT&&camera.kelvinWrites==0,"normal shift intact when K is unavailable");
        Camera kelvinOnly=new Camera(MODE);kelvinOnly.values.remove("min-"+LB);kelvinOnly.values.remove("min-"+CC);
        Session noShift=new Session(kelvinOnly,new Store(),null,null);
        noShift.openEditor();noShift.controls.press(UiKeyActions.RIGHT);noShift.controls.press(UiKeyActions.UP);
        noShift.host.idle();
        check(noShift.controls.panel()==ViewfinderControls.Panel.WB_KELVIN&&kelvinOnly.kelvin()==2600,"Kelvin capability independent of grid");
    }

    private static void missingReadback()throws Exception{
        Camera camera=new Camera(MODE);
        camera.values.remove(KEY);
        Store store=new Store();
        store.remembered=5600;
        Session session=new Session(camera,store,null,null);
        check(session.kelvin.available()&&session.kelvin.value()==5600&&session.kelvin.readout()==0
            &&camera.kelvinWrites==0&&!session.controls.showingKelvin()
            &&!session.controls.whiteBalanceText().contains("5600"),"remembered K is not a camera readout");
        camera.values.put(KEY,"4500");
        session.kelvin.follow(MODE);
        check(camera.kelvinWrites==1&&session.controls.whiteBalanceText().equals("5600K"),"a verified write can show remembered K");
    }

    private static void interaction()throws Exception{
        Camera camera=new Camera("auto");
        Store store=new Store();
        Session s=new Session(camera,store,null,null);
        s.openEditor();
        int writes=camera.writes;
        for(int i=1;i<=74;i++){
            if(i%2==0)s.controls.press(UiKeyActions.UP);
            else s.controls.rotate(ControlLayout.Input.DIAL1,1);
            check(s.controls.shownKelvin()==2500+i*100&&s.controls.showingKelvin(),"every detent is visible");
        }
        check(camera.writes==writes&&camera.kelvinWrites==0&&s.host.scheduled==1,"no camera I/O during burst");
        s.host.idle();
        check(camera.kelvinWrites==1&&camera.kelvin()==9900&&s.controls.whiteBalanceText().equals("9900K"),"one merged and verified write");
        s.controls.press(UiKeyActions.RIGHT);
        s.controls.press(UiKeyActions.RIGHT);
        s.controls.press(UiKeyActions.UP);
        check(s.controls.whiteBalanceShiftText().equals("A1 G1")&&camera.kelvinWrites==1,"shift grid moves immediately");
        s.host.idle();
        check(s.shift.value().equals(new WhiteBalanceShift.Value(1,-1))&&camera.kelvin()==9900&&camera.kelvinWrites==2,"one combined K/shift transaction");
        s.controls.press(UiKeyActions.BACK);
        check(s.controls.panel()==ViewfinderControls.Panel.WB&&s.host.scheduled==2&&camera.kelvin()==9900,"cancel draws before rollback");
        s.host.idle();
        check("auto".equals(camera.values.get(WB))&&camera.kelvin()==2500&&s.shift.value().equals(new WhiteBalanceShift.Value(2,-1))
            &&store.remembered==0,"cancel restores mode, slot and shifts without changing the remembered K");
        s.controls.press(UiKeyActions.RIGHT);s.controls.rotate(ControlLayout.Input.DIAL2,30);
        s.controls.press(UiKeyActions.OK);
        check(s.controls.panel()==ViewfinderControls.Panel.NONE&&s.controls.whiteBalanceText().equals("5500K")&&store.remembered==0,
            "confirm closes immediately and shows the pending K");
        s.host.idle();
        check(camera.kelvin()==5500&&store.remembered==5500,"confirmed preference");
        s.openEditor();s.controls.press(UiKeyActions.DOWN);s.controls.shutter(true);
        check(s.controls.panel()==ViewfinderControls.Panel.NONE&&camera.kelvin()==5400&&store.remembered==5400,"half press commits before returning");
        s.close();
        check(camera.kelvin()==2500&&"auto".equals(camera.values.get(WB))&&"2".equals(camera.values.get(LB))
            &&"-1".equals(camera.values.get(CC))&&store.pending()==null,"native K/mode/pair restored and ledger cleared");
        camera.values.put(WB,MODE);
        Session next=new Session(camera,store,null,null);
        check(camera.kelvin()==5400&&next.controls.whiteBalanceText().equals("5400K"),"preference reapplied across sessions");
        next.close();
    }

    private static void recovery()throws Exception{
        Camera camera=new Camera(MODE);
        Store store=new Store();
        Session s=new Session(camera,store,null,null);
        store.allow=false;
        try{s.kelvin.set(3400);throw new AssertionError("recovery storage refused");}
        catch(java.io.IOException expected){check(camera.kelvinWrites==0&&camera.kelvin()==2500,"no write without the ledger");}
        store.allow=true;
        s.kelvin.set(3500);
        // A kill after the next combined camera write but before readback.
        Map<String,String> requested=new java.util.LinkedHashMap<String,String>(WhiteBalanceKelvin.token(4500));
        requested.put(LB,"5");requested.put(CC,"-3");
        store.save(WhiteBalanceKelvin.token(2500),WhiteBalanceKelvin.token(3500),requested);
        camera.setWhiteBalanceKelvin(4500,requested);
        NativeSettings.Pending shift=new NativeSettings.Pending(s.shift.original(),s.shift.left());
        Session next=new Session(camera,store,null,shift);
        next.close();
        check(camera.kelvin()==2500&&"2".equals(camera.values.get(LB))&&"-1".equals(camera.values.get(CC))
            &&store.pending()==null,"crash recovery adopts a requested write and restores native K and both axes");
        store.save(WhiteBalanceKelvin.token(2500),WhiteBalanceKelvin.token(3500),null);
        camera.values.put(KEY,"6500");
        Session changedNatively=new Session(camera,store,null,null);
        changedNatively.close();
        check(camera.kelvin()==6500&&store.pending()==null,"a later native-camera change wins");

        camera.values.put(WB,"auto");
        camera.hideInactive=true;
        store.save(WhiteBalanceKelvin.token(2500),WhiteBalanceKelvin.token(6500),null);
        Session inactive=new Session(camera,store,null,null);
        inactive.close();
        check(camera.kelvin()==2500&&"auto".equals(camera.values.get(WB))&&store.pending()==null,
            "crash recovery visits an inactive slot whose readback is only visible in color-temp");

        camera.values.put(WB,MODE);
        Session failure=new Session(camera,store,null,null);
        camera.partial=true;
        try{failure.kelvin.set(4500);throw new AssertionError("partial firmware write accepted");}
        catch(java.io.IOException expected){
            check(store.pending()!=null&&camera.kelvin()==4500,"partial write detected, resulting value recorded");
        }
        camera.partial=false;
        failure.close();
        check(camera.kelvin()==2500&&"2".equals(camera.values.get(LB))&&"-1".equals(camera.values.get(CC)),
            "restore repairs K and the reset axes after partial application");
    }

    public static void main(String[] args)throws Exception{I18n.force("zh");
        capabilities();
        missingReadback();interaction();recovery();
        System.out.println("WhiteBalanceKelvinTest PASS: capability, detent burst, offsets, cancel, commit, persistence and native recovery");
    }
}

package io.github.englandlobster.lutcamera;

import static io.github.englandlobster.lutcamera.HalfPressFocus.Action.*;
import static io.github.englandlobster.lutcamera.HalfPressFocus.Driver.*;

public final class HalfPressFocusTest {
    private static void check(boolean result,String context){
        if(!result)throw new AssertionError(context);
    }
    public static void main(String[] args){
        platformLayers();
        focusModes();
        halfThenFull();
        fullOnlyAndCleanup();
        System.out.println("PASS HalfPressFocusTest (27 camera bodies, AF ownership, key order and cleanup)");
    }
    private static void platformLayers(){
        // docs/compatibility/firmware-sources.json (HX90V shares the HX90 layer).
        String[][] bodies={
            {"NEX-5R","1.1"},{"NEX-5T","1.1"},{"NEX-6","1.1"},
            {"ILCE-5000","2.3"},{"ILCE-5100","2.7"},{"ILCE-6000","2.4"},
            {"ILCE-6300","2.15"},{"ILCE-6500","2.17"},
            {"ILCE-7","2.3"},{"ILCE-7M2","2.10"},{"ILCE-7R","2.3"},
            {"ILCE-7RM2","2.14"},{"ILCE-7S","2.6"},{"ILCE-7SM2","2.14"},
            {"DSC-HX60","2.4"},{"DSC-HX60V","2.4"},{"DSC-HX90","2.13"},
            {"DSC-HX90V","2.13"},{"DSC-HX400","2.4"},{"DSC-HX400V","2.4"},
            {"DSC-RX1RM2","2.14"},{"DSC-RX10M2","2.14"},{"DSC-RX10M3","2.15"},
            {"DSC-RX100M3","2.6"},{"DSC-RX100M4","2.14"},{"DSC-RX100M5","2.16"},
            {"DSC-WX500","2.13"}
        };
        check(bodies.length==27,"all supported bodies");
        int appBodies=0;
        for(String[] body:bodies){
            HalfPressFocus.Driver expected=body[0].startsWith("NEX-")?APP:FIRMWARE;
            check(HalfPressFocus.driver(body[1],true)==expected,body[0]+" original-colour path");
            check(HalfPressFocus.driver(body[1],false)==FIRMWARE,body[0]+" other path");
            if(expected==APP)appBodies++;
        }
        check(appBodies==3,"three PF1 bodies");
        check(HalfPressFocus.driver("1.0",true)==APP,"NEX-5R initial firmware");
        for(String invalid:new String[]{null,"","1","1.","1.x","1.1.1",".1","null","0.1","-1.1","1.-1","99.0","2147483648.0"}){
            check(HalfPressFocus.driver(invalid,true)==FIRMWARE,"safe fallback for "+invalid);
        }
    }
    private static void focusModes(){
        HalfPressFocus mf=new HalfPressFocus(APP);
        check(mf.s1Down("manual")==NONE&&mf.s2Down(true,"manual")==NONE,"MF leaves the lens alone");
        check(mf.shutter(1)==NONE&&!mf.requested(),"no AF to cancel");
        for(String mode:new String[]{"auto","dmf","af-s","af-c","continuous-picture"}){
            HalfPressFocus af=new HalfPressFocus(APP);
            check(af.s1Down(mode)==START,"AF for "+mode);
            check(af.s1Up(true)==CANCEL,"READY release for "+mode);
        }
        check(!HalfPressFocus.wants(null)&&!HalfPressFocus.wants("fixed")&&!HalfPressFocus.wants("unknown"),"unknown focus modes");
        HalfPressFocus nativeAf=new HalfPressFocus(FIRMWARE);
        check(nativeAf.s1Down("auto")==NONE&&nativeAf.s2Down(true,"dmf")==NONE,"firmware owns AF");
        check(nativeAf.s1Up(false)==NONE&&nativeAf.shutter(1)==NONE&&nativeAf.pause(false)==NONE
            &&nativeAf.close()==NONE,"firmware path issues no camera actions");
    }
    private static void halfThenFull(){
        HalfPressFocus af=new HalfPressFocus(APP);
        check(af.s1Down("auto")==START&&af.pending(),"first half press");
        long token=af.request();
        check(af.s1Down("auto")==NONE&&af.s2Down(true,"auto")==NONE,"S1 / S2 share one request");
        check(af.s1Up(false)==NONE&&af.pending(),"no AF cancel in ARMED");
        check(af.pause(true)==NONE&&af.pending(),"pause leaves exposure alone");
        check(af.shutter(1)==CANCEL&&!af.requested(),"firmware cancellation ends pending AF");
        check(af.s1Down("auto")==START,"new half press after cancellation");
        af.afDone(token);
        check(af.pending(),"late public callback cannot affect the new request");
        af.afDone(af.request());
        check(!af.pending()&&af.requested(),"completed AF stays held");
        check(af.s1Up(true)==CANCEL,"READY release unlocks completed AF");
        check(af.s1Down("auto")==START,"new half press after release");
        af.afDone(af.request());
        check(af.s2Down(true,"auto")==NONE&&af.shutter(0)==NONE,"shot keeps the held S1 lock without interrupting exposure");
        check(af.s1Up(false)==NONE&&af.requested(),"release during RAW/save defers AF cancellation");
        check(af.ready()==CANCEL&&!af.requested()&&af.ready()==NONE,"rearm releases the deferred AF lock once");
    }
    private static void fullOnlyAndCleanup(){
        HalfPressFocus af=new HalfPressFocus(APP);
        check(af.s2Down(false,"dmf")==START,"direct S2 recovers missing S1");
        check(af.s2Down(false,"dmf")==NONE&&af.s1Down("dmf")==NONE,"late keys never repeat a request during the shot");
        check(af.shutter(2)==CANCEL,"error cleans pending AF");
        check(af.s1Down("auto")==START&&af.pause(false)==CANCEL,"pause and gallery release pending AF");
        check(af.s1Down("auto")==START,"can compose again");
        af.requestFailed(af.request());
        check(af.s2Down(true,"auto")==START,"S2 can retry after rejected AF RPC");
        af.afDone(af.request());
        check(af.shutter(1)==CANCEL,"a canceled shot releases the app-owned AF lock");
        check(af.s1Down("auto")==START&&af.close()==CANCEL,"close cancels pending AF");
        check(af.close()==NONE&&af.s1Down("auto")==NONE&&af.s2Down(false,"auto")==NONE,"closed is terminal");
    }
}

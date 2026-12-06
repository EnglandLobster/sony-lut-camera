package io.github.englandlobster.lutcamera;

import static io.github.englandlobster.lutcamera.Pf1ShutterProtocol.Path.*;

public final class Pf1ShutterProtocolTest {
    private static void check(boolean result,String context){
        if(!result)throw new AssertionError(context);
    }

    public static void main(String[] args)throws Exception{
        platformLayers();
        fallback();
        pictureReview();
        System.out.println("PASS Pf1ShutterProtocolTest (27 bodies, in-session fallback, late exposure, review control)");
    }

    private static void platformLayers(){
        // PROP_VERSION_PLATFORM from docs/compatibility/firmware-sources.json.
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
        int nativeCount=0,rawCount=0;
        for(String[] body:bodies){
            boolean nativeJpeg=Pf1ShutterProtocol.path(body[1])==NATIVE_JPEG;
            check(nativeJpeg==body[0].startsWith("NEX-"),body[0]+" "+body[1]);
            if(nativeJpeg)nativeCount++;else rawCount++;
        }
        check(nativeCount==3&&rawCount==24,"three native-JPEG and 24 RAW-sequence bodies");
        for(String version:new String[]{null,"","1","x.y","0.1","-1.1","1.","3.0"})
            check(Pf1ShutterProtocol.path(version)==RAW_SEQUENCE,"fallback platform "+version);
        check(Pf1ShutterProtocol.path("1.0")==NATIVE_JPEG,"initial PF1 firmware");
    }

    private static void fallback(){
        check(!Pf1ShutterProtocol.qualifiesCancellation(120,"auto",false),"fast unfocused tap is not a fallback");
        check(Pf1ShutterProtocol.qualifiesCancellation(1000,"auto",false),"held full press qualifies");
        check(Pf1ShutterProtocol.qualifiesCancellation(120,"manual",false),"MF cancellation qualifies");
        check(Pf1ShutterProtocol.qualifiesCancellation(120,"auto",true),"focused full press qualifies");
        Pf1ShutterProtocol session=new Pf1ShutterProtocol();
        check(session.live(true)&&!session.live(false)&&!session.take(),"start direct");
        check(!session.canceled(false,true),"S1 cancellation ignored");
        check(!session.canceled(true,false),"unqualified quick release ignored");
        check(session.canceled(true,true)&&session.switching()&&!session.live(true),"real S2 cancel stops direct");
        check(!session.take()&&!session.canceled(true,true),"await stop acknowledgement");
        check(session.stopped()&&!session.stopped(),"one retry after acknowledgement");
        check(session.software()&&session.take()&&!session.take(),"one ordinary take in flight");
        session.exposed();
        check(!session.takeEnded(),"exposed take cannot be canceled on exit");
        check(session.take()&&session.takeEnded()&&!session.takeEnded(),"unconfirmed take ends only once");
        check(!session.canceled(true,true),"no switch from software");

        Pf1ShutterProtocol success=new Pf1ShutterProtocol();
        success.exposed();
        check(!success.canceled(true,true),"previous exposure keeps direct");
        Pf1ShutterProtocol late=new Pf1ShutterProtocol();
        check(late.canceled(true,true),"switch started");
        late.exposed();
        check(!late.switching()&&!late.stopped()&&!late.take(),"queued exposure supersedes retry");

        PreJpegGate gate=new PreJpegGate();
        gate.preview();gate.nativeReady();
        check(gate.arm()&&gate.busy(),"native arms directly from preview");
        gate.nativeExposed();
        check(!gate.cancelShutter()&&gate.busy(),"published shutter owns its JPEG");
        gate.nativeSaved();
        check(gate.beginRearm(gate.shot())&&gate.rearmed(gate.shot()),"native shot rearms");
    }

    private static void pictureReview()throws Exception{
        final int[] time={2},detach={0};
        PictureReviewHold hold=new PictureReviewHold();
        check(hold.disable(new PictureReviewHold.Driver(){
            public int time(){return time[0];}
            public void set(int seconds){time[0]=seconds;}
            public void detach(){detach[0]++;}
        })==2&&time[0]==0&&hold.attached(),"review off before shutter");
        check(hold.restore()&&time[0]==2&&detach[0]==1&&!hold.attached(),"review time restored and detached");
    }
}

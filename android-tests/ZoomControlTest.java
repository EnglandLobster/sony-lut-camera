package io.github.englandlobster.lutcamera;

public final class ZoomControlTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}

    static final class Drive implements ZoomControl.Drive {
        int max=3,starts,stops,direction=-1,speed=-1;boolean failStop;
        public int maxSpeed(){return max;}
        public void start(int d,int s){starts++;direction=d;speed=s;}
        public void stop()throws Exception{if(failStop)throw new IllegalStateException("stop refused");stops++;}
    }
    static final class Log implements ZoomControl.Log {
        StringBuilder events=new StringBuilder();
        public void log(String name,String detail){events.append(name).append(':').append(detail).append(';');}
    }

    public static void main(String[] args)throws Exception{
        // Sony AppRoot.USER_KEYCODE: 610 tele, 611 wide, 645 release.
        check(ZoomControl.key(610)==ZoomControl.TELE&&ZoomControl.key(611)==ZoomControl.WIDE
            &&ZoomControl.key(645)==ZoomControl.RELEASE&&ZoomControl.key(648)==ZoomControl.NONE,"lever codes");

        Drive drive=new Drive();Log log=new Log();
        ZoomControl zoom=new ZoomControl(drive,log);
        check(zoom.available()&&zoom.speed()==3,"speed comes from the camera");
        zoom.press(ZoomControl.TELE,1000);
        check(zoom.running()&&drive.starts==1&&drive.direction==ZoomControl.DIRECTION_TELE&&drive.speed==3,"tele drives");
        zoom.press(ZoomControl.TELE,1050);
        check(drive.starts==1,"a repeated lever event does not restart");
        check(zoom.release(1100)==150,"a short flick keeps the drive running");
        zoom.stopNow(1300);
        check(!zoom.running()&&drive.stops==1&&log.events.toString().contains("held_ms=300"),"stopped after the minimum run: "+log.events);

        zoom.press(ZoomControl.WIDE,2000);
        check(drive.direction==ZoomControl.DIRECTION_WIDE&&drive.starts==2,"wide drives");
        check(zoom.release(2300)==0,"a held lever stops at once");
        zoom.stopNow(2300);
        check(drive.stops==2,"second stop");

        // Releasing before the minimum and pressing the other way replaces it.
        zoom.press(ZoomControl.TELE,3000);
        check(zoom.release(3100)==150,"flick delay");
        zoom.press(ZoomControl.WIDE,3120);
        check(drive.stops==3&&drive.starts==4&&drive.direction==ZoomControl.DIRECTION_WIDE,"switch stops the old direction");
        zoom.stopNow(3400);

        // A refused stop keeps the state: the lens may still move, so the
        // next stop tries again instead of forgetting it.
        zoom.press(ZoomControl.TELE,4000);drive.failStop=true;
        boolean thrown=false;try{zoom.stopNow(4300);}catch(IllegalStateException e){thrown=true;}
        check(thrown&&zoom.running()&&log.events.toString().contains("zoom_stop_failed"),"failed stop stays running: "+log.events);
        drive.failStop=false;int stopsBefore=drive.stops;zoom.stopNow(4400);
        check(!zoom.running()&&drive.stops==stopsBefore+1,"the retry stops the drive");

        Drive none=new Drive();none.max=0;
        ZoomControl unavailable=new ZoomControl(none,new Log());
        check(!unavailable.available(),"no power zoom");

        // Which bodies get the lever and keep their ring (M1): a reported
        // lever, or on API10 (property unreadable) a fixed-lens DSC- with
        // power zoom. E-mount bodies with a PZ lens (A6300 + 16-50: speed 8)
        // keep Sony's own handling.
        check(ZoomControl.leverBody(Boolean.TRUE,0,"ILCE-6300"),"reported lever");
        check(!ZoomControl.leverBody(Boolean.FALSE,8,"DSC-RX100M5"),"reported no lever wins");
        check(!ZoomControl.leverBody(null,8,"ILCE-6300"),"E-mount PZ lens: not intercepted");
        check(!ZoomControl.leverBody(null,8,"ILCE-7RM2")&&!ZoomControl.leverBody(null,8,"NEX-6"),"other interchangeable bodies");
        check(ZoomControl.leverBody(null,8,"DSC-RX100M3")&&ZoomControl.leverBody(null,1,"DSC-HX60V"),"API10 fixed-lens fallback");
        check(!ZoomControl.leverBody(null,0,"DSC-RX100M3")&&!ZoomControl.leverBody(null,8,null),"fallback needs power zoom and a model");
        check(ZoomControl.cameraOwnsRing(true,"DSC-RX100M5")&&!ZoomControl.cameraOwnsRing(false,"DSC-RX100M5"),"RX100 V ring");
        check(!ZoomControl.cameraOwnsRing(true,"ILCE-6300")&&!ZoomControl.cameraOwnsRing(true,null),"ring only on fixed-lens DSC");
        // All 27 supported bodies by layer, never by a single model. Layer 1:
        // the reported lever decides. Layer 2 (property unreadable, NEX API10):
        // only fixed-lens DSC- with power zoom. Layer 3: interchangeable-lens
        // alpha / NEX and the RX1R II prime are never intercepted without a lever.
        String[] interchangeable={"ILCE-7","ILCE-7M2","ILCE-7R","ILCE-7RM2","ILCE-7S","ILCE-7SM2","ILCE-5000","ILCE-5100","ILCE-6000","ILCE-6300","ILCE-6500","NEX-5R","NEX-5T","NEX-6"};
        String[] fixedZoom={"DSC-RX100M3","DSC-RX100M4","DSC-RX100M5","DSC-RX10M2","DSC-RX10M3","DSC-HX60","DSC-HX60V","DSC-HX90","DSC-HX90V","DSC-HX400","DSC-HX400V","DSC-WX500"};
        check(interchangeable.length+fixedZoom.length+1==27,"27 supported models");
        for(String m:interchangeable){
            check(!ZoomControl.leverBody(null,8,m)&&!ZoomControl.leverBody(Boolean.FALSE,8,m),m+": PZ lens without a body lever stays Sony's");
            check(!ZoomControl.cameraOwnsRing(true,m)&&!ZoomControl.fixedLens(m),m+": no camera-owned control ring");
        }
        for(String m:fixedZoom){
            check(ZoomControl.leverBody(null,8,m)&&ZoomControl.leverBody(Boolean.TRUE,8,m),m+": lever by property or the fixed-lens fallback");
            check(!ZoomControl.leverBody(Boolean.FALSE,8,m),m+": a reported missing lever wins");
            check(ZoomControl.cameraOwnsRing(true,m)&&!ZoomControl.cameraOwnsRing(false,m),m+": ring only when reported");
        }
        check(!ZoomControl.leverBody(null,0,"DSC-RX1RM2")&&!ZoomControl.leverBody(Boolean.FALSE,0,"DSC-RX1RM2"),"RX1R II prime: no zoom");
        check(ZoomControl.leverBody(Boolean.TRUE,8,"ILCE-5100"),"a body that reports a lever (A5000/A5100 with a PZ lens) gets it");
        // The read-only focal readout follows the optics, on any body.
        check(ZoomControl.gauge(8)&&ZoomControl.gauge(1)&&!ZoomControl.gauge(0)&&!ZoomControl.gauge(-1),"gauge for any power zoom");
        System.out.println("ZoomControlTest passed: codes, drive, flick, switch, failed stop, lever and ring gates, 27-model layers");
    }
}

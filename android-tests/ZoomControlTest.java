package io.github.englandlobster.lutcamera;

public final class ZoomControlTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}

    static final class Drive implements ZoomControl.Drive {
        int max=3,starts,stops,direction=-1,speed=-1;
        public int maxSpeed(){return max;}
        public void start(int d,int s){starts++;direction=d;speed=s;}
        public void stop(){stops++;}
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

        Drive none=new Drive();none.max=0;
        ZoomControl unavailable=new ZoomControl(none,new Log());
        check(!unavailable.available(),"no power zoom");
    }
}

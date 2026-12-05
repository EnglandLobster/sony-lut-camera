package io.github.englandlobster.lutcamera;

/** AF ownership for one camera session. Call from the camera's UI looper. */
final class HalfPressFocus {
    enum Driver {
        APP("app"), FIRMWARE("firmware");
        final String label;
        Driver(String label){this.label=label;}
    }
    enum Action { NONE, START, CANCEL }
    private enum State { IDLE, REQUESTED, DONE, CLOSED }

    final Driver driver;
    private State state=State.IDLE;
    private boolean held,armed;
    private long request;

    HalfPressFocus(Driver driver){this.driver=driver;}

    /** Sony Environment.getVersionOfHW uses the first component of HW.API. */
    private static int hardware(String version){
        if(version==null)return -1;
        int dot=version.indexOf('.');
        if(dot<=0||dot==version.length()-1)return -1;
        try{
            int hw=Integer.parseInt(version.substring(0,dot));
            int api=Integer.parseInt(version.substring(dot+1));
            return hw>0&&api>=0?hw:-1;
        }catch(NumberFormatException invalid){return -1;}
    }
    static Driver driver(String version,boolean directShutter){
        return directShutter&&hardware(version)==1?Driver.APP:Driver.FIRMWARE;
    }

    /** Sony reports AF-S and AF-C separately via af-mode, with focus-mode=auto. */
    static boolean wants(String focusMode){
        return "auto".equals(focusMode)||"dmf".equals(focusMode)
            ||"af-s".equals(focusMode)||"af-c".equals(focusMode)
            ||"continuous-picture".equals(focusMode);
    }

    boolean needsRequest(){return driver==Driver.APP&&state==State.IDLE;}
    boolean requested(){return state==State.REQUESTED||state==State.DONE;}
    boolean pending(){return state==State.REQUESTED;}
    long request(){return request;}

    Action s1Down(String focusMode){
        held=true;
        return armed?Action.NONE:start(focusMode);
    }
    Action s1Up(boolean cameraReady){
        held=false;
        return cameraReady?ready():Action.NONE;
    }
    Action s2Down(boolean s1Held,String focusMode){
        if(driver!=Driver.APP||state==State.CLOSED||armed)return Action.NONE;
        held=s1Held;
        armed=true;
        return start(focusMode);
    }
    private Action start(String focusMode){
        if(!needsRequest()||!wants(focusMode))return Action.NONE;
        state=State.REQUESTED;
        request++;
        return Action.START;
    }
    void afDone(long token){
        if(token==request&&pending())state=State.DONE;
    }
    void requestFailed(long token){
        if(token==request&&pending())state=State.IDLE;
    }
    Action shutter(int status){
        armed=false;
        // A successful shot owns the lens until the camera is ready again.
        if(status==0)return Action.NONE;
        return reset(requested()?Action.CANCEL:Action.NONE);
    }
    Action ready(){
        return !held&&!armed&&requested()?reset(Action.CANCEL):Action.NONE;
    }
    Action pause(boolean exposureInProgress){
        held=false;
        if(exposureInProgress)return Action.NONE;
        armed=false;
        return reset(requested()?Action.CANCEL:Action.NONE);
    }
    Action close(){
        Action action=pause(false);
        state=State.CLOSED;
        return action;
    }
    private Action reset(Action action){
        if(state!=State.CLOSED)state=State.IDLE;
        return action;
    }
}

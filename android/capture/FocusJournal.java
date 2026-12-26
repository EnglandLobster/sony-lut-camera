package io.github.englandlobster.lutcamera;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Bounded AF diagnostics for the capture journal and REPORT.ZIP. */
final class FocusJournal {
    private static final int MAX_EVENTS=40,MAX_INDEXES=12;
    private static final long CONTINUOUS_INTERVAL_MS=250;
    private final FocusControls.Log log;
    private final Set<String> modes=new HashSet<String>();
    private int events,magnifierEvents;
    private long started=-1,lastContinuous=-1;

    FocusJournal(FocusControls.Log log){this.log=log;}

    /** Once per session: which Sony AF listeners this body accepted. */
    void listeners(java.util.List<String> registered,java.util.List<String> unavailable){
        log.log("af_listeners","registered="+registered+" unavailable="+unavailable);
    }

    void areas(FocusCameraInfo.Areas value){
        if(value!=null&&modes.add(value.mode))log.log("af_areas",value.summary());
    }

    void start(long now){
        started=now;
        event("af_start","status="+FocusFeedback.WORKING+" index=[] ms=0");
    }

    void done(int status,int[] indexes,long now){
        if(status==FocusFeedback.CONTINUOUS){
            if(lastContinuous>=0&&now-lastContinuous<CONTINUOUS_INTERVAL_MS)return;
            lastContinuous=now;
        }
        if(events>=MAX_EVENTS)return;
        String index="[]";
        if(indexes!=null){
            index=Arrays.toString(indexes.length<=MAX_INDEXES?indexes:Arrays.copyOf(indexes,MAX_INDEXES));
            if(indexes.length>MAX_INDEXES)index+=" total="+indexes.length;
        }
        long duration=started<0?-1:Math.max(0,now-started);
        if(status!=FocusFeedback.WORKING)started=-1;
        event("af_done","status="+status+" index="+index+" ms="+duration);
    }

    /** Once per session: focus magnification capabilities read from CameraEx. */
    void magnifierCaps(String detail){log.log("af_mag_caps",detail);}
    /** Its own budget: turning the ring never uses up the AF lines. */
    void magnifier(String name,String detail){
        if(magnifierEvents>=MAX_EVENTS)return;
        magnifierEvents++;
        log.log(name,detail);
    }

    private void event(String name,String detail){
        if(events>=MAX_EVENTS)return;
        events++;
        log.log(name,detail);
    }
}

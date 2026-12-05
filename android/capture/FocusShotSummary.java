package io.github.englandlobster.lutcamera;

/** At most two SD journal entries per shutter attempt. All notifications still
 * reach the viewfinder and logcat through FocusNotifications. */
final class FocusShotSummary {
    interface Journal { void event(String name,String detail); }
    private boolean started;
    private Integer last;

    void start(){started=true;}
    void done(int status){last=Integer.valueOf(status);}
    boolean started(){return started;}
    String last(){return last==null?"none":last.toString();}
    boolean reportsCompletion(){
        return last!=null&&(last==FocusFeedback.LOCK||last==FocusFeedback.LOCK_WARN||last==FocusFeedback.CONTINUOUS);
    }
    boolean focusWarning(boolean appAfExpected,boolean appAfCompleted){
        return (last!=null&&last==FocusFeedback.LOCK_WARN)
            ||(appAfExpected&&!appAfCompleted&&!reportsCompletion());
    }
    void flush(Journal journal){
        if(started)journal.event("af_start","");
        if(last!=null)journal.event("af_done","status="+last);
        clear();
    }
    void clear(){started=false;last=null;}
}

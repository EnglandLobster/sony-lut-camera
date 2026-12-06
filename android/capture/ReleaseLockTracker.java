package io.github.englandlobster.lutcamera;

/** Every CameraSequence.setReleaseLock call of a session, for the SD journal.
 * Sony's client library forwards each call to the firmware unchanged (SDCom
 * 0x123, no client state; NEX-6 and ILCE-6000 libcameraseq.so), and the NEX
 * firmware keeps a request count (CamStateManager m_ReqReleaseLockCount), so
 * the number and order of calls is the evidence. Also tracks whether the
 * release can be locked now: by the app, or by AUTO_RELEASE_LOCK after an
 * exposure. */
final class ReleaseLockTracker {
    private int locks,unlocks,sequences;
    private boolean appLocked,autoLocked,autoReleaseLock;

    /** A CameraSequence was opened and registered with or without AUTO_RELEASE_LOCK. */
    synchronized void registered(boolean autoReleaseLock){this.autoReleaseLock=autoReleaseLock;}
    synchronized void opened(){sequences++;appLocked=false;autoLocked=false;}
    /** A shutter OK / RAW: AUTO_RELEASE_LOCK locks the release itself. */
    synchronized void exposure(){if(autoReleaseLock)autoLocked=true;}
    /** Records one call; returns its journal detail. */
    synchronized String call(boolean lock,String site){
        if(lock){locks++;appLocked=true;}
        else{unlocks++;appLocked=false;autoLocked=false;}
        return "site="+site+" value="+(lock?"lock":"unlock")+" locks="+locks+" unlocks="+unlocks
            +" sequence="+sequences+" auto_release_lock="+autoReleaseLock;
    }
    synchronized boolean locked(){return appLocked||autoLocked;}
    synchronized int locks(){return locks;}
    synchronized int unlocks(){return unlocks;}
    synchronized String summary(){
        return "locks="+locks+" unlocks="+unlocks+" sequences="+sequences+" locked="+locked()
            +" app_locked="+appLocked+" auto_locked="+autoLocked;
    }
}

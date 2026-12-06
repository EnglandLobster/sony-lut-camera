package io.github.englandlobster.lutcamera;

/** CameraEx.AutoPictureReviewControl for a HW==1 session: attached with a
 * review time of 0 before the shutter goes live (Picture Effect+
 * ShootingExecutor.prepare attaches one; JPEG.CAM sets 0), and put back and
 * detached on close. The native time is also kept in the app's preferences
 * until restored, so a session that ended without restoring it (crash,
 * battery pull) is repaired by the next one. */
final class PictureReviewHold {
    interface Driver {
        int time()throws Exception;
        void set(int seconds)throws Exception;
        /** setAutoPictureReviewControl(null). */
        void detach()throws Exception;
    }
    private Driver driver;
    private int original=-1;

    /** pending: a native time left by an earlier session, or -1. Returns the
     * native time to keep until {@link #restore()}. */
    int disable(Driver driver,int pending)throws Exception{
        this.driver=driver;
        int now=driver.time();
        original=pending>0?pending:now;
        if(now!=0)driver.set(0);
        return original;
    }
    boolean attached(){return driver!=null;}
    int original(){return original;}
    /** Returns true when a review time was written back. Always detaches. */
    boolean restore()throws Exception{
        Driver d=driver;driver=null;
        if(d==null)return false;
        try{
            if(original>0){d.set(original);return true;}
            return false;
        }finally{d.detach();}
    }
}

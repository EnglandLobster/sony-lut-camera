package io.github.englandlobster.lutcamera;

/** Ending the camera's own picture review: one private call, refused or missing
 * without harm, and only after the shutter is unlocked for the next shot. */
public final class AutoReviewEndTest {
    /** Private like Sony's CameraEx.native_cancelAutoPictureReview. */
    static class Camera{
        int calls;
        @SuppressWarnings("unused") private void native_cancelAutoPictureReview(){calls++;}
    }
    static class Refusing{
        int calls;
        @SuppressWarnings("unused") private void native_cancelAutoPictureReview(){calls++;throw new RuntimeException("cancelAutoPictureReview() failed");}
    }
    static class Without{}

    public static void main(String[] args)throws Exception{
        Camera camera=new Camera();AutoReviewEnd end=new AutoReviewEnd(camera);
        check(end.available()&&camera.calls==0,"nothing is sent before a shot");
        check(end.cancel()==null&&end.cancel()==null&&camera.calls==2&&end.available(),"one request per shot");

        Refusing refusing=new Refusing();end=new AutoReviewEnd(refusing);
        String why=end.cancel();
        check(why!=null&&why.contains("cancelAutoPictureReview() failed"),"the refusal is reported: "+why);
        check(!end.available()&&why.equals(end.cancel())&&refusing.calls==1,"a refused request is not repeated");

        end=new AutoReviewEnd(new Without());
        check(!end.available()&&end.reason().equals("missing NoSuchMethodException")&&end.cancel()!=null,"a body without the call keeps its review");

        order();wiring();
        System.out.println("PASS auto review end: private call, refusal, missing call, order, wiring");
    }
    /** Two notifications per exposure whichever comes first, so the "ready" prompt still holds. */
    private static void order(){
        LiveViewReturn live=new LiveViewReturn();
        live.armed();live.notice();live.rearmed(3844);
        check(!live.back()&&live.waiting()&&live.settle(3845)==null,"the app's own request alone: the review is still on screen");
        live.notice();
        check(live.back()&&"camera_notice".equals(live.settle(4100)),"the camera's notice after the request ends the wait");
        live.armed();check(!live.back(),"the next shot counts afresh");
        live.notice();live.notice();live.rearmed(4300);
        check(live.back(),"review off in the menu: nothing to end");
        // The camera ignored the request: the wait lasts as long as the review.
        live.armed();live.notice();live.rearmed(1000);
        check(live.settle(2600)==null&&live.fallbackIn(2600)==LiveViewReturn.LIMIT_MS-1600,"no early \"ready\" on a request alone");
    }
    private static void wiring()throws Exception{
        java.io.File file=new java.io.File("android/capture/PreJpegProbeActivity.java");
        if(!file.isFile())return; // on the emulator
        byte[] bytes=new byte[(int)file.length()];java.io.DataInputStream in=new java.io.DataInputStream(new java.io.FileInputStream(file));
        try{in.readFully(bytes);}finally{in.close();}
        String s=new String(bytes,"UTF-8");
        String ready=part(s,"private void completeRearm(","private void endAutoReview(");
        check(ready.indexOf("endAutoReview();")>ready.indexOf("gate.rearmed(shot)")&&ready.indexOf("endAutoReview();")>ready.lastIndexOf("event(\"next_ready\""),"only once the shutter is unlocked");
        check(count(s,"endAutoReview()")==2&&count(s,".cancel();long now")==1,"one caller");
        String end=part(s,"private void endAutoReview(","String refused");
        for(String guard:new String[]{"liveView.back()","exitAfterWrites","stopAfterStore","finishOnRelease!=null","playbackRequested"})
            check(end.contains(guard),"skipped when "+guard);
    }
    private static int count(String s,String what){int n=0;for(int i=s.indexOf(what);i>=0;i=s.indexOf(what,i+1))n++;return n;}
    private static String part(String s,String from,String to){
        int a=s.indexOf(from),b=s.indexOf(to,a);check(a>=0&&b>a,"source marker "+from);return s.substring(a,b);
    }
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
}

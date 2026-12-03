package io.github.englandlobster.lutcamera;

import java.util.Locale;

/** Live zoom readout: the camera's focal length and its place on the lens
 * range. Pure, so the mapping, the text and the linger are unit-testable.
 *
 * Sony reports the focal length through CameraEx$FocalLengthChangeListener and
 * the lens range through LensInfo.FocalLength. Both use the camera's own unit
 * (0.1 mm on the RX100 V: 88 is 8.8 mm, 257 is 25.7 mm), and the camera has no
 * query for its sensor size, so the bar is a plain interpolation of the raw
 * values while the number is converted with a small family table. A model the
 * table does not know keeps the camera's own focal length instead of a guess;
 * the raw values are logged on the body, so a wrong number is visible there. */
final class ZoomGauge {
    /** How long the reading stays after the lens stops. */
    static final long LINGER_MS=1500;
    /** A body that never reports "stopped" must not pin the gauge forever. */
    static final long MAX_VISIBLE_MS=4000;
    /** 35mm-equivalent scale x1000 for a 1.0-type sensor (13.2 x 8.8 mm):
     * 8.8 mm reads 24 mm and 25.7 mm reads 70 mm on an RX100 V. */
    static final int CROP_ONE_INCH=2727;
    /** Shown instead of a converted number: the camera's own focal length. */
    static final int CROP_NONE=1000;

    /** Raw camera units, 0 when unknown. */
    int focal,wide,tele;
    /** ZoomInfo.opticalMagnification, 0 when unknown (100 is the wide end). */
    int magnification;
    boolean stopped=true;
    long changedAt;
    int cropMilli=CROP_NONE;

    /** Sensor crop for a camera model, x1000, or CROP_NONE when unlisted.
     * Only families whose sensor is certain are here; a wrong equivalent on
     * an unknown body would be worse than its actual focal length. */
    static int cropFor(String model){
        if(model==null)return CROP_NONE;
        String name=model.toUpperCase(Locale.US);
        if(name.startsWith("DSC-RX100")||name.startsWith("DSC-RX10")||name.startsWith("DSC-RX0")
                ||name.startsWith("DSC-ZV-1")||name.startsWith("ZV-1"))return CROP_ONE_INCH;
        return CROP_NONE;
    }
    void crop(int milli){cropMilli=milli>0?milli:CROP_NONE;}
    void lens(int wide,int tele){this.wide=Math.max(0,wide);this.tele=Math.max(0,tele);}
    void focal(int value,long now){focal=Math.max(0,value);changedAt=now;}
    void moving(int magnification,boolean stopped,long now){
        if(magnification>0)this.magnification=magnification;
        this.stopped=stopped;changedAt=now;
    }
    boolean known(){return focal>0||magnification>0;}
    boolean visible(long now){
        if(!known())return false;
        return now-changedAt<(stopped?LINGER_MS:MAX_VISIBLE_MS);
    }
    long hideAt(){return changedAt+(stopped?LINGER_MS:MAX_VISIBLE_MS);}
    /** 0..1000 across the lens range, or -1 when it cannot be placed. */
    int fraction(){
        if(focal>0&&wide>0&&tele>wide){
            if(focal<=wide)return 0;
            if(focal>=tele)return 1000;
            return (int)((long)(focal-wide)*1000/(tele-wide));
        }
        // No focal notification: magnification is focal/wide, so it still
        // places the bar once the lens range is known.
        if(focal<=0&&magnification>=100&&wide>0&&tele>wide){
            long top=tele*100L/wide;
            if(magnification>=top)return 1000;
            return (int)((magnification-100L)*1000/(top-100));
        }
        return -1;
    }
    /** 35mm-equivalent focal length, 0 when the crop is unknown or the lens
     * has not reported yet. Raw focal is in 0.1 mm, crop in 1/1000. */
    int equivalent(){
        if(focal<=0||cropMilli==CROP_NONE)return 0;
        return (int)((focal*(long)cropMilli+5000)/10000);
    }
    String label(){
        if(focal<=0)return "";
        int equivalent=equivalent();
        if(equivalent>0)return equivalent+"mm";
        // Unknown crop: the camera's own unit is 0.1 mm.
        return (focal/10)+"."+(focal%10)+"mm";
    }
}

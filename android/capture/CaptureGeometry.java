package io.github.englandlobster.lutcamera;

import java.io.IOException;

/** One negotiated geometry for settings, YC, JPEG validation and review. */
final class CaptureGeometry {
    final int width,height;
    CaptureGeometry(int width,int height){
        if(width<2||width%2!=0||height<1||width>10000||height>10000)
            throw new IllegalArgumentException("invalid capture geometry");
        this.width=width;this.height=height;
    }
    static CaptureGeometry parse(String value)throws IOException{
        if(value==null||!value.matches("[0-9]{2,5}x[0-9]{2,5}"))throw new IOException("invalid picture-size: "+value);
        try{String[] p=value.split("x");return new CaptureGeometry(Integer.parseInt(p[0]),Integer.parseInt(p[1]));}
        catch(IllegalArgumentException e){throw new IOException("invalid picture-size: "+value,e);}
    }
    static CaptureGeometry select(String values,String current,String memory,int pixels)throws IOException{
        // The advertised largest full-size geometry determines native aspect,
        // not an incomplete list of platform labels (notably HX/WX 18MP).
        CaptureGeometry best=null;
        String candidates=values==null||values.trim().length()==0?current:values;
        if(candidates==null)throw new IOException("picture-size capabilities unavailable");
        for(String value:candidates.split(",")){
            CaptureGeometry candidate=parse(value.trim());long area=(long)candidate.width*candidate.height;
            // Full-size only. Do not silently use a cropped ratio or a small JPEG.
            boolean nativeRatio=candidate.nearRatio(3,2)||candidate.nearRatio(4,3);
            if(!nativeRatio||area<pixels*900000L||area>pixels*1100000L)continue;
            if(best==null||area>(long)best.width*best.height)best=candidate;
        }
        if(best==null)throw new IOException("picture-size: full sensor geometry unavailable for "+pixels+"MP");
        return best;
    }
    boolean nearRatio(int numerator,int denominator){
        return Math.abs((long)width*denominator-(long)height*numerator)*100<=(long)height*numerator*2;
    }
    boolean fits(CaptureGeometry bounds){
        return bounds!=null&&width<=bounds.width&&height<=bounds.height;
    }
    boolean listed(String values){
        if(values==null)return false;
        String dimensions=toString();
        for(String value:values.split(","))if(dimensions.equals(value.trim()))return true;
        return false;
    }
    boolean withinSensor(CaptureGeometry maximum,String advertised){
        return fits(maximum)||(maximum!=null&&area()<=maximum.area()&&listed(advertised));
    }
    int area(){return width*height;}
    float aspect(){return (float)width/height;}
    void verify(int width,int height)throws IOException{
        if(this.width!=width||this.height!=height)throw new IOException("capture geometry changed: expected="+this+" actual="+width+"x"+height);
    }
    /** The geometry a developed image may have. In APS-C crop (menu setting, or
     * automatic with an APS-C lens) a full-frame body keeps picture-size at
     * full size yet develops the cropped sensor area: ILCE-7M2 4.01 asked for
     * 6000x4000 and developed 3936x2624, one of its advertised sizes, and every
     * shot failed (NAS 298007, 0.10.1-beta.1 to 0.11.1-beta.3). Accept a smaller
     * advertised size of the same shape; anything else is still a mismatch. */
    CaptureGeometry developed(int width,int height,String advertised)throws IOException{
        if(this.width==width&&this.height==height)return this;
        CaptureGeometry crop=null;
        if(advertised!=null&&width<this.width&&height<this.height){
            for(String value:advertised.split(",")){
                CaptureGeometry candidate;
                try{candidate=parse(value.trim());}catch(IOException ignored){continue;}
                if(candidate.width==width&&candidate.height==height){crop=candidate;break;}
            }
        }
        if(crop==null||Math.abs((long)crop.width*this.height-(long)crop.height*this.width)*100>(long)crop.height*this.width*2)
            throw new IOException("capture geometry changed: expected="+this+" actual="+width+"x"+height);
        return crop;
    }
    /** Match the negotiated dimensions or a bounded crop/native output. The latter
     * can occur when Sony applies the requested size at JPEG encode time. */
    CaptureGeometry developed(int width,int height,CaptureGeometry nativeMaximum,String advertised,String apsc)throws IOException{
        if(this.width==width&&this.height==height)return this;
        final CaptureGeometry actual;
        try{actual=new CaptureGeometry(width,height);}
        catch(IllegalArgumentException error){throw new IOException("invalid developed geometry",error);}
        if(actual.withinSensor(nativeMaximum,advertised)){
            if(actual.same(nativeMaximum))return actual;
            boolean sameAspect=PhotoFormat.aspectOf(this)!=null&&PhotoFormat.aspectOf(this).equals(PhotoFormat.aspectOf(actual));
            boolean crop="on".equals(apsc)||"auto".equals(apsc)||apsc==null;
            if(crop&&sameAspect&&width<=this.width&&height<=this.height)return actual;
            if(actual.listed(advertised))return actual;
        }
        throw new IOException("capture geometry changed: expected="+this+" actual="+actual+" sensor_max="+nativeMaximum);
    }
    boolean same(CaptureGeometry other){return other!=null&&other.width==width&&other.height==height;}
    int reviewWidth(){return Math.max(1,Math.min(width,Math.min(750,500*width/height)));}
    int reviewHeight(){return Math.max(1,reviewWidth()*height/width);}
    public String toString(){return width+"x"+height;}
}

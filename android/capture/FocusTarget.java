package io.github.englandlobster.lutcamera;

/** A single AF target in Sony's -1000..1000 video coordinate space. */
final class FocusTarget {
    static final int LIMIT=1000;
    static final int NORMAL_VIEW=4,REVERSED_VIEW=1;
    private static final Rect CENTER=new Rect(-153,-164,147,173);
    private static final Rect VIDEO=new Rect(-LIMIT,-LIMIT,LIMIT,LIMIT);

    static final class Rect {
        final int left,top,right,bottom;
        Rect(int left,int top,int right,int bottom){
            this.left=left;this.top=top;this.right=right;this.bottom=bottom;
        }
        long width(){return (long)right-left;}
        long height(){return (long)bottom-top;}
        boolean inVideo(){
            return left>=-LIMIT&&top>=-LIMIT&&right<=LIMIT&&bottom<=LIMIT&&width()>0&&height()>0;
        }
        Rect horizontalReverse(){return new Rect(-right,top,-left,bottom);}
        public String toString(){return left+","+top+","+right+","+bottom;}
    }

    private final Rect bounds;
    private final int x,y;
    /** Sony width and height. Zero falls back to the previous 40-unit HUD box. */
    private final int width,height;
    private final Rect fixed;

    /** A coverage outline (multi's index 0), never a focus point: drawn
     * white and never turned green; Sony's in-focus frames draw inside it. */
    private final boolean range;

    private FocusTarget(Rect fixed,Rect bounds,int x,int y,int width,int height){this(fixed,bounds,x,y,width,height,false);}
    private FocusTarget(Rect fixed,Rect bounds,int x,int y,int width,int height,boolean range){
        this.fixed=fixed;this.bounds=bounds;this.x=x;this.y=y;this.width=width;this.height=height;this.range=range;
    }
    boolean range(){return range;}

    static boolean flexible(String area){return area!=null&&(area.startsWith("flex-spot")
        ||"expand-flex-spot".equals(area)||"expanded-flex-spot".equals(area));}
    static boolean centered(String area){return "center".equals(area)||"spot".equals(area);}
    static boolean supported(String area){return centered(area)||flexible(area);}

    static int aspectCode(String aspect){
        return "3:2".equals(aspect)?0:"16:9".equals(aspect)?1:-1;
    }

    static FocusTarget resolve(String area,int x,int y,Rect coverage,Rect spotSize,Rect notifiedCenter){
        return resolve(area,x,y,coverage,spotSize,notifiedCenter,null,true);
    }
    /**
     * @param range index 0 of the current area, already in view orientation
     * @param face  the camera's face detection is on ("auto")
     *
     * Multi (广域) idles like Sony's AFMulti: the index 0 outline when face
     * detection is off, nothing when it is on, and nothing rather than a
     * made-up centred box when the metadata is missing or not frame space.
     */
    static FocusTarget resolve(String area,int x,int y,Rect coverage,Rect spotSize,Rect notifiedCenter,Rect range,boolean face){
        if("multi".equals(area))return face||!valid(range)?null:new FocusTarget(range,null,0,0,0,0,true);
        if(centered(area)){
            Rect frame=valid(coverage)?coverage:valid(notifiedCenter)?notifiedCenter:CENTER;
            return new FocusTarget(frame,null,0,0,0,0);
        }
        if(!flexible(area))return null;
        Rect bounds=valid(coverage)?coverage:VIDEO;
        boolean size=spotSize!=null&&spotSize.width()>0&&spotSize.height()>0
            &&spotSize.width()<=2*LIMIT&&spotSize.height()<=2*LIMIT;
        return new FocusTarget(null,bounds,x,y,size?(int)spotSize.width():0,size?(int)spotSize.height():0);
    }

    private static boolean valid(Rect rect){return rect!=null&&rect.inVideo();}
    private static float edge(int center,int size,int min,int max,float videoSpan,boolean end){
        float span=Math.min(max-min,size>0?size:40f*2*LIMIT/Math.max(1,videoSpan));
        float start=Math.max(min,Math.min(max-span,center-span/2));
        return end?start+span:start;
    }
    float left(float videoWidth){return fixed!=null?fixed.left:edge(x,width,bounds.left,bounds.right,videoWidth,false);}
    float right(float videoWidth){return fixed!=null?fixed.right:edge(x,width,bounds.left,bounds.right,videoWidth,true);}
    float top(float videoHeight){return fixed!=null?fixed.top:edge(y,height,bounds.top,bounds.bottom,videoHeight,false);}
    float bottom(float videoHeight){return fixed!=null?fixed.bottom:edge(y,height,bounds.top,bounds.bottom,videoHeight,true);}
}

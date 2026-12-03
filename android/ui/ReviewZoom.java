package io.github.englandlobster.lutcamera;

/** Playback zoom over the fitted photo: 100% is the whole frame, the lever
 * raises or lowers it (bodies without a lever: the magnify key steps it),
 * and the arrow keys move the photo without letting an edge leave the
 * screen. Pure: the view supplies its sizes and draws the
 * result. */
final class ReviewZoom {
    static final int MIN=100,MAX=400;
    /** One lever press; the browser repeats this while the lever is held. */
    static final int STEP=20;
    /** The magnify key (bodies without a zoom lever) steps through these,
     * then back to 100%. A lever-made level in between goes to the next one. */
    static final int[] LEVELS={200,300,MAX};
    static int nextLevel(int percent){for(int level:LEVELS)if(level>percent)return level;return MIN;}
    /** Arrow key pan, in view pixels. */
    static final float PAN_STEP=48;
    /** Screen edges that still hide photo content, so the HUD can draw an
     * arrow there. A reached edge loses its arrow. */
    static final int EDGE_LEFT=1,EDGE_RIGHT=2,EDGE_TOP=4,EDGE_BOTTOM=8;

    /** Heap kept free after the zoom copy is decoded: the HUD, key handling
     * and the capture process's own objects keep running beside it. */
    static final long HEAP_RESERVE=4L<<20;

    /** Power-of-two decode sample that keeps the long side within maxSide
     * and the pixels within maxBytes at bytesPerPixel. */
    static int sample(int width,int height,int maxSide,long maxBytes,int bytesPerPixel){
        int sample=1;
        while(Math.max(width,height)/sample>maxSide||bytes(width,height,sample,bytesPerPixel)>maxBytes)sample*=2;
        return sample;
    }
    /** Pixel bytes of a decode at sample (BitmapFactory rounds down). */
    static long bytes(int width,int height,int sample,int bytesPerPixel){return (long)(width/sample)*(height/sample)*bytesPerPixel;}
    /** Whether a decode of needed bytes leaves HEAP_RESERVE of headroom. */
    static boolean affordable(long needed,long headroom){return needed>0&&headroom-needed>=HEAP_RESERVE;}

    int percent=MIN;
    float panX,panY;

    boolean zoomed(){return percent>MIN;}
    void reset(){percent=MIN;panX=0;panY=0;}

    /** @return true when the percent changed; false at a limit. */
    boolean zoomBy(int delta){
        int next=Math.max(MIN,Math.min(MAX,percent+delta));
        if(next==percent)return false;
        percent=next;return true;
    }

    /** Keeps the photo over the view: on an axis where the scaled photo is
     * smaller than the view it is centred, otherwise its edges stop at the
     * view's edges. */
    void clamp(float scaledWidth,float scaledHeight,float viewWidth,float viewHeight){
        panX=clampAxis(panX,scaledWidth,viewWidth);
        panY=clampAxis(panY,scaledHeight,viewHeight);
    }
    static float clampAxis(float pan,float scaled,float view){
        float slack=(scaled-view)/2f;
        if(!(slack>0))return 0;
        if(pan>slack)return slack;
        if(pan<-slack)return -slack;
        return pan;
    }

    /** Which view edges still have photo beyond them. At the fitted size
     * nothing is hidden, so no arrows show. */
    static int edges(float panX,float panY,float scaledWidth,float scaledHeight,float viewWidth,float viewHeight){
        int edges=0;
        float slackX=(scaledWidth-viewWidth)/2f,slackY=(scaledHeight-viewHeight)/2f;
        if(slackX>0.5f){
            if(panX<slackX-0.5f)edges|=EDGE_LEFT;
            if(panX>-slackX+0.5f)edges|=EDGE_RIGHT;
        }
        if(slackY>0.5f){
            if(panY<slackY-0.5f)edges|=EDGE_TOP;
            if(panY>-slackY+0.5f)edges|=EDGE_BOTTOM;
        }
        return edges;
    }
}

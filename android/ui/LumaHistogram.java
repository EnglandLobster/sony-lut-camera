package io.github.englandlobster.lutcamera;

/** Luminance histogram model for the viewfinder and photo review. Pure Java
 * (no Android types) and allocation-free after construction: one instance is
 * refilled in place for every update.
 *
 * Two sources fill it:
 * - Sony's live analysis, {@code CameraEx.AnalizedData.hist.Y}: a short[] of
 *   128 bins. The camera's JNI rejects any other length ("Histogram Y is not
 *   128 elements", libcameraex_jni.so in ILCE-6300 and DSC-RX100M5 firmware)
 *   and Sony's own apps use 128 bins (ContentsManager COLOR_RESORUTION). The
 *   scale is not documented, so counts are normalised by their own total;
 *   other lengths are still accepted and folded, negative shorts are read
 *   as unsigned 16-bit counts.
 * - The review bitmap: ARGB rows sampled into 128 bins of BT.601 luma.
 *
 * Display: 64 columns, as Sony's GraphView sums bin pairs. A column fills
 * the graph at 6 % of all samples (GraphView: 1966 of 32767). Clipping is
 * flagged when at least {@link #CLIP_SHARE} of the samples sit in the end
 * bin (Y 0-1 or 254-255 of 255). */
final class LumaHistogram {
    static final int BINS=128,COLUMNS=64;
    /** One display column fills the graph at this share of all samples. */
    static final float FULL_SCALE=0.06f;
    /** Share of samples in the darkest / brightest bin that counts as clipped. */
    static final float CLIP_SHARE=0.005f;

    private final long[] counts=new long[BINS];
    private final float[] levels=new float[COLUMNS];
    private long total;
    private boolean valid,shadowClipped,highlightClipped;
    private int sourceLength;

    boolean valid(){return valid;}
    /** 0..1 height of display column i. */
    float level(int column){return levels[column];}
    boolean shadowClipped(){return valid&&shadowClipped;}
    boolean highlightClipped(){return valid&&highlightClipped;}
    long total(){return total;}
    /** Bins in the last Sony array (128 expected), or 0 for a bitmap. */
    int sourceLength(){return sourceLength;}
    /** Raw count of one of the 128 bins. */
    long count(int bin){return counts[bin];}

    void clear(){
        for(int i=0;i<BINS;i++)counts[i]=0;
        for(int i=0;i<COLUMNS;i++)levels[i]=0;
        total=0;valid=false;shadowClipped=highlightClipped=false;sourceLength=0;
    }

    /** Sony live analysis. Null, empty or all-zero input leaves it invalid.
     * @return whether a histogram is available */
    boolean fromSony(short[] y){
        clear();
        if(y==null||y.length==0)return false;
        sourceLength=y.length;
        int n=y.length;
        for(int i=0;i<n;i++){
            // Fold any length onto 128 bins; 128 maps one to one and the
            // end bins stay the end bins, so clipping is judged the same.
            int bin=n>=BINS?(int)((long)i*BINS/n):n==1?0:(int)((long)i*(BINS-1)/(n-1));
            counts[bin]+=y[i]&0xffff;
        }
        return finish();
    }

    boolean fromReview(int[] bins){
        clear();
        for(int i=0;i<BINS;i++)counts[i]=bins[i];
        return finish();
    }

    /** Begin a sampled bitmap count. */
    void beginSamples(){clear();}
    /** Adds every step-th pixel of one ARGB row: pixels[offset+k*step]. */
    void addRow(int[] pixels,int offset,int count,int step){
        if(step<1)step=1;
        int end=Math.min(pixels.length,offset+count);
        for(int i=Math.max(0,offset);i<end;i+=step)counts[luma(pixels[i])>>1]++;
    }
    /** Adds one luma sample 0..255. */
    void addLuma(int y){counts[clamp(y)>>1]++;}
    /** @return whether a histogram is available */
    boolean finishSamples(){return finish();}

    /** BT.601 luma of an ARGB pixel, 0..255 (alpha ignored, as JPEG). */
    static int luma(int argb){
        int r=(argb>>16)&0xff,g=(argb>>8)&0xff,b=argb&0xff;
        return (77*r+150*g+29*b+128)>>8;
    }
    private static int clamp(int y){return y<0?0:y>255?255:y;}

    /** Every step-th row and column keeps a bitmap near maxSamples. */
    static int sampleStep(int width,int height,int maxSamples){
        if(width<=0||height<=0||maxSamples<=0)return 1;
        long pixels=(long)width*height;int step=1;
        while(pixels/((long)step*step)>maxSamples)step++;
        return step;
    }

    private boolean finish(){
        long sum=0;
        for(int i=0;i<BINS;i++)sum+=counts[i];
        total=sum;
        if(sum<=0){valid=false;return false;}
        float full=sum*FULL_SCALE;
        for(int c=0;c<COLUMNS;c++){
            float v=(counts[2*c]+counts[2*c+1])/full;
            levels[c]=v>1?1:v;
        }
        shadowClipped=counts[0]>=sum*CLIP_SHARE;
        highlightClipped=counts[BINS-1]>=sum*CLIP_SHARE;
        valid=true;return true;
    }

    /** Copies another histogram (UI thread hand-over). */
    void copyFrom(LumaHistogram other){
        System.arraycopy(other.counts,0,counts,0,BINS);
        System.arraycopy(other.levels,0,levels,0,COLUMNS);
        total=other.total;valid=other.valid;shadowClipped=other.shadowClipped;
        highlightClipped=other.highlightClipped;sourceLength=other.sourceLength;
    }
}

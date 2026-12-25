package io.github.englandlobster.lutcamera;

/** Single-pass integer negative + dark developer pool transform for DevelopingPreview.
 * Replaces three software Skia passes (ColorMatrixColorFilter + two RadialGradient
 * shader fills) on the 300x200 thumbnail before LUT grading starts. Pure Java so
 * host tests verify clamping, neutral inversion, and pool darkening directly. */
final class NegativeThumbnail {
    private static final int POOL_R=8,POOL_G=13,POOL_B=17;
    private static final int[] POOL_ALPHA=new int[256];
    static {
        for(int i=0;i<POOL_ALPHA.length;i++)
            POOL_ALPHA[i]=(int)Math.round(75.0*(1.0-Math.sqrt(i/256.0)));
    }
    private NegativeThumbnail(){}

    static void apply(int[] pixels,int width,int height){
        if(width<=0||height<=0||pixels.length<width*height)return;
        // Scale coordinates by 4 so centers and radii remain accurate even on small test bitmaps.
        final int cx1=(int)Math.round(width*0.8),cy1=(int)Math.round(height*3.2);
        final int cx2=(int)Math.round(width*3.4),cy2=(int)Math.round(height*0.6);
        final double r1=width*2.6,r2=width*2.4;
        final long r1Sq=Math.max(1L,Math.round(r1*r1));
        final long r2Sq=Math.max(1L,Math.round(r2*r2));
        final long inv1=(256L<<24)/r1Sq;
        final long inv2=(256L<<24)/r2Sq;
        final int[] alphaLut=POOL_ALPHA;
        int idx=0;
        for(int y=0;y<height;y++){
            final int y4=y<<2;
            final long dy1=y4-cy1,dy2=y4-cy2;
            final long dy1Sq=dy1*dy1,dy2Sq=dy2*dy2;
            for(int x=0;x<width;x++,idx++){
                final int px=pixels[idx];
                final int r=(px>>16)&255,g=(px>>8)&255,b=px&255;
                int nr=245-((218*r+128)>>8);
                int ng=205-((218*g+128)>>8);
                int nb=155-((192*b+128)>>8);
                if(nr<0)nr=0;else if(nr>255)nr=255;
                if(ng<0)ng=0;else if(ng>255)ng=255;
                if(nb<0)nb=0;else if(nb>255)nb=255;
                final int x4=x<<2;
                final long dx1=x4-cx1;
                final long d1=dx1*dx1+dy1Sq;
                if(d1<r1Sq){
                    int i1=(int)((d1*inv1)>>24);
                    if(i1>255)i1=255;
                    final int a1=alphaLut[i1];
                    if(a1>0){
                        final int keep=256-a1;
                        nr=(nr*keep+POOL_R*a1)>>8;
                        ng=(ng*keep+POOL_G*a1)>>8;
                        nb=(nb*keep+POOL_B*a1)>>8;
                    }
                }
                final long dx2=x4-cx2;
                final long d2=dx2*dx2+dy2Sq;
                if(d2<r2Sq){
                    int i2=(int)((d2*inv2)>>24);
                    if(i2>255)i2=255;
                    final int a2=alphaLut[i2];
                    if(a2>0){
                        final int keep=256-a2;
                        nr=(nr*keep+POOL_R*a2)>>8;
                        ng=(ng*keep+POOL_G*a2)>>8;
                        nb=(nb*keep+POOL_B*a2)>>8;
                    }
                }
                pixels[idx]=(px&0xff000000)|(nr<<16)|(ng<<8)|nb;
            }
        }
    }
}

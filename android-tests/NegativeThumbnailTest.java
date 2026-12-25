package io.github.englandlobster.lutcamera;

public final class NegativeThumbnailTest {
    private static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}

    public static void main(String[] args){
        // 1. Uniform black input -> warm inverted negative, darker near both developer pool centers.
        final int w=300,h=200;
        int[] black=new int[w*h];
        for(int i=0;i<black.length;i++)black[i]=0xff000000;
        NegativeThumbnail.apply(black,w,h);
        int center=black[100*w+150];
        int pool1=black[160*w+60];   // (0.2*w, 0.8*h)
        int pool2=black[30*w+255];   // (0.85*w, 0.15*h)
        int corner=black[0];         // (0, 0), outside both pool centers
        check((center>>>24)==0xff,"opaque alpha preserved");
        int cr=(center>>16)&255,cg=(center>>8)&255,cb=center&255;
        check(cr>cg&&cg>cb,"warm negative tint R>G>B");
        int p1r=(pool1>>16)&255,p2r=(pool2>>16)&255,cor=(corner>>16)&255;
        check(p1r<cor&&p2r<cor,"developer pools darken around centers");
        check(p1r>=165&&p1r<=185&&p2r>=165&&p2r<=185,"pool center darkening matches alpha=75 blend");

        // 2. Portrait 133x200 has (0,0) outside both pools -> exact un-vignetted inversion & white clamp.
        final int pw=133,ph=200;
        int[] pBlack=new int[pw*ph];
        for(int i=0;i<pBlack.length;i++)pBlack[i]=0xff000000;
        NegativeThumbnail.apply(pBlack,pw,ph);
        check(((pBlack[0]>>16)&255)==245&&((pBlack[0]>>8)&255)==205&&(pBlack[0]&255)==155,
                "pixel outside both pools keeps exact inverted warm tint (245,205,155)");

        // 3. White input clamps cleanly (no underflow on G/B where 205-0.85*255 < 0 and 155-0.75*255 < 0).
        int[] white=new int[pw*ph];
        for(int i=0;i<white.length;i++)white[i]=0x80ffffff;
        NegativeThumbnail.apply(white,pw,ph);
        int wCorner=white[0];
        check((wCorner>>>24)==0x80,"arbitrary alpha preserved");
        check(((wCorner>>16)&255)==28,"white red inverts to 245 - round(0.85*255) = 28");
        check(((wCorner>>8)&255)==0,"white green clamps to 0");
        check((wCorner&255)==0,"white blue clamps to 0");

        // 3. Tiny and degenerate dimensions never throw or overflow.
        int[] tiny=new int[]{0xff102030,0xff405060,0xff708090,0xffa0b0c0};
        NegativeThumbnail.apply(tiny,2,2);
        NegativeThumbnail.apply(new int[]{0xff112233},1,1);
        NegativeThumbnail.apply(new int[0],0,0);
        System.out.println("PASS NegativeThumbnail: warm inversion, white clamp, dual developer pools, alpha & tiny bounds");
    }
}

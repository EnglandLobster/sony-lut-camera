package io.github.englandlobster.lutcamera;

/** Histogram model, throttle and listener gating. Pure Java: runs on the host
 * and, unchanged, on the API10 emulator. Inputs are synthetic. */
public final class HistogramTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    static boolean near(float a,float b){return Math.abs(a-b)<1e-4f;}

    public static void main(String[] args){
        sony();malformed();bitmapRows();throttle();noData();gating();
        System.out.println("PASS HistogramTest: Sony short[128] fold/normalise/clip, malformed input, BT.601 row sampling, 200 ms throttle, no-data shutdown, listener gating");
    }

    static void sony(){
        LumaHistogram h=new LumaHistogram();
        check(!h.valid()&&!h.shadowClipped()&&!h.highlightClipped(),"starts empty");
        // Sony's GraphView scale: bins sum to 32767; a column (two bins) is
        // full at 6 % of the total.
        short[] y=new short[128];
        for(int i=0;i<128;i++)y[i]=(short)(32767/128);
        check(h.fromSony(y)&&h.valid()&&h.sourceLength()==128,"flat valid");
        float flat=2f/128/LumaHistogram.FULL_SCALE;
        for(int c=0;c<LumaHistogram.COLUMNS;c++)check(near(h.level(c),flat),"flat column "+c+"="+h.level(c));
        // 0.78 % per bin is above the 0.5 % clip share: both ends flagged.
        check(h.shadowClipped()&&h.highlightClipped(),"flat ends count as clipped");
        // Mid-tone peak: one column saturates the graph, the rest are empty.
        short[] mid=new short[128];mid[64]=20000;mid[65]=12767;
        check(h.fromSony(mid)&&h.level(32)==1f&&h.level(31)==0f&&h.level(33)==0f,"peak column");
        check(!h.shadowClipped()&&!h.highlightClipped()&&h.total()==32767,"mid peak not clipped");
        // Highlight clipping just above and below the share.
        short[] hi=new short[128];hi[100]=9950;hi[127]=50;
        check(h.fromSony(hi)&&h.highlightClipped()&&!h.shadowClipped(),"0.5 % in bin 127 is clipped");
        hi[100]=9951;hi[127]=49;
        check(h.fromSony(hi)&&!h.highlightClipped(),"0.49 % is not clipped");
        // Saturated frame: everything in the last bin.
        short[] white=new short[128];white[127]=32767;
        check(h.fromSony(white)&&h.highlightClipped()&&!h.shadowClipped()&&h.level(63)==1f&&h.level(0)==0f,"white frame");
        short[] black=new short[128];black[0]=32767;
        check(h.fromSony(black)&&h.shadowClipped()&&!h.highlightClipped()&&h.level(0)==1f,"black frame");
        // Scale independence: counts normalised by their own total.
        short[] small=new short[128];small[10]=3;small[90]=1;
        check(h.fromSony(small)&&h.level(5)==1f&&near(h.level(45),Math.min(1f,0.25f/LumaHistogram.FULL_SCALE)),"tiny totals normalise");
        // Copy hand-over.
        LumaHistogram copy=new LumaHistogram();copy.copyFrom(h);
        check(copy.valid()&&copy.total()==4&&copy.level(5)==1f&&copy.count(10)==3,"copy");
    }

    static void malformed(){
        LumaHistogram h=new LumaHistogram();
        check(!h.fromSony(null)&&!h.valid(),"null");
        check(!h.fromSony(new short[0])&&!h.valid(),"empty");
        check(!h.fromSony(new short[128])&&!h.valid()&&h.total()==0,"all zero");
        // A valid frame followed by bad data must not keep the old graph.
        short[] ok=new short[128];ok[40]=100;h.fromSony(ok);check(h.valid(),"valid before");
        check(!h.fromSony(new short[128])&&!h.valid()&&h.level(20)==0f,"zero clears previous");
        // Negative shorts are unsigned 16-bit counts.
        short[] wide=new short[128];wide[127]=(short)0xffff;wide[0]=1;
        check(h.fromSony(wide)&&h.count(127)==65535&&h.highlightClipped(),"unsigned counts");
        // Other lengths fold onto 128 bins; end bins stay end bins.
        short[] twice=new short[256];twice[0]=1;twice[1]=1;twice[255]=2;
        check(h.fromSony(twice)&&h.sourceLength()==256&&h.count(0)==2&&h.count(127)==2&&h.total()==4,"256 folds by two");
        short[] half=new short[64];half[0]=5;half[63]=5;
        check(h.fromSony(half)&&h.count(0)==5&&h.count(127)==5&&h.shadowClipped()&&h.highlightClipped(),"64 spreads to the ends");
        short[] odd=new short[100];for(int i=0;i<100;i++)odd[i]=1;
        check(h.fromSony(odd)&&h.total()==100&&h.count(0)==1&&h.count(127)==1,"odd length keeps every count");
        short[] one={7};
        check(h.fromSony(one)&&h.count(0)==7&&h.shadowClipped(),"single bin");
        for(int c=0;c<LumaHistogram.COLUMNS;c++)check(h.level(c)>=0&&h.level(c)<=1,"levels bounded");
    }

    static void bitmapRows(){
        // BT.601 luma, rounded: pure primaries and greys.
        check(LumaHistogram.luma(0xff000000)==0&&LumaHistogram.luma(0xffffffff)==255,"black/white luma");
        check(LumaHistogram.luma(0xffff0000)==77&&LumaHistogram.luma(0xff00ff00)==149&&LumaHistogram.luma(0xff0000ff)==29,"primaries");
        check(LumaHistogram.luma(0x00808080)==128,"alpha ignored, grey 128");
        LumaHistogram h=new LumaHistogram();
        // A 256-wide ramp: every grey once, two per bin.
        int[] ramp=new int[256];for(int i=0;i<256;i++)ramp[i]=0xff000000|i<<16|i<<8|i;
        h.beginSamples();h.addRow(ramp,0,256,1);
        check(h.finishSamples()&&h.total()==256,"ramp count");
        for(int b=0;b<LumaHistogram.BINS;b++)check(h.count(b)==2,"ramp bin "+b+"="+h.count(b));
        check(h.shadowClipped()&&h.highlightClipped(),"ramp ends: 0.78 % each");
        // Step and offset: every 4th pixel from 2.
        h.beginSamples();h.addRow(ramp,2,256,4);
        check(h.finishSamples()&&h.total()==64&&h.count(1)==1&&h.count(0)==0,"stepped row "+h.total());
        // Offsets beyond the row are ignored; count is clamped to the array.
        h.beginSamples();h.addRow(ramp,250,100,1);h.addRow(ramp,-5,8,0);
        check(h.finishSamples()&&h.total()==6+3,"clamped rows "+h.total());
        // Saturated highlights only.
        int[] sky=new int[1000];for(int i=0;i<1000;i++)sky[i]=i<990?0xff808080:0xffffffff;
        h.beginSamples();h.addRow(sky,0,1000,1);
        check(h.finishSamples()&&h.highlightClipped()&&!h.shadowClipped()&&h.count(127)==10,"1 % white clipped");
        h.beginSamples();for(int i=0;i<1000;i++)h.addLuma(i<997?128:300);
        check(h.finishSamples()&&!h.highlightClipped()&&h.count(127)==3,"0.3 % white not clipped, luma clamps");
        h.beginSamples();check(!h.finishSamples()&&!h.valid(),"no samples");
        // Review sizes: about 48k samples, never zero.
        check(LumaHistogram.sampleStep(750,500,48000)==3,"750x500 step 3");
        check(LumaHistogram.sampleStep(1616,1080,48000)==7,"MPF 1616x1080 step "+LumaHistogram.sampleStep(1616,1080,48000));
        check(LumaHistogram.sampleStep(100,100,48000)==1&&LumaHistogram.sampleStep(0,10,48000)==1&&LumaHistogram.sampleStep(10,10,0)==1,"small/invalid sizes");
        int s=LumaHistogram.sampleStep(6000,4000,48000);check((6000/s)*(4000/s)<=48000&&s==23,"full size step "+s);
    }

    static void throttle(){
        HistogramGate g=new HistogramGate();
        check(g.accept(1000),"first");
        check(!g.accept(1100)&&!g.accept(1199),"within 200 ms dropped");
        check(g.accept(1200)&&!g.accept(1300)&&g.accept(1450),"next interval");
        // 30 callbacks per second for one second: about five used.
        HistogramGate burst=new HistogramGate();int used=0;
        for(int i=0;i<30;i++)if(burst.accept(5000+i*33))used++;
        check(used==5&&burst.dropped()==25,"5 of 30 used: "+used);
        // A clock that goes back (uptime is monotonic, but be safe) is accepted.
        check(g.accept(100),"backwards clock accepted");
        // Re-registering uses the first update at once.
        check(!g.accept(150),"still throttled");g.reset();check(g.accept(160),"reset");
        check(g.accepted()==5,"accepted count "+g.accepted());
    }

    static void noData(){
        HistogramGate gate=new HistogramGate();
        int limit=HistogramGate.EMPTY_FRAME_LIMIT;
        for(int i=0;i<limit-1;i++)check(!gate.sample(false,true),"transient empty frame "+i);
        check(!gate.sample(true,false)&&gate.valid()==1,"valid frame breaks the streak");
        for(int i=0;i<limit-1;i++)check(!gate.sample(false,true),"new streak "+i);
        gate.reset();
        check(!gate.sample(false,true)&&gate.valid()==1,"re-register resets streak and keeps valid count");
        check(!gate.sample(false,false),"malformed input does not count as an all-zero frame");
        for(int i=0;i<limit-1;i++)check(!gate.sample(false,true),"empty series "+i);
        check(gate.sample(false,true),"disable at the sustained empty-frame threshold");
        check(gate.valid()==1,"only usable data counts toward valid");
    }

    static void gating(){
        check(HistogramGate.decode(null)==HistogramGate.DEFAULT_ENABLED&&HistogramGate.decode("bogus")==HistogramGate.DEFAULT_ENABLED,"default");
        check(HistogramGate.decode("on")&&!HistogramGate.decode("off")&&HistogramGate.encode(true).equals("on")&&HistogramGate.encode(false).equals("off"),"codec");
        // enabled,supported,open,info,gallery,idleLive,colored,composing,registered
        check(HistogramGate.wanted(true,true,true,true,false,true,true,true,false),"coloured preview composing");
        check(!HistogramGate.wanted(true,true,true,true,false,true,true,false,true),"half-press (not composing) clears");
        check(!HistogramGate.wanted(true,true,true,true,false,false,true,true,true),"coloured, not idle (shot/review) clears");
        check(HistogramGate.wanted(true,true,true,true,false,true,false,false,false),"original colour idle registers");
        check(HistogramGate.wanted(true,true,true,true,false,false,false,false,true),"original colour keeps it through the shot");
        check(!HistogramGate.wanted(true,true,true,true,false,false,false,false,false),"original colour never registers mid-shot");
        boolean[] base={true,true,true,true};
        for(int off=0;off<4;off++){
            boolean[] f=base.clone();f[off]=false;
            check(!HistogramGate.wanted(f[0],f[1],f[2],f[3],false,true,false,false,true),"off/unsupported/closed/DISP clears "+off);
        }
        check(!HistogramGate.wanted(true,true,true,true,true,true,false,false,true),"history clears");
        check(HistogramGate.drawn(true,true,true)&&!HistogramGate.drawn(false,true,true)&&!HistogramGate.drawn(true,false,true)&&!HistogramGate.drawn(true,true,false),"drawn");
    }
}

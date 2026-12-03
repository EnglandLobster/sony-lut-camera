package io.github.englandlobster.lutcamera;

public final class ReviewZoomTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}

    public static void main(String[] args)throws Exception{
        ReviewZoom zoom=new ReviewZoom();
        check(zoom.percent==ReviewZoom.MIN&&!zoom.zoomed()&&zoom.panX==0&&zoom.panY==0,"starts fitted and centred");
        check(zoom.zoomBy(ReviewZoom.STEP),"first lever step changes the size");
        check(zoom.percent==ReviewZoom.MIN+ReviewZoom.STEP&&zoom.zoomed(),"one step up: "+zoom.percent);

        // Never below 100%, never above the limit.
        zoom.zoomBy(-10000);
        check(zoom.percent==ReviewZoom.MIN&&!zoom.zoomed(),"clamps at 100%");
        check(!zoom.zoomBy(-ReviewZoom.STEP),"no change below 100%");
        zoom.zoomBy(10000);
        check(zoom.percent==ReviewZoom.MAX,"clamps at the maximum: "+zoom.percent);
        check(!zoom.zoomBy(ReviewZoom.STEP),"no change above the maximum");
        check(zoom.zoomed(),"maximum is enlarged");

        // Pan: centred while the photo is not larger than the view, else the
        // edges stop at the view.
        check(ReviewZoom.clampAxis(0,800,800)==0,"same size is centred");
        check(ReviewZoom.clampAxis(120,600,800)==0,"smaller is centred");
        check(ReviewZoom.clampAxis(120,1600,800)==120,"inside the slack stays");
        check(ReviewZoom.clampAxis(5000,1600,800)==400,"stops at the right edge");
        check(ReviewZoom.clampAxis(-5000,1600,800)==-400,"stops at the left edge");

        zoom.panX=5000;zoom.panY=-5000;
        zoom.clamp(1600,1200,800,600);
        check(zoom.panX==400&&zoom.panY==-300,"both axes clamp: "+zoom.panX+","+zoom.panY);

        // Edge arrows: both sides while centred, one per reached edge, none
        // at the fitted size.
        int edges=ReviewZoom.edges(0,0,1600,1200,800,600);
        check(edges==(ReviewZoom.EDGE_LEFT|ReviewZoom.EDGE_RIGHT|ReviewZoom.EDGE_TOP|ReviewZoom.EDGE_BOTTOM),
            "centred enlarged shows all four arrows: "+edges);
        edges=ReviewZoom.edges(400,300,1600,1200,800,600);
        check(edges==(ReviewZoom.EDGE_RIGHT|ReviewZoom.EDGE_BOTTOM),"top-left reached: "+edges);
        edges=ReviewZoom.edges(-400,-300,1600,1200,800,600);
        check(edges==(ReviewZoom.EDGE_LEFT|ReviewZoom.EDGE_TOP),"bottom-right reached: "+edges);
        check(ReviewZoom.edges(0,0,800,600,800,600)==0,"fitted size shows no arrows");

        zoom.reset();
        check(zoom.percent==ReviewZoom.MIN&&zoom.panX==0&&zoom.panY==0,"reset fits and centres");

        // Zoom copy memory: Sony's MPF previews decode at their own size in
        // RGB_565, half of ARGB_8888; anything larger is halved.
        long cap=1920L*1080*2;
        check(ReviewZoom.sample(1616,1080,1920,cap,2)==1,"3:2 MPF preview at full size");
        check(ReviewZoom.bytes(1616,1080,1,2)==1616L*1080*2,"3:2 preview is 3.4 MB in RGB_565");
        check(ReviewZoom.sample(1920,1080,1920,cap,2)==1,"16:9 MPF preview at full size");
        check(ReviewZoom.sample(1080,1616,1920,cap,2)==1,"portrait preview (stored turned) at full size");
        check(ReviewZoom.sample(6000,4000,1920,cap,2)==4,"a full photo is quartered: "+ReviewZoom.sample(6000,4000,1920,cap,2));
        check(ReviewZoom.sample(1900,1900,1920,cap,2)==2,"pixel budget halves a large square");
        check(ReviewZoom.bytes(1616,1080,2,2)==808L*540*2,"sample rounds down like BitmapFactory");
        // Headroom: never decode into the last HEAP_RESERVE.
        long needed=ReviewZoom.bytes(1616,1080,1,2);
        check(ReviewZoom.affordable(needed,needed+ReviewZoom.HEAP_RESERVE),"exact reserve is enough");
        check(!ReviewZoom.affordable(needed,needed+ReviewZoom.HEAP_RESERVE-1),"below the reserve stays on the preview");
        check(!ReviewZoom.affordable(needed,0)&&!ReviewZoom.affordable(0,1L<<30),"no headroom or nothing to decode");
        // Bodies without a zoom lever: the magnify key steps 200/300/400 %, then fits again.
        check(ReviewZoom.nextLevel(100)==200&&ReviewZoom.nextLevel(200)==300&&ReviewZoom.nextLevel(300)==400&&ReviewZoom.nextLevel(400)==100,"magnify cycle");
        check(ReviewZoom.nextLevel(220)==300&&ReviewZoom.nextLevel(380)==400,"a lever-made level goes to the next step");
        // The magnify codes (firmware ScalarInput: AEL 532, AFMF 533, AEL_AFMF 638)
        // never collide with a key the history already uses.
        check(UiKeyActions.magnify(532,0)&&UiKeyActions.magnify(0,533)&&UiKeyActions.magnify(638,638),"AEL / AF-MF keys magnify");
        int[] taken={UiKeyActions.DELETE,610,611,645,207,514,232,103,108,105,106,516,517,518,525,526,528,529,589,596,622,623,659,520};
        for(int code:taken)check(!UiKeyActions.magnify(code,code),"no collision with "+code);
        check(ZoomControl.key(532)==ZoomControl.NONE&&ZoomControl.key(638)==ZoomControl.NONE&&!UiKeyActions.exit(532,533),"not a lever or exit code");
        System.out.println("ReviewZoomTest passed: limits, pan clamp, edges, zoom copy sample and heap reserve, magnify key steps");
    }
}

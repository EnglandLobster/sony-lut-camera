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
    }
}

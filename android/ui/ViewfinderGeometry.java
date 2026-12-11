package io.github.englandlobster.lutcamera;

/** Fits photos and maps Sony's normalized focus coordinates in physical screen units. */
final class ViewfinderGeometry {
    private ViewfinderGeometry(){}
    static float fitWidth(float width,float height,float aspect){
        return Math.min(width,height*aspect);
    }
    static float focusCoordinate(float start,float span,float coordinate){
        return start+(Math.max(-1000,Math.min(1000,coordinate))+1000)*span/2000f;
    }
    static boolean matchesAspect(float width,float height,float aspect){
        return Math.abs(width-height*aspect)<=height*aspect*.02f;
    }
}

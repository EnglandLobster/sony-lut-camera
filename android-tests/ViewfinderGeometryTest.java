package io.github.englandlobster.lutcamera;

public final class ViewfinderGeometryTest {
    private static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}
    private static boolean close(float a,float b){return Math.abs(a-b)<.01f;}

    public static void main(String[] args){
        for(float ratio:new float[]{1.5f,16f/9,4f/3,1f}){
            float width=ViewfinderGeometry.fitWidth(450,300,ratio),height=width/ratio;
            check(width<=450&&height<=300.01f,"develop frame fits "+ratio);
            check(ViewfinderGeometry.matchesAspect(width,height,ratio),"physical ratio preserved "+ratio);
            check(close(ViewfinderGeometry.focusCoordinate(40,width,0),40+width/2),"focus centre");
            check(close(ViewfinderGeometry.focusCoordinate(40,width,1100),40+width),"focus clipped at edge");
            float[][] grid=CompositionGrid.SQUARE.lines(ratio);
            check(close((grid[1][0]-grid[0][0])*width,height/4),"square cells "+ratio);
            float[][] cross=CompositionGrid.CENTER.lines(ratio);
            check(close((cross[0][2]-cross[0][0])*width,(cross[1][3]-cross[1][1])*height),"equal cross arms "+ratio);
        }
        System.out.println("PASS 3:2 / 16:9 / 4:3 / 1:1 finder and develop geometry, focus coordinates and grid");
    }
}

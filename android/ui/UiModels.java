package io.github.englandlobster.lutcamera;

final class UiList {
    static int clamp(int index,int count){return count<=0?0:Math.max(0,Math.min(count-1,index));}
    static int move(int index,int delta,int count){return clamp(index+delta,count);}
    /** ↑ / ↓ in a list: a new press on the first row goes to the last one and
     * back. Held keys and dials (wrap false) stop at the ends, so a list never
     * runs round while the user looks for its end. */
    static int step(int index,int delta,int count,boolean wrap){
        int at=clamp(index,count),next=at+delta;
        if(!wrap||count<2||next>=0&&next<count)return clamp(next,count);
        return delta<0?count-1:0;
    }
    static int pageStart(int selected,int count,int pageSize){
        if(pageSize<1)throw new IllegalArgumentException("page size");
        return clamp(selected,count)/pageSize*pageSize;
    }
    /** First visible row of a scrolling window (LUT library list, viewfinder
     * lists): lead rows of context stay above the highlight and the window
     * stays full at the end of the list, so the highlight itself moves over
     * the first and last rows and the rows scroll in between. */
    static int windowStart(int selected,int count,int visible,int lead){
        if(visible<1)throw new IllegalArgumentException("visible rows");
        return Math.max(0,Math.min(clamp(selected,count)-lead,count-visible));
    }
}
/** 字体大小 (应用设置): 标准, or 大 for users who cannot read the menus on a
 * 3-inch screen. One choice for the LUT library, the settings and the capture
 * overlays; 大 also gives the rows more height and shows fewer of them. Set
 * once per process (the capture process gets it with its Intent) and again when
 * the setting changes; views read it while drawing. */
final class UiText {
    static final String OPTIONS=UiMotion.OPTIONS,OPTION="text_size",EXTRA="ui_text_size",STANDARD="standard",LARGE="large";
    private static volatile boolean large;
    private UiText(){}
    static void use(String value){large=LARGE.equals(value);}
    static boolean large(){return large;}
    static String value(){return large?LARGE:STANDARD;}
    static String next(){return large?STANDARD:LARGE;}
    /** The size for a text drawn at this size in 标准: a quarter to a third
     * larger, small print more than titles. */
    static float size(float standard){return !large?standard:standard<18?standard+4:standard+5;}
    /** One of two layout values. */
    static float pick(float standard,float big){return large?big:standard;}
}
final class PreviewRequest {
    private long generation;
    synchronized long next(){return ++generation;}
    synchronized boolean current(long token){return token==generation;}
}

/** User-facing pipeline milestones. Mutated only on the UI thread. */
final class CaptureProgress {
    enum Stage { CAPTURE, DEVELOP, GRADE, SAVE }
    private long shot;
    private Stage stage=Stage.CAPTURE;
    void begin(long nextShot){shot=nextShot;stage=Stage.CAPTURE;}
    Stage stage(){return stage;}
    boolean advance(long eventShot,Stage next){
        if(eventShot!=shot||next.ordinal()<stage.ordinal())return false;
        stage=next;return true;
    }
}

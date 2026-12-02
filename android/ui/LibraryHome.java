package io.github.englandlobster.lutcamera;

import java.util.*;

/** Home screen (LUT 库) focus model, Scheme C (owner 2026-12-02): a category
 * sidebar (CATEGORIES) beside the LUT list (LIST); the right column shows the
 * highlighted LUT. Pure Java, so the host and the API10 emulator test the same
 * rules the camera runs.
 *
 * Keys: ← list → sidebar, → and ● sidebar → list, ↑↓ / dial move inside the
 * focused pane, ● on the list starts capture. Moving the category highlight
 * switches the list at once (current LUT if the group has it, else the first).
 * The app opens on 全部 with the list focused on the current LUT, so ● still
 * enters capture with one press. */
final class LibraryHome {
    enum Pane {CATEGORIES,LIST}
    /** Result of key(), dial() and the taps. MOVED: redraw and refresh the
     * reference photo; CAPTURE: start capture with highlighted(). */
    static final int NONE=0,MOVED=1,CAPTURE=2;
    /** Visible rows: six LUTs, eight categories per page. */
    static final int LIST_ROWS=6,CATEGORY_ROWS=8;

    private LutCategories categories;
    private String group=LutCategories.ALL,currentId;
    private List<LutLibrary.Entry> shown;
    private int index;
    private Pane pane=Pane.LIST;

    LibraryHome(LutCategories categories){this.categories=categories;shown=categories.members(group);}

    /** Library opened: 全部, list focused, the current LUT highlighted. */
    void open(LutCategories categories,String currentId){
        this.categories=categories;this.currentId=currentId;group=LutCategories.ALL;pane=Pane.LIST;
        shown=categories.members(group);index=preferred();
    }
    /** New lists after a favourite, delete or import. The group stays while it
     * still has LUTs (else 全部); keepId stays highlighted when shown, else the
     * row position is kept. The focused pane stays. */
    void update(LutCategories categories,String currentId,String keepId){
        this.categories=categories;this.currentId=currentId;
        group=categories.resolve(group);shown=categories.members(group);
        int at=indexOf(keepId);index=at>=0?at:UiList.clamp(index,shown.size());
    }
    /** Shows this LUT in the list: switches to 全部 when the current group
     * hides it, and focuses the list (after import, capture, gallery). */
    void reveal(String id){
        if(indexOf(id)<0&&!group.equals(LutCategories.ALL)){group=LutCategories.ALL;shown=categories.members(group);}
        int at=indexOf(id);index=at>=0?at:UiList.clamp(index,shown.size());pane=Pane.LIST;
    }
    /** The active LUT (当前 badge, preferred row when switching groups). */
    void current(String id){currentId=id;}

    int key(int action){
        if(action==UiKeyActions.UP||action==UiKeyActions.DOWN)return move(action==UiKeyActions.UP?-1:1);
        if(action==UiKeyActions.LEFT){if(pane==Pane.CATEGORIES)return NONE;pane=Pane.CATEGORIES;return MOVED;}
        if(action==UiKeyActions.RIGHT){if(pane==Pane.LIST)return NONE;pane=Pane.LIST;return MOVED;}
        if(action==UiKeyActions.OK){
            if(pane==Pane.CATEGORIES){pane=Pane.LIST;return MOVED;}
            return shown.isEmpty()?NONE:CAPTURE;
        }
        return NONE;
    }
    /** Rotary input moves inside the focused pane like ↑↓. */
    int dial(int delta){return delta==0?NONE:move(delta<0?-1:1);}
    private int move(int delta){
        if(pane==Pane.LIST){int next=UiList.move(index,delta,shown.size());if(next==index)return NONE;index=next;return MOVED;}
        List<String> groups=categories.groups();int at=groups.indexOf(group),next=UiList.move(at,delta,groups.size());
        if(next==at)return NONE;select(groups.get(next));return MOVED;
    }
    private void select(String next){group=next;shown=categories.members(group);index=preferred();}
    /** Touch: the first tap on a category switches to it with the sidebar
     * focused; a tap on the already active one moves to the list (like ●). */
    int tapCategory(int row){
        List<String> groups=categories.groups();if(row<0||row>=groups.size())return NONE;
        String target=groups.get(row);
        if(target.equals(group)){if(pane==Pane.LIST)return NONE;pane=Pane.LIST;return MOVED;}
        select(target);pane=Pane.CATEGORIES;return MOVED;
    }
    /** Touch: the first tap highlights a LUT (reference photo); a tap on the
     * highlighted one with the list focused starts capture (like ●). */
    int tapLut(int row){
        if(row<0||row>=shown.size())return NONE;
        if(pane==Pane.LIST&&row==index)return CAPTURE;
        index=row;pane=Pane.LIST;return MOVED;
    }

    /** First visible LUT row: a six-row window that keeps two rows of
     * context above the highlight and stays full at the end of the list
     * (a seven-LUT group opened on its last LUT still shows six rows). */
    static int listStart(int selected,int count){
        return Math.max(0,Math.min(UiList.clamp(selected,count)-2,count-LIST_ROWS));
    }
    private int preferred(){int at=indexOf(currentId);return at>=0?at:0;}
    private int indexOf(String id){if(id==null)return -1;for(int i=0;i<shown.size();i++)if(shown.get(i).id.equals(id))return i;return -1;}

    Pane pane(){return pane;}
    String group(){return group;}
    List<String> groups(){return categories.groups();}
    int groupIndex(){return Math.max(0,categories.groups().indexOf(group));}
    int count(String group){return categories.members(group).size();}
    boolean favorite(String id){return categories.favorite(id);}
    String groupOf(LutLibrary.Entry entry){return categories.groupOf(entry);}
    List<LutLibrary.Entry> shown(){return new ArrayList<LutLibrary.Entry>(shown);}
    int index(){return UiList.clamp(index,shown.size());}
    /** The highlighted LUT, or null when the list is empty. */
    LutLibrary.Entry highlighted(){return shown.isEmpty()?null:shown.get(index());}
    String currentId(){return currentId;}

    /** Column geometry in CameraPage's logical units: height 480, width
     * 640 on 4:3 LCDs, 720 on 3:2 LCDs, anything between for EVFs after the
     * pixel-aspect correction. Bars: 40 px on top, 38 px at the bottom. */
    static final class Layout {
        static final float SIDE=16,GAP=8,TOP=40,BOTTOM=442,CONTENT_TOP=48,
            ROW_HEIGHT=60,ROW_GAP=5,CATEGORY_HEIGHT=44,CATEGORY_GAP=4,CARD_HEIGHT=78;
        final float width,leftX,leftRight,listX,listRight,previewX,previewRight,previewBottom,cardTop,cardBottom;
        Layout(float width){
            this.width=width;
            float extra=Math.max(0,Math.min(80,width-640));
            float left=122+extra*14/80,list=248+extra*52/80;
            leftX=SIDE;leftRight=leftX+left;listX=leftRight+GAP;listRight=listX+list;
            previewX=listRight+GAP;previewRight=width-SIDE;
            cardBottom=CONTENT_TOP+LIST_ROWS*ROW_HEIGHT+(LIST_ROWS-1)*ROW_GAP;cardTop=cardBottom-CARD_HEIGHT;
            previewBottom=cardTop-GAP;
        }
        float rowTop(int visible){return CONTENT_TOP+visible*(ROW_HEIGHT+ROW_GAP);}
        float categoryTop(int visible){return CONTENT_TOP+visible*(CATEGORY_HEIGHT+CATEGORY_GAP);}
        /** Visible row under a point, or -1. */
        int listRowAt(float x,float y){return x<listX||x>listRight?-1:slot(y,ROW_HEIGHT,ROW_GAP,LIST_ROWS);}
        int categoryRowAt(float x,float y){return x<leftX||x>leftRight?-1:slot(y,CATEGORY_HEIGHT,CATEGORY_GAP,CATEGORY_ROWS);}
        private static int slot(float y,float height,float gap,int rows){
            if(y<CONTENT_TOP)return -1;int row=(int)((y-CONTENT_TOP)/(height+gap));
            if(row>=rows||y-CONTENT_TOP-row*(height+gap)>height)return -1;return row;
        }
    }
}

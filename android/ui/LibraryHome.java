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
 * enters capture with one press.
 *
 * → on the list opens the highlighted LUT's own actions in the right column
 * (ACTIONS: 收藏, plus 删除 for imported LUTs; owner 2026-12-02 after the
 * A6300 test: per-LUT settings behind →, MENU only for app settings).
 * ↑↓ / dial pick an action, ● runs it, ← or MENU (BACK) return to the list. */
final class LibraryHome {
    enum Pane {CATEGORIES,LIST,ACTIONS}
    /** Result of key(), dial() and the taps. MOVED: redraw and refresh the
     * reference photo; CAPTURE: start capture with highlighted(); FAVORITE,
     * DELETE: run that action on highlighted(). */
    static final int NONE=0,MOVED=1,CAPTURE=2,FAVORITE=3,DELETE=4;
    /** MENU on the home screen: app settings only, in this order (the
     * activity appends 测试连接 when the debug helper is installed). Per-LUT
     * actions (收藏, 删除) are behind →. 语言 / Language comes first so a
     * user who cannot read the current language finds it on the first row; 字体大小
     * follows for one who cannot read the small print. */
    static final String LANGUAGE="语言",TEXT_SIZE="字体大小";
    static final String[] SETTINGS={LANGUAGE,TEXT_SIZE,"导入 LUT","应用内相册","保存方式","照片规格","拍摄底色","极速调色","极速抓拍","界面动效","导出诊断日志","使用说明","退出应用"};
    /** Visible rows: six LUTs, eight categories per page. */
    static final int LIST_ROWS=6,CATEGORY_ROWS=8;
    /** The same with 字体大小：大: five and six taller rows in the same height. */
    static final int LARGE_LIST_ROWS=5,LARGE_CATEGORY_ROWS=6;
    static int listRows(){return UiText.large()?LARGE_LIST_ROWS:LIST_ROWS;}
    static int categoryRows(){return UiText.large()?LARGE_CATEGORY_ROWS:CATEGORY_ROWS;}
    /** Rows of context kept above the highlighted LUT while the list scrolls. */
    static final int LIST_LEAD=2;

    private LutCategories categories;
    private String group=LutCategories.ALL,currentId;
    private List<LutLibrary.Entry> shown;
    private int index;
    private Pane pane=Pane.LIST;
    private int action;
    /** LUTs that cannot be deleted (built-ins): no 删除 action. */
    private final Set<String> fixed=new HashSet<String>();

    LibraryHome(LutCategories categories){this.categories=categories;shown=categories.members(group);}

    /** Library opened: 全部, list focused, the current LUT highlighted. */
    void open(LutCategories categories,String currentId){
        this.categories=categories;this.currentId=currentId;group=LutCategories.ALL;pane=Pane.LIST;
        shown=categories.members(group);index=preferred();
    }
    /** New lists after a favourite, delete or import. The group stays while it
     * still has LUTs (else 全部); keepId stays highlighted when shown, else the
     * row position is kept. The focused pane stays, except that the actions
     * of a LUT that is no longer listed close (back to the list). */
    void update(LutCategories categories,String currentId,String keepId){
        this.categories=categories;this.currentId=currentId;
        group=categories.resolve(group);shown=categories.members(group);
        int at=indexOf(keepId);index=at>=0?at:UiList.clamp(index,shown.size());
        if(pane==Pane.ACTIONS){if(at<0)pane=Pane.LIST;else action=UiList.clamp(action,actions().size());}
    }
    /** Built-in LUT ids have only the favourite action. */
    void fixed(Collection<String> ids){fixed.clear();fixed.addAll(ids);}
    /** Shows this LUT in the list: switches to 全部 when the current group
     * hides it, and focuses the list (after import, capture, gallery). */
    void reveal(String id){
        if(indexOf(id)<0&&!group.equals(LutCategories.ALL)){group=LutCategories.ALL;shown=categories.members(group);}
        int at=indexOf(id);index=at>=0?at:UiList.clamp(index,shown.size());pane=Pane.LIST;
    }
    /** The active LUT (当前 badge, preferred row when switching groups). */
    void current(String id){currentId=id;}

    /** BACK (MENU) returns from the LUT actions to the list; elsewhere it is
     * NONE and the activity opens the app settings. */
    int key(int key){return key(key,false);}
    /** repeat: the key is held down; the highlight then stops at the ends. */
    int key(int key,boolean repeat){
        if(key==UiKeyActions.UP||key==UiKeyActions.DOWN)return move(key==UiKeyActions.UP?-1:1,!repeat);
        if(key==UiKeyActions.LEFT){
            if(pane==Pane.CATEGORIES)return NONE;
            pane=pane==Pane.ACTIONS?Pane.LIST:Pane.CATEGORIES;return MOVED;
        }
        if(key==UiKeyActions.RIGHT){
            if(pane==Pane.CATEGORIES){pane=Pane.LIST;return MOVED;}
            if(pane==Pane.LIST)return openActions();
            return NONE;
        }
        if(key==UiKeyActions.BACK){if(pane!=Pane.ACTIONS)return NONE;pane=Pane.LIST;return MOVED;}
        if(key==UiKeyActions.OK){
            if(pane==Pane.CATEGORIES){pane=Pane.LIST;return MOVED;}
            if(pane==Pane.ACTIONS)return run();
            return shown.isEmpty()?NONE:CAPTURE;
        }
        return NONE;
    }
    private int openActions(){if(shown.isEmpty())return NONE;pane=Pane.ACTIONS;action=0;return MOVED;}
    private int run(){List<Integer> list=actions();return list.isEmpty()?NONE:list.get(UiList.clamp(action,list.size()));}
    /** The highlighted LUT's actions, in display order: FAVORITE, then
     * DELETE unless it is a built-in. Empty when the list is empty. */
    List<Integer> actions(){
        List<Integer> list=new ArrayList<Integer>();LutLibrary.Entry entry=highlighted();if(entry==null)return list;
        list.add(FAVORITE);if(!fixed.contains(entry.id))list.add(DELETE);return list;
    }
    int action(){return UiList.clamp(action,actions().size());}
    /** Rotary input moves inside the focused pane like ↑↓. */
    int dial(int delta){return delta==0?NONE:move(delta<0?-1:1,false);}
    /** wrap: from the first row up to the last one and back, in every pane. */
    private int move(int delta,boolean wrap){
        if(pane==Pane.LIST){int next=UiList.step(index,delta,shown.size(),wrap);if(next==index)return NONE;index=next;return MOVED;}
        if(pane==Pane.ACTIONS){int count=actions().size(),at=UiList.clamp(action,count),next=UiList.step(at,delta,count,wrap);if(next==at)return NONE;action=next;return MOVED;}
        List<String> groups=categories.groups();int at=groups.indexOf(group),next=UiList.step(at,delta,groups.size(),wrap);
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
    /** Touch: a tap on the right column (photo or info card) with the list
     * focused opens the highlighted LUT's actions, like →. */
    int tapPreview(){return pane==Pane.LIST?openActions():NONE;}
    /** Touch: a tap on an action row runs it at once (like the other menus). */
    int tapAction(int row){
        if(pane!=Pane.ACTIONS)return NONE;List<Integer> list=actions();
        if(row<0||row>=list.size())return NONE;action=row;return list.get(row);
    }

    /** First visible LUT row: a six-row window that keeps two rows of
     * context above the highlight and stays full at the end of the list
     * (a seven-LUT group opened on its last LUT still shows six rows). */
    static int listStart(int selected,int count){
        return UiList.windowStart(selected,count,listRows(),LIST_LEAD);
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
            ROW_HEIGHT=60,ROW_GAP=5,CATEGORY_HEIGHT=44,CATEGORY_GAP=4,CARD_HEIGHT=78,
            ACTION_HEIGHT=44,ACTION_GAP=5,ACTION_ROWS=2,ACTION_TITLE=44;
        /** This layout's rows: the constants above are 字体大小 标准. */
        final boolean large;final int listRows,categoryRows;
        final float rowHeight,rowGap=ROW_GAP,categoryHeight,categoryGap,cardHeight,actionHeight,actionGap=ACTION_GAP,actionTitle;
        final float width,leftX,leftRight,listX,listRight,previewX,previewRight,previewBottom,cardTop,cardBottom;
        /** LUT actions (right column, ACTIONS focus): compact photo, title, up to two action rows. */
        final float actionsTop,actionTitleTop,compactBottom;
        Layout(float width){
            this.width=width;large=UiText.large();
            listRows=LibraryHome.listRows();categoryRows=LibraryHome.categoryRows();
            // 大: five 73 px LUT rows and six 60 px categories fill the same 385 px.
            rowHeight=large?73:ROW_HEIGHT;categoryHeight=large?60:CATEGORY_HEIGHT;categoryGap=large?5:CATEGORY_GAP;
            cardHeight=large?94:CARD_HEIGHT;actionHeight=large?58:ACTION_HEIGHT;actionTitle=large?56:ACTION_TITLE;
            float extra=Math.max(0,Math.min(80,width-640));
            float left=(large?136:122)+extra*14/80,list=(large?262:248)+extra*52/80;
            leftX=SIDE;leftRight=leftX+left;listX=leftRight+GAP;listRight=listX+list;
            previewX=listRight+GAP;previewRight=width-SIDE;
            cardBottom=CONTENT_TOP+listRows*rowHeight+(listRows-1)*rowGap;cardTop=cardBottom-cardHeight;
            previewBottom=cardTop-GAP;
            actionsTop=cardBottom-ACTION_ROWS*actionHeight-(ACTION_ROWS-1)*actionGap;
            actionTitleTop=actionsTop-GAP-actionTitle;compactBottom=actionTitleTop-GAP;
        }
        float actionTop(int row){return actionsTop+row*(actionHeight+actionGap);}
        int actionRowAt(float x,float y){
            if(x<previewX||x>previewRight||y<actionsTop)return -1;int row=(int)((y-actionsTop)/(actionHeight+actionGap));
            if(row>=ACTION_ROWS||y-actionsTop-row*(actionHeight+actionGap)>actionHeight)return -1;return row;
        }
        boolean inPreviewColumn(float x,float y){return x>=previewX&&x<=previewRight&&y>=CONTENT_TOP&&y<=cardBottom;}
        float rowTop(int visible){return CONTENT_TOP+visible*(rowHeight+rowGap);}
        float categoryTop(int visible){return CONTENT_TOP+visible*(categoryHeight+categoryGap);}
        /** Visible row under a point, or -1. */
        int listRowAt(float x,float y){return x<listX||x>listRight?-1:slot(y,rowHeight,rowGap,listRows);}
        int categoryRowAt(float x,float y){return x<leftX||x>leftRight?-1:slot(y,categoryHeight,categoryGap,categoryRows);}
        private static int slot(float y,float height,float gap,int rows){
            if(y<CONTENT_TOP)return -1;int row=(int)((y-CONTENT_TOP)/(height+gap));
            if(row>=rows||y-CONTENT_TOP-row*(height+gap)>height)return -1;return row;
        }
    }
}

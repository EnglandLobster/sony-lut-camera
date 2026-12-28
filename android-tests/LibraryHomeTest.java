package io.github.englandlobster.lutcamera;

import java.io.File;
import java.util.*;

/** Scheme C home screen focus model (LibraryHome): category sidebar and LUT
 * list, keys, dial, taps, live category switching, empty-group fallback and
 * focus after import / capture, plus the column geometry for 640 and 720
 * logical widths. Java 7 / API10: runs on the host and in the API10 emulator. */
public final class LibraryHomeTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static String id(int n){String hex=Integer.toHexString(n);StringBuilder s=new StringBuilder();while(s.length()+hex.length()<64)s.append('0');return s.append(hex).toString();}
    private static LutLibrary.Entry entry(int n,String name){return new LutLibrary.Entry(id(n),name,"test",33,new File("TABLE.CUB"));}
    private static List<String> list(String... values){return Arrays.asList(values);}
    private static final int UP=UiKeyActions.UP,DOWN=UiKeyActions.DOWN,LEFT=UiKeyActions.LEFT,RIGHT=UiKeyActions.RIGHT,OK=UiKeyActions.OK;

    // 全部 order: C200, Portra, Gold, GR NEG, GR POS, Mine A, Mine B, Mine C.
    static final LutLibrary.Entry C200=entry(1,"Fuji C200"),PORTRA=entry(2,"Kodak Portra400"),GOLD=entry(3,"Kodak Gold200"),
        GRNEG=entry(4,"Ricoh GR NEG"),GRPOS=entry(5,"Ricoh GR POS"),MINEA=entry(6,"Mine A"),MINEB=entry(7,"Mine B"),MINEC=entry(8,"Mine C");
    static final List<LutLibrary.Entry> LIBRARY=Arrays.asList(C200,PORTRA,GOLD,GRNEG,GRPOS,MINEA,MINEB,MINEC);
    static Map<String,String> builtin(){
        Map<String,String> m=new LinkedHashMap<String,String>();
        m.put(C200.id,"胶片");m.put(PORTRA.id,"胶片");m.put(GOLD.id,"胶片");m.put(GRNEG.id,"仿机型");m.put(GRPOS.id,"仿机型");return m;
    }
    static LutCategories categories(List<LutLibrary.Entry> library,List<String> favorites,List<String> recent){return new LutCategories(library,builtin(),favorites,recent);}

    public static void main(String[] args){
        launch();
        panes();
        categorySwitching();
        listMovement();
        dial();
        capture();
        emptyFallback();
        afterImportAndCapture();
        touch();
        actions();
        settings();wrapsAround();largeText();
        emptyLibrary();
        layout();
        System.out.println("PASS_LIBRARY_HOME");
    }

    /** Opens on 全部, list focused, current LUT highlighted: one ● captures. */
    private static void launch(){
        LibraryHome home=new LibraryHome(categories(LIBRARY,new ArrayList<String>(),new ArrayList<String>()));
        home.open(categories(LIBRARY,new ArrayList<String>(),new ArrayList<String>()),GRPOS.id);
        require(home.pane()==LibraryHome.Pane.LIST&&home.group().equals("全部"),"launch: 全部 + list");
        require(home.highlighted()==GRPOS&&home.index()==4,"launch highlights current LUT");
        require(home.key(OK)==LibraryHome.CAPTURE&&home.highlighted()==GRPOS,"one ● starts capture with the current LUT");
        // Unknown current id (deleted elsewhere): first row.
        home.open(categories(LIBRARY,new ArrayList<String>(),new ArrayList<String>()),id(99));
        require(home.index()==0&&home.highlighted()==C200,"unknown current → first row");
        home.open(categories(LIBRARY,new ArrayList<String>(),new ArrayList<String>()),null);
        require(home.index()==0,"no current → first row");
    }

    /** ← list → sidebar (no-op on sidebar), → sidebar → list (no-op on list), ● sidebar → list. */
    private static void panes(){
        LibraryHome home=opened(GOLD.id);
        require(home.key(RIGHT)==LibraryHome.MOVED&&home.pane()==LibraryHome.Pane.ACTIONS,"→ on list opens the LUT actions (no import jump)");
        require(home.key(LEFT)==LibraryHome.MOVED&&home.pane()==LibraryHome.Pane.LIST,"← from the actions back to the list");
        require(home.key(LEFT)==LibraryHome.MOVED&&home.pane()==LibraryHome.Pane.CATEGORIES,"← list → categories");
        require(home.key(LEFT)==LibraryHome.NONE&&home.pane()==LibraryHome.Pane.CATEGORIES,"← on categories is a no-op (no gallery jump)");
        require(home.key(RIGHT)==LibraryHome.MOVED&&home.pane()==LibraryHome.Pane.LIST,"→ categories → list");
        home.key(LEFT);
        require(home.key(OK)==LibraryHome.MOVED&&home.pane()==LibraryHome.Pane.LIST,"● on categories → list, no capture");
        require(home.highlighted()==GOLD,"pane changes keep the highlight");
        require(home.key(UiKeyActions.BACK)==LibraryHome.NONE&&home.key(UiKeyActions.PLAY)==LibraryHome.NONE&&home.key(UiKeyActions.NONE)==LibraryHome.NONE,"BACK/PLAY are the activity's");
    }

    /** ↑↓ on the sidebar switches the list at once; current LUT preferred, else row 0. */
    private static void categorySwitching(){
        LibraryHome home=new LibraryHome(categories(LIBRARY,list(MINEB.id),list(GRNEG.id)));
        home.open(categories(LIBRARY,list(MINEB.id),list(GRNEG.id)),GRNEG.id);
        require(home.groups().equals(list("全部","常用","收藏","胶片","仿机型","自定义")),"groups: "+home.groups());
        home.key(LEFT);
        require(home.key(UP,true)==LibraryHome.NONE&&home.group().equals("全部"),"held ↑ at the top stays");
        require(home.key(DOWN)==LibraryHome.MOVED&&home.group().equals("常用")&&home.highlighted()==GRNEG,"常用 has the current LUT");
        require(home.key(DOWN)==LibraryHome.MOVED&&home.group().equals("收藏")&&home.highlighted()==MINEB&&home.index()==0,"收藏 without current → row 0");
        require(home.key(DOWN)==LibraryHome.MOVED&&home.group().equals("胶片")&&home.shown().size()==3&&home.index()==0,"胶片 → first");
        require(home.key(DOWN)==LibraryHome.MOVED&&home.group().equals("仿机型")&&home.highlighted()==GRNEG&&home.index()==0,"仿机型 prefers current");
        require(home.key(DOWN)==LibraryHome.MOVED&&home.group().equals("自定义")&&home.highlighted()==MINEA,"自定义");
        require(home.key(DOWN,true)==LibraryHome.NONE&&home.group().equals("自定义"),"held ↓ at the bottom stays");
        require(home.pane()==LibraryHome.Pane.CATEGORIES,"category moves keep sidebar focus");
        require(home.count("胶片")==3&&home.count("仿机型")==2&&home.count("全部")==8&&home.groupIndex()==5,"counts for the sidebar");
        // Back to the list: ↓ moves the LUT inside the chosen group.
        home.key(RIGHT);require(home.key(DOWN)==LibraryHome.MOVED&&home.highlighted()==MINEB,"↓ in 自定义");
        // Leaving and returning to a group re-prefers the current LUT, not the old row.
        home.key(LEFT);home.key(UP);home.key(UP);require(home.group().equals("胶片")&&home.index()==0,"胶片 again → row 0");
        home.current(GOLD.id);home.key(DOWN);home.key(UP);require(home.group().equals("胶片")&&home.highlighted()==GOLD,"new current LUT preferred");
    }

    /** ↑↓ on the list move across pages of six; ends clamp. */
    private static void listMovement(){
        LibraryHome home=opened(C200.id);
        require(home.key(UP,true)==LibraryHome.NONE&&home.index()==0,"held ↑ at first row stays");
        for(int i=1;i<8;i++)require(home.key(DOWN)==LibraryHome.MOVED&&home.index()==i,"↓ row "+i);
        require(home.key(DOWN,true)==LibraryHome.NONE&&home.highlighted()==MINEC,"held ↓ at the last row stays");
        // Six-row window: two rows of context above, full at the end.
        require(LibraryHome.listStart(0,8)==0&&LibraryHome.listStart(2,8)==0&&LibraryHome.listStart(3,8)==1&&LibraryHome.listStart(7,8)==2,"window over eight");
        require(LibraryHome.listStart(6,7)==1,"seven-LUT group opened on its last LUT shows six rows");
        require(LibraryHome.listStart(4,5)==0&&LibraryHome.listStart(0,0)==0&&LibraryHome.listStart(9,3)==0,"short lists start at 0");
        for(int count=0;count<20;count++)for(int sel=0;sel<count;sel++){int f=LibraryHome.listStart(sel,count);
            require(f>=0&&sel>=f&&sel<f+LibraryHome.LIST_ROWS&&(count<LibraryHome.LIST_ROWS||f+LibraryHome.LIST_ROWS<=count),"highlight visible, window full: "+sel+"/"+count);}
        require(home.group().equals("全部"),"list moves keep the group");
    }

    /** Dial moves inside the focused pane like ↑↓. */
    private static void dial(){
        LibraryHome home=opened(C200.id);
        require(home.dial(1)==LibraryHome.MOVED&&home.highlighted()==PORTRA,"dial + on list");
        require(home.dial(-1)==LibraryHome.MOVED&&home.highlighted()==C200&&home.dial(-1)==LibraryHome.NONE,"dial − on list, clamped");
        require(home.dial(0)==LibraryHome.NONE,"zero dial");
        home.key(LEFT);
        require(home.dial(1)==LibraryHome.MOVED&&home.group().equals("胶片")&&home.highlighted()==C200,"dial on sidebar switches the group (current preferred)");
        require(home.dial(5)==LibraryHome.MOVED&&home.group().equals("仿机型"),"a large dial step is one row");
    }

    /** ● on the list captures with the highlighted LUT, whatever the group. */
    private static void capture(){
        LibraryHome home=opened(C200.id);
        home.key(LEFT);home.key(DOWN);home.key(DOWN);require(home.group().equals("仿机型"),"to 仿机型");
        home.key(OK);require(home.pane()==LibraryHome.Pane.LIST,"● → list");
        home.key(DOWN);require(home.key(OK)==LibraryHome.CAPTURE&&home.highlighted()==GRPOS,"● captures GR POS");
    }

    /** Unfavouriting / deleting the last LUT of the active group → 全部, focus valid. */
    private static void emptyFallback(){
        LibraryHome home=new LibraryHome(categories(LIBRARY,list(PORTRA.id,GRNEG.id),new ArrayList<String>()));
        home.open(categories(LIBRARY,list(PORTRA.id,GRNEG.id),new ArrayList<String>()),C200.id);
        home.key(LEFT);home.key(DOWN);require(home.group().equals("收藏")&&home.highlighted()==PORTRA,"收藏 first");
        home.key(RIGHT);home.key(DOWN);require(home.highlighted()==GRNEG,"GR NEG highlighted in 收藏");
        // Unfavourite GR NEG: stays in 收藏 at the same row (clamped to the remaining one).
        home.update(categories(LIBRARY,list(PORTRA.id),new ArrayList<String>()),C200.id,GRNEG.id);
        require(home.group().equals("收藏")&&home.highlighted()==PORTRA&&home.pane()==LibraryHome.Pane.LIST,"unfavourite keeps the group and a valid row");
        // Unfavourite the last one: 收藏 disappears → 全部, the LUT stays highlighted.
        home.update(categories(LIBRARY,new ArrayList<String>(),new ArrayList<String>()),C200.id,PORTRA.id);
        require(home.group().equals("全部")&&home.highlighted()==PORTRA&&!home.groups().contains("收藏"),"emptied 收藏 → 全部 on the same LUT");
        // Favourite while in 全部 keeps the place; ★ shows.
        home.update(categories(LIBRARY,list(MINEA.id),new ArrayList<String>()),C200.id,PORTRA.id);
        require(home.group().equals("全部")&&home.highlighted()==PORTRA&&home.favorite(MINEA.id)&&home.groups().contains("收藏"),"favourite adds 收藏 to the sidebar");
        // Delete the only 自定义 LUT while the sidebar is focused on 自定义.
        List<LutLibrary.Entry> one=Arrays.asList(C200,MINEA);
        home.open(categories(one,new ArrayList<String>(),new ArrayList<String>()),C200.id);
        home.key(LEFT);home.key(DOWN);require(home.group().equals("胶片"),"胶片");home.key(DOWN);require(home.group().equals("自定义"),"自定义");
        home.key(RIGHT);
        home.update(categories(Arrays.asList(C200),new ArrayList<String>(),new ArrayList<String>()),C200.id,null);
        require(home.group().equals("全部")&&home.highlighted()==C200&&home.groups().equals(list("全部","胶片")),"deleting the last 自定义 → 全部");
        // Deleting a middle LUT: the next one takes the row.
        home.open(categories(LIBRARY,new ArrayList<String>(),new ArrayList<String>()),GOLD.id);
        List<LutLibrary.Entry> fewer=new ArrayList<LutLibrary.Entry>(LIBRARY);fewer.remove(GOLD);
        home.update(categories(fewer,new ArrayList<String>(),new ArrayList<String>()),C200.id,null);
        require(home.highlighted()==GRNEG&&home.index()==2,"deleted row taken by the next LUT");
        // Deleting the last row clamps.
        home.key(DOWN);home.key(DOWN);home.key(DOWN);home.key(DOWN);require(home.highlighted()==MINEC,"to last");
        fewer.remove(MINEC);home.update(categories(fewer,new ArrayList<String>(),new ArrayList<String>()),C200.id,null);
        require(home.highlighted()==MINEB,"last row deleted → previous row");
    }

    /** reveal(): import or capture return switches to 全部 when the group hides the LUT. */
    private static void afterImportAndCapture(){
        LibraryHome home=opened(C200.id);
        home.key(LEFT);home.key(DOWN);require(home.group().equals("胶片")&&home.pane()==LibraryHome.Pane.CATEGORIES,"in 胶片, sidebar focused");
        // A new import (自定义) is not in 胶片: → 全部, list focused on it.
        LutLibrary.Entry fresh=entry(9,"Imported");
        List<LutLibrary.Entry> more=new ArrayList<LutLibrary.Entry>(LIBRARY);more.add(fresh);
        home.update(categories(more,new ArrayList<String>(),new ArrayList<String>()),fresh.id,fresh.id);
        require(home.group().equals("胶片"),"update keeps the group");
        home.reveal(fresh.id);
        require(home.group().equals("全部")&&home.highlighted()==fresh&&home.pane()==LibraryHome.Pane.LIST,"import → 全部 on the new LUT");
        // Capture from 仿机型: the group still has the LUT → stays.
        home.key(LEFT);home.key(DOWN);home.key(DOWN);home.key(RIGHT);home.key(DOWN);
        require(home.group().equals("仿机型")&&home.highlighted()==GRPOS,"GR POS in 仿机型");
        home.current(GRPOS.id);
        home.update(categories(more,new ArrayList<String>(),list(GRPOS.id)),GRPOS.id,GRPOS.id);home.reveal(GRPOS.id);
        require(home.group().equals("仿机型")&&home.highlighted()==GRPOS,"capture return keeps a group that has the LUT");
        // Capture from 常用 adds to recent; reveal keeps 常用 at the newest entry.
        home.key(LEFT);home.key(UP);home.key(UP);require(home.group().equals("常用"),"常用");home.key(RIGHT);
        home.update(categories(more,new ArrayList<String>(),list(GRPOS.id)),GRPOS.id,GRPOS.id);home.reveal(GRPOS.id);
        require(home.group().equals("常用")&&home.highlighted()==GRPOS,"常用 keeps its LUT");
        // The gallery's half-press: the current LUT hidden by the group → 全部.
        home.key(LEFT);home.key(DOWN);home.key(DOWN);home.key(DOWN);require(home.group().equals("自定义"),"自定义");
        home.reveal(GRPOS.id);
        require(home.group().equals("全部")&&home.highlighted()==GRPOS&&home.key(OK)==LibraryHome.CAPTURE,"return to capture → 全部 + capture LUT");
    }

    /** Touch: tap category → switch + sidebar focus, tap again → list; tap LUT → highlight, again → capture. */
    private static void touch(){
        LibraryHome home=opened(C200.id);
        require(home.tapCategory(9)==LibraryHome.NONE&&home.tapCategory(-1)==LibraryHome.NONE,"out-of-range category tap");
        require(home.tapCategory(0)==LibraryHome.NONE&&home.pane()==LibraryHome.Pane.LIST,"tap on the active category with the list focused");
        require(home.tapCategory(2)==LibraryHome.MOVED&&home.group().equals("仿机型")&&home.pane()==LibraryHome.Pane.CATEGORIES,"tap switches category");
        require(home.tapCategory(2)==LibraryHome.MOVED&&home.pane()==LibraryHome.Pane.LIST,"second tap → list");
        require(home.tapLut(5)==LibraryHome.NONE,"out-of-range LUT tap");
        require(home.tapLut(1)==LibraryHome.MOVED&&home.highlighted()==GRPOS,"tap highlights");
        require(home.tapLut(1)==LibraryHome.CAPTURE,"second tap captures");
        home.key(LEFT);
        require(home.tapLut(1)==LibraryHome.MOVED&&home.pane()==LibraryHome.Pane.LIST,"tap on the highlighted LUT from the sidebar focuses the list first");
    }

    /** → on the list: the highlighted LUT's actions in the right column. */
    private static void actions(){
        LutCategories c=categories(LIBRARY,list(GRNEG.id),new ArrayList<String>());
        LibraryHome home=new LibraryHome(c);home.fixed(Arrays.asList(C200.id,PORTRA.id,GOLD.id,GRNEG.id,GRPOS.id));home.open(c,GRNEG.id);
        require(home.highlighted()==GRNEG,"GR NEG current");
        require(home.actions().isEmpty()==false&&home.key(RIGHT)==LibraryHome.MOVED&&home.pane()==LibraryHome.Pane.ACTIONS&&home.action()==0,"LIST → ACTIONS on the first action");
        require(home.actions().equals(Arrays.asList(LibraryHome.FAVORITE)),"built-in: 收藏 only");
        require(home.key(RIGHT)==LibraryHome.NONE&&home.pane()==LibraryHome.Pane.ACTIONS,"→ in the actions stays");
        require(home.key(UP)==LibraryHome.NONE&&home.key(DOWN)==LibraryHome.NONE&&home.dial(1)==LibraryHome.NONE,"single row clamps");
        require(home.highlighted()==GRNEG&&home.group().equals("全部"),"actions keep the LUT and group");
        require(home.key(OK)==LibraryHome.FAVORITE,"● on 收藏");
        require(home.key(UiKeyActions.BACK)==LibraryHome.MOVED&&home.pane()==LibraryHome.Pane.LIST&&home.highlighted()==GRNEG,"MENU (BACK) → list");
        require(home.key(UiKeyActions.BACK)==LibraryHome.NONE,"MENU on the list is the activity's (settings)");
        // Imported LUT: 删除 appears as the second row.
        home.key(DOWN);home.key(DOWN);require(home.highlighted()==MINEA,"Mine A");
        home.key(RIGHT);require(home.actions().equals(Arrays.asList(LibraryHome.FAVORITE,LibraryHome.DELETE)),"imported: 收藏, 删除");
        home.key(DOWN);home.key(DOWN,true);require(home.action()==1&&home.key(OK)==LibraryHome.DELETE,"● on 删除");
        // Favourite from the actions: stays on the LUT and in the actions; 收藏 count follows.
        home.update(categories(LIBRARY,list(GRNEG.id,MINEA.id),new ArrayList<String>()),GRNEG.id,MINEA.id);
        require(home.pane()==LibraryHome.Pane.ACTIONS&&home.highlighted()==MINEA&&home.favorite(MINEA.id)&&home.count("收藏")==2&&home.action()==1,"favourite keeps the actions open");
        // Delete the LUT: actions close, the next LUT takes the row.
        List<LutLibrary.Entry> fewer=new ArrayList<LutLibrary.Entry>(LIBRARY);fewer.remove(MINEA);
        home.update(categories(fewer,list(GRNEG.id),new ArrayList<String>()),GRNEG.id,null);
        require(home.pane()==LibraryHome.Pane.LIST&&home.highlighted()==MINEB,"deleted LUT: back to the list on the next one");
        // Unfavourite the only 收藏 LUT from inside 收藏: group empties → 全部, same LUT, actions stay.
        home.key(LEFT);home.key(DOWN);require(home.group().equals("收藏")&&home.highlighted()==GRNEG,"in 收藏");
        home.key(RIGHT);home.key(RIGHT);require(home.pane()==LibraryHome.Pane.ACTIONS&&home.key(OK)==LibraryHome.FAVORITE,"● 取消收藏");
        home.update(categories(fewer,new ArrayList<String>(),new ArrayList<String>()),GRNEG.id,GRNEG.id);
        require(home.group().equals("全部")&&home.highlighted()==GRNEG&&home.pane()==LibraryHome.Pane.ACTIONS&&!home.groups().contains("收藏"),"emptied 收藏 → 全部 on the same LUT");
        // Unfavourite inside a 收藏 group that keeps others: the LUT leaves the list → actions close.
        home.update(categories(fewer,list(GRNEG.id,GRPOS.id),new ArrayList<String>()),GRNEG.id,GRNEG.id);
        home.key(LEFT);home.key(LEFT);home.key(DOWN);home.key(RIGHT);home.key(RIGHT);
        require(home.group().equals("收藏")&&home.highlighted()==GRNEG&&home.pane()==LibraryHome.Pane.ACTIONS,"收藏 with two");
        home.update(categories(fewer,list(GRPOS.id),new ArrayList<String>()),GRNEG.id,GRNEG.id);
        require(home.group().equals("收藏")&&home.highlighted()==GRPOS&&home.pane()==LibraryHome.Pane.LIST,"unfavourited LUT left 收藏: list on the remaining one");
        // Touch: card tap opens the actions from the list only; action tap runs it.
        require(home.tapAction(0)==LibraryHome.NONE,"action tap needs the actions open");
        require(home.tapPreview()==LibraryHome.MOVED&&home.pane()==LibraryHome.Pane.ACTIONS,"card tap → actions");
        require(home.tapPreview()==LibraryHome.NONE&&home.tapAction(1)==LibraryHome.NONE,"no 删除 row for a built-in");
        require(home.action()==0&&home.tapAction(0)==LibraryHome.FAVORITE,"action tap runs it");
        require(home.tapLut(0)==LibraryHome.MOVED&&home.pane()==LibraryHome.Pane.LIST,"LUT tap from the actions → list");
        home.key(LEFT);require(home.tapPreview()==LibraryHome.NONE,"card tap from the sidebar does nothing");
        // reveal() / open() always land on the list.
        home.key(RIGHT);home.key(RIGHT);home.reveal(GRPOS.id);require(home.pane()==LibraryHome.Pane.LIST,"reveal → list");
        // Empty library: → has nothing to open.
        LutCategories none=categories(new ArrayList<LutLibrary.Entry>(),new ArrayList<String>(),new ArrayList<String>());
        LibraryHome empty=new LibraryHome(none);empty.open(none,null);
        require(empty.key(RIGHT)==LibraryHome.NONE&&empty.actions().isEmpty()&&empty.tapPreview()==LibraryHome.NONE,"empty library: no actions");
    }

    /** MENU: app settings only, in the documented order. */
    private static void settings(){
        require(Arrays.asList(LibraryHome.SETTINGS).equals(list("语言","字体大小","导入 LUT","应用内相册","保存方式","照片规格","拍摄底色","极速调色","极速抓拍","界面动效","导出诊断日志","使用说明","退出应用")),"settings order");
        for(String item:LibraryHome.SETTINGS)for(String perLut:new String[]{"收藏","取景","删除"})require(!item.contains(perLut),"no per-LUT item in MENU: "+item);
    }

    /** ↑ on the first row goes to the last one and back, in every pane; a held
     * key and the dials stop at the ends. */
    private static void wrapsAround(){
        LutCategories c=categories(LIBRARY,new ArrayList<String>(),new ArrayList<String>());
        LibraryHome home=new LibraryHome(c);home.open(c,null);int last=home.shown().size()-1;
        require(last>1&&home.index()==0,"list open on the first LUT");
        require(home.key(UP)==LibraryHome.MOVED&&home.index()==last,"↑ on the first LUT → last");
        require(home.key(DOWN)==LibraryHome.MOVED&&home.index()==0,"↓ on the last LUT → first");
        require(home.key(UP,true)==LibraryHome.NONE&&home.index()==0,"held ↑ stops at the top");
        require(home.dial(-1)==LibraryHome.NONE&&home.index()==0,"dial stops at the top");
        home.key(UP);
        require(home.key(DOWN,true)==LibraryHome.NONE&&home.dial(1)==LibraryHome.NONE&&home.index()==last,"held ↓ and dial stop at the end");
        home.key(DOWN);home.key(LEFT);int groups=home.groups().size();
        require(home.pane()==LibraryHome.Pane.CATEGORIES&&home.key(UP)==LibraryHome.MOVED&&home.groupIndex()==groups-1,"categories wrap too");
        require(home.key(DOWN,true)==LibraryHome.NONE,"held key stops in the sidebar");
        require(home.key(DOWN)==LibraryHome.MOVED&&home.groupIndex()==0,"and back to 全部");
        // One action only (a built-in LUT): nowhere to go.
        home.key(RIGHT);home.fixed(Arrays.asList(home.highlighted().id));home.key(RIGHT);
        require(home.pane()==LibraryHome.Pane.ACTIONS&&home.key(UP)==LibraryHome.NONE&&home.key(DOWN)==LibraryHome.NONE,"a single action does not move");
    }
    /** 字体大小：大: fewer, taller rows that fill the same band; 标准 unchanged. */
    private static void largeText(){
        try{
            for(int width:new int[]{640,720}){
                UiText.use(UiText.STANDARD);LibraryHome.Layout s=new LibraryHome.Layout(width);
                UiText.use(UiText.LARGE);LibraryHome.Layout l=new LibraryHome.Layout(width);
                require(!s.large&&s.rowHeight==60&&s.listRows==6&&s.categoryRows==8&&l.large&&l.listRows==5&&l.categoryRows==6,"rows per page");
                require(l.cardBottom==s.cardBottom&&l.rowTop(l.listRows-1)+l.rowHeight==l.cardBottom&&l.categoryTop(l.categoryRows-1)+l.categoryHeight==l.cardBottom,"both columns end at "+s.cardBottom);
                require(l.previewRight==s.previewRight&&l.previewRight-l.previewX>=190&&l.compactBottom-LibraryHome.Layout.CONTENT_TOP>=130,"the photo keeps its place: "+(l.previewRight-l.previewX)+"x"+(l.compactBottom-48));
                require(l.actionTop(1)+l.actionHeight==l.cardBottom&&l.cardTop+79<l.cardBottom,"actions and card fit");
                require(l.listRowAt(l.listX+5,l.rowTop(4)+70)==4&&l.listRowAt(l.listX+5,l.cardBottom+2)==-1&&l.categoryRowAt(l.leftX+5,l.categoryTop(5)+3)==5&&l.actionRowAt(l.previewX+5,l.actionTop(1)+4)==1,"touch rows");
                require(LibraryHome.listStart(9,10)==5&&LibraryHome.listStart(0,10)==0,"five-row window");
            }
        }finally{UiText.use(null);}
        require(!UiText.large()&&LibraryHome.listStart(9,10)==4,"标准 again");
    }
    private static void emptyLibrary(){
        LutCategories none=categories(new ArrayList<LutLibrary.Entry>(),new ArrayList<String>(),new ArrayList<String>());
        LibraryHome home=new LibraryHome(none);home.open(none,null);
        require(home.highlighted()==null&&home.groups().equals(list("全部")),"empty library");
        require(home.key(OK)==LibraryHome.NONE&&home.key(DOWN)==LibraryHome.NONE&&home.dial(1)==LibraryHome.NONE,"no capture, no movement");
        require(home.key(LEFT)==LibraryHome.MOVED&&home.key(DOWN)==LibraryHome.NONE&&home.key(OK)==LibraryHome.MOVED&&home.key(OK)==LibraryHome.NONE,"panes still work");
        home.reveal(id(1));require(home.highlighted()==null&&home.pane()==LibraryHome.Pane.LIST,"reveal of a missing LUT");
    }

    /** Columns for the 640 (4:3) and 720 (3:2) logical widths; EVF widths in between. */
    private static void layout(){
        LibraryHome.Layout a=new LibraryHome.Layout(640),b=new LibraryHome.Layout(720),evf=new LibraryHome.Layout(680),narrow=new LibraryHome.Layout(600);
        require(a.leftX==16&&a.leftRight==138&&a.listX==146&&a.listRight==394&&a.previewX==402&&a.previewRight==624,"640: 122 | 248 | 222 "+a.leftRight+" "+a.listRight);
        require(b.leftRight==152&&b.listX==160&&b.listRight==460&&b.previewX==468&&b.previewRight==704,"720: 136 | 300 | 236 "+b.leftRight+" "+b.listRight);
        require(evf.leftRight-evf.leftX==129&&evf.listRight-evf.listX==274,"EVF in between");
        require(narrow.leftRight-narrow.leftX==122&&narrow.listRight-narrow.listX==248&&narrow.previewRight-narrow.previewX==182,"narrower keeps the minimums");
        require(new LibraryHome.Layout(800).listRight==460,"wider keeps the maximums");
        for(LibraryHome.Layout l:new LibraryHome.Layout[]{a,b,evf}){
            require(l.rowTop(LibraryHome.LIST_ROWS-1)+LibraryHome.Layout.ROW_HEIGHT==l.cardBottom&&l.cardBottom<=LibraryHome.Layout.BOTTOM-6,"six rows inside the content area");
            require(l.categoryTop(LibraryHome.CATEGORY_ROWS-1)+LibraryHome.Layout.CATEGORY_HEIGHT<=LibraryHome.Layout.BOTTOM-6,"eight categories inside the content area");
            require(l.previewBottom-LibraryHome.Layout.CONTENT_TOP>=280&&l.cardTop>l.previewBottom,"photo above the card");
            require(l.leftRight<l.listX&&l.listRight<l.previewX&&l.previewX<l.previewRight,"columns do not overlap");
            require(LibraryHome.Layout.CONTENT_TOP>LibraryHome.Layout.TOP&&480-LibraryHome.Layout.BOTTOM==38,"40 px top bar, 38 px bottom bar");
            // Hit testing matches the drawn rows.
            require(l.listRowAt(l.listX+10,l.rowTop(0)+1)==0&&l.listRowAt(l.listX+10,l.rowTop(5)+59)==5,"list hit rows");
            require(l.listRowAt(l.listX+10,l.rowTop(1)-2)==-1&&l.listRowAt(l.leftX+5,l.rowTop(1)+5)==-1&&l.listRowAt(l.listX+5,30)==-1,"gaps, other columns and bars miss");
            require(l.categoryRowAt(l.leftX+5,l.categoryTop(3)+20)==3&&l.categoryRowAt(l.listX+5,l.categoryTop(3)+20)==-1&&l.categoryRowAt(l.leftX+5,470)==-1,"category hit rows");
            // LUT actions: compact photo, title, two rows inside the content area.
            require(l.compactBottom-LibraryHome.Layout.CONTENT_TOP>=150&&l.compactBottom<l.actionTitleTop&&l.actionTitleTop+LibraryHome.Layout.ACTION_TITLE<l.actionsTop,"photo, title, actions stacked");
            require(l.actionTop(1)+LibraryHome.Layout.ACTION_HEIGHT==l.cardBottom,"two actions end with the list");
            require(l.actionRowAt(l.previewX+10,l.actionTop(0)+5)==0&&l.actionRowAt(l.previewX+10,l.actionTop(1)+43)==1&&l.actionRowAt(l.previewX+10,l.actionTop(2)+5)==-1&&l.actionRowAt(l.previewX+10,l.actionTop(1)-2)==-1&&l.actionRowAt(l.listX+10,l.actionTop(0)+5)==-1&&l.actionRowAt(l.previewX+10,l.actionTitleTop+5)==-1,"action hit rows");
            require(l.inPreviewColumn(l.previewX+5,l.cardTop+5)&&l.inPreviewColumn(l.previewX+5,60)&&!l.inPreviewColumn(l.listRight-2,100)&&!l.inPreviewColumn(l.previewX+5,460),"card tap area");
        }
    }

    private static LibraryHome opened(String current){
        LutCategories c=categories(LIBRARY,new ArrayList<String>(),new ArrayList<String>());
        LibraryHome home=new LibraryHome(c);home.open(c,current);return home;
    }
}

package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Viewfinder key routing and list state for the manual controls. Pure: the
 * Activity decides when controls may run (capture gate, preview state) and
 * forwards rotary inputs and UiKeys actions here.
 *
 * Live view: dials follow {@link ControlLayout}; → ISO list, ← white
 * balance list, ↓ focus/shooting settings, centre resets EV (or switches the
 * shared function on one-dial bodies). Lists: ↑↓/dials move, ←→ change a
 * setting row, centre applies, MENU closes. The ISO and white balance lists
 * preview the highlighted value on the camera while moving: centre keeps it,
 * MENU returns to the value the list opened with.
 *
 * UI first: a key in the ISO list, the white balance list or the shift grid
 * only moves the highlight and redraws. The camera write (several full
 * parameter reads, a write and for white balance the preview rebase; the
 * owner saw about a second per key on the A6300 while it ran before the
 * redraw) is left pending: the moved highlight's write runs once input
 * pauses ({@link Host#selectionMoved}), the write of a list closed by centre
 * or MENU right after the closed list is drawn ({@link Host#writeSoon}).
 * Any other input, a shutter press and the PASM dial write a pending value
 * first, so the camera always ends on what the HUD showed. On a body with a white
 * balance shift, → in the white balance list opens the A-B / G-M grid for the
 * highlighted preset (←→ B↔A, ↑↓ G↔M as on Sony's own screen, centre keeps,
 * MENU returns to the list with the pair it opened with) and ← sets that
 * preset's shift to 0,0. Every function is reachable with keys all supported
 * bodies have (wheel, four-way, centre, MENU). */
final class ViewfinderControls {
    interface Host {
        void changed();
        void hint(String text);
        void failed(String where,Exception error);
        /** A verified WB write: the preview baseline must follow it. */
        void whiteBalanceChanged();
        /** The ISO/WB/shift highlight moved and its write is pending: call
         * {@link #flush()} once input pauses (each move restarts the wait). */
        void selectionMoved();
        /** A closed list left its write pending: call {@link #flush()} as
         * soon as the closed list has been drawn. */
        void writeSoon();
        /** Nothing is pending any more: drop a scheduled {@link #flush()}. */
        void writeSettled();
        /** The composition grid changed: drawing and memory only. */
        void gridChanged(CompositionGrid grid);
        /** The histogram setting changed: drawing, listener and memory only. */
        void histogramChanged(boolean enabled);
    }
    /** CHOICE is the option list of one settings row (area, face, mode). */
    enum Panel { NONE, ISO, WB, WB_SHIFT, SETTINGS, CHOICE, POINT }
    private enum Row { POINT, AREA, FACE, MODE, GRID, HISTOGRAM }

    private final ManualExposure exposure;
    private final FocusControls focus;
    private final ControlLayout layout;
    private boolean physicalDial;
    private final Host host;
    private Panel panel=Panel.NONE;
    private int selected;
    /** Value in effect when the ISO/WB list opened; MENU returns to it. */
    private int isoBefore;private String wbBefore;
    private boolean alternate;
    private final List<Row> rows=new ArrayList<Row>();
    private Row choiceRow;private int settingsSelected;
    private final List<String> choices=new ArrayList<String>();
    private CompositionGrid grid=CompositionGrid.OFF;
    private boolean histogram=HistogramGate.DEFAULT_ENABLED;
    private WhiteBalanceShift shift;
    /** Wanted shifts when the WB list / the shift grid opened; MENU returns to them. */
    private Map<String,WhiteBalanceShift.Value> listShift,editorShift;
    /** Highlighted point of the shift grid, written when input pauses. */
    private WhiteBalanceShift.Value shiftTarget=WhiteBalanceShift.Value.ZERO;
    /** Camera write the HUD is ahead of. PREVIEW: the open list's highlight.
     * COMMIT: the value a list closed with centre (index or shift captured).
     * CANCEL: the value MENU returns to (isoBefore / wbBefore + listShift,
     * or editorShift for the grid). */
    private enum Pending { NONE, PREVIEW, COMMIT, CANCEL }
    private Pending pending=Pending.NONE;
    private Panel pendingPanel=Panel.NONE;
    private int pendingIndex;
    private WhiteBalanceShift.Value pendingShift=WhiteBalanceShift.Value.ZERO;

    ViewfinderControls(ManualExposure exposure,FocusControls focus,ControlLayout layout,boolean physicalDial,Host host){
        this.exposure=exposure;this.focus=focus;this.layout=layout;this.physicalDial=physicalDial;this.host=host;
    }

    /** A PASM dial event arrived on a body whose probe did not report one. */
    void physicalDial(boolean value){physicalDial=value;}
    /** The session's white balance shift; null or unavailable hides it. */
    void whiteBalanceShift(WhiteBalanceShift value){shift=value;}
    private boolean shiftAvailable(){return shift!=null&&shift.available();}
    /** Every WB preset or mode change ends here: the shift follows the
     * preset (Sony may also reset it with the mode), then the preview
     * baseline follows the camera. A refused shift only reports. */
    private void whiteBalanceMoved(){
        if(shiftAvailable())try{shift.follow();}catch(Exception e){host.failed("wb_shift_follow",e);}
        host.whiteBalanceChanged();
    }
    /** Remembered grid; set once after construction. */
    void grid(CompositionGrid value){grid=value==null?CompositionGrid.OFF:value;}
    CompositionGrid grid(){return grid;}
    private void setGrid(CompositionGrid value){if(value!=grid){grid=value;host.gridChanged(value);}}
    /** Remembered histogram setting; set once after construction. */
    void histogram(boolean value){histogram=value;}
    boolean histogram(){return histogram;}
    private void setHistogram(boolean value){if(value!=histogram){histogram=value;host.histogramChanged(value);}}
    Panel panel(){return panel;}
    boolean panelOpen(){return panel!=Panel.NONE;}
    /** Closes without writing: a pending value is dropped, the camera keeps
     * what was last written (exit, playback, controls no longer usable). */
    void closePanel(){
        boolean dropped=dropPending();
        if(panel==Panel.POINT&&focus!=null)focus.cancelPoint();
        if(panel!=Panel.NONE||dropped){panel=Panel.NONE;host.changed();}
    }

    // ---- pending camera writes ----------------------------------------------------
    boolean writePending(){return pending!=Pending.NONE;}
    /** For the journal: "PREVIEW ISO", "COMMIT WB_SHIFT", "NONE". */
    String pendingState(){return pending==Pending.NONE?"NONE":pending+" "+pendingPanel;}
    private void pend(Pending what,Panel list){pending=what;pendingPanel=list;}
    private boolean dropPending(){
        if(pending==Pending.NONE)return false;
        pending=Pending.NONE;pendingPanel=Panel.NONE;host.writeSettled();return true;
    }
    /** Drops a pending write without touching the camera; an open list's
     * highlight returns to the value in effect. */
    void cancelPending(){
        if(!dropPending())return;
        if(panel==Panel.ISO||panel==Panel.WB)selected=effectiveIndex(panel);
        else if(panel==Panel.WB_SHIFT&&shiftAvailable())shiftTarget=shift.value();
        host.changed();
    }
    private int effectiveIndex(Panel list){
        return Math.max(0,list==Panel.ISO?exposure.isoValues().indexOf(Integer.valueOf(exposure.iso()))
            :exposure.whiteBalanceValues().indexOf(exposure.whiteBalance()));
    }
    /** Writes the pending value now. A refused preview puts the highlight
     * back on the value in effect; a refused commit or cancel only reports
     * (the HUD then shows the camera's value). Safe to call when nothing is
     * pending. Camera thread only, while controls may write. */
    void flush(){
        Pending was=pending;Panel list=pendingPanel;
        if(!dropPending())return;
        try{
            if(was==Pending.PREVIEW){
                if(list!=panel)return; // a transition already wrote or dropped it
                if(list==Panel.WB_SHIFT)applyShift();
                else apply(list,selected);
            }else if(was==Pending.COMMIT){
                if(list==Panel.WB_SHIFT)writeShift(pendingShift);
                else apply(list,pendingIndex);
            }else if(list==Panel.ISO){
                if(exposure.isoValues().contains(Integer.valueOf(isoBefore)))exposure.setIso(isoBefore);
            }else if(list==Panel.WB){
                if(shiftAvailable())shift.restore(listShift);
                if(wbBefore!=null&&exposure.whiteBalanceValues().contains(wbBefore)&&!wbBefore.equals(exposure.whiteBalance()))setWhiteBalance(wbBefore);
                else if(shiftAvailable())whiteBalanceMoved();
            }else if(list==Panel.WB_SHIFT){
                shift.restore(editorShift);whiteBalanceMoved();
                shiftTarget=shift.value();
            }
        }catch(Exception e){
            // A failed WB/shift write may still have moved Sony's white balance.
            if(list!=Panel.ISO)whiteBalanceMoved();
            if(was==Pending.PREVIEW&&(panel==Panel.ISO||panel==Panel.WB))selected=effectiveIndex(panel);
            host.failed((was==Pending.PREVIEW?"preview_":was==Pending.COMMIT?"commit_":"cancel_")+list,e);
        }finally{host.changed();}
    }
    /** Before any input other than a move within the open list. */
    private void settle(){if(pending==Pending.COMMIT||pending==Pending.CANCEL)flush();}

    // ---- inputs -------------------------------------------------------------------
    /** One rotary detent (or a coalesced burst). */
    void rotate(ControlLayout.Input input,int steps){
        if(steps==0)return;
        settle();
        try{
            switch(panel){
                case NONE:{
                    ControlLayout.Action action=layout.action(exposure.mode(),input,alternate);
                    boolean changed=exposure.step(action,steps);
                    if(!changed&&action==ControlLayout.Action.EV&&!exposure.evAvailable())host.hint("M 档固定 ISO 时不使用 EV");
                    host.changed();return;
                }
                case POINT:{
                    boolean horizontal=layout.role(input)==0;
                    if(focus.movePoint(horizontal?steps:0,horizontal?0:steps))host.changed();
                    return;
                }
                case WB_SHIFT:{
                    boolean horizontal=layout.role(input)==0;
                    moveShift(horizontal?steps:0,horizontal?0:steps);
                    return;
                }
                default:move(steps);
            }
        }catch(Exception e){host.failed("rotate_"+input,e);host.changed();}
    }
    /** @return true when consumed */
    boolean press(int action){
        settle();
        try{
            switch(panel){
                case NONE:return live(action);
                case POINT:return point(action);
                case WB_SHIFT:return shiftEditor(action);
                case SETTINGS:return settings(action);
                case CHOICE:return choice(action);
                default:return list(action);
            }
        }catch(Exception e){
            // A failed mode/WB write may still have moved Sony's white
            // balance; the preview baseline must match the camera.
            whiteBalanceMoved();host.failed("key_"+panel,e);host.changed();return true;
        }
    }
    private boolean live(int action)throws Exception{
        if(action==UiKeyActions.RIGHT){open(Panel.ISO);return true;}
        if(action==UiKeyActions.LEFT){open(Panel.WB);return true;}
        if(action==UiKeyActions.DOWN){open(Panel.SETTINGS);return true;}
        if(action==UiKeyActions.OK){
            if(layout.shared(exposure.mode())){alternate=!alternate;host.hint(layout.hint(exposure.mode(),alternate));}
            else exposure.resetEv();
            host.changed();return true;
        }
        return false;
    }
    private void open(Panel next){
        if(next==Panel.SETTINGS)buildRows();
        panel=next;isoBefore=exposure.iso();wbBefore=exposure.whiteBalance();
        if(next==Panel.ISO)selected=Math.max(0,exposure.isoValues().indexOf(Integer.valueOf(exposure.iso())));
        else if(next==Panel.WB){
            selected=Math.max(0,exposure.whiteBalanceValues().indexOf(exposure.whiteBalance()));
            listShift=shiftAvailable()?shift.snapshot():null;
        }
        else selected=0;
        host.changed();
    }
    private void buildRows(){
        rows.clear();
        if(focus!=null&&focus.pointAvailable())rows.add(Row.POINT);
        if(focus!=null&&focus.areas().size()>1)rows.add(Row.AREA);
        if(focus!=null&&focus.faceAvailable())rows.add(Row.FACE);
        if(!physicalDial)rows.add(Row.MODE);
        rows.add(Row.GRID);
        rows.add(Row.HISTOGRAM);
    }
    private int size(){
        switch(panel){
            case ISO:return exposure.isoValues().size();
            case WB:return exposure.whiteBalanceValues().size();
            case SETTINGS:return rows.size();
            case CHOICE:return choices.size();
            default:return 0;
        }
    }
    private void move(int steps){
        int count=size();if(count==0)return;
        int next=Math.max(0,Math.min(count-1,selected+steps));
        if(next!=selected){
            selected=next;
            if(panel==Panel.ISO||panel==Panel.WB)pend(Pending.PREVIEW,panel);
            host.changed();
            if(panel==Panel.ISO||panel==Panel.WB)host.selectionMoved();
        }
    }
    private void apply(Panel list,int index)throws Exception{
        if(list==Panel.ISO)exposure.setIso(exposure.isoValues().get(index).intValue());
        else setWhiteBalance(exposure.whiteBalanceValues().get(index));
    }
    private void setWhiteBalance(String value)throws Exception{
        if(value.equals(exposure.whiteBalance()))return;
        exposure.setWhiteBalance(value);whiteBalanceMoved();
    }
    private boolean list(int action)throws Exception{
        if(panel==Panel.WB&&shiftAvailable()&&(action==UiKeyActions.LEFT||action==UiKeyActions.RIGHT)){
            // The highlighted preset first: the preview write may be pending.
            dropPending();apply(Panel.WB,selected);
            if(action==UiKeyActions.RIGHT){
                editorShift=shift.snapshot();shiftTarget=shift.value();panel=Panel.WB_SHIFT;
            }else if(!shift.value().zero()){
                try{shift.set(WhiteBalanceShift.Value.ZERO);}finally{host.whiteBalanceChanged();}
                host.hint(ManualExposure.whiteBalanceLabel(shift.preset())+" 偏移已归零");
            }
            host.changed();return true;
        }
        if(action==UiKeyActions.UP||action==UiKeyActions.LEFT){move(-1);return true;}
        if(action==UiKeyActions.DOWN||action==UiKeyActions.RIGHT){move(1);return true;}
        if(action==UiKeyActions.BACK){
            // Cancel: the list closes now; undoing what the live preview
            // wrote follows the frame. A pending preview is never written.
            Panel was=panel;panel=Panel.NONE;dropPending();
            boolean undo=was==Panel.ISO?isoBefore!=exposure.iso():shiftAvailable()||wbBefore!=null&&!wbBefore.equals(exposure.whiteBalance());
            if(undo)pend(Pending.CANCEL,was);
            host.changed();if(undo)host.writeSoon();
            return true;
        }
        if(action==UiKeyActions.OK){
            // The highlight may be ahead of a preview write still pending:
            // the list closes now and the highlighted value follows the frame.
            Panel was=panel;panel=Panel.NONE;dropPending();
            boolean write=was==Panel.ISO?exposure.isoValues().get(selected).intValue()!=exposure.iso()
                :!exposure.whiteBalanceValues().get(selected).equals(exposure.whiteBalance());
            if(write){pend(Pending.COMMIT,was);pendingIndex=selected;}
            host.changed();if(write)host.writeSoon();
            return true;
        }
        return true;
    }
    // ---- white balance shift grid -------------------------------------------------
    private void moveShift(int ab,int gm){
        WhiteBalanceShift.Value t=shiftTarget;
        int a=Math.max(shift.abMin(),Math.min(shift.abMax(),t.ab+ab)),g=Math.max(shift.gmMin(),Math.min(shift.gmMax(),t.gm+gm));
        if(a==t.ab&&g==t.gm)return;
        shiftTarget=new WhiteBalanceShift.Value(a,g);pend(Pending.PREVIEW,Panel.WB_SHIFT);
        host.changed();host.selectionMoved();
    }
    /** Writes the highlighted point; a refused one puts it back on the
     * camera's pair. A failed write may still have moved the shift. */
    private void applyShift(){
        if(shiftTarget.equals(shift.value()))return;
        try{shift.set(shiftTarget);}
        catch(Exception e){shiftTarget=shift.value();host.failed("preview_WB_SHIFT",e);}
        finally{host.whiteBalanceChanged();}
    }
    /** A grid closed with centre: the point it showed; a refusal throws. */
    private void writeShift(WhiteBalanceShift.Value target)throws Exception{
        if(target.equals(shift.value()))return;
        try{shift.set(target);}finally{host.whiteBalanceChanged();}
    }
    private boolean shiftEditor(int action)throws Exception{
        // Sony's own screen: right +1 light balance (A), up -1 colour
        // compensation (G).
        if(action==UiKeyActions.LEFT){moveShift(-1,0);return true;}
        if(action==UiKeyActions.RIGHT){moveShift(1,0);return true;}
        if(action==UiKeyActions.UP){moveShift(0,-1);return true;}
        if(action==UiKeyActions.DOWN){moveShift(0,1);return true;}
        if(action==UiKeyActions.OK){
            // The highlight may be ahead of a preview write still pending:
            // the grid closes now, the point follows the frame.
            panel=Panel.NONE;dropPending();
            boolean write=!shiftTarget.equals(shift.value());
            if(write){pend(Pending.COMMIT,Panel.WB_SHIFT);pendingShift=shiftTarget;}
            host.changed();if(write)host.writeSoon();
            return true;
        }
        if(action==UiKeyActions.BACK){
            // Back to the list now; the pair the grid opened with follows
            // the frame (it always rewrites: the preset's pair may have moved).
            panel=Panel.WB;dropPending();
            selected=effectiveIndex(Panel.WB);
            pend(Pending.CANCEL,Panel.WB_SHIFT);
            host.changed();host.writeSoon();
            return true;
        }
        return true;
    }
    private boolean settings(int action)throws Exception{
        if(action==UiKeyActions.UP){move(-1);return true;}
        if(action==UiKeyActions.DOWN){move(1);return true;}
        if(action==UiKeyActions.BACK){closePanel();return true;}
        Row row=rows.get(selected);
        // Sony-style: centre opens the row (its option list, or the point
        // editor); left/right is the quick change without opening it.
        if(action==UiKeyActions.OK){
            if(row==Row.POINT){focus.beginPoint();panel=Panel.POINT;}
            else openChoice(row);
            host.changed();return true;
        }
        int direction=action==UiKeyActions.LEFT?-1:action==UiKeyActions.RIGHT?1:0;
        if(direction==0)return true;
        if(row==Row.AREA){
            List<String> areas=focus.areas();int i=areas.indexOf(focus.area());
            focus.setArea(areas.get(((i<0?0:i)+direction+areas.size())%areas.size()));
        }else if(row==Row.FACE)focus.setFace(!focus.face());
        else if(row==Row.GRID)setGrid(grid.step(direction));
        else if(row==Row.HISTOGRAM)setHistogram(!histogram);
        else if(row==Row.MODE){
            ManualExposure.Mode[] modes=ManualExposure.Mode.values();int i=exposure.mode().ordinal();
            for(int n=0;n<modes.length;n++){
                i=(i+direction+modes.length)%modes.length;
                if(exposure.supports(modes[i])){exposure.selectMode(modes[i]);break;}
            }
            alternate=false;whiteBalanceMoved();
        }
        host.changed();return true;
    }
    private void openChoice(Row row){
        choices.clear();String current;
        if(row==Row.AREA){choices.addAll(focus.areas());current=focus.area();}
        else if(row==Row.FACE){choices.add("off");choices.add("auto");current=focus.face()?"auto":"off";}
        else if(row==Row.GRID){for(CompositionGrid g:CompositionGrid.values())choices.add(g.key);current=grid.key;}
        else if(row==Row.HISTOGRAM){choices.add("off");choices.add("on");current=HistogramGate.encode(histogram);}
        else{
            for(ManualExposure.Mode m:ManualExposure.Mode.values())if(exposure.supports(m))choices.add(m.name());
            current=exposure.mode().name();
        }
        choiceRow=row;settingsSelected=selected;
        selected=Math.max(0,choices.indexOf(current));
        panel=Panel.CHOICE;
    }
    private void backToSettings(){buildRows();panel=Panel.SETTINGS;selected=Math.min(settingsSelected,Math.max(0,rows.size()-1));}
    private boolean choice(int action)throws Exception{
        if(action==UiKeyActions.UP||action==UiKeyActions.LEFT){move(-1);return true;}
        if(action==UiKeyActions.DOWN||action==UiKeyActions.RIGHT){move(1);return true;}
        if(action==UiKeyActions.BACK){backToSettings();host.changed();return true;}
        if(action!=UiKeyActions.OK)return true;
        String value=choices.get(selected);Row row=choiceRow;
        // Leave the list first: a refused value reports and shows settings.
        backToSettings();
        if(row==Row.AREA){
            focus.setArea(value);
            // Choosing a flexible spot goes straight to placing it.
            if(focus.flexible()&&focus.pointAvailable()){focus.beginPoint();panel=Panel.POINT;}
        }else if(row==Row.FACE)focus.setFace("auto".equals(value));
        else if(row==Row.GRID)setGrid(CompositionGrid.decode(value));
        else if(row==Row.HISTOGRAM)setHistogram("on".equals(value));
        else{
            exposure.selectMode(ManualExposure.Mode.valueOf(value));
            alternate=false;whiteBalanceMoved();
        }
        host.changed();return true;
    }
    private boolean point(int action)throws Exception{
        int dx=0,dy=0;
        if(action==UiKeyActions.UP)dy=-1;else if(action==UiKeyActions.DOWN)dy=1;
        else if(action==UiKeyActions.LEFT)dx=-1;else if(action==UiKeyActions.RIGHT)dx=1;
        if(dx!=0||dy!=0){if(focus.movePoint(dx,dy))host.changed();return true;}
        if(action==UiKeyActions.OK){focus.confirmPoint();panel=Panel.NONE;host.changed();return true;}
        if(action==UiKeyActions.BACK){focus.cancelPoint();buildRows();panel=Panel.SETTINGS;selected=Math.min(selected,Math.max(0,rows.size()-1));host.changed();return true;}
        return true;
    }

    /** Physical PASM dial moved.
     * @param position Sony ISV_KEY_MODE_* code, or -1 when unreadable (then
     * the camera's own scene-mode readback is followed) */
    void dialChanged(int position){
        // The user's list choice came first; the dial follows it.
        flush();
        try{
            boolean changed=position<0?exposure.sync()
                :exposure.follow(ControlLayout.dialMode(position),ControlLayout.dialName(position));
            alternate=false;whiteBalanceMoved();
            String fallback=exposure.fallbackFrom();
            if(fallback!=null)host.hint("转盘档位 "+fallback+" 不可用 · 按 P 档拍摄");
            else if(changed)host.hint(modeName()+" · "+layout.hint(exposure.mode(),false));
        }catch(Exception e){whiteBalanceMoved();host.failed("dial_sync",e);}
        host.changed();
    }
    /** Full press or half press: lists never cover a shot. The highlighted
     * ISO/WB/shift value stays in effect: a pending write runs before the
     * list closes when the camera may be written, else it is dropped.
     * @param writable controls may write the camera right now */
    void shutter(boolean writable){
        if(writable)flush();else dropPending();
        if(panel==Panel.POINT){
            // A shot never waits behind the editor: a refused point is dropped.
            try{focus.confirmPoint();}catch(Exception e){focus.cancelPoint();host.failed("af_point",e);}
            panel=Panel.NONE;host.changed();
        }
        else closePanel();
    }

    // ---- HUD model --------------------------------------------------------------
    String modeLabel(){return exposure.modeLabel();}
    private static String rowName(Row r){
        return r==Row.POINT?"移动对焦点":r==Row.AREA?"对焦区域":r==Row.FACE?"人脸优先":r==Row.GRID?"网格线":r==Row.HISTOGRAM?"直方图":"曝光模式";
    }
    String modeName(){return modeName(exposure.mode());}
    static String modeName(ManualExposure.Mode mode){
        switch(mode){
            case A:return "A 光圈优先";
            case S:return "S 快门优先";
            case M:return "M 手动曝光";
            default:return "P 程序自动";
        }
    }
    String hint(){
        return layout.hint(exposure.mode(),alternate)+" · → ISO · ← 白平衡 · ↓ 设置";
    }
    /** The ISO the HUD shows: a pending value first (UI ahead of camera). */
    private int shownIso(){
        if(pendingPanel==Panel.ISO){
            if(pending==Pending.PREVIEW&&panel==Panel.ISO)return exposure.isoValues().get(selected).intValue();
            if(pending==Pending.COMMIT)return exposure.isoValues().get(pendingIndex).intValue();
            if(pending==Pending.CANCEL&&exposure.isoValues().contains(Integer.valueOf(isoBefore)))return isoBefore;
        }
        return exposure.iso();
    }
    private String shownWhiteBalance(){
        if(pendingPanel==Panel.WB){
            if(pending==Pending.PREVIEW&&panel==Panel.WB)return exposure.whiteBalanceValues().get(selected);
            if(pending==Pending.COMMIT)return exposure.whiteBalanceValues().get(pendingIndex);
            if(pending==Pending.CANCEL&&wbBefore!=null&&exposure.whiteBalanceValues().contains(wbBefore))return wbBefore;
        }
        return exposure.whiteBalance();
    }
    String isoText(int measured){
        int iso=shownIso();
        if(iso>0)return "ISO "+iso;
        return measured>0?"AUTO "+measured:"ISO AUTO";
    }
    String compensationText(){return exposure.compensationLabel();}
    String whiteBalanceText(){return ManualExposure.whiteBalanceLabel(shownWhiteBalance());}
    /** Live readout of an active shift ("A2 G1"); empty at 0,0 or without one.
     * Follows the grid's point and a pending preset at once. */
    String whiteBalanceShiftText(){
        if(!shiftAvailable())return "";
        if(panel==Panel.WB_SHIFT&&pending!=Pending.CANCEL)return shiftTarget.label();
        if(pending==Pending.COMMIT&&pendingPanel==Panel.WB_SHIFT)return pendingShift.label();
        if(pendingPanel==Panel.WB&&pending!=Pending.CANCEL)return shift.valueFor(shownWhiteBalance()).label();
        return shift.value().label();
    }
    /** The shift grid while it is open: {ab, gm, abMin, abMax, gmMin, gmMax}. */
    int[] shiftGrid(){
        if(panel!=Panel.WB_SHIFT||!shiftAvailable())return null;
        return new int[]{shiftTarget.ab,shiftTarget.gm,shift.abMin(),shift.abMax(),shift.gmMin(),shift.gmMax()};
    }

    String title(){
        switch(panel){
            case ISO:return "ISO";
            case WB:return "白平衡";
            case WB_SHIFT:return "白平衡偏移 · "+ManualExposure.whiteBalanceLabel(shift.preset());
            case SETTINGS:return "对焦与取景设置";
            case CHOICE:return rowName(choiceRow);
            default:return null;
        }
    }
    String[] rowLabels(){
        switch(panel){
            case ISO:{
                List<Integer> v=exposure.isoValues();String[] out=new String[v.size()];
                for(int i=0;i<out.length;i++)out[i]=v.get(i).intValue()==0?"AUTO":Integer.toString(v.get(i).intValue());
                return out;
            }
            case WB:{
                List<String> v=exposure.whiteBalanceValues();String[] out=new String[v.size()];
                for(int i=0;i<out.length;i++){
                    out[i]=ManualExposure.whiteBalanceLabel(v.get(i));
                    String shifted=shiftAvailable()?shift.valueFor(v.get(i)).label():"";
                    if(shifted.length()>0)out[i]+="  "+shifted;
                }
                return out;
            }
            case SETTINGS:{
                String[] out=new String[rows.size()];
                for(int i=0;i<out.length;i++)out[i]=rowName(rows.get(i));
                return out;
            }
            case CHOICE:{
                String[] out=new String[choices.size()];
                for(int i=0;i<out.length;i++){
                    String v=choices.get(i);
                    out[i]=choiceRow==Row.AREA?FocusControls.areaLabel(v):choiceRow==Row.FACE?("auto".equals(v)?"开":"关")
                        :choiceRow==Row.HISTOGRAM?("on".equals(v)?"开":"关")
                        :choiceRow==Row.GRID?CompositionGrid.decode(v).label:modeName(ManualExposure.Mode.valueOf(v));
                }
                return out;
            }
            default:return null;
        }
    }
    String[] rowValues(){
        if(panel!=Panel.SETTINGS)return null;
        String[] out=new String[rows.size()];
        for(int i=0;i<out.length;i++){
            Row r=rows.get(i);
            if(r==Row.POINT)out[i]="";
            else if(r==Row.AREA)out[i]=FocusControls.areaLabel(focus.area());
            else if(r==Row.FACE)out[i]=focus.face()?"开":"关";
            else if(r==Row.GRID)out[i]=grid.label;
            else if(r==Row.HISTOGRAM)out[i]=histogram?"开":"关";
            else out[i]=modeName();
        }
        return out;
    }
    int selected(){return selected;}
    String panelHint(){
        switch(panel){
            case ISO:return "↑↓ 实时预览 · 中键确定 · MENU 取消";
            case WB:return shiftAvailable()?"↑↓ 预览 · → 偏移 · ← 归零 · MENU 取消":"↑↓ 实时预览 · 中键确定 · MENU 取消";
            case WB_SHIFT:return "←→ B-A · ↑↓ G-M · 中键确定 · MENU 取消";
            case SETTINGS:{
                if(rows.isEmpty())return "";
                Row row=rows.get(selected);
                if(row==Row.POINT)return "中键移动对焦点 · MENU 返回";
                return "中键选择 · ←→ 快速切换 · MENU 返回";
            }
            case CHOICE:{
                boolean flex=choiceRow==Row.AREA&&FocusControls.FLEX.equals(choices.get(selected))&&focus.pointAvailable();
                return flex?"↑↓ 选择 · 中键确定并移动对焦点 · MENU 返回":"↑↓ 选择 · 中键确定 · MENU 返回";
            }
            case POINT:return "方向键／拨轮移动 · 中键确定 · MENU 取消";
            default:return "";
        }
    }
    boolean afVisible(){return focus!=null&&focus.pointAvailable()&&(panel==Panel.POINT||focus.flexible());}
    boolean afEditing(){return panel==Panel.POINT;}
    int afX(){return focus==null?0:focus.x();}
    int afY(){return focus==null?0:focus.y();}
}

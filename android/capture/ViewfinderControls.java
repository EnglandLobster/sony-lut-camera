package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Viewfinder key routing and list state for the manual controls. Pure: the
 * Activity decides when controls may run (capture gate, preview state) and
 * forwards rotary inputs and UiKeys actions here.
 *
 * Live view: dials follow {@link ControlLayout}; → ISO list, ← white
 * balance list, ↓ shooting settings, centre moves the AF point, resets EV or switches the
 * shared function on one-dial bodies. Lists: ↑↓/dials move, ←→ change a
 * setting row, centre applies, MENU closes. The ISO and white balance lists
 * preview the highlighted value on the camera while moving: centre keeps it,
 * MENU returns to the value the list opened with.
 *
 * UI first: a key in the ISO list, the white balance list or the shift grid
 * only moves the highlight and redraws. The camera write (several full
 * parameter reads and a write; the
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
 * bodies have (wheel, four-way, centre, MENU).
 *
 * The ↓ settings also carry the camera's metering mode and ISO AUTO lower
 * limit, upper limit and minimum shutter ({@link ExposureOptions}), each row
 * only when the body advertises it. Their ←→ quick change and their option
 * list follow the same UI-first rule: the row shows the new value at once,
 * the write runs once input pauses (←→) or right after the closed list is
 * drawn (centre). */
final class ViewfinderControls {
    interface Host {
        void changed();
        void kelvinMoved();
        void hint(String text);
        void failed(String where,Exception error);
        /** The HUD shows a pending selection or EV adjustment: call
         * {@link #flush()} once input pauses (each move restarts the wait). */
        void selectionMoved();
        /** A closed list left its write pending: call {@link #flush()} as
         * soon as the closed list has been drawn. */
        void writeSoon();
        /** Nothing is pending any more: drop a scheduled {@link #flush()}. */
        void writeSettled();
        /** Checkpoint the physical dial's native restore target and readback. */
        void evDialSettled();
        /** The composition grid changed: drawing and memory only. */
        void gridChanged(CompositionGrid grid);
        /** The histogram setting changed: drawing, listener and memory only. */
        void histogramChanged(boolean enabled);
        /** The body can magnify live view now that the focus mode is MF. */
        boolean magnifierAvailable();
        /** Magnify; called after the settings list has closed. */
        void magnify();
    }
    /** CHOICE is the option list of one settings row (focus mode, area, face, mode). */
    enum Panel { NONE, ISO, WB, WB_KELVIN, WB_KELVIN_SHIFT, WB_SHIFT, SETTINGS, CHOICE, POINT }
    private enum Row { FOCUS_MODE, MAGNIFY, POINT, AREA, FACE, MODE, EV, METERING, ISO_MIN, ISO_MAX, MIN_SHUTTER, GRID, HISTOGRAM }

    private static final String EV_DIAL_CONTROL="由机身转盘控制";
    private static final String USE_EV_DIAL="请使用机身曝光补偿转盘";
    private final ManualExposure exposure;
    private final FocusControls focus;
    private final ControlLayout layout;
    private boolean physicalDial;
    private final Host host;
    private Panel panel=Panel.NONE;
    private int selected;
    /** Value in effect when the ISO/WB list opened; MENU returns to it. */
    private int isoBefore;private String wbBefore;
    private boolean alternate,pointFromLive;
    private final List<Row> rows=new ArrayList<Row>();
    private Row choiceRow;private int settingsSelected;
    private final List<String> choices=new ArrayList<String>();
    private CompositionGrid grid=CompositionGrid.OFF;
    private boolean histogram=HistogramGate.DEFAULT_ENABLED;
    private WhiteBalanceShift shift;
    private WhiteBalanceKelvin kelvin;
    private int kelvinTarget,kelvinBefore,kelvinActualBefore;
    private String editorWbBefore;
    private boolean kelvinShiftEdited,kelvinApplied;
    private String kelvinText="";
    private int labeledKelvin;
    private ExposureOptions options;
    /** Wanted shifts when the WB list / the shift grid opened; MENU returns to them. */
    private Map<String,WhiteBalanceShift.Value> listShift,editorShift;
    /** Highlighted point of the shift grid, written when input pauses. */
    private WhiteBalanceShift.Value shiftTarget=WhiteBalanceShift.Value.ZERO;
    /** Camera write the HUD is ahead of. PREVIEW: the open list's highlight.
     * COMMIT: the value a list closed with centre (index or shift captured).
     * CANCEL: the value MENU returns to (isoBefore / wbBefore + listShift,
     * or editorShift for the grid). OPTION: an exposure-option row's new
     * value (pendingRow, pendingOption). */
    private enum Pending { NONE, PREVIEW, COMMIT, CANCEL, OPTION }
    private Pending pending=Pending.NONE;
    private Panel pendingPanel=Panel.NONE;
    private int pendingIndex;
    private WhiteBalanceShift.Value pendingShift=WhiteBalanceShift.Value.ZERO;
    private Row pendingRow;private String pendingOption;

    ViewfinderControls(ManualExposure exposure,FocusControls focus,ControlLayout layout,boolean physicalDial,Host host){
        this.exposure=exposure;this.focus=focus;this.layout=layout;this.physicalDial=physicalDial;this.host=host;
    }

    /** Remove any open software mode selector as soon as the dial is proven. */
    void physicalDialDetected(){
        physicalDial=true;
        if(panel==Panel.SETTINGS||panel==Panel.CHOICE&&choiceRow==Row.MODE){
            Row row=panel==Panel.CHOICE?Row.MODE:rows.get(selected);
            buildRows();
            int index=rows.indexOf(row);
            selected=index>=0?index:Math.min(selected,rows.size()-1);
            panel=Panel.SETTINGS;
            host.changed();
        }else if(panel==Panel.CHOICE){
            buildRows();
            settingsSelected=rows.indexOf(choiceRow);
        }
    }
    /** The session's white balance shift; null or unavailable hides it. */
    void whiteBalanceShift(WhiteBalanceShift value){shift=value;}
    void whiteBalanceKelvin(WhiteBalanceKelvin value){kelvin=value;}
    private boolean kelvinAvailable(){return kelvin!=null&&kelvin.available();}
    private boolean kelvinPanel(){return panel==Panel.WB_KELVIN||panel==Panel.WB_KELVIN_SHIFT;}
    private boolean shiftAvailable(){return shift!=null&&shift.available();}
    /** The session's metering / ISO AUTO options; null or unavailable hides them. */
    void exposureOptions(ExposureOptions value){options=value;}
    /** Every WB preset or mode change ends here: the shift follows the
     * preset, including after Sony resets it on a mode change. */
    private void whiteBalanceMoved(){
        captureNativeKelvin();
        if(shiftAvailable())try{shift.follow();}catch(Exception e){host.failed("wb_shift_follow",e);}
        if(kelvinAvailable())try{kelvin.follow(exposure.whiteBalance());}catch(Exception e){host.failed("wb_kelvin_follow",e);}
    }
    private void captureNativeKelvin(){
        if(kelvinAvailable())try{kelvin.captureNative(exposure.whiteBalance());}
        catch(Exception e){host.failed("wb_kelvin_native",e);}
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
    boolean repeats(int action){
        if(action==UiKeyActions.OK||action==UiKeyActions.BACK)return false;
        // A held right key must not enter the grid and then move its point.
        return action!=UiKeyActions.RIGHT||!kelvinPanel();
    }
    /** True when the camera applies this input itself (DSC lens ring). */
    boolean cameraOwns(ControlLayout.Input input){return layout.cameraOwns(input);}
    /** Closes without writing: a pending value is dropped, the camera keeps
     * what was last written (exit, playback, controls no longer usable). */
    void closePanel(){closePanel(false);}
    /** On app exit the camera owner flushes EV before saving exposure memory. */
    void closePanel(boolean keepEv){
        boolean dropped=(!keepEv||pendingRow!=Row.EV)&&dropPending();
        if(panel==Panel.POINT&&focus!=null)focus.cancelPoint();
        if(panel!=Panel.NONE||dropped){panel=Panel.NONE;host.changed();}
    }

    // ---- pending camera writes ----------------------------------------------------
    boolean writePending(){return pending!=Pending.NONE||exposure.evDialPending();}
    boolean evDialPending(){return exposure.evDialPending();}
    boolean selectionPending(){return pending!=Pending.NONE;}
    void evDialMoved(int position){
        if(!exposure.followEvDial(position))return;
        if(pendingRow==Row.EV)dropPending();
        host.changed();
        host.selectionMoved();
    }
    /** For the journal: "PREVIEW ISO", "COMMIT WB_SHIFT", "OPTION METERING=center-spot", "NONE". */
    String pendingState(){
        String selection=pending==Pending.OPTION?"OPTION "+pendingRow+"="+pendingOption
            :pending==Pending.NONE?"NONE":pending+" "+pendingPanel;
        return evDialPending()?(selectionPending()?selection+" + EV_DIAL":"EV_DIAL"):selection;
    }
    private void pend(Pending what,Panel list){pending=what;pendingPanel=list;}
    private boolean dropPending(){
        if(pending==Pending.NONE)return false;
        pending=Pending.NONE;pendingPanel=Panel.NONE;pendingRow=null;pendingOption=null;if(!evDialPending())host.writeSettled();return true;
    }
    /** Drops a pending write without touching the camera; an open list's
     * highlight returns to the value in effect. */
    void cancelPending(){
        if(!dropPending())return;
        if(panel==Panel.ISO||panel==Panel.WB)selected=effectiveIndex(panel);
        else if(panel==Panel.WB_SHIFT&&shiftAvailable())shiftTarget=shift.value();
        else if(kelvinPanel()){
            kelvinTarget=kelvin.value();
            if(shiftAvailable())shiftTarget=shift.valueFor(WhiteBalanceKelvin.MODE);
        }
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
        flushSelection();
        if(evDialPending()){
            host.writeSettled();
            try{exposure.writeEvDial();}
            catch(Exception e){host.failed("ev_dial",e);}
            host.changed();
            host.evDialSettled();
        }
    }
    /** Save the final software EV before exposure memory and native restore. */
    void flushEvOnClose(){
        if(pendingRow==Row.EV)flushSelection();
        else cancelPending();
    }
    private void flushSelection(){
        Pending was=pending;Panel list=pendingPanel;Row row=pendingRow;String option=pendingOption;
        if(!dropPending())return;
        if(was==Pending.OPTION){
            // A refused option only reports; the row then shows the camera's value.
            try{applyOption(row,option);}
            catch(Exception e){host.failed("option_"+row,e);}
            finally{host.changed();}
            return;
        }
        try{
            if(list==Panel.WB_KELVIN||list==Panel.WB_KELVIN_SHIFT){
                if(was==Pending.CANCEL)cancelKelvin();
                else if(was==Pending.COMMIT||kelvinPanel()){
                    applyKelvin();
                    if(was==Pending.COMMIT)kelvin.confirm();
                }
            }else if(was==Pending.PREVIEW){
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
            if(list==Panel.WB_KELVIN||list==Panel.WB_KELVIN_SHIFT){
                kelvinTarget=kelvin.value();
                if(shiftAvailable())shiftTarget=shift.valueFor(WhiteBalanceKelvin.MODE);
            }else if(list!=Panel.ISO)whiteBalanceMoved();
            if(was==Pending.PREVIEW&&(panel==Panel.ISO||panel==Panel.WB))selected=effectiveIndex(panel);
            host.failed((was==Pending.PREVIEW?"preview_":was==Pending.COMMIT?"commit_":"cancel_")+list,e);
        }finally{host.changed();}
    }
    /** Before any input other than a move within the open list, or another
     * ←→ on the settings row whose option is pending. */
    private void settle(){if(pending==Pending.COMMIT||pending==Pending.CANCEL||pending==Pending.OPTION)flush();}
    private boolean sameOptionKey(int action){
        if(pending!=Pending.OPTION)return false;
        if(panel==Panel.NONE)return pendingRow==Row.EV&&action==UiKeyActions.OK&&liveEvReset();
        return panel==Panel.SETTINGS&&selected<rows.size()&&rows.get(selected)==pendingRow
            &&(action==UiKeyActions.LEFT||action==UiKeyActions.RIGHT||pendingRow==Row.EV&&action==UiKeyActions.OK);
    }

    // ---- inputs -------------------------------------------------------------------
    /** One rotary detent (or a coalesced burst). */
    void rotate(ControlLayout.Input input,int steps){
        if(steps==0)return;
        ControlLayout.Action liveAction=panel==Panel.NONE?layout.action(exposure.mode(),input,alternate,exposure.apertureOwned()):ControlLayout.Action.NONE;
        if(liveAction==ControlLayout.Action.EV){
            if(pendingRow!=Row.EV)settle();
            queueEv(exposure.stepEvTarget(shownEv(),steps));
            return;
        }
        settle();
        try{
            switch(panel){
                case NONE:{
                    boolean owned=exposure.apertureOwned();
                    exposure.step(liveAction,steps);
                    // The lens took the aperture: say what the dials do now.
                    if(!owned&&exposure.apertureOwned()){alternate=false;host.hint(I18n.t("光圈由镜头控制")+" · "+dialHint());}
                    host.changed();return;
                }
                case POINT:{
                    boolean horizontal=layout.role(input)==0;
                    if(focus.movePoint(horizontal?steps:0,horizontal?0:steps))host.changed();
                    return;
                }
                case WB_KELVIN:moveKelvin(steps);return;
                case WB_KELVIN_SHIFT:
                case WB_SHIFT:{
                    boolean horizontal=layout.role(input)==0;
                    moveShift(horizontal?steps:0,horizontal?0:steps);
                    return;
                }
                default:wrap=false;move(steps);
            }
        }catch(Exception e){host.failed("rotate_"+input,e);host.changed();}
    }
    /** @return true when consumed */
    boolean press(int action){return press(action,false);}
    /** repeat: the key is held down; a list then stops at its ends. */
    boolean press(int action,boolean repeat){
        wrap=!repeat;
        if(action==UiKeyActions.FN&&panelOpen())return false;
        if(!sameOptionKey(action))settle();
        try{
            switch(panel){
                case NONE:return live(action);
                case POINT:return point(action);
                case WB_KELVIN:return kelvinEditor(action);
                case WB_KELVIN_SHIFT:return kelvinShiftEditor(action);
                case WB_SHIFT:return shiftEditor(action);
                case SETTINGS:return settings(action);
                case CHOICE:return choice(action);
                default:return list(action);
            }
        }catch(Exception e){
            // A failed mode or preset write can still change the camera's WB.
            whiteBalanceMoved();refreshSettingsRows();host.failed("key_"+panel,e);host.changed();return true;
        }
    }
    private boolean live(int action)throws Exception{
        if(action==UiKeyActions.RIGHT){open(Panel.ISO);return true;}
        if(action==UiKeyActions.LEFT){open(Panel.WB);return true;}
        if(action==UiKeyActions.DOWN||action==UiKeyActions.FN){open(Panel.SETTINGS);return true;}
        if(action==UiKeyActions.OK){
            if(layout.shared(exposure.mode(),exposure.apertureOwned())){alternate=!alternate;host.hint(dialHint());}
            else if(directFocusPoint())enterPoint(true);
            else{
                if(exposure.evAvailable()||exposure.evDialLocked())queueEv(0);
                return true;
            }
            host.changed();return true;
        }
        return false;
    }
    private void open(Panel next){
        if(next==Panel.SETTINGS){if(focus!=null)focus.refreshSensor();buildRows();}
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
        if(exposure.evAvailable())rows.add(Row.EV);
        if(focus!=null&&focus.modeSelectable())rows.add(Row.FOCUS_MODE);
        if(focus!=null&&focus.isManual()&&host.magnifierAvailable())rows.add(Row.MAGNIFY);
        if(focus!=null&&focus.pointAvailable()&&!focus.isManual())rows.add(Row.POINT);
        if(focus!=null&&focus.areas().size()>1&&!focus.isManual())rows.add(Row.AREA);
        if(focus!=null&&focus.faceAvailable()&&!focus.isManual())rows.add(Row.FACE);
        if(!physicalDial)rows.add(Row.MODE);
        if(options!=null&&options.meteringAvailable())rows.add(Row.METERING);
        if(options!=null&&options.isoAvailable()){rows.add(Row.ISO_MIN);rows.add(Row.ISO_MAX);}
        if(options!=null&&options.shutterAvailable())rows.add(Row.MIN_SHUTTER);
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
    /** A new key press runs on from the last row to the first and back; held
     * keys and dials stop at the ends. */
    private boolean wrap;
    private void move(int steps){
        int count=size();if(count==0)return;
        int next=UiList.step(selected,steps,count,wrap);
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
        if(panel==Panel.WB&&action==UiKeyActions.RIGHT&&selectedKelvin()){
            editorWbBefore=exposure.whiteBalance();
            kelvinTarget=kelvinBefore=kelvin.value();
            kelvinActualBefore=kelvin.actual();
            kelvinApplied=kelvinShiftEdited=false;
            editorShift=shiftAvailable()?shift.snapshot():null;
            if(shiftAvailable())shiftTarget=shift.valueFor(WhiteBalanceKelvin.MODE);
            panel=Panel.WB_KELVIN;
            kelvinMoved();
            return true;
        }
        if(panel==Panel.WB&&shiftAvailable()&&(action==UiKeyActions.LEFT||action==UiKeyActions.RIGHT)){
            // The highlighted preset first: the preview write may be pending.
            dropPending();apply(Panel.WB,selected);
            if(action==UiKeyActions.RIGHT){
                editorShift=shift.snapshot();shiftTarget=shift.value();panel=Panel.WB_SHIFT;
            }else if(!shift.value().zero()){
                shift.set(WhiteBalanceShift.Value.ZERO);
                host.hint(I18n.f("%s 偏移已归零",ManualExposure.whiteBalanceLabel(shift.preset())));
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
    private boolean selectedKelvin(){
        return kelvinAvailable()&&size()>0&&WhiteBalanceKelvin.MODE.equals(exposure.whiteBalanceValues().get(selected));
    }
    private void kelvinMoved(){
        pend(Pending.PREVIEW,panel);
        host.changed();
        host.selectionMoved();
    }
    private void moveKelvin(int steps){
        int start=kelvinTarget>0?kelvinTarget:kelvin.range.move(5500,0);
        int target=kelvin.range.move(start,steps);
        if(target==kelvinTarget)return;
        kelvinTarget=target;
        pend(Pending.PREVIEW,panel);
        host.kelvinMoved();
        host.selectionMoved();
    }
    private boolean kelvinEditor(int action){
        if(action==UiKeyActions.UP)moveKelvin(1);
        else if(action==UiKeyActions.DOWN)moveKelvin(-1);
        else if(action==UiKeyActions.RIGHT&&shiftAvailable()){
            panel=Panel.WB_KELVIN_SHIFT;
            kelvinMoved();
        }else if(action==UiKeyActions.OK||action==UiKeyActions.BACK)finishKelvin(action==UiKeyActions.OK);
        return true;
    }
    private boolean kelvinShiftEditor(int action){
        if(action==UiKeyActions.LEFT)moveShift(-1,0);
        else if(action==UiKeyActions.RIGHT)moveShift(1,0);
        else if(action==UiKeyActions.UP)moveShift(0,-1);
        else if(action==UiKeyActions.DOWN)moveShift(0,1);
        else if(action==UiKeyActions.OK||action==UiKeyActions.BACK)finishKelvin(action==UiKeyActions.OK);
        return true;
    }
    private void finishKelvin(boolean commit){
        Panel editor=panel;
        dropPending();
        panel=commit?Panel.NONE:Panel.WB;
        pend(commit?Pending.COMMIT:Pending.CANCEL,editor);
        host.changed();
        host.writeSoon();
    }
    private void applyKelvin()throws Exception{
        kelvinApplied=true;
        WhiteBalanceShift.Value pair=kelvinShiftEdited?shiftTarget:null;
        if(!WhiteBalanceKelvin.MODE.equals(exposure.whiteBalance())){
            exposure.setWhiteBalance(WhiteBalanceKelvin.MODE);
            captureNativeKelvin();
            if(shiftAvailable()){
                WhiteBalanceShift.Value wanted=shift.readCurrent();
                if(pair==null)pair=wanted;
            }
        }
        kelvin.set(kelvinTarget,shift,pair);
        if(shiftAvailable())shiftTarget=shift.valueFor(WhiteBalanceKelvin.MODE);
        kelvinTarget=kelvin.value();
    }
    private void cancelKelvin()throws Exception{
        if(!kelvinApplied)return;
        try{
            if(WhiteBalanceKelvin.MODE.equals(exposure.whiteBalance())){
                if(shiftAvailable()){shift.restore(editorShift);shift.follow();}
                kelvin.cancel(kelvinBefore,kelvinActualBefore);
            }
        }finally{
            if(editorWbBefore!=null&&!editorWbBefore.equals(exposure.whiteBalance()))setWhiteBalance(editorWbBefore);
        }
    }
    // ---- white balance shift grid -------------------------------------------------
    private void moveShift(int ab,int gm){
        WhiteBalanceShift.Value t=shiftTarget;
        int a=Math.max(shift.abMin(),Math.min(shift.abMax(),t.ab+ab)),g=Math.max(shift.gmMin(),Math.min(shift.gmMax(),t.gm+gm));
        if(a==t.ab&&g==t.gm)return;
        shiftTarget=new WhiteBalanceShift.Value(a,g);
        if(panel==Panel.WB_KELVIN_SHIFT)kelvinShiftEdited=true;
        pend(Pending.PREVIEW,panel);
        host.changed();host.selectionMoved();
    }
    /** Writes the highlighted point; a refused one puts it back on the
     * camera's pair. A failed write may still have moved the shift. */
    private void applyShift(){
        if(shiftTarget.equals(shift.value()))return;
        try{shift.set(shiftTarget);}
        catch(Exception e){shiftTarget=shift.value();host.failed("preview_WB_SHIFT",e);}
    }
    /** A grid closed with centre: the point it showed; a refusal throws. */
    private void writeShift(WhiteBalanceShift.Value target)throws Exception{
        if(target.equals(shift.value()))return;
        shift.set(target);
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
            if(row==Row.POINT)enterPoint(false);
            else if(row==Row.EV){queueEv(0);return true;}
            else if(row==Row.MAGNIFY){magnify();return true;}
            else openChoice(row);
            host.changed();return true;
        }
        int direction=action==UiKeyActions.LEFT?-1:action==UiKeyActions.RIGHT?1:0;
        if(direction==0)return true;
        if(row==Row.EV){
            queueEv(exposure.stepEvTarget(shownEv(),direction));return true;
        }
        if(optionRow(row)){stepOption(row,direction);return true;}
        if(row==Row.MAGNIFY){if(direction>0)magnify();return true;}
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
            alternate=false;whiteBalanceMoved();refreshSettingsRows();
        }
        host.changed();return true;
    }
    private void openChoice(Row row){
        choices.clear();String current;
        if(row==Row.AREA){choices.addAll(focus.areas());current=focus.area();}
        else if(row==Row.FACE){choices.add("off");choices.add("auto");current=focus.face()?"auto":"off";}
        else if(row==Row.GRID){for(CompositionGrid g:CompositionGrid.values())choices.add(g.key);current=grid.key;}
        else if(row==Row.HISTOGRAM){choices.add("off");choices.add("on");current=HistogramGate.encode(histogram);}
        else if(optionRow(row)){choices.addAll(optionValues(row));current=shownOption(row);}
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
        if(optionRow(row)){
            // UI first: settings show the chosen value now, the write follows the frame.
            if(value.equals(shownOption(row))&&pending!=Pending.OPTION&&value.equals(actualOption(row))){host.changed();return true;}
            pendOption(row,value);host.changed();host.writeSoon();
            return true;
        }
        if(row==Row.AREA){
            focus.setArea(value);
            // Choosing a flexible spot goes straight to placing it.
            if(focus.flexible()&&focus.pointAvailable())enterPoint(false);
        }else if(row==Row.FACE)focus.setFace("auto".equals(value));
        else if(row==Row.GRID)setGrid(CompositionGrid.decode(value));
        else if(row==Row.HISTOGRAM)setHistogram("on".equals(value));
        else{
            exposure.selectMode(ManualExposure.Mode.valueOf(value));
            alternate=false;whiteBalanceMoved();refreshSettingsRows();
        }
        host.changed();return true;
    }
    private void refreshSettingsRows(){
        if(panel!=Panel.SETTINGS&&panel!=Panel.CHOICE)return;
        Row row=panel==Panel.SETTINGS?rows.get(selected):choiceRow;
        buildRows();
        int at=rows.indexOf(row);
        if(panel==Panel.SETTINGS)selected=at>=0?at:Math.min(selected,rows.size()-1);
        else settingsSelected=at;
    }

    private int shownEv(){return pendingRow==Row.EV?Integer.parseInt(pendingOption):exposure.evTarget();}
    private void queueEv(int target){
        if(exposure.evDialLocked()){host.hint(I18n.t(USE_EV_DIAL));return;}
        if(!exposure.evAvailable()){host.hint(I18n.t("M 档固定 ISO 时不使用 EV"));return;}
        if(target==shownEv()){
            if(pendingRow==Row.EV)host.selectionMoved();
            return;
        }
        if(target==exposure.evTarget()){
            dropPending();
            host.changed();
            return;
        }
        pendOption(Row.EV,Integer.toString(target));
        host.changed();host.selectionMoved();
    }

    // ---- metering / ISO AUTO options ------------------------------------------------
    private static boolean optionRow(Row r){return r==Row.FOCUS_MODE||r==Row.METERING||r==Row.ISO_MIN||r==Row.ISO_MAX||r==Row.MIN_SHUTTER;}
    private List<String> optionValues(Row r){
        List<String> out=new ArrayList<String>();
        if(r==Row.FOCUS_MODE)out.addAll(focus.focusModes());
        else if(r==Row.METERING)out.addAll(options.meteringValues());
        else if(r==Row.MIN_SHUTTER)out.addAll(options.shutterChoices());
        else for(Integer v:options.isoValues())out.add(v.toString());
        return out;
    }
    /** The camera's verified value of a row. */
    private String actualOption(Row r){
        if(r==Row.FOCUS_MODE)return focus.focusMode();
        if(r==Row.METERING)return options.metering();
        if(r==Row.MIN_SHUTTER)return options.shutter();
        return Integer.toString(r==Row.ISO_MIN?options.isoMin():options.isoMax());
    }
    /** The ISO AUTO pair the HUD shows: a pending limit moves the other with it. */
    private int[] shownRange(){
        int lo=options.isoMin(),hi=options.isoMax();
        if(pending==Pending.OPTION&&pendingRow==Row.ISO_MIN)return ExposureOptions.rangeForMin(Integer.parseInt(pendingOption),hi);
        if(pending==Pending.OPTION&&pendingRow==Row.ISO_MAX)return ExposureOptions.rangeForMax(lo,Integer.parseInt(pendingOption));
        return new int[]{lo,hi};
    }
    /** A row's value as shown: a pending value first (UI ahead of camera). */
    private String shownOption(Row r){
        if(r==Row.ISO_MIN)return Integer.toString(shownRange()[0]);
        if(r==Row.ISO_MAX)return Integer.toString(shownRange()[1]);
        if(pending==Pending.OPTION&&pendingRow==r)return pendingOption;
        return actualOption(r);
    }
    private void pendOption(Row r,String value){pending=Pending.OPTION;pendingPanel=Panel.SETTINGS;pendingRow=r;pendingOption=value;}
    /** ←→ on an option row: focus mode and metering wrap like the focus area, the ordered
     * lists (ISO, minimum shutter) stop at their ends. */
    private void stepOption(Row r,int direction){
        List<String> values=optionValues(r);if(values.isEmpty())return;
        int i=values.indexOf(shownOption(r)),n=values.size();
        // A mode of the camera that the list does not offer steps onto its ends.
        int next=r==Row.FOCUS_MODE?((i<0&&direction>0?-1:Math.max(0,i))+direction+n)%n
            :r==Row.METERING?((i<0?0:i)+direction+n)%n:Math.max(0,Math.min(n-1,(i<0?0:i)+direction));
        if(i==next)return;
        String value=values.get(next);
        if(value.equals(actualOption(r))&&(r==Row.FOCUS_MODE||r==Row.METERING||r==Row.MIN_SHUTTER||rangeUnchanged(r,value))){
            // Back on the camera's value: nothing left to write.
            if(pending==Pending.OPTION&&pendingRow==r)dropPending();
            host.changed();return;
        }
        pendOption(r,value);
        host.changed();host.selectionMoved();
    }
    private boolean rangeUnchanged(Row r,String value){
        int v=Integer.parseInt(value);
        int[] range=r==Row.ISO_MIN?ExposureOptions.rangeForMin(v,options.isoMax()):ExposureOptions.rangeForMax(options.isoMin(),v);
        return range[0]==options.isoMin()&&range[1]==options.isoMax();
    }
    private void applyOption(Row r,String value)throws Exception{
        if(r==Row.EV){exposure.setSoftwareEv(Integer.parseInt(value));return;}
        if(r==Row.FOCUS_MODE){
            // MF hides the AF rows; a refused mode leaves the list.
            try{focus.setFocusMode(value);}finally{refreshSettingsRows();}
            return;
        }
        if(options==null||!options.available()||r==null||value==null)return;
        if(r==Row.METERING)options.setMetering(value);
        else if(r==Row.ISO_MIN)options.setIsoMin(Integer.parseInt(value));
        else if(r==Row.ISO_MAX)options.setIsoMax(Integer.parseInt(value));
        else if(r==Row.MIN_SHUTTER)options.setShutter(value);
    }
    private static String optionLabel(Row r,String value){
        if(r==Row.FOCUS_MODE)return FocusControls.modeLabel(value);
        if(r==Row.METERING)return ExposureOptions.meteringLabel(value);
        if(r==Row.MIN_SHUTTER)return ExposureOptions.shutterLabel(value);
        return value;
    }

    private void magnify(){panel=Panel.NONE;host.changed();host.magnify();}
    /** The camera changed the focus mode itself (dial, lens): an open list
     * may show rows that no longer apply. */
    void focusModeMoved(){
        if(pendingRow==Row.FOCUS_MODE)dropPending();
        if(panel==Panel.SETTINGS||panel==Panel.CHOICE||panel==Panel.POINT)closePanel();
        host.changed();
    }
    /** For the HUD: the chosen mode at once, "" where nothing can change it. */
    String focusModeText(){
        if(focus==null||!focus.showsMode())return "";
        return FocusControls.modeLabel(pending==Pending.OPTION&&pendingRow==Row.FOCUS_MODE?pendingOption:focus.focusMode());
    }

    private void enterPoint(boolean fromLive){
        focus.beginPoint();
        panel=Panel.POINT;
        pointFromLive=fromLive;
    }
    private boolean directFocusPoint(){
        return !layout.shared(exposure.mode(),exposure.apertureOwned())&&focus!=null&&!focus.isManual()&&focus.flexible()&&focus.pointAvailable();
    }
    private boolean liveEvReset(){return !layout.shared(exposure.mode(),exposure.apertureOwned())&&!directFocusPoint();}

    private boolean point(int action)throws Exception{
        int dx=0,dy=0;
        if(action==UiKeyActions.UP)dy=-1;else if(action==UiKeyActions.DOWN)dy=1;
        else if(action==UiKeyActions.LEFT)dx=-1;else if(action==UiKeyActions.RIGHT)dx=1;
        if(dx!=0||dy!=0){if(focus.movePoint(dx,dy))host.changed();return true;}
        if(action==UiKeyActions.OK){focus.confirmPoint();panel=Panel.NONE;host.changed();return true;}
        if(action==UiKeyActions.BACK){
            focus.cancelPoint();panel=pointFromLive?Panel.NONE:Panel.SETTINGS;
            refreshSettingsRows();host.changed();return true;
        }
        return true;
    }

    /** Dedicated P/A/S/M commands select a mode without claiming a dial. */
    void selectMode(ManualExposure.Mode mode){
        flush();
        try{
            exposure.selectMode(mode);
            alternate=false;
        }catch(Exception e){host.failed("mode_key",e);}
        whiteBalanceMoved();
        refreshSettingsRows();host.changed();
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
            if(fallback!=null)host.hint(I18n.f("转盘档位 %s 不可用 · 按 P 档拍摄",fallback));
            else if(changed){
                String dials=dialHint();
                host.hint(dials.isEmpty()?modeName():modeName()+" · "+dials);
            }
        }catch(Exception e){whiteBalanceMoved();host.failed("dial_sync",e);}
        refreshSettingsRows();host.changed();
    }
    /** Full press or half press: lists never cover a shot. The highlighted
     * ISO/WB/shift value stays in effect: a pending write runs before the
     * list closes when the camera may be written, else it is dropped.
     * @param writable controls may write the camera right now */
    void shutter(boolean writable){
        boolean kelvinEditor=kelvinPanel();
        if(writable){
            if(kelvinEditor)pend(Pending.COMMIT,panel);
            flush();
        }
        if(panel==Panel.POINT){
            // A shot never waits behind the editor: a refused point is dropped.
            if(writable)try{focus.confirmPoint();}catch(Exception e){focus.cancelPoint();host.failed("af_point",e);}
            else{dropPending();focus.cancelPoint();}
            panel=Panel.NONE;host.changed();
        }
        else closePanel();
    }

    // ---- HUD model --------------------------------------------------------------
    String modeLabel(){return exposure.modeLabel();}
    private static String rowName(Row r){
        switch(r){
            case FOCUS_MODE:return I18n.t("对焦模式");
            case MAGNIFY:return I18n.t("对焦放大");
            case POINT:return I18n.t("移动对焦点");
            case AREA:return I18n.t("对焦区域");
            case FACE:return I18n.t("人脸优先");
            case EV:return I18n.t("曝光补偿");
            case METERING:return I18n.t("测光模式");
            case ISO_MIN:return I18n.t("ISO AUTO 下限");
            case ISO_MAX:return I18n.t("ISO AUTO 上限");
            case MIN_SHUTTER:return I18n.t("ISO AUTO 最低快门");
            case GRID:return I18n.t("网格线");
            case HISTOGRAM:return I18n.t("直方图");
            default:return I18n.t("曝光模式");
        }
    }
    String modeName(){return modeName(exposure.mode());}
    static String modeName(ManualExposure.Mode mode){
        switch(mode){
            case A:return I18n.t("A 光圈优先");
            case S:return I18n.t("S 快门优先");
            case M:return I18n.t("M 手动曝光");
            default:return I18n.t("P 程序自动");
        }
    }
    private boolean softwareEvAvailable(){return exposure.evAvailable()&&!exposure.evDialLocked();}
    private String dialHint(){return layout.hint(exposure.mode(),alternate,softwareEvAvailable(),exposure.apertureOwned());}
    String liveHint(){
        if(directFocusPoint())return softwareEvAvailable()?I18n.t("● 对焦点 · ↓ EV"):I18n.t("● 对焦点");
        return softwareEvAvailable()?"↓ EV":"";
    }
    String hint(){
        String point=directFocusPoint()?I18n.t("● 对焦点 · "):"";
        String dials=dialHint();
        return point+(dials.isEmpty()?"":dials+" · ")+I18n.t("← 白平衡 · → ISO · ")+(softwareEvAvailable()?"↓ EV":I18n.t("↓ 设置"));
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
        if(kelvinPanel()||pending==Pending.COMMIT&&pendingKelvin())return WhiteBalanceKelvin.MODE;
        if(pending==Pending.CANCEL&&pendingKelvin())return editorWbBefore;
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
    String compensationText(){return exposure.compensationLabel(shownEv());}
    private boolean pendingKelvin(){return pendingPanel==Panel.WB_KELVIN||pendingPanel==Panel.WB_KELVIN_SHIFT;}
    int shownKelvin(){
        if(!kelvinAvailable())return 0;
        if(pending==Pending.CANCEL&&pendingKelvin())return kelvinActualBefore;
        return kelvinPanel()||pendingKelvin()?kelvinTarget:kelvin.readout();
    }
    String kelvinLabel(){
        int value=shownKelvin();
        if(value!=labeledKelvin){labeledKelvin=value;kelvinText=value>0?value+"K":"";}
        return kelvinText;
    }
    boolean showingKelvin(){return WhiteBalanceKelvin.MODE.equals(shownWhiteBalance())&&shownKelvin()>0;}
    String whiteBalanceText(){return showingKelvin()?kelvinLabel():ManualExposure.whiteBalanceLabel(shownWhiteBalance());}
    WhiteBalanceKelvin.Range kelvinRange(){return panel==Panel.WB_KELVIN?kelvin.range:null;}
    /** Live readout of an active shift ("A2 G1"); empty at 0,0 or without one.
     * Follows the grid's point and a pending preset at once. */
    String whiteBalanceShiftText(){
        if(!shiftAvailable())return "";
        if(panel==Panel.WB_KELVIN_SHIFT||pending==Pending.COMMIT&&pendingPanel==Panel.WB_KELVIN_SHIFT)return shiftTarget.label();
        if(kelvinPanel()||pendingKelvin())return shift.valueFor(shownWhiteBalance()).label();
        if(panel==Panel.WB_SHIFT&&pending!=Pending.CANCEL)return shiftTarget.label();
        if(pending==Pending.COMMIT&&pendingPanel==Panel.WB_SHIFT)return pendingShift.label();
        if(pendingPanel==Panel.WB&&pending!=Pending.CANCEL)return shift.valueFor(shownWhiteBalance()).label();
        return shift.value().label();
    }
    /** The shift grid while it is open: {ab, gm, abMin, abMax, gmMin, gmMax}. */
    int[] shiftGrid(){
        if((panel!=Panel.WB_SHIFT&&panel!=Panel.WB_KELVIN_SHIFT)||!shiftAvailable())return null;
        return new int[]{shiftTarget.ab,shiftTarget.gm,shift.abMin(),shift.abMax(),shift.gmMin(),shift.gmMax()};
    }

    String title(){
        switch(panel){
            case ISO:return "ISO";
            case WB:return I18n.t("白平衡");
            case WB_KELVIN:return I18n.t("色温");
            case WB_KELVIN_SHIFT:return I18n.t("白平衡偏移 · 色温");
            case WB_SHIFT:return I18n.t("白平衡偏移")+" · "+ManualExposure.whiteBalanceLabel(shift.preset());
            case SETTINGS:return I18n.t("拍摄设置");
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
                    if(WhiteBalanceKelvin.MODE.equals(v.get(i))&&shownKelvin()>0)out[i]+=" · "+kelvinLabel();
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
                    out[i]=choiceRow==Row.AREA?FocusControls.areaLabel(v):choiceRow==Row.FACE?("auto".equals(v)?I18n.t("开"):I18n.t("关"))
                        :choiceRow==Row.HISTOGRAM?("on".equals(v)?I18n.t("开"):I18n.t("关"))
                        :optionRow(choiceRow)?optionLabel(choiceRow,v)
                        :choiceRow==Row.GRID?I18n.t(CompositionGrid.decode(v).label):modeName(ManualExposure.Mode.valueOf(v));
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
            if(r==Row.POINT||r==Row.MAGNIFY)out[i]="";
            else if(r==Row.AREA)out[i]=FocusControls.areaLabel(focus.area());
            else if(r==Row.FACE)out[i]=focus.face()?I18n.t("开"):I18n.t("关");
            else if(r==Row.EV)out[i]=exposure.evDialLocked()?I18n.t(EV_DIAL_CONTROL):compensationText();
            else if(r==Row.GRID)out[i]=I18n.t(grid.label);
            else if(r==Row.HISTOGRAM)out[i]=histogram?I18n.t("开"):I18n.t("关");
            else if(optionRow(r))out[i]=optionLabel(r,shownOption(r));
            else out[i]=modeName();
        }
        return out;
    }
    int selected(){return selected;}
    /** First row the open list shows: the home screen's window rule
     * (PanelMotion.windowStart). Two rows stay above the highlight while the
     * list scrolls; over the first and the last rows the highlight itself
     * moves. 0 without a list. */
    int firstVisible(){
        int count=size();
        return count==0?0:PanelMotion.windowStart(selected,count);
    }
    /** Rows of the open list (0 without one). */
    int rowCount(){return size();}
    String panelHint(){
        switch(panel){
            case ISO:return I18n.t("↑↓ 实时预览 · ● 确认 · MENU 取消");
            case WB_KELVIN:return shiftAvailable()?I18n.t("↑↓／拨轮调节 · → 偏移"):I18n.t("↑↓／拨轮调节");
            case WB_KELVIN_SHIFT:return I18n.t("方向键／拨轮调节 · ● 确认 · MENU 取消");
            case WB:if(selectedKelvin())return I18n.t("↑↓ 预览 · → 色温 · MENU 取消");
                return shiftAvailable()?I18n.t("↑↓ 预览 · → 偏移 · ← 归零 · MENU 取消"):I18n.t("↑↓ 实时预览 · ● 确认 · MENU 取消");
            // The axes are labelled on the grid itself; the longer "←→ B-A · ↑↓ G-M · …" was cut at the card's edge.
            case WB_SHIFT:return I18n.t("方向键／拨轮调整 · ● 确认 · MENU 取消");
            case SETTINGS:{
                if(rows.isEmpty())return "";
                Row row=rows.get(selected);
                if(row==Row.POINT)return I18n.t("● 移动对焦点 · MENU 返回");
                if(row==Row.MAGNIFY)return I18n.t("● 放大取景 · MENU 返回");
                if(row==Row.EV)return exposure.evDialLocked()?I18n.t("MENU 返回"):I18n.t("←→ 调节 · ● 归零 · MENU 返回");
                return I18n.t("● 选择 · ←→ 快速切换 · MENU 返回");
            }
            case CHOICE:{
                boolean flex=choiceRow==Row.AREA&&FocusTarget.flexible(choices.get(selected))&&focus.pointAvailable();
                return flex?I18n.t("↑↓ 选择 · ● 确认并移动对焦点 · MENU 返回"):I18n.t("↑↓ 选择 · ● 确认 · MENU 返回");
            }
            case POINT:return I18n.t("方向键／拨轮移动 · ● 确认 · MENU 取消");
            default:return "";
        }
    }
    FocusTarget afTarget(){return focus==null?null:focus.target();}
    boolean afEditing(){return panel==Panel.POINT;}
}

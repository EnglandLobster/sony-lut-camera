package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 拍摄底色: the camera's Creative Style and Picture Effect under the LUT.
 * Pure: no Android types, host-testable.
 *
 * Why: the graded photo is the camera's own develop (DefaultDevelopFilter)
 * with the full LUT applied once. Sony develops with the body's current
 * Creative Style (and its contrast / saturation / sharpness) and Picture
 * Effect, so a body left in 黑白 gave the LUT a black-and-white picture
 * (ILCE-7R report, audit 2026-12-03). Owner decision 2026-12-03: by default
 * the session switches to the standard look and puts the user's look back on
 * exit; 跟随相机 keeps the camera's look for users who want it under the LUT.
 *
 * Keys and methods: {@code color-mode} / {@code color-mode-values},
 * {@code contrast} / {@code saturation} / {@code sharpness} with
 * {@code min-} / {@code max-} limits, {@code picture-effect} /
 * {@code picture-effect-values}; CameraEx.ParametersModifier.setColorMode,
 * setContrast, setSaturation, setSharpness and setPictureEffect. All 20
 * firmware images have them (A7R 3.20, NEX-5R/5T/6, HX60V/HX400V included);
 * every part is taken from what the body advertises at run time, and a body
 * missing one is left alone there. DRO ({@code dro-mode} / {@code dro-level})
 * and {@code pro-color-mode} are never touched; Picture Profile has no key in
 * any firmware and can only be explained to the user.
 *
 * Order. Entry runs after the exposure session opened (Sony inhibits
 * setColorMode in intelligent auto and scene modes, which the app runs as P)
 * and before the viewfinder starts; exit runs before the exposure restore
 * leaves P/A/S/M. Entry turns the Picture Effect off first (Sony greys out
 * the Creative Style while an effect is on), then the style, then the
 * details. Exit puts the style back first and its details second, each
 * verified by readback, the Picture Effect last.
 *
 * Sony's own PMCA controller (CreativeStyleController) keeps a contrast /
 * saturation / sharpness triple per style in its own backup and writes it
 * with each style switch: the parameter layer holds one current triple.
 * Whether the main firmware also keeps one per style is not known, so the
 * standard style's own triple, read right after switching to it, is put back
 * while the body is still in standard before the user's style returns.
 *
 * A session that never restored (process killed, battery pulled) is
 * recognised through {@link NativeSettings}: the style with its details is
 * one joint key, the Picture Effect another. */
final class CaptureBaseLook {
    interface Driver extends ParameterDriver {
        void setColorMode(String mode) throws Exception;
        /** Writes the given details only (contrast / saturation / sharpness). */
        void setStyleDetails(Map<String,Integer> details) throws Exception;
        void setPictureEffect(String effect) throws Exception;
    }
    interface Log { void log(String name,String detail); }
    /** Commits both sides of a pending write. Null original clears a settled record. */
    interface Store {
        boolean save(Map<String,String> original,Map<String,String> left,Map<String,String> requested);
    }

    static final String COLOR="color-mode",COLOR_VALUES="color-mode-values";
    static final String EFFECT="picture-effect",EFFECT_VALUES="picture-effect-values";
    static final String CONTRAST="contrast",SATURATION="saturation",SHARPNESS="sharpness";
    static final String[] DETAILS={CONTRAST,SATURATION,SHARPNESS};
    static final String STANDARD="standard",OFF="off";
    /** Record keys for the standard style's own details (not Sony keys). */
    static final String SLOT="standard.";

    // ---- 拍摄底色 setting ---------------------------------------------------------
    /** Written by the LUT library (应用设置 → 拍摄底色) in the same preference
     * file as 界面动效, and carried into the capture process as an Intent
     * extra, as save_original / ui_motion are. Default: standard. */
    static final String OPTIONS="ui_options",OPTION_KEY="capture_base",EXTRA="capture_base";
    static final String MODE_STANDARD="standard",MODE_FOLLOW="follow";
    static String mode(String value){return MODE_FOLLOW.equals(value)?MODE_FOLLOW:MODE_STANDARD;}
    static String next(String value){return MODE_FOLLOW.equals(mode(value))?MODE_STANDARD:MODE_FOLLOW;}
    static String modeLabel(String value){return MODE_FOLLOW.equals(mode(value))?I18n.t("跟随相机"):I18n.t("标准");}
    static String modeDetail(String value){
        return MODE_FOLLOW.equals(mode(value))?I18n.t("保留相机的创意风格和照片效果，叠加在 LUT 之下")
            :I18n.t("拍摄时用标准风格、关闭照片效果，退出恢复 · LUT 色彩准确");
    }

    /** Bodies with Picture Profile (Sony specifications, not a firmware key:
     * no firmware has one). The app can neither read nor change PP; these
     * bodies get a one-time hint. RX1R II is left out: not confirmed. */
    static boolean pictureProfileBody(String model){
        if(model==null)return false;
        String m=model.trim().toUpperCase(Locale.US);
        return m.equals("ILCE-7S")||m.equals("ILCE-7M2")||m.equals("ILCE-7RM2")||m.equals("ILCE-7SM2")
            ||m.equals("ILCE-6300")||m.equals("ILCE-6500")
            ||m.startsWith("DSC-RX100M3")||m.startsWith("DSC-RX100M4")||m.startsWith("DSC-RX100M5")
            ||m.startsWith("DSC-RX10M2")||m.startsWith("DSC-RX10M3")||m.startsWith("DSC-RX10M4");
    }
    static final String PICTURE_PROFILE_HINT=I18n.t("如相机开启了图片配置文件（PP），请先在相机菜单中关闭：PP 会改变成片底色，应用无法读取");

    private final Driver driver;
    private final Log log;
    private String mode=MODE_STANDARD;
    private boolean opened,owned,colorAvailable,effectAvailable,pendingSettled=true;
    private final List<String> details=new ArrayList<String>();
    private final Map<String,String> slot=new LinkedHashMap<String,String>();
    private Map<String,String> original,closedOriginal;
    private boolean restorePending;
    private Store store;
    private final List<String> refused=new ArrayList<String>();
    private boolean detailsChanged;

    CaptureBaseLook(Driver driver,Log log){this.driver=driver;this.log=log;}

    private void log(String name,String detail){if(log!=null)log.log(name,detail);}
    private static List<String> values(String csv){
        List<String> out=new ArrayList<String>();
        if(csv!=null)for(String v:csv.split(",")){v=v.trim();if(v.length()>0&&!out.contains(v))out.add(v);}
        return out;
    }
    private static Integer number(String v){
        try{return v==null?null:Integer.valueOf(v.trim());}catch(RuntimeException e){return null;}
    }
    private static boolean equal(String a,String b){return a==null?b==null:a.equals(b);}
    /** A detail the body reports with limits that include 0. */
    static boolean detailAvailable(Map<String,String> p,String key){
        Integer value=number(p.get(key)),min=number(p.get("min-"+key)),max=number(p.get("max-"+key));
        return value!=null&&min!=null&&max!=null&&min.intValue()<=0&&max.intValue()>=0&&min.intValue()<=max.intValue();
    }
    /** Sony ignores saturation in 黑白 and 棕褐色 (CreativeStyleController.getOptionAvailable). */
    static boolean saturationIgnored(String color){return "mono".equals(color)||"sepia".equals(color);}
    private String lookKey(){
        StringBuilder s=new StringBuilder(COLOR);
        for(String k:details)s.append('+').append(k);
        return s.toString();
    }

    // ---- lifecycle ----------------------------------------------------------------
    boolean open(String settingMode,NativeSettings.Pending pending,Store journal)throws Exception{
        return open(settingMode,pending,null,journal);
    }

    /** The caller retains this object through close, including after a failed readback. */
    boolean open(String settingMode,NativeSettings.Pending pending,Map<String,String> requested,Store journal)throws Exception{
        if(opened)throw new IllegalStateException("capture base already open");
        mode=mode(settingMode);
        store=journal;
        Map<String,String> now=driver.read();
        colorAvailable=now.get(COLOR)!=null&&values(now.get(COLOR_VALUES)).contains(STANDARD);
        if(colorAvailable)for(String key:DETAILS)if(detailAvailable(now,key))details.add(key);
        effectAvailable=now.get(EFFECT)!=null&&values(now.get(EFFECT_VALUES)).contains(OFF);
        pendingSettled=pending==null;
        if(!colorAvailable&&!effectAvailable){
            log("capture_base_unavailable","mode="+mode+" "+state(now));
            return false;
        }
        original=new LinkedHashMap<String,String>();
        if(colorAvailable){
            original.put(COLOR,now.get(COLOR));
            for(String key:details)original.put(key,now.get(key));
        }
        if(effectAvailable)original.put(EFFECT,now.get(EFFECT));
        opened=true;
        Map<String,String> observed=NativeSettings.project(now,original.keySet());
        NativeSettings.Pending comparable=pending;
        if(pending!=null&&requested!=null&&!requested.isEmpty()){
            Map<String,String> left=new LinkedHashMap<String,String>(pending.left);
            if(matchesLook(observed,left,requested)){
                for(String key:details)if(observed.containsKey(key))left.put(key,observed.get(key));
                if(observed.containsKey(COLOR))left.put(COLOR,observed.get(COLOR));
            }
            if(observed.get(EFFECT)!=null&&observed.get(EFFECT).equals(requested.get(EFFECT)))
                left.put(EFFECT,observed.get(EFFECT));
            comparable=new NativeSettings.Pending(pending.original,left);
        }
        List<String> adopted=NativeSettings.adopt(original,comparable,lookKey(),EFFECT);
        boolean lookAdopted=!equal(original.get(COLOR),observed.get(COLOR));
        for(String key:details)if(!equal(original.get(key),observed.get(key)))lookAdopted=true;
        if(lookAdopted)for(String key:details){
            String value=pending.original.get(SLOT+key);
            if(number(value)!=null)slot.put(key,value);
        }

        if(!adopted.isEmpty()){
            owned=true;restorePending=true;
            log("capture_base_native_recovered",adopted.toString());
        }else if(pending!=null){
            // A missing live key cannot prove that an earlier change has settled.
            for(String key:pending.original.keySet()){
                if(!key.startsWith(SLOT)&&!observed.containsKey(key)){
                    log("native_settings_kept","capture_base=true key="+key);
                    return true;
                }
            }
            if(!clearRecord())return true;
            pendingSettled=true;
        }
        if(MODE_FOLLOW.equals(mode)){
            if(owned)close();
            log("capture_base_open","mode=follow "+state(driver.read())+" native="+NativeSettings.encode(original));
            return true;
        }

        if(effectAvailable&&!OFF.equals(now.get(EFFECT))){
            if(!stage(now,EFFECT,OFF))return true;
            try{driver.setPictureEffect(OFF);}catch(Exception e){log("capture_base_write_error","picture-effect "+e);}
            now=driver.read();
            if(!OFF.equals(now.get(EFFECT)))refused.add(EFFECT);
        }
        if(colorAvailable&&!STANDARD.equals(now.get(COLOR))){
            if(!stage(now,COLOR,STANDARD))return true;
            try{driver.setColorMode(STANDARD);}catch(Exception e){log("capture_base_write_error","color-mode "+e);}
            now=driver.read();
        }
        if(colorAvailable){
            if(!STANDARD.equals(now.get(COLOR)))refused.add(COLOR);
            else{
                Map<String,Integer> zero=new LinkedHashMap<String,Integer>();
                for(String key:details){
                    String value=now.get(key);
                    if(number(value)==null){refused.add(key);continue;}
                    if(!slot.containsKey(key))slot.put(key,value);
                    if(!"0".equals(value))zero.put(key,Integer.valueOf(0));
                }
                if(!zero.isEmpty()){
                    // Reading another style's details requires selecting it.
                    // Commit the observed slot before replacing any of its values.
                    if(!stageDetails(now,zero))return true;
                    try{driver.setStyleDetails(zero);}catch(Exception e){log("capture_base_write_error","details "+e);}
                    now=driver.read();
                    for(String key:zero.keySet())if(!"0".equals(now.get(key)))refused.add(key);
                    detailsChanged=true;
                }
            }
        }
        boolean changed=owned;
        owned=true;
        if(changed)save(now,null);
        log("capture_base_open","mode=standard "+state(now)+" native="+NativeSettings.encode(original)+" standard_slot="+slot+" refused="+refused);
        return true;
    }

    /** Recognize a style switch or a partial detail batch from a committed intent. */
    private boolean matchesLook(Map<String,String> now,Map<String,String> left,Map<String,String> requested){
        String color=now.get(COLOR),target=requested.get(COLOR);
        if(color==null||!color.equals(target))return false;
        if(!equal(now.get(EFFECT),requested.get(EFFECT)))return false;
        for(String key:details){
            String value=now.get(key),want=requested.get(key);
            if(value==null)return false;
            if(want==null&&!color.equals(left.get(COLOR)))continue; // another style loads its own details
            if(!value.equals(want)&&!value.equals(left.get(key)))return false;
        }
        return true;
    }

    private boolean stage(Map<String,String> now,String key,String value){
        Map<String,String> requested=NativeSettings.project(now,original.keySet());
        requested.put(key,value);
        if(COLOR.equals(key))for(String detail:details)requested.remove(detail);
        return prepareWrite(now,requested);
    }

    private boolean stageDetails(Map<String,String> now,Map<String,Integer> values){
        Map<String,String> requested=NativeSettings.project(now,original.keySet());
        for(Map.Entry<String,Integer> detail:values.entrySet())
            requested.put(detail.getKey(),detail.getValue().toString());
        return prepareWrite(now,requested);
    }

    private boolean prepareWrite(Map<String,String> now,Map<String,String> requested){
        if(!save(now,requested))return false;
        owned=true;restorePending=true;
        return true;
    }

    private boolean save(Map<String,String> now,Map<String,String> requested){
        Map<String,String> nativeRecord=record();
        Map<String,String> left=NativeSettings.project(now,original.keySet());
        boolean complete=left.size()==original.size()&&roundTrips(nativeRecord)&&roundTrips(left)
            &&(requested==null||roundTrips(requested));
        boolean saved=complete&&(store==null||store.save(nativeRecord,left,requested));
        if(!saved)log("capture_base_journal_unavailable","settings preserved before the next write");
        return saved;
    }

    private static boolean roundTrips(Map<String,String> values){
        return NativeSettings.decode(NativeSettings.encode(values)).equals(values);
    }

    private boolean clearRecord(){
        return store==null||store.save(null,null,null);
    }

    /** The native look and the observed values of the standard slot. */
    private Map<String,String> record(){
        Map<String,String> r=new LinkedHashMap<String,String>(original);
        for(Map.Entry<String,String> e:slot.entrySet())r.put(SLOT+e.getKey(),e.getValue());
        return r;
    }

    // ---- readouts -----------------------------------------------------------------
    String mode(){return mode;}
    boolean owned(){return owned;}
    /** 跟随相机 only: false while an earlier session's leftovers could not be
     * put back, so their record must be kept. */
    boolean pendingSettled(){return pendingSettled;}
    /** The native record exit restores, for {@link NativeSettings}; also after
     * close; null when the session owns nothing (跟随相机, no parts). */
    Map<String,String> original(){
        if(closedOriginal!=null)return new LinkedHashMap<String,String>(closedOriginal);
        return owned?record():null;
    }
    /** Keys {@link NativeSettings#adopt} compares: the record without the
     * standard-slot entries. */
    Map<String,String> left(Map<String,String> now){
        Map<String,String> o=original();if(o==null)return null;
        Map<String,String> out=new LinkedHashMap<String,String>();
        for(String k:o.keySet())if(!k.startsWith(SLOT)&&now.get(k)!=null)out.put(k,now.get(k));
        return out;
    }
    String nativeColor(){return original==null?null:original.get(COLOR);}
    String nativeEffect(){return original==null?null:original.get(EFFECT);}
    private boolean nativeDetailsNonZero(){
        if(original==null)return false;
        for(String k:details)if(!"0".equals(original.get(k)))return true;
        return false;
    }
    private String state(Map<String,String> p){
        StringBuilder s=new StringBuilder();
        s.append("color=").append(p.get(COLOR));
        for(String k:DETAILS)s.append(' ').append(k).append('=').append(p.get(k));
        s.append(" effect=").append(p.get(EFFECT)).append(" details=").append(details);
        return s.toString();
    }

    /** The settings-notice part for the standard mode: what changed for this
     * session, or what the body refused; "" when nothing differs. */
    String notice(){
        if(!owned||original==null)return "";
        StringBuilder s=new StringBuilder();
        String c=nativeColor(),e=nativeEffect();
        if(refused.contains(COLOR))add(s,I18n.t("相机未接受标准风格，成片仍带「")+colorLabel(c)+"」");
        else if(c!=null&&!STANDARD.equals(c))add(s,I18n.t("创意风格 ")+colorLabel(c)+I18n.t(" → 标准"));
        else if(detailsChanged||nativeDetailsNonZero())add(s,I18n.t("创意风格细项 → 0"));
        if(refused.contains(EFFECT))add(s,I18n.t("相机未接受关闭照片效果「")+effectLabel(e)+"」");
        else if(e!=null&&!OFF.equals(e))add(s,I18n.t("照片效果 ")+effectLabel(e)+I18n.t(" → 关"));
        boolean detailRefused=false;for(String k:details)if(refused.contains(k))detailRefused=true;
        if(detailRefused)add(s,I18n.t("相机未接受风格细项归零"));
        return s.toString();
    }
    /** 跟随相机: a gentle hint when the camera's look is not neutral; "" otherwise. */
    String followHint(){
        if(!MODE_FOLLOW.equals(mode)||original==null)return "";
        String c=nativeColor(),e=nativeEffect();
        StringBuilder look=new StringBuilder();
        if(c!=null&&!STANDARD.equals(c))look.append(I18n.t("创意风格「")).append(colorLabel(c)).append("」");
        if(e!=null&&!OFF.equals(e)){if(look.length()>0)look.append('、');look.append(I18n.t("照片效果「")).append(effectLabel(e)).append("」");}
        if(look.length()==0)return "";
        return I18n.t("拍摄底色跟随相机：")+look+I18n.t("会叠加在成片里 · MENU → 拍摄底色 可改为标准");
    }
    private static void add(StringBuilder s,String part){if(s.length()>0)s.append(" · ");s.append(part);}

    // ---- restore ------------------------------------------------------------------
    /** Puts the user's look back. Run before the exposure restore leaves P/A/S/M.
     * @throws IOException naming each part whose readback differs */
    void close()throws Exception{close(false);}
    void close(boolean sceneMayHaveChanged)throws Exception{
        if(!owned)return;
        if(!restorePending&&!sceneMayHaveChanged){
            owned=false;pendingSettled=true;closedOriginal=record();return;
        }
        List<String> differs=restore(original,driver.read());
        log("capture_base_close","native="+NativeSettings.encode(original)+" standard_slot="+slot+" failed="+differs);
        if(!differs.isEmpty())throw new IOException("capture base restore differs: "+differs);
        if(!clearRecord())throw new IOException("capture base recovery record could not be cleared");
        pendingSettled=true;
        closedOriginal=record();
        owned=false;
    }
    /** Standard style's own details while still in standard, then the style,
     * then its details, then the Picture Effect; returns the parts whose
     * readback differs. */
    private List<String> restore(Map<String,String> saved,Map<String,String> now)throws Exception{
        List<String> differs=new ArrayList<String>();
        String c=saved.get(COLOR);
        if(c!=null){
            // 1. The standard style's own details, while the body is in standard.
            boolean rewrite=false;
            if(STANDARD.equals(now.get(COLOR))&&!slot.isEmpty()){
                Map<String,Integer> put=new LinkedHashMap<String,Integer>();
                for(Map.Entry<String,String> e:slot.entrySet())if(!equal(e.getValue(),now.get(e.getKey())))put.put(e.getKey(),number(e.getValue()));
                if(!put.isEmpty()){
                    if(!stageDetails(now,put))throw new IOException("capture base journal unavailable during standard slot restore");
                    try{driver.setStyleDetails(put);}catch(Exception e){log("capture_base_restore_error","standard_slot "+e);}
                    now=driver.read();
                    for(Map.Entry<String,String> detail:slot.entrySet())
                        if(!equal(detail.getValue(),now.get(detail.getKey())))differs.add(SLOT+detail.getKey());
                    if(!STANDARD.equals(now.get(COLOR)))differs.add(COLOR);
                    log("capture_base_slot_restore","values="+put+" failed="+differs+" readback="+state(now));
                    if(!differs.isEmpty())return differs;
                    rewrite=true;
                }
            }
            // 2. The user's style.
            if(!c.equals(now.get(COLOR))){
                if(!stage(now,COLOR,c))throw new IOException("capture base journal unavailable during style restore");
                try{driver.setColorMode(c);}catch(Exception e){log("capture_base_restore_error","color-mode "+e);}
                now=driver.read();
                rewrite=true;
            }
            Map<String,String> after=now;
            if(!c.equals(after.get(COLOR)))differs.add(COLOR);
            else{
                // 3. Its details, after the style: a switch may load another
                // triple, so after a switch (or a slot write) all of them are
                // written again; otherwise only those that differ.
                Map<String,Integer> put=new LinkedHashMap<String,Integer>();
                for(String k:details){String v=saved.get(k);if(v!=null&&(rewrite||!v.equals(after.get(k)))&&number(v)!=null)put.put(k,number(v));}
                if(!put.isEmpty()){
                    if(!stageDetails(after,put))throw new IOException("capture base journal unavailable during detail restore");
                    try{driver.setStyleDetails(put);}catch(Exception e){log("capture_base_restore_error","details "+e);}
                    after=driver.read();
                }
                now=after;
                for(String k:details){
                    String v=saved.get(k);
                    if(v==null||v.equals(after.get(k)))continue;
                    if(k.equals(SATURATION)&&saturationIgnored(c)){log("capture_base_saturation_ignored","color="+c+" native="+v+" now="+after.get(k));continue;}
                    differs.add(k);
                }
            }
        }
        // 4. The Picture Effect last: an effect greys out the style.
        if(!differs.isEmpty())return differs;
        String e=saved.get(EFFECT);
        if(e!=null&&!e.equals(now.get(EFFECT))){
            if(!stage(now,EFFECT,e))throw new IOException("capture base journal unavailable during effect restore");
            try{driver.setPictureEffect(e);}catch(Exception error){log("capture_base_restore_error","picture-effect "+error);}
            if(!e.equals(driver.read().get(EFFECT)))differs.add(EFFECT);
        }
        return differs;
    }

    // ---- labels -------------------------------------------------------------------
    /** Sony's own Chinese names (ILCE-6300 string table). */
    static String colorLabel(String v){
        if(v==null)return "--";
        if(v.equals("standard"))return I18n.t("标准");
        if(v.equals("vivid"))return I18n.t("生动");
        if(v.equals("neutral"))return I18n.t("中性");
        if(v.equals("clear"))return I18n.t("清澈");
        if(v.equals("deep"))return I18n.t("深色");
        if(v.equals("light"))return I18n.t("轻淡");
        if(v.equals("portrait"))return I18n.t("肖像");
        if(v.equals("landscape"))return I18n.t("风景");
        if(v.equals("sunset"))return I18n.t("黄昏");
        if(v.equals("night"))return I18n.t("夜景");
        if(v.equals("red-leaves"))return I18n.t("红叶");
        if(v.equals("mono"))return I18n.t("黑白");
        if(v.equals("sepia"))return I18n.t("棕褐色");
        return v;
    }
    static String effectLabel(String v){
        if(v==null)return "--";
        if(v.equals("off"))return I18n.t("关");
        if(v.equals("toy-camera"))return I18n.t("玩具相机");
        if(v.equals("pop-color"))return I18n.t("流行色彩");
        if(v.equals("posterization"))return I18n.t("色调分离");
        if(v.equals("retro-photo"))return I18n.t("复古照片");
        if(v.equals("soft-high-key"))return I18n.t("柔光亮调");
        if(v.equals("part-color"))return I18n.t("局部彩色");
        if(v.equals("rough-mono"))return I18n.t("强反差单色");
        if(v.equals("soft-focus"))return I18n.t("柔焦");
        if(v.equals("hdr-art"))return I18n.t("HDR绘画");
        if(v.equals("richtone-mono"))return I18n.t("丰富色调黑白");
        if(v.equals("miniature"))return I18n.t("微缩景观");
        if(v.equals("illust"))return I18n.t("插图");
        if(v.equals("watercolor"))return I18n.t("水彩画");
        return v;
    }
}

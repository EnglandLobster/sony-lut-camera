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
 * and before the colour preview snapshots its protected baseline; exit runs
 * after the preview restored that baseline and before the exposure restore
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
    /** Persists the native record before the first write, so a session killed
     * between the write and the activity's own save is still recognised. */
    interface Store { void save(Map<String,String> original,Map<String,String> left); }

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
    static String modeLabel(String value){return MODE_FOLLOW.equals(mode(value))?"跟随相机":"标准";}
    static String modeDetail(String value){
        return MODE_FOLLOW.equals(mode(value))?"保留相机的创意风格和照片效果，叠加在 LUT 之下"
            :"拍摄时用标准风格、关闭照片效果，退出恢复 · LUT 色彩准确";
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
    static final String PICTURE_PROFILE_HINT="如相机开启了图片配置文件（PP），请先在相机菜单中关闭：PP 会改变成片底色，应用无法读取";

    private final Driver driver;
    private final Log log;
    private String mode=MODE_STANDARD;
    private boolean opened,owned,colorAvailable,effectAvailable,pendingSettled=true;
    private final List<String> details=new ArrayList<String>();
    private final Map<String,String> slot=new LinkedHashMap<String,String>();
    private Map<String,String> original,closedOriginal;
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
    /** Reads the camera after the exposure session opened and, in the
     * standard mode, switches to the standard look. Never throws for a
     * refused write: what the body refused stays as it was and is reported by
     * {@link #notice}. In 跟随相机 nothing is written, except putting back
     * what an unfinished earlier session left.
     * @param pending native values an earlier session did not restore, or null
     * @param store called before the first write; may be null
     * @return false when the body offers neither part */
    boolean open(String settingMode,NativeSettings.Pending pending,Store store)throws Exception{
        if(opened)throw new IllegalStateException("capture base already open");
        mode=mode(settingMode);
        Map<String,String> p=driver.read();
        colorAvailable=p.get(COLOR)!=null&&values(p.get(COLOR_VALUES)).contains(STANDARD);
        details.clear();
        if(colorAvailable)for(String k:DETAILS)if(detailAvailable(p,k))details.add(k);
        effectAvailable=p.get(EFFECT)!=null&&values(p.get(EFFECT_VALUES)).contains(OFF);
        if(!colorAvailable&&!effectAvailable){
            log("capture_base_unavailable","mode="+mode+" color="+p.get(COLOR)+" values="+p.get(COLOR_VALUES)+" effect="+p.get(EFFECT)+" values="+p.get(EFFECT_VALUES));
            pendingSettled=pending==null;
            return false;
        }
        Map<String,String> saved=new LinkedHashMap<String,String>();
        if(colorAvailable){saved.put(COLOR,p.get(COLOR));for(String k:details)saved.put(k,p.get(k));}
        if(effectAvailable)saved.put(EFFECT,p.get(EFFECT));
        String look=lookKey();
        List<String> adopted=NativeSettings.adopt(saved,pending,look,EFFECT);
        boolean lookAdopted=false;
        for(String a:adopted)if(a.startsWith(look+"="))lookAdopted=true;
        slot.clear();
        // The standard style's own details from the unfinished session: the
        // camera still holds the zeros that session left.
        if(lookAdopted)for(String k:details){String s=pending.original.get(SLOT+k);if(number(s)!=null)slot.put(k,s);}
        original=saved;opened=true;
        if(!adopted.isEmpty())log("capture_base_native_recovered",adopted.toString());
        if(MODE_FOLLOW.equals(mode)){
            // Nothing of the user's is changed; leftovers go back now.
            if(!adopted.isEmpty()){
                List<String> differs=restore(saved,p);
                pendingSettled=differs.isEmpty();
                log("capture_base_follow_restored","native="+NativeSettings.encode(saved)+" failed="+differs);
            }
            log("capture_base_open","mode=follow "+state(driver.read())+" native="+NativeSettings.encode(saved));
            return true;
        }
        Map<String,String> target=target();
        if(store!=null)store.save(record(),target);
        refused.clear();detailsChanged=false;
        // 1. Picture Effect off: Sony greys out the style while one is on.
        if(effectAvailable&&!OFF.equals(p.get(EFFECT))){
            try{driver.setPictureEffect(OFF);}catch(Exception e){log("capture_base_write_error","picture-effect "+e);}
            if(!OFF.equals(driver.read().get(EFFECT)))refused.add(EFFECT);
        }
        if(colorAvailable){
            // 2. The standard style.
            if(!STANDARD.equals(p.get(COLOR))){
                try{driver.setColorMode(STANDARD);}catch(Exception e){log("capture_base_write_error","color-mode "+e);}
            }
            Map<String,String> now=driver.read();
            if(!STANDARD.equals(now.get(COLOR)))refused.add(COLOR);
            else{
                // 3. Its details at 0. Only once in standard: a refused style
                // keeps the user's own details too.
                if(!lookAdopted)for(String k:details)slot.put(k,now.get(k));
                Map<String,Integer> zero=new LinkedHashMap<String,Integer>();
                for(String k:details)if(!"0".equals(now.get(k)))zero.put(k,Integer.valueOf(0));
                if(!zero.isEmpty()){
                    try{driver.setStyleDetails(zero);}catch(Exception e){log("capture_base_write_error","details "+e);}
                    Map<String,String> after=driver.read();
                    for(String k:zero.keySet())if(!"0".equals(after.get(k)))refused.add(k);
                    detailsChanged=true;
                }
            }
        }
        owned=true;
        log("capture_base_open","mode=standard "+state(driver.read())+" native="+NativeSettings.encode(saved)+" standard_slot="+slot+" refused="+refused);
        return true;
    }

    /** What the standard mode leaves in the camera. */
    private Map<String,String> target(){
        Map<String,String> t=new LinkedHashMap<String,String>();
        if(colorAvailable){t.put(COLOR,STANDARD);for(String k:details)t.put(k,"0");}
        if(effectAvailable)t.put(EFFECT,OFF);
        return t;
    }
    /** The native record: the user's look, and the standard style's own
     * details when they differ from what the session leaves. */
    private Map<String,String> record(){
        Map<String,String> r=new LinkedHashMap<String,String>(original);
        for(Map.Entry<String,String> e:slot.entrySet())if(!"0".equals(e.getValue()))r.put(SLOT+e.getKey(),e.getValue());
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
        if(refused.contains(COLOR))add(s,"相机未接受标准风格，成片仍带「"+colorLabel(c)+"」");
        else if(c!=null&&!STANDARD.equals(c))add(s,"创意风格 "+colorLabel(c)+" → 标准");
        else if(detailsChanged||nativeDetailsNonZero())add(s,"创意风格细项 → 0");
        if(refused.contains(EFFECT))add(s,"相机未接受关闭照片效果「"+effectLabel(e)+"」");
        else if(e!=null&&!OFF.equals(e))add(s,"照片效果 "+effectLabel(e)+" → 关");
        boolean detailRefused=false;for(String k:details)if(refused.contains(k))detailRefused=true;
        if(detailRefused)add(s,"相机未接受风格细项归零");
        return s.toString();
    }
    /** 跟随相机: a gentle hint when the camera's look is not neutral; "" otherwise. */
    String followHint(){
        if(!MODE_FOLLOW.equals(mode)||original==null)return "";
        String c=nativeColor(),e=nativeEffect();
        StringBuilder look=new StringBuilder();
        if(c!=null&&!STANDARD.equals(c))look.append("创意风格「").append(colorLabel(c)).append("」");
        if(e!=null&&!OFF.equals(e)){if(look.length()>0)look.append('、');look.append("照片效果「").append(effectLabel(e)).append("」");}
        if(look.length()==0)return "";
        return "拍摄底色跟随相机："+look+"会叠加在成片里 · MENU → 拍摄底色 可改为标准";
    }
    private static void add(StringBuilder s,String part){if(s.length()>0)s.append(" · ");s.append(part);}

    // ---- restore ------------------------------------------------------------------
    /** Puts the user's look back. Run after the colour preview restored its
     * baseline and before the exposure restore leaves P/A/S/M.
     * @throws IOException naming each part whose readback differs */
    void close()throws Exception{
        if(!owned)return;
        owned=false;
        closedOriginal=record();
        List<String> differs=restore(original,driver.read());
        log("capture_base_close","native="+NativeSettings.encode(original)+" standard_slot="+slot+" failed="+differs+" "+state(driver.read()));
        if(!differs.isEmpty())throw new IOException("capture base restore differs: "+differs);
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
                    try{driver.setStyleDetails(put);}catch(Exception e){log("capture_base_restore_error","standard_slot "+e);}
                    log("capture_base_slot_restored","values="+put+" readback="+state(driver.read()));
                    rewrite=true;
                }
            }
            // 2. The user's style.
            if(!c.equals(driver.read().get(COLOR))){
                try{driver.setColorMode(c);}catch(Exception e){log("capture_base_restore_error","color-mode "+e);}
                rewrite=true;
            }
            Map<String,String> after=driver.read();
            if(!c.equals(after.get(COLOR)))differs.add(COLOR);
            else{
                // 3. Its details, after the style: a switch may load another
                // triple, so after a switch (or a slot write) all of them are
                // written again; otherwise only those that differ.
                Map<String,Integer> put=new LinkedHashMap<String,Integer>();
                for(String k:details){String v=saved.get(k);if(v!=null&&(rewrite||!v.equals(after.get(k)))&&number(v)!=null)put.put(k,number(v));}
                if(!put.isEmpty()){
                    try{driver.setStyleDetails(put);}catch(Exception e){log("capture_base_restore_error","details "+e);}
                    after=driver.read();
                }
                for(String k:details){
                    String v=saved.get(k);
                    if(v==null||v.equals(after.get(k)))continue;
                    if(k.equals(SATURATION)&&saturationIgnored(c)){log("capture_base_saturation_ignored","color="+c+" native="+v+" now="+after.get(k));continue;}
                    differs.add(k);
                }
            }
        }
        // 4. The Picture Effect last: an effect greys out the style.
        String e=saved.get(EFFECT);
        if(e!=null&&!e.equals(driver.read().get(EFFECT))){
            try{driver.setPictureEffect(e);}catch(Exception error){log("capture_base_restore_error","picture-effect "+error);}
            if(!e.equals(driver.read().get(EFFECT)))differs.add(EFFECT);
        }
        return differs;
    }

    // ---- labels -------------------------------------------------------------------
    /** Sony's own Chinese names (ILCE-6300 string table). */
    static String colorLabel(String v){
        if(v==null)return "--";
        if(v.equals("standard"))return "标准";
        if(v.equals("vivid"))return "生动";
        if(v.equals("neutral"))return "中性";
        if(v.equals("clear"))return "清澈";
        if(v.equals("deep"))return "深色";
        if(v.equals("light"))return "轻淡";
        if(v.equals("portrait"))return "肖像";
        if(v.equals("landscape"))return "风景";
        if(v.equals("sunset"))return "黄昏";
        if(v.equals("night"))return "夜景";
        if(v.equals("red-leaves"))return "红叶";
        if(v.equals("mono"))return "黑白";
        if(v.equals("sepia"))return "棕褐色";
        return v;
    }
    static String effectLabel(String v){
        if(v==null)return "--";
        if(v.equals("off"))return "关";
        if(v.equals("toy-camera"))return "玩具相机";
        if(v.equals("pop-color"))return "流行色彩";
        if(v.equals("posterization"))return "色调分离";
        if(v.equals("retro-photo"))return "复古照片";
        if(v.equals("soft-high-key"))return "柔光亮调";
        if(v.equals("part-color"))return "局部彩色";
        if(v.equals("rough-mono"))return "强反差单色";
        if(v.equals("soft-focus"))return "柔焦";
        if(v.equals("hdr-art"))return "HDR绘画";
        if(v.equals("richtone-mono"))return "丰富色调黑白";
        if(v.equals("miniature"))return "微缩景观";
        if(v.equals("illust"))return "插图";
        if(v.equals("watercolor"))return "水彩画";
        return v;
    }
}

package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

/** Android side of SettingsCopy: which preferences are kept on the card, and
 * which camera this is. Only the LUT library's process uses it. 语言 has its own
 * file (UiLanguage); what the viewfinder remembers is not kept. */
final class SettingsStore implements SettingsCopy.Camera {
    /** This class's own record: ids of the changes, and the settings they led to. */
    private static final String OPTIONS="settings_copy",HISTORY="history",STAMPED="stamped";
    /** {preference file, key}; a flag when marked. A setting added here later
     * makes the settings differ from an older record, which then counts as a
     * change by the user: add only settings that start unset. */
    private static final String[][] KEYS={
        {LibraryActivity.CAPTURE_OPTIONS,LibraryActivity.SAVE_MODE},
        {PhotoFormat.OPTIONS,PhotoFormat.ASPECT},
        {PhotoFormat.OPTIONS,PhotoFormat.SIZE},
        {PhotoFormat.OPTIONS,PhotoFormat.QUALITY},
        {CaptureBaseLook.OPTIONS,CaptureBaseLook.OPTION_KEY},
        {GradingMode.OPTIONS,GradingMode.OPTION_FAST,"flag"},
        {QuickCaptureMode.OPTIONS,QuickCaptureMode.OPTION_QUICK,"flag"},
        {UiMotion.OPTIONS,UiMotion.OPTION_ENABLED,"flag"},
        {UiText.OPTIONS,UiText.OPTION},
    };
    private final Context context;
    private final String key;
    private final boolean identified;

    SettingsStore(Context context){
        this.context=context;
        String model=property("PROP_MODEL_NAME"),serial=property("PROP_MODEL_SERIAL_CODE");
        identified=serial!=null&&serial.replace("0","").length()>0;
        // The file never shows the serial number itself.
        key=digest("LUT Camera settings\n"+model+"\n"+(identified?serial:"unknown"));
    }
    static SettingsCopy copy(){return new SettingsCopy(ProductFiles.settings());}

    private SharedPreferences options(String file){return context.getSharedPreferences(file,0);}
    public String key(){return key;}
    public boolean identified(){return identified;}
    public SortedMap<String,String> settings(){
        SortedMap<String,String> out=new TreeMap<String,String>();
        for(String[] k:KEYS){
            SharedPreferences prefs=options(k[0]);
            if(k.length>2){if(prefs.contains(k[1]))out.put(k[1],prefs.getBoolean(k[1],false)?"on":"off");continue;}
            String value=prefs.getString(k[1],null);
            if(k[1].equals(LibraryActivity.SAVE_MODE)&&value==null&&prefs.getBoolean(LibraryActivity.LEGACY_SAVE_ORIGINAL,false))value=LibraryActivity.SAVE_WITH_ORIGINAL;
            if(SettingsCopy.storable(value))out.put(k[1],value);
        }
        return out;
    }
    public void settings(SortedMap<String,String> values)throws IOException{
        Map<String,SharedPreferences.Editor> edits=new LinkedHashMap<String,SharedPreferences.Editor>();
        for(String[] k:KEYS){
            SharedPreferences.Editor edit=edits.get(k[0]);
            if(edit==null){edit=options(k[0]).edit();edits.put(k[0],edit);}
            String value=values.get(k[1]);
            if(k.length>2){if("on".equals(value)||"off".equals(value))edit.putBoolean(k[1],"on".equals(value));else edit.remove(k[1]);}
            else if(value!=null)edit.putString(k[1],value);else edit.remove(k[1]);
            if(k[1].equals(LibraryActivity.SAVE_MODE))edit.remove(LibraryActivity.LEGACY_SAVE_ORIGINAL);
        }
        for(Map.Entry<String,SharedPreferences.Editor> e:edits.entrySet())if(!e.getValue().commit())throw new IOException("cannot save "+e.getKey());
    }
    public List<String> history(){
        String text=options(OPTIONS).getString(HISTORY,"");
        return text.length()==0?new ArrayList<String>():new ArrayList<String>(Arrays.asList(text.split(" ")));
    }
    public String stamped(){return options(OPTIONS).getString(STAMPED,"");}
    public void record(List<String> history,String stamped)throws IOException{
        StringBuilder ids=new StringBuilder();for(String id:history)ids.append(ids.length()==0?"":" ").append(id);
        if(!options(OPTIONS).edit().putString(HISTORY,ids.toString()).putString(STAMPED,stamped).commit())throw new IOException("cannot save "+OPTIONS);
    }
    public String newId(){return String.format(Locale.US,"%08x",new SecureRandom().nextInt());}

    /** Sony's own properties; null on other devices and when not readable. */
    private static String property(String field){
        try{
            Class<?> props=Class.forName("com.sony.scalar.sysutil.ScalarProperties");
            Object value=props.getMethod("getString",String.class).invoke(null,props.getField(field).get(null));
            return value==null||value.toString().trim().length()==0?null:value.toString().trim();
        }catch(Exception unavailable){return null;}
        catch(LinkageError unavailable){return null;}
    }
    private static String digest(String text){
        try{
            byte[] hash=MessageDigest.getInstance("SHA-256").digest(text.getBytes("UTF-8"));
            StringBuilder out=new StringBuilder();for(int i=0;i<8;i++)out.append(String.format(Locale.US,"%02x",hash[i]&255));
            return out.toString();
        }catch(Exception e){throw new IllegalStateException(e);}
    }
}

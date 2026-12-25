package io.github.englandlobster.lutcamera;

import java.io.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

/** The app settings' copy on the card (SONYLUT/SETTINGS.INI).
 *
 * Sony keeps app data on a RAM disk and backs it up when the camera is switched
 * off. When that backup fails, the next start brings back an older one, and with
 * it settings the user changed long ago. The camera's copy decides as long as it
 * can be the newest; the card's copy counts only when it is proven to come later.
 *
 * Proof, without a clock (the camera's starts at 1970 on every boot): each change
 * by the user gets a random id, and both copies keep the ids of all changes that
 * led to them, newest first. When the card's list contains the camera's newest
 * id, and that is not the card's newest, the camera went back in time: the card is
 * restored. In every other case the camera wins and the card is rewritten, so an
 * old card, another line of changes or a damaged file never replaces a choice.
 * Two cards that each hold choices made after a rollback cannot be put in order;
 * there, too, the settings already in the camera stay.
 * A camera with no id at all (a backup from before this file existed, or cleared
 * app data) takes the card's copy, but only one made by this very camera.
 *
 * The file holds one section per camera. Pure Java: the host tests run it. */
final class SettingsCopy {
    static final String CARD_FILE="SETTINGS.INI",TEMP_FILE="SETTINGS.TM~";
    /** Changes remembered; a backup older than that no longer proves anything. */
    static final int MAX_HISTORY=400;
    static final int MAX_CAMERAS=8,MAX_BYTES=65536;
    private static final Pattern VALUE=Pattern.compile("[A-Za-z0-9:._-]{1,24}"),ID=Pattern.compile("[0-9a-f]{8}"),
        CAMERA=Pattern.compile("[0-9a-f]{16}");

    /** The camera's side: the settings themselves and this class's own record. */
    interface Camera {
        /** Names the camera in the file; 16 hex digits. */
        String key();
        /** The key is this body's own (serial number known), not shared by its model. */
        boolean identified();
        /** The settings the user has set; a setting left at its default is absent. */
        SortedMap<String,String> settings();
        void settings(SortedMap<String,String> values)throws IOException;
        /** Ids of the changes, newest first; empty before the first one. */
        List<String> history();
        /** The settings as text when the newest id was given. */
        String stamped();
        void record(List<String> history,String stamped)throws IOException;
        String newId();
    }
    /** One camera's settings on the card. */
    static final class Section {
        final SortedMap<String,String> values;final List<String> history;
        Section(SortedMap<String,String> values,List<String> history){this.values=values;this.history=history;}
        String newest(){return history.get(0);}
    }
    enum Action{NONE,RESTORE,WRITE}

    private final File directory;
    private String cardState="missing";
    SettingsCopy(File directory){this.directory=directory;}

    /** @param card null when the card has no usable copy for this camera. */
    static Action decide(List<String> history,Section card,boolean identified){
        if(history.isEmpty())return card!=null&&identified?Action.RESTORE:Action.NONE;
        if(card==null)return Action.WRITE;
        int at=card.history.indexOf(history.get(0));
        return at<0?Action.WRITE:at==0?Action.NONE:Action.RESTORE;
    }
    static String text(SortedMap<String,String> values){
        StringBuilder out=new StringBuilder();
        for(Map.Entry<String,String> e:values.entrySet())out.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        return out.toString();
    }

    /** When the library opens, before the user can change anything. Returns a
     * line for the journal; settings may have been restored (see restored()). */
    String open(Camera camera)throws IOException{
        restored=false;
        SortedMap<String,String> now=camera.settings();
        String note="";
        // Changed without an id: by an older app version, or the app ended between
        // the two saves. Either way the user's newest choice.
        if(!camera.history().isEmpty()&&!text(now).equals(camera.stamped())){stamp(camera);note=" unrecorded_change=true";}
        Section card=read(camera.key());
        Action action=decide(camera.history(),card,camera.identified());
        String changed="";
        if(action==Action.RESTORE){
            changed=difference(now,card.values);
            // Interrupted here, the camera has no id and restores again.
            camera.record(new ArrayList<String>(),"");
            camera.settings(card.values);
            camera.record(card.history,text(card.values));
            restored=true;
        }
        String written=action==Action.WRITE?" written="+write(camera):"";
        return "action="+action.name().toLowerCase(Locale.US)+" card="+cardState+" identified="+camera.identified()
            +" changes="+camera.history().size()+" card_changes="+(card==null?0:card.history.size())+note+written
            +(restored?" restored=["+changed+"]":"");
    }
    private boolean restored;
    boolean restored(){return restored;}

    /** The user changed a setting and the camera saved it: give it an id. */
    static void stamp(Camera camera)throws IOException{
        List<String> history=new ArrayList<String>();history.add(camera.newId());
        for(String id:camera.history())if(history.size()<MAX_HISTORY)history.add(id);
        camera.record(history,text(camera.settings()));
    }
    /** Puts the camera's settings on the card; false when the card did not take
     * them, or holds a file this version must not replace. Never throws. */
    boolean write(Camera camera){
        if(camera.history().isEmpty())return false;
        Map<String,String> others=new LinkedHashMap<String,String>();
        File temp=new File(directory,TEMP_FILE),file=new File(directory,CARD_FILE);
        try{
            if(!blocks(file,others))return false;
            if(others.isEmpty()&&!blocks(temp,others))return false;
            StringBuilder out=new StringBuilder("# LUT Camera: app settings of each camera used with this card.\nversion=1\n");
            out.append(block(camera.key(),camera.settings(),camera.history()));
            others.remove(camera.key());int cameras=1;
            for(String other:others.values())if(cameras<MAX_CAMERAS&&out.length()+other.length()<MAX_BYTES){out.append(other);cameras++;}
            LutLibrary.ensureDirectory(directory);
            FileOutputStream stream=new FileOutputStream(temp);
            try{stream.write(out.toString().getBytes("UTF-8"));stream.flush();stream.getFD().sync();}finally{stream.close();}
            // Power lost between these two: the next start finds the new file.
            if(file.exists()&&!file.delete())throw new IOException("cannot replace "+CARD_FILE);
            if(!temp.renameTo(file))throw new IOException("cannot write "+CARD_FILE);
            return true;
        }catch(IOException error){cardState="write_failed "+error.getMessage();return false;}
    }
    String cardState(){return cardState;}

    /** This camera's section, null when there is none. An interrupted write left
     * the newer copy in the temporary file. */
    Section read(String key){
        Map<String,String> main=new LinkedHashMap<String,String>(),temp=new LinkedHashMap<String,String>();
        cardState="missing";
        try{
            if(!blocks(new File(directory,CARD_FILE),main))return null;
            if(new File(directory,CARD_FILE).exists())cardState=main.containsKey(key)?"ok":main.isEmpty()?"damaged":"other_cameras";
            if(!blocks(new File(directory,TEMP_FILE),temp))temp.clear();
        }catch(IOException error){cardState="unreadable "+error.getMessage();return null;}
        Section a=main.containsKey(key)?section(main.get(key)):null,b=temp.containsKey(key)?section(temp.get(key)):null;
        if(b!=null&&(a==null||b.history.indexOf(a.newest())>0)){cardState="interrupted_write";return b;}
        return a;
    }
    /** Every intact section as its exact text, by camera; none when there is no
     * file. False when a newer version wrote the file: leave it alone. */
    private static boolean blocks(File file,Map<String,String> out)throws IOException{
        if(!file.isFile()||file.length()>MAX_BYTES)return true;
        byte[] bytes=new byte[(int)file.length()];DataInputStream in=new DataInputStream(new FileInputStream(file));
        try{in.readFully(bytes);}finally{in.close();}
        String camera=null;StringBuilder block=new StringBuilder();boolean version=false;
        for(String line:new String(bytes,"UTF-8").split("\n")){
            line=line.trim();
            if(line.length()==0||line.startsWith("#"))continue;
            if(line.startsWith("version=")){if(!line.equals("version=1"))return false;version=true;continue;}
            if(!version)return true; // not this app's file
            if(line.startsWith("[")){
                camera=line.endsWith("]")?line.substring(1,line.length()-1):"";block.setLength(0);block.append(line).append('\n');
                if(!CAMERA.matcher(camera).matches())camera=null;
            }else if(camera!=null&&line.startsWith("check=")){
                if(line.equals("check="+check(block.toString()))&&section(block.toString())!=null&&!out.containsKey(camera))
                    out.put(camera,block.append(line).append('\n').toString());
                camera=null;
            }else if(camera!=null)block.append(line).append('\n');
        }
        return true;
    }
    static String block(String key,SortedMap<String,String> values,List<String> history){
        StringBuilder out=new StringBuilder("["+key+"]\n").append(text(values)).append("history=");
        for(int i=0;i<history.size();i++)out.append(i==0?"":" ").append(history.get(i));
        String text=out.append('\n').toString();
        return text+"check="+check(text)+"\n";
    }
    private static Section section(String block){
        SortedMap<String,String> values=new TreeMap<String,String>();List<String> history=new ArrayList<String>();
        for(String line:block.split("\n")){
            int at=line.indexOf('=');if(at<=0)continue;
            String name=line.substring(0,at),value=line.substring(at+1);
            if(name.equals("history"))for(String id:value.split(" ")){if(!ID.matcher(id).matches())return null;history.add(id);}
            else if(!name.equals("check")){if(!VALUE.matcher(value).matches())return null;values.put(name,value);}
        }
        return history.isEmpty()||history.size()>MAX_HISTORY?null:new Section(values,history);
    }
    static boolean storable(String value){return value!=null&&VALUE.matcher(value).matches();}
    private static String check(String text){
        CRC32 crc=new CRC32();
        try{crc.update(text.getBytes("UTF-8"));}catch(UnsupportedEncodingException e){throw new IllegalStateException(e);}
        return String.format(Locale.US,"%08x",crc.getValue());
    }
    private static String difference(SortedMap<String,String> from,SortedMap<String,String> to){
        StringBuilder out=new StringBuilder();SortedSet<String> names=new TreeSet<String>(from.keySet());names.addAll(to.keySet());
        for(String name:names){
            String a=from.get(name),b=to.get(name);if(a==null?b==null:a.equals(b))continue;
            if(out.length()>0)out.append(' ');out.append(name).append(':').append(a==null?"default":a).append('>').append(b==null?"default":b);
        }
        return out.toString();
    }
}

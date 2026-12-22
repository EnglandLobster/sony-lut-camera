package io.github.englandlobster.lutcamera;

import java.io.*;
import java.util.*;

/** ＋RAW photos whose Lightroom sidecar is not on the card yet, one small
 * record each in SONYLUT/LOOKS/PENDING. The record is written with the
 * photo's own receipt; the sidecar follows on a low-priority thread. Leaving
 * the capture screen therefore never waits for a sidecar: whatever its
 * process did not finish (slow body, power off, crash), the LUT library
 * finishes when it opens or gets the screen back.
 *
 * A record names the photo by path, length and EXIF time, so it can never
 * reach another photo that later got the same number.
 *
 * Pure Java with no Android types: the host tests run it. */
final class LightroomPending {
    /** EXIF capture time of a JPEG, 0 when unknown (ReviewLoader.capturedAt). */
    interface Times { long taken(File photo); }
    /** The LUT's compiled table, rebuilt if it is missing; null when the
     * LUT is no longer in the library. */
    interface Tables { File compiled(String lutId)throws Exception; }
    interface Log { void log(String name,String detail); }

    /** One lock per process: opening the library and deleting a LUT may both finish records. */
    private static final Object LOCK=new Object();
    private final File looks,dir,dcim;
    LightroomPending(File looks,File sd){this.looks=looks;dir=new File(looks,"PENDING");dcim=new File(sd,"DCIM");}

    /** 100MSDCF/DSC00512.JPG -> 1000512.DAT: DCF folder and file number. */
    private File record(File photo)throws IOException{
        File folder=photo.getParentFile();
        if(folder==null||!dcim.getCanonicalFile().equals(folder.getCanonicalFile().getParentFile())
                ||!folder.getName().matches("[0-9]{3}[A-Z0-9_]{5}")||!photo.getName().matches("[A-Z0-9_]{4}[0-9]{4}\\.JPG"))
            throw new IOException("not a DCF photo: "+photo);
        return new File(dir,folder.getName().substring(0,3)+photo.getName().substring(4,8)+".DAT");
    }
    /** Notes a photo just stored. Any sidecar already under its name belongs
     * to a deleted photo whose number the camera used again, and goes now:
     * until the new one is written the RAW must not show the old LUT. */
    void add(File photo,long taken,String lutId,String name,String baseProfile)throws IOException{synchronized(LOCK){
        File old=LightroomLook.sidecarOf(photo);
        if(old.exists()&&!old.delete())throw new IOException("cannot remove old "+old.getName());
        File record=record(photo);
        Properties p=new Properties();
        p.setProperty("photo",photo.getParentFile().getName()+"/"+photo.getName());
        p.setProperty("bytes",Long.toString(photo.length()));p.setProperty("taken",Long.toString(taken));
        p.setProperty("lut",lutId);p.setProperty("name",name);if(baseProfile!=null)p.setProperty("base",baseProfile);
        LutLibrary.directoryNote(dir,"FORMAT.INI","format=1\ncontent=LUT Camera: RAW photos waiting for their Lightroom sidecar\n");
        ByteArrayOutputStream out=new ByteArrayOutputStream(256);p.store(out,null);
        LightroomLook.write(record,out.toByteArray());
    }}
    /** The sidecar is on the card (or the photo is gone). */
    void done(File photo)throws IOException{synchronized(LOCK){record(photo).delete();}}

    private List<File> records(){
        List<File> found=new ArrayList<File>();File[] files=dir.listFiles();
        if(files!=null)for(File f:files)if(f.getName().matches("[0-9]{7}\\.DAT"))found.add(f);
        return found;
    }
    /** Template keys the records still need (LightroomLook.prune). */
    Set<String> keys(){synchronized(LOCK){
        Set<String> keys=new HashSet<String>();
        for(File f:records())try{Properties p=LutLibrary.readProperties(f);keys.add(LightroomLook.key(p.getProperty("lut",""),p.getProperty("name","")));}
            catch(Exception unreadable){/* finish() reports it */}
        return keys;
    }}
    /** Library side: writes what is missing; only: one LUT id, or null for
     * all. Returns how many records remain because a write failed. */
    int finish(Tables tables,Times times,String only,Log log){synchronized(LOCK){
        int left=0;
        for(File f:records()){
            String what=f.getName();
            try{
                Properties p=LutLibrary.readProperties(f);String lut=p.getProperty("lut",""),name=p.getProperty("name",""),path=p.getProperty("photo","");
                if(only!=null&&!only.equals(lut))continue;
                if(!path.matches("[0-9]{3}[A-Z0-9_]{5}/[A-Z0-9_]{4}[0-9]{4}\\.JPG")||name.length()==0||!lut.matches("[0-9a-f]{64}")){
                    f.delete();log.log("lightroom_pending_dropped",what+" unreadable record");continue;}
                File photo=new File(dcim,path);
                for(String t:new String[]{".TM~",".TL~"})LightroomLook.sibling(photo,t).delete();
                long taken=Long.parseLong(p.getProperty("taken","0")),now=photo.isFile()?times.taken(photo):0;
                if(!photo.isFile()||photo.length()!=Long.parseLong(p.getProperty("bytes","-1"))||taken!=0&&now!=0&&taken!=now){
                    f.delete();log.log("lightroom_pending_dropped",path+" photo gone or replaced");continue;}
                // add() removed any older one, so this is the finished sidecar
                // (process ended before done()) or the user's own edit since.
                if(LightroomLook.sidecarOf(photo).exists()){f.delete();continue;}
                File cached=LightroomLook.cached(looks,lut,name);
                if(!cached.isFile()||cached.length()==0){
                    File compiled=tables.compiled(lut);
                    if(compiled==null){f.delete();log.log("lightroom_pending_dropped",path+" LUT no longer in the library");continue;}
                    cached=LightroomLook.prepare(looks,compiled,lut,name);
                }
                LightroomLook.place(cached,photo,p.getProperty("base"));f.delete();
                log.log("lightroom_sidecar","photo="+photo.getName()+" placed=true origin=library base="+p.getProperty("base"));
            }catch(Throwable e){left++;log.log("lightroom_pending_failed",what+" "+e);}
        }
        return left;
    }}
}

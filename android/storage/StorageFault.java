package io.github.englandlobster.lutcamera;

import java.io.File;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A failed file access, told apart by place (camera body or memory card) and
 * reason. The body's app storage is a RAM disk of about 1 MB on some models;
 * when it is full the card and its photos are fine. The place comes from the
 * paths in the messages: open failures carry one, a failed write does not, so
 * the writers add it with at(). Without a path the user is told that the two
 * cannot be told apart. Pure Java. */
final class StorageFault {
    enum Place {BODY,CARD,UNKNOWN}
    /** LOCKED: a read-only file system; REFUSED: access denied, reason unknown. */
    enum Why {FULL,LOCKED,REFUSED}
    /** Less than this is less than a cluster or two on a large card. */
    private static final long NOTHING_LEFT=262144;
    private static final Pattern PATH=Pattern.compile("(?:^|[\\s\\[(:'\"=])(/[^\\s\\])'\",:]+)");
    final Place place;
    final Why why;
    private StorageFault(Place place,Why why){this.place=place;this.why=why;}

    /** Null when nothing in the cause chain is a full or unwritable storage. */
    static StorageFault of(Throwable error){
        Why why=null;boolean body=false,card=false;int depth=0;
        for(Throwable e=error;e!=null&&depth<12;e=e.getCause(),depth++){
            String text=e.getMessage();if(text==null)continue;
            Why found=why(text);
            if(found!=null&&(why==null||found.ordinal()<why.ordinal()))why=found;
            for(Matcher m=PATH.matcher(text);m.find();){
                String path=m.group(1)+"/";
                // Resolved paths start with /android on the camera (/android/storage/sdcard0).
                if(path.startsWith("/android/"))path=path.substring(8);
                if(path.startsWith("/data/"))body=true;
                else if(path.startsWith("/sdcard/")||path.startsWith("/mnt/sdcard/")||path.startsWith("/storage/"))card=true;
            }
        }
        return why==null?null:new StorageFault(body==card?Place.UNKNOWN:body?Place.BODY:Place.CARD,why);
    }
    /** API 10 reports "path (No space left on device)", later releases "write failed: ENOSPC (...)". */
    private static Why why(String text){
        return text.contains("ENOSPC")||text.contains("No space left on device")?Why.FULL
            :text.contains("EROFS")||text.contains("Read-only file system")?Why.LOCKED
            :text.contains("EACCES")||text.contains("Permission denied")?Why.REFUSED:null;
    }
    /** The same failure with the file or folder it was about, when its message names none. */
    static IOException at(File where,IOException error){
        StorageFault fault=of(error);
        return fault==null||fault.place!=Place.UNKNOWN?error:new IOException(error.getMessage()+" ["+where.getPath()+"]",error);
    }
    /** mkdir and createNewFile can fail without a reason. Adds the one the file
     * system shows at that moment; otherwise only the message. */
    static IOException refused(File where,String message){
        File dir=where;while(dir!=null&&!dir.isDirectory())dir=dir.getParentFile();
        String reason=dir==null?null:dir.getTotalSpace()>0&&dir.getUsableSpace()<NOTHING_LEFT?"No space left on device"
            :!dir.canWrite()?"Permission denied":null;
        return new IOException(reason==null?message:message+" ("+reason+") ["+where.getPath()+"]");
    }

    String title(){
        if(place==Place.BODY)return why==Why.FULL?I18n.t("相机机身内部空间不足"):I18n.t("相机机身内部存储写不进去");
        if(place==Place.CARD)return why==Why.FULL?I18n.t("存储卡满了"):why==Why.LOCKED?I18n.t("存储卡被写保护了"):I18n.t("存储卡拒绝读写");
        return why==Why.FULL?I18n.t("存储空间不足"):I18n.t("有文件写不进去");
    }
    String reason(){
        if(place==Place.BODY)return I18n.t("应用要在机身里存一个小文件，没有存成。\n这和存储卡无关，照片不受影响。");
        if(place==Place.CARD)return why==Why.FULL?I18n.t("存储卡没有剩余空间了，已有的照片不受影响。")
            :why==Why.LOCKED?I18n.t("相机只能读这张卡，不能写。"):I18n.t("可能是存储卡的写保护开关打开了。");
        return I18n.t("分不清是机身内部存储还是存储卡的问题，\n已有的照片不受影响。");
    }
    String action(){
        if(place==Place.BODY)return why==Why.FULL?I18n.t("请退出应用，关机再开机后重试。\n还不行，就删除一个不用的相机应用。"):I18n.t("请退出应用，关机再开机后重试。");
        if(place==Place.CARD)return why==Why.FULL?I18n.t("请删掉一些照片，或换一张卡后重试。"):I18n.t("请检查卡侧面的写保护开关，再重新插卡。\n还不行，请换一张卡试试。");
        return why==Why.FULL?I18n.t("请看存储卡还有没有空间；有空间的话，\n关机再开机后重试。"):I18n.t("请检查存储卡的写保护开关，\n再关机开机后重试。");
    }
    /** For notices of one line, which cut what does not fit 640 px: place and action only. */
    String line(){
        if(place==Place.BODY)return why==Why.FULL?I18n.t("相机机身内部空间不足，不是存储卡的问题。请关机再开机后重试。")
            :I18n.t("相机机身内部写不进去，不是存储卡的问题。请关机再开机后重试。");
        if(place==Place.CARD)return why==Why.FULL?I18n.t("存储卡满了。请删掉一些照片，或换一张卡后重试。")
            :why==Why.LOCKED?I18n.t("存储卡被写保护了。请检查卡侧面的写保护开关，再重新插卡。")
            :I18n.t("存储卡拒绝读写。请检查卡侧面的写保护开关，再重新插卡。");
        return why==Why.FULL?I18n.t("空间不足，分不清是机身还是存储卡。请看卡有没有空间，再关机重开。")
            :I18n.t("写不进去，分不清是机身还是存储卡。请检查写保护开关，再关机重开。");
    }
}

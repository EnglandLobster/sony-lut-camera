package io.github.englandlobster.lutcamera;
import java.io.*;
import java.util.Properties;

/** Which storage failed and why. "--real FULL|LOCKED DIR" checks a folder that
 * really is full or read-only (API 10 emulator, tmpfs and vfat). */
public final class StorageFaultTest {
    private static final String BODY="/data/data/io.github.englandlobster.lutcamera/cache";
    private static void check(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    private static String kind(Throwable e){StorageFault f=StorageFault.of(e);return f==null?"none":f.place+" "+f.why;}
    private static void same(String expected,Throwable e){check(expected.equals(kind(e)),expected+" but "+kind(e)+": "+e);}
    public static void main(String[] args)throws Exception{
        if(args.length==3&&args[0].equals("--real")){real(args[1],new File(args[2]));return;}
        String full="write failed: ENOSPC (No space left on device)";
        // Android 2.3 and 4.1 wording, each kind of path the cameras use.
        same("BODY FULL",new IOException(BODY+"/MAP.TMP (No space left on device)"));
        same("BODY FULL",new IOException("/android/data/data/app/files/A: open failed: ENOSPC (No space left on device)"));
        for(String card:new String[]{"/sdcard","/mnt/sdcard","/storage/sdcard0","/android/storage/sdcard0","/android/mnt/sdcard"}){
            same("CARD FULL",new IOException(card+"/SONYLUT/LIBRARY/CHOICE.TMP (No space left on device)"));
            same("CARD LOCKED",new IOException(card+"/SONYLUT: open failed: EROFS (Read-only file system)"));
            same("CARD REFUSED",new IOException(card+"/SONYLUT/A.DAT (Permission denied)"));
        }
        // An app folder on the card is on the card.
        same("CARD FULL",new IOException("/mnt/sdcard/Android/data/app/A (No space left on device)"));
        same("UNKNOWN FULL",new IOException(full));
        same("UNKNOWN FULL",new IOException("copy "+BODY+"/A to /mnt/sdcard/A: "+full));
        same("UNKNOWN LOCKED",new IOException("CAPTURE.LOCK (Read-only file system)"));
        same("none",new IOException("/mnt/sdcard/LUTS/A.CUB (No such file or directory)"));
        same("none",new IOException((String)null));
        // Cause chain: path and reason may be on different levels.
        same("CARD FULL",new RuntimeException("open /mnt/sdcard/A",new IOException(full)));
        // Writers add the place once, and only to storage failures.
        File cache=new File(BODY),card=new File("/mnt/sdcard/SONYLUT");
        same("BODY FULL",StorageFault.at(cache,new IOException(full)));
        IOException known=StorageFault.at(card,new IOException(full));
        same("CARD FULL",known);check(StorageFault.at(cache,known)==known,"first place kept");
        IOException other=new IOException("cube size");check(StorageFault.at(card,other)==other,"other failures untouched");
        IOException changed=new LibraryChangedException("gone");check(StorageFault.at(card,changed)==changed,"changed card untouched");
        // A folder that takes files gives no reason.
        File temp=File.createTempFile("fault","",args.length>0?new File(args[0]):null);
        try{
            check(StorageFault.refused(new File(temp.getParentFile(),"A/B"),"no").getMessage().equals("no"),"no invented reason");
        }finally{temp.delete();}
        // A device that is always full: the message has no path until the writer adds it.
        File always=new File("/dev/full");
        if(always.exists())try{Properties p=new Properties();p.setProperty("a","b");LutLibrary.writeProperties(always,p);check(false,"/dev/full took data");}
        catch(IOException e){check(StorageFault.of(e).why==StorageFault.Why.FULL&&e.getMessage().contains("/dev/full"),"full device: "+e);}
        // createNewFile names no file either (a folder that takes no files; not when run as root).
        File closed=new File(temp.getPath()+".D");
        if(closed.mkdir())try{
            if(closed.setWritable(false)&&!closed.canWrite())try{LutLibrary.createNote(closed,"NOTE.TXT","a");check(false,"closed folder took a file");}
            catch(IOException e){check(StorageFault.of(e).why==StorageFault.Why.REFUSED&&e.getMessage().contains(closed.getName()),"closed folder: "+e);}
        }finally{closed.setWritable(true);closed.delete();}
        // Every text exists in both languages, blames the right storage and fits its page.
        String[] names={BODY+"/A","/mnt/sdcard/A","A"};String[] reasons={"ENOSPC","EROFS","EACCES"};
        for(int language=0;language<2;language++)try{
            I18n.use(I18n.CHOICES[language]);
            for(int n=0;n<3;n++)for(String reason:reasons){
                StorageFault f=StorageFault.of(new IOException(names[n]+" "+reason));
                String all=f.title()+"\n"+f.reason()+"\n\n"+f.action();
                check(all.split("\n").length<=6&&!all.contains("/")&&!all.contains("E"+"NOSPC"),"page: "+all);
                if(I18n.english())for(int i=0;i<all.length();i++)check(all.charAt(i)<0x3000,"English: "+all);
                check(f.line().indexOf('\n')<0&&f.line().length()<=(I18n.english()?80:36),"one line of 584 px: "+f.line());
                if(!I18n.english())check((n==2)==f.line().contains("分不清")&&(n==1)==!f.line().contains("机身"),"line: "+f.line());
                if(!I18n.english()){
                    check((n==2)==all.contains("分不清"),"says when unsure: "+all);
                    if(n==0)check(all.contains("和存储卡无关")&&!all.contains("写保护"),"body: "+all);
                    if(n==1)check(!all.contains("机身"),"card: "+all);
                }
            }
        }finally{I18n.use(I18n.CHOICES[0]);}
        System.out.println("PASS storage faults: body, card and unknown; full, read-only and refused; both languages");
    }
    /** Every write the app makes there must name this place and reason. */
    private static void real(String why,File dir)throws Exception{
        String expected=(dir.getPath().startsWith("/data/")?"BODY ":"CARD ")+why;
        try{Properties p=new Properties();p.setProperty("a",new String(new char[200000]).replace('\0','x'));LutLibrary.writeProperties(new File(dir,"P.TMP"),p);check(false,"written");}
        catch(IOException e){System.out.println("write: "+e.getMessage());same(expected,e);}
        try{LutLibrary.createNote(dir,"NOTE.TXT",new String(new char[200000]).replace('\0','x'));check(false,"note written");}
        catch(IOException e){System.out.println("note: "+e.getMessage());same(expected,e);}
        finally{new File(dir,"P.TMP").delete();new File(dir,"NOTE.TXT").delete();}
        try{LutLibrary.ensureDirectory(new File(dir,"NEWDIR"));System.out.println("folder: created");new File(dir,"NEWDIR").delete();}
        catch(IOException e){System.out.println("folder: "+e.getMessage()+" -> "+kind(e));check(StorageFault.of(e)==null||kind(e).startsWith(expected.substring(0,4)),"folder place");}
        System.out.println("PASS_REAL_STORAGE "+expected);
    }
}

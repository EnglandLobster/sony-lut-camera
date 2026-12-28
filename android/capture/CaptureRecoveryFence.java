package io.github.englandlobster.lutcamera;

import java.io.*;
import java.nio.channels.FileLock;
import java.util.UUID;

/** Cross-process ownership fence: the library opens no camera while a capture
 * session may still hold it. Its owner clears it after cleanup, and a different
 * kernel boot does. So does the end of the owner's process: nothing is left that
 * could clear it, and switching the camera off is often only a suspend that keeps
 * the boot id, so until v0.12.4-beta.3 such a record locked the user out until
 * the battery came out. What the camera was still writing gets OWNER_GONE_MS. */
final class CaptureRecoveryFence {
    private final File file,lockFile;
    private final String boot,owner;
    /** From the first look that finds the owner's process gone until the record
     * is dropped: the camera itself finishes a photo it already has. */
    static final long OWNER_GONE_MS=8000;
    /** Where process states are read; tests substitute a directory. */
    private final File proc;
    private static String goneOwner;private static long goneSince;
    private volatile String cleared="";
    CaptureRecoveryFence(File directory,String boot,String owner)throws IOException{this(directory,boot,owner,new File("/proc"));}
    CaptureRecoveryFence(File directory,String boot,String owner,File proc)throws IOException{
        if(boot==null||!boot.matches("[a-fA-F0-9-]{36}")||owner==null||!owner.matches("[a-zA-Z0-9-]{1,80}"))throw new IOException("capture recovery identity unavailable");
        file=new File(directory,"CAPTURE.PENDING");lockFile=new File(directory,"CAPTURE.LOCK");this.boot=boot;this.owner=owner;this.proc=proc;
    }
    static CaptureRecoveryFence local(File directory)throws IOException{
        BufferedReader in=new BufferedReader(new FileReader("/proc/sys/kernel/random/boot_id"));String boot;
        try{boot=in.readLine();}finally{in.close();}
        return new CaptureRecoveryFence(directory,boot,owner(new File("/proc"),"self"));
    }
    /** An owner name carrying its process id and start time (ids are reused).
     * The record keeps the two lines every released version reads. */
    static String owner(File proc,String process){
        String id=UUID.randomUUID().toString(),stat=stat(proc,process);
        return stat==null?id:id+"-p"+stat;
    }
    /** "pid-starttime" of a live process, or null. The name in brackets may hold spaces. */
    private static String stat(File proc,String process){
        try{
            BufferedReader in=new BufferedReader(new FileReader(new File(new File(proc,process),"stat")));String line;
            try{line=in.readLine();}finally{in.close();}
            int open=line==null?-1:line.indexOf(" ("),close=line==null?-1:line.lastIndexOf(") ");
            if(open<1||close<open)return null;
            String[] fields=line.substring(close+2).split(" "); // from field 3, the state
            if(fields.length<20||fields[0].equals("Z")||fields[0].equals("X"))return null;
            String value=line.substring(0,open)+"-"+fields[19];
            return value.matches("[0-9]{1,10}-[0-9]{1,20}")?value:null;
        }catch(IOException gone){return null;}
    }
    /** True only for a record that names its process, and that process has ended. */
    private boolean gone(String recorded){
        int at=recorded.lastIndexOf("-p");if(at<0)return false;
        String process=recorded.substring(at+2);if(!process.matches("[0-9]+-[0-9]+"))return false;
        // An unreadable /proc says nothing about the owner.
        return stat(proc,"self")!=null&&!process.equals(stat(proc,process.substring(0,process.indexOf('-'))));
    }
    private String[] read()throws IOException{
        if(!file.exists())return null;
        BufferedReader in=new BufferedReader(new FileReader(file));
        try{String a=in.readLine(),b=in.readLine();
            if(a==null||!a.matches("[a-fA-F0-9-]{36}")||b==null||!b.matches("[a-zA-Z0-9-]{1,80}")||in.readLine()!=null)throw new IOException("capture recovery record damaged");
            return new String[]{a,b};
        }finally{in.close();}
    }
    synchronized boolean blocked()throws IOException{return blocked(System.nanoTime()/1000000);}
    synchronized boolean blocked(long now)throws IOException{
        RandomAccessFile lock=new RandomAccessFile(lockFile,"rw");FileLock held=null;
        try{held=lock.getChannel().lock();String[] state;
            try{state=read();}
            catch(IOException damaged){
                // Cannot tell whose: held for this boot, and no longer than that.
                write(boot,"unreadable-record");return true;
            }
            if(state==null||!boot.equals(state[0]))return false;
            if(!gone(state[1])){synchronized(CaptureRecoveryFence.class){goneOwner=null;}return true;}
            synchronized(CaptureRecoveryFence.class){
                if(!state[1].equals(goneOwner)){goneOwner=state[1];goneSince=now;return true;}
                if(now-goneSince<OWNER_GONE_MS)return true;
                goneOwner=null;
            }
            if(!file.delete())throw new IOException("cannot clear capture recovery ownership");
            String last=snapshot(file.getParentFile());cleared=last;
            try{snapshot("state=released; owner process ended without cleanup\nlast observation:\n"+last);}catch(IOException ignored){}
            return false;
        }finally{try{if(held!=null)held.release();}finally{lock.close();}}
    }
    /** The last blocked() call dropped the record of an ended process: its last
     * wait state, else empty. */
    String cleared(){return cleared;}
    /** One line for the journal: whether the owner still runs, and what it last waited for. */
    String describe(){
        String[] state=null;try{state=read();}catch(IOException e){return "record=unreadable";}
        if(state==null)return "record=none";
        String last=snapshot(file.getParentFile()).replace('\n',' ');
        return "record=held owner_process="+(state[1].indexOf("-p")<0?"unknown":gone(state[1])?"ended":"running")
            +" same_boot="+boot.equals(state[0])+" last={"+(last.length()>600?last.substring(0,600):last)+"}";
    }
    private void write(String boot,String owner)throws IOException{
        File temp=new File(file.getParentFile(),"CAPTURE.NEW");FileOutputStream out=new FileOutputStream(temp);
        try{out.write((boot+"\n"+owner+"\n").getBytes("UTF-8"));out.getFD().sync();}finally{out.close();}
        if(!temp.renameTo(file))throw new IOException("cannot persist capture recovery ownership");
    }
    synchronized void acquire()throws IOException{
        RandomAccessFile lock=new RandomAccessFile(lockFile,"rw");FileLock held=null;
        try{held=lock.getChannel().lock();String[] state=read();
            if(state!=null&&boot.equals(state[0])){if(owner.equals(state[1]))return;throw new IOException("previous capture still owns the camera");}
            write(boot,owner);
            // A new session must not export the previous session's wait state.
            try{snapshot("state=owned; store session started");}catch(IOException ignored){}
        }catch(IOException e){throw StorageFault.at(file,e);
        }finally{try{if(held!=null)held.release();}finally{lock.close();}}
    }
    synchronized void released()throws IOException{
        RandomAccessFile lock=new RandomAccessFile(lockFile,"rw");FileLock held=null;
        try{held=lock.getChannel().lock();String[] state=read();if(state!=null&&boot.equals(state[0])&&owner.equals(state[1])){
            if(!file.delete())throw new IOException("cannot clear capture recovery ownership");
            try{snapshot("state=released; native cleanup completed\nlast observation:\n"+snapshot(file.getParentFile()));}catch(IOException ignored){}
        }}
        finally{try{if(held!=null)held.release();}finally{lock.close();}}
    }
    // Private storage only: the watchdog must not wait on the camera's SD service.
    void snapshot(String detail)throws IOException{
        if(detail.length()>6000)detail=detail.substring(0,6000);
        FileOutputStream out=new FileOutputStream(new File(file.getParentFile(),"CAPTURE.WAIT"));
        try{out.write(("boot="+boot+" owner="+owner+"\n"+detail).getBytes("UTF-8"));}finally{out.close();}
    }
    static String snapshot(File directory){
        try{FileInputStream in=new FileInputStream(new File(directory,"CAPTURE.WAIT"));
            try{byte[] b=new byte[8192];int n=in.read(b);return n>0?new String(b,0,n,"UTF-8"):"none";}finally{in.close();}
        }catch(IOException e){return "none";}
    }
}

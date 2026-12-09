package io.github.englandlobster.lutcamera;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/** "Capture entry in progress": written before the library starts the
 * capture screen, removed when capture closed cleanly or returned normally.
 * Still there at the next open: that entry hung, crashed or lost power before
 * it could close, so 打开时直接拍摄 stays in the LUT library once.
 * The SD copy is the one that counts: a battery pull restores /data from the
 * last standby backup, which predates the marker. Small open-write-close
 * files only, so standby's /data backup never meets an open file. */
final class CaptureEntryGuard {
    private final File primary,fallback;
    CaptureEntryGuard(File primary,File fallback){this.primary=primary;this.fallback=fallback;}
    /** True when one copy was written and synced. */
    boolean mark(String state,String lutId,long now){
        String line="state="+state+" lut="+(lutId==null?"":lutId)+" at="+now+"\n";
        boolean written=write(primary,line);
        if(!written)written=write(fallback,line);else if(fallback!=null&&fallback.exists())fallback.delete();
        return written;
    }
    /** The marker line, or null when no entry is outstanding. */
    String read(){
        for(File file:new File[]{primary,fallback}){
            if(file==null||!file.exists())continue;
            try{return text(file).trim();}catch(IOException unreadable){return "state=unreadable";}
        }
        return null;
    }
    /** The state word of a marker line ("entering", "interrupted", …). */
    static String state(String line){
        if(line==null)return null;
        for(String part:line.split(" "))if(part.startsWith("state="))return part.substring(6).length()==0?"unknown":part.substring(6);
        return "unknown";
    }
    /** True when no copy is left. */
    boolean clear(){
        boolean clean=true;
        for(File file:new File[]{primary,fallback})if(file!=null&&file.exists()&&!file.delete())clean=false;
        return clean;
    }
    private static boolean write(File file,String line){
        if(file==null)return false;
        FileOutputStream out=null;
        try{
            File parent=file.getParentFile();if(parent!=null&&!parent.isDirectory()&&!parent.mkdirs())return false;
            out=new FileOutputStream(file,false);out.write(line.getBytes("UTF-8"));out.flush();out.getFD().sync();
            out.close();out=null;return true;
        }catch(IOException e){return false;}
        finally{if(out!=null)try{out.close();}catch(IOException ignored){}}
    }
    private static String text(File file)throws IOException{
        FileInputStream in=new FileInputStream(file);
        try{byte[] data=new byte[(int)Math.min(file.length(),512)];int n=0,r;while(n<data.length&&(r=in.read(data,n,data.length-n))>0)n+=r;return new String(data,0,n,"UTF-8");}
        finally{in.close();}
    }
}

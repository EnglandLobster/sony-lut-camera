package io.github.englandlobster.lutcamera;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;

/** IMPORTED.DAT: the scan index that lets "import all" skip unchanged files. */
public final class LutScanIndexTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static final long TIME=1700000000000L;
    private static File write(File f,String text,long time)throws Exception{
        OutputStream out=new FileOutputStream(f);try{out.write(text.getBytes("UTF-8"));}finally{out.close();}
        require(f.setLastModified(time),"set mtime "+f);return f;
    }
    private static void write(File f,String text)throws Exception{OutputStream out=new FileOutputStream(f);try{out.write(text.getBytes("UTF-8"));}finally{out.close();}}
    private static String read(File f)throws Exception{
        ByteArrayOutputStream b=new ByteArrayOutputStream();InputStream in=new FileInputStream(f);
        try{byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1)b.write(buf,0,n);}finally{in.close();}return b.toString("UTF-8");
    }
    private static String sha(File f)throws Exception{return LutLibrary.hex(MessageDigest.getInstance("SHA-256").digest(read(f).getBytes("UTF-8")));}
    private static final List<String> seen=new ArrayList<String>();
    private static final LutLibrary.Verifier VALID=new LutLibrary.Verifier(){public int inspect(File file,String contentId){seen.add(contentId);return 33;}};
    private static LutLibrary.Entry importAndNote(LutLibrary library,File source)throws Exception{
        LutLibrary.Entry entry=library.importFile(source,null,"custom",VALID).entry;library.noteImported(source,entry.id);return entry;
    }
    public static void main(String[] args)throws Exception{
        File parent=args.length>0?new File(args[0]):new File(System.getProperty("java.io.tmpdir"));
        File base=new File(parent,"lut-scan-index-"+System.nanoTime());require(base.mkdirs(),"test directory");
        try{
            File luts=new File(base,"LUTS"),lut=new File(base,"LUT"),root=new File(base,"LIBRARY");luts.mkdir();lut.mkdir();
            File index=new File(root,"IMPORTED.DAT"),indexTemp=new File(root,"IMPORTED.TMP");
            LutLibrary library=new LutLibrary(root);
            File a=write(new File(luts,"A.CUB"),"TITLE \"Alpha\"\nLUT_3D_SIZE 33\n# aaaa\n",TIME);

            // The verifier is handed the digest of the staged bytes: the entry id.
            require(library.findImported(a)==null,"no row before the first import");
            LutLibrary.Entry alpha=importAndNote(library,a);
            require(seen.size()==1&&alpha.id.equals(seen.get(0))&&alpha.id.equals(sha(a)),"verifier receives the content id");
            require(library.findImported(a)!=null&&library.findImported(a).id.equals(alpha.id),"unchanged file is skipped");
            require(index.isFile()&&!indexTemp.exists(),"index committed as IMPORTED.DAT");
            require(new LutLibrary(root).findImported(a)!=null,"index survives a new library instance");
            require(library.entries().size()==1,"index file is not a library entry");

            // Each part of the fingerprint matters.
            File other=write(new File(lut,"A.CUB"),"TITLE \"Other\"\nLUT_3D_SIZE 33\n# bbbb\n",TIME);
            require(other.length()==a.length()&&library.findImported(other)==null,"same name in LUT/ is a different source");
            write(a,"TITLE \"Alpha\"\nLUT_3D_SIZE 33\n# aaaa longer\n",TIME);
            require(library.findImported(a)==null,"length change is imported again");
            write(a,"TITLE \"Alpha\"\nLUT_3D_SIZE 33\n# aaaa\n",TIME+10000);
            require(library.findImported(a)==null,"mtime change is imported again");
            require(a.setLastModified(TIME)&&library.findImported(a)!=null,"restored fingerprint matches again");
            // Known limit, handled by importing the single file (LibraryActivity):
            // same name, length and mtime with different bytes is trusted.
            write(a,"TITLE \"Alpha\"\nLUT_3D_SIZE 33\n# cccc\n",TIME);
            require(library.findImported(a)!=null,"name+length+mtime is the whole fingerprint");
            write(a,"TITLE \"Alpha\"\nLUT_3D_SIZE 33\n# aaaa\n",TIME);

            // A removed entry is imported again, and the row is refreshed.
            library.remove(alpha.id);
            require(library.findImported(a)==null,"removed entry is not reported as installed");
            LutLibrary.Imported again=library.importFile(a,null,"custom",VALID);library.noteImported(a,again.entry.id);
            require(again.added&&library.findImported(a)!=null,"re-import restores the entry and its row");

            // Invalid ids are never recorded.
            File c=write(new File(luts,"C.CUB"),"LUT_3D_SIZE 33\n# c\n",TIME);
            library.noteImported(c,null);library.noteImported(c,"../escape");library.noteImported(c,alpha.id.toUpperCase(Locale.US));
            require(library.findImported(c)==null&&!read(index).contains("C.CUB"),"invalid id rejected");

            // Damaged or partial indexes fall back to a full import.
            String[] damaged={"\\u12 broken escape\n","LUTS/A.CUB=36\n","LUTS/A.CUB="+a.length()+":"+TIME+"\n",
                "LUTS/A.CUB=x:"+TIME+":"+alpha.id+"\n","LUTS/A.CUB="+a.length()+":"+TIME+":"+alpha.id.substring(0,40)+"\n",
                "LUTS/A.CUB="+a.length()+":"+TIME+":"+alpha.id.replace(alpha.id.charAt(0),alpha.id.charAt(0)=='0'?'1':'0')+"\n",
                "\u0000\u0001garbage"};
            for(String text:damaged){write(index,text);require(new LutLibrary(root).findImported(a)==null,"damaged index ignored: "+text.trim());}
            LutLibrary fresh=new LutLibrary(root);fresh.noteImported(a,alpha.id);
            require(new LutLibrary(root).findImported(a)!=null,"a damaged index is rewritten by the next import");

            // A save cut between delete and rename leaves only the complete temp file.
            String committed=read(index);require(index.delete(),"simulate interrupted save");write(indexTemp,committed);
            LutLibrary recovered=new LutLibrary(root);
            require(recovered.findImported(a)!=null,"IMPORTED.TMP used when IMPORTED.DAT is missing");
            importAndNote(recovered,c);
            require(index.isFile()&&!indexTemp.exists()&&recovered.findImported(c)!=null,"next save commits IMPORTED.DAT again");

            // Prune drops rows for files no longer scanned, never library entries.
            int entries=recovered.entries().size();
            recovered.pruneScanIndex(Collections.singletonList(a));
            require(recovered.findImported(c)==null&&recovered.findImported(a)!=null,"row for a vanished source pruned");
            require(new LutLibrary(root).findImported(c)==null&&!read(index).contains("C.CUB"),"prune persisted");
            require(recovered.entries().size()==entries,"pruning keeps imported entries");
            recovered.pruneScanIndex(new ArrayList<File>());
            require(recovered.findImported(a)==null&&recovered.entries().size()==entries,"empty scan clears hints only");
            System.out.println("PASS LUT scan index: skip unchanged, length/mtime/folder fingerprint, removal, invalid ids, damaged index, interrupted save, prune, content id reuse");
        }finally{delete(base);}
    }
    private static void delete(File f){File[] children=f.listFiles();if(children!=null)for(File child:children)delete(child);f.delete();}
}

package io.github.englandlobster.lutcamera;

import java.io.*;
import java.util.*;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;
import java.util.zip.CRC32;

/** Small photo receipts: the graded JPEG, plus the original when one was
 * saved. Never renames, overwrites or deletes DCIM photos itself; a receipt
 * whose graded photo is gone (deleted in Sony playback, on a computer or by
 * PhotoDelete) is dropped when the history is listed. */
final class PhotoCatalog {
    static final class Pair {
        final String id,lut;final int grid;final long time,displayMs,readyMs;final File graded;
        /** Null when the original was not saved. */
        final File original;
        Pair(String id,String lut,int grid,long time,long displayMs,long readyMs,File original,File graded){
            this.id=id;this.lut=lut;this.grid=grid;this.time=time;this.displayMs=displayMs;this.readyMs=readyMs;this.original=original;this.graded=graded;
        }
    }
    /** Compiled once; String.matches compiles a pattern on every call. Reading
     * the index of 192 receipts took 0.7 s on the A6300 2.01 (2026-11-22). */
    private static final java.util.regex.Pattern RECEIPT=java.util.regex.Pattern.compile("P[0-9A-F]{7}\\.JSN"),
        PHOTO=java.util.regex.Pattern.compile("[A-Z0-9_]{1,8}\\.JPG");
    private final File root,dcim;
    PhotoCatalog(File root,File sd)throws IOException {this.root=root;dcim=new File(sd,"DCIM").getCanonicalFile();
        // Sony FuFsys reports an empty directory as an enumeration error.
        LutLibrary.directoryNote(root,"FORMAT.INI","format=1\ncontent=LUT Camera photo-pair receipts; photographs remain in DCIM\n");
    }
    private File photo(String path)throws IOException {File f=new File(path).getCanonicalFile();if(!f.getPath().startsWith(dcim.getPath()+File.separator)||!PHOTO.matcher(f.getName()).matches())throw new IOException(I18n.t("照片路径无效"));return f;}
    synchronized Pair save(File original,File graded,String lut,int grid,long displayMs,long readyMs)throws IOException {
        return save(original,graded,lut,grid,displayMs,readyMs,System.currentTimeMillis());
    }
    synchronized Pair save(File original,File graded,String lut,int grid,long displayMs,long readyMs,long capturedAt)throws IOException {
        graded=photo(graded.getPath());
        if(original!=null){original=photo(original.getPath());if(original.equals(graded))throw new IOException(I18n.t("原片与成片必须独立保存"));}
        long time=capturedAt;String id="P"+UUID.randomUUID().toString().replace("-","").substring(0,7).toUpperCase(Locale.US);
        Properties p=new Properties();if(original!=null)p.setProperty("original",original.getPath());p.setProperty("graded",graded.getPath());p.setProperty("lut",lut);
        p.setProperty("grid",Integer.toString(grid));p.setProperty("time",Long.toString(time));p.setProperty("display",Long.toString(displayMs));p.setProperty("ready",Long.toString(readyMs));
        File temp=new File(root,id+".TMP"),dest=new File(root,id+".JSN");
        if(temp.exists()||dest.exists())throw new IOException(I18n.t("照片记录文件重名，请重试"));
        try{LutLibrary.writeProperties(temp,p);if(!temp.renameTo(dest))throw new IOException(I18n.t("照片记录保存失败"));}finally{temp.delete();}
        Pair pair=new Pair(id+".JSN",lut,grid,time,displayMs,readyMs,original,graded);
        // The receipt is saved; a failed journal line only costs one parse.
        try{appendJournal(pair);}catch(IOException e){}
        return pair;
    }
    static final String JOURNAL="INDEX.LOG";
    /** Journal lines before list() folds them into INDEX.CAC. */
    static final int COMPACT_AT=50;
    /** One appended line per saved receipt, so the index stays current without
     * rewriting it during capture. A torn line fails its checksum and the
     * receipt is parsed instead. */
    private void appendJournal(Pair pair)throws IOException {
        String body="1|"+pair.grid+"|"+pair.time+"|"+pair.displayMs+"|"+pair.readyMs+"|"+(pair.original==null?"":pair.original.getPath())+"|"+pair.graded.getPath()+"|"+pair.lut;
        Properties p=new Properties();p.setProperty(pair.id,checksum(body)+"|"+body);
        OutputStream out=new FileOutputStream(new File(root,JOURNAL),true);
        try{p.store(out,null);out.flush();}finally{out.close();}
    }
    private static String checksum(String body)throws IOException {
        java.util.zip.CRC32 crc=new java.util.zip.CRC32();crc.update(body.getBytes("UTF-8"));
        return Long.toHexString(crc.getValue());
    }
    private Map<String,Pair> readJournal(){
        Map<String,Pair> out=new HashMap<String,Pair>();File f=new File(root,JOURNAL);if(!f.isFile())return out;
        Properties p;try{p=LutLibrary.readProperties(f);}catch(Exception e){return out;}
        for(String id:p.stringPropertyNames()){
            try{if(!RECEIPT.matcher(id).matches())continue;
                String value=p.getProperty(id);int bar=value.indexOf('|');if(bar<0)continue;
                String body=value.substring(bar+1);if(!value.substring(0,bar).equals(checksum(body)))continue;
                String[] v=body.split("\\|",8);if(v.length!=8||!v[0].equals("1"))continue;
                out.put(id,new Pair(id,v[7],Integer.parseInt(v[1]),Long.parseLong(v[2]),Long.parseLong(v[3]),Long.parseLong(v[4]),
                    v[5].length()==0?null:cachedPhoto(v[5]),cachedPhoto(v[6])));
            }catch(Exception e){/* this receipt is parsed instead */}
        }
        return out;
    }
    /** Receipts dropped by the last list() because their graded photo is gone. */
    int pruned;
    /** Timing of the last list(), for the gallery log. */
    String timing="";
    static final String CACHE="INDEX.CAC";
    static final int CACHE_MAGIC=0x534c5032; // SLP2
    /** Receipts are the record; INDEX.CAC is a derived copy of the parsed
     * receipts so opening the gallery reads one file instead of one per photo
     * (about 45 ms each on the A6300). Missing, stale or corrupt: rebuilt. */
    synchronized List<Pair> list()throws IOException {pruned=0;long t0=System.currentTimeMillis();
        File[] files=root.listFiles();if(files==null)throw new IOException(I18n.t("无法读取照片记录"));
        long t1=System.currentTimeMillis();
        Map<String,Pair> cached=new HashMap<String,Pair>();
        boolean upgradeCache=readCache(cached);
        int indexed=cached.size();
        Map<String,Pair> journal=readJournal();cached.putAll(journal);
        boolean journalFile=new File(root,JOURNAL).exists();long t2=System.currentTimeMillis(),parseMs=0;
        // Only trust a missing photo when DCIM itself is readable; an unmounted
        // or failing card must never cost the user their history.
        boolean dcimReadable=dcim.isDirectory()&&dcim.list()!=null;
        Map<String,Set<String>> folders=new HashMap<String,Set<String>>();
        List<Pair> pairs=new ArrayList<Pair>();Map<String,Pair> keep=new HashMap<String,Pair>();int parsed=0;
        for(File file:files){String name=file.getName();if(!RECEIPT.matcher(name).matches())continue;
            Pair pair=cached.get(name);
            if(pair==null){long b=System.currentTimeMillis();pair=parse(file);parsed++;parseMs+=System.currentTimeMillis()-b;}
            keep.put(name,pair);
            if(!exists(folders,pair.graded)){keep.remove(name);if(dcimReadable&&file.delete())pruned++;continue;}
            if(pair.original!=null&&!exists(folders,pair.original))
                pair=new Pair(pair.id,pair.lut,pair.grid,pair.time,pair.displayMs,pair.readyMs,null,pair.graded);
            pairs.add(pair);
        }
        long t3=System.currentTimeMillis();boolean wrote=false;
        // Stale entries (receipts deleted since) are harmless: only listed
        // receipts are shown. Rewrite when it saves later work.
        if(upgradeCache||parsed>0||journal.size()>=COMPACT_AT||cached.size()-keep.size()>=COMPACT_AT||(journalFile&&journal.isEmpty())){
            try{writeCache(keep);wrote=true;new File(root,JOURNAL).delete();}catch(IOException e){new File(root,CACHE).delete();}
        }
        Collections.sort(pairs,new Comparator<Pair>(){public int compare(Pair a,Pair b){return b.graded.getPath().compareTo(a.graded.getPath());}});
        timing="receipts="+keep.size()+" indexed="+indexed+" journal="+journal.size()+" parsed="+parsed+" list_ms="+(t1-t0)+" cache_ms="+(t2-t1)
            +" parse_ms="+parseMs+" check_ms="+(t3-t2-parseMs)+" folders="+folders.size()+" write_ms="+(System.currentTimeMillis()-t3)+" cache_written="+wrote;
        return pairs;
    }
    private Pair parse(File file)throws IOException {
        Properties p=LutLibrary.readProperties(file);
        try{return new Pair(file.getName(),p.getProperty("lut","LUT"),Integer.parseInt(p.getProperty("grid")),Long.parseLong(p.getProperty("time")),
            Long.parseLong(p.getProperty("display")),Long.parseLong(p.getProperty("ready")),
            p.getProperty("original")==null?null:photo(p.getProperty("original")),photo(p.getProperty("graded")));}
        catch(RuntimeException e){throw new IOException(I18n.f("照片记录损坏：%s",file.getName()));}
    }
    /** One directory listing per DCF folder instead of a stat per photo. A
     * folder that cannot be listed (FuFsys also reports an empty directory as
     * an error) falls back to checking each file. */
    private static boolean exists(Map<String,Set<String>> folders,File f){
        String dir=f.getParent();
        if(!folders.containsKey(dir)){String[] list=new File(dir).list();
            folders.put(dir,list==null?null:new HashSet<String>(Arrays.asList(list)));}
        Set<String> names=folders.get(dir);
        return names==null?f.isFile():names.contains(f.getName());
    }
    /** Returns true when a successfully decoded version 1 cache can be upgraded. */
    private boolean readCache(Map<String,Pair> out){
        File file=new File(root,CACHE);
        if(!file.isFile())return false;
        try{
            CheckedInputStream checked=new CheckedInputStream(new BufferedInputStream(new FileInputStream(file)),new CRC32());
            DataInputStream in=new DataInputStream(checked);
            try{
                if(in.readInt()==CACHE_MAGIC){
                    if(!dcim.getPath().equals(in.readUTF()))return false;
                    int count=in.readInt();
                    // Even with empty paths and names, each record needs 34 bytes.
                    if(count<0||count>file.length()/34)throw new IOException("invalid cache count");
                    for(int i=0;i<count;++i){
                        String id=in.readUTF();
                        if(!RECEIPT.matcher(id).matches()||out.containsKey(id))throw new IOException("invalid cache id");
                        int grid=in.readInt();
                        long time=in.readLong(),display=in.readLong(),ready=in.readLong();
                        String original=in.readUTF();
                        File graded=cachedPhoto(in.readUTF());
                        String lut=in.readUTF();
                        out.put(id,new Pair(id,lut,grid,time,display,ready,
                            original.length()==0?null:cachedPhoto(original),graded));
                    }
                    int checksum=(int)checked.getChecksum().getValue();
                    if(checksum!=in.readInt()||in.read()!=-1)throw new IOException("invalid cache checksum");
                    return false;
                }
            }finally{in.close();}
            Properties p=LutLibrary.readProperties(file);
            if(!"1".equals(p.getProperty("format"))||!dcim.getPath().equals(p.getProperty("dcim")))return false;
            int count=Integer.parseInt(p.getProperty("count"));
            for(int i=0;i<count;++i){
                String k=i+".";
                String id=p.getProperty(k+"id"),original=p.getProperty(k+"original");
                if(id==null||!RECEIPT.matcher(id).matches())throw new IOException("invalid cache id");
                out.put(id,new Pair(id,p.getProperty(k+"lut","LUT"),Integer.parseInt(p.getProperty(k+"grid")),
                    Long.parseLong(p.getProperty(k+"time")),Long.parseLong(p.getProperty(k+"display")),
                    Long.parseLong(p.getProperty(k+"ready")),original==null?null:cachedPhoto(original),
                    cachedPhoto(p.getProperty(k+"graded"))));
            }
            return true;
        }catch(Exception error){out.clear();return false;}
    }
    /** Cached paths were canonical when written; check the boundary without
     * re-resolving every path component. */
    private File cachedPhoto(String path)throws IOException {
        File f=new File(path);
        if(!path.startsWith(dcim.getPath()+File.separator)||path.contains("/../")||!PHOTO.matcher(f.getName()).matches())throw new IOException(I18n.t("照片路径无效"));
        return f;
    }
    private void writeCache(Map<String,Pair> pairs)throws IOException {
        File temp=new File(root,"INDEX.TMP"),dest=new File(root,CACHE);
        try{
            CheckedOutputStream checked=new CheckedOutputStream(new BufferedOutputStream(new FileOutputStream(temp)),new CRC32());
            DataOutputStream out=new DataOutputStream(checked);
            try{
                out.writeInt(CACHE_MAGIC);
                out.writeUTF(dcim.getPath());
                out.writeInt(pairs.size());
                for(Pair pair:pairs.values()){
                    out.writeUTF(pair.id);
                    out.writeInt(pair.grid);
                    out.writeLong(pair.time);
                    out.writeLong(pair.displayMs);
                    out.writeLong(pair.readyMs);
                    out.writeUTF(pair.original==null?"":pair.original.getPath());
                    out.writeUTF(pair.graded.getPath());
                    out.writeUTF(pair.lut);
                }
                out.writeInt((int)checked.getChecksum().getValue());
            }finally{out.close();}
            if(dest.exists()&&!dest.delete())throw new IOException("cache replace failed");
            if(!temp.renameTo(dest))throw new IOException("cache rename failed");
        }finally{temp.delete();}
    }
    /** Drops one receipt after its photos were deleted. */
    synchronized void remove(Pair pair)throws IOException {
        if(!RECEIPT.matcher(pair.id).matches())throw new IOException(I18n.t("照片记录无效"));
        File f=new File(root,pair.id);if(f.exists()&&!f.delete())throw new IOException(I18n.t("照片记录删除失败"));
    }
}

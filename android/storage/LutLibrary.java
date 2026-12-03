package io.github.englandlobster.lutcamera;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;

/** Immutable, content-addressed imports. An entry is published only after
 * the exact staged bytes pass the same parser used by the capture engine.
 * Uses uppercase DOS 8.3 paths for Sony SD storage. ENTRY.DAT is the commit
 * marker: incomplete imports never appear in the library. */
final class LutLibrary {
    /** contentId is the SHA-256 importFile just computed over the staged
     * bytes, so the verifier need not read and hash the file again. */
    interface Verifier { int inspect(File file,String contentId) throws Exception; }
    static final long MAX_BYTES=64L*1024*1024;
    static final class Entry {
        final String id,name,source; final int size; final File file;
        Entry(String id,String name,String source,int size,File file){this.id=id;this.name=name;this.source=source;this.size=size;this.file=file;}
    }
    static final class Imported {
        final Entry entry; final boolean added;
        Imported(Entry entry,boolean added){this.entry=entry;this.added=added;}
    }
    private final File root;
    /** One scan per change: every entry read is a few card operations (19
     * LUTs took ~0.7 s on the A6300), and opening the library used to scan
     * once per built-in LUT. This instance's own writes clear it. */
    private List<Entry> snapshot;
    /** Entry directory -> its file names (null: unlistable, so stat each file),
     * read with the snapshot: one listing replaces five checks per LUT. */
    private Map<File,Set<String>> listing;
    private static final java.util.regex.Pattern RETIRABLE=java.util.regex.Pattern.compile("L[0-9A-F]{7}");
    private void changed(){snapshot=null;listing=null;}
    private Map<File,Set<String>> listing()throws IOException {
        if(listing==null){
            File[] dirs=root.listFiles();if(dirs==null)throw new IOException("无法读取 LUT 库");
            Map<File,Set<String>> found=new LinkedHashMap<File,Set<String>>();
            // Children of the canonical root: no per-entry canonicalisation.
            for(File dir:dirs)if(RETIRABLE.matcher(dir.getName()).matches()){String[] names=dir.list();found.put(dir,names==null?null:new HashSet<String>(Arrays.asList(names)));}
            listing=found;
        }
        return listing;
    }
    private static boolean has(Set<String> names,File dir,String name){return names==null?new File(dir,name).isFile():names.contains(name);}
    /** FORMAT.INI is created once per card and never rewritten, so it names
     * this library on this card. Its fingerprint is taken when the library
     * opens; a format or another card gives a different one. New cards get a
     * random id line, so their notes differ in content too. The time is
     * compared within FAT's 2 s step: a card file system may keep finer
     * times in memory than it stores, and a re-read must not look like a new
     * card. */
    static final class Identity {
        final long modified;final String content;
        Identity(long modified,String content){this.modified=modified;this.content=content;}
        boolean same(Identity other){return other!=null&&content.equals(other.content)&&Math.abs(modified-other.modified)<=2000;}
        @Override public String toString(){return modified+":"+content;}
    }
    private final Identity identity;
    static final String FORMAT_NOTE="FORMAT.INI";
    LutLibrary(File root)throws IOException {
        this.root=root.getCanonicalFile();
        directoryNote(this.root,FORMAT_NOTE,"format=1\ncontent=LUT Camera managed LUTs\nid="+UUID.randomUUID().toString().replace("-","")+"\n");
        identity=identity(new File(this.root,FORMAT_NOTE));
        if(identity==null)throw new IOException("无法初始化存储目录");
    }
    /** Time plus "length:sha256-prefix" of a small note; null when it is
     * missing or unreadable. */
    static Identity identity(File note){
        if(!note.isFile())return null;
        long length=note.length(),modified=note.lastModified();
        if(length<=0||length>4096)return new Identity(modified,Long.toString(length));
        try{
            byte[] bytes=new byte[(int)length];InputStream in=new FileInputStream(note);
            try{int read=0;while(read<bytes.length){int n=in.read(bytes,read,bytes.length-read);if(n<0)break;read+=n;}if(read!=bytes.length)return null;}finally{in.close();}
            return new Identity(modified,length+":"+hex(MessageDigest.getInstance("SHA-256").digest(bytes)).substring(0,16));
        }catch(Exception e){return null;}
    }
    /** Cheap check (stats and one read of a ~100 byte note) that the card
     * still holds the library this instance opened. False after the card was
     * formatted or replaced: the cached entries and choice no longer apply. */
    boolean current(){return root.isDirectory()&&identity.same(identity(new File(root,FORMAT_NOTE)));}
    /** Writers call this first; it never creates the root again. */
    void verify()throws LibraryChangedException {if(!current())throw new LibraryChangedException(root.isDirectory()?"FORMAT.INI changed":"library folder missing");}
    File root(){return root;}
    static void ensureDirectory(File dir)throws IOException {if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("无法创建存储目录");}
    static void directoryNote(File dir,String name,String text)throws IOException {
        ensureDirectory(dir);File file=new File(dir,name);if(file.exists())return;
        if(!file.createNewFile())throw new IOException("无法初始化存储目录");
        OutputStream out=new FileOutputStream(file);try{out.write(text.getBytes("UTF-8"));out.flush();}finally{out.close();}
    }
    static String label(String text){
        if(text==null)return "未命名 LUT";
        String clean=text.replaceAll("[\\p{Cntrl}]"," ").trim();
        if(clean.length()==0)return "未命名 LUT";
        return clean.length()>80?clean.substring(0,80):clean;
    }
    static boolean cubeFile(File f){String n=f.getName().toLowerCase(Locale.US);return f.isFile()&&(n.endsWith(".cube")||n.endsWith(".cub"));}
    static List<File> scanImports(File sd)throws IOException{
        File root=sd.getCanonicalFile();ensureDirectory(new File(root,"LUTS"));
        File[] folders=root.listFiles();if(folders==null)throw new IOException("无法读取 SD 卡 LUT 文件夹");
        Set<String> seen=new HashSet<String>();List<File> found=new ArrayList<File>();
        for(File folder:folders)if(folder.getName().equalsIgnoreCase("LUTS")||folder.getName().equalsIgnoreCase("LUT")){
            File real=folder.getCanonicalFile();
            if(!root.equals(real.getParentFile())||!real.isDirectory()||!seen.add(real.getPath()))continue;
            found.addAll(scan(real));
        }
        Collections.sort(found,new Comparator<File>(){public int compare(File a,File b){return a.getName().compareToIgnoreCase(b.getName());}});
        return found;
    }
    static List<File> scan(File folder)throws IOException {
        ensureDirectory(folder);File[] files=folder.listFiles();
        // Sony FuFsys returns null for a valid, empty directory. A useful note
        // makes enumeration unambiguous; genuine IO errors still fail below.
        if(files==null){directoryNote(folder,"README.TXT","LUT Camera: copy 3D .cube / .cub files into this directory.\nSource files are preserved on import.\n");files=folder.listFiles();}
        if(files==null)throw new IOException("无法读取 SD 卡 LUTS 文件夹");
        List<File> result=new ArrayList<File>();File base=folder.getCanonicalFile();
        for(File file:files)if(cubeFile(file)&&base.equals(file.getCanonicalFile().getParentFile()))result.add(file);
        Collections.sort(result,new Comparator<File>(){public int compare(File a,File b){return a.getName().compareToIgnoreCase(b.getName());}});
        return result;
    }
    synchronized Imported importFile(File input,String displayName,String source,Verifier verifier)throws Exception {
        verify();
        if(!input.isFile()||input.length()==0||input.length()>MAX_BYTES)throw new IOException("文件为空或超过 64 MB");
        File stage=new File(root,shortId());if(!stage.mkdir())throw new IOException("无法创建 LUT 导入目录");
        boolean committed=false;
        try{
            File cube=new File(stage,"TABLE.CUB");MessageDigest digest=MessageDigest.getInstance("SHA-256");
            InputStream in=new FileInputStream(input);try{
                OutputStream out=new FileOutputStream(cube);try{
                    byte[] buffer=new byte[262144];long total=0;int n;
                    while((n=in.read(buffer))!=-1){total+=n;if(total>MAX_BYTES)throw new IOException("文件超过 64 MB");out.write(buffer,0,n);digest.update(buffer,0,n);}
                    out.flush();
                }finally{out.close();}
            }finally{in.close();}
            String id=hex(digest.digest());Entry existing=find(id);
            if(existing!=null){
                // Earlier versions stored exporter boilerplate as the name;
                // re-importing the same file corrects it without rewriting ENTRY.DAT.
                if(displayName==null&&genericTitle(existing.name)){String better=unique(title(cube,input.getName()),input.getName(),id);if(!genericTitle(better))existing=rename(existing,better);}
                return new Imported(existing,false);
            }
            int size=verifier.inspect(cube,id);if(size<2||size>65)throw new IOException("不支持的 3D LUT 阶数");
            String name=displayName==null?unique(title(cube,input.getName()),input.getName(),id):label(displayName);
            Properties p=new Properties();p.setProperty("id",id);p.setProperty("name",name);p.setProperty("source",label(source));p.setProperty("size",Integer.toString(size));
            File pending=new File(stage,"ENTRY.TMP");writeProperties(pending,p);
            if(!pending.renameTo(new File(stage,"ENTRY.DAT")))throw new IOException("导入未完成：无法保存 LUT");
            committed=true;return new Imported(new Entry(id,name,label(source),size,cube),true);
        }finally{changed();if(!committed)removeStage(stage);}
    }
    /** Exporter boilerplate such as DaVinci Resolve's "Generated by Resolve"
     * names the tool, not the look, so every LUT from that tool looked alike. */
    static boolean genericTitle(String text){
        String n=text==null?"":text.trim().toLowerCase(Locale.US);
        return n.length()==0||n.matches("(generated|created|exported|made|converted|saved)\\s+(by|with|from|in|using)\\b.*")
            ||n.matches("(untitled|no ?name|title|lut|3d ?lut|cube|3d lut file)");
    }
    private static String stem(String fileName){return fileName.replaceFirst("(?i)\\.(cube|cub)$","");}
    /** Different contents must not share a display name: append the file name, then a short digest. */
    private String unique(String name,String fileName,String id)throws IOException {
        if(!nameTaken(name,id))return name;
        String withFile=label(name+" · "+stem(fileName));if(!withFile.equalsIgnoreCase(name)&&!nameTaken(withFile,id))return withFile;
        return label(name+" · "+id.substring(0,6).toUpperCase(Locale.US));
    }
    private boolean nameTaken(String name,String id)throws IOException {for(Entry e:entries())if(!e.id.equals(id)&&e.name.equalsIgnoreCase(name))return true;return false;}
    /** NAME.DAT overrides the committed name. It is only ever created, never
     * replaced, so the rename has no window where the entry loses its name. */
    private static Entry rename(Entry entry,String name)throws IOException {
        File dir=entry.file.getParentFile(),dest=new File(dir,"NAME.DAT"),temp=new File(dir,"NAME.TMP");
        if(dest.exists())return entry;
        Properties p=new Properties();p.setProperty("name",name);
        try{writeProperties(temp,p);if(!temp.renameTo(dest))throw new IOException("无法更新 LUT 名称");}finally{temp.delete();}
        return new Entry(entry.id,name,entry.source,entry.size,entry.file);
    }
    private static String shortId(){return "L"+UUID.randomUUID().toString().replace("-","").substring(0,7).toUpperCase(Locale.US);}
    private static final class Choice {final long generation;final String id;final int slot;Choice(long g,String i,int s){generation=g;id=i;slot=s;}}
    private Choice choice()throws IOException {
        Choice latest=null;for(int i=0;i<2;i++){File f=new File(root,i==0?"LASTA.CFG":"LASTB.CFG");if(!f.isFile())continue;
            Properties p=readProperties(f);try{long g=Long.parseLong(p.getProperty("generation","-1"));String id=p.getProperty("id","");
                if(g>=0&&id.matches("[0-9a-f]{64}")&&(latest==null||g>latest.generation))latest=new Choice(g,id,i);
            }catch(NumberFormatException ignored){/* interrupted/corrupt slot; the other slot remains valid */}}
        return latest;
    }
    synchronized String selectedId()throws IOException {Choice c=choice();return c==null?null:c.id;}
    synchronized void select(String id)throws IOException {
        // A cached entry must not stand in for a card that was formatted or
        // replaced: CHOICE.TMP then failed with ENOENT (or named the old card's LUT).
        verify();
        if(find(id)==null)throw new IOException("选择的 LUT 不存在");Choice old=choice();
        if(old!=null&&old.id.equals(id))return;
        File next=new File(root,old==null||old.slot==1?"LASTA.CFG":"LASTB.CFG"),temp=new File(root,"CHOICE.TMP");
        Properties p=new Properties();p.setProperty("id",id);p.setProperty("generation",Long.toString(old==null?0:old.generation+1));
        try{writeProperties(temp,p);if(next.exists()&&!next.delete())throw new IOException("无法保存当前 LUT");
            if(!temp.renameTo(next))throw new IOException("无法保存当前 LUT");}finally{temp.delete();}
    }
    // ---- Scan index: a persistent hint from a scanned source file to the
    // entry a full import produced for it, kept in IMPORTED.DAT in the
    // library root. importFile stays the only authority (content SHA-256);
    // the index merely lets a rescan skip files whose name, length and
    // modification time all match a previous successful import, so adding
    // one new LUT no longer re-reads and re-hashes every file in LUTS.
    // A missing/corrupt index is treated as empty and only costs a full
    // import. A file replaced under the same name with the same length and
    // mtime (FAT keeps 2 s) would be skipped; importing that one file on
    // its own bypasses the index (LibraryActivity.importFiles).
    private Properties scanIndex;
    static String sourceKey(File f){
        File parent=f.getParentFile();
        return (parent==null?"":parent.getName())+"/"+f.getName();
    }
    private Properties scanIndex(){
        if(scanIndex!=null)return scanIndex;
        Properties loaded=new Properties();
        // A save interrupted between delete and rename leaves only IMPORTED.TMP.
        File file=new File(root,"IMPORTED.DAT");if(!file.isFile())file=new File(root,"IMPORTED.TMP");
        if(file.isFile())try{loaded=readProperties(file);}catch(Exception e){loaded=new Properties();}
        scanIndex=loaded;return loaded;
    }
    private void saveScanIndex()throws IOException {
        File target=new File(root,"IMPORTED.DAT"),temp=new File(root,"IMPORTED.TMP");
        try{writeProperties(temp,scanIndex());if(target.exists()&&!target.delete())throw new IOException("无法保存导入索引");
            if(!temp.renameTo(target))throw new IOException("无法保存导入索引");}finally{temp.delete();}
    }
    /** The entry a previous import of this exact source file produced, or
     * null when the index has no matching row (or the entry is gone). The
     * fingerprint is name (via the key) + length + lastModified; any
     * mismatch or error falls back to a full import by returning null. */
    synchronized Entry findImported(File input){
        try{
            String value=scanIndex().getProperty(sourceKey(input));if(value==null)return null;
            String[] parts=value.split(":");if(parts.length!=3)return null;
            if(Long.parseLong(parts[0])!=input.length()||Long.parseLong(parts[1])!=input.lastModified())return null;
            return find(parts[2]);
        }catch(Exception e){return null;}
    }
    synchronized void noteImported(File input,String entryId)throws IOException {
        if(entryId==null||!entryId.matches("[0-9a-f]{64}"))return;
        verify();
        scanIndex().setProperty(sourceKey(input),input.length()+":"+input.lastModified()+":"+entryId);
        saveScanIndex();
    }
    /** Drops index rows for source files a fresh scan no longer sees.
     * Only the hint rows go away; imported library entries are kept, as
     * with every other path (imports are preserved). */
    synchronized void pruneScanIndex(List<File> live)throws IOException {
        Set<String> keys=new HashSet<String>();for(File f:live)keys.add(sourceKey(f));
        verify();
        Properties p=scanIndex();boolean dirty=false;
        for(String key:p.stringPropertyNames())if(!keys.contains(key)){p.remove(key);dirty=true;}
        if(dirty)saveScanIndex();
    }
    synchronized Entry find(String id)throws IOException {
        if(id==null||!id.matches("[0-9a-f]{64}"))return null;
        for(Entry entry:entries())if(entry.id.equals(id))return entry;return null;
    }
    /** The entry in this directory when it holds this LUT, else a full find. */
    synchronized Entry find(String id,String directory)throws IOException {
        if(directory!=null&&id!=null){Entry entry=read(new File(directory));if(entry!=null&&entry.id.equals(id))return entry;}
        return find(id);
    }
    private static boolean retiredSample(String id) {
        return "06ceaf85781931e6e1d54007d148435a367a579375aeb2de3f881daca9abc743".equals(id)
            || "a3ea0238d24b77daa43745137696aa81dffe3f1d5b44e9cb87f4e1c5d85e7f6a".equals(id);
    }
    /** Retire only the two former mathematical samples, including on upgrades.
     * Rename the commit marker first so interrupted cleanup cannot expose a
     * partial entry; retain the retirement marker until cleanup can be retried. */
    synchronized void retireBuiltinSamples(File builtinCache)throws IOException {
        changed();
        // Startup maintenance reads the card afresh; the scan is then shared by
        // purgeDeleted() and the entries that follow. An interrupted retirement
        // left RETIRED.DAT instead of ENTRY.DAT, so it is not an entry.
        Set<File> retire=new LinkedHashSet<File>();
        for(Entry entry:entries())if(retiredSample(entry.id))retire.add(entry.file.getParentFile());
        for(Map.Entry<File,Set<String>> dir:listing().entrySet())
            if(has(dir.getValue(),dir.getKey(),"RETIRED.DAT")&&retiredSample(readProperties(new File(dir.getKey(),"RETIRED.DAT")).getProperty("id")))retire.add(dir.getKey());
        for(File dir:retire){
            changed();
            if(!root.equals(dir.getParentFile()))continue;
            File marker=new File(dir,"RETIRED.DAT"),meta=new File(dir,"ENTRY.DAT");
            if(!marker.isFile()&&!meta.renameTo(marker))throw new IOException("无法移除旧示例 LUT");
            File[] files=dir.listFiles();if(files==null)throw new IOException("无法清理旧示例 LUT");
            for(File file:files)if(!file.equals(marker)&&!file.delete())throw new IOException("无法清理旧示例 LUT");
            if(!marker.delete()||!dir.delete())throw new IOException("无法清理旧示例 LUT");
        }
        for(String name:new String[]{"COLOR33.CUB","IDENT33.CUB"}){
            File file=new File(builtinCache,name);
            if(file.exists()&&!file.delete())throw new IOException("无法清理旧示例 LUT 源缓存");
        }
    }
    /** Removes one managed entry and its derived caches. ENTRY.DAT is renamed
     * to DELETE.DAT first, so an interrupted delete never exposes a partial
     * LUT; purgeDeleted() retries the cleanup. Import sources are untouched. */
    synchronized void remove(String id)throws IOException {
        verify();
        Entry entry=find(id);if(entry==null)throw new IOException("要删除的 LUT 不存在");
        File dir=entry.file.getParentFile();changed();
        if(!new File(dir,"ENTRY.DAT").renameTo(new File(dir,"DELETE.DAT")))throw new IOException("无法删除 LUT");
        clearMarked(dir,"DELETE.DAT");
    }
    /** Finishes deletes interrupted by power loss or a busy card. */
    synchronized void purgeDeleted()throws IOException {
        List<File> marked=new ArrayList<File>();
        for(Map.Entry<File,Set<String>> dir:listing().entrySet())if(has(dir.getValue(),dir.getKey(),"DELETE.DAT"))marked.add(dir.getKey());
        for(File dir:marked){changed();if(root.equals(dir.getParentFile()))clearMarked(dir,"DELETE.DAT");}
    }
    private static void clearMarked(File dir,String markerName)throws IOException {
        File marker=new File(dir,markerName);File[] files=dir.listFiles();if(files==null)throw new IOException("无法删除 LUT");
        for(File file:files)if(!file.equals(marker)&&!file.delete())throw new IOException("无法删除 LUT 文件");
        if(!marker.delete()||!dir.delete())throw new IOException("无法删除 LUT 目录");
    }
    private Entry read(File directory)throws IOException {
        directory=directory.getCanonicalFile();
        if(!RETIRABLE.matcher(directory.getName()).matches()||!root.equals(directory.getParentFile()))return null;
        return read(directory,null);
    }
    /** names: the directory's listing, or null to check each file. */
    private Entry read(File directory,Set<String> names)throws IOException {
        File meta=new File(directory,"ENTRY.DAT"),cube=new File(directory,"TABLE.CUB");
        if(!has(names,directory,"ENTRY.DAT")||!has(names,directory,"TABLE.CUB"))return null;
        Properties p=readProperties(meta);int size;
        try{size=Integer.parseInt(p.getProperty("size","0"));}catch(NumberFormatException e){throw new IOException("LUT 索引损坏");}
        String id=p.getProperty("id","");if(!id.matches("[0-9a-f]{64}")||size<2||size>65)throw new IOException("LUT 索引损坏");
        String name=label(p.getProperty("name"));File override=new File(directory,"NAME.DAT");
        if(has(names,directory,"NAME.DAT"))try{String renamed=readProperties(override).getProperty("name");if(renamed!=null&&renamed.trim().length()>0)name=label(renamed);}catch(IOException ignored){/* keep the committed name */}
        return new Entry(id,name,label(p.getProperty("source")),size,cube);
    }
    synchronized List<Entry> entries()throws IOException {
        if(snapshot==null){
            List<Entry> entries=new ArrayList<Entry>();
            for(Map.Entry<File,Set<String>> dir:listing().entrySet()){Entry entry=read(dir.getKey(),dir.getValue());if(entry!=null)entries.add(entry);}
            Collections.sort(entries,new Comparator<Entry>(){public int compare(Entry a,Entry b){return a.name.compareToIgnoreCase(b.name);}});
            snapshot=entries;
        }
        return new ArrayList<Entry>(snapshot);
    }
    private static String title(File file,String fallback)throws IOException {
        BufferedReader reader=new BufferedReader(new InputStreamReader(new FileInputStream(file),"UTF-8"));
        try{for(int i=0;i<64;i++){String line=reader.readLine();if(line==null)break;line=line.replace("\ufeff","").trim();
            if(line.startsWith("TITLE ")||line.startsWith("TITLE\t")){String name=line.substring(5).trim();if(name.startsWith("\"")&&name.lastIndexOf('"')>0)name=name.substring(1,name.lastIndexOf('"'));if(genericTitle(name))break;return label(name);}
        }}finally{reader.close();}
        return label(stem(fallback));
    }
    static Properties readProperties(File file)throws IOException {Properties p=new Properties();InputStream in=new BufferedInputStream(new FileInputStream(file),8192);try{p.load(in);}finally{in.close();}return p;}
    static void writeProperties(File file,Properties p)throws IOException {OutputStream out=new FileOutputStream(file);try{p.store(out,null);out.flush();}finally{out.close();}}
    static String hex(byte[] bytes){StringBuilder s=new StringBuilder();for(byte b:bytes)s.append(String.format(Locale.US,"%02x",b&255));return s.toString();}
    private static void removeStage(File stage){if(!stage.exists())return;File[] files=stage.listFiles();if(files!=null)for(File f:files)f.delete();stage.delete();}
}

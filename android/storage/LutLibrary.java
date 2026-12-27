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
            File[] dirs=root.listFiles();if(dirs==null)throw new IOException(I18n.t("无法读取 LUT 库"));
            Map<File,Set<String>> found=new LinkedHashMap<File,Set<String>>();
            // Children of the canonical root: no per-entry canonicalisation.
            for(File dir:dirs)if(RETIRABLE.matcher(dir.getName()).matches()){String[] names=dir.list();found.put(dir,names==null?null:new HashSet<String>(Arrays.asList(names)));}
            listing=found;
        }
        return listing;
    }
    private static boolean has(Set<String> names,File dir,String name){return names==null?new File(dir,name).isFile():names.contains(name);}
    /** FORMAT.INI is created once per card with a random id line; the id
     * names this library on this card. Sony FuFsys may report a jittering
     * time or a short/empty read right after the note is written (小叶 A7R
     * II, first open), so notes with an id compare by id only and an
     * unreadable note is retried briefly instead of being taken for another
     * card.
     *
     * Notes from versions before the id get one appended on open. Until the
     * append is visible to every reader, the same card can be seen either
     * way: without the id line (the old length/content, the old time) or
     * with it. Both views are this card (A7R II fw 4.01, card from
     * beta.6: the opening library read the upgraded note against the legacy
     * view it kept and reported "存储卡已更换或格式化" on first open). So the
     * note's base, its text without id lines, is kept beside the ids:
     *  - ids on both sides: same card when they share an id (two instances
     *    upgrading at once leave two id lines; either matches);
     *  - the opened view without an id, the note with one: same card when
     *    the bases match (this or another instance upgraded it);
     *  - the note without an id, the opened view upgraded by this instance:
     *    same card when the base matches and the time is the one seen
     *    before or after the append, within FAT's 2 s step; another old card
     *    with the same text has another time;
     *  - the note without an id, the opened view created with one: another
     *    card (a never-upgraded old card);
     *  - no ids anywhere (the card refused the append): base and time. */
    static final class Identity {
        /** Valid id lines in note order. */
        final List<String> ids;
        /** "sha=" prefix of the text without id lines, CR and blank lines. */
        final String base;
        final long modified;
        /** Times of the legacy note this instance upgraded (before and after
         * the append); null when it did not upgrade one. */
        final long[] upgradedFrom;
        Identity(List<String> ids,String base,long modified,long[] upgradedFrom){this.ids=Collections.unmodifiableList(new ArrayList<String>(ids));this.base=base;this.modified=modified;this.upgradedFrom=upgradedFrom;}
        boolean id(){return !ids.isEmpty();}
        /** this: the identity the library opened with; now: a fresh read. */
        boolean same(Identity now){
            if(now==null)return false;
            if(id()&&now.id()){for(String i:now.ids)if(ids.contains(i))return true;return false;}
            if(!base.equals(now.base))return false;
            if(now.id())return true;
            if(!id())return near(modified,now.modified);
            if(upgradedFrom==null)return false;
            for(long t:upgradedFrom)if(near(t,now.modified))return true;
            return near(modified,now.modified);
        }
        private static boolean near(long a,long b){return Math.abs(a-b)<=2000;}
        @Override public String toString(){
            StringBuilder s=new StringBuilder();
            for(String i:ids)s.append("id=").append(i.substring(0,8)).append(',');
            s.append(base).append('@').append(modified);
            if(upgradedFrom!=null)s.append(" upgraded@").append(upgradedFrom[0]).append('/').append(upgradedFrom[1]);
            return s.toString();
        }
    }
    enum Check { SAME, CHANGED, MISSING, UNREADABLE }
    /** The card's view of the note: its bytes and time. Tests replace it to
     * play FuFsys (stale length after an append, moved times, short reads). */
    interface NoteReader { byte[] read(File note) throws IOException; long modified(File note); }
    interface Sleeper { void sleep(long ms); }
    static final NoteReader FILES=new NoteReader(){
        public byte[] read(File note)throws IOException{
            long length=note.length();
            if(length<=0||length>4096)throw new IOException("note length "+length);
            byte[] bytes=new byte[(int)length];InputStream in=new FileInputStream(note);
            try{int read=0;while(read<bytes.length){int n=in.read(bytes,read,bytes.length-read);if(n<0)break;read+=n;}
                if(read!=bytes.length)throw new IOException("short note read "+read+"/"+length);}
            finally{in.close();}
            return bytes;
        }
        public long modified(File note){return note.lastModified();}
    };
    static final Sleeper THREAD_SLEEP=new Sleeper(){public void sleep(long ms){try{Thread.sleep(ms);}catch(InterruptedException e){Thread.currentThread().interrupt();}}};
    /** Short, bounded: at most ~160 ms in total, also on the UI thread. */
    static final long[] RETRY_MS={0,40,120};
    static NoteReader reader=FILES;
    static Sleeper sleeper=THREAD_SLEEP;
    private static final java.util.regex.Pattern ID_LINE=java.util.regex.Pattern.compile("^id=([0-9a-f]{32})$");
    static Identity identityOf(byte[] bytes,long modified){return identityOf(bytes,modified,null);}
    static Identity identityOf(byte[] bytes,long modified,long[] upgradedFrom){
        try{
            List<String> ids=new ArrayList<String>();StringBuilder rest=new StringBuilder();
            for(String line:new String(bytes,"UTF-8").split("\n")){
                line=line.trim();
                java.util.regex.Matcher m=ID_LINE.matcher(line);
                if(m.matches()){if(!ids.contains(m.group(1)))ids.add(m.group(1));continue;}
                // A partly visible id line is not part of the base either.
                if(line.length()==0||line.startsWith("id="))continue;
                rest.append(line).append('\n');
            }
            String base="sha="+hex(MessageDigest.getInstance("SHA-256").digest(rest.toString().getBytes("UTF-8"))).substring(0,16);
            return new Identity(ids,base,modified,upgradedFrom);
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    /** One read; null when missing, empty, oversized, short or unreadable. */
    static Identity identity(File note){
        if(!note.isFile())return null;
        try{return identityOf(reader.read(note),reader.modified(note));}catch(IOException e){return null;}
    }
    /** identity() with the short retry for transient FuFsys reads. */
    static Identity readIdentity(File note){
        Identity found=null;
        for(int i=0;i<RETRY_MS.length&&found==null;i++){if(RETRY_MS[i]>0)sleeper.sleep(RETRY_MS[i]);found=identity(note);}
        return found;
    }

    private final Identity identity;
    /** The last view check() compared, for diagnostics. */
    private volatile Identity seen;
    static final String FORMAT_NOTE="FORMAT.INI";
    private static String newId(){return UUID.randomUUID().toString().replace("-","");}
    LutLibrary(File root)throws IOException {
        this.root=root.getCanonicalFile();
        File note=new File(this.root,FORMAT_NOTE);
        String fresh="format=1\ncontent=LUT Camera managed LUTs\nid="+newId()+"\n";
        Identity found;
        // A note this instance just wrote is known: no read-back race.
        if(createNote(this.root,FORMAT_NOTE,fresh))found=identityOf(fresh.getBytes("UTF-8"),reader.modified(note));
        else{
            found=readIdentity(note);
            if(found!=null&&!found.id())found=addId(note,found);
        }
        if(found==null)throw new IOException(I18n.t("无法初始化存储目录"));
        identity=found;
    }
    /** Gives a note from before the id line one. The id written is known
     * without reading it back; the read-back only adds an id another
     * instance appended at the same time. Keeps the legacy identity if the
     * card refuses the write. */
    private static Identity addId(File note,Identity legacy){
        String id=newId();
        OutputStream out;byte[] line;
        try{
            byte[] before=reader.read(note);
            line=((before.length>0&&before[before.length-1]!='\n'?"\n":"")+"id="+id+"\n").getBytes("UTF-8");
            out=new FileOutputStream(note,true);
        }catch(IOException e){return legacy;}
        // From here the id may be on the card even if a later step fails.
        try{try{out.write(line);out.flush();}finally{out.close();}}catch(IOException e){/* attempted: keep the id below */}
        Identity after=readIdentity(note);
        List<String> ids=new ArrayList<String>();
        if(after!=null)ids.addAll(after.ids);
        if(!ids.contains(id))ids.add(id);
        long afterTime=after!=null?after.modified:reader.modified(note);
        return new Identity(ids,legacy.base,afterTime,new long[]{legacy.modified,afterTime});
    }
    /** SAME, CHANGED (another id: formatted or replaced), MISSING (no
     * library folder) or UNREADABLE (transient read failure after retries). */
    Check check(){
        Check result=Check.UNREADABLE;
        for(int i=0;i<RETRY_MS.length;i++){
            if(RETRY_MS[i]>0)sleeper.sleep(RETRY_MS[i]);
            if(!root.isDirectory()){result=Check.MISSING;seen=null;continue;}
            File note=new File(root,FORMAT_NOTE);
            Identity now=identity(note);
            if(now!=null){seen=now;return identity.same(now)?Check.SAME:Check.CHANGED;}
            result=note.exists()?Check.UNREADABLE:Check.MISSING;
        }
        return result;
    }
    /** What the library opened with and what the last check saw. */
    String evidence(){return "opened="+identity+" seen="+seen;}
    /** Cheap check (stats and one read of a ~100 byte note) that the card
     * still holds the library this instance opened. False after the card was
     * formatted or replaced, or while the note cannot be read at all. */
    boolean current(){return check()==Check.SAME;}
    /** True only for a real change (other id, library gone), never for a read
     * that failed: callers reopen the library on this. */
    boolean cardChanged(){Check c=check();return c==Check.CHANGED||c==Check.MISSING;}
    /** Writers call this first; it never creates the root again. */
    void verify()throws IOException {
        Check c=check();
        if(c==Check.SAME)return;
        if(c==Check.UNREADABLE)throw new IOException(I18n.t("暂时无法读取存储卡，请重试"));
        throw new LibraryChangedException(c==Check.CHANGED?"FORMAT.INI changed":"library folder missing");
    }
    File root(){return root;}
    static void ensureDirectory(File dir)throws IOException {if(!dir.isDirectory()&&!dir.mkdirs())throw StorageFault.refused(dir,I18n.t("无法创建存储目录"));}
    static void directoryNote(File dir,String name,String text)throws IOException {createNote(dir,name,text);}
    /** True when this call created the note with the given text. */
    static boolean createNote(File dir,String name,String text)throws IOException {
        ensureDirectory(dir);File file=new File(dir,name);if(file.exists())return false;
        // Another instance (the capture process) may create it at the same moment.
        // API 10 names no file when createNewFile meets a read-only card.
        try{
            if(!file.createNewFile()){if(file.exists())return false;throw StorageFault.refused(file,I18n.t("无法初始化存储目录"));}
            OutputStream out=new FileOutputStream(file);try{out.write(text.getBytes("UTF-8"));out.flush();}finally{out.close();}
        }catch(IOException e){throw StorageFault.at(file,e);}
        return true;
    }
    static String label(String text){
        if(text==null)return "未命名 LUT";
        String clean=text.replaceAll("[\\p{Cntrl}]"," ").trim();
        if(clean.length()==0)return "未命名 LUT";
        return clean.length()>80?clean.substring(0,80):clean;
    }
    /** What one scan of the card found. closed: .cube / .cub names the card
     * lists but Sony's file system will not open; folder: a LUTS or LUT folder
     * it will not open, as written on the card (null: none). On an exFAT card
     * FuFsys lists the written name and then opens only uppercase 8.3 names;
     * on FAT32 it lists the 8.3 alias, which opens (docs/SD_FILE_NAMES.md). */
    static final class CardScan {
        final List<File> files;final List<String> closed;final String folder;
        CardScan(List<File> files,List<String> closed,String folder){this.files=files;this.closed=closed;this.folder=folder;}
    }
    /** "._name" is the companion file macOS writes next to a copied file. */
    private static boolean cubeName(String name){String n=name.toLowerCase(Locale.US);return !n.startsWith("._")&&(n.endsWith(".cube")||n.endsWith(".cub"));}
    static boolean cubeFile(File f){return cubeName(f.getName())&&f.isFile();}
    private static boolean reachable(File f){return f.isFile()||f.isDirectory();}
    private static boolean lutFolder(File f){return f.getName().equalsIgnoreCase("LUTS")||f.getName().equalsIgnoreCase("LUT");}
    private static final Comparator<File> BY_NAME=new Comparator<File>(){public int compare(File a,File b){return a.getName().compareToIgnoreCase(b.getName());}};
    static List<File> scanImports(File sd)throws IOException{return scanCard(sd).files;}
    static CardScan scanCard(File sd)throws IOException{
        File root=sd.getCanonicalFile(),luts=new File(root,"LUTS");String refused=null;
        if(!luts.isDirectory()){
            // "Luts" on an exFAT card can be neither opened nor created again as LUTS.
            File[] before=root.listFiles();
            if(before!=null)for(File f:before)if(lutFolder(f)&&!reachable(f))refused=f.getName();
            if(refused==null)ensureDirectory(luts);
        }
        File[] folders=root.listFiles();if(folders==null)throw new IOException(I18n.t("无法读取 SD 卡 LUT 文件夹"));
        Set<String> seen=new HashSet<String>();List<File> found=new ArrayList<File>();List<String> closed=new ArrayList<String>();
        for(File folder:folders)if(lutFolder(folder)){
            if(!reachable(folder)){refused=folder.getName();continue;}
            File real=folder.getCanonicalFile();
            if(!root.equals(real.getParentFile())||!real.isDirectory()||!seen.add(real.getPath()))continue;
            found.addAll(scan(real,closed));
        }
        Collections.sort(found,BY_NAME);Collections.sort(closed,String.CASE_INSENSITIVE_ORDER);
        return new CardScan(found,closed,refused);
    }
    static List<File> scan(File folder)throws IOException {return scan(folder,new ArrayList<String>());}
    private static List<File> scan(File folder,List<String> closed)throws IOException {
        ensureDirectory(folder);File[] files=folder.listFiles();
        // Sony FuFsys returns null for a valid, empty directory. A useful note
        // makes enumeration unambiguous; genuine IO errors still fail below.
        if(files==null){directoryNote(folder,"README.TXT","LUT Camera: copy 3D .cube / .cub files into this directory.\nSource files are preserved on import.\n");files=folder.listFiles();}
        if(files==null)throw new IOException(I18n.t("无法读取 SD 卡 LUTS 文件夹"));
        List<File> result=new ArrayList<File>();List<String> refused=new ArrayList<String>();File base=folder.getCanonicalFile();
        for(File file:files){
            String name=file.getName();if(!cubeName(name))continue;
            if(!reachable(file)||name.indexOf('#')>=0&&!opens(file)){refused.add(name);continue;}
            if(file.isFile()&&base.equals(file.getCanonicalFile().getParentFile()))result.add(file);
        }
        // A card pulled during the scan refuses every name: that is not a naming problem.
        if(!refused.isEmpty()&&!folder.isDirectory())throw new IOException(I18n.t("无法读取 SD 卡 LUTS 文件夹"));
        closed.addAll(refused);Collections.sort(result,BY_NAME);
        return result;
    }
    /** FuFsys lists every non-ASCII character as '#'; such a name can pass
     * the existence check and still not open. */
    private static boolean opens(File file){try{new FileInputStream(file).close();return true;}catch(IOException e){return false;}}
    synchronized Imported importFile(File input,String displayName,String source,Verifier verifier)throws Exception {
        verify();
        if(!input.isFile()||input.length()==0||input.length()>MAX_BYTES)throw new IOException(I18n.t("文件为空或超过 64 MB"));
        File stage=new File(root,shortId());if(!stage.mkdir())throw StorageFault.refused(stage,I18n.t("无法创建 LUT 导入目录"));
        boolean committed=false;
        try{
            File cube=new File(stage,"TABLE.CUB");MessageDigest digest=MessageDigest.getInstance("SHA-256");
            InputStream in=new FileInputStream(input);try{
                OutputStream out=new FileOutputStream(cube);try{
                    byte[] buffer=new byte[262144];long total=0;int n;
                    while((n=in.read(buffer))!=-1){total+=n;if(total>MAX_BYTES)throw new IOException(I18n.t("文件超过 64 MB"));out.write(buffer,0,n);digest.update(buffer,0,n);}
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
            int size=verifier.inspect(cube,id);if(size<2||size>65)throw new IOException(I18n.t("不支持的 3D LUT 阶数"));
            String name=displayName==null?unique(title(cube,input.getName()),input.getName(),id):label(displayName);
            Properties p=new Properties();p.setProperty("id",id);p.setProperty("name",name);p.setProperty("source",label(source));p.setProperty("size",Integer.toString(size));
            File pending=new File(stage,"ENTRY.TMP");writeProperties(pending,p);
            if(!pending.renameTo(new File(stage,"ENTRY.DAT")))throw new IOException(I18n.t("导入未完成：无法保存 LUT"));
            committed=true;return new Imported(new Entry(id,name,label(source),size,cube),true);
        }catch(IOException e){throw StorageFault.at(stage,e);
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
        try{writeProperties(temp,p);if(!temp.renameTo(dest))throw new IOException(I18n.t("无法更新 LUT 名称"));}finally{temp.delete();}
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
        if(find(id)==null)throw new IOException(I18n.t("选择的 LUT 不存在"));Choice old=choice();
        if(old!=null&&old.id.equals(id))return;
        File next=new File(root,old==null||old.slot==1?"LASTA.CFG":"LASTB.CFG"),temp=new File(root,"CHOICE.TMP");
        Properties p=new Properties();p.setProperty("id",id);p.setProperty("generation",Long.toString(old==null?0:old.generation+1));
        try{writeProperties(temp,p);if(next.exists()&&!next.delete())throw new IOException(I18n.t("无法保存当前 LUT"));
            if(!temp.renameTo(next))throw new IOException(I18n.t("无法保存当前 LUT"));}finally{temp.delete();}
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
        try{writeProperties(temp,scanIndex());if(target.exists()&&!target.delete())throw new IOException(I18n.t("无法保存导入索引"));
            if(!temp.renameTo(target))throw new IOException(I18n.t("无法保存导入索引"));}finally{temp.delete();}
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
            if(!marker.isFile()&&!meta.renameTo(marker))throw new IOException(I18n.t("无法移除旧示例 LUT"));
            File[] files=dir.listFiles();if(files==null)throw new IOException(I18n.t("无法清理旧示例 LUT"));
            for(File file:files)if(!file.equals(marker)&&!file.delete())throw new IOException(I18n.t("无法清理旧示例 LUT"));
            if(!marker.delete()||!dir.delete())throw new IOException(I18n.t("无法清理旧示例 LUT"));
        }
        for(String name:new String[]{"COLOR33.CUB","IDENT33.CUB"}){
            File file=new File(builtinCache,name);
            if(file.exists()&&!file.delete())throw new IOException(I18n.t("无法清理旧示例 LUT 源缓存"));
        }
    }
    /** Removes one managed entry and its derived caches. ENTRY.DAT is renamed
     * to DELETE.DAT first, so an interrupted delete never exposes a partial
     * LUT; purgeDeleted() retries the cleanup. Import sources are untouched. */
    synchronized void remove(String id)throws IOException {
        verify();
        Entry entry=find(id);if(entry==null)throw new IOException(I18n.t("要删除的 LUT 不存在"));
        File dir=entry.file.getParentFile();changed();
        if(!new File(dir,"ENTRY.DAT").renameTo(new File(dir,"DELETE.DAT")))throw new IOException(I18n.t("无法删除 LUT"));
        clearMarked(dir,"DELETE.DAT");
    }
    /** Finishes deletes interrupted by power loss or a busy card. */
    synchronized void purgeDeleted()throws IOException {
        List<File> marked=new ArrayList<File>();
        for(Map.Entry<File,Set<String>> dir:listing().entrySet())if(has(dir.getValue(),dir.getKey(),"DELETE.DAT"))marked.add(dir.getKey());
        for(File dir:marked){changed();if(root.equals(dir.getParentFile()))clearMarked(dir,"DELETE.DAT");}
    }
    private static void clearMarked(File dir,String markerName)throws IOException {
        File marker=new File(dir,markerName);File[] files=dir.listFiles();if(files==null)throw new IOException(I18n.t("无法删除 LUT"));
        for(File file:files)if(!file.equals(marker)&&!file.delete())throw new IOException(I18n.t("无法删除 LUT 文件"));
        if(!marker.delete()||!dir.delete())throw new IOException(I18n.t("无法删除 LUT 目录"));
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
        try{size=Integer.parseInt(p.getProperty("size","0"));}catch(NumberFormatException e){throw new IOException(I18n.t("LUT 索引损坏"));}
        String id=p.getProperty("id","");if(!id.matches("[0-9a-f]{64}")||size<2||size>65)throw new IOException(I18n.t("LUT 索引损坏"));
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
    static void writeProperties(File file,Properties p)throws IOException {
        try{OutputStream out=new FileOutputStream(file);try{p.store(out,null);out.flush();}finally{out.close();}}
        catch(IOException e){throw StorageFault.at(file,e);}
    }
    static String hex(byte[] bytes){StringBuilder s=new StringBuilder();for(byte b:bytes)s.append(String.format(Locale.US,"%02x",b&255));return s.toString();}
    private static void removeStage(File stage){if(!stage.exists())return;File[] files=stage.listFiles();if(files!=null)for(File f:files)f.delete();stage.delete();}
}

package io.github.englandlobster.lutcamera;

import java.io.*;
import java.util.*;

/** LUT library groups (LutCategories) and the favourite / recent lists
 * (LutCollections: FAVS.DAT, RECENT.DAT). Java 7 / API10: runs on the host
 * and inside the API10 emulator, on the vfat /mnt/sdcard library as well. */
public final class LutCategoryTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static void write(File f,String text)throws Exception{OutputStream out=new FileOutputStream(f);try{out.write(text.getBytes("UTF-8"));}finally{out.close();}}
    private static void writeBytes(File f,byte[] data)throws Exception{OutputStream out=new FileOutputStream(f);try{out.write(data);}finally{out.close();}}
    private static void copy(File from,File to)throws Exception{
        ByteArrayOutputStream b=new ByteArrayOutputStream();InputStream in=new FileInputStream(from);
        try{byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1)b.write(buf,0,n);}finally{in.close();}writeBytes(to,b.toByteArray());
    }
    private static String id(int n){String hex=Integer.toHexString(n);StringBuilder s=new StringBuilder();while(s.length()+hex.length()<64)s.append('0');return s.append(hex).toString();}
    private static LutLibrary.Entry entry(int n,String name){return new LutLibrary.Entry(id(n),name,"test",33,new File("TABLE.CUB"));}
    private static List<String> names(List<LutLibrary.Entry> entries){List<String> out=new ArrayList<String>();for(LutLibrary.Entry e:entries)out.add(e.name);return out;}
    private static List<String> list(String... values){return Arrays.asList(values);}
    private static void delete(File f){File[] children=f.listFiles();if(children!=null)for(File c:children)delete(c);f.delete();}

    public static void main(String[] args)throws Exception{I18n.force("zh");
        builtinGroups();
        categories();
        File parent=args.length>0?new File(args[0]):new File(System.getProperty("java.io.tmpdir"));
        File base=new File(parent,"LC"+Long.toHexString(0x100000L|(System.nanoTime()&0xfffffL)).substring(1).toUpperCase(Locale.US));
        require(base.mkdirs(),"test directory "+base);
        try{
            collections(new File(base,"LIBRARY"));
            libraryCompatibility(base);
        }finally{delete(base);}
        System.out.println("PASS_LUT_CATEGORIES root="+parent);
    }

    /** CATALOG.JSN "group" values as BuiltinLuts reads them. */
    private static void builtinGroups()throws Exception{
        require(LutCategories.builtinGroup("胶片").equals("胶片")&&LutCategories.builtinGroup(" 仿机型 ").equals("仿机型"),"trimmed group");
        require(LutCategories.builtinGroup(null).equals(LutCategories.BUILTIN)&&LutCategories.builtinGroup("  ").equals(LutCategories.BUILTIN),"missing group -> 预装");
        for(String bad:new String[]{"全部","常用","收藏","自定义","a\nb","一二三四五六七八九十十一十二十三"}){
            boolean rejected=false;try{LutCategories.builtinGroup(bad);}catch(IOException e){rejected=true;}
            require(rejected,"reject group "+bad);
        }
    }

    private static void categories(){
        LutLibrary.Entry c200=entry(1,"Fuji C200"),portra=entry(2,"Kodak Portra400"),gr=entry(3,"Ricoh GR3X NEG"),mine=entry(4,"我的 LUT");
        List<LutLibrary.Entry> library=Arrays.asList(c200,portra,gr,mine);
        Map<String,String> builtin=new LinkedHashMap<String,String>();
        builtin.put(c200.id,"胶片");builtin.put(portra.id,"胶片");builtin.put(gr.id,"仿机型");

        // First launch: nothing used or favourited yet; empty groups are not offered.
        LutCategories fresh=new LutCategories(library,builtin,new ArrayList<String>(),new ArrayList<String>());
        require(fresh.groups().equals(list("全部","胶片","仿机型","自定义")),"empty 常用/收藏 skipped: "+fresh.groups());
        require(names(fresh.members("全部")).equals(names(library)),"全部 keeps library order");
        require(names(fresh.members("胶片")).equals(list("Fuji C200","Kodak Portra400")),"built-in group");
        require(names(fresh.members("仿机型")).equals(list("Ricoh GR3X NEG")),"camera-look group");
        require(names(fresh.members("自定义")).equals(list("我的 LUT"))&&fresh.groupOf(mine).equals("自定义"),"imports are 自定义");
        require(fresh.next("全部").equals("胶片")&&fresh.next("自定义").equals("全部"),"cycle wraps to 全部");
        require(fresh.resolve("收藏").equals("全部")&&fresh.next("收藏").equals("胶片")&&fresh.resolve(null).equals("全部"),"empty group never trapped");

        // Recent (常用) is newest first; favourites keep library order; stale ids ignored.
        LutCategories used=new LutCategories(library,builtin,list(gr.id,c200.id,id(99)),list(mine.id,gr.id,id(98),gr.id));
        require(used.groups().equals(list("全部","常用","收藏","胶片","仿机型","自定义")),"group order: "+used.groups());
        require(names(used.members("常用")).equals(list("我的 LUT","Ricoh GR3X NEG")),"常用 newest first, deduplicated, removed ids pruned");
        require(names(used.members("收藏")).equals(list("Fuji C200","Ricoh GR3X NEG")),"收藏 in library order");
        require(used.favorite(gr.id)&&!used.favorite(portra.id),"favourite flag");

        // Library without imports: no 自定义. Without any built-in map: all 自定义.
        LutCategories builtinsOnly=new LutCategories(Arrays.asList(c200,gr),builtin,new ArrayList<String>(),new ArrayList<String>());
        require(builtinsOnly.groups().equals(list("全部","胶片","仿机型")),"no empty 自定义");
        LutCategories empty=new LutCategories(new ArrayList<LutLibrary.Entry>(),builtin,list(c200.id),list(c200.id));
        require(empty.groups().equals(list("全部"))&&empty.members("全部").isEmpty()&&empty.next("全部").equals("全部"),"empty library: only 全部");
        // A built-in removed from the catalog in a later version but still in the library: 自定义.
        Map<String,String> older=new LinkedHashMap<String,String>();older.put(c200.id,"胶片");
        require(new LutCategories(library,older,new ArrayList<String>(),new ArrayList<String>()).groupOf(gr).equals("自定义"),"uncatalogued entry is 自定义");
    }

    private static void collections(File root)throws Exception{
        File favs=new File(root,"FAVS.DAT"),favsTmp=new File(root,"FAVS.TMP"),recent=new File(root,"RECENT.DAT"),recentTmp=new File(root,"RECENT.TMP");
        LutCollections lists=new LutCollections(root);
        require(lists.favorites().isEmpty()&&lists.recent().isEmpty()&&!root.exists(),"missing files are empty, nothing written on read");
        // The lists never create the library folder (an empty LIBRARY after a
        // format hid the real error until capture): a missing root is refused.
        boolean refused=false;try{lists.toggleFavorite(id(1));}catch(LibraryChangedException e){refused=true;}
        require(refused&&!root.exists()&&lists.favorites().isEmpty(),"missing library folder: save refused, nothing created");
        refused=false;try{lists.noteUsed(id(1));}catch(LibraryChangedException e){refused=true;}
        require(refused&&!root.exists(),"recent: refused too");
        require(root.mkdirs(),"library folder");

        // Favourites: toggle, newest first, persisted atomically in FAVS.DAT.
        require(lists.toggleFavorite(id(1))&&lists.toggleFavorite(id(2)),"add favourites");
        require(lists.favorites().equals(list(id(2),id(1)))&&lists.favorite(id(1)),"favourites newest first");
        require(favs.isFile()&&!favsTmp.exists(),"committed as FAVS.DAT");
        require(new LutCollections(root).favorites().equals(list(id(2),id(1))),"favourites persist across processes");
        require(!lists.toggleFavorite(id(2))&&lists.favorites().equals(list(id(1))),"remove favourite");
        require(new LutCollections(root).favorites().equals(list(id(1))),"removal persists");
        boolean rejected=false;try{lists.toggleFavorite("../x");}catch(IOException e){rejected=true;}
        require(rejected&&new LutCollections(root).favorites().equals(list(id(1))),"invalid id rejected, list unchanged");

        // Recent (常用): move to front, no duplicates, capped.
        for(int i=10;i<10+LutCollections.RECENT_LIMIT+5;i++)lists.noteUsed(id(i));
        lists.noteUsed(id(12));lists.noteUsed(id(12));lists.noteUsed("not-an-id");
        List<String> r=new LutCollections(root).recent();
        require(r.size()==LutCollections.RECENT_LIMIT&&r.get(0).equals(id(12))&&r.get(1).equals(id(10+LutCollections.RECENT_LIMIT+4)),"recent order and cap: "+r);
        require(new HashSet<String>(r).size()==r.size()&&!r.contains(id(10)),"deduplicated, oldest dropped");
        require(recent.isFile()&&!recentTmp.exists(),"committed as RECENT.DAT");
        long stamp=recent.lastModified();long size=recent.length();
        lists.noteUsed(id(12));require(recent.lastModified()==stamp&&recent.length()==size,"re-using the newest LUT writes nothing");

        // Removed LUTs drop out of both lists; unchanged lists are not rewritten.
        lists.prune(list(id(1),id(12)));
        require(lists.favorites().equals(list(id(1)))&&lists.recent().equals(list(id(12))),"prune");
        LutCollections reread=new LutCollections(root);
        require(reread.favorites().equals(list(id(1)))&&reread.recent().equals(list(id(12))),"pruned lists persisted");
        favs.setLastModified(1000000000000L);reread.prune(list(id(1),id(12),id(77)));
        require(favs.lastModified()==1000000000000L,"prune without change writes nothing");

        // Interrupted save: FAVS.DAT deleted, complete FAVS.TMP left behind.
        require(favs.renameTo(favsTmp),"simulate interrupted favourites save");
        require(new LutCollections(root).favorites().equals(list(id(1))),"recover favourites from FAVS.TMP");
        LutCollections recovered=new LutCollections(root);recovered.toggleFavorite(id(3));
        require(favs.isFile()&&!favsTmp.exists()&&new LutCollections(root).favorites().equals(list(id(3),id(1))),"next save commits and clears TMP");
        // A stale, partial TMP beside a committed DAT is ignored.
        write(favsTmp,"format=1\nids="+id(9).substring(0,20));
        require(new LutCollections(root).favorites().equals(list(id(3),id(1))),"DAT wins over a stale TMP");
        new LutCollections(root).toggleFavorite(id(4));
        require(!favsTmp.exists()&&new LutCollections(root).favorites().equals(list(id(4),id(3),id(1))),"stale TMP replaced by the next save");
        require(recent.renameTo(recentTmp)&&new LutCollections(root).recent().equals(list(id(12))),"recover recent from RECENT.TMP");
        require(recentTmp.renameTo(recent),"restore recent");

        // Corrupt or foreign files read as empty and are replaced on the next save.
        writeBytes(favs,new byte[]{(byte)0xff,0,(byte)0xfe,'\\','u','z','z',10,'=',(byte)0x80});
        LutCollections corrupt=new LutCollections(root);require(corrupt.favorites().isEmpty(),"binary FAVS.DAT -> empty");
        require(corrupt.toggleFavorite(id(5))&&new LutCollections(root).favorites().equals(list(id(5))),"corrupt file replaced");
        write(recent,"format=2\nids="+id(1));require(new LutCollections(root).recent().isEmpty(),"unknown format -> empty");
        write(recent,"format=1\nids="+id(1)+",garbage,"+id(1)+", "+id(2)+" ,"+id(0xabc).toUpperCase(Locale.US));
        require(new LutCollections(root).recent().equals(list(id(1),id(2))),"malformed ids skipped, duplicates removed");
        write(recent,"");require(new LutCollections(root).recent().isEmpty(),"empty file -> empty");
        StringBuilder many=new StringBuilder("format=1\nids=");for(int i=100;i<140;i++)many.append(id(i)).append(',');
        write(recent,many.toString());require(new LutCollections(root).recent().size()==LutCollections.RECENT_LIMIT,"oversized list capped on read");
        require(recent.delete()&&new LutCollections(root).recent().isEmpty(),"missing RECENT.DAT -> empty");

        // DOS 8.3 names only.
        for(String name:root.list())require(name.matches("[A-Z0-9]{1,8}\\.[A-Z0-9]{1,3}"),"8.3 file name "+name);
    }

    /** Lists live beside the managed entries without touching them:
     * ENTRY.DAT / NAME.DAT / Lxxxxxxx stay as LutLibrary writes them. */
    private static void libraryCompatibility(File base)throws Exception{
        File root=new File(base,"COMPAT");LutLibrary library=new LutLibrary(root);
        LutLibrary.Verifier valid=new LutLibrary.Verifier(){public int inspect(File file,String contentId){return 33;}};
        File a=new File(base,"A.CUB"),b=new File(base,"B.CUB");write(a,"TITLE \"Alpha\"\nLUT_3D_SIZE 33\n");write(b,"TITLE \"Beta\"\nLUT_3D_SIZE 33\n");
        LutLibrary.Entry alpha=library.importFile(a,null,"自定义 LUT",valid).entry,beta=library.importFile(b,null,"自定义 LUT",valid).entry;
        library.select(alpha.id);
        File entryDat=new File(alpha.file.getParentFile(),"ENTRY.DAT"),copy=new File(base,"ENTRY.BAK");copy(entryDat,copy);
        LutCollections lists=new LutCollections(root);
        lists.toggleFavorite(beta.id);lists.noteUsed(alpha.id);lists.noteUsed(beta.id);
        LutLibrary reopened=new LutLibrary(root);
        require(reopened.entries().size()==2&&reopened.selectedId().equals(alpha.id),"library entries and selection unaffected");
        ByteArrayOutputStream x=new ByteArrayOutputStream(),y=new ByteArrayOutputStream();
        InputStream in=new FileInputStream(entryDat);try{int n;while((n=in.read())!=-1)x.write(n);}finally{in.close();}
        in=new FileInputStream(copy);try{int n;while((n=in.read())!=-1)y.write(n);}finally{in.close();}
        require(Arrays.equals(x.toByteArray(),y.toByteArray()),"ENTRY.DAT unchanged");
        // Deleting a LUT, then pruning against the library, drops it from both lists.
        reopened.remove(beta.id);
        List<String> live=new ArrayList<String>();for(LutLibrary.Entry e:reopened.entries())live.add(e.id);
        lists.prune(live);
        require(lists.favorites().isEmpty()&&lists.recent().equals(list(alpha.id)),"removed LUT pruned from favourites and recent");
        LutCategories view=new LutCategories(reopened.entries(),new HashMap<String,String>(),lists.favorites(),lists.recent());
        require(view.groups().equals(list("全部","常用","自定义"))&&view.resolve("收藏").equals("全部"),"emptied 收藏 falls back to 全部");
        // The library ignores the list files: only Lxxxxxxx directories are entries.
        Set<String> rootNames=new HashSet<String>(Arrays.asList(root.list()));
        require(rootNames.contains("FAVS.DAT")&&rootNames.contains("RECENT.DAT")&&reopened.entries().size()==1,"list files coexist with entries");
    }
}

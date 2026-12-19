package io.github.englandlobster.lutcamera;

import java.io.*;
import java.util.*;

/** The user's own LUT lists, kept beside the managed entries in the library
 * root: favourites in FAVS.DAT and recently used LUTs in RECENT.DAT. Both are
 * DOS 8.3 files holding an ordered list of entry ids (content SHA-256) and are
 * replaced like IMPORTED.DAT: write FAVS.TMP, delete FAVS.DAT, rename. An
 * interrupted save that left only the .TMP is read from the .TMP. A missing,
 * unreadable or malformed file is an empty list: these are preferences, never
 * a reason to refuse opening the library. Entry directories (ENTRY.DAT,
 * NAME.DAT) are never touched; ids of removed LUTs are dropped by prune().
 * The lists never create the library folder: a missing folder or a changed
 * library (card formatted or replaced) is a LibraryChangedException. */
final class LutCollections {
    static final int RECENT_LIMIT=12,FAVORITE_LIMIT=500;
    private static final String KEY="ids",FORMAT="format";
    private final File root;
    /** The library these lists belong to; null in tests of the lists alone. */
    private final LutLibrary library;
    private List<String> favorites,recent;
    LutCollections(File root){this.root=root;this.library=null;}
    LutCollections(LutLibrary library){this.root=library.root();this.library=library;}

    synchronized List<String> favorites(){return new ArrayList<String>(favoriteList());}
    synchronized boolean favorite(String id){return favoriteList().contains(id);}
    /** Returns the new state. Newest favourite first. */
    synchronized boolean toggleFavorite(String id)throws IOException {
        if(!valid(id))throw new IOException(I18n.t("LUT 无效"));
        List<String> next=new ArrayList<String>(favoriteList());boolean now;
        if(next.remove(id))now=false;else{next.add(0,id);now=true;while(next.size()>FAVORITE_LIMIT)next.remove(next.size()-1);}
        save("FAVS",next);favorites=next;return now;
    }
    /** Most recent first, at most RECENT_LIMIT, no duplicates. */
    synchronized List<String> recent(){return new ArrayList<String>(recentList());}
    synchronized void noteUsed(String id)throws IOException {
        if(!valid(id))return;
        List<String> current=recentList();if(!current.isEmpty()&&current.get(0).equals(id))return;
        List<String> next=new ArrayList<String>(current);next.remove(id);next.add(0,id);
        while(next.size()>RECENT_LIMIT)next.remove(next.size()-1);
        save("RECENT",next);recent=next;
    }
    /** Drops ids no longer in the library. Writes only a list that changed. */
    synchronized void prune(Collection<String> live)throws IOException {
        Set<String> keep=new HashSet<String>(live);
        List<String> f=retain(favoriteList(),keep),r=retain(recentList(),keep);
        if(f.size()!=favoriteList().size()){save("FAVS",f);favorites=f;}
        if(r.size()!=recentList().size()){save("RECENT",r);recent=r;}
    }
    private static List<String> retain(List<String> ids,Set<String> keep){List<String> out=new ArrayList<String>();for(String id:ids)if(keep.contains(id))out.add(id);return out;}

    private List<String> favoriteList(){if(favorites==null)favorites=load("FAVS",FAVORITE_LIMIT);return favorites;}
    private List<String> recentList(){if(recent==null)recent=load("RECENT",RECENT_LIMIT);return recent;}
    static boolean valid(String id){return id!=null&&id.matches("[0-9a-f]{64}");}
    private List<String> load(String stem,int limit){
        File file=new File(root,stem+".DAT");if(!file.isFile())file=new File(root,stem+".TMP");
        List<String> ids=new ArrayList<String>();if(!file.isFile())return ids;
        try{
            Properties p=LutLibrary.readProperties(file);
            if(!"1".equals(p.getProperty(FORMAT)))return ids;
            String value=p.getProperty(KEY,"");
            for(String id:value.split(",")){id=id.trim();if(valid(id)&&!ids.contains(id)&&ids.size()<limit)ids.add(id);}
        }catch(Exception corrupt){ids.clear();}
        return ids;
    }
    private void save(String stem,List<String> ids)throws IOException {
        // Never recreate the library folder: after a format that made an empty
        // LIBRARY, so the next capture failed with "selected LUT is unavailable".
        if(library!=null)library.verify();
        if(!root.isDirectory())throw new LibraryChangedException("library folder missing");
        File target=new File(root,stem+".DAT"),temp=new File(root,stem+".TMP");
        StringBuilder value=new StringBuilder();for(String id:ids){if(value.length()>0)value.append(',');value.append(id);}
        Properties p=new Properties();p.setProperty(FORMAT,"1");p.setProperty(KEY,value.toString());
        try{LutLibrary.writeProperties(temp,p);}catch(IOException e){temp.delete();throw e;}
        if(target.exists()&&!target.delete()){temp.delete();throw new IOException(I18n.t("无法保存 LUT 列表"));}
        // From here the complete .TMP is the only copy: keep it if the rename
        // fails, so load() still finds the list.
        if(!temp.renameTo(target))throw new IOException(I18n.t("无法保存 LUT 列表"));
    }
}

package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.*;

/** LUT library filters shown in the group row: 全部, 常用 (recently used),
 * 收藏 (favourites), the built-in catalog groups in catalog order, then 自定义
 * (the user's imports). Empty groups are skipped, so the row never offers a
 * filter with nothing in it; 全部 is always present. Pure model: the lists
 * come from LutLibrary, CATALOG.JSN and LutCollections. */
final class LutCategories {
    static final String ALL="全部",RECENT="常用",FAVORITES="收藏",CUSTOM="自定义",BUILTIN="预装";
    private static final Set<String> RESERVED=new HashSet<String>(Arrays.asList(ALL,RECENT,FAVORITES,CUSTOM));
    /** The catalog's "group": blank means 预装; the filter names are reserved. */
    static String builtinGroup(String raw)throws IOException {
        String group=raw==null?"":raw.trim();if(group.length()==0)return BUILTIN;
        if(group.length()>12||!group.equals(group.replaceAll("[\\p{Cntrl}]","")))throw new IOException(I18n.t("内置 LUT 分组无效"));
        if(RESERVED.contains(group))throw new IOException(I18n.t("内置 LUT 分组名称保留"));
        return group;
    }
    private final List<LutLibrary.Entry> entries;
    private final Map<String,String> builtinGroups;
    private final Set<String> favorites;
    private final List<String> recent;
    private final List<String> groups=new ArrayList<String>();
    /** builtinGroups: entry id -> group, in catalog order. */
    LutCategories(List<LutLibrary.Entry> entries,Map<String,String> builtinGroups,Collection<String> favorites,List<String> recent){
        this.entries=new ArrayList<LutLibrary.Entry>(entries);
        this.builtinGroups=new LinkedHashMap<String,String>(builtinGroups);
        this.favorites=new HashSet<String>(favorites);this.recent=new ArrayList<String>(recent);
        List<String> order=new ArrayList<String>();order.add(ALL);order.add(RECENT);order.add(FAVORITES);
        for(String group:this.builtinGroups.values())if(!order.contains(group))order.add(group);
        if(!order.contains(CUSTOM))order.add(CUSTOM);
        for(String group:order)if(group.equals(ALL)||!members(group).isEmpty())groups.add(group);
    }
    /** Non-empty groups in display order; the first is always 全部. */
    List<String> groups(){return new ArrayList<String>(groups);}
    boolean favorite(String id){return favorites.contains(id);}
    String groupOf(LutLibrary.Entry entry){String group=builtinGroups.get(entry.id);return group==null?CUSTOM:group;}
    /** The LUTs a filter shows. 常用 is newest first; others keep library order. */
    List<LutLibrary.Entry> members(String group){
        List<LutLibrary.Entry> out=new ArrayList<LutLibrary.Entry>();
        if(group.equals(RECENT)){
            Map<String,LutLibrary.Entry> byId=new HashMap<String,LutLibrary.Entry>();for(LutLibrary.Entry e:entries)byId.put(e.id,e);
            for(String id:recent){LutLibrary.Entry e=byId.get(id);if(e!=null&&!out.contains(e))out.add(e);}
            return out;
        }
        for(LutLibrary.Entry e:entries)if(group.equals(ALL)||(group.equals(FAVORITES)?favorites.contains(e.id):groupOf(e).equals(group)))out.add(e);
        return out;
    }
    /** The group itself while it still has LUTs, else 全部. */
    String resolve(String group){return group!=null&&groups.contains(group)?group:ALL;}
    /** The next non-empty group after this one, wrapping to 全部. */
    String next(String group){int i=groups.indexOf(resolve(group));return groups.get((i+1)%groups.size());}
}

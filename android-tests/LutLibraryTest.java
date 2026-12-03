package io.github.englandlobster.lutcamera;

import java.io.*;
import java.util.*;

/** The library after the card is formatted or replaced while the activity
 * stays alive (Sony resumes LibraryActivity without onCreate). Writers must
 * refuse with LibraryChangedException instead of failing on CHOICE.TMP
 * (ENOENT) or recreating an empty LIBRARY; a reopened library works again.
 * Java 7 / API10: runs on the host and on the emulator's vfat /mnt/sdcard. */
public final class LutLibraryTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static void write(File f,String text)throws Exception{OutputStream out=new FileOutputStream(f);try{out.write(text.getBytes("UTF-8"));}finally{out.close();}}
    private static void delete(File f){File[] children=f.listFiles();if(children!=null)for(File c:children)delete(c);f.delete();}
    private static final LutLibrary.Verifier VALID=new LutLibrary.Verifier(){public int inspect(File file,String contentId){return 33;}};
    private interface Write{void run()throws Exception;}
    /** The write is refused as a changed library and creates nothing. */
    private static void refused(File root,String what,Write write)throws Exception{
        boolean changed=false;
        try{write.run();}catch(LibraryChangedException e){changed=true;require(e.getMessage().startsWith(LibraryChangedException.MESSAGE),"friendly message: "+e.getMessage());}
        require(changed,what+": LibraryChangedException");
        require(!root.exists(),what+": the library folder is not recreated");
    }

    public static void main(String[] args)throws Exception{
        identityTolerance();
        File parent=args.length>0?new File(args[0]):new File(System.getProperty("java.io.tmpdir"));
        File base=new File(parent,"LL"+Long.toHexString(0x100000L|(System.nanoTime()&0xfffffL)).substring(1).toUpperCase(Locale.US));
        require(base.mkdirs(),"test directory "+base);
        try{
            formatted(base);
            replaced(base);
            legacyNote(base);
        }finally{delete(base);}
        System.out.println("PASS LUT library card change: format and card swap refused without recreating LIBRARY, favourites refused, reopened library selects again");
    }

    /** FAT keeps 2 s: a re-read time within that step is the same note. */
    private static void identityTolerance(){
        LutLibrary.Identity a=new LutLibrary.Identity(1000000000000L,"80:abc");
        require(a.same(new LutLibrary.Identity(1000000001998L,"80:abc"))&&a.same(new LutLibrary.Identity(999999998000L,"80:abc")),"within the 2 s FAT step");
        require(!a.same(new LutLibrary.Identity(1000000002001L,"80:abc")),"a later note");
        require(!a.same(new LutLibrary.Identity(1000000000000L,"81:abc"))&&!a.same(null),"other content or no note");
    }

    private static void formatted(File base)throws Exception{
        File card=new File(base,"CARD1"),root=new File(card,"LIBRARY"),luts=new File(card,"LUTS");
        require(luts.mkdirs(),"LUTS");
        File warmSource=new File(luts,"WARM.CUB"),coolSource=new File(luts,"COOL.CUB");
        write(warmSource,"TITLE \"Warm\"\nLUT_3D_SIZE 33\n");write(coolSource,"TITLE \"Cool\"\nLUT_3D_SIZE 33\n");
        LutLibrary library=new LutLibrary(root);
        require(library.current(),"a freshly opened library is current");
        final LutLibrary.Entry warm=library.importFile(warmSource,null,"custom",VALID).entry;
        final LutLibrary.Entry cool=library.importFile(coolSource,null,"custom",VALID).entry;
        library.select(warm.id);
        final LutCollections lists=new LutCollections(library);
        require(lists.toggleFavorite(cool.id),"favourite before the format");
        require(library.entries().size()==2&&library.current(),"entries cached, still current");
        File note=new File(root,LutLibrary.FORMAT_NOTE);
        require(note.isFile()&&LutLibrary.readProperties(note).getProperty("id","").matches("[0-9a-f]{32}"),"new cards get an id line");

        // The native menu formats the card: SONYLUT and everything in it go.
        delete(card);
        require(!library.current(),"a formatted card is not the opened library");
        require(library.find(warm.id)!=null,"the snapshot still lists the old entry (why select used to pass find)");
        final LutLibrary stale=library;
        refused(root,"select",new Write(){public void run()throws Exception{stale.select(warm.id);}});
        refused(root,"select another",new Write(){public void run()throws Exception{stale.select(cool.id);}});
        refused(root,"favourite",new Write(){public void run()throws Exception{lists.toggleFavorite(warm.id);}});
        refused(root,"recent",new Write(){public void run()throws Exception{lists.noteUsed(cool.id);}});
        refused(root,"remove",new Write(){public void run()throws Exception{stale.remove(cool.id);}});
        refused(root,"scan index",new Write(){public void run()throws Exception{stale.noteImported(new File("WARM.CUB"),warm.id);}});
        refused(root,"scan prune",new Write(){public void run()throws Exception{stale.pruneScanIndex(new ArrayList<File>());}});
        require(luts.mkdirs(),"user copies LUTs back");write(warmSource,"TITLE \"Warm\"\nLUT_3D_SIZE 33\n");
        refused(root,"import",new Write(){public void run()throws Exception{stale.importFile(new File(new File(new File(stale.root().getParentFile().getPath()),"LUTS"),"WARM.CUB"),null,"custom",VALID);}});

        // The activity reopens: a new instance rebuilds the folder and note.
        LutLibrary reopened=new LutLibrary(root);
        require(reopened.current()&&!stale.current(),"the rebuilt FORMAT.INI is a different library for the old instance");
        boolean changed=false;try{stale.select(warm.id);}catch(LibraryChangedException e){changed=true;}
        require(changed&&!new File(root,"LASTA.CFG").exists()&&!new File(root,"CHOICE.TMP").exists(),"the old instance stays refused after the rebuild");
        require(reopened.selectedId()==null,"the formatted card has no choice");
        LutLibrary.Entry again=reopened.importFile(warmSource,null,"custom",VALID).entry;
        require(again.id.equals(warm.id),"same content, same id");
        reopened.select(again.id);
        require(new File(root,"LASTA.CFG").isFile()&&!new File(root,"CHOICE.TMP").exists()&&warm.id.equals(reopened.selectedId()),"select works on the reopened library");
        LutCollections relisted=new LutCollections(reopened);
        require(relisted.favorites().isEmpty()&&relisted.toggleFavorite(again.id),"favourites start empty and save again");
    }

    /** Another card that already has a library: the folder exists, so the
     * old code wrote the old card's id into it. */
    private static void replaced(File base)throws Exception{
        File card=new File(base,"CARD2"),root=new File(card,"LIBRARY"),luts=new File(card,"LUTS");require(luts.mkdirs(),"LUTS");
        File source=new File(luts,"MONO.CUB");write(source,"TITLE \"Mono\"\nLUT_3D_SIZE 33\n");
        LutLibrary first=new LutLibrary(root);final LutLibrary.Entry mono=first.importFile(source,null,"custom",VALID).entry;
        File away=new File(base,"CARD2-FIRST");require(card.renameTo(away),"take the first card out");
        require(luts.mkdirs(),"second card LUTS");File other=new File(luts,"TEAL.CUB");write(other,"TITLE \"Teal\"\nLUT_3D_SIZE 33\n");
        LutLibrary second=new LutLibrary(root);LutLibrary.Entry teal=second.importFile(other,null,"custom",VALID).entry;second.select(teal.id);
        require(!first.current()&&second.current(),"the second card is not the first card's library");
        boolean changed=false;try{first.select(mono.id);}catch(LibraryChangedException e){changed=true;}
        require(changed&&teal.id.equals(second.selectedId()),"the first card's choice is not written onto the second card");
        changed=false;try{new LutCollections(first).toggleFavorite(mono.id);}catch(LibraryChangedException e){changed=true;}
        require(changed&&!new File(root,"FAVS.DAT").exists(),"nor its favourites");
    }

    /** Cards from earlier versions have FORMAT.INI without an id: the time tells them apart. */
    private static void legacyNote(File base)throws Exception{
        File root=new File(base,"CARD3/LIBRARY");require(root.mkdirs(),"legacy library");
        File note=new File(root,LutLibrary.FORMAT_NOTE);String text="format=1\ncontent=LUT Camera managed LUTs\n";
        long time=1700000000000L;write(note,text);require(note.setLastModified(time),"set note time");
        LutLibrary legacy=new LutLibrary(root);
        require(legacy.current()&&!LutLibrary.readProperties(note).containsKey("id"),"an existing note is kept as is");
        delete(root);require(root.mkdirs(),"same content written again later");write(note,text);require(note.setLastModified(time+60000),"later note");
        require(!legacy.current(),"same content, another time: another card");
        require(note.setLastModified(time),"restore the time");
        require(legacy.current(),"same content and time: the same note");
    }
}

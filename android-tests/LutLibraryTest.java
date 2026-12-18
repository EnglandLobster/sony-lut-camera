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

    public static void main(String[] args)throws Exception{I18n.force("zh");
        identityTolerance();
        File parent=args.length>0?new File(args[0]):new File(System.getProperty("java.io.tmpdir"));
        File base=new File(parent,"LL"+Long.toHexString(0x100000L|(System.nanoTime()&0xfffffL)).substring(1).toUpperCase(Locale.US));
        require(base.mkdirs(),"test directory "+base);
        try{
            formatted(base);
            replaced(base);
            legacyNote(base);
            legacyUpgrade(base);
            transientReads(base);
        }finally{delete(base);}
        System.out.println("PASS LUT library card change: format and card swap refused without recreating LIBRARY, favourites refused, reopened library selects again");
    }

    private static final String LEGACY="format=1\ncontent=LUT Camera managed LUTs\n";
    private static final String ID1="0123456789abcdef0123456789abcdef",ID2="fedcba9876543210fedcba9876543210";
    private static LutLibrary.Identity of(String text,long time){try{return LutLibrary.identityOf(text.getBytes("UTF-8"),time);}catch(UnsupportedEncodingException e){throw new IllegalStateException(e);}}
    /** Notes with an id compare by id only; legacy notes by content within FAT's 2 s. */
    private static void identityTolerance(){
        LutLibrary.Identity a=of(LEGACY+"id="+ID1+"\n",1000000000000L);
        require(a.same(of(LEGACY+"id="+ID1+"\n",1000000600000L)),"FuFsys time jitter: same id, same card");
        require(a.same(of(LEGACY.replace("\n","\r\n")+"id="+ID1+"\r\n",1000000000000L)),"CRLF: same id");
        require(!a.same(of(LEGACY+"id="+ID2+"\n",1000000000000L))&&!a.same(null),"another id: another card");
        require(!a.same(of(LEGACY,1000000000000L)),"a card created with an id: an old note without one is another card");
        require(a.same(of(LEGACY+"id="+ID2+"\nid="+ID1+"\n",1)),"two instances upgraded at once: either id matches");
        LutLibrary.Identity legacy=of(LEGACY,1000000000000L);
        require(legacy.same(of(LEGACY,1000000001998L))&&!legacy.same(of(LEGACY,1000000002001L)),"legacy: within the 2 s FAT step");
        require(legacy.same(of(LEGACY+"id="+ID1+"\n",1000000600000L)),"an old view against the upgraded note: same card (the 19e7247 false change)");
        require(legacy.same(of("format=1\ncontent=LUT Camera managed LUTs"+"\nid="+ID1+"\n",5))&&legacy.same(of(LEGACY+"id=0123",1000000000000L)),"no trailing newline / partly visible id line: same base");
        require(!legacy.same(of("format=1\ncontent=something else\nid="+ID1+"\n",1000000000000L)),"another text is another card");
        require(of(LEGACY+"id="+ID1+"\n",1).ids.equals(Arrays.asList(ID1)),"id parsed");
        require(of(LEGACY,1).ids.isEmpty()&&of(LEGACY,1).base.equals(of(LEGACY+"id="+ID1+"\n",1).base),"base ignores the id line");
    }

    /** FuFsys as the A7R II showed it: right after FORMAT.INI is appended,
     * reads may still return the note as it was (old length, old time). */
    private static final class StaleCard implements LutLibrary.NoteReader {
        byte[] bytes;long time;int reads;boolean last;
        void stale(String text,long time,int reads)throws UnsupportedEncodingException{this.bytes=text.getBytes("UTF-8");this.time=time;this.reads=reads;}
        public byte[] read(File note)throws IOException{if(reads>0){reads--;last=true;return bytes.clone();}last=false;return LutLibrary.FILES.read(note);}
        public long modified(File note){return last?time:note.lastModified();}
    }

    /** Owner's A7R II (fw 4.01), card from v0.12.3-beta.6 with an old
     * FORMAT.INI: the first open of 19e7247 appended the id, read the note
     * again in a mixed state and reported "LUT 库已重新打开 — 存储卡已更换或
     * 格式化". Every order of old and new views is one card; real formats,
     * swaps and id changes still are not. */
    private static void legacyUpgrade(File base)throws Exception{
        StaleCard card=new StaleCard();
        final List<Long> slept=new ArrayList<Long>();
        LutLibrary.sleeper=new LutLibrary.Sleeper(){public void sleep(long ms){slept.add(ms);}};
        LutLibrary.reader=card;
        try{
            long time=1700000000000L;
            // 1. The read-back after the append still shows the old note.
            File root=new File(base,"CARD5/LIBRARY");require(root.mkdirs(),"legacy library");
            File note=new File(root,LutLibrary.FORMAT_NOTE);write(note,LEGACY);require(note.setLastModified(time),"time");
            card.stale(LEGACY,time,3); // the legacy read, the read before the append, the read-back
            LutLibrary a=new LutLibrary(root);
            require(LutLibrary.readProperties(note).getProperty("id","").matches("[0-9a-f]{32}"),"the id line is on the card");
            require(a.check()==LutLibrary.Check.SAME&&a.current()&&!a.cardChanged(),"first check sees the id: same card "+a.evidence());
            a.verify();
            // onResume, open steps and a write in a row, alternating views.
            for(int i=0;i<6;i++){card.stale(LEGACY,i%2==0?time:time+1000,i%3);require(!a.cardChanged(),"onResume, view "+i+": "+a.evidence());a.verify();}
            File luts=new File(base,"CARD5/LUTS");require(luts.mkdirs(),"LUTS");File src=new File(luts,"WARM.CUB");write(src,"TITLE \"Warm\"\nLUT_3D_SIZE 33\n");
            card.stale(LEGACY,time,1);
            a.retireBuiltinSamples(new File(base,"CARD5/BUILTIN"));
            try{a.purgeDeleted();}catch(IOException e){/* as LibraryActivity */}
            card.stale(LEGACY,time,1);
            LutLibrary.Entry warm=a.importFile(src,null,"custom",VALID).entry;
            card.stale(LEGACY,time,1);
            a.select(warm.id);
            card.stale(LEGACY,time,1);
            LutCollections lists=new LutCollections(a);lists.prune(Arrays.asList(warm.id));
            require(lists.toggleFavorite(warm.id),"favourite on the upgraded card");
            // Another instance (capture process) opens the upgraded card.
            LutLibrary b=new LutLibrary(root);
            require(b.current()&&a.current()&&b.find(warm.id)!=null,"a second instance reads the same id");
            card.stale(LEGACY,time,1);require(a.current(),"the old view once more");
            card.stale(LEGACY,time+3600000L,1);require(b.cardChanged(),"an instance that opened with the id: a note without one is a never-upgraded old card "+b.evidence());

            // 2. The read-back sees the id; a later check sees the old note.
            File root2=new File(base,"CARD6/LIBRARY");require(root2.mkdirs(),"legacy library 2");
            File note2=new File(root2,LutLibrary.FORMAT_NOTE);write(note2,"format=1\ncontent=LUT Camera managed LUTs");require(note2.setLastModified(time),"time 2");
            card.reads=0;
            LutLibrary c=new LutLibrary(root2);
            require(new String(LutLibrary.FILES.read(note2),"UTF-8").matches("format=1\ncontent=LUT Camera managed LUTs\nid=[0-9a-f]{32}\n"),"newline added before the id");
            card.stale("format=1\ncontent=LUT Camera managed LUTs",time,3);
            require(c.check()==LutLibrary.Check.SAME,"stale old view at the old time: same card");
            card.stale("format=1\ncontent=LUT Camera managed LUTs",note2.lastModified(),3);
            require(c.check()==LutLibrary.Check.SAME,"stale old content at the new time: same card");

            // 3. Two instances upgrade at once: two id lines, both match.
            String two=new String(LutLibrary.FILES.read(note2),"UTF-8")+"id="+ID2+"\n";write(note2,two);
            LutLibrary d=new LutLibrary(root2);
            require(c.current()&&d.current(),"two id lines: both instances current");
            write(note2,LEGACY.trim()+"\nid="+ID2+"\n");
            require(d.current()&&!c.current(),"only the other id left: c's id is gone");

            // 4. An instance that could not write its id (card refused) and
            //    another that upgraded the note: still one card.
            File root3=new File(base,"CARD7/LIBRARY");require(root3.mkdirs(),"legacy library 3");
            File note3=new File(root3,LutLibrary.FORMAT_NOTE);write(note3,LEGACY);require(note3.setLastModified(time),"time 3");
            if(note3.setWritable(false)&&!note3.canWrite()){
                LutLibrary refused=new LutLibrary(root3);
                require(note3.setWritable(true),"writable again");
                require(refused.current(),"refused upgrade keeps the legacy identity");
                LutLibrary upgraded=new LutLibrary(root3);
                require(upgraded.current()&&refused.current()&&!refused.cardChanged(),"the other instance's id is the same card for the refused one");
            }else note3.setWritable(true);

            // Real changes are still changes.
            require(note.delete()&&a.cardChanged()&&b.cardChanged(),"FORMAT.INI deleted: changed");
            write(note,LEGACY);require(note.setLastModified(time),"same old text and time");
            require(a.current()&&a.evidence().contains("upgraded"),"same old text and time: the upgrading instance cannot tell it from its own note before the append");
            require(note.setLastModified(time+3600000L)&&a.cardChanged()&&b.cardChanged(),"another old card (other time): changed");
            write(note,LEGACY+"id="+ID2+"\n");
            require(a.cardChanged()&&b.cardChanged(),"another id: changed");
            LibraryChangedException changed=null;try{a.verify();}catch(LibraryChangedException e){changed=e;}
            require(changed!=null,"verify refuses another id");
            delete(new File(base,"CARD5"));
            require(a.check()==LutLibrary.Check.MISSING&&a.cardChanged(),"formatted card: missing");
            long total=0;for(long ms:slept)total+=ms;require(slept.isEmpty()||total>0,"retries only sleep");
        }finally{LutLibrary.reader=LutLibrary.FILES;LutLibrary.sleeper=LutLibrary.THREAD_SLEEP;}
    }

    /** First open on a fresh card (小叶 A7R II): the new note reads back empty
     * or short for a moment. That is a read to retry, never another card. */
    private static void transientReads(File base)throws Exception{
        File root=new File(base,"CARD4/LIBRARY");
        final int[] failures={0};final List<Long> slept=new ArrayList<Long>();
        LutLibrary.sleeper=new LutLibrary.Sleeper(){public void sleep(long ms){slept.add(ms);}};
        LutLibrary.reader=new LutLibrary.NoteReader(){public byte[] read(File note)throws IOException{
            if(failures[0]>0){failures[0]--;throw new IOException("short note read 0/80");}
            return LutLibrary.FILES.read(note);
        }
            public long modified(File note){return note.lastModified();}};
        try{
            failures[0]=5; // the constructor knows the note it wrote: no read-back
            LutLibrary library=new LutLibrary(root);
            failures[0]=0;
            File note=new File(root,LutLibrary.FORMAT_NOTE);
            require(library.current()&&slept.isEmpty(),"fresh library current, no retry needed");
            require(note.setLastModified(note.lastModified()+600000),"FuFsys moves the time");
            require(library.current(),"time jitter is not a card change");
            failures[0]=2;
            require(library.current()&&slept.size()==2,"two short reads retried within the bound: "+slept);
            failures[0]=3;slept.clear();
            require(library.check()==LutLibrary.Check.UNREADABLE&&!library.cardChanged(),"persistent read failure: unreadable, not changed");
            long total=0;for(long ms:slept)total+=ms;require(total<=200,"bounded retry "+total+" ms");
            failures[0]=3;boolean io=false;
            try{library.verify();}catch(LibraryChangedException e){throw new AssertionError("an unreadable note is not a card change");}
            catch(IOException e){io=e.getMessage().contains("暂时无法读取");}
            require(io,"writers see a retryable read error");
            failures[0]=0;
            LibraryChangedException changed=null;
            String other=new String(LutLibrary.FILES.read(note),"UTF-8").replaceAll("id=[0-9a-f]{32}","id=fedcba9876543210fedcba9876543210");
            write(note,other);
            try{library.verify();}catch(LibraryChangedException e){changed=e;}
            require(changed!=null&&library.cardChanged()&&!changed.getMessage().contains("已重新打开"),"a new id is a real change; the message does not claim a reopen");
        }finally{LutLibrary.reader=LutLibrary.FILES;LutLibrary.sleeper=LutLibrary.THREAD_SLEEP;}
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

    /** Cards from earlier versions have FORMAT.INI without an id: opening
     * one appends an id, which then identifies the card. */
    private static void legacyNote(File base)throws Exception{
        File root=new File(base,"CARD3/LIBRARY");require(root.mkdirs(),"legacy library");
        File note=new File(root,LutLibrary.FORMAT_NOTE);String text="format=1\ncontent=LUT Camera managed LUTs\n";
        long time=1700000000000L;write(note,text);require(note.setLastModified(time),"set note time");
        LutLibrary legacy=new LutLibrary(root);
        Properties p=LutLibrary.readProperties(note);
        require(legacy.current()&&p.getProperty("id","").matches("[0-9a-f]{32}")&&"1".equals(p.getProperty("format")),"an id line is appended, the rest kept");
        require(note.setLastModified(time+600000)&&legacy.current(),"then the time no longer matters");
        delete(root);require(root.mkdirs(),"same legacy content written again later");write(note,text);require(note.setLastModified(time),"same time");
        require(legacy.current(),"same old text and time: indistinguishable from this card's note seen before the append");
        require(note.setLastModified(time+3600000L)&&!legacy.current()&&legacy.cardChanged(),"same old text, another time: another old card");
    }
}

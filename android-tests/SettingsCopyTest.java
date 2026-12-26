package io.github.englandlobster.lutcamera;

import java.io.*;
import java.util.*;

/** The app settings' copy on the card: restored after Sony brought back an old
 * backup, and never otherwise. Runs on the host and on the emulator's vfat card. */
public final class SettingsCopyTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static final String A="00000000000000aa",B="00000000000000bb";

    /** One camera's app data; snapshot() and rollback() are Sony's backup. */
    private static final class Body implements SettingsCopy.Camera {
        final String key;final boolean identified;final Random ids;
        SortedMap<String,String> values=new TreeMap<String,String>();List<String> history=new ArrayList<String>();String stamped="";
        /** Commits left before the app is killed; negative: never. */
        int commits=-1;
        Body(String key,boolean identified,long seed){this.key=key;this.identified=identified;ids=new Random(seed);}
        public String key(){return key;}
        public boolean identified(){return identified;}
        public SortedMap<String,String> settings(){return new TreeMap<String,String>(values);}
        public void settings(SortedMap<String,String> v)throws IOException{alive();values=new TreeMap<String,String>(v);}
        public List<String> history(){return new ArrayList<String>(history);}
        public String stamped(){return stamped;}
        public void record(List<String> h,String s)throws IOException{alive();history=new ArrayList<String>(h);stamped=s;}
        public String newId(){return String.format(Locale.US,"%08x",ids.nextInt());}
        private void alive()throws IOException{if(commits==0)throw new IOException("killed");if(commits>0)commits--;}
        Body snapshot(){Body b=new Body(key,identified,0);b.take(this);return b;}
        void take(Body b){values=new TreeMap<String,String>(b.values);history=new ArrayList<String>(b.history);stamped=b.stamped;}
        void set(String name,String value){if(value==null)values.remove(name);else values.put(name,value);}
        void choose(File card,String name,String value)throws IOException{set(name,value);SettingsCopy.stamp(this);if(card!=null)new SettingsCopy(card).write(this);}
    }
    private static String open(Body body,File card)throws IOException{return new SettingsCopy(card).open(body);}
    private static void is(Body body,String name,String value,String why){
        String now=body.values.get(name);require(value==null?now==null:value.equals(now),why+": "+name+"="+now+", expected "+value);
    }

    public static void main(String[] args)throws Exception{
        File parent=args.length>0?new File(args[0]):new File(System.getProperty("java.io.tmpdir"));
        File base=new File(parent,"SC"+Long.toHexString(0x100000L|(System.nanoTime()&0xfffffL)).substring(1).toUpperCase(Locale.US));
        require(base.mkdirs(),"test directory "+base);
        try{
            ownersCamera(new File(base,"C1"));
            newerChoiceWins(new File(base,"C2"),new File(base,"C3"));
            camerasShareCard(new File(base,"C4"));
            damagedFiles(new File(base,"C5"));
            interrupted(new File(base,"C6"));
            limits(new File(base,"C7"));
            // The emulator's card is slow; the rules are the same there.
            simulate(base,args.length>0?20:200);
            wiring();
        }finally{delete(base);}
        System.out.println("PASS_SETTINGS_COPY root="+parent);
    }

    /** The A7R II of 12-25: every power cycle brings back settings from an old
     * app version, which knew nothing of this file. */
    private static void ownersCamera(File card)throws Exception{
        Body body=new Body(A,true,1);body.set("save_mode","raw");Body backup=body.snapshot();
        require(open(body,card).startsWith("action=none")&&!card.exists(),"nothing chosen in this version: nothing written");
        body.choose(card,"save_mode","graded");body.choose(card,"fast_grading","on");body.choose(card,"image-size",null);
        for(int i=0;i<3;i++){
            body.take(backup);String log=open(body,card);
            require(log.contains("action=restore")&&log.contains("save_mode:raw>graded")&&log.contains("fast_grading:default>on"),"restored after power cycle "+i+": "+log);
            is(body,"save_mode","graded","last choice back");is(body,"fast_grading","on","last choice back");
            require(open(body,card).startsWith("action=none"),"then both agree");
        }
        // A choice after a restore, then the same old backup again.
        body.choose(card,"save_mode","original");body.take(backup);open(body,card);is(body,"save_mode","original","choice after a restore");
        // Back to a default is a choice as well.
        body.choose(card,"fast_grading",null);body.take(backup);open(body,card);is(body,"fast_grading",null,"default chosen");
        // A backup of this version, some changes old.
        backup=body.snapshot();body.choose(card,"save_mode","graded");body.choose(card,"quick_capture","on");
        body.take(backup);open(body,card);is(body,"save_mode","graded","numbered backup");is(body,"quick_capture","on","numbered backup");
        // App data gone altogether.
        body.take(new Body(A,true,0));open(body,card);is(body,"save_mode","graded","cleared app data");
    }
    /** An old card, a card of another line, no card: the camera's choice stays. */
    private static void newerChoiceWins(File one,File two)throws Exception{
        Body body=new Body(A,true,2);
        body.choose(one,"save_mode","raw");
        body.choose(two,"save_mode","graded");
        require(open(body,one).contains("action=write"),"the first card is now the old one");
        is(body,"save_mode","graded","old card does not win");
        body.take(new Body(A,true,0));open(body,one);is(body,"save_mode","graded","the old card was brought up to date");
        // Rolled back without a card, then a new choice: the old line on the card loses.
        Body backup=body.snapshot();body.choose(one,"save_mode","original");
        body.take(backup);body.choose(null,"save_mode","raw");
        open(body,one);is(body,"save_mode","raw","a choice made after the rollback");
        body.take(backup);open(body,one);is(body,"save_mode","raw","and the card follows it");
        // Settings changed by an older app version that gives no ids.
        body.set("save_mode","graded");
        require(open(body,one).contains("unrecorded_change=true"),"noticed");is(body,"save_mode","graded","a choice without an id");
        // No card or an empty one.
        body.choose(null,"motion","off");File empty=new File(one.getParentFile(),"C3E");
        require(open(body,empty).contains("written=true"),"an empty card gets the copy");is(body,"motion","off","empty card");
    }
    private static void camerasShareCard(File card)throws Exception{
        Body a=new Body(A,true,3),b=new Body(B,true,4);Body aBackup=a.snapshot();
        b.set("save_mode","original"); // chosen in an older app version, no id
        a.choose(card,"save_mode","raw");
        require(open(b,card).startsWith("action=none"),"another camera's settings are not taken");is(b,"save_mode","original","camera B");
        b.choose(card,"save_mode","graded");b.choose(card,"quick_capture","on");
        a.take(aBackup);open(a,card);is(a,"save_mode","raw","camera A kept its section");is(a,"quick_capture",null,"camera A");
        b.take(new Body(B,true,0));open(b,card);is(b,"save_mode","graded","camera B kept its section");
        // Two bodies without a readable serial number share one section.
        Body c=new Body("00000000000000cc",false,5),d=new Body("00000000000000cc",false,6);
        d.set("save_mode","original");Body cBackup;
        c.choose(card,"save_mode","raw");cBackup=c.snapshot();c.choose(card,"save_mode","graded");
        open(d,card);is(d,"save_mode","original","unidentified camera without a record takes nothing");
        c.take(cBackup);open(c,card);is(c,"save_mode","graded","its own ids still prove the rollback");
        d.choose(card,"motion","off");open(c,card);is(c,"save_mode","graded","the other body's line does not win");is(c,"motion",null,"the other body's line does not win");
        // More cameras than the file keeps: the newest writer is always in.
        for(int i=0;i<12;i++){Body x=new Body(String.format(Locale.US,"%016x",0x1000+i),true,100+i);x.choose(card,"save_mode","raw");require(new SettingsCopy(card).read(x.key)!=null,"camera "+i);}
    }
    private static void damagedFiles(File card)throws Exception{
        Body body=new Body(A,true,7);body.choose(card,"save_mode","raw");body.choose(card,"save_mode","graded");
        File file=new File(card,SettingsCopy.CARD_FILE);byte[] good=bytes(file);
        // Any single damaged byte or missing tail is either harmless or no copy at all.
        for(int i=0;i<good.length;i++){
            byte[] bad=good.clone();bad[i]^=1;put(file,bad);check(card,"byte "+i);
            put(file,Arrays.copyOf(good,i));check(card,"cut at "+i);
        }
        for(String text:new String[]{"","\0\0\0\0","garbage\n","[00000000000000aa]\nsave_mode=raw\nhistory=1\ncheck=0\n","version=1\n[x]\nsave_mode=raw\n"}){
            put(file,text.getBytes("UTF-8"));Body now=body.snapshot();
            require(open(now,card).contains("written=true"),"replaced: "+text);is(now,"save_mode","graded","damaged file");
            put(file,text.getBytes("UTF-8"));Body old=new Body(A,true,0);old.set("save_mode","original");
            open(old,card);is(old,"save_mode","original","a damaged file restores nothing");
        }
        // A newer app version's file is neither read nor replaced.
        byte[] newer="version=2\nanything\n".getBytes("UTF-8");put(file,newer);
        require(open(body.snapshot(),card).contains("written=false")&&Arrays.equals(newer,bytes(file)),"newer format left alone");
        file.delete();require(file.mkdir(),"a folder in its place");open(body.snapshot(),card);is(body,"save_mode","graded","folder in its place");file.delete();
        File blocked=new File(card,"FILE");put(blocked,new byte[1]);
        require(open(body.snapshot(),new File(blocked,"X")).contains("written=false"),"a card that takes nothing is no error");
    }
    private static void check(File card,String why){
        SettingsCopy.Section s=new SettingsCopy(card).read(A);
        require(s==null||"graded".equals(s.values.get("save_mode"))&&s.history.size()==2,"damaged copy accepted: "+why);
    }
    private static void interrupted(File card)throws Exception{
        Body body=new Body(A,true,8),other=new Body(B,true,9);Body backup=body.snapshot();
        other.choose(card,"save_mode","original");body.choose(card,"save_mode","raw");
        File file=new File(card,SettingsCopy.CARD_FILE),temp=new File(card,SettingsCopy.TEMP_FILE);byte[] before=bytes(file);
        body.choose(card,"save_mode","graded");byte[] after=bytes(file);
        // Power lost after the temporary file, before or after the old one went.
        for(int gone=0;gone<2;gone++){
            put(temp,after);if(gone==1)file.delete();else put(file,before);
            body.take(backup);open(body,card);is(body,"save_mode","graded","newest of the two files, old one gone="+gone);
            body.choose(card,"save_mode","graded");require(!temp.exists()&&file.isFile(),"cleaned up");
            Body o=new Body(B,true,0);open(o,card);is(o,"save_mode","original","the other camera survived");
            file.delete();put(file,after);body=new Body(A,true,8);
        }
        put(file,after);put(temp,Arrays.copyOf(after,after.length/2));body.take(backup);open(body,card);is(body,"save_mode","graded","half a temporary file");
        temp.delete();
        // An older leftover does not beat the finished file.
        put(temp,before);body.take(backup);open(body,card);is(body,"save_mode","graded","older leftover");temp.delete();
        // The app is killed at any point of a restore: the next start finishes it.
        for(int commits=0;commits<3;commits++){
            body.take(backup);body.set("save_mode","original");body.commits=commits;
            try{open(body,card);throw new AssertionError("not killed");}catch(IOException killed){}
            body.commits=-1;open(body,card);is(body,"save_mode","graded","killed after "+commits+" commits");
        }
    }
    private static void limits(File card)throws Exception{
        Body body=new Body(A,true,10);body.choose(card,"save_mode","raw");Body first=body.snapshot();
        for(int i=1;i<SettingsCopy.MAX_HISTORY;i++){body.values.put("motion",i%2==0?"on":"off");SettingsCopy.stamp(body);}
        body.choose(null,"motion","off");new SettingsCopy(card).write(body);
        require(body.history.size()==SettingsCopy.MAX_HISTORY&&new File(card,SettingsCopy.CARD_FILE).length()<5000,"bounded");
        // Too old to prove anything: the camera is believed.
        body.take(first);require(open(body,card).contains("action=write"),"no proof, no restore");
        for(String bad:new String[]{null,"","a b","a=b","x\ny","1234567890123456789012345"})require(!SettingsCopy.storable(bad),"not storable: "+bad);
        for(String good:new String[]{"16:9","large","highest","95"})require(SettingsCopy.storable(good),"storable: "+good);
    }

    /** Random use of two cameras and three cards. A camera that did not go back in
     * time must never lose a setting; one that did gets its last choice back when
     * the first card it sees was there for that choice, and the backup came before
     * it. Whatever happens, the settings are ones the user once chose. */
    private static void simulate(File base,int runs)throws Exception{
        int restores=0,proven=0;
        for(int run=0;run<runs;run++){
            Random r=new Random(run);File[] cards=new File[3];
            for(int i=0;i<3;i++)cards[i]=new File(base,"S"+run+i);
            Body[] body={new Body(A,true,run*2+1),new Body(B,true,run*2+2)},backup={body[0].snapshot(),body[1].snapshot()};
            Body[] last={body[0].snapshot(),body[1].snapshot()}; // the user's newest choices
            // back: older than the last choice; sure: the card with that choice proves it.
            boolean[] back=new boolean[2],sure=new boolean[2];int[] lastCard={-1,-1};
            List<Set<String>> known=new ArrayList<Set<String>>();
            for(int i=0;i<2;i++){known.add(new HashSet<String>());known.get(i).add("");}
            for(int step=0;step<25;step++){
                int c=r.nextInt(2),k=r.nextInt(4)-1; // -1: no card
                if(r.nextInt(3)==0){body[c].take(backup[c]);back[c]=!body[c].history.equals(last[c].history);
                    sure[c]=body[c].history.isEmpty()||last[c].history.contains(body[c].history.get(0));}
                if(k>=0){
                    SortedMap<String,String> before=body[c].settings();
                    String log=open(body[c],cards[k]);if(log.contains("action=restore"))restores++;
                    if(!back[c])require(before.equals(body[c].settings()),"run "+run+" step "+step+": a current setting was replaced: "+log);
                    else if(lastCard[c]==k&&sure[c]){
                        require(last[c].values.equals(body[c].values),"run "+run+" step "+step+": last choice not restored: "+log);
                        back[c]=false;proven++;
                    }else{sure[c]=false;if(body[c].history.equals(last[c].history))back[c]=false;}
                    require(known.get(c).contains(SettingsCopy.text(body[c].values)),"run "+run+" step "+step+": settings nobody chose");
                }
                if(r.nextBoolean()){
                    body[c].choose(k<0?null:cards[k],r.nextBoolean()?"save_mode":"fast_grading",r.nextInt(4)==0?null:"v"+run+"."+step);
                    last[c]=body[c].snapshot();lastCard[c]=k;back[c]=false;known.get(c).add(SettingsCopy.text(body[c].values));
                }
                if(r.nextInt(3)==0)backup[c]=body[c].snapshot(); // Sony's backup worked
            }
            for(File card:cards)delete(card);
        }
        require(restores>runs/2&&proven>runs/4,"the simulation went back in time: "+restores+", "+proven);
    }
    private static void wiring()throws Exception{
        File file=new File("android/app/LibraryActivity.java");if(!file.isFile())return; // on the emulator
        String s=new String(bytes(file),"UTF-8");
        int saves=0;for(int i=s.indexOf("settingChanged();");i>=0;i=s.indexOf("settingChanged();",i+1))saves++;
        require(saves==6,"every app setting is copied after it was saved: "+saves);
        int open=s.indexOf("openSettingsCopy();"),decide=s.indexOf("UiLanguage.decide(");
        require(open>decide&&open<s.indexOf("library=new LutLibrary("),"restored before the first page");
    }
    private static byte[] bytes(File f)throws IOException{byte[] b=new byte[(int)f.length()];DataInputStream in=new DataInputStream(new FileInputStream(f));try{in.readFully(b);}finally{in.close();}return b;}
    private static void put(File f,byte[] data)throws IOException{OutputStream out=new FileOutputStream(f);try{out.write(data);}finally{out.close();}}
    private static void delete(File f){File[] c=f.listFiles();if(c!=null)for(File x:c)delete(x);f.delete();}
}

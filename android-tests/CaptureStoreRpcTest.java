package io.github.englandlobster.lutcamera;

import java.io.*;
import java.util.concurrent.*;

/** A native-call worker is held while an independent observer waits without SD IO.
 * Neither a callback nor a timeout may transfer that worker's ownership. */
public final class CaptureStoreRpcTest {
    private static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
    private static void write(File file,byte[] bytes)throws IOException{FileOutputStream o=new FileOutputStream(file);try{o.write(bytes);}finally{o.close();}}
    private static byte[] jpeg()throws IOException{
        ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(b);
        d.writeShort(0xffd8);d.writeShort(0xffc0);d.writeShort(17);d.writeByte(8);d.writeShort(4000);d.writeShort(6000);d.writeByte(3);
        d.write(new byte[]{1,0x22,0,2,0x11,1,3,0x11,1});d.writeShort(0xffda);d.writeShort(12);d.write(new byte[]{3,1,0,2,0,3,0,0,63,0});d.write(new byte[]{12,34,56});d.writeShort(0xffd9);return b.toByteArray();
    }
    public static void main(String[] args)throws Exception{
        if(args.length==2&&args[0].startsWith("--")){
            File dir=new File(args[1]);if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("fixture directory");
            String boot="11111111-1111-1111-1111-111111111111";
            CaptureRecoveryFence owner=new CaptureRecoveryFence(dir,boot,"writer-process");
            if(args[0].equals("--write-fence")){owner.acquire();System.out.println("PASS persisted fence before writer process exits");return;}
            if(!args[0].equals("--read-fence"))throw new IllegalArgumentException();
            CaptureRecoveryFence reader=new CaptureRecoveryFence(dir,boot,"reader-process");
            check(reader.blocked(),"fence survives actual writer process exit");reader.released();check(reader.blocked(),"other process cannot clear");
            owner.released();check(!reader.blocked(),"test owner cleanup");remove(dir);
            System.out.println("PASS second process observes fence after writer death; no unsafe reopen");return;
        }
        File base=File.createTempFile("store-rpc-","",args.length==0?null:new File(args[0]));check(base.delete()&&base.mkdir(),"scratch");
        try{
            for(boolean modern:new boolean[]{false,true})for(boolean stopping:new boolean[]{false,true}){
                File sd=new File(base,"case-"+modern+stopping),dcim=new File(sd,"DCIM/100MSDCF");check(dcim.mkdirs(),"dcim");
                final PhotoFiles files=new PhotoFiles(sd);files.expect(new CaptureGeometry(6000,4000));
                final boolean[] indexed={false};final int[] queries={0};
                final CaptureStoreCompletion completion=new CaptureStoreCompletion(files,new CaptureStoreCompletion.Registration(){
                    public void begin(){}public void accepted(File file){}public PhotoIndex.Entry saved()throws IOException{
                        queries[0]++;return indexed[0]?new PhotoIndex.Entry("avindex://test/00000000-default/00000000-00000001",1,100,1):null;
                    }
                },modern);
                final long token=completion.begin(0);final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
                Thread worker=new Thread(new Runnable(){public void run(){completion.rpcStarted(token);entered.countDown();try{release.await();}catch(InterruptedException e){throw new AssertionError(e);}finally{completion.rpcReturned(token);}}},"blocked-store");
                worker.setDaemon(true);worker.start();check(entered.await(2,TimeUnit.SECONDS),"worker entered");
                try{
                    check(completion.overdue(token,30001)&&completion.pending()&&completion.rpcActive(),"timeout retains in-flight ownership");
                    boolean cancelRefused=false;try{completion.cancel();}catch(IllegalStateException e){cancelRefused=true;}check(cancelRefused,"timeout cannot cancel JNI ownership");
                    if(stopping)completion.requestStop();
                    File file=new File(dcim,"DSC00001.JPG");write(file,jpeg());indexed[0]=true;
                    if(modern)completion.notified(token,"DCIM/100MSDCF/","DSC00001.JPG");
                    completion.poll(token,31000);check(completion.poll(token,32000)==null,"file alone cannot advance JNI call");
                    check(!completion.confirmed()&&completion.pending()&&worker.isAlive()&&queries[0]==0,"blocked RPC performs no index or target-file reads");
                    boolean refused=false;try{completion.begin(33000);}catch(IllegalStateException e){refused=true;}check(refused,"no concurrent resubmission");
                }finally{release.countDown();worker.join(2000);}
                check(!worker.isAlive(),"late RPC return drains worker");
                CaptureStoreCompletion.Receipt result=completion.poll(token,39800);
                if(modern)check(result!=null,"named receipt confirms as soon as the RPC has returned");
                else{check(result==null,"late RPC return still requires stable indexed file");result=completion.poll(token,40000);}
                check(result!=null&&result.stopRequested==stopping&&!completion.pending(),"late return completes exactly once respecting stop");
                files.accepted(result.file);completion.notified(token,"DCIM/100MSDCF/","DSC00001.JPG");
                check(completion.poll(token,41000)==null,"late duplicate ignored");
                System.out.println("PASS blocked store modern="+modern+" stop="+stopping);
            }
            String boot="11111111-1111-1111-1111-111111111111",next="22222222-2222-2222-2222-222222222222";
            CaptureRecoveryFence owner=new CaptureRecoveryFence(base,boot,"owner"),other=new CaptureRecoveryFence(base,boot,"new-process");
            check(!owner.blocked(),"initially clear");owner.acquire();owner.acquire();check(other.blocked(),"restart cannot bypass live/persisted owner");
            boolean refused=false;try{other.acquire();}catch(IOException e){refused=true;}check(refused,"second process rejected");other.released();check(owner.blocked(),"non-owner cannot clear");
            owner.snapshot("rpc_active=true disk_confirmed=true");check(CaptureRecoveryFence.snapshot(base).contains("rpc_active=true"),"private snapshot readable without SD");
            owner.released();check(!other.blocked(),"confirmed cleanup permits fresh entry");owner.acquire();
            CaptureRecoveryFence reboot=new CaptureRecoveryFence(base,next,"after-reboot");check(!reboot.blocked(),"new kernel boot resets AV scope");reboot.acquire();owner.released();check(reboot.blocked(),"old owner cannot erase newer boot fence");reboot.released();
            write(new File(base,"CAPTURE.PENDING"),new byte[]{1,2});check(other.blocked()&&other.blocked(),"damaged record is held");check(!reboot.blocked(),"but not beyond the next boot");
            ownerProcess(base,boot);
            System.out.println("PASS capture ownership fence: timeout, process death/reentry, owner-only cleanup, reboot, stale owner, corrupt record, private diagnostics");
        }finally{remove(base);}
    }
    private static void stat(File proc,String process,String name,String state,int start)throws IOException{
        File dir=new File(proc,process);dir.mkdirs();StringBuilder line=new StringBuilder((process.equals("self")?"77":process)+" ("+name+") "+state);
        for(int field=4;field<=21;field++)line.append(" 0");
        write(new File(dir,"stat"),(line+" "+start+" 0 0\n").getBytes("UTF-8"));
    }
    /** Switching the camera off is often a suspend with the same boot id, so a
     * record whose process has ended must not wait for a new one. */
    private static void ownerProcess(File base,String boot)throws Exception{
        File proc=new File(base,"proc"),dir=new File(base,"owner");check(dir.mkdirs(),"owner dir");
        stat(proc,"self","library",  "S",50);stat(proc,"501","camera (cap) x","S",9000);
        String name=CaptureRecoveryFence.owner(proc,"501");check(name.endsWith("-p501-9000")&&name.length()<=80,"owner names its process: "+name);
        CaptureRecoveryFence owner=new CaptureRecoveryFence(dir,boot,name,proc);owner.acquire();owner.snapshot("stage=native_store");
        final long grace=CaptureRecoveryFence.OWNER_GONE_MS;
        CaptureRecoveryFence library=new CaptureRecoveryFence(dir,boot,"library",proc);
        check(library.blocked(0)&&library.blocked(grace*100),"a running owner holds as long as it runs");
        check(library.describe().contains("owner_process=running")&&library.describe().contains("stage=native_store"),library.describe());
        remove(new File(proc,"501"));
        long at=grace*200;check(library.blocked(at)&&library.blocked(at+grace-1),"the camera gets time to finish the photo it has");
        check(library.cleared().length()==0,"nothing dropped yet");
        library=new CaptureRecoveryFence(dir,boot,"library-2",proc); // a new look every 3 s
        check(!library.blocked(at+grace)&&library.cleared().contains("stage=native_store"),"ended owner's record dropped with its last wait state");
        check(!library.blocked(at+grace)&&CaptureRecoveryFence.snapshot(dir).contains("owner process ended"),"stays clear");
        // Process id used again by something else.
        stat(proc,"501","camera","S",9000);owner.acquire();stat(proc,"501","other","S",9100);
        check(library.blocked(at*2)&&!library.blocked(at*2+grace),"a reused process id is not the owner");
        // A record of an earlier version names no process: as before.
        new CaptureRecoveryFence(dir,boot,"11111111-2222-3333-4444-555555555555",proc).acquire();
        check(library.blocked(at*3)&&library.blocked(at*9),"record without a process waits for its owner or a new boot");
        new File(dir,"CAPTURE.PENDING").delete();
        // Unreadable process states prove nothing.
        stat(proc,"501","camera","S",9000);owner.acquire();remove(proc);
        check(library.blocked(at*10)&&library.blocked(at*20),"no /proc, no conclusion");
        check(CaptureRecoveryFence.local(dir)!=null,"real /proc readable");
        System.out.println("PASS fence of an ended capture process is dropped after "+grace+" ms, in the same boot");
    }
    private static void remove(File file){File[] children=file.listFiles();if(children!=null)for(File child:children)remove(child);file.delete();}
}

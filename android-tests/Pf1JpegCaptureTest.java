package io.github.englandlobster.lutcamera;

import java.io.*;

public final class Pf1JpegCaptureTest {
    private static final CaptureGeometry SIZE=new CaptureGeometry(4912,3264);
    private static final byte[] HEADER={(byte)255,(byte)216,(byte)255,(byte)192,0,17,8,12,(byte)192,19,48,3,
        1,17,0,2,17,0,3,17,0,(byte)255,(byte)218,0,8,1,1,0,0,63,0};
    private static void check(boolean value,String detail){if(!value)throw new AssertionError(detail);}
    private static void jpeg(File file,int pixel,boolean eoi)throws IOException {
        FileOutputStream out=new FileOutputStream(file);
        try{out.write(HEADER);out.write(pixel);if(eoi){out.write(255);out.write(217);}out.getFD().sync();}
        finally{out.close();}
    }
    private static int pixel(File file)throws IOException{
        RandomAccessFile in=new RandomAccessFile(file,"r");
        try{in.seek(HEADER.length);return in.read();}finally{in.close();}
    }
    private static void clear(File f){
        File[] children=f.listFiles();if(children!=null)for(File child:children)clear(child);
        f.delete();
    }
    private static final class Time implements Pf1JpegCapture.Clock {
        long now;
        public long now(){return now;}
        public void sleep(long ms){now+=ms;}
    }

    public static void main(String[] args)throws Exception{
        File root=new File(args.length==0?"out":args[0],"pf1-dcim-"+System.nanoTime()).getCanonicalFile();
        check(root.mkdirs(),"make card");
        try {exercise(root);}finally{clear(root);}
        System.out.println("PASS_PF1_DCIM snapshot, ARW ignored, stability, EOI, timeout, ambiguity, atomic replace and pair");
    }

    private static void exercise(File root)throws Exception{
        Pf1JpegCapture finder=new Pf1JpegCapture(root,SIZE);
        finder.snapshot(); // a blank formatted card
        File dir=new File(root,"DCIM/100MSDCF");
        check(dir.mkdirs(),"make first DCF folder");
        jpeg(new File(dir,"DSC00001.ARW"),1,true);
        check(finder.poll()==null,"ARW ignored");
        File source=new File(dir,"DSC00001.jpeg");
        jpeg(source,10,false);
        check(finder.poll()==null&&finder.poll()==null,"stable JPEG without EOI ignored");
        Time timeout=new Time();
        try{finder.await(timeout,600);throw new AssertionError("incomplete JPEG accepted");}
        catch(IOException expected){check(timeout.now==600,"bounded wait");}
        jpeg(source,10,true);
        check(finder.poll()==null,"changed size must settle");
        Pf1JpegCapture.Shot shot=finder.poll();
        check(shot!=null&&shot.file.equals(source),"new completed JPEG");

        final int[] saved={0};
        Pf1JpegCapture.Progress finishing=new Pf1JpegCapture.Progress(){public void saving(){saved[0]++;}};
        Pf1JpegCapture.Encoder good=new Pf1JpegCapture.Encoder(){public void encode(File input,File temporary)throws Exception{
            check(input.getParentFile().equals(temporary.getParentFile()),"same directory transaction");
            check(pixel(input)==10,"original still available during encode");
            jpeg(temporary,50,true);
        }};
        try{
            finder.publish(shot,false,new Pf1JpegCapture.Encoder(){public void encode(File input,File temp)throws Exception{
                jpeg(temp,90,false);
            }},finishing);
            throw new AssertionError("partial output published");
        }catch(IOException expected){check(pixel(source)==10&&dir.list().length==2,"partial output removed");}
        File paired=finder.publish(shot,true,good,finishing);
        check(!paired.equals(source)&&Pf1JpegCapture.owns(paired)&&pixel(source)==10&&pixel(paired)==50,"distinct original and graded");
        check(finder.publish(shot,false,good,finishing).equals(source)&&pixel(source)==50,"atomic in-place replacement");
        check(dir.list().length==3&&saved[0]==3,"no temporary artifacts");

        finder.snapshot();
        check(finder.poll()==null,"existing JPEGs excluded");
        jpeg(paired,51,true);paired.setLastModified(System.currentTimeMillis()+4000);
        check(finder.poll()==null,"app-owned JPEG excluded");
        jpeg(source,30,true);check(source.setLastModified(System.currentTimeMillis()+8000),"update DCF mtime");
        check(finder.poll()==null,"reused path settles");
        check(finder.poll().file.equals(source),"same-length rewrite identified by mtime");
        jpeg(new File(dir,"DSC00002.JPG"),20,true);
        try{finder.poll();throw new AssertionError("ambiguous exposure accepted");}
        catch(IOException expected){check(expected.getMessage().contains("more than one"),"ambiguity recognized");}
    }
}

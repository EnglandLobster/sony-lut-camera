package io.github.englandlobster.lutcamera;

import android.graphics.Bitmap;
import android.os.SystemClock;
import java.io.*;

/** The production encoder and publisher on the API10 vfat card at 24 MiB. */
public final class Pf1NativeJpegSmoke {
    private static void check(boolean yes,String context){if(!yes)throw new AssertionError(context);}
    private static void copy(File file,File target)throws IOException{
        FileInputStream in=new FileInputStream(file);
        try{
            FileOutputStream out=new FileOutputStream(target);
            try{
                byte[] buffer=new byte[65536];int size;
                while((size=in.read(buffer))!=-1)out.write(buffer,0,size);
                out.getFD().sync();
            }finally{out.close();}
        }finally{in.close();}
    }
    public static void main(String[] args)throws Exception{
        Runtime runtime=Runtime.getRuntime();
        check(runtime.maxMemory()==24L*1024*1024,"24 MiB actual Dalvik heap");
        File fixtures=new File(args[0]),card=new File(args[1],"PF1TEST"),dir=new File(card,"DCIM/100MSDCF");
        check(dir.mkdirs(),"fixture directory on vfat");
        File lut=new File(fixtures,"GRADE.CUB"),bin=new File(fixtures,"GRADE.LBC");
        check(Native.compileLut(lut.getPath(),bin.getPath(),args[2])==2,"compiled 3D cube");
        final long engine=Native.createCompiled(lut.getPath(),bin.getPath(),args[2],1);
        final Bitmap original=Bitmap.createBitmap(750,498,Bitmap.Config.ARGB_8888);
        final Bitmap graded=Bitmap.createBitmap(750,498,Bitmap.Config.ARGB_8888);
        Pf1JpegCapture capture=new Pf1JpegCapture(card,new CaptureGeometry(4912,3264));
        File source=new File(dir,"DSC00001.JPG"),output=null;
        try{
            capture.snapshot();
            copy(new File(fixtures,"SOURCE.JPG"),source);
            Pf1JpegCapture.Shot shot=capture.await(new Pf1JpegCapture.Clock(){
                public long now(){return SystemClock.elapsedRealtime();}
                public void sleep(long ms)throws InterruptedException{Thread.sleep(ms);}
            },3000);
            Pf1JpegCapture.Progress save=new Pf1JpegCapture.Progress(){public void saving(){}};
            Pf1JpegCapture.Encoder blend=new Pf1JpegCapture.Encoder(){public void encode(File in,File temp){
                System.out.println(Native.fileWithReview(engine,in.getPath(),temp.getPath(),50,original,graded));
            }};
            output=capture.publish(shot,true,blend,save);
            int left=original.getPixel(375,249),right=graded.getPixel(375,249);
            int red=left>>16&255,gradedRed=right>>16&255;
            check(red>=58&&red<=66&&gradedRed==(red+204+1)/2,"fused source and 50% review");
            check(JpegPreview.orientation(output)==6&&source.isFile(),"orientation and original on vfat");
            check(capture.publish(shot,false,blend,save).equals(source)&&JpegPreview.orientation(source)==6,"vfat rename replaces atomically");
            check(dir.list().length==2,"no partial files");
            System.out.println("PASS_PF1_API10_STREAM size=4912x3264 heap="+runtime.maxMemory()+" output_bytes="+source.length());
        }finally{
            original.recycle();graded.recycle();Native.destroy(engine);
            if(output!=null)output.delete();
            source.delete();dir.delete();dir.getParentFile().delete();card.delete();bin.delete();
        }
    }
}

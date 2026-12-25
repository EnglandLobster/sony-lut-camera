package io.github.englandlobster.lutcamera;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** What the import scan says about names the camera lists but will not open.
 * A dangling link plays FuFsys on an exFAT card: listed, but no stat finds it. */
public final class LutScanNamesTest {
    private static void require(boolean condition,String why){if(!condition)throw new AssertionError(why);}
    private static void write(File f)throws IOException{Files.write(f.toPath(),"LUT_3D_SIZE 2\n".getBytes("US-ASCII"));}
    private static void refuse(File f)throws IOException{Files.createSymbolicLink(f.toPath(),Paths.get("/nonexistent/lut"));}
    private static List<String> names(List<File> files){List<String> n=new ArrayList<String>();for(File f:files)n.add(f.getName());return n;}
    public static void main(String[] args)throws Exception{
        File base=Files.createTempDirectory("lut-names-").toFile();
        try{
            File sd=new File(base,"A"),luts=new File(sd,"LUTS");require(luts.mkdirs(),"card");
            write(new File(luts,"FUJI3513.CUB"));write(new File(luts,"CV-FUJ~1.CUB"));write(new File(luts,"small.cube"));
            refuse(new File(luts,"CV-Fuji-3513-V1.cube"));refuse(new File(luts,"fuji.cub"));
            refuse(new File(luts,"notes.txt"));refuse(new File(luts,"._CV-Fuji-3513-V1.cube"));write(new File(luts,"._small.cube"));
            require(new File(luts,"FOLDER.CUB").mkdir(),"folder with a LUT name");
            LutLibrary.CardScan scan=LutLibrary.scanCard(sd);
            require(names(scan.files).equals(Arrays.asList("CV-FUJ~1.CUB","FUJI3513.CUB","small.cube")),"openable LUTs, FAT32 aliases included: "+names(scan.files));
            require(scan.closed.equals(Arrays.asList("CV-Fuji-3513-V1.cube","fuji.cub")),"refused names, no companions or other files: "+scan.closed);
            require(scan.folder==null&&names(LutLibrary.scanImports(sd)).equals(names(scan.files)),"folder fine, importable list unchanged");

            // Chinese names are listed as '#': kept when they open.
            write(new File(luts,"#1.CUB"));File hash=new File(luts,"##.CUB");write(hash);
            boolean unreadable=hash.setReadable(false)&&!hash.canRead(); // not when the tests run as root
            scan=LutLibrary.scanCard(sd);
            require(names(scan.files).contains("#1.CUB"),"'#' that opens stays importable");
            if(unreadable)require(scan.closed.contains("##.CUB")&&!names(scan.files).contains("##.CUB"),"'#' that does not open is reported");

            // Folder written as "Luts": listed, not openable; LUTS must not be created beside it.
            File other=new File(base,"B");require(other.mkdirs(),"card B");refuse(new File(other,"Luts"));
            scan=LutLibrary.scanCard(other);
            require("Luts".equals(scan.folder)&&scan.files.isEmpty()&&scan.closed.isEmpty(),"folder name reported");
            require(!new File(other,"LUTS").exists(),"no second folder");
            File lut=new File(other,"LUT");require(lut.mkdir(),"LUT");write(new File(lut,"A.CUB"));
            scan=LutLibrary.scanCard(other);require("Luts".equals(scan.folder)&&names(scan.files).equals(Arrays.asList("A.CUB")),"other folder still scanned");

            // New card: the folder is created, nothing to report.
            File fresh=new File(base,"C");require(fresh.mkdirs(),"card C");scan=LutLibrary.scanCard(fresh);
            require(scan.files.isEmpty()&&scan.closed.isEmpty()&&scan.folder==null&&new File(fresh,"LUTS").isDirectory(),"new card");

            // Card pulled while listing: an error, not a naming hint.
            final File gone=new File(base,"D/LUTS");require(gone.mkdirs(),"card D");
            File pulled=new File(gone.getPath()){int asked;
                @Override public File[] listFiles(){return new File[]{new File(gone,"X.CUB")};}
                @Override public boolean isDirectory(){return asked++==0;}};
            try{LutLibrary.scan(pulled);throw new AssertionError("pulled card accepted");}catch(IOException expected){}
            System.out.println("PASS lut scan names");
        }finally{Process p=new ProcessBuilder("rm","-rf",base.getPath()).start();p.waitFor();}
    }
}

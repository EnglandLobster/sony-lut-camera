package io.github.englandlobster.lutcamera;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** Snapshot and publish camera-owned JPEGs. One work thread owns the snapshot
 * and one exposure owns its candidate until processing has finished. */
final class Pf1JpegCapture {
    private static final Pattern DCF_DIRECTORY=Pattern.compile("[0-9]{3}[A-Z0-9_]{5}");
    private static final Pattern JPEG=Pattern.compile("[A-Z0-9_]{1,8}\\.JPE?G",Pattern.CASE_INSENSITIVE);
    // Ends in a letter, outside the camera's four-digit file-number namespace.
    private static final Pattern APP_PHOTO=Pattern.compile("L[0-9A-F]{6}L\\.JPG");
    static final long POLL_MS=250, WRITE_TIMEOUT_MS=25000;

    interface Clock {long now();void sleep(long millis)throws InterruptedException;}
    interface Encoder {void encode(File source,File temporary)throws Exception;}
    interface Progress {void saving();}
    private interface Visitor {void visit(File file)throws IOException;}

    static final class Stamp {
        final long size,mtime;
        Stamp(File file){size=file.length();mtime=file.lastModified();}
        boolean same(Stamp other){return other!=null&&size==other.size&&mtime==other.mtime;}
    }

    static final class Shot {
        final File file;
        final Stamp stamp;
        Shot(File file,Stamp stamp){this.file=file;this.stamp=stamp;}
    }

    private final File dcim,sd;
    private final CaptureGeometry geometry;
    private Map<File,Stamp> before;
    private Shot previous;

    Pf1JpegCapture(File sd, CaptureGeometry geometry)throws IOException {
        this.sd=sd.getCanonicalFile();
        dcim=new File(this.sd,"DCIM");
        this.geometry=geometry;
    }

    void snapshot()throws IOException {
        final Map<File,Stamp> photos=new HashMap<File,Stamp>();
        scan(new Visitor(){public void visit(File file){photos.put(file,new Stamp(file));}},true);
        before=photos;
        previous=null;
    }

    private void scan(Visitor visitor,boolean snapshot)throws IOException {
        if(!sd.isDirectory())throw new IOException("SD card unavailable");
        if(!dcim.exists())return; // the first shot can create DCIM
        if(!dcim.equals(dcim.getCanonicalFile()))throw new IOException("DCIM outside SD card");
        for(File dir:list(dcim,snapshot)){
            if(!DCF_DIRECTORY.matcher(dir.getName()).matches()||!dir.isDirectory())continue;
            if(!dir.equals(dir.getCanonicalFile()))throw new IOException("invalid DCF folder");
            for(File file:list(dir,snapshot))
                if(JPEG.matcher(file.getName()).matches()&&!owns(file))visitor.visit(file);
        }
    }

    private static File[] list(File directory,boolean snapshot)throws IOException{
        File[] files=directory.listFiles();
        if(files!=null)return files;
        if(snapshot){
            // FuFsys can return null for an empty directory. Make an empty
            // baseline provable without assuming an I/O error means empty.
            File probe=new File(directory,temporaryStem()+".TMP");
            if(probe.createNewFile())try{files=directory.listFiles();}
            finally{if(!probe.delete())throw new IOException("cannot remove DCIM probe");}
        }
        if(files==null)throw new IOException("cannot read "+directory.getName());
        return files;
    }

    private final class Discovery implements Visitor {
        Shot candidate;
        public void visit(File file)throws IOException{
            Stamp stamp=new Stamp(file);
            if(stamp.same(before.get(file))||!file.isFile())return;
            // A new file or a reused DCF path with a distinct size/time.
            if(candidate!=null)throw new AmbiguousShot();
            candidate=new Shot(file,stamp);
        }
    }

    Shot poll()throws IOException {
        if(before==null)throw new IllegalStateException("camera JPEG snapshot missing");
        Discovery fresh=new Discovery();
        scan(fresh,false);
        Shot candidate=fresh.candidate;
        Shot prior=previous;
        previous=candidate;
        if(candidate==null||prior==null||!prior.file.equals(candidate.file)||!candidate.stamp.same(prior.stamp)
                ||candidate.stamp.size<4)return null;
        File file=candidate.file;
        if(!file.equals(file.getCanonicalFile()))throw new IOException("invalid DCF photo path");
        if(!complete(file)||!candidate.stamp.same(new Stamp(file)))return null;
        return candidate;
    }

    private static final class AmbiguousShot extends IOException {
        AmbiguousShot(){super("more than one camera JPEG changed");}
    }

    Shot await(Clock clock,long timeoutMs)throws IOException,InterruptedException {
        long deadline=clock.now()+timeoutMs;
        IOException lastError=null;
        do {
            try {
                Shot shot=poll();
                if(shot!=null){
                    before=null;previous=null;
                    return shot;
                }
            }catch(AmbiguousShot unsafe){throw unsafe;}
            catch(IOException pending){lastError=pending;previous=null;}
            long remaining=deadline-clock.now();
            if(remaining<=0)break;
            clock.sleep(Math.min(POLL_MS,remaining));
        }while(true);
        throw new IOException("camera JPEG did not finish within "+timeoutMs+" ms",lastError);
    }

    File publish(Shot shot,boolean keepOriginal,Encoder encoder,Progress progress)throws Exception {
        File source=shot.file,dir=source.getParentFile(),temporary,destination;
        do {
            String token=temporaryStem();
            temporary=new File(dir,token+".TMP");
            destination=keepOriginal?new File(dir,token+".JPG"):source;
        }while(temporary.exists()||(keepOriginal&&destination.exists()));

        // The encoder uses exclusive creation and syncs the completed file.
        // Same-folder rename publishes it in one operation. The native photo
        // stays at its original path until that rename has succeeded.
        try {
            requireUnchanged(shot);
            encoder.encode(source,temporary);
            progress.saving();
            if(!complete(temporary))throw new IOException("graded JPEG is incomplete");
            requireUnchanged(shot);
            if((keepOriginal&&destination.exists())||!temporary.renameTo(destination))
                throw new IOException("cannot publish graded JPEG");
            return destination;
        }finally{
            if(temporary.exists())temporary.delete();
        }
    }

    private static void requireUnchanged(Shot shot)throws IOException{
        if(!shot.file.equals(shot.file.getCanonicalFile())||!shot.file.isFile()||!shot.stamp.same(new Stamp(shot.file)))
            throw new IOException("camera JPEG changed during processing");
    }

    private boolean complete(File file)throws IOException{
        return PhotoFiles.jpegHeader(file,geometry.width,geometry.height)&&PhotoFiles.jpegEnds(file);
    }

    private static String temporaryStem(){
        return "L"+UUID.randomUUID().toString().substring(0,6).toUpperCase(Locale.US)+"L";
    }

    static boolean owns(File file){return APP_PHOTO.matcher(file.getName()).matches();}
}

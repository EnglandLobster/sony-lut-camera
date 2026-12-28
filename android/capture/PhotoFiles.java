package io.github.englandlobster.lutcamera;

import java.io.*;
import java.util.*;
import java.util.regex.Pattern;

/** Discover only new files of the expected camera format; never mutate DCIM. */
final class PhotoFiles {
    private static final Pattern DCF_DIRECTORY=Pattern.compile("[0-9]{3}[A-Z0-9_]{5}");
    private static final Pattern DCF_JPEG=Pattern.compile("[A-Z0-9_]{4}[0-9]{4}\\.JPG");
    private static final Pattern DCF_NAME=Pattern.compile("[A-Z0-9_]{4}[0-9]{4}\\.(JPG|ARW)");
    enum Format { JPEG(".JPG"), ARW(".ARW");
        final String suffix;Format(String suffix){this.suffix=suffix;}
    }
    private final File dcim;
    private final Format format;
    private final Set<String> known=new HashSet<String>();
    private String candidate,stored;
    private long length=-1,modified=-1;
    private File indexedFile;
    private int indexedFolder,indexedNumber;
    private long lookupAt=-1,validationAt=-1;
    private String completeBy="none";
    // Legacy stores without a named receipt: exact DCF identities Sony can
    // assign next, each verified absent before the store was submitted.
    private int[][] predicted;
    private File predictedFile;
    private long predictedLookupAt=-1;
    private String predictionNote="none";
    private volatile CaptureGeometry[] geometries=new CaptureGeometry[0];
    void expect(CaptureGeometry... values){geometries=values;}
    PhotoFiles(File sd) throws IOException {
        this(sd,Format.JPEG);
    }
    PhotoFiles(File sd,Format format) throws IOException {
        this(sd,format,true);
    }
    PhotoFiles(File sd,Format format,boolean snapshot) throws IOException {
        this.format=format;
        if(!sd.isDirectory())throw new IOException("SD folder unavailable");
        dcim=new File(sd,"DCIM").getCanonicalFile();
        // Product capture discovers Sony-created files by receipt/index. A new
        // card need not contain DCIM yet; Sony owns creation of its photo tree.
        // Snapshot-based diagnostic paths still require an existing directory.
        if((snapshot||dcim.exists())&&!dcim.isDirectory())throw new IOException("DCIM directory unavailable");
        if(snapshot)refresh();
    }
    private List<File> imageFiles() throws IOException {
        List<File> found=new ArrayList<File>();File[] dirs=dcim.listFiles();
        if(dirs==null)throw new IOException("cannot read DCIM");
        for(File dir:dirs)if(dir.isDirectory()) {
            File[] files=dir.listFiles();if(files==null)throw new IOException("cannot read "+dir.getName());
            for(File f:files)if(f.isFile() && f.getName().toUpperCase(Locale.US).endsWith(format.suffix)) {
                File real=f.getCanonicalFile();
                if(!real.getPath().startsWith(dcim.getPath()+File.separator))throw new IOException("photo outside DCIM");
                found.add(real);
            }
        }
        return found;
    }
    synchronized void refresh() throws IOException {
        known.clear();for(File f:imageFiles())known.add(f.getPath());resetCandidate();
    }
    synchronized void resetCandidate(){candidate=null;length=-1;modified=-1;indexedFile=null;lookupAt=-1;validationAt=-1;completeBy="none";
        predicted=null;predictedFile=null;predictedLookupAt=-1;predictionNote="none";}
    /** Sony numbers the next photo after the newest one: same folder, a new folder
     * (date form or full folder) with the series number, or a new folder at 0001.
     * The base can disagree with the card: an index record whose file was deleted
     * outside the camera, or files newer than the published index. Sony may number
     * from its own counter or after the highest file present, so the identities
     * after the highest DCF number in the base's folder are added to the base's own.
     * When the base names no file on the card, its predecessor is added too: after
     * the newest photos were deleted in camera playback, ILCE-6000 3.21 field logs
     * (PR #7) show the camera writing just before the still-advanced, now missing
     * index head, far above the folder's newest file. The missing head itself is
     * added as well: ILCE-7R 3.20 writes its next photo at a missing index head's
     * own number (NAS a7r1 report, beta.3: heads 4087 and 4089 were written as
     * such), and after its newest photo was deleted the head ran two ahead of the
     * folder's newest file (head 4090, newest 4088), where neither successor
     * reaches it and the store stayed unconfirmed until the camera was switched off.
     * That includes a head at the first number of a folder not yet on the card: the
     * same body, after being off a long time, already heads the index with 103/1 and
     * writes its next photo there (NAS A7R 用户 report, beta.1), which has no predecessor.
     * Keep only identities absent now; a pre-existing file can never confirm a store,
     * and exactly one candidate may appear. */
    synchronized void predictAfter(int folder,int file){
        predicted=null;predictedFile=null;predictedLookupAt=-1;
        if(format!=Format.JPEG||folder<100||folder>999||file<1||file>9999){predictionNote="unsupported_base";return;}
        StringBuilder note=new StringBuilder("after=").append(folder).append('/').append(file);
        List<int[]> next=new ArrayList<int[]>(),absent=new ArrayList<int[]>();
        long begin=System.nanoTime();
        try{
            addAfter(next,folder,file);
            int newest=dcim.isDirectory()?newestNumber(folder):-1;
            if(newest>0&&newest!=file){addAfter(next,folder,newest);note.append(" folder_max=").append(folder).append('/').append(newest);}
            boolean headMissing=dcim.isDirectory()&&resolveNumbers(folder,file)==null;
            if(headMissing){addBefore(next,folder,file);addIdentity(next,folder,file);if(folder<999)addIdentity(next,folder+1,file);
                if(file>1)note.append(" before_head=").append(folder).append('/').append(file-1);
                else note.append(" head_missing=").append(folder).append('/').append(file);}
            note.append(" candidates=");
            for(int[] identity:next){
                boolean exists=dcim.isDirectory()&&resolveNumbers(identity[0],identity[1])!=null;
                if(!exists)absent.add(identity);
                note.append(identity[0]).append('/').append(identity[1]).append(exists?":exists,":",");
            }
        }catch(IOException error){predictionNote="unavailable: "+error.getMessage();return;}
        predicted=absent.toArray(new int[absent.size()][]);
        predictionNote=note.append(" check_ms=").append((System.nanoTime()-begin)/1000000).toString();
    }
    private static void addAfter(List<int[]> next,int folder,int file){
        if(file<9999)addIdentity(next,folder,file+1);
        if(folder<999){if(file<9999)addIdentity(next,folder+1,file+1);addIdentity(next,folder+1,1);}
    }
    private static void addBefore(List<int[]> next,int folder,int file){
        if(file>1)addIdentity(next,folder,file-1);
        if(folder<999&&file>1)addIdentity(next,folder+1,file-1);
    }
    private static void addIdentity(List<int[]> next,int folder,int file){
        for(int[] identity:next)if(identity[0]==folder&&identity[1]==file)return;
        next.add(new int[]{folder,file});
    }
    /** Highest DCF number (JPEG or RAW) in one folder, from a single listing; -1 when absent. */
    private int newestNumber(int folderNumber)throws IOException{
        File folder=dcfFolder(folderNumber);if(folder==null)return -1;
        String[] names=folder.list();if(names==null)throw new IOException("cannot read indexed DCF folder");
        int newest=-1;
        for(String name:names)if(DCF_NAME.matcher(name).matches())newest=Math.max(newest,Integer.parseInt(name.substring(4,8)));
        return newest;
    }
    synchronized boolean predicting(){return predicted!=null&&predicted.length>0;}
    synchronized boolean predictedFound(){return predictedFile!=null;}
    synchronized String prediction(){return predictionNote+(predictedFile==null?"":" found="+predictedFile.getName());}
    /** Poll only the predicted DCF identities; exactly one may appear. */
    synchronized File pollPredicted(long now)throws IOException{
        if(!predicting())return null;
        if(predictedFile==null){
            if(predictedLookupAt>=0&&now-predictedLookupAt<1000)return null;
            predictedLookupAt=now;File found=null;
            for(int[] identity:predicted){
                File file=resolveNumbers(identity[0],identity[1]);if(file==null)continue;
                if(found!=null)throw new IOException("ambiguous predicted DCF photo: "+found.getName()+", "+file.getName());
                found=file;
            }
            if(found==null)return null;
            predictedFile=found;candidate=null;length=-1;modified=-1;validationAt=-1;
        }
        return pollComplete(predictedFile,now);
    }
    synchronized File pollNotified(long now)throws IOException{
        File file=pollStored();
        if(file==null)return null;
        // Sony's completed-store event names a finished file: its closing
        // marker confirms that at once. Otherwise wait as an unnotified store does.
        if(format==Format.JPEG&&jpegEnds(file)){completeBy="tail";return file;}
        return pollComplete(file,now);
    }
    /** How the last store was found complete: tail, scan or none. */
    synchronized String completeBy(){return completeBy;}
    /** Locate only the indexed DCF identity. Never stat/open unrelated photos. */
    synchronized File pollIndexed(PhotoIndex.Entry entry,long now)throws IOException{
        if(format!=Format.JPEG)throw new IOException("indexed store requires JPEG");
        if(stored!=null){File notice=new File(stored);
            if(!dcfMatch(notice.getParentFile().getName(),notice.getName(),entry))stored=null;
        }
        if(indexedFile==null||indexedFolder!=entry.folder||indexedNumber!=entry.file){
            if(lookupAt>=0&&now-lookupAt<1000&&indexedFolder==entry.folder&&indexedNumber==entry.file)return null;
            lookupAt=now;indexedFolder=entry.folder;indexedNumber=entry.file;
            indexedFile=null;
            indexedFile=resolveIndexed(entry);
            candidate=null;length=-1;modified=-1;validationAt=-1;
        }
        return pollComplete(indexedFile,now);
    }
    private File pollComplete(File file,long now)throws IOException{
        if(file==null||known.contains(file.getPath())||!file.isFile())return null;
        long size=file.length(),time=file.lastModified();
        boolean stable=file.getPath().equals(candidate)&&size==length&&time==modified;
        candidate=file.getPath();length=size;modified=time;
        if(!stable||size<4){validationAt=-1;return null;}
        // Incomplete files with unchanged metadata must not be reread every
        // 200 ms. Retry eventually: an in-place write can preserve FAT mtime.
        if(validationAt>=0&&now-validationAt<1000)return null;
        validationAt=now;
        return storedComplete(file)?file:null;
    }
    /** A stored photo is complete. Reading a whole JPEG back through Sony's
     * filesystem service takes about 2 s per 10 MB, so look at both ends first
     * and scan the entropy data only when the tail is not Sony's usual one. */
    private boolean storedComplete(File file)throws IOException{
        if(format!=Format.JPEG)return completeStructure(file);
        if(jpegEnds(file)){completeBy="tail";return true;}
        if(!completeJpeg(file))return false;
        completeBy="scan";return true;
    }
    private File resolveIndexed(PhotoIndex.Entry entry)throws IOException{
        // A matching named callback gives an exact path without directory IO.
        if(stored!=null){File file=new File(stored);
            if(dcfMatch(file.getParentFile().getName(),file.getName(),entry))return file;
        }
        return resolveNumbers(entry.folder,entry.file);
    }
    /** The unique DCF folder for folderNumber inside DCIM, or null when absent. */
    private File dcfFolder(int folderNumber)throws IOException{
        String[] dirs=dcim.list();if(dirs==null)throw new IOException("cannot read DCIM");
        File folder=null;
        for(String name:dirs)if(DCF_DIRECTORY.matcher(name).matches()&&Integer.parseInt(name.substring(0,3))==folderNumber){
            if(folder!=null)throw new IOException("ambiguous indexed DCF folder");folder=new File(dcim,name);
        }
        if(folder==null)return null;
        folder=folder.getCanonicalFile();
        if(!dcim.equals(folder.getParentFile()))throw new IOException("indexed folder outside DCIM");
        return folder;
    }
    private File resolveNumbers(int folderNumber,int fileNumber)throws IOException{
        File folder=dcfFolder(folderNumber);if(folder==null)return null;
        String[] names=folder.list();if(names==null)throw new IOException("cannot read indexed DCF folder");
        File result=null;
        for(String name:names)if(dcfMatch(folder.getName(),name,folderNumber,fileNumber)){
            if(result!=null)throw new IOException("ambiguous indexed DCF file");result=new File(folder,name);
        }
        if(result==null)return null;
        result=result.getCanonicalFile();
        if(!folder.equals(result.getParentFile()))throw new IOException("indexed photo outside DCF folder");
        return result;
    }
    private static boolean dcfMatch(String directory,String name,PhotoIndex.Entry entry){
        return dcfMatch(directory,name,entry.folder,entry.file);
    }
    private static boolean dcfMatch(String directory,String name,int folder,int file){
        return DCF_DIRECTORY.matcher(directory).matches()&&DCF_JPEG.matcher(name).matches()
            &&Integer.parseInt(directory.substring(0,3))==folder&&Integer.parseInt(name.substring(4,8))==file;
    }
    synchronized File pollReady() throws IOException {
        return pollReady(false);
    }
    synchronized File pollReady(boolean awaitStoreNotification) throws IOException {
        if(awaitStoreNotification)return pollStored();
        return pollFresh(false);
    }
    synchronized File pollRecovery()throws IOException{return pollFresh(true);}
    private File pollFresh(boolean requireComplete)throws IOException{
        List<File> fresh=new ArrayList<File>();for(File f:imageFiles())if(!known.contains(f.getPath()))fresh.add(f);
        if(fresh.size()>1)throw new IOException("more than one new "+format+"; use single-shot mode");
        if(fresh.isEmpty()){resetCandidate();return null;}
        File f=fresh.get(0);long size=f.length(),time=f.lastModified();
        boolean stable=f.getPath().equals(candidate)&&size==length&&time==modified;
        candidate=f.getPath();length=size;modified=time;
        if(!stable || size<4)return null;
        if(!requireComplete&&f.getPath().equals(stored))return f;
        return (requireComplete?completeStructure(f):complete(f))?f:null;
    }
    private File pollStored() throws IOException {
        // StoreImageComplete names the exact new file. Do not enumerate DCIM
        // while the camera's filesystem service is busy finishing the shot.
        if(stored==null||known.contains(stored))return null;
        File file=new File(stored);if(!file.isFile())return null;
        // This path is supplied only by Sony's completed-store event. The
        // unnotified/recovery path still checks stability and JPEG markers.
        return file.length()>=4?file:null;
    }
    synchronized void confirmStored(String directory,String name) throws IOException {
        File file=storedFile(directory,name);
        if(!known.contains(file.getPath()))stored=file.getPath();
    }
    synchronized boolean knownStore(String directory,String name) throws IOException {
        return known.contains(storedFile(directory,name).getPath());
    }
    /** The file a named receipt means. */
    File named(String directory,String name)throws IOException{return storedFile(directory,name);}
    private File storedFile(String directory,String name) throws IOException {
        if(directory==null||name==null||!directory.matches("DCIM/[0-9]{3}[A-Z0-9_]{5}/?")
                ||!name.matches("[A-Z0-9_]{1,8}(\\"+format.suffix+")?"))throw new IOException("invalid Sony store notification path for "+format);
        File file=new File(new File(dcim.getParentFile(),directory),name.endsWith(format.suffix)?name:name+format.suffix).getCanonicalFile();
        if(!file.getPath().startsWith(dcim.getPath()+File.separator))throw new IOException("store notification outside DCIM");
        return file;
    }
    boolean complete(File file) throws IOException {
        return expectedHeader(file)&&completeStructure(file);
    }
    boolean completeStructure(File file)throws IOException{return format==Format.JPEG?completeJpeg(file):ArwFile.completeA6300(file);}
    boolean expectedHeader(File file)throws IOException{
        return format!=Format.JPEG||geometries.length==0||expectedGeometry(jpegGeometry(file));
    }
    boolean expectedGeometry(CaptureGeometry actual){
        CaptureGeometry[] expected=geometries;
        if(format!=Format.JPEG||expected.length==0)return true;
        for(CaptureGeometry geometry:expected)if(geometry!=null&&geometry.same(actual))return true;
        return false;
    }
    CaptureGeometry savedGeometry(File file)throws IOException{return format==Format.JPEG?jpegGeometry(file):null;}
    // Fast structural check after Sony's completed-store event. Full entropy/EOI
    // validation can follow first-frame display without stalling the pipeline.
    static boolean jpegHeader(File file,int width,int height)throws IOException{
        CaptureGeometry actual=jpegGeometry(file);
        return actual!=null&&actual.width==width&&actual.height==height;
    }
    private static CaptureGeometry jpegGeometry(File file)throws IOException{
        HeaderReader in=new HeaderReader(file);try{
            long size=in.length();if(size<4||in.readUnsignedShort()!=0xffd8)return null;
            while(in.getFilePointer()<Math.min(size,1024*1024)){
                if(in.read()!=255)return null;int marker;do{marker=in.read();}while(marker==255);
                if(marker<0||marker==0||marker==216||marker==217||marker==218)return null;
                int bytes=in.readUnsignedShort();if(bytes<2||in.getFilePointer()+bytes-2>size)return null;
                if(marker==192||marker==194){
                    if(bytes!=17)return null;
                    if(in.read()!=8)return null;
                    int height=in.readUnsignedShort(),width=in.readUnsignedShort();
                    return in.read()==3?new CaptureGeometry(width,height):null;
                }
                in.seek(in.getFilePointer()+bytes-2);
            }
            return null;
        }catch(EOFException e){return null;}catch(IllegalArgumentException e){return null;}finally{in.close();}
    }
    // Sony routes SD operations through its filesystem service. Reading each
    // marker byte separately adds many remote calls to every saved-photo check.
    // Cache a small window and skip APP/EXIF payloads by logical position, so
    // thumbnails are not read just to reach the main image's SOF marker.
    private static final class HeaderReader {
        private final RandomAccessFile source;private final long size;
        private final byte[] window=new byte[4096];
        private long position,start=-1;private int count;
        HeaderReader(File file)throws IOException{
            source=new RandomAccessFile(file,"r");
            try{size=source.length();}catch(IOException e){source.close();throw e;}
        }
        long length(){return size;}
        long getFilePointer(){return position;}
        void seek(long next)throws IOException{
            if(next<0||next>size)throw new EOFException("JPEG header seek outside file");
            position=next;
        }
        int read()throws IOException{
            if(position>=size)return -1;
            if(start<0||position<start||position>=start+count){
                source.seek(position);start=position;
                count=source.read(window,0,(int)Math.min(window.length,size-position));
                if(count<=0)throw new EOFException("JPEG header changed during read");
            }
            return window[(int)(position++-start)]&255;
        }
        int readUnsignedShort()throws IOException{
            int hi=read(),lo=read();if(hi<0||lo<0)throw new EOFException();return hi<<8|lo;
        }
        void close()throws IOException{source.close();}
    }
    static final int TAIL_WINDOW=65536,TAIL_LIMIT=1<<20;
    /** The file starts with SOI and its last nonzero bytes are EOI. Sony zero-pads
     * a stored JPEG to a cluster boundary after the final image's EOI (the main
     * image, or the appended preview), so a finished file ends this way and a
     * partly written one does not. False also means "cannot tell": an unusual
     * tail is left to the full scan. Reads at most TAIL_LIMIT bytes. */
    static boolean jpegEnds(File file)throws IOException{
        RandomAccessFile in=new RandomAccessFile(file,"r");
        try{
            long size=in.length();if(size<4)return false;
            byte[] window=new byte[TAIL_WINDOW];long end=size;
            in.readFully(window,0,2);if((window[0]&255)!=255||(window[1]&255)!=216)return false;
            while(end>2&&size-end<TAIL_LIMIT){
                int count=(int)Math.min(window.length,end-2);long start=end-count;
                in.seek(start);in.readFully(window,0,count);
                int last=count-1;while(last>=0&&window[last]==0)last--;
                if(last>=0){
                    if((window[last]&255)!=217)return false;
                    if(last>0)return (window[last-1]&255)==255;
                    if(start<=2)return false;
                    in.seek(start-1);return in.read()==255;
                }
                end=start;
            }
            return false;
        }catch(EOFException e){return false;}finally{in.close();}
    }
    // Sony pads JPEG files after EOI. Walk markers, skipping APP/EXIF thumbnails,
    // and recognize EOI only after an image scan, not at the physical file end.
    static boolean completeJpeg(File file) throws IOException {
        JpegStream in=new JpegStream(file);
        try {
            if(in.read()!=255||in.read()!=216)return false;
            boolean scan=false;int marker=-1;
            while(true) {
                if(marker<0){if(in.read()!=255)return false;do{marker=in.read();}while(marker==255);}
                if(marker<0)return false;
                if(marker==217)return scan;
                if(marker==0||marker==216||(marker>=208&&marker<=215))return false;
                int hi=in.read(),lo=in.read();if(hi<0||lo<0)return false;
                int size=(hi<<8|lo)-2;if(size<0)return false;
                while(size>0){long n=in.skip(size);if(n>0)size-=n;else {if(in.read()<0)return false;size--;}}
                if(marker==218) {
                    scan=true;
                    marker=in.scanMarker();if(marker<0)return false;
                } else marker=-1;
            }
        }finally{in.close();}
    }
    // Scan entropy bytes in a local array, avoiding millions of synchronized
    // BufferedInputStream.read() calls on the camera's Dalvik runtime.
    private static final class JpegStream {
        private final InputStream source;private final byte[] buffer=new byte[65536];
        private int position,limit;
        JpegStream(File file) throws IOException{source=new FileInputStream(file);}
        private boolean fill() throws IOException{position=0;limit=source.read(buffer);return limit>0;}
        int read() throws IOException{if(position>=limit&&!fill())return -1;return buffer[position++]&255;}
        long skip(long n) throws IOException {
            int cached=(int)Math.min(n,Math.max(0,limit-position));position+=cached;
            return cached>0?cached:source.skip(n);
        }
        int scanMarker() throws IOException {
            while(true) {
                while(position<limit&&buffer[position]!=(byte)255)position++;
                if(position>=limit){if(!fill())return -1;continue;}
                position++;int marker;do{marker=read();}while(marker==255);
                if(marker==0||(marker>=208&&marker<=215))continue;
                return marker;
            }
        }
        void close() throws IOException{source.close();}
    }
    void recover(File sd,String relative) throws IOException {
        File f=new File(sd,relative).getCanonicalFile();
        if(!f.getPath().startsWith(dcim.getPath()+File.separator)||!f.isFile()||!f.getName().toUpperCase(Locale.US).endsWith(format.suffix))throw new IOException("invalid recovery "+format);
        known.remove(f.getPath());resetCandidate();
    }
    String describe() throws IOException {
        List<File> files=imageFiles();Collections.sort(files,new Comparator<File>(){public int compare(File a,File b){return a.lastModified()<b.lastModified()?1:a.lastModified()>b.lastModified()?-1:b.getPath().compareTo(a.getPath());}});
        StringBuilder text=new StringBuilder("count="+files.size());
        for(int i=0;i<Math.min(8,files.size());i++) {
            File f=files.get(i);text.append("\n").append(f.getPath()).append(" bytes=").append(f.length()).append(" mtime=").append(f.lastModified());
            if(f.length()>=4){RandomAccessFile in=new RandomAccessFile(f,"r");try{int head=in.readUnsignedShort();in.seek(f.length()-2);int tail=in.readUnsignedShort();text.append(" head=").append(Integer.toHexString(head)).append(" tail=").append(Integer.toHexString(tail));}finally{in.close();}}
        }
        return text.toString();
    }
    synchronized void accepted(File file){known.add(file.getPath());if(file.getPath().equals(stored))stored=null;resetCandidate();}
}

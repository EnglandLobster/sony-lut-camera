package io.github.englandlobster.lutcamera;

import java.io.*;
import java.util.zip.Inflater;

/** ＋RAW Lightroom look: compiled LUT (TABLE.BIN) → Adobe RGB table → base 85
 * text → XMP, and the photos waiting for their sidecar (LightroomPending).
 * Decodes the text again with its own reader and checks the bytes, the MD5
 * name, the identity diffs, the samples against the LUT function, escaping and
 * the card files. Java 7, no Android types: runs on the host and in the API10
 * emulator (a directory argument is where the files go).
 * With --native TABLE.BIN CUBE it compares a table the native code compiled
 * with the samples of the .cube text (scripts/test_lut_cache.sh). */
public final class LightroomLookTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static final String ALPHABET="0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ.-:+=^!/*?`'|()[]{}@%$#";
    private static final String ID="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    public static void main(String[] args)throws Exception{
        if(args.length>2&&args[0].equals("--native")){compiledByNative(new File(args[1]),new File(args[2]));return;}
        File dir=new File(args.length>0?args[0]:System.getProperty("java.io.tmpdir"),"LLT"+(System.nanoTime()%100000));
        require(dir.mkdirs(),"test directory "+dir);
        identity(dir);
        sampled(dir);
        domain(dir);
        rejects(dir);
        bases();
        files(dir);
        pending(dir);
        speed(dir);
        remove(dir);
        System.out.println("PASS_LIGHTROOM_LOOK identity diffs 0, md5 names table, base85+zlib round trip, 33³ and 65³ → 32³ exact on linear cube, 25³ kept, DOMAIN, damaged tables rejected, base profile per shot, stale sidecar replaced, waiting photos finished, deleted LUTs pruned");
    }
    private static void remove(File f){File[] c=f.listFiles();if(c!=null)for(File x:c)remove(x);f.delete();}

    interface F{float[] at(float r,float g,float b);}
    static int q12(double v){return (int)Math.round(v*4096);}
    private static void le(ByteArrayOutputStream out,int v){for(int k=0;k<4;k++)out.write(v>>>(8*k));}
    /** A TABLE.BIN as native Lut::saveCompiled writes it. */
    static File compiled(File dir,String name,int n,F f,double lo,double hi)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream(76+9216+n*n*n*12+4);
        out.write("SLUTB001".getBytes("US-ASCII"));le(out,n);out.write(ID.getBytes("US-ASCII"));
        for(int c=0,stride=3;c<3;c++,stride*=n)for(int v=0;v<256;v++){
            int fixed=(int)Math.round(Math.max(0,Math.min(1,(v/255.0-lo)/(hi-lo)))*(n-1)*16384),cell=fixed>>14;
            le(out,cell*stride);le(out,cell<n-1?stride:0);le(out,fixed&16383);
        }
        for(int b=0;b<n;b++)for(int g=0;g<n;g++)for(int r=0;r<n;r++)for(float x:f.at((float)r/(n-1),(float)g/(n-1),(float)b/(n-1)))le(out,q12(x));
        java.util.zip.CRC32 crc=new java.util.zip.CRC32();crc.update(out.toByteArray());le(out,(int)crc.getValue());
        File file=new File(dir,name);OutputStream w=new FileOutputStream(file);try{w.write(out.toByteArray());}finally{w.close();}
        return file;
    }
    /** Largest difference between the table and f at its nodes, in 16-bit steps. */
    static int worst(byte[] t,F f){
        int m=word(t,12),worst=0;
        for(int r=0;r<m;r++)for(int g=0;g<m;g++)for(int b=0;b<m;b++){
            int i=(r*m+g)*m+b;float[] want=f.at((float)r/(m-1),(float)g/(m-1),(float)b/(m-1));int[] idx={r,g,b};
            for(int ch=0;ch<3;ch++){
                int stored=(u16(t,16+i*6+ch*2)+LightroomLook.grid(idx[ch],m))&0xFFFF;
                worst=Math.max(worst,Math.abs(stored-Math.round(Math.max(0,Math.min(1,want[ch]))*65535f)));
            }
        }
        return worst;
    }

    static void identity(File dir)throws Exception{
        F same=new F(){public float[] at(float r,float g,float b){return new float[]{r,g,b};}};
        byte[] t=LightroomLook.table(compiled(dir,"ID.BIN",5,same,0,1),ID);
        require(t.length==16+125*6+28,"5³ table size");
        require(word(t,0)==1&&word(t,4)==1&&word(t,8)==3&&word(t,12)==5,"header 1,1,3,5");
        for(int i=16;i<16+125*6;i++)require(t[i]==0,"identity stores zero diffs");
        require(word(t,16+750)==0&&word(t,20+750)==1&&word(t,24+750)==0,"sRGB primaries, sRGB encoding, clip");
        require(new DataInputStream(new ByteArrayInputStream(reverse8(t,28+750))).readDouble()==0.0
            &&new DataInputStream(new ByteArrayInputStream(reverse8(t,36+750))).readDouble()==2.0,"amount bounds 0-2");
        LightroomLook.Look look=LightroomLook.look("Ident",new File(dir,"ID.BIN"),ID);
        require(look.id.equals(LightroomLook.md5(t))&&look.id.matches("[0-9A-F]{32}"),"id is the MD5 of the bytes");
        require(java.util.Arrays.equals(expand(new String(look.table,"US-ASCII")),t),"base85/zlib round trip");
        // Every length of a last, partial group, and bytes above 127 (unsigned groups).
        for(int n=1;n<40;n++){byte[] any=new byte[n];for(int i=0;i<n;i++)any[i]=(byte)(251*i+n*7);
            require(java.util.Arrays.equals(expand(new String(LightroomLook.encode(any),"US-ASCII")),any),"round trip of "+n+" bytes");}
    }

    /** A linear cube is exact under tetrahedral interpolation, so sampling it
     * must give the function at the new nodes within Q12 rounding (8 steps). */
    static final F LINEAR=new F(){public float[] at(float r,float g,float b){return new float[]{0.1f+0.4f*r+0.2f*g,0.9f-0.6f*g,0.2f*r+0.3f*g+0.5f*b};}};
    static void sampled(File dir)throws Exception{
        for(int n:new int[]{33,64,65}){
            byte[] t=LightroomLook.table(compiled(dir,"LIN.BIN",n,LINEAR,0,1),ID);
            require(word(t,12)==32&&t.length==16+32*32*32*6+28,n+"³ sampled onto 32³");
            require(worst(t,LINEAR)<=12,n+"→32 linear cube error "+worst(t,LINEAR)+" (16-bit steps)");
        }
        for(int n:new int[]{2,25,32}){
            byte[] t=LightroomLook.table(compiled(dir,"LIN.BIN",n,LINEAR,0,1),ID);
            require(word(t,12)==n&&worst(t,LINEAR)<=10,n+"³ keeps its grid, error "+worst(t,LINEAR));
        }
        // Outputs outside 0-1 are clipped, not wrapped.
        F wide=new F(){public float[] at(float r,float g,float b){return new float[]{r*3-1,-2,5};}};
        require(worst(LightroomLook.table(compiled(dir,"WIDE.BIN",17,wide,0,1),ID),wide)<=10,"clipped outputs");
    }
    /** DOMAIN_MIN / MAX: the camera clamps the input to it; so does the table. */
    static void domain(File dir)throws Exception{
        final double lo=0.1,hi=0.8;
        F want=new F(){public float[] at(float r,float g,float b){return LINEAR.at(in(r),in(g),in(b));}
            float in(float x){return (float)Math.max(0,Math.min(1,(x-lo)/(hi-lo)));}};
        byte[] t=LightroomLook.table(compiled(dir,"DOM.BIN",17,LINEAR,lo,hi),ID);
        // Between two 8-bit inputs at the clamp the position is interpolated.
        require(word(t,12)==32&&worst(t,want)<=65535/255,"domain table error "+worst(t,want));
    }

    static void rejects(File dir)throws Exception{
        File good=compiled(dir,"GOOD.BIN",9,LINEAR,0,1);
        for(int kind=0;kind<4;kind++){
            byte[] bytes=LightroomLookTest.bytes(good);
            if(kind==0)bytes[5]^=1;else if(kind==1)bytes[bytes.length/2]^=1;else if(kind==2)bytes=java.util.Arrays.copyOf(bytes,bytes.length-12);
            File bad=new File(dir,"BAD.BIN");OutputStream w=new FileOutputStream(bad);try{w.write(bytes);}finally{w.close();}
            boolean refused=false;try{LightroomLook.table(bad,kind==3?ID.replace('0','1'):ID);}catch(IOException e){refused=true;}
            require(refused,"refuses damaged table "+kind);
        }
    }
    static void bases(){
        require("Camera Standard".equals(LightroomLook.baseProfile("standard","off")),"standard");
        require("Camera Vivid".equals(LightroomLook.baseProfile("vivid",null)),"vivid, body without effects");
        for(String s:new String[]{"mono","sepia","sunset","night","red-leaves","something-new",null})require(LightroomLook.baseProfile(s,"off")==null,"no Adobe profile for "+s);
        require(LightroomLook.baseProfile("standard","toy-camera")==null,"none under a picture effect");
    }

    static final F WARM=new F(){public float[] at(float r,float g,float b){return new float[]{Math.min(1f,r*1.1f),g,b*0.9f};}};
    static void files(File dir)throws Exception{
        File bin=compiled(dir,"WARM.BIN",9,WARM,0,1);
        String name="Kodak \"Gold\" & <Warm>";
        File looks=new File(dir,"LOOKS");
        File cached=LightroomLook.prepare(looks,bin,ID,name);
        String key=LightroomLook.key(ID,name);
        require(cached.getName().equals(key+".SID")&&key.matches("[0-9A-F]{8}"),"8.3 cache name");
        File profile=new File(new File(looks,"PROFILES"),key+".XMP");
        require(profile.isFile()&&new File(looks,"FORMAT.INI").isFile(),"profile and note written");
        LightroomLook.Look look=LightroomLook.look(name,bin,ID);String table=new String(look.table,"US-ASCII");
        String prof=text(profile);
        require(prof.contains("crs:PresetType=\"Look\"")&&prof.contains("crs:Table_"+look.id+"=\""+table+"\""),"profile is a look with its table");
        xml(profile);
        long made=cached.lastModified();require(LightroomLook.prepare(looks,bin,ID,name).equals(cached)&&cached.lastModified()==made,"cache reused");
        File folder=new File(dir,"DCIM/100MSDCF");folder.mkdirs();File jpeg=new File(folder,"DSC00512.JPG");
        File xmp=LightroomLook.sidecarOf(jpeg);
        require(xmp.getName().equals("DSC00512.XMP"),"sidecar name follows the DCF number");
        boolean refused=false;try{LightroomLook.place(cached,jpeg,null);}catch(IOException e){refused=true;}
        require(refused&&!xmp.exists(),"no sidecar without its photo");
        put(jpeg,"photo");put(xmp,"the deleted photo's LUT");
        LightroomLook.place(cached,jpeg,"Camera Standard");
        String sidecar=text(xmp);xml(xmp);
        require(sidecar.contains("crs:Table_"+look.id+"=\""+table+"\"")&&sidecar.contains("crs:RGBTable=\""+look.id+"\"")
            &&sidecar.contains("crs:UUID=\""+look.id+"\"")&&sidecar.contains("crs:CameraProfile=\"Camera Standard\""),"stale sidecar replaced; names look, table and base");
        require(sidecar.contains("Kodak &quot;Gold&quot; &amp; &lt;Warm&gt;")&&!sidecar.contains("\"Gold\""),"name escaped");
        LightroomLook.place(cached,jpeg,"Camera Vivid");
        require(text(xmp).contains("crs:CameraProfile=\"Camera Vivid\"")&&!text(xmp).contains("Camera Standard"),"base of this shot, one template");
        LightroomLook.place(cached,jpeg,null);xml(xmp);
        require(!text(xmp).contains("CameraProfile"),"no base named when Adobe has none");
        require(!new File(folder,"DSC00512.TM~").exists(),"no temporary left");
        // A deleted or renamed LUT's files go, others and the notes stay.
        LightroomLook.prepare(looks,bin,ID,"Second");put(new File(looks,"0123ABCD.TM~"),"cut off");
        java.util.Set<String> keep=new java.util.HashSet<String>();keep.add(key);
        require(LightroomLook.prune(looks,keep)==3,"template, profile and leftover removed");
        require(cached.isFile()&&profile.isFile()&&new File(looks,"FORMAT.INI").isFile()&&new File(looks,"PROFILES/README.TXT").isFile(),"used files kept");
        require(LightroomLook.prune(new File(dir,"NONE"),keep)==0,"no cache yet");
        xmp.delete();
    }

    static void pending(final File dir)throws Exception{
        final File bin=new File(dir,"WARM.BIN"),looks=new File(dir,"LOOKS2");final long[] taken={1000};final int[] asked={0};
        final StringBuilder log=new StringBuilder();
        LightroomPending.Log logger=new LightroomPending.Log(){public void log(String n,String d){log.append(n).append(' ').append(d).append('\n');}};
        LightroomPending.Times times=new LightroomPending.Times(){public long taken(File f){return taken[0];}};
        LightroomPending.Tables tables=new LightroomPending.Tables(){public File compiled(String id){asked[0]++;return id.equals(ID)?bin:null;}};
        LightroomPending.Tables broken=new LightroomPending.Tables(){public File compiled(String id)throws Exception{throw new IOException("card busy");}};
        LightroomPending p=new LightroomPending(looks,dir);
        require(p.finish(tables,times,null,logger)==0&&p.keys().isEmpty(),"nothing waiting");
        File folder=new File(dir,"DCIM/100MSDCF"),a=new File(folder,"DSC00001.JPG"),b=new File(folder,"_DSC0002.JPG"),c=new File(folder,"DSC00003.JPG");
        put(a,"a");put(b,"bb");put(c,"ccc");put(LightroomLook.sidecarOf(a),"old LUT");
        p.add(a,1000,ID,"Warm","Camera Neutral");
        require(!LightroomLook.sidecarOf(a).exists(),"old sidecar goes at once");
        p.add(b,1000,ID,"Warm",null);p.add(c,1000,ID,"Warm",null);
        require(p.keys().size()==1&&p.keys().contains(LightroomLook.key(ID,"Warm")),"template still needed");
        // The capture process finished c but ended before done().
        put(LightroomLook.sidecarOf(c),"finished");put(new File(folder,"DSC00001.TM~"),"cut off");
        require(p.finish(broken,times,null,logger)==2&&p.keys().size()==1,"a failure keeps the record");
        require(p.finish(tables,times,ID.replace('0','f'),logger)==0&&!LightroomLook.sidecarOf(a).exists(),"another LUT's records untouched");
        asked[0]=0;require(p.finish(tables,times,null,logger)==0&&asked[0]==1,"finished, converted once");
        require(text(LightroomLook.sidecarOf(a)).contains("Camera Neutral")&&LightroomLook.sidecarOf(b).isFile()&&text(LightroomLook.sidecarOf(c)).equals("finished"),"sidecars written, finished one kept");
        require(p.keys().isEmpty()&&!new File(folder,"DSC00001.TM~").exists(),"records and leftovers gone");
        // Deleted, then the number used again before the library opened.
        LightroomLook.sidecarOf(a).delete();LightroomLook.sidecarOf(b).delete();
        p.add(a,1000,ID,"Warm",null);p.add(b,1000,ID,"Warm",null);p.add(c,1000,ID,"Warm",null);
        a.delete();put(b,"another photo");taken[0]=1000;
        require(p.finish(tables,times,null,logger)==0&&!LightroomLook.sidecarOf(a).exists()&&!LightroomLook.sidecarOf(b).exists()&&LightroomLook.sidecarOf(c).isFile(),"never on another photo");
        LightroomLook.sidecarOf(c).delete();p.add(c,2000,ID,"Warm",null);
        require(p.finish(tables,times,null,logger)==0&&!LightroomLook.sidecarOf(c).exists(),"same length, other EXIF time");
        p.add(c,1000,ID,"Warm",null);p.done(c);require(p.keys().isEmpty(),"done");
        boolean refused=false;try{p.add(new File(dir,"X.JPG"),0,ID,"Warm",null);}catch(IOException e){refused=true;}
        require(refused,"only DCF photos");
    }

    /** Time of the whole conversion, for comparing runtimes; no limit. */
    static void speed(File dir)throws Exception{
        for(int n:new int[]{33,65}){
            File bin=compiled(dir,"SPEED.BIN",n,WARM,0,1);long start=System.nanoTime();
            LightroomLook.prepare(new File(dir,"LOOKS3"),bin,ID,"Speed"+n);
            System.out.println("LIGHTROOM_LOOK_MS "+n+"^3 "+(System.nanoTime()-start)/1000000);
        }
    }

    /** scripts/test_lut_cache.sh: TABLE.BIN by the native code, CUBE its text (0-1 domain). */
    static void compiledByNative(File bin,File cube)throws Exception{
        byte[] head=new byte[76];DataInputStream in=new DataInputStream(new FileInputStream(bin));try{in.readFully(head);}finally{in.close();}
        BufferedReader text=new BufferedReader(new InputStreamReader(new FileInputStream(cube),"UTF-8"));int n=0,at=0;float[] v=null;String line;
        try{while((line=text.readLine())!=null){line=line.trim();
            if(line.startsWith("LUT_3D_SIZE")){n=Integer.parseInt(line.substring(11).trim());v=new float[n*n*n*3];}
            else if(v!=null&&line.length()>0&&line.charAt(0)!='#'&&!Character.isLetter(line.charAt(0)))for(String x:line.split("\\s+"))v[at++]=Float.parseFloat(x);
        }}finally{text.close();}
        require(v!=null&&at==v.length,"cube text");
        final int size=n;final float[] data=v;
        F f=new F(){public float[] at(float r,float g,float b){ // independent tetrahedral lookup: sorted axes
            float[] x={r*(size-1),g*(size-1),b*(size-1)};int[] c=new int[3];float[] d=new float[3];
            for(int i=0;i<3;i++){c[i]=Math.min((int)(x[i]+1e-4f),size-2);d[i]=Math.max(0,x[i]-c[i]);}
            Integer[] order={0,1,2};final float[] w=d;
            java.util.Arrays.sort(order,new java.util.Comparator<Integer>(){public int compare(Integer p,Integer q){return Float.compare(w[q],w[p]);}});
            int[] stride={3,3*size,3*size*size};int p=c[0]*3+c[1]*stride[1]+c[2]*stride[2];float[] out=new float[3];
            for(int ch=0;ch<3;ch++)out[ch]=data[p+ch];
            for(int o:order){for(int ch=0;ch<3;ch++)out[ch]+=d[o]*(data[p+stride[o]+ch]-data[p+ch]);p+=stride[o];}
            return out;}};
        byte[] t=LightroomLook.table(bin,new String(head,12,64,"US-ASCII"));
        require(word(t,12)==Math.min(32,n)&&worst(t,f)<=16,"native table error "+worst(t,f));
        System.out.println("PASS_LIGHTROOM_NATIVE_TABLE "+cube.getName()+" "+n+"^3 worst "+worst(t,f)+" of 65535");
    }

    private static byte[] bytes(File f)throws IOException{byte[] b=new byte[(int)f.length()];DataInputStream in=new DataInputStream(new FileInputStream(f));try{in.readFully(b);}finally{in.close();}return b;}
    private static String text(File f)throws IOException{return new String(bytes(f),"UTF-8");}
    private static void put(File f,String s)throws IOException{OutputStream o=new FileOutputStream(f);try{o.write(s.getBytes("UTF-8"));}finally{o.close();}}
    private static void xml(File f)throws Exception{javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f);}

    // ---- independent reader ----
    static byte[] expand(String text)throws Exception{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(int i=0;i<text.length();i+=5){
            int len=Math.min(5,text.length()-i);long value=0,mul=1;
            for(int k=0;k<len;k++){int d=ALPHABET.indexOf(text.charAt(i+k));require(d>=0,"alphabet");value+=d*mul;mul*=85;}
            for(int k=0;k<len-1;k++)out.write((int)(value>>>(8*k))&0xFF);
        }
        byte[] packed=out.toByteArray();int size=word(packed,0);
        Inflater inflater=new Inflater();inflater.setInput(packed,4,packed.length-4);
        byte[] data=new byte[size];int got=inflater.inflate(data);
        require(got==size&&inflater.finished(),"inflated size");inflater.end();
        return data;
    }
    static int word(byte[] b,int at){return (b[at]&0xFF)|(b[at+1]&0xFF)<<8|(b[at+2]&0xFF)<<16|(b[at+3]&0xFF)<<24;}
    static int u16(byte[] b,int at){return (b[at]&0xFF)|(b[at+1]&0xFF)<<8;}
    static byte[] reverse8(byte[] b,int at){byte[] r=new byte[8];for(int i=0;i<8;i++)r[i]=b[at+7-i];return r;}
}

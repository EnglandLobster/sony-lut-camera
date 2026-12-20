package io.github.englandlobster.lutcamera;

import java.io.*;
import java.util.zip.Inflater;

/** ＋RAW Lightroom look: .cube → Adobe RGB table → base 85 text → XMP.
 * Decodes the text again with its own reader and checks the bytes, the MD5
 * name, the identity diffs, 33³ → 32³ sampling, escaping and the card files.
 * Java 7, no Android types. Pass a directory to also keep the XMP written
 * for an external check (scripts in the session scratchpad). */
public final class LightroomLookTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static final String ALPHABET="0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ.-:+=^!/*?`'|()[]{}@%$#";

    public static void main(String[] args)throws Exception{
        File dir=args.length>0?new File(args[0]):new File(System.getProperty("java.io.tmpdir"),"lightroom-look-test-"+System.nanoTime());
        dir.mkdirs();
        identity(dir);
        sampled(dir);
        rejects(dir);
        files(dir);
        System.out.println("PASS_LIGHTROOM_LOOK identity diffs 0, md5 names table, base85+zlib round trip, 33³→32³ tetrahedral exact on linear cube, 25³ kept, escaping, 1D/domain rejected, sidecar/profile files, existing sidecar kept");
    }

    /** A cube of f written as text, red fastest. */
    interface F{float[] at(float r,float g,float b);}
    static File cube(File dir,String name,int n,F f,String extra)throws IOException{
        File file=new File(dir,name);Writer w=new OutputStreamWriter(new FileOutputStream(file),"UTF-8");
        try{
            w.write("# test\nTITLE \"t\"\n"+extra+"LUT_3D_SIZE "+n+"\n");
            for(int b=0;b<n;b++)for(int g=0;g<n;g++)for(int r=0;r<n;r++){
                float[] v=f.at((float)r/(n-1),(float)g/(n-1),(float)b/(n-1));
                w.write(v[0]+" "+v[1]+"\t"+v[2]+"\n");
            }
        }finally{w.close();}
        return file;
    }

    static void identity(File dir)throws Exception{
        LightroomLook.Cube c=LightroomLook.parse(cube(dir,"ID.CUB",5,new F(){public float[] at(float r,float g,float b){return new float[]{r,g,b};}},"DOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1\n"));
        byte[] t=LightroomLook.table(c);
        require(t.length==16+125*6+28,"5³ table size");
        require(word(t,0)==1&&word(t,4)==1&&word(t,8)==3&&word(t,12)==5,"header 1,1,3,5");
        for(int i=16;i<16+125*6;i++)require(t[i]==0,"identity stores zero diffs");
        require(word(t,16+750)==0&&word(t,20+750)==1&&word(t,24+750)==0,"sRGB primaries, sRGB encoding, clip");
        require(new DataInputStream(new ByteArrayInputStream(reverse8(t,28+750))).readDouble()==0.0
            &&new DataInputStream(new ByteArrayInputStream(reverse8(t,36+750))).readDouble()==2.0,"amount bounds 0-2");
        LightroomLook.Look look=LightroomLook.look("Ident",c);
        require(look.id.equals(LightroomLook.md5(t))&&look.id.matches("[0-9A-F]{32}"),"id is the MD5 of the bytes");
        require(java.util.Arrays.equals(expand(look.table),t),"base85/zlib round trip");
    }

    /** A linear cube is exact under tetrahedral interpolation, so 33 → 32 must
     * reproduce the function at the new nodes within 16-bit rounding. */
    static void sampled(File dir)throws Exception{
        F f=new F(){public float[] at(float r,float g,float b){return new float[]{0.1f+0.8f*r*0.5f+0.4f*g*0.5f,0.9f-0.6f*g,0.2f*r+0.3f*g+0.5f*b};}};
        LightroomLook.Cube c=LightroomLook.parse(cube(dir,"LIN33.CUB",33,f,""));
        byte[] t=LightroomLook.table(c);
        require(word(t,12)==32&&t.length==16+32*32*32*6+28,"33³ sampled onto 32³");
        int m=32,worst=0;
        for(int r=0;r<m;r++)for(int g=0;g<m;g++)for(int b=0;b<m;b++){
            int i=(r*m+g)*m+b;float[] want=f.at((float)r/(m-1),(float)g/(m-1),(float)b/(m-1));int[] idx={r,g,b};
            for(int ch=0;ch<3;ch++){
                int stored=(u16(t,16+i*6+ch*2)+LightroomLook.grid(idx[ch],m))&0xFFFF;
                worst=Math.max(worst,Math.abs(stored-Math.round(want[ch]*65535f)));
            }
        }
        require(worst<=2,"33→32 linear cube error "+worst+" (16-bit steps)");
        LightroomLook.Cube k=LightroomLook.parse(cube(dir,"LIN25.CUB",25,f,""));
        require(word(LightroomLook.table(k),12)==25,"25³ keeps its grid");
    }

    static void rejects(File dir)throws Exception{
        String[][] bad={{"LUT_1D_SIZE 4\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n","1D"},{"DOMAIN_MIN 0 0 0\nDOMAIN_MAX 2 2 2\nLUT_3D_SIZE 2\n","domain"},
            {"LUT_3D_SIZE 2\n0 0 0\n","short"},{"LUT_3D_SIZE 2\n0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n0 0 0\n","row"}};
        for(String[] b:bad){
            File file=new File(dir,"BAD.CUB");Writer w=new OutputStreamWriter(new FileOutputStream(file),"UTF-8");try{w.write(b[0]);}finally{w.close();}
            boolean refused=false;try{LightroomLook.parse(file);}catch(IOException e){refused=true;}
            require(refused,"refuses "+b[1]);
        }
    }

    static void files(File dir)throws Exception{
        File cubeFile=cube(dir,"WARM.CUB",9,new F(){public float[] at(float r,float g,float b){return new float[]{Math.min(1f,r*1.1f),g,b*0.9f};}},"");
        String name="Kodak \"Gold\" & <Warm>";
        File looks=new File(dir,"LOOKS");
        File cached=LightroomLook.prepare(looks,cubeFile,"0123456789abcdef0123456789abcdef",name);
        String key=LightroomLook.key("0123456789abcdef0123456789abcdef",name);
        require(cached.getName().equals(key+".SID")&&key.matches("[0-9A-F]{8}"),"8.3 cache name");
        File profile=new File(new File(looks,"PROFILES"),key+".XMP");
        require(profile.isFile()&&new File(looks,"FORMAT.INI").isFile(),"profile and note written");
        String sidecar=new String(LightroomLook.readAll(cached),"UTF-8"),prof=new String(LightroomLook.readAll(profile),"UTF-8");
        LightroomLook.Look look=LightroomLook.look(name,LightroomLook.parse(cubeFile));
        require(sidecar.contains("crs:Table_"+look.id+"=\""+look.table+"\"")&&sidecar.contains("crs:RGBTable=\""+look.id+"\"")
            &&sidecar.contains("crs:UUID=\""+look.id+"\"")&&sidecar.contains("crs:CameraProfile=\"Camera Standard\""),"sidecar names look, table and base");
        require(sidecar.contains("Kodak &quot;Gold&quot; &amp; &lt;Warm&gt;")&&!sidecar.contains("\"Gold\""),"name escaped");
        require(prof.contains("crs:PresetType=\"Look\"")&&prof.contains("crs:Table_"+look.id),"profile is a look with its table");
        require(LightroomLook.prepare(looks,cubeFile,"0123456789abcdef0123456789abcdef",name).equals(cached),"cache reused");
        File folder=new File(dir,"DCIM/100MSDCF");folder.mkdirs();File jpeg=new File(folder,"DSC00512.JPG");
        require(LightroomLook.sidecarOf(jpeg).getName().equals("DSC00512.XMP"),"sidecar name follows the DCF number");
        require(LightroomLook.place(cached,jpeg),"sidecar placed");
        require(java.util.Arrays.equals(LightroomLook.readAll(new File(folder,"DSC00512.XMP")),LightroomLook.readAll(cached)),"sidecar copied whole");
        require(!LightroomLook.place(cached,jpeg),"existing sidecar kept");
        require(!new File(folder,"DSC00512.TM~").exists(),"no temporary left");
    }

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

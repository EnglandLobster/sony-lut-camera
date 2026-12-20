package io.github.englandlobster.lutcamera;

import java.io.*;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.zip.Deflater;

/** The LUT as an Adobe Camera Raw "look", so Lightroom and Photoshop can put
 * the same LUT on the RAW afterwards (保存方式 ＋RAW).
 *
 * A .cube becomes an RGB table as Camera Raw's Create Profile writes one: 3D,
 * at most 32 divisions (a larger cube is sampled onto 32 by tetrahedral
 * lookup, as Create Profile does), samples stored as 16-bit differences from
 * the identity, then sRGB primaries and encoding, colours outside clipped,
 * amounts 0-2. The bytes are named by their MD5 and stored as Adobe's
 * "big table" text: a little-endian length, zlib, then base 85 in Adobe's
 * alphabet, least significant digit first. Checked against a table Photoshop's
 * Create Profile wrote (md5, header, tail) and by an independent decoder.
 *
 * Two files come out of it: a sidecar (DSC01234.XMP beside DSC01234.ARW: the
 * look with its settings and table, over the body's "Camera Standard"
 * profile, which Lightroom Classic reads on import and Camera Raw on open),
 * and a look profile to import once into Lightroom / Camera Raw.
 *
 * Pure Java with no Android types: the host tests run it. */
final class LightroomLook {
    /** Create Profile's largest table; older Camera Raw reads no more. */
    static final int MAX_DIVISIONS=32;
    /** Sony's Standard creative style, which 拍摄底色：标准 selects in camera. */
    static final String BASE_PROFILE="Camera Standard";
    static final String GROUP="LUT Camera";
    private static final String ALPHABET="0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ.-:+=^!/*?`'|()[]{}@%$#";
    private LightroomLook(){}

    /** A 3D cube: n divisions, rgb in file order (red fastest), 16-bit. */
    static final class Cube {
        final int n;final char[] rgb;
        Cube(int n,char[] rgb){this.n=n;this.rgb=rgb;}
        /** Output channel c (0-1) at node (r,g,b). */
        float at(int r,int g,int b,int c){return rgb[(((b*n+g)*n+r)*3)+c]/65535f;}
    }

    /** Reads a 3D .cube (0-1 domain). 16-bit samples keep a 65³ cube at 1.6 MB. */
    static Cube parse(File file)throws IOException{
        BufferedReader in=new BufferedReader(new InputStreamReader(new FileInputStream(file),"UTF-8"),65536);
        try{
            int n=0,count=0;char[] rgb=null;float[] v=new float[3];String line;
            while((line=in.readLine())!=null){
                line=line.trim();
                if(line.length()==0||line.charAt(0)=='#')continue;
                char first=line.charAt(0);
                if(first>='A'&&first<='Z'){
                    if(line.startsWith("LUT_3D_SIZE")){
                        if(rgb!=null)throw new IOException("cube: repeated LUT_3D_SIZE");
                        n=Integer.parseInt(line.substring(11).trim());
                        if(n<2||n>256)throw new IOException("cube: size "+n);
                        rgb=new char[n*n*n*3];
                    }else if(line.startsWith("LUT_1D_SIZE"))throw new IOException("cube: 1D LUT");
                    else if(line.startsWith("DOMAIN_MIN"))unit(line.substring(10),0f);
                    else if(line.startsWith("DOMAIN_MAX"))unit(line.substring(10),1f);
                    else if(line.startsWith("LUT_3D_INPUT_RANGE")){float[] r=numbers(line.substring(18),2);if(r[0]!=0f||r[1]!=1f)throw new IOException("cube: input range");}
                    continue; // TITLE and other keywords
                }
                if(rgb==null)throw new IOException("cube: data before LUT_3D_SIZE");
                if(count>=n*n*n)throw new IOException("cube: too many rows");
                three(line,v);
                for(int c=0;c<3;c++){float x=v[c];if(!(x>0f))x=0f;else if(x>1f)x=1f;rgb[count*3+c]=(char)Math.round(x*65535f);}
                count++;
            }
            if(rgb==null||count!=n*n*n)throw new IOException("cube: "+count+" rows for size "+n);
            return new Cube(n,rgb);
        }finally{in.close();}
    }
    private static void unit(String text,float want)throws IOException{
        float[] d=numbers(text,3);
        for(float x:d)if(x!=want)throw new IOException("cube: domain is not 0-1");
    }
    private static float[] numbers(String text,int count)throws IOException{
        String[] parts=text.trim().split("\\s+");
        if(parts.length!=count)throw new IOException("cube: bad keyword values");
        float[] out=new float[count];
        try{for(int i=0;i<count;i++)out[i]=Float.parseFloat(parts[i]);}catch(NumberFormatException e){throw new IOException("cube: bad number");}
        return out;
    }
    /** Three numbers separated by spaces or tabs, without split's regex. */
    private static void three(String line,float[] out)throws IOException{
        int at=0,len=line.length();
        for(int c=0;c<3;c++){
            while(at<len&&(line.charAt(at)==' '||line.charAt(at)=='\t'))at++;
            int start=at;
            while(at<len&&line.charAt(at)!=' '&&line.charAt(at)!='\t')at++;
            if(start==at)throw new IOException("cube: short row");
            try{out[c]=Float.parseFloat(line.substring(start,at));}catch(NumberFormatException e){throw new IOException("cube: bad number");}
        }
        while(at<len&&(line.charAt(at)==' '||line.charAt(at)=='\t'))at++;
        if(at!=len)throw new IOException("cube: long row");
    }

    /** The table's divisions for a cube of n. */
    static int divisions(int n){return Math.min(n,MAX_DIVISIONS);}

    /** The RGB table's bytes (DNG SDK dng_rgb_table layout, version 1). */
    static byte[] table(Cube cube){
        int m=divisions(cube.n);boolean keep=m==cube.n;
        ByteArrayOutputStream out=new ByteArrayOutputStream(16+m*m*m*6+28);
        u32(out,1);u32(out,1);u32(out,3);u32(out,m);
        float[] s=new float[3];
        // Red outermost in the table, red fastest in the cube.
        for(int r=0;r<m;r++)for(int g=0;g<m;g++)for(int b=0;b<m;b++){
            if(keep){for(int c=0;c<3;c++)s[c]=cube.at(r,g,b,c);}
            else lookup(cube,(float)r/(m-1),(float)g/(m-1),(float)b/(m-1),s);
            int[] index={r,g,b};
            for(int c=0;c<3;c++){
                float x=s[c];if(!(x>0f))x=0f;else if(x>1f)x=1f;
                int value=Math.round(x*65535f);
                u16(out,(value-grid(index[c],m))&0xFFFF);
            }
        }
        u32(out,0);   // primaries: sRGB
        u32(out,1);   // encoding: sRGB
        u32(out,0);   // gamut: clip
        f64(out,0.0); // Profile Amount bounds: 0 to 200 %
        f64(out,2.0);
        return out.toByteArray();
    }
    private static void u16(ByteArrayOutputStream out,int v){out.write(v&0xFF);out.write((v>>>8)&0xFF);}
    private static void u32(ByteArrayOutputStream out,int v){for(int k=0;k<4;k++)out.write((v>>>(8*k))&0xFF);}
    private static void f64(ByteArrayOutputStream out,double d){long v=Double.doubleToLongBits(d);for(int k=0;k<8;k++)out.write((int)(v>>>(8*k))&0xFF);}
    /** The identity's 16-bit value at division i of m. */
    static int grid(int i,int m){return (int)(((long)i*0xFFFF+(m-1)/2)/(m-1));}

    /** Tetrahedral interpolation in the cube, as the DNG SDK does. */
    static void lookup(Cube cube,float pr,float pg,float pb,float[] out){
        int n=cube.n;float xr=pr*(n-1),xg=pg*(n-1),xb=pb*(n-1);
        int r=Math.min((int)xr,n-2),g=Math.min((int)xg,n-2),b=Math.min((int)xb,n-2);
        float fr=xr-r,fg=xg-g,fb=xb-b;
        // Corners passed from c000 to c111 and the weights of the three edges.
        int ar,ag,ab,br,bg,bb;float w0,w1,w2;
        if(fr>fg){
            if(fg>fb){ar=1;ag=0;ab=0;br=1;bg=1;bb=0;w0=fr;w1=fg;w2=fb;}
            else if(fr>fb){ar=1;ag=0;ab=0;br=1;bg=0;bb=1;w0=fr;w1=fb;w2=fg;}
            else{ar=0;ag=0;ab=1;br=1;bg=0;bb=1;w0=fb;w1=fr;w2=fg;}
        }else if(fb>fg){ar=0;ag=0;ab=1;br=0;bg=1;bb=1;w0=fb;w1=fg;w2=fr;}
        else if(fb>fr){ar=0;ag=1;ab=0;br=0;bg=1;bb=1;w0=fg;w1=fb;w2=fr;}
        else{ar=0;ag=1;ab=0;br=1;bg=1;bb=0;w0=fg;w1=fr;w2=fb;}
        for(int c=0;c<3;c++){
            float c000=cube.at(r,g,b,c),ca=cube.at(r+ar,g+ag,b+ab,c),cb=cube.at(r+br,g+bg,b+bb,c),c111=cube.at(r+1,g+1,b+1,c);
            out[c]=c000+w0*(ca-c000)+w1*(cb-ca)+w2*(c111-cb);
        }
    }

    /** Adobe's big-table text: length, zlib, base 85 (least significant first). */
    static String encode(byte[] bytes){
        ByteArrayOutputStream packed=new ByteArrayOutputStream(bytes.length/2+64);
        u32(packed,bytes.length);
        Deflater deflater=new Deflater(Deflater.DEFAULT_COMPRESSION);
        try{
            deflater.setInput(bytes);deflater.finish();byte[] buffer=new byte[65536];
            while(!deflater.finished()){int k=deflater.deflate(buffer);packed.write(buffer,0,k);}
        }finally{deflater.end();}
        byte[] data=packed.toByteArray();
        StringBuilder text=new StringBuilder(data.length*5/4+5);
        for(int i=0;i<data.length;i+=4){
            int len=Math.min(4,data.length-i);long value=0;
            for(int k=0;k<len;k++)value|=(long)(data[i+k]&0xFF)<<(8*k);
            for(int k=0;k<=len;k++){text.append(ALPHABET.charAt((int)(value%85)));value/=85;}
        }
        return text.toString();
    }

    static String md5(byte[] bytes){
        try{
            byte[] d=MessageDigest.getInstance("MD5").digest(bytes);StringBuilder s=new StringBuilder(32);
            for(byte x:d)s.append(String.format(Locale.US,"%02X",x&0xFF));
            return s.toString();
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }

    /** A converted LUT: the table's id (its MD5) and encoded text. */
    static final class Look {
        final String name,id,table;
        Look(String name,String id,String table){this.name=name;this.id=id;this.table=table;}
    }
    static Look look(String name,Cube cube){
        byte[] bytes=table(cube);
        return new Look(name,md5(bytes),encode(bytes));
    }

    /** The photo's sidecar: Camera Standard with the look over it at 100 %. */
    static String sidecar(Look look){
        StringBuilder x=new StringBuilder(look.table.length()+2048);
        x.append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"LUT Camera\">\n")
         .append(" <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n")
         .append("  <rdf:Description rdf:about=\"\"\n")
         .append("    xmlns:crs=\"http://ns.adobe.com/camera-raw-settings/1.0/\"\n");
        attr(x,"   ","Version","17.0");
        attr(x,"   ","ProcessVersion","15.4");
        attr(x,"   ","WhiteBalance","As Shot");
        attr(x,"   ","CameraProfile",BASE_PROFILE);
        attr(x,"   ","HasSettings","True");
        attr(x,"   ","Table_"+look.id,look.table);
        x.append(">\n   <crs:Look>\n    <rdf:Description\n");
        attr(x,"     ","Name",look.name);
        attr(x,"     ","Amount","1");
        attr(x,"     ","UUID",look.id);
        attr(x,"     ","SupportsAmount","true");
        attr(x,"     ","SupportsMonochrome","false");
        attr(x,"     ","SupportsOutputReferred","false");
        x.append(">\n");
        alt(x,"     ","Group",GROUP);
        x.append("     <crs:Parameters>\n      <rdf:Description\n");
        attr(x,"       ","Version","17.0");
        attr(x,"       ","ProcessVersion","15.4");
        attr(x,"       ","ConvertToGrayscale","False");
        attr(x,"       ","RGBTable",look.id);
        x.append("/>\n     </crs:Parameters>\n    </rdf:Description>\n   </crs:Look>\n")
         .append("  </rdf:Description>\n </rdf:RDF>\n</x:xmpmeta>\n");
        return x.toString();
    }

    /** The look as a profile file, as Create Profile writes one, for
     * Lightroom's Import Develop Profiles and Presets. */
    static String profile(Look look){
        StringBuilder x=new StringBuilder(look.table.length()+2048);
        x.append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"LUT Camera\">\n")
         .append(" <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n")
         .append("  <rdf:Description rdf:about=\"\"\n")
         .append("    xmlns:crs=\"http://ns.adobe.com/camera-raw-settings/1.0/\"\n");
        String[][] keys={{"PresetType","Look"},{"Cluster",""},{"UUID",look.id},{"SupportsAmount","True"},
            {"SupportsColor","True"},{"SupportsMonochrome","False"},{"SupportsHighDynamicRange","True"},
            {"SupportsNormalDynamicRange","True"},{"SupportsSceneReferred","True"},{"SupportsOutputReferred","False"},
            {"RequiresRGBTables","False"},{"ShowInPresets","True"},{"ShowInQuickActions","True"},
            {"CameraModelRestriction",""},{"Copyright",""},{"ContactInfo",""},{"Version","17.0"},
            {"ProcessVersion","15.4"},{"ConvertToGrayscale","False"},{"RGBTable",look.id}};
        for(String[] kv:keys)attr(x,"   ",kv[0],kv[1]);
        attr(x,"   ","Table_"+look.id,look.table);
        attr(x,"   ","HasSettings","True");
        x.append(">\n");
        alt(x,"   ","Name",look.name);
        alt(x,"   ","Group",GROUP);
        x.append("  </rdf:Description>\n </rdf:RDF>\n</x:xmpmeta>\n");
        return x.toString();
    }

    private static void attr(StringBuilder x,String indent,String key,String value){
        x.append(indent).append("crs:").append(key).append("=\"").append(escape(value)).append("\"\n");
    }
    private static void alt(StringBuilder x,String indent,String key,String value){
        x.append(indent).append("<crs:").append(key).append(">\n").append(indent).append(" <rdf:Alt>\n")
         .append(indent).append("  <rdf:li xml:lang=\"x-default\">").append(escape(value)).append("</rdf:li>\n")
         .append(indent).append(" </rdf:Alt>\n").append(indent).append("</crs:").append(key).append(">\n");
    }
    static String escape(String s){
        StringBuilder out=new StringBuilder(s.length()+8);
        for(int i=0;i<s.length();i++){char c=s.charAt(i);
            switch(c){case '&':out.append("&amp;");break;case '<':out.append("&lt;");break;case '>':out.append("&gt;");break;
                // Attributes are double-quoted; Adobe leaves ' (in its base 85 alphabet) as is.
                case '"':out.append("&quot;");break;
                default:if(c<0x20&&c!='\t'&&c!='\n'&&c!='\r')out.append(' ');else out.append(c);}
        }
        return out.toString();
    }

    // ---- Files on the card -------------------------------------------------

    /** 8.3 key of a LUT in the cache: its library id and its name (a renamed
     * import gets a new key). */
    static String key(String lutId,String name){
        try{return md5((lutId+"\n"+name).getBytes("UTF-8")).substring(0,8);}
        catch(UnsupportedEncodingException e){throw new IllegalStateException(e);}
    }
    /** The cached sidecar for this LUT, made from its cube when missing:
     * dir/KEY.SID, plus the profile dir/PROFILES/KEY.XMP. */
    static File prepare(File dir,File cube,String lutId,String name)throws IOException{
        String key=key(lutId,name);File cached=new File(dir,key+".SID");
        if(cached.isFile()&&cached.length()>0)return cached;
        Look look=look(name,parse(cube));
        LutLibrary.directoryNote(dir,"FORMAT.INI","format=1\ncontent=LUT Camera Lightroom looks: KEY.SID sidecar templates, PROFILES/KEY.XMP profiles\n");
        File profiles=new File(dir,"PROFILES");
        LutLibrary.directoryNote(profiles,"README.TXT","Import these into Lightroom Classic: File > Import Develop Profiles and Presets.\r\nPhotoshop / Camera Raw: copy them to the CameraRaw Settings folder.\r\n");
        write(new File(profiles,key+".XMP"),profile(look).getBytes("UTF-8"));
        write(cached,sidecar(look).getBytes("UTF-8"));
        return cached;
    }
    /** The sidecar Lightroom pairs with this JPEG's RAW: same name, .XMP. */
    static File sidecarOf(File photo){
        String name=photo.getName();int dot=name.lastIndexOf('.');
        return new File(photo.getParentFile(),(dot<0?name:name.substring(0,dot))+".XMP");
    }
    /** Copies the cached sidecar beside the photo; an existing one is kept. */
    static boolean place(File cached,File photo)throws IOException{
        File target=sidecarOf(photo);
        if(target.exists())return false;
        write(target,readAll(cached));
        return true;
    }
    /** Writes through a temporary name, so a cut-off write leaves no half file. */
    static void write(File target,byte[] bytes)throws IOException{
        String name=target.getName();int dot=name.lastIndexOf('.');
        File temp=new File(target.getParentFile(),(dot<0?name:name.substring(0,dot))+".TM~");
        temp.delete();
        OutputStream out=new FileOutputStream(temp);
        try{out.write(bytes);out.flush();}finally{out.close();}
        if(target.exists()&&!target.delete()){temp.delete();throw new IOException("cannot replace "+target.getName());}
        if(!temp.renameTo(target)){temp.delete();throw new IOException("cannot write "+target.getName());}
    }
    static byte[] readAll(File file)throws IOException{
        long length=file.length();if(length<=0||length>16L*1024*1024)throw new IOException("bad size "+file.getName());
        byte[] bytes=new byte[(int)length];DataInputStream in=new DataInputStream(new FileInputStream(file));
        try{in.readFully(bytes);}finally{in.close();}
        return bytes;
    }
}

package io.github.englandlobster.lutcamera;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/** The LUT as an Adobe Camera Raw "look", so Lightroom and Photoshop can put
 * the same LUT on the RAW afterwards (保存方式 ＋RAW). Colours come close to the
 * in-camera photo but are not identical: there the LUT runs on Sony's
 * developed picture, here on Adobe's.
 *
 * The LUT becomes an RGB table as Camera Raw's Create Profile writes one: 3D,
 * at most 32 divisions (a larger cube is sampled onto 32 by tetrahedral
 * lookup, as Create Profile does), samples stored as 16-bit differences from
 * the identity, then sRGB primaries and encoding, colours outside clipped,
 * amounts 0-2. The bytes are named by their MD5 and stored as Adobe's
 * "big table" text: a little-endian length, zlib, then base 85 in Adobe's
 * alphabet, least significant digit first. Checked against a table Photoshop's
 * Create Profile wrote (md5, header, tail) and by an independent decoder.
 *
 * The samples are read from the LUT's compiled TABLE.BIN (native
 * Lut::saveCompiled, Q12), the values the camera itself grades with. Parsing
 * the .cube text again took about 10 s per LUT on an ILCE-6300. The file is
 * read once, two blue slices in memory at a time, so a 65³ LUT needs no more
 * heap than a 33³ one (well under 1 MB in all).
 *
 * Two files come out of it: a sidecar template (copied beside each RAW, with
 * the shot's base profile filled in), and a look profile to import once into
 * Lightroom / Camera Raw.
 *
 * Pure Java with no Android types: the host tests run it. */
final class LightroomLook {
    /** Create Profile's largest table; older Camera Raw reads no more. */
    static final int MAX_DIVISIONS=32;
    static final String GROUP="LUT Camera";
    private static final String ALPHABET="0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ.-:+=^!/*?`'|()[]{}@%$#";
    private LightroomLook(){}

    /** Adobe's camera matching profile for the Creative Style the shot was
     * developed with, or null. Adobe has none for 黄昏, 夜景, 红叶, 黑白 and
     * 棕褐色, and none for a Picture Effect: then the sidecar names no profile
     * and Lightroom uses its default, instead of naming a wrong one. */
    static String baseProfile(String colorMode,String pictureEffect){
        if(colorMode==null||pictureEffect!=null&&!pictureEffect.equals("off"))return null;
        String[] known={"standard","Camera Standard","vivid","Camera Vivid","neutral","Camera Neutral","portrait","Camera Portrait",
            "landscape","Camera Landscape","clear","Camera Clear","deep","Camera Deep","light","Camera Light"};
        for(int i=0;i<known.length;i+=2)if(known[i].equals(colorMode))return known[i+1];
        return null;
    }

    // ---- TABLE.BIN -> RGB table --------------------------------------------

    private static final int PREFIX=8+4+64,AXES=3*256*3*4,ONE=16384;
    /** The table's divisions for a cube of n. */
    static int divisions(int n){return Math.min(n,MAX_DIVISIONS);}

    /** The RGB table's bytes (DNG SDK dng_rgb_table layout, version 1) of a
     * compiled LUT. lutId: the .cube's SHA-256 the file must carry. */
    static byte[] table(File compiled,String lutId)throws IOException{
        CRC32 crc=new CRC32();InputStream in=new FileInputStream(compiled);
        try{
            byte[] head=new byte[PREFIX+AXES];read(in,head,crc);
            ByteBuffer h=ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
            if(!new String(head,0,8,"US-ASCII").equals("SLUTB001"))throw new IOException("compiled LUT version");
            int n=h.getInt(8);
            if(n<2||n>65||compiled.length()!=PREFIX+AXES+(long)n*n*n*12+4)throw new IOException("compiled LUT size");
            if(!new String(head,12,64,"US-ASCII").equals(lutId))throw new IOException("compiled LUT of another cube");
            // Node positions in the cube (Q14) for every 8-bit input: they carry DOMAIN_MIN / MAX.
            int[][] axis=new int[3][256];boolean unit=true;
            for(int c=0,stride=3;c<3;c++,stride*=n)for(int v=0;v<256;v++){
                int at=PREFIX+(c*256+v)*12;axis[c][v]=h.getInt(at)/stride*ONE+h.getInt(at+8);
                if(Math.abs(axis[c][v]-(int)((v*(n-1L)*ONE+127)/255))>1)unit=false;
                if(axis[c][v]<0||axis[c][v]>(n-1)*ONE||v>0&&axis[c][v]<axis[c][v-1])throw new IOException("compiled LUT axis");
            }
            int m=unit?divisions(n):MAX_DIVISIONS;boolean keep=unit&&m==n;
            int[][] cell=new int[3][m],frac=new int[3][m];
            for(int c=0;c<3;c++)for(int i=0;i<m;i++){
                int pos;
                if(unit)pos=(int)(((long)i*(n-1)*ONE+(m-1)/2)/(m-1));
                else{int x=i*255,v=x/(m-1),r=x%(m-1);pos=axis[c][v]+(r==0?0:(int)((long)(axis[c][v+1]-axis[c][v])*r/(m-1)));}
                int k=Math.min(pos/ONE,n-2);cell[c][i]=k;frac[c][i]=pos-k*ONE;
            }
            byte[] out=new byte[16+m*m*m*6+28];
            u32(out,0,1);u32(out,4,1);u32(out,8,3);u32(out,12,m);
            int[] grid=new int[m];for(int i=0;i<m;i++)grid[i]=grid(i,m);
            // Red outermost in the table, red fastest in the cube.
            int row=n*3;byte[] raw=new byte[n*n*12];int[] low=new int[n*n*3],high=new int[n*n*3];
            int loaded=-1; // the slice in high; low holds the one before it
            for(int b=0;b<m;b++){
                int want=cell[2][b]+1;
                while(loaded<want){int[] t=low;low=high;high=t;slice(in,raw,high,crc);loaded++;}
                int dz=frac[2][b];
                for(int g=0;g<m;g++){
                    int dy=frac[1][g],line=cell[1][g]*row,at=16+(g*m+b)*6;
                    for(int r=0;r<m;r++,at+=m*m*6){
                        int dx=frac[0][r],p0=line+cell[0][r]*3;
                        if(keep){
                            int[] s=dz==0?low:high;int p=p0+(dx==0?0:3)+(dy==0?0:row);
                            u16(out,at,unit16(s[p]<<4)-grid[r]);u16(out,at+2,unit16(s[p+1]<<4)-grid[g]);u16(out,at+4,unit16(s[p+2]<<4)-grid[b]);
                            continue;
                        }
                        // The same tetrahedra and weights as native Lut::apply.
                        int[] s1,s2;int p1,p2,w0,w1,w2,w3;
                        if(dx>=dy){
                            if(dy>=dz){s1=low;p1=p0+3;s2=low;p2=p1+row;w0=ONE-dx;w1=dx-dy;w2=dy-dz;w3=dz;}
                            else if(dx>=dz){s1=low;p1=p0+3;s2=high;p2=p1;w0=ONE-dx;w1=dx-dz;w2=dz-dy;w3=dy;}
                            else{s1=high;p1=p0;s2=high;p2=p0+3;w0=ONE-dz;w1=dz-dx;w2=dx-dy;w3=dy;}
                        }else{
                            if(dz>=dy){s1=high;p1=p0;s2=high;p2=p0+row;w0=ONE-dz;w1=dz-dy;w2=dy-dx;w3=dx;}
                            else if(dz>=dx){s1=low;p1=p0+row;s2=high;p2=p1;w0=ONE-dy;w1=dy-dz;w2=dz-dx;w3=dx;}
                            else{s1=low;p1=p0+row;s2=low;p2=p1+3;w0=ONE-dy;w1=dy-dx;w2=dx-dz;w3=dz;}
                        }
                        int p3=p0+3+row;
                        // Q12 vertices within ±16 and weights summing to 2^14 fit an int.
                        u16(out,at,unit16((low[p0]*w0+s1[p1]*w1+s2[p2]*w2+high[p3]*w3+512)>>10)-grid[r]);
                        u16(out,at+2,unit16((low[p0+1]*w0+s1[p1+1]*w1+s2[p2+1]*w2+high[p3+1]*w3+512)>>10)-grid[g]);
                        u16(out,at+4,unit16((low[p0+2]*w0+s1[p1+2]*w1+s2[p2+2]*w2+high[p3+2]*w3+512)>>10)-grid[b]);
                    }
                }
            }
            while(loaded<n-1){slice(in,raw,high,crc);loaded++;} // a DOMAIN that ends early
            long sum=crc.getValue();byte[] tail=new byte[4];read(in,tail,null);
            if((ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN).getInt()&0xFFFFFFFFL)!=sum)throw new IOException("compiled LUT checksum");
            int end=16+m*m*m*6;
            u32(out,end,0);   // primaries: sRGB
            u32(out,end+4,1); // encoding: sRGB
            u32(out,end+8,0); // gamut: clip
            long two=Double.doubleToLongBits(2.0); // Profile Amount bounds: 0.0 to 2.0 (200 %)
            for(int k=0;k<8;k++)out[end+20+k]=(byte)(two>>>(8*k));
            return out;
        }finally{in.close();}
    }
    private static void read(InputStream in,byte[] bytes,CRC32 crc)throws IOException{
        for(int at=0;at<bytes.length;){int k=in.read(bytes,at,bytes.length-at);if(k<0)throw new IOException("compiled LUT cut short");at+=k;}
        if(crc!=null)crc.update(bytes,0,bytes.length);
    }
    private static void slice(InputStream in,byte[] raw,int[] values,CRC32 crc)throws IOException{
        read(in,raw,crc);ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(values);
    }
    /** 0-65536 (1.0) clipped and scaled to 0-65535. */
    private static int unit16(int v){return v<=0?0:v>=65536?65535:v-((v+32767)>>16);}
    private static void u16(byte[] out,int at,int v){out[at]=(byte)v;out[at+1]=(byte)(v>>8);}
    private static void u32(byte[] out,int at,int v){for(int k=0;k<4;k++)out[at+k]=(byte)(v>>>(8*k));}
    /** The identity's 16-bit value at division i of m. */
    static int grid(int i,int m){return (int)(((long)i*0xFFFF+(m-1)/2)/(m-1));}

    /** Adobe's big-table text (ASCII): length, zlib, base 85 (least significant first). */
    static byte[] encode(byte[] bytes){
        Deflater deflater=new Deflater(Deflater.DEFAULT_COMPRESSION);byte[] data=new byte[bytes.length/2+1024];int size=4;
        u32(data,0,bytes.length);
        try{
            deflater.setInput(bytes);deflater.finish();
            while(!deflater.finished()){
                if(size==data.length){byte[] more=new byte[data.length+data.length/2];System.arraycopy(data,0,more,0,size);data=more;}
                size+=deflater.deflate(data,size,data.length-size);
            }
        }finally{deflater.end();}
        byte[] digits=new byte[85];for(int i=0;i<85;i++)digits[i]=(byte)ALPHABET.charAt(i);
        byte[] text=new byte[size/4*5+(size%4==0?0:size%4+1)];int to=0;
        for(int i=0;i<size;i+=4){
            int len=Math.min(4,size-i),value=0;
            for(int k=0;k<len;k++)value|=(data[i+k]&0xFF)<<(8*k);
            // Unsigned division by 85 without long arithmetic, slow on these CPUs.
            int q=(value>>>1)/85<<1,r=value-q*85;if(r>=85){r-=85;q++;}
            text[to++]=digits[r];
            for(int k=0;k<len;k++){text[to++]=digits[q%85];q/=85;}
        }
        return text;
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
        final String name,id;final byte[] table;
        Look(String name,String id,byte[] table){this.name=name;this.id=id;this.table=table;}
    }
    static Look look(String name,File compiled,String lutId)throws IOException{
        byte[] bytes=table(compiled,lutId);
        return new Look(name,md5(bytes),encode(bytes));
    }

    /** place() writes the shot's crs:CameraProfile after this line. */
    private static final String BASE_AFTER="crs:WhiteBalance=\"As Shot\"\n";
    /** The sidecar without a base profile, split around the table text. */
    static String[] sidecar(Look look){
        StringBuilder x=new StringBuilder(2048);
        x.append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"LUT Camera\">\n")
         .append(" <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n")
         .append("  <rdf:Description rdf:about=\"\"\n")
         .append("    xmlns:crs=\"http://ns.adobe.com/camera-raw-settings/1.0/\"\n");
        attr(x,"   ","Version","17.0");
        attr(x,"   ","ProcessVersion","15.4");
        attr(x,"   ","WhiteBalance","As Shot");
        attr(x,"   ","HasSettings","True");
        String before=x.append("   crs:Table_").append(look.id).append("=\"").toString();x.setLength(0);
        x.append("\"\n>\n   <crs:Look>\n    <rdf:Description\n");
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
        return new String[]{before,x.toString()};
    }

    /** The look as a profile file, as Create Profile writes one, for
     * Lightroom's Import Develop Profiles and Presets; split like sidecar(). */
    static String[] profile(Look look){
        StringBuilder x=new StringBuilder(2048);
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
        String before=x.append("   crs:Table_").append(look.id).append("=\"").toString();x.setLength(0);
        x.append("\"\n");attr(x,"   ","HasSettings","True");
        x.append(">\n");
        alt(x,"   ","Name",look.name);
        alt(x,"   ","Group",GROUP);
        x.append("  </rdf:Description>\n </rdf:RDF>\n</x:xmpmeta>\n");
        return new String[]{before,x.toString()};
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

    /** Bump when the template changes: old files then get replaced (prune). */
    private static final String FORMAT="2";
    /** 8.3 key of a LUT in the cache: its library id and its name (a renamed
     * import gets a new key). */
    static String key(String lutId,String name){
        try{return md5((FORMAT+"\n"+lutId+"\n"+name).getBytes("UTF-8")).substring(0,8);}
        catch(UnsupportedEncodingException e){throw new IllegalStateException(e);}
    }
    static File cached(File dir,String lutId,String name){return new File(dir,key(lutId,name)+".SID");}
    /** The cached sidecar template for this LUT, made from its compiled table
     * when missing: dir/KEY.SID, plus the profile dir/PROFILES/KEY.XMP. */
    static synchronized File prepare(File dir,File compiled,String lutId,String name)throws IOException{
        File cached=cached(dir,lutId,name);
        if(cached.isFile()&&cached.length()>0)return cached;
        Look look=look(name,compiled,lutId);
        LutLibrary.directoryNote(dir,"FORMAT.INI","format=1\ncontent=LUT Camera Lightroom looks: KEY.SID sidecar templates, PROFILES/KEY.XMP profiles, PENDING sidecars still to write\n");
        File profiles=new File(dir,"PROFILES");
        LutLibrary.directoryNote(profiles,"README.TXT","Import these into Lightroom Classic: File > Import Develop Profiles and Presets.\r\nPhotoshop / Camera Raw: copy them to the CameraRaw Settings folder.\r\n");
        String[] text=profile(look);
        write(new File(profiles,key(lutId,name)+".XMP"),text[0].getBytes("UTF-8"),look.table,text[1].getBytes("UTF-8"));
        text=sidecar(look);
        write(cached,text[0].getBytes("UTF-8"),look.table,text[1].getBytes("UTF-8"));
        return cached;
    }
    /** Removes the cached files of every LUT not in keep (keys): deleted or
     * renamed LUTs, older formats, interrupted writes. Notes stay. */
    static synchronized int prune(File dir,Set<String> keep){
        int removed=0;
        for(File folder:new File[]{dir,new File(dir,"PROFILES")}){
            File[] files=folder.listFiles();if(files==null)continue;
            for(File f:files){
                String name=f.getName();
                if(!name.matches("[0-9A-F]{8}\\.(SID|XMP|T[ML]~)")||name.charAt(9)!='T'&&keep.contains(name.substring(0,8)))continue;
                if(f.isFile()&&f.delete())removed++;
            }
        }
        return removed;
    }
    /** The sidecar Lightroom pairs with this JPEG's RAW: same name, .XMP. */
    static File sidecarOf(File photo){return sibling(photo,".XMP");}
    static File sibling(File file,String extension){
        String name=file.getName();int dot=name.lastIndexOf('.');
        return new File(file.getParentFile(),(dot<0?name:name.substring(0,dot))+extension);
    }
    /** Writes the cached sidecar beside a photo just stored, naming its base
     * profile (null: none). A file of that name is a leftover of a deleted
     * photo whose number the camera used again, so it is replaced. */
    static void place(File cached,File photo,String baseProfile)throws IOException{
        if(!photo.isFile())throw new FileNotFoundException(photo.getName());
        long length=cached.length();if(length<=0||length>4L*1024*1024)throw new IOException("bad size "+cached.getName());
        byte[] bytes=new byte[(int)length];DataInputStream in=new DataInputStream(new FileInputStream(cached));
        try{in.readFully(bytes);}finally{in.close();}
        int at=after(bytes,BASE_AFTER.getBytes("US-ASCII"));
        if(at<0)throw new IOException("bad template "+cached.getName());
        StringBuilder base=new StringBuilder();if(baseProfile!=null)attr(base,"   ","CameraProfile",baseProfile);
        File target=sidecarOf(photo);temp(target).delete();
        OutputStream out=new FileOutputStream(temp(target));
        try{out.write(bytes,0,at);out.write(base.toString().getBytes("UTF-8"));out.write(bytes,at,bytes.length-at);out.flush();}
        catch(IOException e){close(out);temp(target).delete();throw e;}
        out.close();publish(target);
    }
    private static int after(byte[] bytes,byte[] mark){
        for(int i=0,end=Math.min(4096,bytes.length-mark.length);i<=end;i++){
            int k=0;while(k<mark.length&&bytes[i+k]==mark[k])k++;
            if(k==mark.length)return i+k;
        }
        return -1;
    }
    /** Temporary extension, one per process: the library may finish a
     * sidecar while a new capture process makes the same template. */
    static volatile String temporary=".TM~";
    private static File temp(File target){return sibling(target,temporary);}
    /** Writes through a temporary name, so a cut-off write leaves no half file. */
    static void write(File target,byte[]... parts)throws IOException{
        temp(target).delete();
        OutputStream out=new FileOutputStream(temp(target));
        try{for(byte[] part:parts)out.write(part);out.flush();}
        catch(IOException e){close(out);temp(target).delete();throw e;}
        out.close();publish(target);
    }
    private static void close(OutputStream out){try{out.close();}catch(IOException ignored){}}
    private static void publish(File target)throws IOException{
        File temp=temp(target);
        if(target.exists()&&!target.delete()){temp.delete();throw new IOException("cannot replace "+target.getName());}
        if(!temp.renameTo(target)){temp.delete();throw new IOException("cannot write "+target.getName());}
    }
}

package io.github.englandlobster.lutcamera;
import java.io.*;
import java.security.MessageDigest;

/** The CUBE stays authoritative. The cache belongs to its managed import folder. */
final class LutBinaryCache {
    static File binary(File cube){return new File(cube.getParentFile(),"TABLE.BIN");}
    /** The compiled table, rebuilt from the cube if it is missing. */
    static File compiled(LutLibrary.Entry entry)throws Exception{
        File table=binary(entry.file);
        if(!table.isFile())Native.compileLut(entry.file.getPath(),table.getPath(),entry.id);
        return table;
    }
    static String digest(File cube)throws Exception{
        MessageDigest hash=MessageDigest.getInstance("SHA-256");InputStream in=new FileInputStream(cube);
        try{byte[] buffer=new byte[32768];long total=0;int n;while((n=in.read(buffer))!=-1){
            total+=n;if(total>LutLibrary.MAX_BYTES)throw new IOException(I18n.t("LUT 超过 64 MB"));hash.update(buffer,0,n);
        }}finally{in.close();}
        return LutLibrary.hex(hash.digest());
    }
    /** knownId: the SHA-256 importFile already computed over these exact
     * staged bytes; reusing it skips a second full read and hash of the
     * file. Null recomputes the digest. */
    static int inspect(File cube,String knownId)throws Exception{
        return Native.compileLut(cube.getPath(),binary(cube).getPath(),knownId!=null?knownId:digest(cube));
    }
    static void verifySource(LutLibrary.Entry entry)throws Exception{
        if(!entry.id.equals(digest(entry.file)))throw new IOException(I18n.t("LUT 内容已变化，请从 LUTS 重新导入"));
    }
}

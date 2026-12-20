package io.github.englandlobster.lutcamera;

import android.content.Context;
import java.io.*;

/** Android side of I18n: the saved 语言 / Language choice (API 10 safe: no
 * Configuration or Locale change, no restart). The card's LANGUAGE.INI decides,
 * so a new or formatted card asks again (LibraryActivity's language page); the
 * SharedPreferences copy only bridges until then. */
final class UiLanguage {
    private UiLanguage(){}
    /** The card's language, else the last one used in the camera, else Chinese. */
    static String load(Context context){
        String card=onCard();if(card!=null)return card;
        try{return I18n.decode(context.getSharedPreferences(I18n.OPTIONS,0).getString(I18n.OPTION_KEY,null));}
        catch(RuntimeException error){android.util.Log.w("LutUI","ui_language_unreadable",error);return I18n.ZH;}
    }
    /** The choice saved on this card, or null: first start, another card, or unreadable. */
    static String onCard(){
        File file=ProductFiles.language();
        if(!file.isFile()||file.length()>256)return null;
        try{
            byte[] bytes=new byte[(int)file.length()];DataInputStream in=new DataInputStream(new FileInputStream(file));
            try{in.readFully(bytes);}finally{in.close();}
            return I18n.fromCard(new String(bytes,"UTF-8"));
        }catch(IOException error){android.util.Log.w("LutUI","ui_language_card_unreadable",error);return null;}
    }
    /** Saves on the card (through a temporary name) and in the camera. True
     * when the card has it: that is what stops the language page asking. */
    static boolean save(Context context,String value){
        String language=I18n.decode(value);
        context.getSharedPreferences(I18n.OPTIONS,0).edit().putString(I18n.OPTION_KEY,language).commit();
        File file=ProductFiles.language(),temp=new File(file.getParentFile(),"LANGUAGE.TM~");
        try{
            LutLibrary.ensureDirectory(file.getParentFile());temp.delete();
            OutputStream out=new FileOutputStream(temp);
            try{out.write(I18n.cardText(language).getBytes("UTF-8"));out.flush();}finally{out.close();}
            if(file.exists()&&!file.delete())throw new IOException("cannot replace "+file.getName());
            if(!temp.renameTo(file))throw new IOException("cannot write "+file.getName());
            return true;
        }catch(IOException error){android.util.Log.w("LutUI","ui_language_card_write_failed",error);temp.delete();return false;}
    }
}

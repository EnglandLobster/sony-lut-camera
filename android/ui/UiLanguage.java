package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;

/** Android side of I18n: the saved 语言 / Language choice (API 10 safe: no
 * Configuration or Locale change, no restart). LanguageChoice decides between
 * the camera's own copy (SharedPreferences) and the card's LANGUAGE.INI. */
final class UiLanguage {
    /** The language page was shown; removed with the first saved choice. */
    private static final String ASKED="asked";
    private UiLanguage(){}
    private static SharedPreferences options(Context context){return context.getSharedPreferences(I18n.OPTIONS,0);}
    private static String inCamera(Context context){
        try{return LanguageChoice.known(options(context).getString(I18n.OPTION_KEY,null));}
        catch(RuntimeException error){android.util.Log.w("LutUI","ui_language_unreadable",error);return null;}
    }
    /** Reads only, in every process: the choice so far, else Chinese. */
    static String load(Context context){
        String camera=inCamera(context);return I18n.decode(camera!=null?camera:onCard());
    }
    /** The library opens: call before it creates its folder on the card. */
    static LanguageChoice decide(Context context){
        String camera=inCamera(context),card=onCard();boolean asked=options(context).getBoolean(ASKED,false);
        String[] files=ProductFiles.library().list();boolean library=files!=null&&files.length>0;
        LanguageChoice choice=LanguageChoice.decide(camera,card,library,asked);
        if(choice.ask){if(!asked)options(context).edit().putBoolean(ASKED,true).commit();}
        else if(choice.saveCamera)store(context,choice.language);
        // Best effort: a write-protected card neither asks nor complains.
        boolean written=choice.saveCard&&writeCard(choice.language);
        SupportDiagnostics.event("ui_language_choice","value="+choice.language+" ask="+choice.ask+" camera="+camera+" card="+card+" library="+library+" asked="+asked+" card_written="+written);
        return choice;
    }
    /** The choice on this card, or null: none, another file, or unreadable. */
    private static String onCard(){
        File file=ProductFiles.language();
        if(!file.isFile()||file.length()>256)return null;
        try{
            byte[] bytes=new byte[(int)file.length()];DataInputStream in=new DataInputStream(new FileInputStream(file));
            try{in.readFully(bytes);}finally{in.close();}
            return I18n.fromCard(new String(bytes,"UTF-8"));
        }catch(IOException error){android.util.Log.w("LutUI","ui_language_card_unreadable",error);return null;}
    }
    private static boolean store(Context context,String language){
        return options(context).edit().putString(I18n.OPTION_KEY,language).remove(ASKED).commit();
    }
    /** True when the next start opens in this language. The camera's copy is
     * enough; the card's alone counts only while the camera has none. */
    static boolean save(Context context,String value){
        String language=I18n.decode(value);boolean camera=store(context,language);
        if(!camera&&inCamera(context)!=null)return false;
        return writeCard(language)||camera;
    }
    private static boolean writeCard(String language){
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

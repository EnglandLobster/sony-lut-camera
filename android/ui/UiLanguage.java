package io.github.englandlobster.lutcamera;

import android.content.Context;

/** Android side of I18n: the saved 语言 / Language choice (API 10 safe:
 * SharedPreferences only, no Configuration or Locale change, no restart). */
final class UiLanguage {
    private UiLanguage(){}
    /** The saved language, Chinese when nothing was saved or it cannot be read. */
    static String load(Context context){
        try{return I18n.decode(context.getSharedPreferences(I18n.OPTIONS,0).getString(I18n.OPTION_KEY,null));}
        catch(RuntimeException error){android.util.Log.w("LutUI","ui_language_unreadable",error);return I18n.ZH;}
    }
    static boolean save(Context context,String value){
        return context.getSharedPreferences(I18n.OPTIONS,0).edit().putString(I18n.OPTION_KEY,I18n.decode(value)).commit();
    }
}

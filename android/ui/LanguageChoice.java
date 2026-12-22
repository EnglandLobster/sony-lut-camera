package io.github.englandlobster.lutcamera;

/** Which language the app opens in, and whether to ask first. The choice in
 * the camera decides. The card's copy (SONYLUT/LANGUAGE.INI) counts only when
 * the camera has none: Sony clears app data after some power-offs. Only a new
 * user is asked: nothing chosen anywhere, and no LUT library of an earlier
 * version on the card (those users keep Chinese, as before).
 *
 * Pure Java with no Android types: the host tests run it. */
final class LanguageChoice {
    final String language;
    /** Show the language page. */
    final boolean ask;
    /** The camera or the card lacks this choice, or holds another one. */
    final boolean saveCamera,saveCard;
    private LanguageChoice(String language,boolean ask,boolean saveCamera,boolean saveCard){this.language=language;this.ask=ask;this.saveCamera=saveCamera;this.saveCard=saveCard;}

    /** camera, card: the stored values, null or anything unknown for none.
     * library: the card had a LUT library before this start touched it.
     * asked: the page was shown before and left without choosing; that
     * start created the library, so it does not make an earlier user. */
    static LanguageChoice decide(String camera,String card,boolean library,boolean asked){
        String own=known(camera),copy=known(card);
        if(own!=null)return new LanguageChoice(own,false,false,!own.equals(copy));
        if(copy!=null)return new LanguageChoice(copy,false,true,false);
        if(library&&!asked)return new LanguageChoice(I18n.ZH,false,true,true);
        return new LanguageChoice(I18n.ZH,true,false,false);
    }
    static String known(String value){return I18n.ZH.equals(value)||I18n.EN.equals(value)?value:null;}
}

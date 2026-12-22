package io.github.englandlobster.lutcamera;

/** Who is asked for the language, and which copy of the choice counts. */
public final class LanguageChoiceTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static void check(String why,LanguageChoice c,String language,boolean ask,boolean camera,boolean card){
        require(c.language.equals(language)&&c.ask==ask&&c.saveCamera==camera&&c.saveCard==card,
            why+": "+c.language+" ask="+c.ask+" saveCamera="+c.saveCamera+" saveCard="+c.saveCard);
    }
    public static void main(String[] args){
        String zh=I18n.ZH,en=I18n.EN;
        check("new user",LanguageChoice.decide(null,null,false,false),zh,true,false,false);
        check("new user left without choosing; that start made the library",LanguageChoice.decide(null,null,true,true),zh,true,false,false);
        check("upgrade with a library, never chose",LanguageChoice.decide(null,null,true,false),zh,false,true,true);
        check("chosen, same card",LanguageChoice.decide(en,en,true,false),en,false,false,false);
        check("chosen, new, formatted or read-only card",LanguageChoice.decide(en,null,false,false),en,false,false,true);
        check("chosen, card with another language",LanguageChoice.decide(en,zh,true,false),en,false,false,true);
        check("chosen Chinese, English card",LanguageChoice.decide(zh,en,true,false),zh,false,false,true);
        check("app data cleared, card remembers",LanguageChoice.decide(null,en,true,false),en,false,true,false);
        check("left the page, then a card with a choice",LanguageChoice.decide(null,en,true,true),en,false,true,false);
        check("unknown values count as none",LanguageChoice.decide("fr","xx",false,false),zh,true,false,false);
        System.out.println("PASS_LANGUAGE_CHOICE only a new user is asked; camera choice first, card as fallback, both kept equal");
    }
}

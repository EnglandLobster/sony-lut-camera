package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 语言 / Language: the default, the stored value, switching, the table
 * (one English entry per Chinese text, no empty text, same placeholders,
 * line breaks and edge spaces) and lookups in both languages.
 * Java 7 / API10: runs on the host and in the API10 emulator (Dalvik
 * String.format and regex). scripts/check_ui_text.py checks that the code
 * uses the table and that the font has every English glyph. */
public final class I18nTest {
    private static void require(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static final Pattern PLACEHOLDER=Pattern.compile("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z%]");
    private static final Pattern CJK=Pattern.compile("[\\u3000-\\u303f\\u4e00-\\u9fff\\uff00-\\uffef]");

    public static void main(String[] args){
        try{
            defaults();
            table();
            chinese();
            english();
            settingsRow();
            languagePage();
        }finally{I18n.use(I18n.ZH);}
        System.out.println("PASS_I18N default zh, stored value, switch both ways, "+I18n.PAIRS.length/2+" entries: unique, non-empty, placeholders/line breaks match, no CJK in English; bilingual Language row first in MENU");
    }

    private static void defaults(){
        I18n.use(null);
        require(I18n.ZH.equals(I18n.current())&&!I18n.english(),"no saved choice → Chinese");
        for(String stored:new String[]{null,"","zh","ZH","EN","english","en-US","fr"})
            require(I18n.ZH.equals(I18n.decode(stored)),"only \"en\" selects English: "+stored);
        require(I18n.EN.equals(I18n.decode("en")),"en decodes to English");
        require(I18n.EN.equals(I18n.next(I18n.ZH))&&I18n.ZH.equals(I18n.next(I18n.EN))&&I18n.EN.equals(I18n.next(null)),"next() toggles");
        I18n.use("en");require(I18n.english()&&I18n.EN.equals(I18n.current()),"use(en)");
        I18n.use("garbage");require(!I18n.english(),"unknown value falls back to Chinese");
        require(I18n.OPTIONS.length()>0&&I18n.OPTION_KEY.length()>0&&I18n.EXTRA.length()>0,"preference and extra names");
    }

    private static void table(){
        String[] pairs=I18n.PAIRS;
        require(pairs.length%2==0&&pairs.length>0,"PAIRS holds zh/en pairs");
        Set<String> keys=new HashSet<String>();
        for(int i=0;i<pairs.length;i+=2){
            String zh=pairs[i],en=pairs[i+1];
            require(zh!=null&&en!=null&&zh.trim().length()>0&&en.trim().length()>0,"empty text at "+i+": "+zh);
            require(keys.add(zh),"duplicate key "+zh);
            require(CJK.matcher(zh).find(),"key is Chinese: "+zh);
            require(!CJK.matcher(en).find(),"English text has no CJK: "+en);
            require(placeholders(zh).equals(placeholders(en)),"placeholders differ: "+zh+" / "+en);
            require(count(zh,'\n')==count(en,'\n'),"line breaks differ: "+zh);
            // 、 is a list separator: ", " in English.
            if(!zh.equals("、"))require(lead(zh)==lead(en)&&trail(zh)==trail(en),"leading/trailing spaces differ: ["+zh+"] / ["+en+"]");
            require(en.indexOf('•')<0,"U+2022 is not in UIFONT.TTF: "+en);
            require(I18n.has(zh),"lookup has "+zh);
        }
    }

    private static void chinese(){
        I18n.use(I18n.ZH);
        for(int i=0;i<I18n.PAIRS.length;i+=2)require(I18n.t(I18n.PAIRS[i])==I18n.PAIRS[i],"Chinese is the key itself");
        require("发现 3 个 LUT".equals(I18n.f("发现 %d 个 LUT",3)),"zh format");
        require("用户指定 · 预装".equals(I18n.parts("用户指定 · 预装")),"zh parts unchanged");
        require("收藏".equals(I18n.pick("收藏","Favorite")),"zh pick");
        require(I18n.t(null)==null,"null passes");
    }

    private static void english(){
        I18n.use(I18n.EN);
        require("Save Mode".equals(I18n.t("保存方式")),"en lookup");
        require("Found 3 LUTs".equals(I18n.f("发现 %d 个 LUT",3)),"en format");
        require("New 2 · Existing 1 · Failed 0".equals(I18n.f("新增 %d · 已存在 %d · 失败 %d",2,1,0)),"en format, three numbers");
        require("Preparing Fuji C200".equals(I18n.f("正在准备 %s","Fuji C200")),"en format with a LUT name");
        require("Curated · Built-in".equals(I18n.parts("用户指定 · 预装")),"catalog source parts");
        require("Imported · 胶片 400".equals(I18n.parts("已导入 · 胶片 400")),"import status keeps the LUT name");
        require("Failed · Not a JPEG photo".equals(I18n.parts("失败 · "+I18n.t("不是 JPEG 照片"))),"failure status");
        require("我的 LUT".equals(I18n.t("我的 LUT"))&&"Kodak Portra400".equals(I18n.t("Kodak Portra400")),"names without an entry stay as they are");
        require("Favorite".equals(I18n.pick("收藏","Favorite"))&&"Favorites".equals(I18n.t("收藏")),"action vs group");
        // Every id the code compares in Chinese has English for the screen.
        for(String id:LibraryHome.SETTINGS)require(I18n.has(id)&&!I18n.t(id).equals(id),"settings row "+id);
        for(String id:new String[]{LutCategories.ALL,LutCategories.RECENT,LutCategories.FAVORITES,LutCategories.CUSTOM,LutCategories.BUILTIN})
            require(I18n.has(id),"category "+id);
        for(CompositionGrid grid:CompositionGrid.values())require(I18n.has(grid.label),"grid "+grid.label);
        require(I18n.has(FilterStorePolicy.NOTICE)&&I18n.has(LibraryChangedException.MESSAGE)&&I18n.has(PhotoHud_FOOTER),"notice constants");
        // Hint bars keep the key glyphs.
        require(I18n.t("↑↓ 选择   ● 确认   MENU 返回").startsWith("↑↓ ")&&I18n.t("↑↓ 选择   ● 确认   MENU 返回").contains("● ")&&I18n.t("↑↓ 选择   ● 确认   MENU 返回").contains("MENU"),"key glyphs kept");
    }
    /** PhotoHud is an Android View; its footer constant is copied here. */
    private static final String PhotoHud_FOOTER="仅本次拍摄生效，退出后恢复";

    /** First-start language page and the card file LANGUAGE.INI. */
    private static void languagePage(){
        require(I18n.CHOICES.length==2&&I18n.ZH.equals(I18n.CHOICES[0])&&I18n.EN.equals(I18n.CHOICES[1]),"简体中文, English");
        require("English".equals(I18n.nativeName(I18n.EN))&&"简体中文".equals(I18n.nativeName(I18n.ZH)),"each language named in itself");
        for(String language:new String[]{I18n.ZH,I18n.EN}){
            I18n.use(language);
            require(I18n.pickerTitle().contains("Language")&&I18n.pickerTitle().contains("语言"),"title in both languages");
            require(I18n.pickerFooter().contains("OK")&&I18n.pickerFooter().contains("确认"),"footer in both languages");
            require("●".equals(I18n.pickerCurrent(language))&&"".equals(I18n.pickerCurrent(I18n.next(language))),"current language marked");
            require(language.equals(I18n.fromCard(I18n.cardText(language))),"card text round trip "+language);
        }
        require("language=zh\n".equals(I18n.cardText("garbage")),"unknown value saved as Chinese");
        require(I18n.ZH.equals(I18n.fromCard("# x\r\nlanguage = zh \r\n".replace(" = ","=")))&&I18n.EN.equals(I18n.fromCard("language=en")),"card file lines, CRLF");
        for(String bad:new String[]{null,"","language=","language=fr","lang=en","en"})require(I18n.fromCard(bad)==null,"no choice on card: "+bad);
    }
    private static void settingsRow(){
        require(LibraryHome.LANGUAGE.equals(LibraryHome.SETTINGS[0]),"语言 / Language is the first settings row");
        for(String language:new String[]{I18n.ZH,I18n.EN}){
            I18n.use(language);
            String title=I18n.settingTitle();
            require(title.contains("语言")&&title.contains("Language"),"row title readable in both: "+title);
            require(I18n.settingDetail().contains("中文")&&I18n.settingDetail().contains("English"),"detail names both languages");
        }
        I18n.use(I18n.ZH);require(I18n.settingTitle().startsWith("语言")&&"中文".equals(I18n.settingValue()),"zh row");
        I18n.use(I18n.EN);require(I18n.settingTitle().startsWith("Language")&&"English".equals(I18n.settingValue()),"en row");
    }

    private static List<String> placeholders(String text){
        List<String> out=new ArrayList<String>();Matcher m=PLACEHOLDER.matcher(text);while(m.find())out.add(m.group());return out;
    }
    private static int count(String text,char c){int n=0;for(int i=0;i<text.length();i++)if(text.charAt(i)==c)n++;return n;}
    private static int lead(String text){int n=0;while(n<text.length()&&(text.charAt(n)==' '||text.charAt(n)=='\n'))n++;return n;}
    private static int trail(String text){int n=0;while(n<text.length()&&(text.charAt(text.length()-1-n)==' '||text.charAt(text.length()-1-n)=='\n'))n++;return n;}
}

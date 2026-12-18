package io.github.englandlobster.lutcamera;

import java.io.IOException;

/** The LUT library on the card is no longer the one this process opened:
 * the card was formatted or replaced while the activity stayed alive (Sony
 * resumes the old LibraryActivity without onCreate). Writers refuse instead
 * of recreating an empty SONYLUT/LIBRARY; the activity reopens the library. */
final class LibraryChangedException extends IOException {
    /** The library is reopened afterwards; LibraryActivity says so only once
     * that open succeeded. */
    static final String MESSAGE=I18n.t("存储卡已更换或格式化");
    LibraryChangedException(){super(MESSAGE);}
    LibraryChangedException(String detail){super(MESSAGE+(detail==null||detail.length()==0?"":"（"+detail+"）"));}
    /** True when e or one of its causes is a LibraryChangedException. */
    static boolean caused(Throwable e){
        for(int depth=0;e!=null&&depth<8;depth++){if(e instanceof LibraryChangedException)return true;if(e.getCause()==e)break;e=e.getCause();}
        return false;
    }
}

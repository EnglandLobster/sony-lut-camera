package io.github.englandlobster.lutcamera;
import android.os.Environment;
import java.io.File;
/** Sony's app data is a tiny RAM-backed partition. User content lives on SD. */
final class ProductFiles {
    private static File root(){return new File(Environment.getExternalStorageDirectory(),"SONYLUT");}
    static File library(){return new File(root(),"LIBRARY");}
    static File photos(){return new File(root(),"PHOTOS");}
    static File builtins(){return new File(root(),"BUILTIN");}
    /** ＋RAW: Lightroom sidecar templates and profiles per LUT (LightroomLook). */
    static File looks(){return new File(root(),"LOOKS");}
    /** Copy of the 语言 / Language choice (LanguageChoice). */
    static File language(){return new File(root(),I18n.CARD_FILE);}
    /** Folder of the settings' copy (SettingsCopy). */
    static File settings(){return root();}
}

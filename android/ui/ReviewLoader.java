package io.github.englandlobster.lutcamera;
import android.graphics.*;
import android.media.ExifInterface;
import java.io.*;
final class ReviewLoader {
    static long capturedAt(File file){
        try{String value=new ExifInterface(file.getPath()).getAttribute(ExifInterface.TAG_DATETIME);
            if(value==null)return 0;
            java.text.SimpleDateFormat parser=new java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss",java.util.Locale.US);parser.setLenient(false);return parser.parse(value).getTime();
        }catch(Exception e){return 0;}
    }
    /** Sets m to EXIF orientation's turn (and mirror) about the origin.
     * False, with m reset, for 1 and unknown values: nothing to do. */
    static boolean orient(Matrix m,int orientation){
        m.reset();switch(orientation){
            case 2:m.setScale(-1,1);return true;case 3:m.setRotate(180);return true;case 4:m.setScale(1,-1);return true;
            case 5:m.setRotate(90);m.postScale(-1,1);return true;case 6:m.setRotate(90);return true;
            case 7:m.setRotate(270);m.postScale(-1,1);return true;case 8:m.setRotate(270);return true;default:return false;
        }
    }
    static Bitmap rotate(Bitmap bitmap,int orientation){
        Matrix m=new Matrix();if(!orient(m,orientation))return bitmap;
        Bitmap rotated=Bitmap.createBitmap(bitmap,0,0,bitmap.getWidth(),bitmap.getHeight(),m,true);if(rotated!=bitmap)bitmap.recycle();return rotated;
    }
}

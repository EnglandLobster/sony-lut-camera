package io.github.englandlobster.lutcamera;
import android.graphics.Bitmap;
import java.nio.ByteBuffer;
final class Native {
    static { System.loadLibrary("sonylut"); }
    static native int inspectLut(String cube);
    static native int compileLut(String cube,String binary,String sha256);
    static native long create(String cube,int workers);
    static native long createCompiled(String cube,String binary,String sha256,int workers);
    static native void destroy(long engine);
    static native String file(long engine,String input,String output,int scale,boolean apply);
    static native String filePipelined(long engine,String input,String output,int scale,boolean apply);
    static native void decodePreviewRgb(ByteBuffer jpeg,ByteBuffer rgb,int width,int height);
    static native void renderPreviewRgb(long engine,ByteBuffer rgb,Bitmap output);
    static native String frame(long engine,ByteBuffer jpeg,int length,Bitmap output);
    static native void deviceValidateUyvy(Object image,int width,int height);
    static native String devicePrescaleInfo(Object image,Object input,int width,int height);
    static native String deviceInfo(Object image);
    static native String devicePreflight();
    static native byte[] deviceRead(Object image,int offset,int length);
    static native String deviceLut(Object image,String cube,int workers);
    static native long saveSonyStream(java.io.InputStream stream,String output);
    static native long prepareDeviceLut(String cube,int workers);
    static native long prepareDeviceLutCompiled(String cube,String binary,String sha256,int workers);
    static native long prepareDeviceLutBudget(String cube,String binary,String sha256,int workers,int cacheMiB);
    static native String deviceLutLoadInfo(long cache);
    static native void releaseDeviceLut(long cache);
    static native String deviceLutCached(Object image,long cache);
    static String deviceLutReview(Object image,long cache,android.graphics.Bitmap bitmap) {
        return deviceLutReviewRegion(image,cache,bitmap,null,0,0,1,null,null,null,false);
    }
    /** descriptor: token from devicePrescaleInfo/deviceDescriptor ("desc=…");
     * the image must still match it before it is mapped. Null checks layout only. */
    static native String deviceLutReviewRegion(Object image,long cache,android.graphics.Bitmap graded,
        android.graphics.Bitmap source,int cropWidth,int cropHeight,int step,int[] gradedBins,int[] sourceBins,String descriptor,boolean fastGrading);
    /** Descriptor summary without the physical address; validates the layout. */
    static native String deviceDescriptor(Object image,int width,int height);
    /** Last LUT sub-stage reached (readable while a worker is stuck). */
    static native String deviceLutStage();
    /** Called from native code at durable LUT milestones. */
    static void lutStage(String stage,String detail){
        SupportDiagnostics.event("lut_native_stage","stage="+stage+" "+detail);
    }
    static native void devicePreview(Object image,android.graphics.Bitmap bitmap,int cropWidth,int cropHeight,int step,int[] bins);
    static native void negativeThumbnail(android.graphics.Bitmap positive,android.graphics.Bitmap negative);
}

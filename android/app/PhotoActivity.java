package io.github.englandlobster.lutcamera;
import android.os.Bundle;
import java.util.UUID;

/** Reuses the accepted pre-JPEG pipeline, with a fixed production contract.
 * The manifest isolates its process: Sony RAW initialization requires a fresh
 * vendor JNI session after leaving capture, while consecutive shots share it. */
public final class PhotoActivity extends PreJpegProbeActivity {
    @Override protected boolean productUi(){return true;}
    @Override public void onCreate(Bundle state){
        // The library's language at launch (it may have changed after this process started).
        String language=getIntent().getStringExtra(I18n.EXTRA);if(language!=null)I18n.use(language);
        String size=getIntent().getStringExtra(UiText.EXTRA);if(size!=null)UiText.use(size);
        getIntent().putExtra("phase","lut").putExtra("init_only",false).putExtra("init_stage","configured")
            .putExtra("map_revision","reference01").putExtra("fresh_session",true).putExtra("normalize_zoom",true)
            .putExtra("continuous",true).putExtra("verify_payloads",false).putExtra("overlap_original",true)
            .putExtra("source_reference",false).putExtra("alternate_overlap",false).putExtra("probe_token",UUID.randomUUID().toString());
        super.onCreate(state);
    }
}

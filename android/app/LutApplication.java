package io.github.englandlobster.lutcamera;

/** Install diagnostics before any Activity, including early initialization failures. */
public final class LutApplication extends android.app.Application {
    @Override public void onCreate(){super.onCreate();
        try{SupportDiagnostics.initialize(this);}catch(Throwable error){android.util.Log.e("LutSupport","recorder initialization failed",error);}
        // 语言 / Language before any page draws, in every process. The capture
        // process then takes the library's current choice from its Intent.
        I18n.use(UiLanguage.load(this));
    }
}

package io.github.englandlobster.sonydevconnect;

import android.app.Application;
import android.os.Process;

public final class DevConnectApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler platform = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread thread, Throwable error) {
                try {
                    StartupDiagnostics.failure("uncaught", error);
                } finally {
                    if (platform != null) {
                        platform.uncaughtException(thread, error);
                    } else {
                        Process.killProcess(Process.myPid());
                    }
                }
            }
        });
        NativeLibs.init(this);
        StartupDiagnostics.phase("application_created " + NativeLibs.environment(this));
    }
}

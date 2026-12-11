package io.github.englandlobster.sonydevconnect;

import android.os.Environment;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Bounded startup journal. Reopen the SD file for each event so a native
 * crash can still leave the last completed checkpoint. */
final class StartupDiagnostics {
    static final String CARD_PATH = "SONYLUT/DEVCONN.TXT";
    private static final String TAG = "SonyDevConnect";
    private static final int MAX_BYTES = 32 * 1024;

    private StartupDiagnostics() {}

    static void phase(String phase) {
        Log.i(TAG, phase);
        append(phase);
    }

    static boolean failure(String phase, Throwable error) {
        Log.e(TAG, phase + " type=" + error.getClass().getName());
        StringBuilder trace = new StringBuilder(phase);
        // Framework/IO exception messages can contain network configuration.
        // Keep exception types, cause chain and frames only.
        for (int cause = 0; error != null && cause < 5; cause++, error = error.getCause()) {
            trace.append('\n').append(error.getClass().getName());
            StackTraceElement[] frames = error.getStackTrace();
            // Loader messages identify the missing library, path or symbol.
            if (error instanceof UnsatisfiedLinkError) {
                String detail = error.getMessage();
                if (detail != null) trace.append(": ").append(detail, 0, Math.min(detail.length(), 512));
            }
            for (int frame = 0; frame < frames.length && frame < 40 && trace.length() < 6000; frame++) {
                trace.append("\n    at ").append(frames[frame]);
            }
        }
        return append(trace.toString());
    }

    /** A file on the mounted SD card (the same root DEVCONN.TXT uses), or null. */
    static File cardFile(String path) {
        if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) return null;
        return new File(Environment.getExternalStorageDirectory(), path);
    }

    private static synchronized boolean append(String event) {
        try {
            File file = cardFile(CARD_PATH);
            if (file == null) return false;
            File directory = file.getParentFile();
            if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) return false;
            byte[] bytes = (System.currentTimeMillis() + " uptime=" + SystemClock.elapsedRealtime()
                + " pid=" + Process.myPid() + " " + event + "\n").getBytes("UTF-8");
            FileOutputStream stream = new FileOutputStream(file, file.length() + bytes.length <= MAX_BYTES);
            try {
                stream.write(bytes);
            } finally {
                stream.close();
            }
            return true;
        } catch (IOException | RuntimeException | LinkageError error) {
            Log.w(TAG, "startup_journal_unavailable type=" + error.getClass().getSimpleName());
            return false;
        }
    }
}

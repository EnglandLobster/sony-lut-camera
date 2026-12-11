package io.github.englandlobster.sonydevconnect;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Loads the bundled Tweak bridge and locates libadbd.
 *
 * The platform copies lib/<abi>/*.so out of the APK into nativeLibraryDir at
 * install time. On Sony 4.1.2 bodies that directory is /data/data/<pkg>/lib,
 * and the snapshot-boot app sync only unpacks native libraries on the first
 * boot after an install or firmware update. On the A7R II 4.01 the loader
 * reported "findLibrary returned null", i.e. the copy was absent. When it is,
 * extract the same bytes from our own APK into a private directory and load
 * them by path.
 */
public final class NativeLibs {
    private static final String[] FALLBACK_ABIS = {"armeabi-v7a", "armeabi"};
    private static final Set<String> LOADED = new HashSet<String>();
    private static volatile Context app;

    private NativeLibs() {}

    static void init(Context context) {
        app = context.getApplicationContext();
    }

    static String environment(Context context) {
        ApplicationInfo info = context.getApplicationInfo();
        return "model=" + Build.MODEL + " sdk=" + Build.VERSION.SDK_INT
            + " abi=" + Build.CPU_ABI + " abi2=" + Build.CPU_ABI2
            + " nativeLibraryDir=" + info.nativeLibraryDir;
    }

    /** Called by RootTask before Shell is touched, so a failure stays retryable. */
    static void requireTweak() {
        load("tweak");
    }

    /** Also used by Shell's static initializer; a no-op once loaded. */
    public static synchronized void load(String name) {
        if (LOADED.contains(name)) return;
        Context context = app;
        String fileName = System.mapLibraryName(name);
        File platform = context == null ? null : new File(context.getApplicationInfo().nativeLibraryDir, fileName);
        if (context == null || platform.isFile()) {
            System.loadLibrary(name);
            LOADED.add(name);
            StartupDiagnostics.phase("native_load_ok lib=" + fileName + " source=platform");
            return;
        }
        StartupDiagnostics.phase("native_platform_missing lib=" + fileName + " " + environment(context)
            + " listing=" + listing(platform.getParentFile()));
        File extracted;
        try {
            extracted = extract(context, fileName, false);
        } catch (IOException error) {
            UnsatisfiedLinkError failure = new UnsatisfiedLinkError(
                "Couldn't load " + name + ": not in nativeLibraryDir and APK extraction failed");
            failure.initCause(error);
            throw failure;
        }
        System.load(extracted.getAbsolutePath());
        LOADED.add(name);
        StartupDiagnostics.phase("native_load_ok lib=" + fileName + " source=apk path=" + extracted.getPath());
    }

    /** Path of a bundled executable such as libadbd.so. */
    static String executable(Context context, String fileName) throws IOException {
        File platform = new File(context.getApplicationInfo().nativeLibraryDir, fileName);
        if (platform.isFile()) return platform.getPath();
        File extracted = extract(context, fileName, true);
        StartupDiagnostics.phase("native_exec_from_apk file=" + fileName + " path=" + extracted.getPath());
        return extracted.getPath();
    }

    static String listing(File directory) {
        if (directory == null) return "none";
        if (!directory.exists()) return "missing";
        String[] names = directory.list();
        if (names == null) return "unreadable";
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < names.length && i < 32; i++) {
            if (i > 0) out.append(',');
            out.append(names[i]).append(':').append(new File(directory, names[i]).length());
        }
        return out.append(']').toString();
    }

    private static synchronized File extract(Context context, String fileName, boolean executable) throws IOException {
        ZipFile apk = new ZipFile(context.getApplicationInfo().sourceDir);
        try {
            ZipEntry entry = null;
            for (String abi : abis()) {
                entry = apk.getEntry("lib/" + abi + "/" + fileName);
                if (entry != null) break;
            }
            if (entry == null || entry.getSize() <= 0) throw new IOException("APK has no " + fileName);
            File directory = context.getDir("NATIVE", Context.MODE_PRIVATE);
            File target = new File(directory, fileName);
            if (!(target.isFile() && target.length() == entry.getSize() && crc(target) == entry.getCrc())) {
                File temp = new File(directory, fileName + ".tmp");
                temp.delete();
                InputStream in = apk.getInputStream(entry);
                try {
                    FileOutputStream out = new FileOutputStream(temp);
                    try {
                        byte[] buffer = new byte[8192];
                        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                        out.getFD().sync();
                    } finally {
                        out.close();
                    }
                } finally {
                    in.close();
                }
                if (temp.length() != entry.getSize() || crc(temp) != entry.getCrc()) {
                    temp.delete();
                    throw new IOException("extracted " + fileName + " does not match APK");
                }
                if (!temp.renameTo(target)) {
                    temp.delete();
                    throw new IOException("cannot install extracted " + fileName);
                }
            }
            target.setReadable(true, false);
            if (executable && !target.setExecutable(true, false)) throw new IOException("cannot mark " + fileName + " executable");
            return target;
        } finally {
            apk.close();
        }
    }

    private static String[] abis() {
        Set<String> seen = new HashSet<String>();
        String[] ordered = {Build.CPU_ABI, Build.CPU_ABI2, FALLBACK_ABIS[0], FALLBACK_ABIS[1]};
        String[] out = new String[ordered.length];
        int count = 0;
        for (String abi : ordered) if (abi != null && abi.length() > 0 && seen.add(abi)) out[count++] = abi;
        String[] result = new String[count];
        System.arraycopy(out, 0, result, 0, count);
        return result;
    }

    private static long crc(File file) throws IOException {
        CRC32 crc = new CRC32();
        FileInputStream in = new FileInputStream(file);
        try {
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0; ) crc.update(buffer, 0, n);
        } finally {
            in.close();
        }
        return crc.getValue();
    }
}

package io.github.englandlobster.sonydevconnect;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/**
 * One-shot Wi-Fi provisioning from SONYLUT/WIFI.TXT on the card.
 *
 * Either key/value lines:
 *   SSID=My Network
 *   PSK=my pass phrase
 * or just two lines, SSID first and password second. An empty or missing
 * password means an open network; 64 hex digits are a raw WPA key. Values
 * keep inner spaces; wrap a value in double quotes to keep leading or trailing
 * spaces. Blank lines and lines starting with # are ignored (in the two-line
 * form only before the SSID, so a password may start with #).
 *
 * The file is copied into the app's own storage and then wiped and deleted.
 * Journal lines and error messages never contain the password.
 */
final class WifiSeed {
    static final String CARD_PATH = "SONYLUT/WIFI.TXT";
    private static final int MAX_BYTES = 4096;

    interface Store { void save(WpaProfile profile) throws Exception; }
    interface Journal { void phase(String event); }

    static final class Result {
        final WpaProfile profile;
        final boolean deleted;
        Result(WpaProfile profile, boolean deleted) { this.profile = profile; this.deleted = deleted; }
    }

    private WifiSeed() {}

    /** Parses the file text. Errors never contain the password. */
    static WpaProfile parse(String text) throws IOException {
        if (text == null) throw new IOException("WIFI.TXT 为空");
        if (text.length() > 0 && text.charAt(0) == '\uFEFF') text = text.substring(1);
        String[] lines = text.split("\r\n|\r|\n", -1);
        // The format is decided by the first two meaningful lines.
        List<String> meaningful = new ArrayList<String>();
        for (String line : lines) {
            if (isBlankOrComment(line)) continue;
            meaningful.add(line);
            if (meaningful.size() == 2) break;
        }
        if (meaningful.isEmpty()) throw new IOException("WIFI.TXT 为空");
        boolean keyed = false;
        for (String line : meaningful) keyed |= key(line) != null;
        String ssid = null, psk = null;
        if (keyed) {
            for (String line : lines) {
                if (isBlankOrComment(line)) continue;
                String key = key(line);
                if (key == null) continue; // other keys and text are ignored
                String value = value(line.substring(line.indexOf('=') + 1));
                if (key.equals("SSID")) {
                    if (ssid != null) throw new IOException("WIFI.TXT 里有多个 SSID");
                    ssid = value;
                } else {
                    if (psk != null) throw new IOException("WIFI.TXT 里有多个 PSK");
                    psk = value;
                }
            }
        } else {
            int at = 0;
            while (isBlankOrComment(lines[at])) at++;
            ssid = value(lines[at++]);
            // The password is the next non-empty line, even if it starts with #.
            while (at < lines.length && lines[at].trim().length() == 0) at++;
            if (at < lines.length) psk = value(lines[at]);
        }
        return profile(ssid, psk);
    }

    static WpaProfile profile(String ssid, String psk) throws IOException {
        if (ssid == null || ssid.length() == 0) throw new IOException("WIFI.TXT 缺少 SSID");
        if (ssid.getBytes("UTF-8").length > 32) throw new IOException("SSID 超过 32 字节");
        for (int i = 0; i < ssid.length(); i++) {
            char c = ssid.charAt(i);
            if (c < 32 || c == 127 || c == '"' || c == '\\') throw new IOException("SSID 含不支持的字符（引号、反斜杠或控制字符）");
        }
        String quoted = "\"" + ssid + "\"";
        if (psk == null || psk.length() == 0) return WpaProfile.open(quoted);
        if (psk.matches("[0-9a-fA-F]{64}")) return new WpaProfile(quoted, psk);
        int bytes = psk.getBytes("UTF-8").length;
        if (bytes < 8 || bytes > 63) throw new IOException("密码长度应为 8–63 个字符");
        for (int i = 0; i < psk.length(); i++) {
            char c = psk.charAt(i);
            if (c < 32 || c == 127) throw new IOException("密码含控制字符");
        }
        return new WpaProfile(quoted, "\"" + psk + "\"");
    }

    /**
     * Imports the seed if present: parse, store privately, then wipe and
     * delete. Returns null when there is no seed. An invalid seed or a failed
     * save keeps the file so the user can fix it and retry.
     */
    static Result importFrom(File seed, Store store, Journal journal) throws Exception {
        if (seed == null || !seed.isFile()) return null;
        journal.phase("wifi_seed_found");
        WpaProfile profile;
        try {
            profile = parse(read(seed));
        } catch (IOException invalid) {
            journal.phase("wifi_seed_invalid deleted=false");
            throw new IOException(CARD_PATH + " 未导入：" + invalid.getMessage());
        }
        try {
            store.save(profile);
        } catch (Exception | LinkageError error) {
            journal.phase("wifi_seed_save_failed type=" + error.getClass().getName() + " deleted=false");
            throw error;
        }
        journal.phase("wifi_seed_imported security=" + (profile.isOpen() ? "open" : "wpa-psk"));
        boolean deleted = wipeAndDelete(seed);
        journal.phase("wifi_seed_deleted=" + deleted);
        return new Result(profile, deleted);
    }

    /** Zero the clusters FAT keeps after unlinking, then delete. */
    static boolean wipeAndDelete(File file) {
        try {
            RandomAccessFile raf = new RandomAccessFile(file, "rw");
            try {
                long length = raf.length();
                byte[] zeros = new byte[(int) Math.min(Math.max(length, 0), MAX_BYTES * 4L)];
                raf.seek(0);
                for (long done = 0; done < length; done += zeros.length)
                    raf.write(zeros, 0, (int) Math.min(zeros.length, length - done));
                raf.getFD().sync();
            } finally {
                raf.close();
            }
        } catch (IOException | RuntimeException ignored) {
            // Still try to delete below.
        }
        return file.delete() || !file.exists();
    }

    private static String read(File seed) throws IOException {
        if (seed.length() > MAX_BYTES) throw new IOException("WIFI.TXT 过大");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        FileInputStream in = new FileInputStream(seed);
        try {
            byte[] buffer = new byte[1024];
            for (int n; (n = in.read(buffer)) > 0; ) {
                bytes.write(buffer, 0, n);
                if (bytes.size() > MAX_BYTES) throw new IOException("WIFI.TXT 过大");
            }
        } finally {
            in.close();
        }
        return new String(bytes.toByteArray(), "UTF-8");
    }

    private static boolean isBlankOrComment(String line) {
        String trimmed = line.trim();
        return trimmed.length() == 0 || trimmed.charAt(0) == '#';
    }

    /** "SSID" or "PSK" for a key line (case-insensitive, spaces around the key allowed), else null. */
    private static String key(String line) {
        int at = line.indexOf('=');
        if (at < 0) return null;
        String key = line.substring(0, at).trim().toUpperCase(java.util.Locale.US);
        return key.equals("SSID") || key.equals("PSK") ? key : null;
    }

    /** Trims surrounding whitespace; "…" keeps everything between the quotes. */
    private static String value(String raw) {
        String value = raw.trim();
        if (value.length() >= 2 && value.charAt(0) == '"' && value.charAt(value.length() - 1) == '"')
            value = value.substring(1, value.length() - 1);
        return value;
    }
}

package io.github.englandlobster.sonydevconnect;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class WifiSeedTest {
    private static final String SECRET = "Pass phrase 8#=x";
    private static final String HEX = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }

    private static void expect(String text, String ssid, String psk) throws IOException {
        WpaProfile p = WifiSeed.parse(text);
        check(p.ssid.equals("\"" + ssid + "\""), "ssid for " + text.replace(SECRET, "<secret>") + " was " + p.ssid);
        check(p.name().equals(ssid), "display name");
        if (psk == null) check(p.isOpen() && p.psk == null, "expected open network");
        else check(!p.isOpen() && p.psk.equals(psk), "psk mismatch");
    }

    private static void rejects(String text, String secret) {
        try {
            WifiSeed.parse(text);
            throw new AssertionError("accepted invalid seed");
        } catch (IOException expected) {
            check(expected.getMessage() != null && expected.getMessage().length() > 0, "message");
            if (secret != null && secret.length() > 0) check(!expected.getMessage().contains(secret), "secret in error");
        }
    }

    private static File write(File dir, String text) throws IOException {
        File f = new File(dir, "WIFI.TXT");
        FileOutputStream out = new FileOutputStream(f);
        try { out.write(text.getBytes("UTF-8")); } finally { out.close(); }
        return f;
    }

    private static void parsing() throws IOException {
        // Key/value form, any key case, spaces around keys, comments, blank lines.
        expect("SSID=Home Net\nPSK=" + SECRET + "\n", "Home Net", "\"" + SECRET + "\"");
        expect("\uFEFF# camera wifi\r\n\r\n  ssid = Home Net\r\n  Psk  =" + SECRET + "\r\n", "Home Net", "\"" + SECRET + "\"");
        expect("PSK=" + SECRET + "\nSSID=Home Net\nSECURITY=WPA2\n", "Home Net", "\"" + SECRET + "\"");
        // Surrounding whitespace on values is trimmed; quotes keep it.
        expect("SSID=  Home Net  \nPSK=\"  " + SECRET + " \"\n", "Home Net", "\"  " + SECRET + " \"");
        // Quotes and backslashes inside a passphrase are passed through.
        expect("SSID=a\nPSK=pa\"ss\\word\n", "a", "\"pa\"ss\\word\"");
        // 64 hex digits are a raw key, not a passphrase.
        expect("SSID=hex\nPSK=" + HEX + "\n", "hex", HEX);
        // Open networks: empty or missing PSK.
        expect("SSID=Cafe Free\nPSK=\n", "Cafe Free", null);
        expect("SSID=Cafe Free\n", "Cafe Free", null);
        // Two-line form, LF/CRLF/CR, BOM, spaces kept inside.
        expect("Home Net\n" + SECRET + "\n", "Home Net", "\"" + SECRET + "\"");
        expect("\uFEFFHome Net\r\n" + SECRET + "\r\n", "Home Net", "\"" + SECRET + "\"");
        expect("Home Net\r" + SECRET, "Home Net", "\"" + SECRET + "\"");
        expect("# comment first\n\nHome Net\n\n#starts-with-hash\n", "Home Net", "\"#starts-with-hash\"");
        expect("Open Net", "Open Net", null);
        expect("中文网络\n" + SECRET + "\n", "中文网络", "\"" + SECRET + "\"");
        // A value containing '=' in the two-line form stays verbatim.
        expect("a=b net\nx=y=z123\n", "a=b net", "\"x=y=z123\"");
        // Invalid or empty files.
        rejects("", null);
        rejects("\uFEFF\r\n\r\n", null);
        rejects("# only a comment\n", null);
        rejects("PSK=" + SECRET + "\n", SECRET);
        rejects("SSID=\nPSK=" + SECRET + "\n", SECRET);
        rejects("SSID=a\nPSK=short\n", "short");
        rejects("SSID=a\nPSK=" + SECRET + SECRET + SECRET + SECRET + "\n", SECRET);
        rejects("SSID=a\nSSID=b\nPSK=" + SECRET + "\n", SECRET);
        rejects("SSID=a\nPSK=" + SECRET + "\nPSK=" + SECRET + "x\n", SECRET);
        rejects("SSID=123456789012345678901234567890123\nPSK=" + SECRET + "\n", SECRET);
        rejects("SSID=bad\"name\nPSK=" + SECRET + "\n", SECRET);
        rejects("SSID=a\nPSK=pass\tword1\n", "pass\tword1");
    }

    private static void importing(File dir) throws Exception {
        final List<String> journal = new ArrayList<String>();
        final List<WpaProfile> stored = new ArrayList<WpaProfile>();
        WifiSeed.Journal log = new WifiSeed.Journal() { public void phase(String e) { journal.add(e); } };
        WifiSeed.Store store = new WifiSeed.Store() { public void save(WpaProfile p) { stored.add(p); } };

        check(WifiSeed.importFrom(new File(dir, "WIFI.TXT"), store, log) == null, "absent seed must be null");
        check(WifiSeed.importFrom(null, store, log) == null, "no card must be null");

        File seed = write(dir, "SSID=Home Net\r\nPSK=" + SECRET + "\r\n");
        WifiSeed.Result r = WifiSeed.importFrom(seed, store, log);
        check(r != null && r.deleted && !seed.exists(), "seed must be deleted after import");
        check(stored.size() == 1 && stored.get(0).psk.equals("\"" + SECRET + "\""), "stored before delete");
        check(journal.contains("wifi_seed_imported security=wpa-psk"), "imported journal " + journal);
        check(journal.contains("wifi_seed_deleted=true"), "deleted journal");

        // Invalid seed: kept so the user can fix it, nothing stored.
        seed = write(dir, "SSID=Home Net\nPSK=short\n");
        try { WifiSeed.importFrom(seed, store, log); throw new AssertionError("invalid accepted"); }
        catch (IOException expected) { check(!expected.getMessage().contains("short"), "secret in error"); }
        check(seed.exists() && stored.size() == 1, "invalid seed must stay and not be stored");
        check(journal.contains("wifi_seed_invalid deleted=false"), "invalid journal");

        // Failed save: kept, error propagates.
        seed = write(dir, "Home Net\n" + SECRET + "\n");
        try {
            WifiSeed.importFrom(seed, new WifiSeed.Store() { public void save(WpaProfile p) throws IOException { throw new IOException("disk"); } }, log);
            throw new AssertionError("save failure swallowed");
        } catch (IOException expected) { }
        check(seed.exists(), "seed must stay when saving failed");

        // Open network import.
        seed = write(dir, "SSID=Cafe\n");
        r = WifiSeed.importFrom(seed, store, log);
        check(r.profile.isOpen() && !seed.exists(), "open import");
        check(journal.contains("wifi_seed_imported security=open"), "open journal");

        // Wipe zeroes content before unlinking (checked on a file we keep open).
        File wiped = write(dir, "SSID=x\nPSK=" + SECRET + "\n");
        java.io.RandomAccessFile keep = new java.io.RandomAccessFile(wiped, "r");
        try {
            check(WifiSeed.wipeAndDelete(wiped) && !wiped.exists(), "wipe+delete");
            byte[] left = new byte[(int) keep.length()];
            keep.readFully(left);
            for (byte b : left) check(b == 0, "content not wiped");
        } finally { keep.close(); }

        // No journal line ever carries the password or any part of the stored key.
        for (String line : journal) {
            check(!line.contains(SECRET) && !line.contains("short") && !line.contains("Pass phrase"), "password in journal: " + line);
            check(!line.contains("Home Net"), "journal should carry status only: " + line);
        }
    }

    public static void main(String[] args) throws Exception {
        parsing();
        File dir = new File(args.length > 0 ? args[0] : System.getProperty("java.io.tmpdir"), "wifiseed-test");
        if (dir.exists()) for (File f : dir.listFiles()) f.delete();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("temp dir");
        try { importing(dir); } finally { for (File f : dir.listFiles()) f.delete(); dir.delete(); }
        System.out.println("PASS WIFI.TXT key/value + two-line formats, CRLF/CR/BOM, comments, spaces in SSID/PSK, quoted values, hex key, open network, invalid/empty files, import→store→wipe→delete, invalid/failed-save seeds kept, no password in journal or errors");
    }
}

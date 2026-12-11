package io.github.englandlobster.sonydevconnect;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/**
 * One Wi-Fi network in wpa_supplicant form: ssid is the quoted name, psk is a
 * quoted passphrase, 64 hex digits, or null for an open network. Never
 * includes credentials in errors.
 */
final class WpaProfile {
    final String ssid, psk;
    WpaProfile(String ssid, String psk) throws IOException {
        this(ssid, psk, false);
    }
    private WpaProfile(String ssid, String psk, boolean open) throws IOException {
        String name = unquote(ssid);
        if (name.getBytes("UTF-8").length < 1 || name.getBytes("UTF-8").length > 32)
            throw new IOException("SSID 格式不正确");
        if (!open && !validPsk(psk)) throw new IOException("网络缺少有效的 WPA2 凭据");
        this.ssid = ssid; this.psk = open ? null : psk;
    }
    static WpaProfile open(String ssid) throws IOException {
        return new WpaProfile(ssid, null, true);
    }
    boolean isOpen() { return psk == null; }
    /** SSID as shown to the user. */
    String name() {
        try { return unquote(ssid); } catch (IOException impossible) { return ssid; }
    }
    /**
     * 64 hex digits, or a quoted 8..63-byte passphrase. wpa_supplicant takes
     * everything up to the last quote, so quotes inside the passphrase are fine.
     */
    private static boolean validPsk(String psk) throws IOException {
        if (psk == null) return false;
        if (psk.matches("[0-9a-fA-F]{64}")) return true;
        if (psk.length() < 2 || psk.charAt(0) != '"' || psk.charAt(psk.length()-1) != '"') return false;
        String inner = psk.substring(1, psk.length()-1);
        int bytes = inner.getBytes("UTF-8").length;
        if (bytes < 8 || bytes > 63) return false;
        for (int i = 0; i < inner.length(); i++) if (inner.charAt(i) < 32 || inner.charAt(i) == 127) return false;
        return true;
    }
    static String unquote(String value) throws IOException {
        if (value == null || value.length() < 2 || value.charAt(0) != '"' || value.charAt(value.length()-1) != '"')
            throw new IOException("网络字段格式不正确");
        StringBuilder result = new StringBuilder();
        for (int i=1; i<value.length()-1; i++) {
            char c = value.charAt(i);
            if (c == '\\') {
                if (++i >= value.length()-1) throw new IOException("网络字段转义不完整");
                c = value.charAt(i);
                if (c != '\\' && c != '"') throw new IOException("不支持的网络字段转义");
            } else if (c == '"' || c < 32) throw new IOException("网络字段含非法字符");
            result.append(c);
        }
        return result.toString();
    }
    static WpaProfile select(String input, String target) throws IOException {
        WpaProfile selected = find(input, target);
        if (selected == null) throw new IOException("当前配置中未找到测试网络");
        return selected;
    }
    /** Like select, but returns null when the target network is not saved. */
    static WpaProfile find(String input, String target) throws IOException {
        WpaProfile selected = null;
        for (Map<String,String> block : blocks(input)) {
            String ssid = block.get("ssid");
            if (ssid == null || !ssid.startsWith("\"") || !target.equals(unquote(ssid))) continue;
            WpaProfile candidate = fromBlock(block);
            if (selected != null && !same(selected.psk, candidate.psk)) throw new IOException("测试网络存在冲突配置");
            selected = candidate;
        }
        return selected;
    }
    /** First saved network we can join (WPA-PSK or open), in file order; null if none. */
    static WpaProfile firstUsable(String input) throws IOException {
        for (Map<String,String> block : blocks(input)) {
            try {
                return fromBlock(block);
            } catch (IOException unusable) {
                // Hex-encoded names, EAP, WEP and broken entries are skipped.
            }
        }
        return null;
    }
    private static WpaProfile fromBlock(Map<String,String> block) throws IOException {
        String ssid = block.get("ssid"), mgmt = block.get("key_mgmt");
        if ("WPA-PSK".equals(mgmt)) return new WpaProfile(ssid, block.get("psk"));
        if ("NONE".equals(mgmt) && block.get("psk") == null && block.get("wep_key0") == null
                && block.get("wep_key1") == null && block.get("wep_key2") == null && block.get("wep_key3") == null)
            return open(ssid);
        throw new IOException("网络必须使用 WPA2-PSK 或不加密");
    }
    private static boolean same(String a, String b) { return a == null ? b == null : a.equals(b); }
    private static java.util.List<Map<String,String>> blocks(String input) throws IOException {
        if (input.length() > 65536) throw new IOException("网络配置过大");
        java.util.List<Map<String,String>> result = new java.util.ArrayList<Map<String,String>>();
        Map<String,String> block = null;
        for (String raw : input.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.equals("network={")) {
                if (block != null) throw new IOException("网络配置结构不正确");
                block = new HashMap<String,String>();
            } else if (line.equals("}") && block != null) {
                result.add(block);
                block = null;
            } else if (block != null && !line.startsWith("#") && line.indexOf('=') > 0) {
                int at = line.indexOf('=');
                String key = line.substring(0,at).trim();
                if (block.put(key,line.substring(at+1).trim()) != null) throw new IOException("网络配置存在重复字段");
            }
        }
        if (block != null) throw new IOException("网络配置未写完");
        return result;
    }
    Properties properties() {
        Properties p = new Properties(); p.setProperty("ssid",ssid); p.setProperty("psk",psk == null ? "" : psk); return p;
    }
    /** Inverse of properties(); an empty psk means an open network. */
    static WpaProfile fromProperties(Properties p) throws IOException {
        String psk = p.getProperty("psk");
        if (psk == null) throw new IOException("保存的网络配置格式不正确");
        return psk.length() == 0 ? open(p.getProperty("ssid")) : new WpaProfile(p.getProperty("ssid"), psk);
    }
}

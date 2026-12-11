package io.github.englandlobster.sonydevconnect;
import java.io.IOException;
public final class WpaProfileTest {
    private static final String PSK="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static String block(String ssid,String secret){return "network={\nssid=\""+ssid+"\"\npsk="+secret+"\nkey_mgmt=WPA-PSK\n}\n";}
    private static void rejects(String source){try{WpaProfile.select(source,"test-network");throw new AssertionError();}catch(IOException expected){if(expected.getMessage().contains(PSK))throw new AssertionError("secret in error");}}
    public static void main(String[] args)throws Exception{
        WpaProfile p=WpaProfile.select(block("unrelated","\"unrelated-secret\"")+block("test-network",PSK),"test-network");
        if(!p.psk.equals(PSK)||p.properties().size()!=2)throw new AssertionError();
        WpaProfile.select(block("test-network","\"test-secret\""),"test-network");
        if(WpaProfile.find(block("other",PSK),"test-network")!=null)throw new AssertionError("absent network must be null");
        if(WpaProfile.find("","test-network")!=null)throw new AssertionError("empty config must be null");
        if(!WpaProfile.find(block("test-network",PSK),"test-network").psk.equals(PSK))throw new AssertionError();
        rejects(block("other",PSK));rejects(block("test-network","\"short\""));
        rejects(block("test-network",PSK)+block("test-network","\"different-secret\""));
        rejects(block("test-network",PSK).replace("key_mgmt=WPA-PSK","key_mgmt=NONE"));
        rejects(block("test-network",PSK).replace("}\n",""));
        // Open networks and the first-usable fallback.
        String open="network={\nssid=\"Cafe\"\nkey_mgmt=NONE\n}\n";
        String eap="network={\nssid=\"Corp\"\nkey_mgmt=WPA-EAP\n}\n";
        String hexName="network={\nssid=436166\npsk="+PSK+"\nkey_mgmt=WPA-PSK\n}\n";
        String wep="network={\nssid=\"Old\"\nkey_mgmt=NONE\nwep_key0=\"abcde\"\n}\n";
        if(WpaProfile.firstUsable("")!=null||WpaProfile.firstUsable(eap+hexName+wep)!=null)throw new AssertionError("unusable networks must be skipped");
        WpaProfile first=WpaProfile.firstUsable(eap+wep+block("home","\"home-secret\"")+open);
        if(!first.name().equals("home")||first.isOpen())throw new AssertionError("first usable WPA");
        first=WpaProfile.firstUsable(eap+open+block("home","\"home-secret\""));
        if(!first.name().equals("Cafe")||!first.isOpen())throw new AssertionError("first usable open");
        if(!WpaProfile.find(open.replace("Cafe","test-network"),"test-network").isOpen())throw new AssertionError("open test network");
        if(WpaProfile.find(block("home","\"home-secret\""),"test-network")!=null)throw new AssertionError("find must stay exact");
        // Saved-profile round trip, including open networks; missing psk is corrupt.
        for(WpaProfile saved:new WpaProfile[]{p,WpaProfile.open("\"Cafe\""),new WpaProfile("\"q\"","\"pa\"ss word\"")}){
            WpaProfile back=WpaProfile.fromProperties(saved.properties());
            if(!back.ssid.equals(saved.ssid)||(back.psk==null?saved.psk!=null:!back.psk.equals(saved.psk)))throw new AssertionError("round trip");
        }
        java.util.Properties broken=new java.util.Properties();broken.setProperty("ssid","\"x\"");
        try{WpaProfile.fromProperties(broken);throw new AssertionError("missing psk accepted");}catch(IOException expected){}
        System.out.println("PASS open networks, first usable saved network skips EAP/WEP/hex names, profile round trip");
        System.out.println("PASS select only test network, absent network returns null, PSK/passphrase validation, conflicting profiles, security type, truncated input, no credential errors");
    }
}

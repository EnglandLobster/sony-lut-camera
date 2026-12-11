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
        System.out.println("PASS select only test network, absent network returns null, PSK/passphrase validation, conflicting profiles, security type, truncated input, no credential errors");
    }
}

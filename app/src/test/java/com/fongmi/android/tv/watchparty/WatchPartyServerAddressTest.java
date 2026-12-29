package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WatchPartyServerAddressTest {

    @Test
    public void acceptsHttpsHosts() {
        assertTrue(isValid("https://party.example.com"));
        assertTrue(isValid("https://203.0.113.8:8443"));
        assertTrue(isValid("https://party.example.com:23450"));
        assertTrue(isValid("https://watch-party.nyat.app:23450"));
        assertTrue(isValid("https://party.example.com/path"));
        assertTrue(isValid("https://my_server.example.com:8443"));
    }

    @Test
    public void acceptsHttpForTrustedLanHosts() {
        assertTrue(isValid("http://10.0.0.8:8080"));
        assertTrue(isValid("http://172.16.20.8:8080"));
        assertTrue(isValid("http://192.168.1.8:8080"));
        assertTrue(isValid("http://127.0.0.1:8080"));
        assertTrue(isValid("http://[fd00::8]:8080"));
        assertTrue(isValid("http://[fe80::8]:8080"));
        assertTrue(isValid("http://nas:8080"));
        assertTrue(isValid("http://nas.local:8080"));
        assertTrue(isValid("http://picktv.lan:8080"));
    }

    @Test
    public void infersMissingScheme() {
        assertEquals("https://party.example.com", normalize("party.example.com"));
        assertEquals("https://party.example.com:23450", normalize("party.example.com:23450"));
        assertEquals("http://192.168.1.8:8080", normalize("192.168.1.8:8080"));
        assertEquals("http://nas:8080", normalize("nas:8080"));
    }

    @Test
    public void cleansPastedNoiseAndInternationalHosts() {
        assertTrue(isValid("\uFEFFhttps://party.example.com"));
        assertTrue(isValid(" https://party.example.com/ "));
        assertTrue(isValid("https://例子.测试:8443"));
        assertTrue(isValid("https://xn--fsqu00a.xn--0zwm56d:8443"));
    }

    @Test
    public void rejectsInsecurePublicHosts() {
        assertFalse(isValid("http://203.0.113.8:8080"));
        assertFalse(isValid("http://party.example.com"));
        assertFalse(isValid("http://watch-party.nyat.app:23450"));
        assertFalse(isValid("http://localhost:8080"));
        assertFalse(isValid("http://0.0.0.0:8080"));
    }

    @Test
    public void rejectsMalformedOrUnsupportedAddresses() {
        assertFalse(isValid(null));
        assertFalse(isValid(""));
        assertFalse(isValid("ftp://192.168.1.8"));
        assertFalse(isValid("https://user@party.example.com"));
        assertFalse(isValid("http://999.1.1.1:8080"));
    }

    private static boolean isValid(String value) {
        return WatchPartyServerAddress.isValid(value);
    }

    private static String normalize(String value) {
        return WatchPartyServerAddress.normalize(value);
    }
}

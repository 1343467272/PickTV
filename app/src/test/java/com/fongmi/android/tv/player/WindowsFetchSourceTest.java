package com.fongmi.android.tv.player;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * The Windows host has to be able to fetch whatever URL the phone hands it, which for the app's own
 * proxy means the phone's LAN address rather than its loopback address.
 */
public class WindowsFetchSourceTest {

    private static final String LAN = "192.168.0.3";

    @Test
    public void loopbackProxyUrlIsReplacedByTheLanAddress() {
        String source = "http://127.0.0.1:9978/proxy?do=WexAiYueYue&domain=aHR0&type=wexfnw.m3u8";

        assertEquals(
                "http://192.168.0.3:9978/proxy?do=WexAiYueYue&domain=aHR0&type=wexfnw.m3u8",
                WindowsFetchClient.reachableFromHost(source, LAN));
    }

    @Test
    public void localhostHostIsReplaced() {
        assertEquals(
                "http://192.168.0.3:9979/proxy?do=hxq",
                WindowsFetchClient.reachableFromHost("http://localhost:9979/proxy?do=hxq", LAN));
    }

    @Test
    public void schemeAndPortSurviveTheRewrite() {
        assertEquals(
                "https://192.168.0.3:8443/stream.m3u8",
                WindowsFetchClient.reachableFromHost("https://127.0.0.1:8443/stream.m3u8", LAN));
    }

    @Test
    public void remoteUrlIsLeftAlone() {
        String source = "https://cdn.example.com/live/index.m3u8?token=abc";
        assertEquals(source, WindowsFetchClient.reachableFromHost(source, LAN));
    }

    @Test
    public void withoutALanAddressNothingChanges() {
        String source = "http://127.0.0.1:9978/proxy";
        assertEquals(source, WindowsFetchClient.reachableFromHost(source, ""));
    }

    @Test
    public void nonHttpInputIsLeftAlone() {
        String source = "C:/Users/me/video.mp4";
        assertEquals(source, WindowsFetchClient.reachableFromHost(source, LAN));
    }

    @Test
    public void ipv6LoopbackIsReplaced() {
        assertEquals(
                "http://192.168.0.3:9978/proxy",
                WindowsFetchClient.reachableFromHost("http://[::1]:9978/proxy", LAN));
    }
}

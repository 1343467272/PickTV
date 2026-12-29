package com.fongmi.android.tv.player.exo;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LocalClearKeyTest {

    private static final String KEY_SET = "{\"keys\":[{\"kty\":\"oct\",\"k\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"kid\":\"BBBBBBBBBBBBBBBBBBBBBB\"}],\"type\":\"temporary\"}";

    @Test
    public void treatsJsonKeySetAsInline() {
        assertTrue(LocalClearKey.isInline(KEY_SET));
    }

    @Test
    public void treatsHttpLicenceAsRemote() {
        assertFalse(LocalClearKey.isInline("https://license.example.com/clearkey"));
        assertFalse(LocalClearKey.isInline("http://license.example.com/clearkey"));
    }

    @Test
    public void ignoresDataUriAndBlankValues() {
        assertFalse(LocalClearKey.isInline("data:application/json;base64,AAAA"));
        assertFalse(LocalClearKey.isInline("   "));
        assertFalse(LocalClearKey.isInline(null));
    }
}

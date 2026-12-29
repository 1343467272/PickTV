package com.fongmi.android.tv.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Version comparison and ABI asset matching for the in-app update. */
public class UpdaterTest {

    @Test
    public void newerPatchVersionWins() {
        assertTrue(Updater.isNewer("5.5.27", "5.5.26"));
        assertFalse(Updater.isNewer("5.5.26", "5.5.26"));
        assertFalse(Updater.isNewer("5.5.25", "5.5.26"));
    }

    @Test
    public void comparesNumericallyNotLexically() {
        assertTrue(Updater.isNewer("5.5.100", "5.5.99"));
        assertTrue(Updater.isNewer("5.10.0", "5.9.9"));
    }

    @Test
    public void shorterVersionIsPaddedWithZeroes() {
        assertFalse(Updater.isNewer("5.5", "5.5.0"));
        assertTrue(Updater.isNewer("5.5.1", "5.5"));
    }

    @Test
    public void malformedRemoteVersionIsNeverNewer() {
        assertFalse(Updater.isNewer("", "5.5.26"));
        assertFalse(Updater.isNewer("latest", "5.5.26"));
        assertFalse(Updater.isNewer("5.x.1", "5.5.26"));
    }

    @Test
    public void normalizesTagPrefixAndSuffix() {
        assertEquals("5.5.27", Updater.normalize("v5.5.27"));
        assertEquals("5.5.27", Updater.normalize("V5.5.27"));
        assertEquals("5.5.27", Updater.normalize("5.5.27-beta1"));
        assertEquals("", Updater.normalize(null));
    }

    @Test
    public void matchesAbiFromAssetName() {
        assertTrue(Updater.matchesAbi("PickTV-5.5.27-arm64-v8a.apk", "arm64-v8a"));
        assertFalse(Updater.matchesAbi("PickTV-5.5.27-armeabi-v7a.apk", "arm64-v8a"));
        assertTrue(Updater.matchesAbi("PickTV-5.5.27-armeabi-v7a.apk", "armeabi-v7a"));
        assertTrue(Updater.matchesAbi("PickTV-5.5.27-armv7.apk", "armeabi-v7a"));
        assertFalse(Updater.matchesAbi("PickTV-universal.apk", "arm64-v8a"));
    }
}

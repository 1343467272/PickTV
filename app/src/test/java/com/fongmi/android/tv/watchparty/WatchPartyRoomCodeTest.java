package com.fongmi.android.tv.watchparty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Map;

public class WatchPartyRoomCodeTest {

    @Test
    public void acceptsZeroOneAndNormalizesLowercase() {
        assertEquals("A10B0C", WatchPartyModels.normalizeRoomCode(" a10b0c "));
        assertTrue(WatchPartyModels.isValidRoomCode("A10B0C"));
        assertTrue(WatchPartyModels.isValidRoomCode("a10b0c"));
    }

    @Test
    public void rejectsAmbiguousLettersSymbolsAndWrongLength() {
        assertFalse(WatchPartyModels.isValidRoomCode("ABI010"));
        assertFalse(WatchPartyModels.isValidRoomCode("ABO010"));
        assertFalse(WatchPartyModels.isValidRoomCode("ABC-10"));
        assertFalse(WatchPartyModels.isValidRoomCode("ABC10"));
        assertFalse(WatchPartyModels.isValidRoomCode("ABC1000"));
    }

    @Test
    public void createBodyCarriesCustomCodeAndOmitsEmptyCode() {
        Map<String, Object> custom = WatchPartyApi.createBody("a10b0c", "key", "Host", "device-12345678", null, null);
        assertEquals("A10B0C", custom.get("roomCode"));

        Map<String, Object> generated = WatchPartyApi.createBody("  ", "key", "Host", "device-12345678", null, null);
        assertFalse(generated.containsKey("roomCode"));
    }
}

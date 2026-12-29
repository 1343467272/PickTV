package com.github.tvbox.osc.migration;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class MigrationFileTest {

    @Test
    public void archiveRoundTripIgnoresWatchPartyWithoutWritingIt() throws Exception {
        JsonObject archive = archive();
        byte[] encoded = MigrationFile.encode(archive, "archive-password".toCharArray());
        JsonObject decoded = MigrationFile.decode(encoded, "archive-password".toCharArray());
        assertEquals(2, decoded.get("formatVersion").getAsInt());
        assertFalse(decoded.has("watchParty"));
    }

    @Test
    public void decoderToleratesWatchPartyFromCurrentPickTv() throws Exception {
        JsonObject archive = archive();
        JsonObject watchParty = new JsonObject();
        watchParty.addProperty("server", "ignored");
        archive.add("watchParty", watchParty);
        byte[] encoded = MigrationFile.encode(archive, "archive-password".toCharArray());
        assertEquals("ignored", MigrationFile.decode(encoded, "archive-password".toCharArray())
                .getAsJsonObject("watchParty").get("server").getAsString());
    }

    @Test(expected = IOException.class)
    public void invalidVersionIsRejected() throws Exception {
        JsonObject archive = archive();
        archive.addProperty("formatVersion", 3);
        MigrationFile.encode(archive, "archive-password".toCharArray());
    }

    private static JsonObject archive() {
        JsonObject archive = new JsonObject();
        archive.addProperty("formatVersion", 2);
        for (String key : new String[]{"configs", "sites", "lives", "favorites", "history", "tracks", "devices"}) {
            archive.add(key, new JsonArray());
        }
        return archive;
    }
}

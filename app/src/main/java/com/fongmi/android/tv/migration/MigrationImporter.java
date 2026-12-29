package com.fongmi.android.tv.migration;

import android.content.Context;

import com.fongmi.android.tv.App;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class MigrationImporter {

    private MigrationImporter() {
    }

    public static void restoreWithRollback(Context context, MigrationArchiveV2 archive, MigrationSelection selection, boolean replace) throws Exception {
        MigrationSelection all = new MigrationSelection();
        all.sources = all.favorites = all.history = all.preferences = all.credentials = all.cookies = all.watchParty = all.devices = all.unknownPreferences = true;
        MigrationArchiveV2 rollback = MigrationStore.capture(context, all);
        byte[] plain = App.gson().toJson(rollback).getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = MigrationRollback.encrypt(plain);
        Arrays.fill(plain, (byte) 0);
        try {
            MigrationStore.restore(context, archive, selection, replace);
        } catch (Exception original) {
            try {
                byte[] restored = MigrationRollback.decrypt(encrypted);
                MigrationArchiveV2 snapshot = App.gson().fromJson(new String(restored, StandardCharsets.UTF_8), MigrationArchiveV2.class);
                Arrays.fill(restored, (byte) 0);
                MigrationStore.restore(context, snapshot, all, true);
            } catch (Exception rollbackError) {
                original.addSuppressed(rollbackError);
            }
            throw original;
        } finally {
            Arrays.fill(encrypted, (byte) 0);
        }
    }
}

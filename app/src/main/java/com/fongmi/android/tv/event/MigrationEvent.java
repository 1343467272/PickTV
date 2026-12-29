package com.fongmi.android.tv.event;

import com.fongmi.android.tv.migration.MigrationSelection;

import org.greenrobot.eventbus.EventBus;

public record MigrationEvent(MigrationSelection selection, boolean replace) {
    public static void imported(MigrationSelection selection, boolean replace) {
        EventBus.getDefault().post(new MigrationEvent(selection, replace));
    }
}

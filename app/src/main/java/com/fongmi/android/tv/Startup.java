package com.fongmi.android.tv;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.startup.Initializer;

import com.fongmi.android.tv.event.EventIndex;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.activity.CrashActivity;
import com.fongmi.android.tv.watchparty.WatchPartySetting;
import com.github.catvod.bean.Doh;
import com.github.catvod.net.OkHttp;
import com.orhanobut.logger.AndroidLogAdapter;
import com.orhanobut.logger.Logger;
import com.orhanobut.logger.PrettyFormatStrategy;

import org.greenrobot.eventbus.EventBus;

import java.util.Collections;
import java.util.List;

import cat.ereza.customactivityoncrash.config.CaocConfig;

public class Startup implements Initializer<Void> {

    @NonNull
    @Override
    public Void create(@NonNull Context context) {
        CaocConfig.Builder.create().trackActivities(true).backgroundMode(CaocConfig.BACKGROUND_MODE_SILENT).errorActivity(CrashActivity.class).apply();
        Logger.addLogAdapter(new AndroidLogAdapter(PrettyFormatStrategy.newBuilder().methodCount(0).showThreadInfo(false).tag("TV").build()));
        EventBus.builder().addIndex(new EventIndex()).installDefaultEventBus();
        try {
            OkHttp.dns().setDoh(Doh.objectFrom(Setting.getDoh()));
        } catch (Throwable ignored) {
            // A foreign or legacy preference must not prevent the app from starting.
            Setting.putDoh("");
        }
        try {
            OkHttp.dns().setServer(Setting.getDnsServer());
            // An unparsable address must not silently fall back to the system resolver every launch.
            if (OkHttp.dns().hasServer() != !Setting.getDnsServer().isEmpty()) Setting.putDnsServer("");
        } catch (Throwable ignored) {
            Setting.putDnsServer("");
        }
        try {
            WatchPartySetting.cleanupRemovedSettings();
        } catch (Throwable ignored) {}
        return null;
    }

    @NonNull
    @Override
    public List<Class<? extends Initializer<?>>> dependencies() {
        return Collections.emptyList();
    }
}

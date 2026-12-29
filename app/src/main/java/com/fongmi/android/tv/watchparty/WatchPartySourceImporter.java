package com.fongmi.android.tv.watchparty;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.impl.Callback;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

final class WatchPartySourceImporter {

    record Result(boolean success, String error) {
    }

    private final AtomicLong generation = new AtomicLong();
    private Config activePrevious;
    private Config activeImported;
    private boolean removeActiveImported;

    void cancel() {
        generation.incrementAndGet();
        Config previous = activePrevious;
        Config imported = activeImported;
        boolean removeImported = removeActiveImported;
        clearActive();
        if (imported == null) return;
        if (removeImported) Config.delete(imported.getUrl(), imported.getType());
        Config target = previous == null || previous.isEmpty() ? Config.vod() : previous;
        VodConfig.load(target, new Callback());
    }

    void ensure(WatchPartyModels.MediaDescriptor media, WatchPartyModels.SourceBundle bundle, Consumer<Result> callback) {
        long request = generation.incrementAndGet();
        if (media == null || WatchPartyModels.value(media.siteKey).isEmpty()) {
            callback.accept(new Result(false, text(R.string.party_source_missing)));
            return;
        }
        if (!VodConfig.get().getSite(media.siteKey).isEmpty()) {
            callback.accept(new Result(true, null));
            return;
        }
        String sourceUrl = bundle == null ? "" : WatchPartySourceUrls.normalize(bundle.vodConfigUrl);
        if (sourceUrl.isEmpty()) {
            callback.accept(new Result(false, text(R.string.party_source_not_shared)));
            return;
        }
        if (sourceUrl.equals(VodConfig.getUrl())) {
            callback.accept(new Result(false, text(R.string.party_source_wrong_config)));
            return;
        }

        Config previous = VodConfig.get().getConfig();
        boolean existed = AppDatabase.get().getConfigDao().find(sourceUrl, 0) != null;
        Config imported = Config.find(sourceUrl, 0);
        activePrevious = previous;
        activeImported = imported;
        removeActiveImported = !existed;
        VodConfig.load(imported, new Callback() {
            @Override
            public void success() {
                if (request != generation.get()) return;
                if (VodConfig.get().getSite(media.siteKey).isEmpty()) {
                    restore(request, previous, imported, !existed, text(R.string.party_source_wrong_config), callback);
                    return;
                }
                saveLive(bundle);
                clearActive();
                callback.accept(new Result(true, null));
            }

            @Override
            public void error(String msg) {
                if (request != generation.get()) return;
                String error = msg == null || msg.isBlank() ? text(R.string.party_source_download_failed) : msg;
                restore(request, previous, imported, !existed, error, callback);
            }
        });
    }

    private void restore(long request, Config previous, Config imported, boolean removeImported, String error, Consumer<Result> callback) {
        if (previous == null || previous.isEmpty()) {
            if (removeImported) Config.delete(imported.getUrl(), imported.getType());
            Config fallback = Config.vod();
            VodConfig.load(fallback, new Callback() {
                @Override
                public void success() {
                    finish();
                }

                @Override
                public void error(String ignored) {
                    finish();
                }

                private void finish() {
                    if (request == generation.get()) {
                        clearActive();
                        callback.accept(new Result(false, error));
                    }
                }
            });
            return;
        }
        VodConfig.load(previous, new Callback() {
            @Override
            public void success() {
                finish();
            }

            @Override
            public void error(String ignored) {
                finish();
            }

            private void finish() {
                if (removeImported) Config.delete(imported.getUrl(), imported.getType());
                if (request == generation.get()) {
                    clearActive();
                    callback.accept(new Result(false, error));
                }
            }
        });
    }

    private void saveLive(WatchPartyModels.SourceBundle bundle) {
        if (bundle == null) return;
        String liveUrl = WatchPartySourceUrls.normalize(bundle.liveConfigUrl);
        if (!liveUrl.isEmpty()) Config.find(liveUrl, 1).save();
    }

    private String text(int id) {
        return App.get().getString(id);
    }

    private void clearActive() {
        activePrevious = null;
        activeImported = null;
        removeActiveImported = false;
    }
}

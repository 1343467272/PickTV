package com.fongmi.android.tv.offline;

import com.fongmi.android.tv.api.Decoder;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.utils.Json;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Resolves the source site of an offline download.
 *
 * <p>The offline library outlives the source config it was fetched from: a download made from one
 * configured source keeps playing after the user switches to another, but its site is then missing
 * from {@link VodConfig}, so the show's episode list cannot be fetched and "cache more episodes"
 * offers nothing beyond what is already on disk. This resolver searches the other stored source
 * configs for the site and registers it as a transient site, so the ordinary detail/player paths
 * resolve exactly as they did when the download was created.</p>
 */
public final class OfflineSourceResolver {

    private static final String TAG = "OfflineSource";

    private OfflineSourceResolver() {
    }

    /** Returns the site from the active config, or from another stored config; never null. */
    public static Site ensure(String key) {
        if (key == null || key.isEmpty()) return new Site();
        Site active = VodConfig.get().getSite(key);
        if (!active.isEmpty()) return active;
        Site resolved = searchConfigs(key);
        if (!resolved.isEmpty()) VodConfig.putTransientSite(resolved);
        return resolved;
    }

    private static Site searchConfigs(String key) {
        String activeUrl = VodConfig.getUrl();
        for (Config config : Config.findUrls()) {
            if (config == null || config.getUrl().isEmpty() || config.getUrl().equals(activeUrl)) continue;
            try {
                JsonObject object = Json.parse(Decoder.getJson(UrlUtil.convert(config.getUrl()), TAG)).getAsJsonObject();
                String spider = Json.safeString(object, "spider");
                for (JsonElement element : Json.safeListElement(object, "sites")) {
                    Site site = Site.objectFrom(element, spider);
                    if (key.equals(site.getKey()) && !site.isEmpty()) return site;
                }
            } catch (Throwable ignored) {
                // A broken or unavailable secondary config must not break offline playback.
            }
        }
        return new Site();
    }
}

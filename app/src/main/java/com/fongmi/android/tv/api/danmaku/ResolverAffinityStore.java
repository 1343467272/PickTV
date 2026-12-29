package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Map;

/**
 * Pure-Java port of {@code uosc_danmaku/modules/resolver_affinity.lua}.
 *
 * <p>A query host that once produced danmaku through a community node is remembered, so the next
 * episode of the same source starts from the node that actually works instead of re-probing the
 * whole chain. Records live in the association history document under {@code _resolver_affinity},
 * keyed by a caller supplied directory (the WinUI script uses the media directory; Android uses the
 * play key or the watched site) and by the query host.
 */
public final class ResolverAffinityStore {

    public static final String ROOT_KEY = "_resolver_affinity";
    public static final String MODE_API = "api";
    public static final String MODE_FALLBACK = "fallback";

    private ResolverAffinityStore() {
    }

    /** One remembered node. */
    public static final class Record {
        public final String server;
        public final String mode;
        public final long updatedAt;

        public Record(String server, String mode, long updatedAt) {
            this.server = server;
            this.mode = mode;
            this.updatedAt = updatedAt;
        }

        public boolean isApi() {
            return MODE_API.equals(mode);
        }
    }

    /** {@code source_key}: the lower-case host, without credentials, port or a leading {@code www.}. */
    public static String sourceKey(String query) {
        if (query == null) return null;
        String value = query.trim();
        int scheme = value.indexOf("://");
        if (scheme < 0) return null;
        String rest = value.substring(scheme + 3);
        int end = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String host = rest.substring(0, end).toLowerCase();
        int at = host.lastIndexOf('@');
        if (at >= 0) host = host.substring(at + 1);
        int colon = host.lastIndexOf(':');
        if (colon >= 0) host = host.substring(0, colon);
        if (host.startsWith("www.")) host = host.substring(4);
        return host.isEmpty() ? null : host;
    }

    public static Record get(JsonObject root, String directory, String query) {
        if (root == null || directory == null) return null;
        String key = sourceKey(query);
        if (key == null) return null;
        JsonObject byDirectory = object(root, ROOT_KEY, directory);
        if (byDirectory == null) return null;
        JsonElement element = byDirectory.get(key);
        if (element == null || !element.isJsonObject()) return null;
        JsonObject record = element.getAsJsonObject();
        String server = string(record, "server");
        if (server.isEmpty()) return null;
        return new Record(server, string(record, "mode"), longValue(record, "updated_at"));
    }

    public static boolean set(JsonObject root, String directory, String query, String server, String mode, long updatedAt) {
        if (root == null || directory == null || server == null || server.isEmpty()) return false;
        if (!MODE_API.equals(mode) && !MODE_FALLBACK.equals(mode)) return false;
        String key = sourceKey(query);
        if (key == null) return false;
        JsonObject byDirectory = ensureDirectory(root, directory);
        JsonObject record = new JsonObject();
        record.addProperty("server", stripTrailingSlashes(server));
        record.addProperty("mode", mode);
        record.addProperty("updated_at", updatedAt > 0 ? updatedAt : System.currentTimeMillis() / 1000L);
        byDirectory.add(key, record);
        return true;
    }

    public static boolean clear(JsonObject root, String directory, String query, String expectedServer) {
        if (root == null || directory == null) return false;
        String key = sourceKey(query);
        if (key == null) return false;
        JsonObject byDirectory = object(root, ROOT_KEY, directory);
        if (byDirectory == null) return false;
        JsonElement element = byDirectory.get(key);
        if (element == null || !element.isJsonObject()) return false;
        if (expectedServer != null && !expectedServer.isEmpty()
                && !stripTrailingSlashes(string(element.getAsJsonObject(), "server"))
                        .equalsIgnoreCase(stripTrailingSlashes(expectedServer))) {
            return false;
        }
        byDirectory.remove(key);
        if (byDirectory.isEmpty()) root.remove(ROOT_KEY);
        return true;
    }

    /** Removes every affinity entry that points at a node the user has since deleted. */
    public static int prune(JsonObject root, java.util.List<String> configuredServers) {
        if (root == null) return 0;
        JsonElement element = root.get(ROOT_KEY);
        if (element == null || !element.isJsonObject()) return 0;
        int removed = 0;
        JsonObject byDirectoryRoot = element.getAsJsonObject();
        for (Map.Entry<String, JsonElement> directory : new java.util.ArrayList<>(byDirectoryRoot.entrySet())) {
            if (!directory.getValue().isJsonObject()) continue;
            JsonObject byDirectory = directory.getValue().getAsJsonObject();
            for (Map.Entry<String, JsonElement> host : new java.util.ArrayList<>(byDirectory.entrySet())) {
                if (!host.getValue().isJsonObject()) continue;
                String server = string(host.getValue().getAsJsonObject(), "server");
                if (DanmakuServerPolicy.isConfigured(server, configuredServers)) continue;
                byDirectory.remove(host.getKey());
                removed++;
            }
            if (byDirectory.isEmpty()) byDirectoryRoot.remove(directory.getKey());
        }
        if (byDirectoryRoot.isEmpty()) root.remove(ROOT_KEY);
        return removed;
    }

    private static JsonObject ensureDirectory(JsonObject root, String directory) {
        JsonElement element = root.get(ROOT_KEY);
        JsonObject byDirectoryRoot;
        if (element != null && element.isJsonObject()) {
            byDirectoryRoot = element.getAsJsonObject();
        } else {
            byDirectoryRoot = new JsonObject();
            root.add(ROOT_KEY, byDirectoryRoot);
        }
        JsonElement byDirectory = byDirectoryRoot.get(directory);
        if (byDirectory != null && byDirectory.isJsonObject()) return byDirectory.getAsJsonObject();
        JsonObject created = new JsonObject();
        byDirectoryRoot.add(directory, created);
        return created;
    }

    private static JsonObject object(JsonObject parent, String key, String child) {
        if (parent == null) return null;
        JsonElement element = parent.get(key);
        if (element == null || !element.isJsonObject()) return null;
        JsonElement nested = element.getAsJsonObject().get(child);
        return nested != null && nested.isJsonObject() ? nested.getAsJsonObject() : null;
    }

    private static String string(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return "";
        try {
            return object.get(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static long longValue(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) return 0L;
        try {
            return object.get(key).getAsLong();
        } catch (Exception e) {
            return 0L;
        }
    }

    static String stripTrailingSlashes(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) result = result.substring(0, result.length() - 1);
        return result;
    }
}

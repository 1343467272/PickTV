package com.fongmi.android.tv.api.loader;

import com.fongmi.android.tv.node.AndroidNodeSourceManager;
import com.fongmi.android.tv.node.NodeSpider;
import com.github.catvod.crawler.Spider;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class NodeLoader {
    private final Map<String, NodeSpider> spiders = new ConcurrentHashMap<>();

    public Spider getSpider(String key, String api, String ext) {
        return spiders.computeIfAbsent(key, ignored -> new NodeSpider(api, ext));
    }

    public void clear() { spiders.clear(); }

    public void close() {
        clear();
        AndroidNodeSourceManager.get().close();
    }
}

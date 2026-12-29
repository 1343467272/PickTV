package com.fongmi.android.tv.api.loader;

import com.fongmi.android.tv.App;
import com.fongmi.chaquo.Loader;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class PyLoader {

    private final ConcurrentHashMap<String, Spider> spiders;
    private volatile Loader loader;
    private volatile boolean unavailable;
    private volatile String recent;

    public PyLoader() {
        spiders = new ConcurrentHashMap<>();
    }

    // Python 只在真正用到 py 源时才启动。启动失败（例如依赖打包不全）不能再让
    // BaseLoader 的类初始化一起失败，否则首页/配置加载会直接 NoClassDefFoundError。
    private Loader getLoader() {
        if (loader != null) return loader;
        if (unavailable) return null;
        synchronized (this) {
            if (loader == null && !unavailable) {
                try {
                    loader = new Loader();
                } catch (Throwable e) {
                    unavailable = true;
                    e.printStackTrace();
                }
            }
            return loader;
        }
    }

    public void clear() {
        spiders.values().forEach(Spider::destroy);
        spiders.clear();
        recent = null;
    }

    public void setRecent(String recent) {
        this.recent = recent;
    }

    public Spider getSpider(String key, String api, String ext) {
        return spiders.computeIfAbsent(key, k -> {
            Loader loader = getLoader();
            if (loader == null) return new SpiderNull();
            try {
                Spider spider = loader.spider(api);
                spider.siteKey = key;
                spider.init(App.get(), ext);
                return spider;
            } catch (Throwable e) {
                e.printStackTrace();
                return new SpiderNull();
            }
        });
    }

    public Object[] proxy(Map<String, String> params) throws Exception {
        if (recent == null) return null;
        Spider spider = spiders.get(recent);
        return spider != null ? spider.proxy(params) : null;
    }
}

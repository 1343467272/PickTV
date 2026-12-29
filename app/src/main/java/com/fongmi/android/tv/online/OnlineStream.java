package com.fongmi.android.tv.online;

import androidx.annotation.NonNull;

import java.util.HashMap;
import java.util.Map;

/** One playable line produced by an external-link resolver. */
public final class OnlineStream {

    public final String qualityId;
    public final String label;
    public final String url;
    public final String type;
    private final Map<String, String> headers;

    public OnlineStream(String qualityId, String label, String url, String type, Map<String, String> headers) {
        this.qualityId = qualityId == null || qualityId.isEmpty() ? "best" : qualityId;
        this.label = label == null ? "" : label;
        this.url = url;
        this.type = type == null ? "" : type;
        this.headers = headers == null ? new HashMap<>() : new HashMap<>(headers);
    }

    @NonNull
    public Map<String, String> headers() {
        return new HashMap<>(headers);
    }
}

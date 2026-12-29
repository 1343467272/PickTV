package com.github.tvbox.osc.migration;

import java.util.Locale;

public enum SourceType {
    JAVA, PYTHON, JAVASCRIPT, JSON;

    public static SourceType classify(String api, String ext) {
        String value = ((api == null ? "" : api) + " " + (ext == null ? "" : ext)).toLowerCase(Locale.US);
        if (value.contains(".py") || value.startsWith("py:") || value.contains("python")) return PYTHON;
        if (value.contains(".js") || value.startsWith("js:") || value.contains("drpy")) return JAVASCRIPT;
        if (value.contains(".jar") || value.startsWith("csp_") || value.startsWith("java:")) return JAVA;
        return JSON;
    }
}

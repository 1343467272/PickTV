package com.github.tvbox.osc.migration;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SourceTypeTest {

    @Test
    public void classifiesAllSupportedSourceTypes() {
        assertEquals(SourceType.JAVA, SourceType.classify("csp_Douban", "./spider.jar"));
        assertEquals(SourceType.PYTHON, SourceType.classify("py:site", "site.py"));
        assertEquals(SourceType.JAVASCRIPT, SourceType.classify("drpy2", "site.js"));
        assertEquals(SourceType.JSON, SourceType.classify("https://example/api.php", ""));
    }
}

package com.fongmi.android.tv.setting;

import androidx.media3.ui.danmaku.DanmakuConfig;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.danmaku.DanmakuServerPolicy;
import com.github.catvod.utils.Prefers;

import java.util.ArrayList;
import java.util.List;

public class DanmakuSetting {

    private static final float MIN_TEXT_SCALE = 0.5f;
    private static final float MAX_TEXT_SCALE = 3.0f;
    private static final float MIN_TRANSPARENCY = 0.0f;
    private static final float MAX_TRANSPARENCY = 0.9f;
    private static final float MIN_STROKE_WIDTH_MULTIPLIER = 0.05f;
    private static final float MAX_STROKE_WIDTH_MULTIPLIER = 0.3f;
    private static final float MIN_PROJECTION_OFFSET = 0.02f;
    private static final float MAX_PROJECTION_OFFSET = 0.15f;
    private static final long MIN_TIME_OFFSET_MS = -300000L;
    private static final long MAX_TIME_OFFSET_MS = 300000L;
    private static final long MIN_DURATION_MS = 3000L;
    private static final long MAX_DURATION_MS = 15000L;
    private static final long MIN_FIXED_DURATION_MS = 2000L;
    private static final long MAX_FIXED_DURATION_MS = 10000L;
    private static final int MIN_MAX_ON_SCREEN = 10;
    private static final int MAX_MAX_ON_SCREEN = 500;
    private static final float MIN_SCROLL_AREA_RATIO = 0.1f;
    private static final float MAX_SCROLL_AREA_RATIO = 1.0f;
    private static final float MIN_SCROLL_GAP_RATIO = 0.0f;
    private static final float MAX_SCROLL_GAP_RATIO = 5.0f;
    private static final float MIN_LINE_SPACING = 1.0f;
    private static final float MAX_LINE_SPACING = 2.0f;
    private static final int MIN_MAX_SCROLL_LINES = 0;
    private static final int MAX_MAX_SCROLL_LINES = 20;
    private static final int MIN_MAX_FIXED_LINES = 0;
    private static final int MAX_MAX_FIXED_LINES = 10;

    /**
     * APK 默认的弹幕外观。这些值故意不同于引擎的 {@code DanmakuConfig.DEFAULT}（1.0 / 0 / false），
     * 所以「重置」按钮和读取默认值都必须走这里，避免两处各写一份而漂移。
     */
    public static final float DEFAULT_TEXT_SCALE = 1.4f;
    public static final float DEFAULT_SCROLL_GAP_RATIO = 1.0f;
    public static final boolean DEFAULT_SCROLL_FIXED_VELOCITY = false;

    /** yaozhi-mpv 内置 uosc_danmaku 默认弹幕服务器（有序，可用 '|' 或 '#' 加备注）。 */
    public static final String DEFAULT_API_SERVERS = "https://danmu.cynn.top/cynnsq|炊烟袅袅,https://api.dandanplay.net";
    /** uosc_danmaku 默认兜底节点：B站/爱腾优非动画弹幕的链接解析代理。 */
    public static final String DEFAULT_FALLBACK_SERVERS = "https://dmku.hls.one,https://danmaku-api.152468.xyz";
    /** uosc_danmaku 默认 TMDB API Key（base64 存储，与 WinUI 保持一致）。 */
    public static final String DEFAULT_TMDB_API_KEY = "NmJmYjIxOTZkNzIyN2UyMTIzMGM3Y2YzZjQ4MDNkZGM=";
    /** uosc_danmaku 默认标题额外替换规则：内容为 JSON，替换模式为 lua 的 string.gsub 语义。 */
    public static final String DEFAULT_TITLE_REPLACE = "[{\"rules\":[{\"^〔(.-)〕\":\"%1\"},{\"^.*《(.-)》\":\"%1\"}]}]";
    public static final String DEFAULT_USER_AGENT = "mpv_danmaku/1.0";
    private static final long MIN_AUTO_LOAD_DELAY_MS = 0L;
    private static final long MAX_AUTO_LOAD_DELAY_MS = 10000L;
    private static final long MIN_MERGE_TOLERANCE_MS = -1L;
    private static final long MAX_MERGE_TOLERANCE_MS = 5000L;
    private static final int MIN_SMART_COLOR_PERCENT = 0;
    private static final int MAX_SMART_COLOR_PERCENT = 100;

    public static boolean isLoad() {
        return Prefers.getBoolean("danmaku_load");
    }

    public static void putLoad(boolean danmakuLoad) {
        Prefers.put("danmaku_load", danmakuLoad);
        if (danmakuLoad) putShow(true);
    }

    public static boolean isAuto() {
        return Prefers.getBoolean("danmaku_auto");
    }

    public static void putAuto(boolean auto) {
        Prefers.put("danmaku_auto", auto);
    }

    public static boolean isSpiderFirst() {
        return Prefers.getBoolean("danmaku_spider_first");
    }

    public static void putSpiderFirst(boolean spiderFirst) {
        Prefers.put("danmaku_spider_first", spiderFirst);
    }

    public static String getApiUrl() {
        return Prefers.getString("danmaku_api_url", "");
    }

    public static void putApiUrl(String url) {
        Prefers.put("danmaku_api_url", url);
    }

    public static boolean isShow() {
        return Prefers.getBoolean("danmaku_show", true);
    }

    public static void putShow(boolean danmakuShow) {
        Prefers.put("danmaku_show", danmakuShow);
    }

    /** 默认关闭：默认走标准弹幕（piliplus 风格），需要特效时由用户手动打开。 */
    public static boolean isAdvancedEffectsEnabled() { return Prefers.getBoolean("danmaku_advanced_effects", false); }
    public static void putAdvancedEffectsEnabled(boolean value) { Prefers.put("danmaku_advanced_effects", value); }
    public static boolean isAutoEffectsEnabled() { return Prefers.getBoolean("danmaku_auto_effects", true); }
    public static void putAutoEffectsEnabled(boolean value) { Prefers.put("danmaku_auto_effects", value); }
    public static boolean isRandomColorEnabled() { return Prefers.getBoolean("danmaku_random_color", true); }
    public static void putRandomColorEnabled(boolean value) { Prefers.put("danmaku_random_color", value); }
    public static boolean isGradientEnabled() { return Prefers.getBoolean("danmaku_gradient", true); }
    public static void putGradientEnabled(boolean value) { Prefers.put("danmaku_gradient", value); }
    public static boolean isTrailEnabled() { return Prefers.getBoolean("danmaku_trail", true); }
    public static void putTrailEnabled(boolean value) { Prefers.put("danmaku_trail", value); }
    public static boolean isBadgeEnabled() { return Prefers.getBoolean("danmaku_badge", true); }
    public static void putBadgeEnabled(boolean value) { Prefers.put("danmaku_badge", value); }
    public static boolean isBubbleEnabled() { return Prefers.getBoolean("danmaku_bubble", true); }
    public static void putBubbleEnabled(boolean value) { Prefers.put("danmaku_bubble", value); }
    public static boolean isFloatingHeartEnabled() { return Prefers.getBoolean("danmaku_floating_heart", true); }
    public static void putFloatingHeartEnabled(boolean value) { Prefers.put("danmaku_floating_heart", value); }
    /**
     * 海量弹幕模式：轨道排不下时允许弹幕重叠继续显示，而不是直接丢弃。
     * 对齐 piliplus 的 massiveMode（canvas_danmaku），关闭时保持原有「排不下就丢」的行为。
     */
    public static boolean isMassiveMode() { return Prefers.getBoolean("danmaku_massive_mode", false); }
    public static void putMassiveMode(boolean value) { Prefers.put("danmaku_massive_mode", value); }

    public static float getTextScale() {
        return Math.clamp(Prefers.getFloat("danmaku_text_scale", DEFAULT_TEXT_SCALE), MIN_TEXT_SCALE, MAX_TEXT_SCALE);
    }

    public static void putTextScale(float value) {
        Prefers.put("danmaku_text_scale", Math.clamp(value, MIN_TEXT_SCALE, MAX_TEXT_SCALE));
    }

    public static float getTransparency() {
        return Math.clamp(Prefers.getFloat("danmaku_transparency", 0f), MIN_TRANSPARENCY, MAX_TRANSPARENCY);
    }

    public static void putTransparency(float value) {
        Prefers.put("danmaku_transparency", Math.clamp(value, MIN_TRANSPARENCY, MAX_TRANSPARENCY));
    }

    public static boolean isTextBold() {
        return Prefers.getBoolean("danmaku_text_bold");
    }

    public static void putTextBold(boolean value) {
        Prefers.put("danmaku_text_bold", value);
    }

    public static int getStyleMode() {
        return Prefers.getInt("danmaku_style_mode", DanmakuConfig.STYLE_STROKE);
    }

    public static void putStyleMode(int value) {
        Prefers.put("danmaku_style_mode", value);
    }

    public static int getColorMode() {
        return Prefers.getInt("danmaku_color_mode", DanmakuConfig.COLOR_MODE_DEFAULT);
    }

    public static void putColorMode(int value) {
        Prefers.put("danmaku_color_mode", value);
    }

    public static float getShadowTransparency() {
        return Math.clamp(Prefers.getFloat("danmaku_shadow_transparency", 0.1f), MIN_TRANSPARENCY, MAX_TRANSPARENCY);
    }

    public static void putShadowTransparency(float value) {
        Prefers.put("danmaku_shadow_transparency", Math.clamp(value, MIN_TRANSPARENCY, MAX_TRANSPARENCY));
    }

    public static float getStrokeWidthMultiplier() {
        return Math.clamp(Prefers.getFloat("danmaku_stroke_width_multiplier", 0.12f), MIN_STROKE_WIDTH_MULTIPLIER, MAX_STROKE_WIDTH_MULTIPLIER);
    }

    public static void putStrokeWidthMultiplier(float value) {
        Prefers.put("danmaku_stroke_width_multiplier", Math.clamp(value, MIN_STROKE_WIDTH_MULTIPLIER, MAX_STROKE_WIDTH_MULTIPLIER));
    }

    public static float getProjectionOffsetX() {
        return Math.clamp(Prefers.getFloat("danmaku_projection_offset_x", 0.08f), MIN_PROJECTION_OFFSET, MAX_PROJECTION_OFFSET);
    }

    public static void putProjectionOffsetX(float value) {
        Prefers.put("danmaku_projection_offset_x", Math.clamp(value, MIN_PROJECTION_OFFSET, MAX_PROJECTION_OFFSET));
    }

    public static float getProjectionOffsetY() {
        return Math.clamp(Prefers.getFloat("danmaku_projection_offset_y", 0.08f), MIN_PROJECTION_OFFSET, MAX_PROJECTION_OFFSET);
    }

    public static void putProjectionOffsetY(float value) {
        Prefers.put("danmaku_projection_offset_y", Math.clamp(value, MIN_PROJECTION_OFFSET, MAX_PROJECTION_OFFSET));
    }

    public static float getProjectionTransparency() {
        return Math.clamp(Prefers.getFloat("danmaku_projection_transparency", 0.2f), MIN_TRANSPARENCY, MAX_TRANSPARENCY);
    }

    public static void putProjectionTransparency(float value) {
        Prefers.put("danmaku_projection_transparency", Math.clamp(value, MIN_TRANSPARENCY, MAX_TRANSPARENCY));
    }

    public static long getDurationMs() {
        return Math.clamp(Prefers.getLong("danmaku_duration", 8000L), MIN_DURATION_MS, MAX_DURATION_MS);
    }

    public static void putDurationMs(long value) {
        Prefers.put("danmaku_duration", Math.clamp(value, MIN_DURATION_MS, MAX_DURATION_MS));
    }

    public static long getFixedDurationMs() {
        return Math.clamp(Prefers.getLong("danmaku_fixed_duration", 5000L), MIN_FIXED_DURATION_MS, MAX_FIXED_DURATION_MS);
    }

    public static void putFixedDurationMs(long value) {
        Prefers.put("danmaku_fixed_duration", Math.clamp(value, MIN_FIXED_DURATION_MS, MAX_FIXED_DURATION_MS));
    }

    /**
     * 滚动弹幕固定速度：所有滚动弹幕以相同速度横穿屏幕（长弹幕耗时更久），
     * 而不是引擎默认的「固定横穿时长、长弹幕更快」。语义对齐 piliplus/canvas_danmaku 的 scrollFixedVelocity。
     * APK 默认关闭。
     */
    public static boolean isScrollFixedVelocity() {
        return Prefers.getBoolean("danmaku_scroll_fixed_velocity", DEFAULT_SCROLL_FIXED_VELOCITY);
    }

    public static void putScrollFixedVelocity(boolean value) {
        Prefers.put("danmaku_scroll_fixed_velocity", value);
    }

    public static long getTimeOffsetMs() {
        return Math.clamp(Prefers.getLong("danmaku_time_offset", 0L), MIN_TIME_OFFSET_MS, MAX_TIME_OFFSET_MS);
    }

    public static void putTimeOffsetMs(long value) {
        Prefers.put("danmaku_time_offset", Math.clamp(value, MIN_TIME_OFFSET_MS, MAX_TIME_OFFSET_MS));
    }

    public static int getMaxOnScreen() {
        return Math.clamp(Prefers.getInt("danmaku_max_on_screen", 150), MIN_MAX_ON_SCREEN, MAX_MAX_ON_SCREEN);
    }

    public static void putMaxOnScreen(int value) {
        Prefers.put("danmaku_max_on_screen", Math.clamp(value, MIN_MAX_ON_SCREEN, MAX_MAX_ON_SCREEN));
    }

    public static float getScrollAreaRatio() {
        return Math.clamp(Prefers.getFloat("danmaku_scroll_area_ratio", 0.5f), MIN_SCROLL_AREA_RATIO, MAX_SCROLL_AREA_RATIO);
    }

    public static void putScrollAreaRatio(float value) {
        Prefers.put("danmaku_scroll_area_ratio", Math.clamp(value, MIN_SCROLL_AREA_RATIO, MAX_SCROLL_AREA_RATIO));
    }

    public static int getMaxScrollLines() {
        return Math.clamp(Prefers.getInt("danmaku_max_scroll_lines", 0), MIN_MAX_SCROLL_LINES, MAX_MAX_SCROLL_LINES);
    }

    public static void putMaxScrollLines(int value) {
        Prefers.put("danmaku_max_scroll_lines", Math.clamp(value, MIN_MAX_SCROLL_LINES, MAX_MAX_SCROLL_LINES));
    }

    public static int getMaxTopLines() {
        return Math.clamp(Prefers.getInt("danmaku_max_top_lines", 0), MIN_MAX_FIXED_LINES, MAX_MAX_FIXED_LINES);
    }

    public static void putMaxTopLines(int value) {
        Prefers.put("danmaku_max_top_lines", Math.clamp(value, MIN_MAX_FIXED_LINES, MAX_MAX_FIXED_LINES));
    }

    public static int getMaxBottomLines() {
        return Math.clamp(Prefers.getInt("danmaku_max_bottom_lines", 0), MIN_MAX_FIXED_LINES, MAX_MAX_FIXED_LINES);
    }

    public static void putMaxBottomLines(int value) {
        Prefers.put("danmaku_max_bottom_lines", Math.clamp(value, MIN_MAX_FIXED_LINES, MAX_MAX_FIXED_LINES));
    }

    public static float getLineSpacing() {
        return Math.clamp(Prefers.getFloat("danmaku_line_spacing", 1.4f), MIN_LINE_SPACING, MAX_LINE_SPACING);
    }

    public static void putLineSpacing(float value) {
        Prefers.put("danmaku_line_spacing", Math.clamp(value, MIN_LINE_SPACING, MAX_LINE_SPACING));
    }

    public static float getScrollGapRatio() {
        return Math.clamp(Prefers.getFloat("danmaku_scroll_gap_ratio", DEFAULT_SCROLL_GAP_RATIO), MIN_SCROLL_GAP_RATIO, MAX_SCROLL_GAP_RATIO);
    }

    public static void putScrollGapRatio(float value) {
        Prefers.put("danmaku_scroll_gap_ratio", Math.clamp(value, MIN_SCROLL_GAP_RATIO, MAX_SCROLL_GAP_RATIO));
    }

    public static boolean isShowScroll() {
        return Prefers.getBoolean("danmaku_show_scroll", true);
    }

    public static void putShowScroll(boolean value) {
        Prefers.put("danmaku_show_scroll", value);
    }

    public static boolean isShowTop() {
        return Prefers.getBoolean("danmaku_show_top", true);
    }

    public static void putShowTop(boolean value) {
        Prefers.put("danmaku_show_top", value);
    }

    public static boolean isShowBottom() {
        return Prefers.getBoolean("danmaku_show_bottom", true);
    }

    public static void putShowBottom(boolean value) {
        Prefers.put("danmaku_show_bottom", value);
    }

    public static boolean isShowReverse() {
        return Prefers.getBoolean("danmaku_show_reverse", true);
    }

    public static void putShowReverse(boolean value) {
        Prefers.put("danmaku_show_reverse", value);
    }

    public static boolean isShowPositioned() {
        return Prefers.getBoolean("danmaku_show_positioned", true);
    }

    public static void putShowPositioned(boolean value) {
        Prefers.put("danmaku_show_positioned", value);
    }

    public static boolean isShowSubtitle() {
        return Prefers.getBoolean("danmaku_show_subtitle", true);
    }

    public static void putShowSubtitle(boolean value) {
        Prefers.put("danmaku_show_subtitle", value);
    }

    public static boolean isShowSpecial() {
        return Prefers.getBoolean("danmaku_show_special", true);
    }

    public static void putShowSpecial(boolean value) {
        Prefers.put("danmaku_show_special", value);
    }

    /**
     * Ordered api_server list. The user override wins over the source-provided
     * endpoint; either may hold several comma (or newline) separated servers so a
     * failing source can fall back to the next one, like yaozhi-mpv.
     */
    public static List<String> getEffectiveApiUrls() {
        List<String> urls = new ArrayList<>(parseApiUrls(getApiUrl()));
        if (urls.isEmpty()) urls.addAll(parseApiUrls(VodConfig.get().getConfig().getDanmaku()));
        // The built-in yaozhi-mpv community servers stay last so a configured node that is down (the
        // bundled local Node proxy while it boots, for example) never leaves the search with nothing.
        for (String server : parseApiUrls(DEFAULT_API_SERVERS)) if (!urls.contains(server)) urls.add(server);
        return urls;
    }

    public static String getEffectiveApiUrl() {
        List<String> urls = getEffectiveApiUrls();
        return urls.isEmpty() ? "" : urls.get(0);
    }

    /**
     * 供「搜索接口」编辑框预填：优先回显用户自己覆写的原始串（可能是多行/逗号分隔的多个接口），
     * 没有覆写时再回显配置源里的多源列表。这样编辑不会把其余接口丢掉。
     */
    public static String getApiUrlsForEdit() {
        String raw = getApiUrl();
        if (raw != null && !raw.trim().isEmpty()) return raw;
        List<String> urls = getEffectiveApiUrls();
        return urls.isEmpty() ? "" : android.text.TextUtils.join("\n", urls);
    }

    /** 当前生效的接口数量（用于设置页展示“有 (N)”）。 */
    public static int getEffectiveApiUrlCount() {
        return getEffectiveApiUrls().size();
    }

    /**
     * Splits a comma (or newline) separated api_server list, dropping blanks and duplicates.
     * Entries may carry a {@code |} or {@code #} remark ("https://a|备用A"), exactly like the
     * WinUI option file, so the remark is stripped here rather than reaching the HTTP layer.
     */
    public static List<String> parseApiUrls(String raw) {
        return DanmakuServerPolicy.parse(raw);
    }

    // ------------------------------------------------------------------
    // uosc_danmaku（WinUI 内置 yaozhi-mpv 弹幕源）移植：来源与管线配置
    // 键名沿用 danmaku_* 前缀；默认值与 WinUI 内置 script-opts 保持一致。
    // ------------------------------------------------------------------

    /** 兜底节点原始串（逗号/换行分隔，支持 '|' 或 '#' 备注）。 */
    public static String getFallbackServer() {
        return Prefers.getString("danmaku_fallback_server", "");
    }

    public static void putFallbackServer(String value) {
        Prefers.put("danmaku_fallback_server", value == null ? "" : value.trim());
    }

    /** 生效的兜底节点列表：用户覆写优先，否则回退到 WinUI 同款默认值。 */
    public static List<String> getEffectiveFallbackUrls() {
        List<String> urls = parseApiUrls(getFallbackServer());
        if (urls.isEmpty()) urls = parseApiUrls(DEFAULT_FALLBACK_SERVERS);
        return urls;
    }

    public static String getFallbackServerForEdit() {
        String raw = getFallbackServer();
        if (raw != null && !raw.trim().isEmpty()) return raw;
        List<String> urls = getEffectiveFallbackUrls();
        return urls.isEmpty() ? "" : android.text.TextUtils.join("\n", urls);
    }

    /** TMDB API Key，base64 编码存储（uosc_danmaku 同语义）。 */
    public static String getTmdbApiKey() {
        return Prefers.getString("danmaku_tmdb_api_key", "");
    }

    public static void putTmdbApiKey(String value) {
        Prefers.put("danmaku_tmdb_api_key", value == null ? "" : value.trim());
    }

    /** 生效的 TMDB Key：用户覆写优先，否则用内置默认值。 */
    public static String getEffectiveTmdbApiKey() {
        String value = getTmdbApiKey();
        return value == null || value.trim().isEmpty() ? DEFAULT_TMDB_API_KEY : value.trim();
    }

    public static String getProxy() {
        return Prefers.getString("danmaku_proxy", "");
    }

    public static void putProxy(String value) {
        Prefers.put("danmaku_proxy", value == null ? "" : value.trim());
    }

    public static String getUserAgent() {
        return Prefers.getString("danmaku_user_agent", DEFAULT_USER_AGENT);
    }

    public static void putUserAgent(String value) {
        Prefers.put("danmaku_user_agent", value == null || value.trim().isEmpty() ? DEFAULT_USER_AGENT : value.trim());
    }

    public static String getCookieFile() {
        return Prefers.getString("danmaku_cookie_file", "");
    }

    public static void putCookieFile(String value) {
        Prefers.put("danmaku_cookie_file", value == null ? "" : value.trim());
    }

    /** 自动加载延迟（毫秒），对应 uosc_danmaku 的 auto_load_delay（秒，默认 1.0）。 */
    public static long getAutoLoadDelayMs() {
        return Math.clamp(Prefers.getLong("danmaku_auto_load_delay", 1000L), MIN_AUTO_LOAD_DELAY_MS, MAX_AUTO_LOAD_DELAY_MS);
    }

    public static void putAutoLoadDelayMs(long value) {
        Prefers.put("danmaku_auto_load_delay", Math.clamp(value, MIN_AUTO_LOAD_DELAY_MS, MAX_AUTO_LOAD_DELAY_MS));
    }

    /** 自动加载失败后，严格按片名与集数搜索影视库并自动关联（auto_search_associate）。 */
    public static boolean isAutoSearchAssociate() {
        return Prefers.getBoolean("danmaku_auto_search_associate", true);
    }

    public static void putAutoSearchAssociate(boolean value) {
        Prefers.put("danmaku_auto_search_associate", value);
    }

    /** 自动关联严格模式：要求精确片名、唯一作品、明确集数（auto_search_strict）。 */
    public static boolean isAutoSearchStrict() {
        return Prefers.getBoolean("danmaku_auto_search_strict", true);
    }

    public static void putAutoSearchStrict(boolean value) {
        Prefers.put("danmaku_auto_search_strict", value);
    }

    /** 自动关联英文片名时是否尝试通过 TMDB 转换中文名（默认关闭，避免外网依赖）。 */
    public static boolean isAutoSearchTmdb() {
        return Prefers.getBoolean("danmaku_auto_search_tmdb", false);
    }

    public static void putAutoSearchTmdb(boolean value) {
        Prefers.put("danmaku_auto_search_tmdb", value);
    }

    /** 中文简繁转换：0 不转换、1 转简体、2 转繁体（chConvert）。 */
    public static int getChConvert() {
        return Math.clamp(Prefers.getInt("danmaku_ch_convert", 0), 0, 2);
    }

    public static void putChConvert(int value) {
        Prefers.put("danmaku_ch_convert", Math.clamp(value, 0, 2));
    }

    public static String getTitleReplace() {
        return Prefers.getString("danmaku_title_replace", DEFAULT_TITLE_REPLACE);
    }

    public static void putTitleReplace(String value) {
        Prefers.put("danmaku_title_replace", value == null || value.trim().isEmpty() ? DEFAULT_TITLE_REPLACE : value.trim());
    }

    /** 哈希匹配时忽略的共享盘/目录（excluded_path），逗号或换行分隔。 */
    public static List<String> getExcludedPaths() {
        return parseApiUrls(Prefers.getString("danmaku_excluded_path", ""));
    }

    public static void putExcludedPaths(String value) {
        Prefers.put("danmaku_excluded_path", value == null ? "" : value.trim());
    }

    /** 合并重复弹幕的时间间隔容差（毫秒）；-1 表示禁用（merge_tolerance）。 */
    public static long getMergeToleranceMs() {
        return Math.clamp(Prefers.getLong("danmaku_merge_tolerance", 0L), MIN_MERGE_TOLERANCE_MS, MAX_MERGE_TOLERANCE_MS);
    }

    public static void putMergeToleranceMs(long value) {
        Prefers.put("danmaku_merge_tolerance", Math.clamp(value, MIN_MERGE_TOLERANCE_MS, MAX_MERGE_TOLERANCE_MS));
    }

    /** 合并重复弹幕时是否忽略类型与颜色差异（merge_without_style）。 */
    public static boolean isMergeWithoutStyle() {
        return Prefers.getBoolean("danmaku_merge_without_style", false);
    }

    public static void putMergeWithoutStyle(boolean value) {
        Prefers.put("danmaku_merge_without_style", value);
    }

    /** 为普通白色/缺色弹幕补色，保留非白色原色（smart_color）。 */
    public static boolean isSmartColor() {
        return Prefers.getBoolean("danmaku_smart_color", true);
    }

    public static void putSmartColor(boolean value) {
        Prefers.put("danmaku_smart_color", value);
    }

    /** smart_color 补色比例（百分比，0-100）。 */
    public static int getSmartColorPercent() {
        return Math.clamp(Prefers.getInt("danmaku_smart_color_percent", 25), MIN_SMART_COLOR_PERCENT, MAX_SMART_COLOR_PERCENT);
    }

    public static void putSmartColorPercent(int value) {
        Prefers.put("danmaku_smart_color_percent", Math.clamp(value, MIN_SMART_COLOR_PERCENT, MAX_SMART_COLOR_PERCENT));
    }

    /** 弹幕屏蔽词文件路径（blacklist_path），文件内容以换行分隔，支持正则。 */
    public static String getBlacklistPath() {
        return Prefers.getString("danmaku_blacklist_path", "");
    }

    public static void putBlacklistPath(String value) {
        Prefers.put("danmaku_blacklist_path", value == null ? "" : value.trim());
    }

    /** 自动保存网络弹幕到视频同目录同名 xml（save_danmaku）。 */
    public static boolean isSaveDanmaku() {
        return Prefers.getBoolean("danmaku_save_local", false);
    }

    public static void putSaveDanmaku(boolean value) {
        Prefers.put("danmaku_save_local", value);
    }

    /** 自动加载本地同名弹幕文件（autoload_local_danmaku）。 */
    public static boolean isAutoLoadLocal() {
        return Prefers.getBoolean("danmaku_autoload_local", false);
    }

    public static void putAutoLoadLocal(boolean value) {
        Prefers.put("danmaku_autoload_local", value);
    }

    /** 为 URL 串流播放场景自动加载弹幕（autoload_for_url）。 */
    public static boolean isAutoLoadForUrl() {
        return Prefers.getBoolean("danmaku_autoload_for_url", true);
    }

    public static void putAutoLoadForUrl(boolean value) {
        Prefers.put("danmaku_autoload_for_url", value);
    }

    public static void resetAppearance() {
        DanmakuConfig config = DanmakuConfig.DEFAULT;
        putTextScale(DEFAULT_TEXT_SCALE);
        putTransparency(config.transparency);
        putTextBold(config.textBold);
        putStyleMode(config.styleMode);
        putShadowTransparency(config.shadowTransparency);
        putStrokeWidthMultiplier(config.strokeWidthMultiplier);
        putProjectionOffsetX(config.projectionOffsetXMultiplier);
        putProjectionOffsetY(config.projectionOffsetYMultiplier);
        putProjectionTransparency(config.projectionTransparency);
        putColorMode(config.colorMode);
        putAdvancedEffectsEnabled(false);
        putAutoEffectsEnabled(true);
        putRandomColorEnabled(true);
        putGradientEnabled(true);
        putTrailEnabled(true);
        putBadgeEnabled(true);
        putBubbleEnabled(true);
        putFloatingHeartEnabled(true);
    }

    public static void resetTiming() {
        DanmakuConfig config = DanmakuConfig.DEFAULT;
        putDurationMs(config.durationMs);
        putFixedDurationMs(config.fixedDurationMs);
        putTimeOffsetMs(config.timeOffsetMs);
        putScrollFixedVelocity(DEFAULT_SCROLL_FIXED_VELOCITY);
    }

    public static void resetDensity() {
        DanmakuConfig config = DanmakuConfig.DEFAULT;
        putMaxOnScreen(config.maxOnScreen);
        putScrollAreaRatio(config.scrollAreaRatio);
        putScrollGapRatio(config.scrollGapRatio);
        putLineSpacing(config.lineSpacing);
        putMaxScrollLines(config.maxScrollLines);
        putMaxTopLines(config.maxTopLines);
        putMaxBottomLines(config.maxBottomLines);
        putMassiveMode(false);
    }

    public static void resetDisplay() {
        DanmakuConfig config = DanmakuConfig.DEFAULT;
        putShowScroll(config.showScroll);
        putShowTop(config.showTop);
        putShowBottom(config.showBottom);
        putShowReverse(config.showReverse);
        putShowPositioned(config.showPositioned);
        putShowSubtitle(config.showSubtitle);
        putShowSpecial(config.showSpecial);
    }

    public static DanmakuConfig getConfig() {
        return new DanmakuConfig.Builder()
                .setTextScale(getTextScale())
                .setTransparency(getTransparency())
                .setTextBold(isTextBold())
                .setStyleMode(getStyleMode())
                .setShadowTransparency(getShadowTransparency())
                .setStrokeWidthMultiplier(getStrokeWidthMultiplier())
                .setProjectionOffsetXMultiplier(getProjectionOffsetX())
                .setProjectionOffsetYMultiplier(getProjectionOffsetY())
                .setProjectionTransparency(getProjectionTransparency())
                .setColorMode(getColorMode())
                .setDurationMs(getDurationMs())
                .setFixedDurationMs(getFixedDurationMs())
                .setScrollFixedVelocity(isScrollFixedVelocity())
                .setTimeOffsetMs(getTimeOffsetMs())
                .setMaxOnScreen(getMaxOnScreen())
                .setScrollAreaRatio(getScrollAreaRatio())
                .setScrollGapRatio(getScrollGapRatio())
                .setLineSpacing(getLineSpacing())
                .setMaxScrollLines(getMaxScrollLines())
                .setMaxTopLines(getMaxTopLines())
                .setMaxBottomLines(getMaxBottomLines())
                .setAllowOverlapping(isMassiveMode())
                .setShowScroll(isShowScroll())
                .setShowTop(isShowTop())
                .setShowBottom(isShowBottom())
                .setShowReverse(isShowReverse())
                .setShowPositioned(isShowPositioned())
                .setShowSubtitle(isShowSubtitle())
                .setShowSpecial(isShowSpecial())
                .build();
    }
}

package com.fongmi.android.tv.api.danmaku;

import com.github.catvod.utils.Trans;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Pure-Java port of the text pipeline in {@code uosc_danmaku/modules/parse.lua}:
 * {@code ch_convert}, {@code is_blacklisted}, {@code merge_duplicate_danmaku},
 * {@code limit_danmaku} and {@code Color.recolor} (smart_color).
 *
 * <p>The script runs these steps while converting the source list into render events; Android has
 * no second conversion stage, so the same steps run once between "source produced comments" and
 * "XML written for the renderer". Order matches the script: convert → filter → merge → limit →
 * recolor.
 *
 * <p>Blacklist rules are compiled as Java regular expressions. The WinUI option file exposes Lua
 * patterns; plain keywords behave identically, and more complex Lua patterns must be written in
 * Java syntax (documented in the settings UI).
 */
public final class DanmakuPostProcessor {

    /** Everything the pipeline needs; filled from {@code DanmakuSetting} by the Android layer. */
    public static final class Options {
        public int chConvert = 0;
        public List<Pattern> blacklist = new ArrayList<>();
        public long mergeToleranceMs = -1L;
        public boolean mergeWithoutStyle = false;
        public int maxOnScreen = 0;
        public long scrollDurationMs = 8000L;
        public long fixedDurationMs = 5000L;
        public boolean smartColor = false;
        public int smartColorPercent = 25;
    }

    private DanmakuPostProcessor() {
    }

    public static List<Comment> process(List<Comment> comments, Options options) {
        if (comments == null || comments.isEmpty()) return new ArrayList<>();
        Options safe = options == null ? new Options() : options;
        List<Comment> result = convertText(comments, safe.chConvert);
        result = applyBlacklist(result, safe.blacklist);
        result = mergeDuplicates(result, safe.mergeToleranceMs, safe.mergeWithoutStyle);
        result = limitPerScreen(result, safe.maxOnScreen, safe.scrollDurationMs, safe.fixedDurationMs);
        return applySmartColor(result, safe.smartColor, safe.smartColorPercent);
    }

    /** {@code ch_convert}: 1 = traditional to simplified, 2 = simplified to traditional. */
    public static List<Comment> convertText(List<Comment> comments, int chConvert) {
        List<Comment> result = copies(comments);
        if (chConvert != 1 && chConvert != 2) return result;
        for (Comment comment : result) {
            if (comment.text == null || comment.text.isEmpty()) continue;
            // Trans.s2t/t2s are no-ops unless the device locale is TW; force the conversion.
            comment.text = chConvert == 1 ? Trans.t2s(false, comment.text) : Trans.s2t(false, comment.text);
        }
        return result;
    }

    /** {@code is_blacklisted}: drops every comment matching any compiled rule. */
    public static List<Comment> applyBlacklist(List<Comment> comments, List<Pattern> patterns) {
        List<Comment> result = new ArrayList<>();
        if (comments == null) return result;
        if (patterns == null || patterns.isEmpty()) {
            result.addAll(comments);
            return result;
        }
        for (Comment comment : comments) {
            if (!matches(comment.text, patterns)) result.add(comment);
        }
        return result;
    }

    /**
     * {@code merge_duplicate_danmaku}: groups by text, then type (unless
     * {@code mergeWithoutStyle}), then by near colours (distance &lt;= 15), and finally collapses
     * every run inside the tolerance window, appending {@code xN} when more than two copies
     * coincide or their timestamps differ.
     */
    public static List<Comment> mergeDuplicates(List<Comment> comments, long toleranceMs, boolean withoutStyle) {
        List<Comment> input = comments == null ? List.of() : comments;
        if (toleranceMs < 0) return copies(input);
        double threshold = toleranceMs / 1000.0;

        Map<String, Map<String, List<Comment>>> groups = new LinkedHashMap<>();
        for (Comment comment : input) {
            String text = comment.text == null ? "" : comment.text;
            String typeKey = withoutStyle ? "any" : String.valueOf(comment.mode);
            groups.computeIfAbsent(text, key -> new LinkedHashMap<>())
                    .computeIfAbsent(typeKey, key -> new ArrayList<>())
                    .add(comment);
        }

        List<List<Comment>> finalGroups = new ArrayList<>();
        for (Map<String, List<Comment>> typeGroups : groups.values()) {
            for (List<Comment> list : typeGroups.values()) {
                if (withoutStyle) {
                    finalGroups.add(list);
                    continue;
                }
                List<List<Comment>> colorGroups = new ArrayList<>();
                Map<Integer, Integer> exactCache = new HashMap<>();
                for (Comment comment : list) {
                    int color = comment.effectiveColor();
                    Integer cached = exactCache.get(color);
                    if (cached != null) {
                        colorGroups.get(cached).add(comment);
                        continue;
                    }
                    boolean found = false;
                    for (int i = 0; i < colorGroups.size(); i++) {
                        int reference = colorGroups.get(i).get(0).effectiveColor();
                        if (DanmakuColor.distance(reference, color) <= 15) {
                            colorGroups.get(i).add(comment);
                            exactCache.put(color, i);
                            found = true;
                            break;
                        }
                    }
                    if (!found) {
                        List<Comment> group = new ArrayList<>();
                        group.add(comment);
                        colorGroups.add(group);
                        exactCache.put(color, colorGroups.size() - 1);
                    }
                }
                finalGroups.addAll(colorGroups);
            }
        }

        List<Comment> merged = new ArrayList<>();
        for (List<Comment> group : finalGroups) {
            group.sort(Comparator.comparingDouble((Comment item) -> item.time));
            int index = 0;
            while (index < group.size()) {
                Comment base = group.get(index);
                String colorSource = base.colorSource;
                double firstTime = base.time;
                int count = 1;
                boolean sameTime = true;
                int next = index + 1;
                while (next < group.size() && Math.abs(group.get(next).time - base.time) <= threshold) {
                    Comment candidate = group.get(next);
                    // A merged uncoloured copy must not stop an authored colour from being kept.
                    if (isEmpty(colorSource) && !isEmpty(candidate.colorSource)) colorSource = candidate.colorSource;
                    if (candidate.time != firstTime) sameTime = false;
                    count++;
                    next++;
                }
                Comment copy = base.copy();
                copy.colorSource = colorSource;
                if (count > 2 || !sameTime) copy.text = copy.text + "x" + count;
                merged.add(copy);
                index = next;
            }
        }
        merged.sort(Comparator.comparingDouble((Comment item) -> item.time));
        return merged;
    }

    /**
     * {@code limit_danmaku}: keeps at most {@code limit} comments alive at the same instant,
     * using the same sliding window and first-in-first-out drop rule as the script.
     */
    public static List<Comment> limitPerScreen(List<Comment> comments, int limit, long scrollMs, long fixedMs) {
        List<Comment> input = comments == null ? List.of() : comments;
        for (Comment comment : input) comment.dropped = false;
        if (limit <= 0) return copies(input);
        List<Comment> window = new ArrayList<>();
        for (Comment comment : input) {
            for (int i = window.size() - 1; i >= 0; i--) {
                if (endTime(window.get(i), scrollMs, fixedMs) <= comment.time) window.remove(i);
            }
            if (window.size() < limit) window.add(comment);
            else comment.dropped = true;
        }
        List<Comment> result = new ArrayList<>();
        for (Comment comment : input) if (!comment.dropped) result.add(comment);
        return result;
    }

    /** {@code Color.recolor}: turns white/missing colours into the deterministic accent. */
    public static List<Comment> applySmartColor(List<Comment> comments, boolean enabled, int percent) {
        List<Comment> result = new ArrayList<>();
        if (comments == null) return result;
        for (Comment comment : comments) {
            Comment copy = comment.copy();
            String key = !isEmpty(comment.text) ? comment.text : comment.colorSource;
            copy.color = DanmakuColor.resolve(comment.color, enabled, percent, key);
            result.add(copy);
        }
        return result;
    }

    /** Compiles blacklist rules, skipping blanks, {@code #} comments and invalid patterns. */
    public static List<Pattern> compileBlacklist(List<String> patterns) {
        List<Pattern> compiled = new ArrayList<>();
        if (patterns == null) return compiled;
        for (String pattern : patterns) {
            if (pattern == null) continue;
            String value = pattern.trim();
            if (value.isEmpty() || value.startsWith("#")) continue;
            try {
                compiled.add(Pattern.compile(value));
            } catch (Exception ignored) {
                // 与脚本一致：单条规则写错不应影响其余规则。
            }
        }
        return compiled;
    }

    /** Reads a blacklist file (one rule per line), tolerating a missing or unreadable file. */
    public static List<String> readBlacklist(File file) {
        List<String> lines = new ArrayList<>();
        if (file == null || !file.isFile()) return lines;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String value = line.trim();
                if (!value.isEmpty()) lines.add(value);
            }
        } catch (Exception ignored) {
            // 屏蔽词文件缺失/不可读时按「无规则」处理。
        }
        return lines;
    }

    private static boolean matches(String text, List<Pattern> patterns) {
        if (text == null || text.isEmpty()) return false;
        for (Pattern pattern : patterns) {
            try {
                if (pattern.matcher(text).find()) return true;
            } catch (Exception ignored) {
                // 单条规则异常不应中断过滤。
            }
        }
        return false;
    }

    private static double endTime(Comment comment, long scrollMs, long fixedMs) {
        boolean fixed = comment.mode == Comment.MODE_TOP || comment.mode == Comment.MODE_BOTTOM;
        return comment.time + (fixed ? fixedMs : scrollMs) / 1000.0;
    }

    private static List<Comment> copies(List<Comment> comments) {
        List<Comment> result = new ArrayList<>();
        if (comments == null) return result;
        for (Comment comment : comments) if (comment != null) result.add(comment.copy());
        return result;
    }

    private static boolean isEmpty(String value) {
        return value == null || value.isEmpty();
    }
}

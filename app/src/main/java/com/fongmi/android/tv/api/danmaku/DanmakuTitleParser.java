package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java port of {@code uosc_danmaku/modules/guess.lua} plus the filename helpers in
 * {@code modules/utils.lua} ({@code format_filename}, {@code get_episode_number},
 * {@code get_series_episodes}, {@code parse_title}, {@code title_replace},
 * {@code chinese_to_number}, {@code number_to_chinese}).
 *
 * <p>Android has no mpv {@code filename/no-ext} / {@code media-title} properties, so the same
 * logic runs on the two inputs it does have: the local file name and the spider supplied title.
 * Keeping it free of Android APIs lets the association rules be unit tested.
 *
 * <p>Pattern dialect: the WinUI script stores Lua patterns in {@code title_replace}. The default
 * rules and the 21 file-name formatters are expressed here as Java regular expressions, and
 * {@link #toJavaRegex} best-effort converts the handful of Lua tokens users are likely to paste
 * ({@code .-}, {@code %d}, {@code %s}, {@code %w}, {@code %a}, escaped punctuation).
 */
public final class DanmakuTitleParser {

    /** A parsed media name: cleaned base title plus explicit season/episode (0 = unknown). */
    public static final class Title {
        public final String name;
        public final int season;
        public final int episode;

        Title(String name, int season, int episode) {
            this.name = name == null ? "" : name;
            this.season = season;
            this.episode = episode;
        }

        public boolean hasEpisode() {
            return episode > 0;
        }

        public String full() {
            return season > 1 ? name + " 第" + numberToChinese(season) + "季" : name;
        }

        @Override
        public String toString() {
            return name + " S" + season + "E" + episode;
        }
    }

    private static final Pattern FORMAT_SXXE = Pattern.compile("^(.*?)\\s*[sS](\\d+)[eE](\\d+)");
    private static final Pattern FORMAT_E = Pattern.compile("^(.*?)\\s*[eE](\\d+)");
    private static final Pattern SPLIT_NUMBERS = Pattern.compile("([^\\d]*)(\\d+)([^\\d]*)");
    private static final String THIN_SPACE = "\u2009";

    private DanmakuTitleParser() {
    }

    private interface Handler {
        String format(Matcher matcher);
    }

    private static final class Rule {
        final Pattern pattern;
        final Handler handler;

        Rule(String regex, Handler handler) {
            this.pattern = Pattern.compile(regex);
            this.handler = handler;
        }
    }

    /** The 21 formatters of guess.lua, in the same order (first match wins). */
    private static final List<Rule> RULES = List.of(
            new Rule("^(.*?)\\s*[_\\-.\\s]\\s*第\\s*(\\d+)\\s*[季部]+\\s*[_\\-.\\s]\\s*第\\s*(\\d+[.v]?\\d*)\\s*[话集回]",
                    m -> cleanName(m.group(1)) + " S" + m.group(2) + "E" + stripVariant(m.group(3))),
            new Rule("^(.*?)\\s*[_\\-.\\s]\\s*第([一二三四五六七八九十]+)[季部]+\\s*[_\\-.\\s]\\s*第\\s*(\\d+[.v]?\\d*)\\s*[话集回]",
                    m -> cleanName(m.group(1)) + " S" + chineseToNumber(m.group(2)) + "E" + stripVariant(m.group(3))),
            new Rule("^(.*?)\\s*[_\\-.\\s]\\s*第\\s*(\\d+)\\s*[季部]+\\s*[_\\-.\\s]\\s*[^\\ddD][eEpP]+(\\d+[.v]?\\d*)",
                    m -> cleanName(m.group(1)) + " S" + m.group(2) + "E" + stripVariant(m.group(3))),
            new Rule("^(.*?)\\s*[_\\-.\\s]\\s*第([一二三四五六七八九十]+)[季部]+\\s*[_\\-.\\s]\\s*[^\\ddD][eEpP]+(\\d+[.v]?\\d*)",
                    m -> cleanName(m.group(1)) + " S" + chineseToNumber(m.group(2)) + "E" + stripVariant(m.group(3))),
            new Rule("^(.*?)\\s*[_.\\s]\\s*(\\d{4})[_.\\s]\\d\\d[_.\\s]\\d\\d\\s*[_.\\s]?(.*?)\\s*[_.\\s]\\d+[pPkKxXbBfF]",
                    DanmakuTitleParser::formatDated),
            new Rule("^(.*?)\\s*[_.\\s]\\s*(\\d{4})\\s*[_.\\s]\\s*[sS](\\d+)[.\\-\\s:]?[eE](\\d+\\.?\\d*)",
                    m -> cleanName(m.group(1)) + " (" + m.group(2) + ") S" + m.group(3) + "E" + m.group(4)),
            new Rule("^(.*?)\\s*[_.\\s]\\s*(\\d{4})\\s*[_.\\s]\\s*[^\\ddD][eEpP]+(\\d+\\.?\\d*)",
                    m -> cleanName(m.group(1)) + " (" + m.group(2) + ") E" + m.group(3)),
            new Rule("^(.*?)\\s*[_\\-.\\s]\\s*[sS](\\d+)[.\\-\\s:]?[eE](\\d+[.v]?\\d*)\\s*[_.\\s]\\s*(\\d{4})[^\\dhHxXvVpPkKbBfF]",
                    m -> cleanName(m.group(1)) + " (" + m.group(4) + ") S" + m.group(2) + "E" + stripVariant(m.group(3))),
            new Rule("^(.*?)\\s*[_\\-.\\s]\\s*[sS](\\d+)[.\\-\\s:]?[eE](\\d+\\.?\\d*)",
                    m -> cleanName(m.group(1)) + " S" + m.group(2) + "E" + m.group(3)),
            new Rule("^(.*?)\\s*[_.\\s]\\s*(\\d+)[nrdsth]+[_.\\s]\\s*[sS]eason[_.\\s]\\s*\\[(\\d+[.v]?\\d*)\\]",
                    m -> cleanName(m.group(1)) + " S" + m.group(2) + "E" + stripVariant(m.group(3))),
            new Rule("^(.*?)\\s*[^\\ddD][eEpP]+(\\d+[.v]?\\d*)[_.\\s]\\s*(\\d{4})[^\\dhHxXvVpPkKbBfF]",
                    m -> cleanName(m.group(1)) + " (" + m.group(3) + ") E" + stripVariant(m.group(2))),
            new Rule("^(.*?)\\s*[^\\ddD][eEpP]+(\\d+\\.?\\d*)",
                    m -> cleanName(m.group(1)) + " E" + m.group(2)),
            new Rule("^(.*?)\\s*第\\s*(\\d+[.v]?\\d*)\\s*[话集回]",
                    m -> cleanName(m.group(1)) + " E" + stripVariant(m.group(2))),
            new Rule("^(.*?)\\s*\\[(\\d+[.v]?\\d*)\\]",
                    m -> cleanName(m.group(1)) + " E" + stripVariant(m.group(2))),
            new Rule("^(.*?)\\s*\\[(\\d+[.v]?\\d*)\\(\\w+\\)\\]",
                    m -> cleanName(m.group(1)) + " E" + stripVariant(m.group(2))),
            new Rule("^(.*?)\\s*[\\-#]\\s*(\\d+\\.?\\d*)\\s*",
                    m -> cleanName(m.group(1)) + " E" + m.group(2)),
            new Rule("^(.*?)\\s*[\\[(]([OVADSPs]+)[\\])]",
                    m -> cleanName(m.group(1)) + " [" + m.group(2) + "]"),
            new Rule("^(.*?)\\s*[_\\-.\\s]\\s*(\\d?\\d)x(\\d\\d?\\d?\\d?)[^\\dhHxXvVpPkKbBfF]",
                    m -> cleanName(m.group(1)) + " S" + m.group(2) + "E" + m.group(3)),
            new Rule("^\\((\\d{4})\\.?\\d?\\d?\\.?\\d?\\d?\\)\\s*(.*?)\\s*[\\[(]",
                    m -> cleanName(m.group(2)) + " (" + m.group(1) + ")"),
            new Rule("^(.*?)\\s*[_.\\s]\\s*(\\d{4})[^\\dhHxXvVpPkKbBfF]",
                    m -> cleanName(m.group(1)) + " (" + m.group(2) + ")"),
            new Rule("^\\[.*?\\]\\s*\\[?(.*?)\\]?\\s*[\\[(]",
                    m -> cleanName(m.group(1)))
    );

    private static String formatDated(Matcher matcher) {
        String title = cleanName(matcher.group(1));
        String subtitle = matcher.group(3) == null ? "" : matcher.group(3).replace(".", " ").trim();
        if (!subtitle.isEmpty()) title = title + ": " + subtitle;
        return title + " (" + matcher.group(2) + ")";
    }

    /** {@code guess.lua clean_name}. */
    public static String cleanName(String name) {
        if (name == null) return "";
        String value = name;
        value = value.replaceAll("^\\[.*?\\]", " ");
        value = value.replaceAll("^\\(.*?\\)", " ");
        value = value.replaceAll("[_\\.\\[\\]]", " ");
        value = value.replaceAll("第\\s*\\d+\\s*季", "");
        value = value.replaceAll("第\\s*\\d+\\s*部", "");
        value = value.replaceAll("第[一二三四五六七八九十]+季", "");
        value = value.replaceAll("第[一二三四五六七八九十]+部", "");
        value = value.trim();
        value = value.replaceAll("[!@#\\.\\?\\+\\-%&*_=,/~\\x60]+$", "");
        return value.trim();
    }

    /** {@code guess.lua format_filename}: the first matching formatter, or {@code null}. */
    public static String formatFileName(String fileName) {
        if (fileName == null) return null;
        for (Rule rule : RULES) {
            Matcher matcher = rule.pattern.matcher(fileName);
            if (matcher.find()) return rule.handler.format(matcher);
        }
        return null;
    }

    /** {@code utils.parse_title} on a file name without extension. */
    public static Title parseFileName(String fileNameNoExt) {
        if (fileNameNoExt == null || fileNameNoExt.isEmpty()) return null;
        String value = fileNameNoExt.replace(THIN_SPACE, " ");
        String formatted = formatFileName(value);
        if (formatted == null) return null;
        Matcher season = FORMAT_SXXE.matcher(formatted);
        if (season.find()) return new Title(season.group(1), intOf(season.group(2)), intOf(season.group(3)));
        Matcher episode = FORMAT_E.matcher(formatted);
        if (episode.find()) return new Title(episode.group(1), 0, intOf(episode.group(2)));
        return new Title(formatted, 0, 0);
    }

    /**
     * {@code utils.parse_title} on the spider supplied media title. The trailing
     * {@code | class} segment the online sources append is stripped first.
     */
    public static Title parseMediaTitle(String mediaTitle) {
        if (mediaTitle == null || mediaTitle.isEmpty()) return null;
        String value = mediaTitle.replace(THIN_SPACE, " ");
        int pipe = value.indexOf('|');
        if (pipe > 0) value = value.substring(0, pipe).trim();
        String formatted = formatFileName(value);
        if (formatted == null) return new Title(value, 0, 0);
        Matcher season = FORMAT_SXXE.matcher(formatted);
        if (season.find()) return new Title(season.group(1), intOf(season.group(2)), intOf(season.group(3)));
        Matcher episode = FORMAT_E.matcher(formatted);
        if (episode.find()) return new Title(episode.group(1), 0, intOf(episode.group(2)));
        return new Title(formatted, 0, 0);
    }

    /** {@code utils.get_episode_number}: episode number embedded in one file name. */
    public static Integer episodeNumber(String fileName) {
        if (fileName == null || fileName.isEmpty()) return null;
        String formatted = formatFileName(fileName.replace(THIN_SPACE, " "));
        if (formatted == null) return null;
        Matcher season = FORMAT_SXXE.matcher(formatted);
        if (season.find()) return intOf(season.group(3));
        Matcher episode = FORMAT_E.matcher(formatted);
        return episode.find() ? intOf(episode.group(2)) : null;
    }

    /**
     * {@code utils.get_series_episodes}: given a previously seen file name ({@code reference})
     * and the current one, returns {@code {referenceNumber, currentNumber}} for that changing
     * numeric segment, or {@code null} when the two names do not belong to the same series.
     */
    public static int[] getSeriesEpisodes(String reference, String current) {
        if (reference == null || current == null) return null;
        List<Segment> left = splitByNumbers(reference);
        List<Segment> right = splitByNumbers(current);
        String leftTitle = formatFileName(reference);
        String rightTitle = formatFileName(current);
        if (leftTitle != null && rightTitle != null) {
            Matcher leftMatch = FORMAT_SXXE.matcher(leftTitle);
            Matcher rightMatch = FORMAT_SXXE.matcher(rightTitle);
            if (leftMatch.find() && rightMatch.find() && !leftMatch.group(2).equals(rightMatch.group(2))) return null;
        }
        int min = Math.min(left.size(), right.size());
        for (int i = 0; i < min; i++) {
            Segment leftPart = left.get(i);
            Segment rightPart = right.get(i);
            if (!leftPart.pre.equals(rightPart.pre)) return null;
            if (leftPart.number != rightPart.number) return new int[]{leftPart.number, rightPart.number};
            if (!leftPart.post.equals(rightPart.post)) return null;
        }
        return null;
    }

    /** {@code utils.title_replace}: applies every {@code {"pattern": "replacement"}} rule in order. */
    public static String titleReplace(String title, String rulesJson) {
        if (title == null) return "";
        if (rulesJson == null || rulesJson.trim().isEmpty()) return title;
        JsonElement root;
        try {
            root = JsonParser.parseString(rulesJson);
        } catch (Exception e) {
            return title;
        }
        if (root == null || !root.isJsonArray()) return title;
        String result = title;
        for (JsonElement group : root.getAsJsonArray()) {
            if (!group.isJsonObject()) continue;
            JsonObject object = group.getAsJsonObject();
            JsonElement rules = object.get("rules");
            if (rules == null || !rules.isJsonArray()) continue;
            for (JsonElement entry : rules.getAsJsonArray()) {
                if (!entry.isJsonObject()) continue;
                for (Map.Entry<String, JsonElement> rule : entry.getAsJsonObject().entrySet()) {
                    result = replacePattern(result, toJavaRegex(rule.getKey()), rule.getValue().getAsString());
                    result = result.replaceAll("[_.]", " ").trim();
                    result = result.replaceAll("[@#\\.\\+\\-%&*_=,/~\\x60]+$", "");
                }
            }
        }
        return result;
    }

    /** Best-effort conversion of the Lua pattern tokens users paste from the WinUI option file. */
    public static String toJavaRegex(String pattern) {
        if (pattern == null) return null;
        String value = pattern.replace("%%", "\u0000");
        value = value.replace("%d", "\\d")
                .replace("%s", "\\s")
                .replace("%w", "\\w")
                .replace("%a", "[a-zA-Z]")
                .replace("%-", "-")
                .replace("%.", "\\.")
                .replace("%(", "\\(")
                .replace("%)", "\\)")
                .replace("%[", "\\[")
                .replace("%]", "\\]")
                .replace(".-", ".*?");
        return value.replace("\u0000", "%");
    }

    /** Applies {@code pattern} to {@code value}, resolving Lua style {@code %n} capture groups. */
    static String replacePattern(String value, String pattern, String replacement) {
        if (pattern == null || pattern.isEmpty()) return value;
        Matcher matcher;
        try {
            matcher = Pattern.compile(pattern).matcher(value);
        } catch (Exception e) {
            return value;
        }
        StringBuilder builder = new StringBuilder(value.length() + 16);
        int last = 0;
        boolean matched = false;
        while (matcher.find()) {
            matched = true;
            builder.append(value, last, matcher.start());
            builder.append(expand(replacement, matcher));
            last = matcher.end();
        }
        if (!matched) return value;
        builder.append(value, last, value.length());
        return builder.toString();
    }

    /**
     * Expands a replacement string, accepting both the Lua {@code %n} form the WinUI option file
     * uses and the {@code $n} form familiar to Java users. Groups are resolved manually so a
     * literal {@code $} or {@code \} in a user rule never has to be escaped.
     */
    private static String expand(String replacement, Matcher matcher) {
        if (replacement == null) return "";
        StringBuilder builder = new StringBuilder(replacement.length() + 16);
        for (int i = 0; i < replacement.length(); i++) {
            char c = replacement.charAt(i);
            if ((c == '%' || c == '$') && i + 1 < replacement.length() && Character.isDigit(replacement.charAt(i + 1))) {
                int group = replacement.charAt(i + 1) - '0';
                if (group >= 1 && group <= matcher.groupCount()) {
                    String captured = matcher.group(group);
                    builder.append(captured == null ? "" : captured);
                    i++;
                    continue;
                }
            }
            builder.append(c);
        }
        return builder.toString();
    }

    /** {@code utils.chinese_to_number}. */
    public static int chineseToNumber(String chinese) {
        if (chinese == null || chinese.isEmpty()) return 0;
        if (chinese.matches("\\d+")) return intOf(chinese);
        int total = 0;
        int number = 0;
        int unit = 1;
        boolean ten = false;
        for (int i = 0; i < chinese.length(); i++) {
            char c = chinese.charAt(i);
            if (c == '十') {
                number = number == 0 ? 1 : number;
                total += number * 10;
                number = 0;
                ten = true;
            } else if (c == '两') {
                number = 2;
            } else {
                int digit = "零一二三四五六七八九".indexOf(c);
                if (digit >= 0) number = digit;
            }
        }
        if (unit > 1) total += number * unit;
        if (number > 0 || (!ten && total == 0)) total += number;
        return total > 0 ? total : number;
    }

    /** {@code utils.number_to_chinese} (used to build "第X季" search titles). */
    public static String numberToChinese(int number) {
        if (number == 0) return "零";
        String digits = String.valueOf(number);
        String[] numerals = {"零", "一", "二", "三", "四", "五", "六", "七", "八", "九"};
        String[] units = {"", "十", "百", "千"};
        String[] bigUnits = {"", "万", "亿"};
        StringBuilder result = new StringBuilder();
        boolean pendingZero = false;
        int length = digits.length();
        for (int i = 0; i < length; i++) {
            int digit = digits.charAt(i) - '0';
            int position = length - i;
            int smallIndex = (position - 1) % 4 + 1;
            String smallUnit = units[smallIndex - 1];
            if (digit == 0) {
                pendingZero = true;
            } else {
                if (pendingZero) {
                    result.append("零");
                    pendingZero = false;
                }
                if (digit == 1 && smallIndex == 2 && i == 0) result.append(smallUnit);
                else result.append(numerals[digit]).append(smallUnit);
            }
            if (position % 4 == 1 && position > 1) {
                int bigIndex = (position - 1) / 4;
                if (bigIndex < bigUnits.length) result.append(bigUnits[bigIndex]);
            }
        }
        String value = result.toString().replaceAll("零+$", "");
        return value.isEmpty() ? "零" : value;
    }

    /** Strips the {@code v2} style variant suffix the script removes from episode captures. */
    public static String stripVariant(String episode) {
        return episode == null ? "" : episode.replaceAll("v\\d+$", "");
    }

    /** One {@code text / number / text} slice of a file name, used for series detection. */
    private static final class Segment {
        final String pre;
        final int number;
        final String post;

        Segment(String pre, int number, String post) {
            this.pre = pre == null ? "" : pre;
            this.number = number;
            this.post = post == null ? "" : post;
        }
    }

    private static List<Segment> splitByNumbers(String value) {
        List<Segment> parts = new ArrayList<>();
        Matcher matcher = SPLIT_NUMBERS.matcher(value);
        while (matcher.find()) {
            parts.add(new Segment(matcher.group(1), intOf(matcher.group(2)), matcher.group(3)));
        }
        return parts;
    }

    private static int intOf(String value) {
        try {
            return Integer.parseInt(value);
        } catch (Exception e) {
            return 0;
        }
    }
}

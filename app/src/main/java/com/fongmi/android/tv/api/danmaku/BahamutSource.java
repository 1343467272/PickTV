package com.fongmi.android.tv.api.danmaku;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java port of {@code uosc_danmaku/sites/bahamut.lua} (巴哈姆特动画疯).
 *
 * <p>The stream url carries {@code sn} between the second and third colon; the endpoint answers a
 * JSON array whose {@code time} is in tenths of a second and whose {@code position} is
 * {@code 0 = scroll, 1 = top, else bottom}.
 */
public final class BahamutSource implements DanmakuSource {

    public static final String ID = "bahamut";
    public static final String ENDPOINT = "https://ani.gamer.com.tw/ajax/danmuGet.php";
    static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
            + " (KHTML, like Gecko) Chrome/85.0.4183.83 Safari/537.36";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean accepts(String query) {
        return DanmakuRequests.matches(query, "bahamut.akamaized.net");
    }

    @Override
    public List<Comment> fetch(String query, DanmakuHttp http) throws Exception {
        String sn = resolveSn(DanmakuRequests.percentDecode(query));
        if (sn == null) return new ArrayList<>();
        DanmakuHttp.Call call = DanmakuHttp.Call
                .post(ENDPOINT, "application/x-www-form-urlencoded;charset=utf-8", "sn=" + sn)
                .header("Origin", "https://ani.gamer.com.tw")
                .header("Accept", "application/json")
                .header("Authority", "ani.gamer.com.tw")
                .header("User-Agent", USER_AGENT)
                .timeouts(4000, 12000);
        DanmakuHttp.Response response = http.execute(call);
        if (response == null || !response.isSuccessful()) return new ArrayList<>();
        return parse(response.text());
    }

    /** {@code resolve_bahamut_sn}: the substring between the second and third colon. */
    public static String resolveSn(String input) {
        if (input == null) return null;
        int start = -1;
        int end = -1;
        int count = 0;
        for (int i = 0; i < input.length(); i++) {
            if (input.charAt(i) != ':') continue;
            count++;
            if (count == 2) start = i;
            else if (count == 3) {
                end = i;
                break;
            }
        }
        if (start < 0 || end < 0 || end <= start) return null;
        return input.substring(start + 1, end);
    }

    /** {@code get_type_from_position}: 0 scroll, 1 bottom, everything else top. */
    public static int modeOf(int position) {
        if (position == 0) return Comment.MODE_SCROLL;
        if (position == 1) return Comment.MODE_BOTTOM;
        return Comment.MODE_TOP;
    }

    public static List<Comment> parse(String json) {
        List<Comment> comments = new ArrayList<>();
        JsonArray array = DanmakuJson.array(json);
        if (array == null) return comments;
        for (JsonElement element : array) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            double time = DanmakuJson.number(item, "time") / 10.0;
            int mode = modeOf((int) DanmakuJson.number(item, "position"));
            Integer color = DanmakuJson.color(item, "color", true);
            String text = DanmakuJson.string(item, "text");
            if (!text.isEmpty()) comments.add(Comment.of(time, mode, color, text));
        }
        comments.sort((left, right) -> Double.compare(left.time, right.time));
        return comments;
    }
}

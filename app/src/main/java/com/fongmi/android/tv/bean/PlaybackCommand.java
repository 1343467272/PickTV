package com.fongmi.android.tv.bean;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.github.catvod.utils.Prefers;
import com.google.gson.reflect.TypeToken;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 一条自定义播放指令（控制栏「指令」里保存的按钮）。
 *
 * <p>数据以 JSON 数组存进默认 SharedPreferences，字段与上游 FongMi/TV 的指令按钮保持一致，
 * 但不含 mpv 脚本相关字段（本工程只有 Exo 引擎）。
 */
public class PlaybackCommand {

    private static final String KEY = "playback_command";

    private String id;
    private String title;
    private String command;

    public PlaybackCommand() {
    }

    public PlaybackCommand(String title, String command) {
        this.id = UUID.randomUUID().toString();
        this.title = title;
        this.command = command;
    }

    public String getId() {
        return id;
    }

    public String getTitle() {
        return TextUtils.isEmpty(title) ? command : title;
    }

    public String getCommand() {
        return command == null ? "" : command;
    }

    public static List<PlaybackCommand> read() {
        String json = Prefers.getString(KEY);
        if (TextUtils.isEmpty(json)) return new ArrayList<>();
        try {
            List<PlaybackCommand> items = App.gson().fromJson(json, new TypeToken<List<PlaybackCommand>>() {
            }.getType());
            List<PlaybackCommand> result = new ArrayList<>();
            if (items == null) return result;
            for (PlaybackCommand item : items) if (item != null && !TextUtils.isEmpty(item.command)) result.add(item);
            return result;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public static void write(List<PlaybackCommand> items) {
        Prefers.put(KEY, App.gson().toJson(items == null ? Collections.emptyList() : items));
    }

    public static PlaybackCommand add(String title, String command) {
        PlaybackCommand item = new PlaybackCommand(title, command);
        List<PlaybackCommand> items = read();
        items.add(item);
        write(items);
        return item;
    }

    public static void update(String id, String title, String command) {
        List<PlaybackCommand> items = read();
        for (PlaybackCommand item : items) {
            if (!item.getId().equals(id)) continue;
            item.title = title;
            item.command = command;
            break;
        }
        write(items);
    }

    public static void delete(String id) {
        List<PlaybackCommand> items = read();
        items.removeIf(item -> item.getId().equals(id));
        write(items);
    }
}

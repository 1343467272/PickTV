package com.fongmi.android.tv.watchparty;

import java.util.List;
import java.util.Objects;

public final class WatchPartyMediaResolver {

    public enum Status {
        NO_TARGET,
        MEDIA_MISMATCH,
        LINE_MISSING,
        EPISODE_MISSING,
        MATCHED
    }

    public record LocalLine(String name, List<String> episodes) {
    }

    public record Match(Status status, WatchPartyModels.MediaDescriptor target, int lineIndex, int episodeIndex) {

        public boolean matched() {
            return status == Status.MATCHED;
        }
    }

    private WatchPartyModels.MediaDescriptor pending;

    public void update(WatchPartyModels.MediaDescriptor target) {
        if (target != null) pending = target;
    }

    public WatchPartyModels.MediaDescriptor pending() {
        return pending;
    }

    public boolean hasPending() {
        return pending != null;
    }

    public void consume(WatchPartyModels.MediaDescriptor target) {
        if (pending == target) pending = null;
    }

    public Match resolve(String siteKey, String vodId, List<LocalLine> lines) {
        WatchPartyModels.MediaDescriptor target = pending;
        if (target == null) return new Match(Status.NO_TARGET, null, -1, -1);
        if (!Objects.equals(value(siteKey), value(target.siteKey)) || !Objects.equals(value(vodId), value(target.vodId))) {
            return new Match(Status.MEDIA_MISMATCH, target, -1, -1);
        }

        int lineIndex = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (Objects.equals(value(lines.get(i).name()), value(target.flag))) {
                lineIndex = i;
                break;
            }
        }
        if (lineIndex < 0) return new Match(Status.LINE_MISSING, target, -1, -1);

        List<String> episodes = lines.get(lineIndex).episodes();
        if (episodes == null || episodes.isEmpty()) return new Match(Status.EPISODE_MISSING, target, lineIndex, -1);

        int episodeIndex = Math.max(0, Math.min(target.episodeIndex, episodes.size() - 1));
        if (!value(target.episodeName).isEmpty()) {
            for (int i = 0; i < episodes.size(); i++) {
                if (value(episodes.get(i)).equals(target.episodeName)) {
                    episodeIndex = i;
                    break;
                }
            }
        }
        return new Match(Status.MATCHED, target, lineIndex, episodeIndex);
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }
}

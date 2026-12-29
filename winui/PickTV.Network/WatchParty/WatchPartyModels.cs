using System;
using System.Collections.Generic;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace PickTV.Network.WatchParty;

/// <summary>一起看协议常量。</summary>
public static class WatchPartyProtocol
{
    public const string Topic = "picktv.watchparty.v1";
    public const string RoomCodeAlphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ0123456789";
    public const int RoomCodeLength = 6;

    public static string NormalizeRoomCode(string? value) => (value ?? string.Empty).Trim().ToUpperInvariant();

    public static bool IsValidRoomCode(string? value)
    {
        var normalized = NormalizeRoomCode(value);
        if (normalized.Length != RoomCodeLength)
        {
            return false;
        }

        foreach (var character in normalized)
        {
            if (RoomCodeAlphabet.IndexOf(character) < 0)
            {
                return false;
            }
        }

        return true;
    }
}

/// <summary>读取 JSON 的小工具（容错：缺失/类型不符时回退）。</summary>
internal static class JsonRead
{
    public static JsonElement Map(JsonElement parent, string name) =>
        parent.ValueKind == JsonValueKind.Object && parent.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Object
            ? value
            : default;

    public static string String(JsonElement parent, string name) =>
        parent.ValueKind == JsonValueKind.Object && parent.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String
            ? value.GetString() ?? string.Empty
            : string.Empty;

    public static int Int(JsonElement parent, string name, int fallback = 0)
    {
        if (parent.ValueKind != JsonValueKind.Object || !parent.TryGetProperty(name, out var value))
        {
            return fallback;
        }

        return value.ValueKind switch
        {
            JsonValueKind.Number => value.TryGetInt32(out var number) ? number : (int)value.GetDouble(),
            JsonValueKind.String => int.TryParse(value.GetString(), out var parsed) ? parsed : fallback,
            _ => fallback,
        };
    }

    /// <summary>
    /// 读取 64 位整数。positionMs / durationMs / updatedAt(Unix 毫秒) / sequence 等必须用这个，
    /// 用 Int 会溢出截断：updatedAt 截断后 elapsed 变成天文数字 → 纠偏 seek 到片尾 → 播放列表自动跳集。
    /// </summary>
    public static long Long(JsonElement parent, string name, long fallback = 0)
    {
        if (parent.ValueKind != JsonValueKind.Object || !parent.TryGetProperty(name, out var value))
        {
            return fallback;
        }

        return value.ValueKind switch
        {
            JsonValueKind.Number => value.TryGetInt64(out var number) ? number : (long)value.GetDouble(),
            JsonValueKind.String => long.TryParse(value.GetString(), out var parsed) ? parsed : fallback,
            _ => fallback,
        };
    }

    public static double Double(JsonElement parent, string name, double fallback = 0)
    {
        if (parent.ValueKind != JsonValueKind.Object || !parent.TryGetProperty(name, out var value))
        {
            return fallback;
        }

        return value.ValueKind switch
        {
            JsonValueKind.Number => value.GetDouble(),
            JsonValueKind.String => double.TryParse(value.GetString(), out var parsed) ? parsed : fallback,
            _ => fallback,
        };
    }

    public static bool Bool(JsonElement parent, string name, bool fallback = false)
    {
        if (parent.ValueKind != JsonValueKind.Object || !parent.TryGetProperty(name, out var value))
        {
            return fallback;
        }

        return value.ValueKind switch
        {
            JsonValueKind.True => true,
            JsonValueKind.False => false,
            _ => fallback,
        };
    }

    public static JsonElement Array(JsonElement parent, string name) =>
        parent.ValueKind == JsonValueKind.Object && parent.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Array
            ? value
            : default;
}

public sealed class MediaDescriptor
{
    public string SiteKey { get; set; } = string.Empty;
    public string VodId { get; set; } = string.Empty;
    public string VodName { get; set; } = string.Empty;
    public string VodPic { get; set; } = string.Empty;
    public string Flag { get; set; } = string.Empty;
    public string EpisodeName { get; set; } = string.Empty;
    public int EpisodeIndex { get; set; }

    public bool SameEpisode(MediaDescriptor other) =>
        SiteKey == other.SiteKey &&
        VodId == other.VodId &&
        Flag == other.Flag &&
        ((EpisodeName.Length > 0 && EpisodeName == other.EpisodeName) || EpisodeIndex == other.EpisodeIndex);

    /// <summary>
    /// 跨订阅源的「同一集」判定：片名与集名一致即视为在放同一内容（同内容不同源 / 本地文件常见）。
    /// 与 <see cref="SameEpisode"/> 不同，它不要求站点与影片 ID 一致；用于避免强行切换片源。
    /// </summary>
    public bool SameContent(MediaDescriptor other)
    {
        if (VodName.Length == 0 || other.VodName.Length == 0 || !string.Equals(VodName, other.VodName, StringComparison.Ordinal))
        {
            return false;
        }

        if (EpisodeName.Length > 0 && other.EpisodeName.Length > 0)
        {
            return string.Equals(EpisodeName, other.EpisodeName, StringComparison.Ordinal);
        }

        return true;
    }

    /// <summary>
    /// 房间片源是否就是「同一集」（跨端集名格式无关）：优先按集号数字比较。
    /// 用于「本机播放器自己顺着播放列表跳到了别的集」时把房主所在集抢回来。
    /// </summary>
    public bool SameEpisodeContent(MediaDescriptor other)
    {
        if (!string.Equals(VodId, other.VodId, StringComparison.OrdinalIgnoreCase))
        {
            return false;
        }

        var mine = ExtractEpisodeNumber(EpisodeName);
        var theirs = ExtractEpisodeNumber(other.EpisodeName);
        if (mine >= 0 && theirs >= 0)
        {
            return mine == theirs;
        }

        if (EpisodeName.Length > 0 && other.EpisodeName.Length > 0)
        {
            return string.Equals(EpisodeName, other.EpisodeName, StringComparison.Ordinal);
        }

        return EpisodeIndex == other.EpisodeIndex;
    }

    private static int ExtractEpisodeNumber(string value)
    {
        var current = -1;
        foreach (var ch in value)
        {
            if (char.IsDigit(ch))
            {
                current = (current < 0 ? 0 : current * 10) + (ch - '0');
            }
            else if (current >= 0)
            {
                break;
            }
        }

        return current;
    }

    public static MediaDescriptor FromJson(JsonElement e) => new()
    {
        SiteKey = JsonRead.String(e, "siteKey"),
        VodId = JsonRead.String(e, "vodId"),
        VodName = JsonRead.String(e, "vodName"),
        VodPic = JsonRead.String(e, "vodPic"),
        Flag = JsonRead.String(e, "flag"),
        EpisodeName = JsonRead.String(e, "episodeName"),
        EpisodeIndex = JsonRead.Int(e, "episodeIndex"),
    };
}

public sealed class PlaybackState
{
    public MediaDescriptor Media { get; set; } = new();
    public long PositionMs { get; set; }
    public long DurationMs { get; set; }
    public bool Playing { get; set; }
    public double Speed { get; set; } = 1;
    public long UpdatedAt { get; set; }

    public static PlaybackState FromJson(JsonElement e) => new()
    {
        Media = MediaDescriptor.FromJson(JsonRead.Map(e, "media")),
        PositionMs = JsonRead.Long(e, "positionMs"),
        DurationMs = JsonRead.Long(e, "durationMs"),
        Playing = JsonRead.Bool(e, "playing"),
        Speed = JsonRead.Double(e, "speed", 1),
        UpdatedAt = JsonRead.Long(e, "updatedAt"),
    };
}

public sealed class SourceBundle
{
    public int Version { get; set; } = 1;
    public string VodConfigUrl { get; set; } = string.Empty;
    public string LiveConfigUrl { get; set; } = string.Empty;

    [JsonIgnore]
    public bool IsEmpty => VodConfigUrl.Length == 0 && LiveConfigUrl.Length == 0;

    public static SourceBundle FromJson(JsonElement e) => new()
    {
        Version = JsonRead.Int(e, "version", 1),
        VodConfigUrl = JsonRead.String(e, "vodConfigUrl"),
        LiveConfigUrl = JsonRead.String(e, "liveConfigUrl"),
    };
}

public sealed class RoomState
{
    public string Code { get; set; } = string.Empty;
    public string HostId { get; set; } = string.Empty;
    public string ControllerId { get; set; } = string.Empty;
    public long Sequence { get; set; }
    public long MediaEpoch { get; set; }
    public PlaybackState Playback { get; set; } = new();
    public SourceBundle? SourceBundle { get; set; }
    public long CreatedAt { get; set; }
    public long ExpiresAt { get; set; }

    public static RoomState FromJson(JsonElement e)
    {
        var bundle = JsonRead.Map(e, "sourceBundle");
        return new RoomState
        {
            Code = JsonRead.String(e, "code"),
            HostId = JsonRead.String(e, "hostId"),
            ControllerId = JsonRead.String(e, "controllerId"),
            Sequence = JsonRead.Long(e, "sequence"),
            MediaEpoch = JsonRead.Long(e, "mediaEpoch"),
            Playback = PlaybackState.FromJson(JsonRead.Map(e, "playback")),
            SourceBundle = bundle.ValueKind == JsonValueKind.Object ? SourceBundle.FromJson(bundle) : null,
            CreatedAt = JsonRead.Long(e, "createdAt"),
            ExpiresAt = JsonRead.Long(e, "expiresAt"),
        };
    }
}

public sealed class Participant
{
    public string Id { get; set; } = string.Empty;
    public string Nickname { get; set; } = string.Empty;
    public long JoinedAt { get; set; }
    public bool Active { get; set; }
    public bool MicBlocked { get; set; }
    public bool CanControl { get; set; }

    public static Participant FromJson(JsonElement e) => new()
    {
        Id = JsonRead.String(e, "id"),
        Nickname = JsonRead.String(e, "nickname"),
        JoinedAt = JsonRead.Long(e, "joinedAt"),
        Active = JsonRead.Bool(e, "active"),
        MicBlocked = JsonRead.Bool(e, "micBlocked"),
        CanControl = JsonRead.Bool(e, "canControl"),
    };
}

public sealed class ChatMessage
{
    public string Id { get; set; } = string.Empty;
    public string ParticipantId { get; set; } = string.Empty;
    public string Nickname { get; set; } = string.Empty;
    public string Text { get; set; } = string.Empty;
    public long CreatedAt { get; set; }

    public static ChatMessage FromJson(JsonElement e) => new()
    {
        Id = JsonRead.String(e, "id"),
        ParticipantId = JsonRead.String(e, "participantId"),
        Nickname = JsonRead.String(e, "nickname"),
        Text = JsonRead.String(e, "text"),
        CreatedAt = JsonRead.Long(e, "createdAt"),
    };
}

public sealed class RoomSnapshot
{
    public RoomState Room { get; set; } = new();
    public List<Participant> Participants { get; set; } = new();
    public List<ChatMessage> Messages { get; set; } = new();

    public static RoomSnapshot FromJson(JsonElement e)
    {
        var snapshot = new RoomSnapshot { Room = RoomState.FromJson(JsonRead.Map(e, "room")) };
        var participants = JsonRead.Array(e, "participants");
        if (participants.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in participants.EnumerateArray())
            {
                snapshot.Participants.Add(Participant.FromJson(item));
            }
        }

        var messages = JsonRead.Array(e, "messages");
        if (messages.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in messages.EnumerateArray())
            {
                snapshot.Messages.Add(ChatMessage.FromJson(item));
            }
        }

        return snapshot;
    }
}

public sealed class SessionResponse
{
    public string RoomCode { get; set; } = string.Empty;
    public string ParticipantId { get; set; } = string.Empty;
    public string SessionToken { get; set; } = string.Empty;
    public string LivekitUrl { get; set; } = string.Empty;
    public string LivekitToken { get; set; } = string.Empty;
    public RoomSnapshot Snapshot { get; set; } = new();

    public static SessionResponse FromJson(JsonElement e) => new()
    {
        RoomCode = JsonRead.String(e, "roomCode"),
        ParticipantId = JsonRead.String(e, "participantId"),
        SessionToken = JsonRead.String(e, "sessionToken"),
        LivekitUrl = JsonRead.String(e, "livekitUrl"),
        LivekitToken = JsonRead.String(e, "livekitToken"),
        Snapshot = RoomSnapshot.FromJson(JsonRead.Map(e, "snapshot")),
    };
}

public sealed class Envelope
{
    public int Version { get; set; }
    public string Type { get; set; } = string.Empty;
    public string RoomId { get; set; } = string.Empty;
    public long MediaEpoch { get; set; }
    public long Sequence { get; set; }
    public long ServerTime { get; set; }
    public string SenderId { get; set; } = string.Empty;
    public JsonElement Payload { get; set; }

    public static Envelope FromJson(JsonElement e) => new()
    {
        Version = JsonRead.Int(e, "version"),
        Type = JsonRead.String(e, "type"),
        RoomId = JsonRead.String(e, "roomId"),
        MediaEpoch = JsonRead.Long(e, "mediaEpoch"),
        Sequence = JsonRead.Long(e, "sequence"),
        ServerTime = JsonRead.Long(e, "serverTime"),
        SenderId = JsonRead.String(e, "senderId"),
        Payload = e.ValueKind == JsonValueKind.Object && e.TryGetProperty("payload", out var payload) ? payload : default,
    };

    public static Envelope Decode(string json) => FromJson(JsonDocument.Parse(json).RootElement);
}

namespace PickTV.Core.Models;

public class MediaSource
{
    public int Id { get; set; }
    public string Name { get; set; } = string.Empty;
    public string Url { get; set; } = string.Empty;
    public string Type { get; set; } = string.Empty; // "iptv", "node", "webdav"
    public DateTime CreatedAt { get; set; }
    public DateTime? LastSyncedAt { get; set; }
    public string? ConfigJson { get; set; }
    public bool IsActive { get; set; } = true;

    // Migration compatibility properties - settable
    public string? Config
    {
        get => ConfigJson;
        set => ConfigJson = value;
    }
    public bool IsEnabled
    {
        get => IsActive;
        set => IsActive = value;
    }

    /// <summary>
    /// 仅用于界面展示：是否为「当前订阅源」。不持久化（AppDbContext 已 Ignore），
    /// 由 SourceManagementViewModel 在加载列表时赋值。
    /// </summary>
    public bool IsCurrent { get; set; }
}

public class MediaItem
{
    public int Id { get; set; }
    public int SourceId { get; set; }
    public string Title { get; set; } = string.Empty;
    public string? Description { get; set; }
    public string? PosterUrl { get; set; }
    public string MediaType { get; set; } = string.Empty; // "video", "live"
    public string StreamUrl { get; set; } = string.Empty;
    public string? DanmakuUrl { get; set; }
    public string? RefId { get; set; }
    public long Duration { get; set; }
    public MediaSource? Source { get; set; }

    // Migration compatibility properties - settable
    public int MediaSourceId
    {
        get => SourceId;
        set => SourceId = value;
    }
    public string? ThumbnailUrl
    {
        get => PosterUrl;
        set => PosterUrl = value;
    }
}

public class PlaybackHistory
{
    public string Id { get; set; } = string.Empty;
    public string MediaId { get; set; } = string.Empty;
    public string Title { get; set; } = string.Empty;
    public string? Poster { get; set; }
    public string SourceId { get; set; } = string.Empty;
    public string SourceName { get; set; } = string.Empty;
    /// <summary>所属订阅源（配置）URL；历史按此字段分区。null/空表示升级前的旧记录。</summary>
    public string? ConfigUrl { get; set; }
    public string MediaType { get; set; } = string.Empty; // "vod", "live", "video"
    public double Position { get; set; }
    public double Duration { get; set; }
    public DateTime LastPlayedAt { get; set; }

    // VOD specific fields
    public string? LineName { get; set; }
    public string? EpisodeName { get; set; }
    public int EpisodeIndex { get; set; } = -1;
    public double Speed { get; set; } = 1.0;

    // Legacy IPTV compatibility fields
    public int MediaItemId { get; set; }
    public long PositionMs
    {
        get => (long)Position;
        set => Position = value;
    }
    public long DurationMs
    {
        get => (long)Duration;
        set => Duration = value;
    }
    public int PlayCount { get; set; }
    public double Progress
    {
        get => Position;
        set => Position = value;
    }
    public MediaItem? MediaItem { get; set; }
}

public class Favorite
{
    public string Id { get; set; } = string.Empty;
    public string MediaId { get; set; } = string.Empty;
    public string Title { get; set; } = string.Empty;
    public string? Poster { get; set; }
    public string SourceId { get; set; } = string.Empty;
    public string SourceName { get; set; } = string.Empty;
    public string MediaType { get; set; } = string.Empty; // "vod", "live", "video"
    public DateTime AddedAt { get; set; }

    // Legacy IPTV compatibility fields
    public int MediaItemId { get; set; }
    public DateTime CreatedAt
    {
        get => AddedAt;
        set => AddedAt = value;
    }
    public MediaItem? MediaItem { get; set; }
}

public class SearchHistory
{
    public int Id { get; set; }
    public string Keyword { get; set; } = string.Empty;
    public DateTime SearchedAt { get; set; }
}

using System.Text.Json.Serialization;

namespace PickTV.Core.Services;

/// <summary>
/// 安卓 <c>com.fongmi.android.tv.bean.History</c> 的 JSON 形状（字段名与 Gson @SerializedName 一致）。
/// 与安卓 LAN 同步时按这份结构收发。
/// </summary>
public sealed class HistorySyncItem
{
    [JsonPropertyName("key")] public string Key { get; set; } = string.Empty;
    [JsonPropertyName("vodPic")] public string? VodPic { get; set; }
    [JsonPropertyName("vodName")] public string? VodName { get; set; }
    [JsonPropertyName("vodFlag")] public string? VodFlag { get; set; }
    [JsonPropertyName("vodRemarks")] public string? VodRemarks { get; set; }
    [JsonPropertyName("episodeUrl")] public string? EpisodeUrl { get; set; }
    [JsonPropertyName("revSort")] public bool RevSort { get; set; }
    [JsonPropertyName("revPlay")] public bool RevPlay { get; set; }
    [JsonPropertyName("createTime")] public long CreateTime { get; set; }
    /// <summary>安卓 C.TIME_UNSET。</summary>
    [JsonPropertyName("opening")] public long Opening { get; set; } = long.MinValue + 1;
    [JsonPropertyName("ending")] public long Ending { get; set; } = long.MinValue + 1;
    [JsonPropertyName("position")] public long Position { get; set; }
    [JsonPropertyName("duration")] public long Duration { get; set; }
    [JsonPropertyName("speed")] public float Speed { get; set; } = 1f;
    [JsonPropertyName("scale")] public int Scale { get; set; } = -1;
    [JsonPropertyName("cid")] public int Cid { get; set; }
    [JsonPropertyName("siteKey")] public string? SiteKey { get; set; }
    /// <summary>原始站点 key（去掉 WinUI 的 nodejs_ 前缀），供对端匹配。</summary>
    [JsonPropertyName("sourceKey")] public string? SourceKey { get; set; }
}

/// <summary>安卓 <c>com.fongmi.android.tv.bean.Device</c> 的 JSON 形状。</summary>
public sealed class HistorySyncDevice
{
    [JsonPropertyName("id")] public int? Id { get; set; }
    [JsonPropertyName("uuid")] public string? Uuid { get; set; }
    [JsonPropertyName("name")] public string? Name { get; set; }
    [JsonPropertyName("ip")] public string? Ip { get; set; }
    [JsonPropertyName("type")] public int Type { get; set; }
    [JsonPropertyName("serial")] public string? Serial { get; set; }
    [JsonPropertyName("eth")] public string? Eth { get; set; }
    [JsonPropertyName("wlan")] public string? Wlan { get; set; }
    [JsonPropertyName("time")] public long Time { get; set; }

    public override string ToString() =>
        string.IsNullOrWhiteSpace(Ip) ? (Name ?? "设备") : $"{Name}  {Ip}";
}

/// <summary>安卓 <c>com.fongmi.android.tv.bean.Config</c> 的 JSON 形状（只保留同步需要的字段）。</summary>
public sealed class HistorySyncConfig
{
    [JsonPropertyName("id")] public int Id { get; set; }
    [JsonPropertyName("type")] public int Type { get; set; }
    [JsonPropertyName("time")] public long Time { get; set; }
    [JsonPropertyName("url")] public string Url { get; set; } = string.Empty;
    [JsonPropertyName("name")] public string Name { get; set; } = string.Empty;
}

/// <summary>合并结果：新增 / 更新 / 跳过；ConfigMismatch 表示两端当前订阅源不同，未执行同步。</summary>
public sealed record HistorySyncResult(int Imported, int Updated, int Skipped, bool ConfigMismatch = false);

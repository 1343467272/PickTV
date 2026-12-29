using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>投屏来源（向本机投屏的那台手机）。</summary>
public sealed class CastOrigin
{
    /// <summary>手机对外地址（形如 http://192.168.0.3:9978）。</summary>
    public string DeviceIp { get; init; } = string.Empty;

    public string DeviceName { get; init; } = string.Empty;

    /// <summary>投屏时手机带来的配置源 URL（回传历史时要做同源校验）。</summary>
    public string ConfigUrl { get; init; } = string.Empty;

    /// <summary>投屏落在本机的站点 key / 影片 Id：用于判断当前播放是否仍是这次投屏的内容。</summary>
    public string LocalSiteKey { get; set; } = string.Empty;
    public string LocalMediaId { get; set; } = string.Empty;

    /// <summary>手机原始 History JSON 形状（回传时用它的 key/siteKey 精确命中手机那条历史）。</summary>
    public HistorySyncItem? OriginalItem { get; set; }
}

public interface ICastHistoryReporter
{
    bool HasOrigin { get; }
    CastOrigin? Origin { get; }
    void SetOrigin(CastOrigin origin);
    void ClearOrigin();

    /// <summary>把当前播放进度回传给投屏来源手机；无来源或失败返回 false。</summary>
    Task<bool> ReportAsync(PlaybackHistory history, CancellationToken ct = default);
}

/// <summary>
/// 播放进度回传投屏来源手机：复用安卓既有的 <c>POST /action?do=sync&amp;mode=1&amp;type=history</c>
/// 协议（表单 device/config/targets），手机端合并进自己的历史记录。
/// </summary>
public sealed class CastHistoryReporter : ICastHistoryReporter
{
    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(15) };

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNameCaseInsensitive = true,
        DefaultIgnoreCondition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull
    };

    private readonly IHistorySyncService _sync;
    private readonly object _lock = new();
    private CastOrigin? _origin;

    public CastHistoryReporter(IHistorySyncService sync)
    {
        _sync = sync;
    }

    public bool HasOrigin
    {
        get { lock (_lock) return _origin != null; }
    }

    public CastOrigin? Origin
    {
        get { lock (_lock) return _origin; }
    }

    public void SetOrigin(CastOrigin origin) { lock (_lock) _origin = origin; }

    public void ClearOrigin() { lock (_lock) _origin = null; }

    public async Task<bool> ReportAsync(PlaybackHistory history, CancellationToken ct = default)
    {
        var origin = Origin;
        if (origin == null || history == null)
        {
            return false;
        }

        var baseUrl = NormalizeBase(origin.DeviceIp);
        if (baseUrl.Length == 0)
        {
            return false;
        }

        try
        {
            var item = HistorySyncService.ToItem(history);

            // 用投屏时的原始 key/siteKey 覆盖本机键，保证手机端能精确命中那条历史。
            var original = origin.OriginalItem;
            if (original != null)
            {
                if (!string.IsNullOrWhiteSpace(original.Key)) item.Key = original.Key;
                if (!string.IsNullOrWhiteSpace(original.SiteKey)) item.SiteKey = original.SiteKey;
                if (!string.IsNullOrWhiteSpace(original.SourceKey)) item.SourceKey = original.SourceKey;
                if (!string.IsNullOrWhiteSpace(original.VodPic)) item.VodPic = original.VodPic;
                // 手机端存的是真实剧集地址；保留它，别把 WinUI 内部的 "ep:N" 标记写回手机。
                if (!string.IsNullOrWhiteSpace(original.EpisodeUrl)) item.EpisodeUrl = original.EpisodeUrl;
            }

            var config = new HistorySyncConfig
            {
                Id = 0,
                Type = 0,
                Url = origin.ConfigUrl ?? string.Empty,
                Name = origin.DeviceName ?? string.Empty,
                Time = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
            };

            var form = new Dictionary<string, string>
            {
                ["device"] = JsonSerializer.Serialize(_sync.BuildLocalDevice(), JsonOptions),
                ["config"] = JsonSerializer.Serialize(config, JsonOptions),
                ["targets"] = JsonSerializer.Serialize(new[] { item }, JsonOptions)
            };

            var url = baseUrl + "/action?do=sync&mode=1&type=history&force=false";
            using var content = new FormUrlEncodedContent(form);
            using var response = await Http.PostAsync(url, content, ct).ConfigureAwait(false);
            HistorySyncService.Trace?.Invoke($"[Cast] report -> {url} http={(int)response.StatusCode} pos={item.Position} ep={item.VodRemarks}");
            return response.IsSuccessStatusCode;
        }
        catch (Exception ex)
        {
            HistorySyncService.Trace?.Invoke($"[Cast] report failed: {ex.Message}");
            return false;
        }
    }

    private static string NormalizeBase(string? ip)
    {
        var value = (ip ?? string.Empty).Trim().TrimEnd('/');
        if (value.Length == 0)
        {
            return string.Empty;
        }

        if (!value.StartsWith("http://", StringComparison.OrdinalIgnoreCase)
            && !value.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
        {
            value = "http://" + value;
        }

        return value;
    }
}

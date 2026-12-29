using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Player.Services;

/// <summary>
/// SubDL 在线字幕（对标安卓端 SubdlProvider）：
/// 搜索一次即可拿到可直接下载的地址，点击条目不需要额外详情请求。
/// url 以 “/” 开头时拼 https://dl.subdl.com；.rar 等非字幕/压缩包条目会被跳过。
/// </summary>
public sealed class SubdlProvider : ISubtitleProvider
{
    public const string Endpoint = "https://api.subdl.com/api/v1/subtitles";
    public const string DownloadHost = "https://dl.subdl.com";
    public const int PerPage = 30;

    public static readonly SubtitleSourceInfo Source = new(
        "subdl",
        "SubDL",
        RequiresKey: true,
        SignUpUrl: "https://subdl.com",
        KeyHint: "在 subdl.com 注册后于个人资料页获取免费 API Key");

    private readonly HttpClient _http;

    public SubdlProvider(HttpClient http) => _http = http;

    public SubtitleSourceInfo Info => Source;

    public static string BuildSearchUrl(string? key, string keyword, int page) =>
        Endpoint +
        "?api_key=" + Uri.EscapeDataString(key?.Trim() ?? string.Empty) +
        "&film_name=" + Uri.EscapeDataString(keyword.Trim()) +
        "&subs_per_page=" + PerPage +
        "&page=" + Math.Max(1, page);

    /// <summary>相对地址拼下载域名，绝对地址原样返回。</summary>
    public static string ResolveDownloadUrl(string? url)
    {
        var value = url?.Trim() ?? string.Empty;
        if (value.Length == 0)
        {
            return string.Empty;
        }

        if (value.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
            value.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
        {
            return value;
        }

        return DownloadHost + (value.StartsWith("/", StringComparison.Ordinal) ? value : "/" + value);
    }

    public async Task<SubtitleSearchPage> SearchAsync(string keyword, int pos, string? key, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(keyword))
        {
            throw new SubtitleSearchException("请输入搜索关键字");
        }

        if (string.IsNullOrWhiteSpace(key))
        {
            throw new SubtitleSearchException(Source.KeyGuide);
        }

        var page = Math.Max(0, pos) + 1;
        using var request = new HttpRequestMessage(HttpMethod.Get, BuildSearchUrl(key, keyword, page));
        request.Headers.TryAddWithoutValidation("Accept", "application/json");
        var text = await SubtitleHttp.SendAsync(_http, request, Source.Label, ct).ConfigureAwait(false);
        return ParseSearchResponse(text, page);
    }

    public Task<SubtitleOpenResult> OpenAsync(SubtitleSearchItem item, string? key, CancellationToken ct = default)
    {
        // SubDL 的搜索结果已经带可下载地址，无需二次请求。
        if (!item.HasUrl)
        {
            throw new SubtitleSearchException("字幕下载地址为空");
        }

        return Task.FromResult(new SubtitleOpenResult(new[] { item }));
    }

    /// <summary>搜索结果映射：subtitles[] → 列表项（跳过非字幕/非压缩包，例如 .rar）。</summary>
    public static SubtitleSearchPage ParseSearchResponse(string json, int page = 1)
    {
        var root = SubtitleJson.ParseObject(json);
        if (!IsSuccess(root))
        {
            throw new SubtitleSearchException(ErrorText(root));
        }

        var items = new List<SubtitleSearchItem>();
        foreach (var entry in SubtitleJson.EnumerateArray(root, "subtitles"))
        {
            var name = SubtitleJson.FirstNonEmpty(
                SubtitleJson.GetString(entry, "name"),
                SubtitleJson.GetString(entry, "release"));
            var url = ResolveDownloadUrl(SubtitleJson.GetString(entry, "url"));
            if (string.IsNullOrWhiteSpace(url) || !SubtitleArchiveRules.IsDownloadable(name, url))
            {
                continue;
            }

            items.Add(new SubtitleSearchItem(
                0,
                string.IsNullOrWhiteSpace(name) ? "subtitle" : name,
                url,
                SubtitleJson.GetString(entry, "language")));
        }

        // SubDL 的分页信息不稳定，用本页条数判断是否还有下一页。
        return new SubtitleSearchPage(items, Math.Max(1, page), items.Count >= PerPage);
    }

    /// <summary>SubDL 用 {status:false,error:"..."} 表示失败。</summary>
    public static bool IsSuccess(JsonElement root)
    {
        if (root.ValueKind != JsonValueKind.Object || !root.TryGetProperty("status", out var status))
        {
            return true;
        }

        return status.ValueKind switch
        {
            JsonValueKind.False => false,
            JsonValueKind.String => !string.Equals(status.GetString(), "false", StringComparison.OrdinalIgnoreCase),
            _ => true
        };
    }

    public static string ErrorText(JsonElement root)
    {
        var message = SubtitleJson.FirstNonEmpty(
            SubtitleJson.GetString(root, "error"),
            SubtitleJson.GetString(root, "message"));
        return string.IsNullOrWhiteSpace(message) ? "SubDL 接口返回错误" : message;
    }
}

using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Reflection;
using System.Text;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Player.Services;

/// <summary>
/// OpenSubtitles REST v1（对标安卓端 OpenSubtitlesProvider）。
/// 搜索返回列表项（下载 id 用 file_id，Url 留空表示还需换取下载链接）；
/// 点击条目时用 POST /download 换取临时下载地址。
/// 免费额度约每天 5 次下载，额度见响应 remaining 字段。
/// </summary>
public sealed class OpenSubtitlesProvider : ISubtitleProvider
{
    public const string Endpoint = "https://api.opensubtitles.com/api/v1";
    public const int PerPage = 20;

    public static readonly SubtitleSourceInfo Source = new(
        "opensubtitles",
        "OpenSubtitles",
        RequiresKey: true,
        SignUpUrl: "https://www.opensubtitles.com/en/users/sign_up",
        KeyHint: "免费注册后可在个人资料页生成 API Key（免费额度约每天 5 次下载）");

    private readonly HttpClient _http;

    public OpenSubtitlesProvider(HttpClient http) => _http = http;

    public SubtitleSourceInfo Info => Source;

    /// <summary>
    /// 搜索地址。两点实测约束（见 2025-09 真机联调）：
    /// 1) 参数按字母序发送，否则 OpenSubtitles 网关会回 301 归一化地址；
    /// 2) 第 1 页不能带 page=1，网关会 301 并丢掉该参数。
    /// </summary>
    public static string BuildSearchUrl(string keyword, int page)
    {
        var builder = new StringBuilder(Endpoint).Append("/subtitles?order_by=download_count");
        if (page > 1)
        {
            builder.Append("&page=").Append(page);
        }

        builder.Append("&per_page=").Append(PerPage)
               .Append("&query=").Append(Uri.EscapeDataString(keyword.Trim()));
        return builder.ToString();
    }

    public static string DownloadRequestUrl => Endpoint + "/download";

    /// <summary>OpenSubtitles 要求可辨识的 User-Agent（格式：PickTV v版本）。</summary>
    public static string BuildUserAgent()
    {
        var version = Assembly.GetEntryAssembly()?.GetName().Version ??
                      typeof(OpenSubtitlesProvider).Assembly.GetName().Version;
        var text = version == null ? "1.0" : version.ToString(3);
        return "PickTV v" + text;
    }

    public static void ApplyHeaders(HttpRequestMessage request, string? key)
    {
        if (!string.IsNullOrWhiteSpace(key))
        {
            request.Headers.TryAddWithoutValidation("Api-Key", key.Trim());
        }

        request.Headers.TryAddWithoutValidation("User-Agent", BuildUserAgent());
        request.Headers.TryAddWithoutValidation("Accept", "application/json");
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
        using var request = new HttpRequestMessage(HttpMethod.Get, BuildSearchUrl(keyword, page));
        ApplyHeaders(request, key);
        var text = await SubtitleHttp.SendAsync(_http, request, Source.Label, ct).ConfigureAwait(false);
        return ParseSearchResponse(text, page);
    }

    public async Task<SubtitleOpenResult> OpenAsync(SubtitleSearchItem item, string? key, CancellationToken ct = default)
    {
        if (item.Id <= 0)
        {
            throw new SubtitleSearchException("字幕条目无效");
        }

        if (string.IsNullOrWhiteSpace(key))
        {
            throw new SubtitleSearchException(Source.KeyGuide);
        }

        var body = "{\"file_id\":" + item.Id + "}";
        using var request = new HttpRequestMessage(HttpMethod.Post, DownloadRequestUrl)
        {
            Content = new StringContent(body, Encoding.UTF8, "application/json")
        };
        ApplyHeaders(request, key);
        var text = await SubtitleHttp.SendAsync(_http, request, Source.Label, ct).ConfigureAwait(false);
        var resolved = ParseDownloadResponse(text, item);
        return new SubtitleOpenResult(new[] { resolved.Item }, resolved.Notice);
    }

    /// <summary>搜索结果映射：data[].attributes → 列表项。</summary>
    public static SubtitleSearchPage ParseSearchResponse(string json, int page = 1)
    {
        var root = SubtitleJson.ParseObject(json);
        var items = new List<SubtitleSearchItem>();
        foreach (var entry in SubtitleJson.EnumerateArray(root, "data"))
        {
            var attributes = SubtitleJson.GetObject(entry, "attributes");
            if (attributes == null)
            {
                continue;
            }

            var fileId = FirstFileId(attributes.Value);
            if (fileId <= 0)
            {
                continue;
            }

            items.Add(new SubtitleSearchItem(
                fileId,
                BuildTitle(attributes.Value),
                string.Empty,
                SubtitleJson.GetString(attributes.Value, "language")));
        }

        var totalPages = SubtitleJson.GetInt(root, "total_pages");
        var hasMore = totalPages > 0 ? Math.Max(1, page) < totalPages : items.Count >= PerPage;
        return new SubtitleSearchPage(items, Math.Max(1, page), hasMore);
    }

    /// <summary>标题形如 “Show S01E02 · WEB”：带上发布名便于区分片源。</summary>
    public static string BuildTitle(JsonElement attributes)
    {
        var release = SubtitleJson.GetString(attributes, "release");
        var details = SubtitleJson.GetObject(attributes, "feature_details");
        var title = details == null ? string.Empty : SubtitleJson.GetString(details.Value, "title");
        if (string.IsNullOrWhiteSpace(title))
        {
            title = release;
        }

        var season = details == null ? -1 : SubtitleJson.GetInt(details.Value, "season_number");
        var episode = details == null ? -1 : SubtitleJson.GetInt(details.Value, "episode_number");
        var builder = new StringBuilder(string.IsNullOrWhiteSpace(title) ? "subtitle" : title.Trim());
        if (season > 0 && episode > 0)
        {
            builder.Append(" S").Append(season.ToString("00")).Append("E").Append(episode.ToString("00"));
        }
        else if (episode > 0)
        {
            builder.Append(" E").Append(episode.ToString("00"));
        }
        else if (season > 0)
        {
            builder.Append(" S").Append(season.ToString("00"));
        }

        if (!string.IsNullOrWhiteSpace(release) && !string.Equals(release, title, StringComparison.OrdinalIgnoreCase))
        {
            builder.Append(" · ").Append(release.Trim());
        }

        return builder.ToString();
    }

    /// <summary>下载响应映射：link 作为下载地址、file_name 作为文件名，remaining 用于额度提示。</summary>
    public static OpenSubtitlesDownload ParseDownloadResponse(string json, SubtitleSearchItem item)
    {
        var root = SubtitleJson.ParseObject(json);
        var link = SubtitleJson.GetString(root, "link");
        if (string.IsNullOrWhiteSpace(link))
        {
            var message = SubtitleJson.ExtractError(json);
            throw new SubtitleSearchException(string.IsNullOrWhiteSpace(message)
                ? "OpenSubtitles 未返回下载地址"
                : "OpenSubtitles：" + message);
        }

        var fileName = SubtitleJson.FirstNonEmpty(SubtitleJson.GetString(root, "file_name"), item.Name);
        var remaining = SubtitleJson.GetInt(root, "remaining");
        var notice = remaining >= 0 && remaining <= 1
            ? "OpenSubtitles 今日剩余下载额度 " + remaining + " 次（免费额度约每天 5 次）"
            : null;
        return new OpenSubtitlesDownload(new SubtitleSearchItem(item.Id, fileName, link, item.Lang), notice);
    }

    private static int FirstFileId(JsonElement attributes)
    {
        foreach (var file in SubtitleJson.EnumerateArray(attributes, "files"))
        {
            var fileId = SubtitleJson.GetInt(file, "file_id");
            if (fileId > 0)
            {
                return fileId;
            }
        }

        return -1;
    }
}

/// <summary>换取下载链接的结果：补全后的条目 + 需要展示给用户的提示。</summary>
public sealed record OpenSubtitlesDownload(SubtitleSearchItem Item, string? Notice);

using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Player.Services;

/// <summary>
/// Jimaku（jimaku.cc）在线字幕来源，对标安卓端 JimakuProvider：
/// 面向动画的条目索引；搜索与文件下载都使用同一个 bearer token，
/// 因此下载必须带 Authorization 请求头（本项目的特例，见 BuildDownloadHeaders）。
/// 一次返回全部结果，没有分页。
/// </summary>
public sealed class JimakuProvider : ISubtitleProvider
{
    public const string Endpoint = "https://jimaku.cc/api";

    /// <summary>Jimaku 没有分页：给一个不会达到的页大小，让“还有下一页”始终为 false。</summary>
    public const int PageSize = 100;

    public static readonly SubtitleSourceInfo Source = new(
        "jimaku",
        "Jimaku",
        RequiresKey: true,
        SignUpUrl: "https://jimaku.cc",
        KeyHint: "在 jimaku.cc 注册后于个人设置页获取 API Key");

    private readonly HttpClient _http;

    public JimakuProvider(HttpClient http) => _http = http;

    public SubtitleSourceInfo Info => Source;

    public static string BuildSearchUrl(string keyword) =>
        Endpoint + "/entries/search?query=" + Uri.EscapeDataString(keyword.Trim());

    public static string BuildFilesUrl(long entryId) => Endpoint + "/entries/" + entryId + "/files";

    /// <summary>与安卓端 authorization(key) 一致：Authorization + Accept。</summary>
    public static void ApplyHeaders(HttpRequestMessage request, string? key)
    {
        if (!string.IsNullOrWhiteSpace(key))
        {
            request.Headers.TryAddWithoutValidation("Authorization", key.Trim());
        }

        request.Headers.TryAddWithoutValidation("Accept", "application/json");
    }

    /// <summary>Jimaku 的文件链接与 API 共用 bearer token，下载也必须带 Authorization。</summary>
    public IReadOnlyDictionary<string, string> BuildDownloadHeaders(string? key)
    {
        var headers = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase)
        {
            ["Accept"] = "application/json"
        };
        if (!string.IsNullOrWhiteSpace(key))
        {
            headers["Authorization"] = key.Trim();
        }

        return headers;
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

        if (pos > 0)
        {
            // 全部结果都在第一页返回。
            return SubtitleSearchPage.Empty(pos);
        }

        using var request = new HttpRequestMessage(HttpMethod.Get, BuildSearchUrl(keyword));
        ApplyHeaders(request, key);
        var text = await SubtitleHttp.SendAsync(_http, request, Source.Label, ct).ConfigureAwait(false);
        return ParseEntries(text);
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

        using var request = new HttpRequestMessage(HttpMethod.Get, BuildFilesUrl(item.Id));
        ApplyHeaders(request, key);
        var text = await SubtitleHttp.SendAsync(_http, request, Source.Label, ct).ConfigureAwait(false);
        // 空文件列表不是错误，交给 UI 显示“没有找到字幕”。
        return new SubtitleOpenResult(ParseFiles(text));
    }

    /// <summary>条目数组映射：id=entry.id，标题优先 english_name → name → japanese_name，语言固定 ja。</summary>
    public static SubtitleSearchPage ParseEntries(string json)
    {
        var items = new List<SubtitleSearchItem>();
        foreach (var entry in SubtitleJson.ParseArrayOrEmpty(json))
        {
            var id = SubtitleJson.GetInt(entry, "id");
            var name = BuildEntryName(entry);
            if (id <= 0 || string.IsNullOrWhiteSpace(name))
            {
                continue;
            }

            items.Add(new SubtitleSearchItem(id, name, string.Empty, "ja"));
        }

        // 无分页：HasMore 恒为 false。
        return new SubtitleSearchPage(items, 0, false);
    }

    public static string BuildEntryName(JsonElement entry) => SubtitleJson.FirstNonEmpty(
        SubtitleJson.GetString(entry, "english_name"),
        SubtitleJson.GetString(entry, "name"),
        SubtitleJson.GetString(entry, "japanese_name"));

    /// <summary>文件数组映射：name 为空时取 url 末段；空 url 跳过；空数组返回空列表（不抛异常）。</summary>
    public static IReadOnlyList<SubtitleSearchItem> ParseFiles(string json)
    {
        var items = new List<SubtitleSearchItem>();
        foreach (var file in SubtitleJson.ParseArrayOrEmpty(json))
        {
            var url = SubtitleJson.GetString(file, "url");
            if (string.IsNullOrWhiteSpace(url))
            {
                continue;
            }

            var name = SubtitleJson.FirstNonEmpty(SubtitleJson.GetString(file, "name"), LastSegment(url));
            items.Add(new SubtitleSearchItem(0, name, url, "ja"));
        }

        return items;
    }

    private static string LastSegment(string url)
    {
        var index = url.LastIndexOf('/');
        return index >= 0 && index + 1 < url.Length ? url[(index + 1)..] : url;
    }
}

using System;
using System.Collections.Generic;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// B 站番剧（PGC）原生取流。
///
/// 背景：订阅里的 biliys 蜘蛛在 Android 上是 Dex 包，Windows 无法执行，只能退化运行
/// JS 移植版（cat_spider_server.js）。该移植版对番剧用 bvid+cid 调
/// pgc/player/web/playurl，B 站只返回试看（is_preview=1、只有 durl、没有 dash），
/// 蜘蛛因此抛 "B站 dash 为空" → 本机缓存代理回 500 → 播放器黑屏。
///
/// 这里对齐 Android 的 BilibiliResolver：从蜘蛛返回的 /proxy/mpd/0?id= JSON 里取出
/// aid/bvid/cid，用 x/web-interface/view 的 redirect_url 映射到 ep_id，再以 fnval=1
/// 从 pgc/player/web/playurl 取「合并后的 MP4 直链」，绕过有缺陷的 JS 蜘蛛。
/// </summary>
public interface IBilibiliBangumiResolver
{
    /// <summary>
    /// 识别蜘蛛返回的 B 站番剧地址并尝试原生取流；不适用或取流失败时返回 null，
    /// 调用方应回退到蜘蛛给的原地址。
    /// </summary>
    Task<PlaybackSource?> TryResolveAsync(
        string? spiderUrl,
        IReadOnlyDictionary<string, string>? spiderHeaders,
        CancellationToken cancellationToken = default);
}

public sealed partial class BilibiliBangumiResolver : IBilibiliBangumiResolver
{
    private const string BilibiliReferer = "https://www.bilibili.com/";

    /// <summary>B 站接口/直链都需要浏览器 UA + Referer，否则 403。</summary>
    public const string BilibiliUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36";

    private const string WebApi = "https://api.bilibili.com";

    private readonly IHttpService _http;

    public BilibiliBangumiResolver(IHttpService http)
    {
        _http = http;
    }

    public async Task<PlaybackSource?> TryResolveAsync(
        string? spiderUrl,
        IReadOnlyDictionary<string, string>? spiderHeaders,
        CancellationToken cancellationToken = default)
    {
        if (!TryParseSpiderUrl(spiderUrl, out var request) || !request.Media)
        {
            return null;
        }

        try
        {
            var epId = await ResolveEpisodeIdAsync(request, cancellationToken).ConfigureAwait(false);
            if (string.IsNullOrEmpty(epId))
            {
                return null;
            }

            // fnval=1：请求合并后的 durl（单个 MP4/FLV），匿名即可拿到完整流；
            // 若用 fnval=4048 则只回 dash，需要自己拼 MPD，复杂度高很多。
            var playUrl = WebApi + "/pgc/player/web/playurl?ep_id=" + Uri.EscapeDataString(epId)
                + "&cid=" + Uri.EscapeDataString(request.Cid)
                + "&qn=64&fnval=1&fourk=1";
            var json = await _http.GetAsync(playUrl, BilibiliHeaders()).ConfigureAwait(false);
            var directUrl = ExtractDurl(json);
            if (string.IsNullOrEmpty(directUrl))
            {
                return null;
            }

            var source = new PlaybackSource
            {
                Url = directUrl,
                ParserName = "bilibili-bangumi",
                ManifestKind = "MP4",
            };

            if (spiderHeaders != null)
            {
                foreach (var header in spiderHeaders)
                {
                    source.Headers[header.Key] = header.Value;
                }
            }

            // 直链 CDN 必须带 Referer/UA，覆盖蜘蛛可能给出的值。
            source.Headers["Referer"] = BilibiliReferer;
            source.Headers["User-Agent"] = BilibiliUserAgent;
            return source;
        }
        catch
        {
            // 任何失败都回退到蜘蛛原地址，不影响其它站点。
            return null;
        }
    }

    /// <summary>
    /// 解析蜘蛛返回的 /proxy/mpd[/...]?id=JSON 地址。JSON 形如
    /// {"bvid":"BV...","aid":"721622034","cid":"438178140","media":true,"qn":"32"}。
    /// 测试可见。
    /// </summary>
    public static bool TryParseSpiderUrl(string? spiderUrl, out BilibiliPlayRequest request)
    {
        request = default;
        if (string.IsNullOrWhiteSpace(spiderUrl)
            || spiderUrl.IndexOf("/proxy/mpd", StringComparison.OrdinalIgnoreCase) < 0)
        {
            return false;
        }

        var raw = GetQueryValue(spiderUrl, "id");
        if (string.IsNullOrWhiteSpace(raw))
        {
            return false;
        }

        try
        {
            using var document = JsonDocument.Parse(raw);
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
            {
                return false;
            }

            request = new BilibiliPlayRequest(
                Bvid: GetString(root, "bvid"),
                Aid: GetString(root, "aid"),
                Cid: GetString(root, "cid"),
                Media: GetBool(root, "media"),
                Qn: GetString(root, "qn"));

            return !string.IsNullOrEmpty(request.Cid)
                && (!string.IsNullOrEmpty(request.Aid) || !string.IsNullOrEmpty(request.Bvid));
        }
        catch
        {
            return false;
        }
    }

    private async Task<string?> ResolveEpisodeIdAsync(BilibiliPlayRequest request, CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();

        var query = !string.IsNullOrEmpty(request.Aid)
            ? "aid=" + Uri.EscapeDataString(request.Aid)
            : "bvid=" + Uri.EscapeDataString(request.Bvid);
        var json = await _http.GetAsync(WebApi + "/x/web-interface/view?" + query, BilibiliHeaders()).ConfigureAwait(false);

        using var document = JsonDocument.Parse(json);
        if (document.RootElement.ValueKind != JsonValueKind.Object
            || !document.RootElement.TryGetProperty("data", out var data)
            || data.ValueKind != JsonValueKind.Object
            || !data.TryGetProperty("redirect_url", out var redirect)
            || redirect.ValueKind != JsonValueKind.String)
        {
            return null;
        }

        // PGC 剧集的 view 接口会给出 https://www.bilibili.com/bangumi/play/ep<数字>。
        var match = EpisodeIdRegex().Match(redirect.GetString() ?? string.Empty);
        return match.Success ? match.Groups[1].Value : null;
    }

    private static string? ExtractDurl(string json)
    {
        using var document = JsonDocument.Parse(json);
        var root = document.RootElement;
        if (root.ValueKind != JsonValueKind.Object)
        {
            return null;
        }

        var payload = root;
        if (root.TryGetProperty("result", out var result) && result.ValueKind == JsonValueKind.Object)
        {
            payload = result;
        }
        else if (root.TryGetProperty("data", out var data) && data.ValueKind == JsonValueKind.Object)
        {
            payload = data;
        }

        if (!payload.TryGetProperty("durl", out var durl)
            || durl.ValueKind != JsonValueKind.Array
            || durl.GetArrayLength() == 0)
        {
            return null;
        }

        var first = durl[0];
        return first.ValueKind == JsonValueKind.Object && first.TryGetProperty("url", out var url)
            ? url.GetString()
            : null;
    }

    private static Dictionary<string, string> BilibiliHeaders() => new(StringComparer.OrdinalIgnoreCase)
    {
        ["User-Agent"] = BilibiliUserAgent,
        ["Referer"] = BilibiliReferer,
    };

    private static string GetQueryValue(string url, string key)
    {
        var queryIndex = url.IndexOf('?');
        if (queryIndex < 0)
        {
            return string.Empty;
        }

        foreach (var pair in url[(queryIndex + 1)..].Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var equals = pair.IndexOf('=');
            if (equals <= 0)
            {
                continue;
            }

            if (pair[..equals] == key)
            {
                return Uri.UnescapeDataString(pair[(equals + 1)..]);
            }
        }

        return string.Empty;
    }

    private static string GetString(JsonElement element, string name)
    {
        if (!element.TryGetProperty(name, out var value))
        {
            return string.Empty;
        }

        return value.ValueKind switch
        {
            JsonValueKind.String => value.GetString() ?? string.Empty,
            JsonValueKind.Number => value.GetRawText(),
            _ => string.Empty,
        };
    }

    private static bool GetBool(JsonElement element, string name)
    {
        if (!element.TryGetProperty(name, out var value))
        {
            return false;
        }

        return value.ValueKind switch
        {
            JsonValueKind.True => true,
            JsonValueKind.String => bool.TryParse(value.GetString(), out var parsed) && parsed,
            JsonValueKind.Number => value.TryGetInt32(out var number) && number != 0,
            _ => false,
        };
    }

    [GeneratedRegex(@"bangumi/play/ep(\d+)", RegexOptions.IgnoreCase)]
    private static partial Regex EpisodeIdRegex();
}

/// <summary>蜘蛛 /proxy/mpd 返回的 B 站播放参数。</summary>
public readonly record struct BilibiliPlayRequest(string Bvid, string Aid, string Cid, bool Media, string Qn);

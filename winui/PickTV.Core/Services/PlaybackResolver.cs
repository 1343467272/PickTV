using System;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 播放源解析器实现
/// </summary>
public class PlaybackResolver : IPlaybackResolver
{
    private readonly ISpiderService _spiderService;
    private readonly IHttpService _httpService;
    private readonly IBilibiliBangumiResolver _bilibiliResolver;

    public PlaybackResolver(ISpiderService spiderService, IHttpService httpService, IBilibiliBangumiResolver bilibiliResolver)
    {
        _spiderService = spiderService;
        _httpService = httpService;
        _bilibiliResolver = bilibiliResolver;
    }

    public async Task<PlaybackSource> ResolveAsync(Site site, string flag, string url)
    {
        // Type 3: Spider
        if (site.Type == 3)
        {
            var result = await _spiderService.GetPlayUrlAsync(site, flag, url);

            var source = new PlaybackSource
            {
                Url = !string.IsNullOrEmpty(result.ParsedUrl) ? result.ParsedUrl : result.Url,
                ParserName = result.Type,
                Extra = result.Extra != null ? new System.Collections.Generic.Dictionary<string, object> { ["extra"] = result.Extra } : new()
            };

            if (result.Headers is { Count: > 0 })
            {
                // 蜘蛛返回的防盗链头（Referer/UA/Cookie）必须带给 mpv，
                // 否则非网盘直链会被 CDN 以 403 拒绝。
                foreach (var header in result.Headers)
                {
                    source.Headers[header.Key] = header.Value;
                }
            }

            // B 站番剧：Windows 上只能跑 JS 移植版蜘蛛，它对番剧用 bvid+cid 调 pgc
            // 只拿到试看预览（无 dash），会以 500 黑屏。这里用 spider 给出的 aid/cid
            // 映射 ep_id 原生取完整流；不适用/失败时返回 null，继续用蜘蛛地址。
            var nativeSource = await _bilibiliResolver
                .TryResolveAsync(source.Url, source.Headers)
                .ConfigureAwait(false);
            if (nativeSource != null)
            {
                return nativeSource;
            }

            return source;
        }

        // Type 4: JSON + Base64
        if (site.Type == 4)
        {
            return await ResolveType4Async(site, flag, url);
        }

        // Type 0/1: XML/JSON API
        // 检查是否是直接媒体
        if (IsDirectMedia(url))
        {
            return new PlaybackSource { Url = url };
        }

        // 检查站点的 playUrl 配置
        if (!string.IsNullOrEmpty(site.PlayUrl))
        {
            return await ResolveWithPlayUrlAsync(site, url);
        }

        // 默认返回原始URL
        return new PlaybackSource { Url = url };
    }

    private async Task<PlaybackSource> ResolveType4Async(Site site, string flag, string url)
    {
        try
        {
            var apiUrl = $"{site.Api}?play={Uri.EscapeDataString(url)}&flag={Uri.EscapeDataString(flag)}";
            var response = await _httpService.GetAsync(apiUrl);

            var json = System.Text.Json.JsonDocument.Parse(response);
            var root = json.RootElement;

            var source = new PlaybackSource();

            if (root.TryGetProperty("url", out var urlProp))
            {
                source.Url = urlProp.GetString();
            }

            if (root.TryGetProperty("header", out var headerProp) &&
                headerProp.ValueKind == System.Text.Json.JsonValueKind.Object)
            {
                foreach (var prop in headerProp.EnumerateObject())
                {
                    source.Headers[prop.Name] = prop.Value.GetString() ?? "";
                }
            }

            return source;
        }
        catch (Exception ex)
        {
            throw new InvalidOperationException($"Failed to resolve Type 4 playback: {ex.Message}", ex);
        }
    }

    private async Task<PlaybackSource> ResolveWithPlayUrlAsync(Site site, string url)
    {
        var playUrl = site.PlayUrl ?? "";

        // json:xxx - JSON 解析器
        if (playUrl.StartsWith("json:", StringComparison.OrdinalIgnoreCase))
        {
            var parserUrl = playUrl.Substring(5);
            return await ResolveJsonParserAsync(parserUrl, url);
        }

        // parse:xxx - 使用指定解析线路（需要配置中的 parsers）
        if (playUrl.StartsWith("parse:", StringComparison.OrdinalIgnoreCase))
        {
            // TODO: 从配置中查找解析器
            throw new NotImplementedException("Parse route resolution is not yet implemented");
        }

        // 其他情况 - 网页嗅探
        return new PlaybackSource
        {
            WebSniffUrl = playUrl + url
        };
    }

    private async Task<PlaybackSource> ResolveJsonParserAsync(string parserUrl, string url)
    {
        try
        {
            var requestUrl = $"{parserUrl}?url={Uri.EscapeDataString(url)}";
            var response = await _httpService.GetAsync(requestUrl);

            var json = System.Text.Json.JsonDocument.Parse(response);
            var root = json.RootElement;

            var source = new PlaybackSource
            {
                ParserName = "JSON Parser"
            };

            if (root.TryGetProperty("url", out var urlProp))
            {
                source.Url = urlProp.GetString();
            }

            if (root.TryGetProperty("header", out var headerProp) &&
                headerProp.ValueKind == System.Text.Json.JsonValueKind.Object)
            {
                foreach (var prop in headerProp.EnumerateObject())
                {
                    source.Headers[prop.Name] = prop.Value.GetString() ?? "";
                }
            }

            // 解析流媒体格式
            if (source.Url != null)
            {
                var ext = Path.GetExtension(source.Url).ToLowerInvariant();
                source.ManifestKind = ext switch
                {
                    ".m3u8" => "HLS",
                    ".mpd" => "DASH",
                    _ => null
                };
            }

            return source;
        }
        catch (Exception ex)
        {
            throw new InvalidOperationException($"Failed to resolve JSON parser: {ex.Message}", ex);
        }
    }

    private bool IsDirectMedia(string url)
    {
        if (string.IsNullOrEmpty(url))
            return false;

        try
        {
            var uri = new Uri(url, UriKind.RelativeOrAbsolute);
            if (!uri.IsAbsoluteUri)
                return false;

            var path = uri.AbsolutePath;
            var ext = Path.GetExtension(path).ToLowerInvariant();

            return ext is ".m3u8" or ".mp4" or ".flv" or ".ts" or ".mpd" or ".avi" or ".mkv" or ".mov";
        }
        catch
        {
            return false;
        }
    }
}

using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;
using PickTV.Core.Services;

namespace PickTV.Network.WatchParty;

/// <summary>
/// 共享订阅源地址的可分享性判定（对齐桌面端 _shareableConfigUrl / Android WatchPartySourceUrls）：
/// 只接受 http(s)、带主机、无凭据、无 fragment、非本机回环地址，且长度受限。
/// </summary>
public static class WatchPartySourceSharing
{
    public const int MaxLength = 4096;

    public static string Normalize(string? value)
    {
        var raw = (value ?? string.Empty).Trim();
        if (raw.Length == 0 || raw.Length > MaxLength)
        {
            return string.Empty;
        }

        if (!Uri.TryCreate(raw, UriKind.Absolute, out var uri) || string.IsNullOrEmpty(uri.Host))
        {
            return string.Empty;
        }

        var scheme = uri.Scheme.ToLowerInvariant();
        if (scheme != Uri.UriSchemeHttp && scheme != Uri.UriSchemeHttps)
        {
            return string.Empty;
        }

        if (uri.UserInfo.Length > 0 || uri.Fragment.Length > 0)
        {
            return string.Empty;
        }

        var host = uri.Host.ToLowerInvariant();
        if (host == "localhost" || host == "::1" || host == "0.0.0.0" || host == "::" || host.StartsWith("127.", StringComparison.Ordinal))
        {
            return string.Empty;
        }

        return raw;
    }

    public static bool IsShareable(string? value) => Normalize(value).Length > 0;
}

public enum WatchPartyMatchStatus
{
    LineMissing,
    EpisodeMissing,
    Matched,
}

public readonly record struct WatchPartyMatch(WatchPartyMatchStatus Status, int LineIndex, int EpisodeIndex);

/// <summary>把房间的 MediaDescriptor 映射到本地详情的线路/剧集（纯函数，便于离线自检）。</summary>
public static class WatchPartyMediaMatcher
{
    public static WatchPartyMatch Match(MediaDescriptor target, IReadOnlyList<PlayLine> lines)
    {
        if (lines == null || lines.Count == 0)
        {
            return new WatchPartyMatch(WatchPartyMatchStatus.LineMissing, -1, -1);
        }

        var lineIndex = FindLine(target.Flag, lines);
        if (lineIndex < 0)
        {
            WatchPartyDiagnostics.Log($"match line missing flag={target.Flag} lines={string.Join("/", lines.Select(l => l.Name))}");
            return new WatchPartyMatch(WatchPartyMatchStatus.LineMissing, -1, -1);
        }

        var episodes = lines[lineIndex].Episodes;
        if (episodes == null || episodes.Count == 0)
        {
            return new WatchPartyMatch(WatchPartyMatchStatus.EpisodeMissing, lineIndex, -1);
        }

        var episodeIndex = FindEpisode(target, episodes);
        WatchPartyDiagnostics.Log(
            $"match flag={target.Flag} ep={target.EpisodeName}#{target.EpisodeIndex} -> line[{lineIndex}]={lines[lineIndex].Name} " +
            $"ep[{episodeIndex}]={episodes[episodeIndex].Name} (count={episodes.Count})");
        return new WatchPartyMatch(WatchPartyMatchStatus.Matched, lineIndex, episodeIndex);
    }

    private static int FindLine(string? flag, IReadOnlyList<PlayLine> lines)
    {
        var target = (flag ?? string.Empty).Trim();
        if (target.Length == 0)
        {
            return 0;
        }

        for (var i = 0; i < lines.Count; i++)
        {
            if (string.Equals((lines[i].Name ?? string.Empty).Trim(), target, StringComparison.OrdinalIgnoreCase))
            {
                return i;
            }
        }

        var normalized = NormalizeName(target);
        if (normalized.Length > 0)
        {
            for (var i = 0; i < lines.Count; i++)
            {
                if (NormalizeName(lines[i].Name ?? string.Empty) == normalized)
                {
                    return i;
                }
            }
        }

        return -1;
    }

    private static int FindEpisode(MediaDescriptor target, IReadOnlyList<Episode> episodes)
    {
        var name = (target.EpisodeName ?? string.Empty).Trim();
        if (name.Length > 0)
        {
            for (var i = 0; i < episodes.Count; i++)
            {
                if (string.Equals((episodes[i].Name ?? string.Empty).Trim(), name, StringComparison.OrdinalIgnoreCase))
                {
                    return i;
                }
            }

            var normalized = NormalizeName(name);
            if (normalized.Length > 0)
            {
                for (var i = 0; i < episodes.Count; i++)
                {
                    if (NormalizeName(episodes[i].Name ?? string.Empty) == normalized)
                    {
                        return i;
                    }
                }
            }

            // 跨端集名常只差格式（第05集 / 第5集 / EP05 / 05）：按第一段数字匹配。
            var number = ExtractEpisodeNumber(name);
            if (number >= 0)
            {
                for (var i = 0; i < episodes.Count; i++)
                {
                    if (ExtractEpisodeNumber(episodes[i].Name ?? string.Empty) == number)
                    {
                        return i;
                    }
                }
            }
        }

        return Math.Clamp(target.EpisodeIndex, 0, episodes.Count - 1);
    }

    private static string NormalizeName(string value)
    {
        var builder = new System.Text.StringBuilder(value.Length);
        foreach (var ch in value)
        {
            if (char.IsLetterOrDigit(ch))
            {
                builder.Append(char.ToLowerInvariant(ch));
            }
        }

        return builder.ToString();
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
}

public sealed record WatchPartyMediaResolution(Site Site, VodItem Detail, PlayLine Line, Episode Episode, bool ImportedSource);

/// <summary>
/// 一起看的订阅源共享与媒体解析：房主侧导出可分享的配置地址；
/// 加入者侧缺站点时导入房主配置，再取详情并按线路/剧集定位（对齐桌面端 _loadRoomMedia）。
/// </summary>
public sealed class WatchPartyMediaResolver
{
    private static readonly JsonSerializerOptions JsonOptions = new() { PropertyNameCaseInsensitive = true };

    private readonly ISourceLoader _sourceLoader;
    private readonly IDatabaseService _database;
    private readonly IVodRepository _repository;
    private readonly ISourceSelectionService _selection;

    public WatchPartyMediaResolver(
        ISourceLoader sourceLoader,
        IDatabaseService database,
        IVodRepository repository,
        ISourceSelectionService selection)
    {
        _sourceLoader = sourceLoader;
        _database = database;
        _repository = repository;
        _selection = selection;
    }

    /// <summary>
    /// 房主侧：构建要共享的订阅源地址（包含房间站点的点播源 + 首个直播源）。
    /// 优先按 <paramref name="media"/>.SiteKey 找到真正拥有该站点的源，避免共享了当前源却缺少该站点。
    /// 没有可分享项时返回 null。
    /// </summary>
    public async Task<SourceBundle?> BuildBundleAsync(MediaDescriptor? media = null)
    {
        var sources = await _database.GetSourcesAsync();
        var vodUrl = string.Empty;

        if (media != null && !string.IsNullOrWhiteSpace(media.SiteKey))
        {
            var owner = sources.FirstOrDefault(s =>
                !string.Equals(s.Type, "iptv", StringComparison.OrdinalIgnoreCase) &&
                ParseSites(s.ConfigJson).Any(site => string.Equals(site.Key, media.SiteKey, StringComparison.OrdinalIgnoreCase)));
            if (owner != null)
            {
                // 找到拥有该站点的源：能分享就分享，不能分享（如本地源）就不要退回错误的其他源。
                vodUrl = WatchPartySourceSharing.Normalize(owner.Url);
            }
        }

        if (vodUrl.Length == 0 && (media == null || string.IsNullOrWhiteSpace(media.SiteKey)))
        {
            try
            {
                var current = await _selection.GetCurrentSourceAsync();
                if (current != null && !string.Equals(current.Type, "iptv", StringComparison.OrdinalIgnoreCase))
                {
                    vodUrl = WatchPartySourceSharing.Normalize(current.Url);
                }
            }
            catch
            {
                // 读取当前源失败则退回按列表挑选。
            }

            if (vodUrl.Length == 0)
            {
                vodUrl = sources
                    .Where(s => s.IsActive && !string.Equals(s.Type, "iptv", StringComparison.OrdinalIgnoreCase))
                    .Select(s => WatchPartySourceSharing.Normalize(s.Url))
                    .FirstOrDefault(u => u.Length > 0) ?? string.Empty;
            }
        }

        var liveUrl = sources
            .Where(s => s.IsActive && string.Equals(s.Type, "iptv", StringComparison.OrdinalIgnoreCase))
            .Select(s => WatchPartySourceSharing.Normalize(s.Url))
            .FirstOrDefault(u => u.Length > 0) ?? string.Empty;

        if (vodUrl.Length == 0 && liveUrl.Length == 0)
        {
            return null;
        }

        return new SourceBundle { VodConfigUrl = vodUrl, LiveConfigUrl = liveUrl };
    }

    /// <summary>加入者侧：解析房间媒体到本地可播放的站点/线路/剧集；缺站点时导入房主共享的点播配置。</summary>
    public async Task<WatchPartyMediaResolution> ResolveAsync(MediaDescriptor media, SourceBundle? bundle, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(media.SiteKey))
        {
            throw new InvalidOperationException("房主没有提供站点信息");
        }

        var site = await FindSiteAsync(media.SiteKey);
        var imported = false;
        if (site == null && bundle != null)
        {
            var url = WatchPartySourceSharing.Normalize(bundle.VodConfigUrl);
            if (url.Length > 0)
            {
                var existing = (await _database.GetSourcesAsync())
                    .FirstOrDefault(s => string.Equals(s.Url, url, StringComparison.OrdinalIgnoreCase));
                if (existing == null)
                {
                    var source = await _sourceLoader.LoadSourceAsync(url, trusted: true);
                    imported = true;
                    site = ParseSites(source.ConfigJson)
                        .FirstOrDefault(s => string.Equals(s.Key, media.SiteKey, StringComparison.OrdinalIgnoreCase));
                }
                else
                {
                    site = ParseSites(existing.ConfigJson)
                        .FirstOrDefault(s => string.Equals(s.Key, media.SiteKey, StringComparison.OrdinalIgnoreCase));

                    // 已订阅同一地址但本地站点清单过期（服务端新增站点）：刷新一次再找。
                    if (site == null)
                    {
                        try
                        {
                            await _sourceLoader.EnsureSourceReadyAsync(existing);
                            var refreshed = await _database.GetSourceByIdAsync(existing.Id);
                            site = ParseSites(refreshed?.ConfigJson ?? existing.ConfigJson)
                                .FirstOrDefault(s => string.Equals(s.Key, media.SiteKey, StringComparison.OrdinalIgnoreCase));
                        }
                        catch
                        {
                            // 刷新失败则维持原有错误提示。
                        }
                    }
                }
            }
        }

        if (bundle != null)
        {
            await EnsureLiveSourceAsync(WatchPartySourceSharing.Normalize(bundle.LiveConfigUrl));
        }

        if (site == null)
        {
            var sharedUrl = WatchPartySourceSharing.Normalize(bundle?.VodConfigUrl);
            throw new InvalidOperationException(sharedUrl.Length > 0
                ? $"已导入房主共享的订阅源，但其中没有站点 {media.SiteKey}（房主共享的可能不是该站点所在的源）"
                : $"本机没有站点 {media.SiteKey}，且房主未共享订阅源（创建房间时需勾选「共享我的订阅源」，且房主该站点所在源须是可分享的 http(s) 地址）");
        }

        var detail = await _repository.GetDetailAsync(site, media.VodId);
        var match = WatchPartyMediaMatcher.Match(media, detail.PlayLines);
        if (match.Status == WatchPartyMatchStatus.LineMissing)
        {
            throw new InvalidOperationException($"详情里找不到线路「{media.Flag}」");
        }

        if (match.Status == WatchPartyMatchStatus.EpisodeMissing)
        {
            throw new InvalidOperationException("目标线路没有剧集");
        }

        var line = detail.PlayLines[match.LineIndex];
        var episode = line.Episodes[match.EpisodeIndex];
        return new WatchPartyMediaResolution(site, detail, line, episode, imported);
    }

    private async Task<Site?> FindSiteAsync(string siteKey)
    {
        var all = new List<Site>();
        foreach (var source in await _database.GetSourcesAsync())
        {
            all.AddRange(ParseSites(source.ConfigJson));
        }

        // 0) 原始 key 精确匹配：安卓端用配置里的原始 key（如 "AppV7 | 大师兄"），
        //    WinUI 把它保存在 Site.RawKey 上，这里优先按它找。
        var exactRaw = all.FirstOrDefault(s =>
            !string.IsNullOrEmpty(s.RawKey) && string.Equals(s.RawKey, siteKey, StringComparison.OrdinalIgnoreCase));
        if (exactRaw != null)
        {
            WatchPartyDiagnostics.Log($"site match rawKey={siteKey} -> {exactRaw.Key}");
            return exactRaw;
        }

        // 1) 归一化后的 key 精确匹配（同为 WinUI 时的正常路径）
        var exact = all.FirstOrDefault(s => string.Equals(s.Key, siteKey, StringComparison.OrdinalIgnoreCase));
        if (exact != null)
        {
            return exact;
        }

        // 2) 安卓端的 siteKey 是「分组 | 站点名」格式（如 "AppV7 | 大师兄"），
        //    WinUI 同站点却是 "nodejs_appv7dashixiong"（名 "师兄┃秒播"）。
        //    按分组过滤候选，再用名字的最长公共子串挑最像的一个。
        var group = siteKey;
        var name = string.Empty;
        var pipe = siteKey.IndexOf('|');
        if (pipe >= 0)
        {
            group = siteKey[..pipe].Trim();
            name = siteKey[(pipe + 1)..].Trim();
        }

        var candidates = group.Length == 0
            ? new List<Site>()
            : all.Where(s => (s.Key ?? string.Empty).Contains(group, StringComparison.OrdinalIgnoreCase)).ToList();

        if (!string.IsNullOrEmpty(name))
        {
            var pool = candidates.Count > 0 ? candidates : all;
            var best = pool
                .Select(site => (Site: site, Score: LongestCommonSubstringLength(site.Name ?? string.Empty, name)))
                .Where(item => item.Score >= 2)
                .OrderByDescending(item => item.Score)
                .ThenByDescending(item => (item.Site.Name ?? string.Empty).Length)
                .FirstOrDefault();
            if (best.Site != null)
            {
                WatchPartyDiagnostics.Log($"site match fuzzy group={group} name={name} -> {best.Site.Key} ({best.Site.Name}) score={best.Score}");
                return best.Site;
            }
        }

        if (candidates.Count == 1)
        {
            WatchPartyDiagnostics.Log($"site match group-only group={group} -> {candidates[0].Key}");
            return candidates[0];
        }

        WatchPartyDiagnostics.Log($"site match failed key={siteKey} candidates={candidates.Count}");
        return null;
    }

    /// <summary>两个字符串的最长公共子串长度（用于跨端站点名模糊匹配）。</summary>
    private static int LongestCommonSubstringLength(string a, string b)
    {
        if (string.IsNullOrEmpty(a) || string.IsNullOrEmpty(b))
        {
            return 0;
        }

        var previous = new int[b.Length + 1];
        var best = 0;
        for (var i = 1; i <= a.Length; i++)
        {
            for (var j = b.Length; j >= 1; j--)
            {
                previous[j] = a[i - 1] == b[j - 1] ? previous[j - 1] + 1 : 0;
                if (previous[j] > best)
                {
                    best = previous[j];
                }
            }
        }

        return best;
    }

    private async Task EnsureLiveSourceAsync(string liveUrl)
    {
        if (liveUrl.Length == 0)
        {
            return;
        }

        var sources = await _database.GetSourcesAsync();
        if (sources.Any(s => string.Equals(s.Url, liveUrl, StringComparison.OrdinalIgnoreCase)))
        {
            return;
        }

        await _database.AddSourceAsync(new MediaSource
        {
            Name = "一起看共享直播源",
            Url = liveUrl,
            Type = "iptv",
            IsActive = true,
            CreatedAt = DateTime.UtcNow,
        });
    }

    private static List<Site> ParseSites(string? configJson)
    {
        if (string.IsNullOrWhiteSpace(configJson))
        {
            return new List<Site>();
        }

        try
        {
            var config = JsonSerializer.Deserialize<VodConfig>(configJson, JsonOptions);
            return config?.Sites ?? new List<Site>();
        }
        catch
        {
            return new List<Site>();
        }
    }
}

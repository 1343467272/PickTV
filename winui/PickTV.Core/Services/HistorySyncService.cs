using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 与安卓端「局域网历史同步」互通的业务层（对齐 SyncDialog + Action.onSync + HistorySyncPolicy）。
/// </summary>
public interface IHistorySyncService
{
    /// <summary>本机在 LAN 上对外暴露的地址（由 HistorySyncServer 启动后回填）。</summary>
    string EndpointBaseUrl { get; set; }

    /// <summary>本机 Device JSON（GET /device 返回给安卓扫描）。</summary>
    HistorySyncDevice BuildLocalDevice();

    /// <summary>当前源对应的安卓 Config JSON。</summary>
    Task<HistorySyncConfig> BuildLocalConfigAsync(CancellationToken ct = default);

    /// <summary>本机历史（已按同步策略去重，等价安卓 History.prepareSync()）。</summary>
    Task<List<HistorySyncItem>> BuildTargetsAsync(CancellationToken ct = default);

    /// <summary>把远端历史合并进本机。</summary>
    Task<HistorySyncResult> MergeAsync(IEnumerable<HistorySyncItem> incoming, CancellationToken ct = default);

    /// <summary>处理安卓发来的 <c>/action?do=sync</c> 请求（被动同步；由安卓端主动发起）。</summary>
    Task<HistorySyncResult> HandleIncomingAsync(IReadOnlyDictionary<string, string> form, string? mode, bool force, CancellationToken ct = default);

    /// <summary>把对端历史里的站点标识映射到本机当前源里的站点（投屏接收用）。</summary>
    Task<Site?> ResolveLocalSiteAsync(HistorySyncItem item, CancellationToken ct = default);
}

public sealed class HistorySyncService : IHistorySyncService
{
    /// <summary>诊断钩子：由宿主把日志接到文件（HistorySyncServer.Log）。</summary>
    public static Action<string>? Trace { get; set; }

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNameCaseInsensitive = true,
        DefaultIgnoreCondition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull
    };

    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(20) };

    private readonly IDatabaseService _databaseService;
    private readonly ISourceSelectionService _sourceSelection;
    private string? _deviceId;

    public HistorySyncService(IDatabaseService databaseService, ISourceSelectionService sourceSelection)
    {
        _databaseService = databaseService;
        _sourceSelection = sourceSelection;
    }

    public string EndpointBaseUrl { get; set; } = string.Empty;

    public HistorySyncDevice BuildLocalDevice() => new()
    {
        Uuid = DeviceId,
        Name = Environment.MachineName,
        Ip = string.IsNullOrWhiteSpace(EndpointBaseUrl) ? string.Empty : EndpointBaseUrl,
        Type = 0,
        Time = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
    };

    public async Task<HistorySyncConfig> BuildLocalConfigAsync(CancellationToken ct = default)
    {
        var source = await _sourceSelection.GetCurrentSourceAsync();
        return new HistorySyncConfig
        {
            Id = 0,
            Type = 0,
            Url = source?.Url ?? string.Empty,
            Name = source?.Name ?? string.Empty,
            Time = source?.LastSyncedAt is { } last
                ? new DateTimeOffset(DateTime.SpecifyKind(last, DateTimeKind.Utc)).ToUnixTimeMilliseconds()
                : DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        };
    }

    public async Task<List<HistorySyncItem>> BuildTargetsAsync(CancellationToken ct = default)
    {
        // 只上传本机「当前选中订阅源」的历史。
        var configUrl = await GetCurrentSourceUrlAsync();
        var local = await _databaseService.GetPlaybackHistoriesAsync(configUrl);
        return Reconcile(local.Select(ToItem).ToList());
    }

    public Task<HistorySyncResult> MergeAsync(IEnumerable<HistorySyncItem> incoming, CancellationToken ct = default)
        => MergeAsync(incoming, null, ct);

    public async Task<HistorySyncResult> MergeAsync(IEnumerable<HistorySyncItem> incoming, string? configUrl, CancellationToken ct = default)
    {
        var currentUrl = await GetCurrentSourceUrlAsync();
        if (!ConfigMatches(currentUrl, configUrl))
    {
            return new HistorySyncResult(0, 0, 0, true);
        }

        var remote = (incoming ?? Array.Empty<HistorySyncItem>())
            .Where(item => item != null && !string.IsNullOrWhiteSpace(item.Key))
            .ToList();
        if (remote.Count == 0)
        {
            return new HistorySyncResult(0, 0, 0);
        }

        var local = await _databaseService.GetPlaybackHistoriesAsync(currentUrl);
        var localByKey = new Dictionary<string, PlaybackHistory>(StringComparer.Ordinal);
        var localByIdentity = new Dictionary<string, PlaybackHistory>(StringComparer.Ordinal);
        foreach (var h in local)
        {
            var item = ToItem(h);
            localByKey[HistorySyncPolicy.NormalizeKey(item.Key)] = h;
            localByIdentity.TryAdd(HistorySyncPolicy.Identity(item.VodName, item.Key), h);
        }

        var localSites = await GetLocalSitesAsync();
        var sourceName = (await _sourceSelection.GetCurrentSourceAsync())?.Name ?? string.Empty;
        Trace?.Invoke($"  localsites({localSites.Count})");

        var imported = 0;
        var updated = 0;
        var skipped = 0;
        foreach (var item in remote)
        {
            var existing = FindLocal(item, localByKey, localByIdentity);
            if (existing != null)
            {
                var localItem = ToItem(existing);
                if (!HistorySyncPolicy.PreferCandidate(item.CreateTime, item.Position, item.Key,
                        localItem.CreateTime, localItem.Position, localItem.Key))
                {
                    skipped++;
                    Trace?.Invoke($"  skip(local-newer) key={item.Key} src={item.SourceKey} name={item.VodName} remoteT={item.CreateTime} localT={localItem.CreateTime}");
                    continue;
        }

                // 只同步进度与集数：线路、封面、标题等本机字段保持不变。
                ToModel(item, existing, sourceName, currentUrl);
                await _databaseService.SavePlaybackHistoryAsync(existing);
                updated++;
                Trace?.Invoke($"  update key={item.Key} name={item.VodName}");
            }
            else
            {
                // 手机端的站点 key 与本机命名体系不同：宽松匹配到本机站点后再导入，
                // 并写入本机站点的 key/name，保证这条历史在本机能点开播放。
                var site = ResolveLocalSite(item, localSites);
                if (site == null)
                {
                    skipped++;
                    Trace?.Invoke($"  skip(no-site) key={item.Key} site={DescribeSite(item)} name={item.VodName}");
                }
                else
                {
                    var model = ToModel(item, null, site.Name, currentUrl);
                    model.SourceId = site.Key;
                    // 与播放侧保持同一种主键（站点+vodId），否则同步导入后再播放会多出一条重复历史。
                    if (!string.IsNullOrWhiteSpace(model.MediaId))
                    {
                        model.Id = $"{site.Key}_{model.MediaId}";
                    }

                    await _databaseService.SavePlaybackHistoryAsync(model);
                    imported++;
                    Trace?.Invoke($"  import key={item.Key} name={item.VodName} -> site={site.Key}/{site.Name}");
                }
            }
        }

        return new HistorySyncResult(imported, updated, skipped);
    }

    /// <summary>先按 key（含用 sourceKey 还原后的 key）匹配，再按规范化片名匹配本机记录。</summary>
    private static PlaybackHistory? FindLocal(HistorySyncItem item, Dictionary<string, PlaybackHistory> byKey, Dictionary<string, PlaybackHistory> byIdentity)
        {
        if (byKey.TryGetValue(HistorySyncPolicy.NormalizeKey(item.Key), out var local))
        {
            return local;
        }

        if (!string.IsNullOrWhiteSpace(item.SourceKey) && HistorySyncPolicy.ParseKey(item.Key) is { } parts)
        {
            var key = HistorySyncPolicy.NormalizeKey(item.SourceKey + HistorySyncPolicy.Separator + parts.VodId);
            if (byKey.TryGetValue(key, out local))
            {
                return local;
            }
        }

        var identity = HistorySyncPolicy.Identity(item.VodName, item.Key);
        return byIdentity.TryGetValue(identity, out var byName) ? byName : null;
    }

    public async Task<Site?> ResolveLocalSiteAsync(HistorySyncItem item, CancellationToken ct = default)
    {
        var sites = await GetLocalSitesAsync();
        return ResolveLocalSite(item, sites);
    }

    private async Task<List<Site>> GetLocalSitesAsync()
    {
        try
        {
            return await _sourceSelection.GetCurrentSitesAsync() ?? new List<Site>();
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"[HistorySync] 读取本机站点失败: {ex.Message}");
            return new List<Site>();
        }
    }

    // 手机端与本机的站点标识命名体系不同（手机 key 可能是 "AppV7 | 蒙太奇"，
    // 本机 Node 源是 key="nodejs_appv7mengtaiqi" / name="太奇┃秒播"），
    // 因此按「去常见前缀 + 归一化 + 最长公共子串」做宽松匹配。
    private static readonly string[] SiteTokenPrefixes = { "nodejs", "csp", "appv7", "appv", "wex", "wx", "json" };

    private static string NormalizeSiteToken(string? value)
    {
        if (string.IsNullOrWhiteSpace(value))
        {
            return string.Empty;
        }

        var builder = new System.Text.StringBuilder(value.Length);
        foreach (var ch in value.Trim().ToLowerInvariant())
        {
            if (char.IsLetterOrDigit(ch) || ch >= '\u2e80')
            {
                builder.Append(ch);
            }
        }

        return builder.ToString();
    }

    private static string StripSiteTokenPrefix(string value)
    {
        foreach (var prefix in SiteTokenPrefixes)
        {
            if (value.Length > prefix.Length && value.StartsWith(prefix, StringComparison.Ordinal))
            {
                return value[prefix.Length..];
            }
        }

        return value;
    }

    private static int LongestCommonSubstringLength(string a, string b)
    {
        if (a.Length == 0 || b.Length == 0)
        {
            return 0;
        }

        var previous = new int[b.Length + 1];
        var best = 0;
        for (var i = 1; i <= a.Length; i++)
        {
            var current = new int[b.Length + 1];
            for (var j = 1; j <= b.Length; j++)
            {
                if (a[i - 1] == b[j - 1])
                {
                    current[j] = previous[j - 1] + 1;
                    if (current[j] > best)
                    {
                        best = current[j];
                    }
                }
            }

            previous = current;
        }

        return best;
    }

    private static bool IsMostlyCjk(string value) => value.Any(ch => ch >= '\u2e80');

    private static string DescribeSite(HistorySyncItem item) =>
        string.Join("|", new[] { item.SourceKey, item.SiteKey, HistorySyncPolicy.ParseKey(item.Key)?.SiteKey }
            .Where(v => !string.IsNullOrWhiteSpace(v)));

    /// <summary>把对端历史里的站点标识映射到本机站点（null 表示本机没有这个站点）。</summary>
    private static Site? ResolveLocalSite(HistorySyncItem item, List<Site> sites)
    {
        var candidates = new[] { item.SourceKey, item.SiteKey, HistorySyncPolicy.ParseKey(item.Key)?.SiteKey }
            .Where(v => !string.IsNullOrWhiteSpace(v))
            .Select(v => NormalizeSiteToken(v))
            .Where(v => v.Length > 0)
            .Distinct(StringComparer.Ordinal)
            .ToList();
        if (candidates.Count == 0 || sites.Count == 0)
        {
            return null;
        }

        Site? best = null;
        var bestScore = 0;
        foreach (var site in sites)
        {
            var tokens = new[]
            {
                StripSiteTokenPrefix(NormalizeSiteToken(StripNodePrefix(site.Key))),
                NormalizeSiteToken(site.Name)
            };

            foreach (var token in tokens)
            {
                if (token.Length == 0)
                {
                    continue;
                }

                foreach (var candidate in candidates)
                {
                    int score;
                    if (string.Equals(candidate, token, StringComparison.Ordinal))
                    {
                        score = 1000;
                    }
                    else if (candidate.Contains(token, StringComparison.Ordinal) || token.Contains(candidate, StringComparison.Ordinal))
                    {
                        score = 400 + Math.Min(candidate.Length, token.Length);
                    }
                    else
                    {
                        var lcs = LongestCommonSubstringLength(candidate, token);
                        var threshold = IsMostlyCjk(candidate) || IsMostlyCjk(token) ? 2 : 4;
                        score = lcs >= threshold ? 100 + lcs : 0;
                    }

                    if (score > bestScore)
                    {
                        bestScore = score;
                        best = site;
                    }
                }
            }
        }

        return bestScore >= 100 ? best : null;
    }

    /// <summary>去掉 WinUI Node 源自己加的 <c>nodejs_</c> 前缀，对齐安卓配置里的原始站点 key。</summary>
    private static string StripNodePrefix(string? key)
    {
        var value = (key ?? string.Empty).Trim();
        const string prefix = "nodejs_";
        return value.StartsWith(prefix, StringComparison.OrdinalIgnoreCase) ? value[prefix.Length..] : value;
    }

    public async Task<HistorySyncResult> HandleIncomingAsync(IReadOnlyDictionary<string, string> form, string? mode, bool force, CancellationToken ct = default)
    {
        // 只同步「当前选中配置源」的历史：对方配置与本机当前源不同则整体跳过（不回推、不合并）。
        string? configUrl = null;
        if (form.TryGetValue("config", out var configJson) && !string.IsNullOrWhiteSpace(configJson))
        {
            try
            {
                configUrl = JsonSerializer.Deserialize<HistorySyncConfig>(configJson, JsonOptions)?.Url;
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine($"[HistorySync] 解析 config 失败: {ex.Message}");
            }
        }

        if (!ConfigMatches(await GetCurrentSourceUrlAsync(), configUrl))
        {
            System.Diagnostics.Debug.WriteLine("[HistorySync] 两端当前订阅源不同，跳过本次历史同步");
            return new HistorySyncResult(0, 0, 0, true);
        }

        var result = new HistorySyncResult(0, 0, 0);

        // 对齐安卓 Action.onSync + mobile SyncDialog.cast_mode（[双向, 上传, 下载] → mode 0/1/2）：
        //   mode 0「双向」= 合并对端目标 + 回推本机历史；
        //   mode 1「上传」(手机→本机) = 只合并；长按会带 force=true，先清空本机该源历史再合并；
        //   mode 2「下载」(本机→手机) = 只回推，不合并。
        var shouldMerge = mode == "0" || mode == "1";
        if (shouldMerge && form.TryGetValue("targets", out var targetsJson) && !string.IsNullOrWhiteSpace(targetsJson))
        {
            try
            {
                if (force)
                {
                    Trace?.Invoke("  force=true: 先清空本机该配置源历史再合并");
                    await _databaseService.ClearPlaybackHistoriesAsync(configUrl);
                }

                var targets = JsonSerializer.Deserialize<List<HistorySyncItem>>(targetsJson, JsonOptions) ?? new();
                result = await MergeAsync(targets, configUrl, ct);
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine($"[HistorySync] 解析 targets 失败: {ex.Message}");
            }
        }

        // mode 0/2 时把本机历史回推给发起方；回推不带 device，避免无限往返。
        var echo = mode == "0" || mode == "2";
        if (echo && form.TryGetValue("device", out var deviceJson) && !string.IsNullOrWhiteSpace(deviceJson))
        {
            try
            {
                var device = JsonSerializer.Deserialize<HistorySyncDevice>(deviceJson, JsonOptions);
                if (!string.IsNullOrWhiteSpace(device?.Ip))
                {
                    var pushTargets = await BuildTargetsAsync(ct);
                    var push = new Dictionary<string, string>
                    {
                        ["config"] = JsonSerializer.Serialize(await BuildLocalConfigAsync(ct), JsonOptions),
                        ["targets"] = JsonSerializer.Serialize(pushTargets, JsonOptions)
                    };
                    Trace?.Invoke($"  echo -> {device.Ip} targets={pushTargets.Count}");
                    await PostAsync(device!.Ip!, 0, false, push, CancellationToken.None);
                    Trace?.Invoke("  echo done");
                }
            }
            catch (Exception ex)
            {
                Trace?.Invoke("  echo ERROR " + ex.Message);
                System.Diagnostics.Debug.WriteLine($"[HistorySync] 回推历史失败: {ex.Message}");
            }
        }

        return result;
    }

    private async Task PostAsync(string baseUrl, int mode, bool force, Dictionary<string, string> form, CancellationToken ct)
    {
        var url = baseUrl.TrimEnd('/') + $"/action?do=sync&mode={mode}&type=history" + (force ? "&force=true" : string.Empty);
        using var content = new FormUrlEncodedContent(form);
        using var response = await Http.PostAsync(url, content, ct).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
    }

    private static List<HistorySyncItem> Reconcile(List<HistorySyncItem> items)
    {
        var identityWinners = new Dictionary<string, HistorySyncItem>();
        foreach (var item in items)
        {
            var identity = HistorySyncPolicy.Identity(item.VodName, item.Key);
            if (!identityWinners.TryGetValue(identity, out var current)
                || HistorySyncPolicy.PreferCandidate(item.CreateTime, item.Position, item.Key,
                    current.CreateTime, current.Position, current.Key))
            {
                identityWinners[identity] = item;
            }
        }

        var keyWinners = new Dictionary<string, HistorySyncItem>();
        foreach (var item in identityWinners.Values)
        {
            var key = HistorySyncPolicy.NormalizeKey(item.Key);
            if (!keyWinners.TryGetValue(key, out var current)
                || HistorySyncPolicy.PreferCandidate(item.CreateTime, item.Position, item.Key,
                    current.CreateTime, current.Position, current.Key))
            {
                keyWinners[key] = item;
            }
        }

        return keyWinners.Values.ToList();
    }

    private async Task<string?> GetCurrentSourceUrlAsync()
    {
        var source = await _sourceSelection.GetCurrentSourceAsync();
        return source?.Url;
    }

    private static bool ConfigMatches(string? currentUrl, string? incomingUrl)
    {
        // 两端都必须明确给出「当前订阅源」，且 URL 规范化后一致，才允许同步。
        if (string.IsNullOrWhiteSpace(currentUrl) || string.IsNullOrWhiteSpace(incomingUrl))
        {
            return false;
        }

        return string.Equals(NormalizeUrl(currentUrl), NormalizeUrl(incomingUrl), StringComparison.OrdinalIgnoreCase);
    }

    private static string NormalizeUrl(string? url) => (url ?? string.Empty).Trim().TrimEnd('/');

    private string DeviceId
    {
        get
        {
            if (!string.IsNullOrEmpty(_deviceId))
            {
                return _deviceId!;
            }

            // 基于机器名生成稳定标识：不能在 UI 线程上同步等待数据库。
            var bytes = System.Security.Cryptography.SHA1.HashData(
                System.Text.Encoding.UTF8.GetBytes("picktv-winui-" + Environment.MachineName));
            _deviceId = Convert.ToHexString(bytes).ToLowerInvariant();
            return _deviceId;
        }
    }

    public static string GetLocalIp()
    {
        // 首选路由表：连一个外网地址（不发包）让系统挑出真正出网的网卡，
        // 避免选到 WSL/Hyper-V/VPN 的虚拟网卡（否则安卓会在错误网段扫描、也连不上本机）。
        try
        {
            using var socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            socket.Connect("8.8.8.8", 65530);
            if (socket.LocalEndPoint is IPEndPoint endpoint && !IPAddress.IsLoopback(endpoint.Address))
            {
                return endpoint.Address.ToString();
            }
        }
        catch
        {
            // 离线或路由不可用，退回到按网关/类型打分。
        }

        try
        {
            var candidates = new List<(int Score, string Ip)>();
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up || ni.NetworkInterfaceType == NetworkInterfaceType.Loopback)
                {
                    continue;
                }

                var properties = ni.GetIPProperties();
                var hasGateway = properties.GatewayAddresses.Any(g =>
                    g.Address != null && !g.Address.Equals(IPAddress.Any) && !g.Address.Equals(IPAddress.IPv6Any));
                var virtualAdapter = IsVirtualAdapter(ni);
                foreach (var address in properties.UnicastAddresses)
                {
                    if (address.Address.AddressFamily != AddressFamily.InterNetwork || IPAddress.IsLoopback(address.Address))
                    {
                        continue;
                    }

                    var score = 0;
                    if (hasGateway)
                    {
                        score += 10;
                    }

                    if (!virtualAdapter)
                    {
                        score += 5;
                    }

                    if (ni.NetworkInterfaceType is NetworkInterfaceType.Ethernet or NetworkInterfaceType.Wireless80211)
                    {
                        score += 3;
                    }

                    candidates.Add((score, address.Address.ToString()));
                }
            }

            if (candidates.Count > 0)
            {
                return candidates.OrderByDescending(c => c.Score).First().Ip;
            }
        }
        catch
        {
            // 忽略，回退到本机回环。
        }

        return "127.0.0.1";
    }

    private static bool IsVirtualAdapter(NetworkInterface ni)
    {
        var text = ((ni.Name ?? string.Empty) + " " + (ni.Description ?? string.Empty)).ToLowerInvariant();
        string[] markers =
        {
            "virtual", "vethernet", "hyper-v", "wsl", "vmware", "virtualbox", "vbox",
            "loopback", "tap", "tun", "vpn", "docker", "npcap", "radmin", "zerotier", "tailscale"
        };
        return markers.Any(marker => text.Contains(marker));
    }

    public static HistorySyncItem ToItem(PlaybackHistory history)
    {
        // 对齐安卓：去掉 WinUI Node 源自己加的 nodejs_ 前缀，再作为原始站点 key 同步。
        var sourceId = StripNodePrefix(string.IsNullOrWhiteSpace(history.SourceId) ? "winui" : history.SourceId!);
        var mediaId = string.IsNullOrWhiteSpace(history.MediaId) ? history.Id : history.MediaId!;
        return new HistorySyncItem
        {
            Key = sourceId + HistorySyncPolicy.Separator + mediaId + HistorySyncPolicy.Separator + "0",
            VodName = history.Title,
            VodPic = history.Poster,
            VodFlag = history.LineName,
            VodRemarks = history.EpisodeName,
            EpisodeUrl = history.EpisodeIndex >= 0 ? "ep:" + history.EpisodeIndex : history.EpisodeName,
            CreateTime = ToUnixMs(history.LastPlayedAt),
            Position = (long)Math.Max(0, history.Position),
            Duration = (long)Math.Max(0, history.Duration),
            Speed = (float)(history.Speed <= 0 ? 1.0 : history.Speed),
            Cid = 0,
            SiteKey = sourceId,
            SourceKey = sourceId
        };
    }

    private static PlaybackHistory ToModel(HistorySyncItem item, PlaybackHistory? existing, string sourceName, string? configUrl)
    {
        if (existing != null)
        {
            // 只同步进度与集数：线路、封面、标题、片源名等本机字段保持不变。
            existing.ConfigUrl = configUrl ?? existing.ConfigUrl;
            existing.Position = item.Position;
            existing.Duration = item.Duration;
            existing.Speed = item.Speed <= 0 ? 1.0 : item.Speed;
            existing.LastPlayedAt = FromUnixMs(item.CreateTime);
            if (!string.IsNullOrWhiteSpace(item.VodRemarks))
            {
                existing.EpisodeName = item.VodRemarks;
            }

            var mergedIndex = ParseEpisodeIndex(item.EpisodeUrl);
            if (mergedIndex.HasValue)
    {
                existing.EpisodeIndex = mergedIndex.Value;
            }

            return existing;
        }

        var parts = HistorySyncPolicy.ParseKey(item.Key);
        return new PlaybackHistory
        {
            Id = Guid.NewGuid().ToString("N"),
            ConfigUrl = configUrl,
            MediaId = parts?.VodId ?? string.Empty,
            SourceId = string.IsNullOrWhiteSpace(item.SiteKey) ? parts?.SiteKey ?? string.Empty : item.SiteKey!,
            Title = string.IsNullOrWhiteSpace(item.VodName) ? "未知影片" : item.VodName!,
            Poster = item.VodPic,
            LineName = item.VodFlag,
            EpisodeName = item.VodRemarks,
            EpisodeIndex = ParseEpisodeIndex(item.EpisodeUrl) ?? -1,
            Position = item.Position,
            Duration = item.Duration,
            Speed = item.Speed <= 0 ? 1.0 : item.Speed,
            LastPlayedAt = FromUnixMs(item.CreateTime),
            MediaType = "vod",
            SourceName = sourceName
        };
    }

    private static int? ParseEpisodeIndex(string? episodeUrl)
    {
        if (string.IsNullOrWhiteSpace(episodeUrl) || !episodeUrl.StartsWith("ep:", StringComparison.OrdinalIgnoreCase))
        {
            return null;
        }

        return int.TryParse(episodeUrl[3..], out var index) ? index : null;
    }

    private static long ToUnixMs(DateTime value)
    {
        if (value == default)
        {
            return 0;
        }

        var utc = value.Kind == DateTimeKind.Utc ? value : DateTime.SpecifyKind(value, DateTimeKind.Utc);
        return new DateTimeOffset(utc).ToUnixTimeMilliseconds();
    }

    private static DateTime FromUnixMs(long value)
    {
        if (value <= 0)
        {
            return DateTime.UtcNow;
        }

        return DateTimeOffset.FromUnixTimeMilliseconds(value).UtcDateTime;
    }
}

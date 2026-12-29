using System.Linq;
using System.Text.Json;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

public interface ISourceLoader
{
    Task<MediaSource> LoadSourceAsync(string url, bool trusted = false);
    Task<MediaSource> LoadSourceWithCredentialsAsync(string url, string username, string password, bool trusted = false);
    Task SyncSourceAsync(MediaSource source);
    /// <summary>打开软件时确保当前源立即可用（Node 源拉起宿主并刷新 /config；其它源无操作）。</summary>
    Task EnsureSourceReadyAsync(MediaSource source, CancellationToken ct = default);
    bool IsNodeSource(string url);
}

public class SourceLoader : ISourceLoader
{
    private static readonly JsonSerializerOptions ConfigJsonOptions = new()
    {
        PropertyNameCaseInsensitive = true
    };

    private readonly IConfigParser _configParser;
    private readonly IDatabaseService _databaseService;
    private readonly INodeSourceManager _nodeSourceManager;
    private readonly ICatVodSpiderHost? _catVodHost;

    public SourceLoader(
        IConfigParser configParser,
        IDatabaseService databaseService,
        INodeSourceManager nodeSourceManager,
        ICatVodSpiderHost? catVodHost = null)
    {
        _configParser = configParser;
        _databaseService = databaseService;
        _nodeSourceManager = nodeSourceManager;
        _catVodHost = catVodHost;
    }

    public bool IsNodeSource(string url)
    {
        return _nodeSourceManager.Supports(url);
    }

    public async Task<MediaSource> LoadSourceAsync(string url, bool trusted = false)
    {
        // Node 点播源（.js.md5）：由 NodeSourceManager 负责下载脚本并拉起宿主。
        if (IsNodeSource(url))
        {
            return await LoadNodeSourceAsync(url, trusted);
        }

        // 其他源：解析 URL 以提取凭据。
        var address = SourceAddress.Parse(url);

        return await LoadSourceWithCredentialsAsync(
            address.CleanUrl,
            address.Username,
            address.Password,
            trusted);
    }

    public async Task<MediaSource> LoadSourceWithCredentialsAsync(
        string url,
        string username,
        string password,
        bool trusted = false)
    {
        if (IsNodeSource(url))
        {
            return await LoadNodeSourceAsync(url, trusted);
        }

        VodConfig config;
        try
        {
            config = await _configParser.ParseConfigAsync(url, username, password);
        }
        catch (Exception ex)
        {
            // 本地强类型解析失败（如 site.ext 格式特殊）时，退回 CatVod 蜘蛛宿主解析（其用宽松 JSON）。
            var fallbackSites = await TryLoadCatVodSubscriptionAsync(url);
            if (fallbackSites is { Count: > 0 })
            {
                config = new VodConfig { Sites = fallbackSites };
            }
            else
            {
                throw new InvalidOperationException($"Failed to load config from {url}: {ex.Message}", ex);
            }
        }

        config = await NormalizeCatVodConfigAsync(url, config);

        var source = new MediaSource
        {
            Name = ExtractSourceName(config, url),
            Url = url,
            Type = DetermineSourceType(url),
            ConfigJson = JsonSerializer.Serialize(config),
            IsActive = true, // 默认激活，用户可以手动停用
            LastSyncedAt = DateTime.UtcNow,
            CreatedAt = DateTime.UtcNow
        };

        var sourceId = await _databaseService.AddSourceAsync(source);
        source.Id = sourceId;

        return source;
    }

    /// <summary>
    /// 导入 CatVod Node 点播源：下载/校验脚本 → 启动宿主 → 读取 /config → 归一化为 VodConfig。
    /// </summary>
    private async Task<MediaSource> LoadNodeSourceAsync(string url, bool trusted)
    {
        var address = SourceAddress.Parse(url);

        VodConfig config;
        try
        {
            config = await _nodeSourceManager.ImportAsync(url, trusted);
        }
        catch (NodeSourceException)
        {
            throw;
        }
        catch (Exception ex)
        {
            throw new InvalidOperationException(
                $"Failed to load Node.js source from {address.CleanUrl}: {ex.Message}",
                ex);
        }

        var source = new MediaSource
        {
            Name = ExtractNodeSourceName(config, address.CleanUrl),
            Url = address.CleanUrl,
            Type = "node",
            ConfigJson = JsonSerializer.Serialize(config),
            IsActive = true, // 默认激活，与普通源行为一致
            LastSyncedAt = DateTime.UtcNow,
            CreatedAt = DateTime.UtcNow
        };

        var sourceId = await _databaseService.AddSourceAsync(source);
        source.Id = sourceId;

        return source;
    }

    private async Task<List<Site>?> TryLoadCatVodSubscriptionAsync(string url)
    {
        if (_catVodHost == null)
        {
            return null;
        }

        try
        {
            var sites = await _catVodHost.LoadSubscriptionAsync(url, force: false);
            return sites.Count > 0 ? sites : null;
        }
        catch
        {
            return null;
        }
    }

    /// <summary>
    /// CatVod/TVBox 订阅（含 spider 字段、csp_* 站点，或 erxiao/douer 专用引擎的源）交给 9980 蜘蛛宿主：
    /// 宿主会拉起 cat_spider_server.js / douer_spider_server.js，并返回带 apiBase 的站点。
    /// </summary>
    private async Task<VodConfig> NormalizeCatVodConfigAsync(string url, VodConfig config)
    {
        if (_catVodHost == null)
        {
            return config;
        }

        if (!NeedsCatVodHost(url, config))
        {
            return config;
        }

        try
        {
            var sites = await _catVodHost.LoadSubscriptionAsync(url, force: false);
            if (sites.Count > 0)
            {
                // 宿主会把 "AppV7 | 大师兄" 归一化成 "nodejs_appv7dashixiong"；
                // 这里把原始 key 附回去，供一起看与安卓端对齐。
                AttachRawKeys(config.Sites, sites);
                config.Sites = sites;
            }
        }
        catch
        {
            // 蜘蛛宿主不可用时回退到本地解析结果。
        }

        return config;
    }

    /// <summary>把原始配置里的站点 key 按名字归一化后附着到宿主站点上。</summary>
    private static void AttachRawKeys(List<Site>? rawSites, List<Site> hostSites)
    {
        if (rawSites == null || rawSites.Count == 0)
        {
            return;
        }

        foreach (var host in hostSites)
        {
            if (!string.IsNullOrEmpty(host.RawKey) || string.IsNullOrEmpty(host.Name))
            {
                continue;
            }

            var target = NormalizeSiteName(host.Name);
            var match = rawSites.FirstOrDefault(raw =>
                !string.IsNullOrEmpty(raw.Name) && NormalizeSiteName(raw.Name) == target);
            if (match != null)
            {
                host.RawKey = match.Key;
            }
        }
    }

    /// <summary>刷新站点清单时保留已有的原始 key（否则会把一起看依赖的 key 冲掉）。</summary>
    private static void PreserveRawKeys(List<Site>? oldSites, List<Site> hostSites)
    {
        if (oldSites == null || oldSites.Count == 0)
        {
            return;
        }

        var map = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var site in oldSites)
        {
            if (!string.IsNullOrEmpty(site.RawKey))
            {
                map[site.Key] = site.RawKey;
            }
        }

        foreach (var host in hostSites)
        {
            if (string.IsNullOrEmpty(host.RawKey) && map.TryGetValue(host.Key, out var raw))
            {
                host.RawKey = raw;
            }
        }
    }

    /// <summary>站点名归一化：只保留字母/数字，去掉 emoji、竖线、空格等。</summary>
    private static string NormalizeSiteName(string? name)
    {
        if (string.IsNullOrEmpty(name))
        {
            return string.Empty;
        }

        var builder = new System.Text.StringBuilder(name.Length);
        foreach (var ch in name)
        {
            if (char.IsLetterOrDigit(ch))
            {
                builder.Append(ch);
            }
        }

        return builder.ToString();
    }

    /// <summary>
    /// 启动时确保当前源立即可用。
    /// - Node 源：拉起 Node 宿主并重读 /config；
    /// - CatVod/Erxiao 型 JSON 源：必须先让 9980 网关拉起 9988 引擎并拿到站点，
    ///   否则首次进入首页的目录请求会撞上引擎冷启动，报“由于目标计算机积极拒绝”；
    /// - 其它 JSON 源无需预热。
    /// </summary>
    public async Task EnsureSourceReadyAsync(MediaSource source, CancellationToken ct = default)
    {
        if (source == null || string.IsNullOrEmpty(source.Url))
        {
            return;
        }

        if (source.Type == "node")
        {
            var manifest = ResolveNodeManifest(source);
            var nodeConfig = await _nodeSourceManager.EnsureRunningAsync(manifest, ct).ConfigureAwait(false);

            // 用宿主最新的 /config 覆盖本地站点清单，服务端更新后本地不再停留在旧站点。
            if (nodeConfig?.Sites is { Count: > 0 })
            {
                source.ConfigJson = JsonSerializer.Serialize(nodeConfig);
                var name = ExtractNodeSourceName(nodeConfig, manifest);
                if (!string.IsNullOrWhiteSpace(name))
                {
                    source.Name = name;
                }

                await _databaseService.UpdateSourceAsync(source).ConfigureAwait(false);
            }

            return;
        }

        if (_catVodHost == null)
        {
            return;
        }

        var config = ParseConfig(source.ConfigJson);
        if (!NeedsCatVodHost(source.Url, config ?? new VodConfig()))
        {
            return;
        }

        try
        {
            var sites = await _catVodHost.LoadSubscriptionAsync(source.Url, force: false).ConfigureAwait(false);
            if (sites.Count > 0)
            {
                var merged = config ?? new VodConfig();

                // 旧配置可能还没有 RawKey：本地再解析一次原始配置补上（一起看跨端与安卓对齐需要）。
                try
                {
                    var raw = await _configParser.ParseConfigAsync(source.Url, string.Empty, string.Empty).ConfigureAwait(false);
                    AttachRawKeys(raw.Sites, sites);
                }
                catch
                {
                    // 补不上就算了，保留已有 RawKey。
                }

                PreserveRawKeys(merged.Sites, sites);
                merged.Sites = sites;
                source.ConfigJson = JsonSerializer.Serialize(merged);
                await _databaseService.UpdateSourceAsync(source).ConfigureAwait(false);
            }
        }
        catch
        {
            // 网关/引擎暂时起不来时不阻断启动；首页仍会给出错误并可重试。
        }
    }

    private static VodConfig? ParseConfig(string? json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            return null;
        }

        try
        {
            return JsonSerializer.Deserialize<VodConfig>(json, ConfigJsonOptions);
        }
        catch
        {
            return null;
        }
    }

    /// <summary>该源是否需要 9980 网关（CatVod/Erxiao 引擎）才能用。</summary>
    private static bool NeedsCatVodHost(string url, VodConfig? config)
    {
        if (url.Contains("erxiao", StringComparison.OrdinalIgnoreCase)
            || url.Contains("douer", StringComparison.OrdinalIgnoreCase))
        {
            return true;
        }

        if (config == null)
        {
            return false;
        }

        // 反序列化可能把 sites 还原成 null，这里必须按空集合处理。
        return !string.IsNullOrEmpty(config.Spider)
            || (config.Sites ?? new List<Site>())
                .Any(s => (s.Api ?? string.Empty).StartsWith("csp_", StringComparison.OrdinalIgnoreCase));
    }

    public async Task SyncSourceAsync(MediaSource source)
    {
        if (string.IsNullOrEmpty(source.Url))
            throw new InvalidOperationException("Source URL is empty");

        // Node.js 源：强制检查脚本更新、重启宿主、重读 /config。
        if (source.Type == "node")
        {
            var manifest = ResolveNodeManifest(source);
            var nodeConfig = await _nodeSourceManager.CheckForUpdateAsync(manifest);

            source.ConfigJson = JsonSerializer.Serialize(nodeConfig);
            source.Name = ExtractNodeSourceName(nodeConfig, manifest);
            source.LastSyncedAt = DateTime.UtcNow;

            await _databaseService.UpdateSourceAsync(source);
            return;
        }

        // 重新下载配置
        var address = SourceAddress.Parse(source.Url);
        VodConfig config;
        try
        {
            config = await _configParser.ParseConfigAsync(
                address.CleanUrl,
                address.Username,
                address.Password);
        }
        catch
        {
            var fallbackSites = await TryLoadCatVodSubscriptionAsync(source.Url);
            if (fallbackSites is not { Count: > 0 })
            {
                throw;
            }
            config = new VodConfig { Sites = fallbackSites };
        }

        config = await NormalizeCatVodConfigAsync(source.Url, config);

        // 更新配置
        source.ConfigJson = JsonSerializer.Serialize(config);
        source.Name = ExtractSourceName(config, source.Url);
        source.LastSyncedAt = DateTime.UtcNow;

        await _databaseService.UpdateSourceAsync(source);
    }

    private static string ResolveNodeManifest(MediaSource source)
    {
        if (!string.IsNullOrEmpty(source.ConfigJson))
        {
            try
            {
                var config = JsonSerializer.Deserialize<VodConfig>(source.ConfigJson, ConfigJsonOptions);
                var manifest = config?.Sites?
                    .FirstOrDefault(site => !string.IsNullOrWhiteSpace(site.NodeManifest))?
                    .NodeManifest;

                if (!string.IsNullOrWhiteSpace(manifest))
                {
                    return manifest!;
                }
            }
            catch
            {
                // 回退到 source.Url。
            }
        }

        return source.Url;
    }

    private static string ExtractNodeSourceName(VodConfig config, string manifest)
    {
        var sites = config.Sites ?? new List<Site>();
        var firstSite = sites.FirstOrDefault(site => !string.IsNullOrWhiteSpace(site.Name));
        if (firstSite != null)
        {
            return sites.Count > 1
                ? $"{firstSite.Name} 等 {sites.Count} 个站点"
                : firstSite.Name;
        }

        try
        {
            return new Uri(manifest).Host;
        }
        catch
        {
            return "Node 点播源";
        }
    }

    private string ExtractSourceName(VodConfig config, string url)
    {
        // 优先使用配置中的名称
        if (!string.IsNullOrEmpty(config.Notice))
        {
            // 公告中可能包含源名称
            var lines = config.Notice.Split('\n', StringSplitOptions.RemoveEmptyEntries);
            if (lines.Length > 0)
            {
                var firstLine = lines[0].Trim();
                if (firstLine.Length > 0 && firstLine.Length < 50)
                    return firstLine;
            }
        }

        // 使用第一个站点的名称
        if (config.Sites.Count > 0)
        {
            var firstSite = config.Sites[0];
            if (!string.IsNullOrEmpty(firstSite.Name))
                return $"{firstSite.Name} 等 {config.Sites.Count} 个站点";
        }

        // 从 URL 提取域名
        try
        {
            var uri = new Uri(url);
            return uri.Host;
        }
        catch
        {
            return "未命名配置源";
        }
    }

    private string DetermineSourceType(string url)
    {
        if (url.EndsWith(".js.md5", StringComparison.OrdinalIgnoreCase))
            return "node";

        if (url.EndsWith(".json", StringComparison.OrdinalIgnoreCase))
            return "json";

        return "unknown";
    }
}

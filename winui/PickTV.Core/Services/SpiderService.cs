using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.Json;
using System.Threading.Tasks;
using System.Xml.Linq;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// Spider（Type 3）调用适配层。
/// WinUI 端只支持 CatVod Node 点播源：站点 Api 形如 node://local/spider/&lt;key&gt;/3，
/// 由 INodeSourceManager 拉起宿主并转发 /spider/&lt;key&gt;/&lt;method&gt; 调用。
/// </summary>
public class SpiderService : ISpiderService
{
    private const string LocalPrefix = "node://local";
    private const int MaxRetries = 2;
    private const int RetryDelayMs = 400;

    private readonly INodeSourceManager _nodeSourceManager;
    private readonly INodeRuntimeService _nodeRuntime;
    private readonly ICatVodSpiderHost? _catVodHost;

    public bool IsServerRunning => _nodeSourceManager.IsRunning;

    public event EventHandler<SpiderServiceEventArgs>? ServiceStarted;
    public event EventHandler<SpiderServiceEventArgs>? ServiceStopped;
    public event EventHandler<SpiderServiceErrorEventArgs>? ServiceError;

    public SpiderService(INodeSourceManager nodeSourceManager, INodeRuntimeService nodeRuntime, ICatVodSpiderHost? catVodHost = null)
    {
        _nodeSourceManager = nodeSourceManager;
        _nodeRuntime = nodeRuntime;
        _catVodHost = catVodHost;

        _nodeSourceManager.StatusChanged += OnNodeStatusChanged;
    }

    public async Task InitializeAsync()
    {
        var isRuntimeAvailable = await _nodeRuntime.EnsureRuntimeAsync().ConfigureAwait(false);
        if (!isRuntimeAvailable)
        {
            throw new InvalidOperationException("未找到可用的 Node.js 运行时（Assets\\nodejs\\node.exe）");
        }
    }

    /// <summary>
    /// Node 宿主按需在首次访问站点时启动，这里仅确保运行时可用。
    /// </summary>
    public async Task StartServerAsync()
    {
        await InitializeAsync().ConfigureAwait(false);
        ServiceStarted?.Invoke(this, new SpiderServiceEventArgs { Message = "Node 运行时已就绪（宿主按需启动）" });
    }

    public async Task StopServerAsync()
    {
        await _nodeSourceManager.StopAsync().ConfigureAwait(false);
        ServiceStopped?.Invoke(this, new SpiderServiceEventArgs { Message = "Node 点播宿主已停止" });
    }

    public async Task RestartServerAsync()
    {
        await _nodeSourceManager.StopAsync().ConfigureAwait(false);
        await InitializeAsync().ConfigureAwait(false);
    }

    public Task<string> LoadSiteSpiderAsync(Site site)
    {
        // Node 源没有“脚本 id”，返回 /spider/<key>/3 路径本身，供诊断使用。
        return Task.FromResult(RequireNodePath(site));
    }

    public Task<VodCatalogPage> GetHomeContentAsync(Site site)
    {
        return ExecuteWithRetryAsync(async () =>
        {
            LogSpiderOperation("GetHomeContent", site.Key);
            var body = "{\"filter\":true}";
            var json = await CallAsync(site, "home", body).ConfigureAwait(false);
            var catalog = ParseCatalog(json);

            // CatVod/TVBox 协议：home 只负责返回分类（class/filters），首页影片列表来自 homeVod。
            // 只调 home 会让「短剧|小马」这类 home 没有 list 的站点首页整页空白，表现成
            // “打不开该站点的视频”。对齐安卓 SiteApi.homeContent：home + homeVod，homeVod
            // 有列表时用它覆盖 home 的空列表。
            if (catalog.Items.Count == 0)
            {
                try
                {
                    var homeVodJson = await CallAsync(site, "homeVod", "{}").ConfigureAwait(false);
                    var homeVod = ParseCatalog(homeVodJson);
                    if (homeVod.Items.Count > 0)
                    {
                        catalog.Items = homeVod.Items;
                    }
                }
                catch (Exception ex)
                {
                    // 未实现 homeVod（404/405）的站点忽略即可；home 返回的分类仍然可用。
                    System.Diagnostics.Debug.WriteLine($"[Spider] homeVod 不可用（{site.Key}）: {ex.Message}");
                }
            }

            return catalog;
        }, $"获取首页内容 ({site.Name})");
    }

    public Task<VodCatalogPage> GetCategoryContentAsync(
        Site site,
        string categoryId,
        int page,
        IReadOnlyDictionary<string, string>? extend = null)
    {
        return ExecuteWithRetryAsync(async () =>
        {
            LogSpiderOperation("GetCategoryContent", site.Key, $"分类: {categoryId}, 页码: {page}");
            var body = JsonSerializer.Serialize(new
            {
                id = categoryId ?? string.Empty,
                page,
                filter = true,
                extend = extend ?? new Dictionary<string, string>()
            });
            var json = await CallAsync(site, "category", body).ConfigureAwait(false);
            return ParseCatalog(json);
        }, $"获取分类内容 ({site.Name})");
    }

    public Task<VodDetail> GetDetailAsync(Site site, string vodId)
    {
        return ExecuteWithRetryAsync(async () =>
        {
            LogSpiderOperation("GetDetail", site.Key, $"影片ID: {vodId}");
            var body = JsonSerializer.Serialize(new { id = vodId ?? string.Empty });
            var json = await CallAsync(site, "detail", body).ConfigureAwait(false);
            return ParseDetail(json);
        }, $"获取详情 ({site.Name})");
    }

    public Task<VodSearchResult> SearchAsync(Site site, string keyword, int page)
    {
        return ExecuteWithRetryAsync(async () =>
        {
            LogSpiderOperation("Search", site.Key, $"关键词: {keyword}, 页码: {page}");
            var body = JsonSerializer.Serialize(new
            {
                key = keyword ?? string.Empty,
                quick = site.QuickSearch == 1,
                page
            });
            var json = await CallAsync(site, "search", body).ConfigureAwait(false);
            return ParseSearch(json);
        }, $"搜索 ({site.Name})");
    }

    public async Task<PlayUrlResult> GetPlayUrlAsync(Site site, string flag, string playUrl)
    {
        LogSpiderOperation("GetPlayUrl", site.Key, $"线路: {flag}");

        var body = JsonSerializer.Serialize(new
        {
            flag = flag ?? string.Empty,
            id = playUrl ?? string.Empty,
            flags = Array.Empty<string>()
        });

        // 直接调用蜘蛛的 /play 拿「直链 + 防盗链 header」，对齐 AinanPlayer 的 FetchPlayUrlAsync。
        // 旧实现走 9980 /play/redirect 让播放器跟 302：302 只会传递 Location，蜘蛛返回的
        // header（Referer/UA/Cookie）被丢掉，于是需要防盗链头的非网盘直链站点全部 403 播不了。
        var response = await CallAsync(site, "play", body).ConfigureAwait(false);
        var result = ParsePlayResult(response);

        // 蜘蛛没给出可播地址时回退到原始剧集地址（不少采集/秒播站点本身就是直链 m3u8/mp4）。
        // 网盘分享链接（夸克/UC/阿里/百度/115）交给播放器毫无意义，留给上层提示“需要网盘登录授权”。
        if (string.IsNullOrEmpty(result.Url)
            && !string.IsNullOrEmpty(playUrl)
            && (playUrl.StartsWith("http://", StringComparison.OrdinalIgnoreCase)
                || playUrl.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
            && !IsNetdiskShareUrl(playUrl))
        {
            result.Url = playUrl;
            result.ParsedUrl = playUrl;
        }

        return result;
    }

    /// <summary>
    /// 取走 Spider 引擎 messageToDart(openInternalWebview) 排队的网页地址。
    /// CatVod 引擎的“配置|中心”站点没有播放线路，Engine 通过该回调请求宿主打开 /website。
    /// </summary>
    public async Task<string?> TakePendingWebViewUrlAsync()
    {
        if (_catVodHost == null)
        {
            return null;
        }

        string? url = null;
        var messages = await _catVodHost.DrainMessagesAsync().ConfigureAwait(false);
        foreach (var message in messages)
        {
            if (string.Equals(message.Action, "openInternalWebview", StringComparison.OrdinalIgnoreCase)
                && !string.IsNullOrWhiteSpace(message.Url))
            {
                url ??= message.Url;
            }
        }

        return url;
    }

    #region 站点校验

    private static bool IsNodeSite(Site site) =>
        site.Api.StartsWith(LocalPrefix, StringComparison.OrdinalIgnoreCase);

    private static bool IsCatVodSite(Site site) =>
        !IsNodeSite(site)
        && (!string.IsNullOrEmpty(site.ApiBase)
            || (site.Api ?? string.Empty).StartsWith("csp_", StringComparison.OrdinalIgnoreCase));

    /// <summary>Node 点播源走 NodeSourceManager；CatVod csp_* 站点走 9980/9988 蜘蛛宿主。</summary>
    private async Task<string> CallAsync(Site site, string method, string body)
    {
        if (IsCatVodSite(site))
        {
            if (_catVodHost == null)
            {
                throw new NotSupportedException("该 Type 3 站点需要 CatVod 蜘蛛运行时（Assets\\spider），但宿主未注册。");
            }

            return await _catVodHost.SpiderCallAsync(site, method, body).ConfigureAwait(false);
        }

        return await _nodeSourceManager
            .SpiderCallAsync(RequireManifest(site), RequireNodePath(site), method, body, site.Ext)
            .ConfigureAwait(false);
    }

    private static string RequireNodePath(Site site)
    {
        if (!IsNodeSite(site))
        {
            throw new NotSupportedException(
                "该 Type 3 站点不是 Node 点播源。请通过配置源页面添加以 .js.md5 结尾的 Node 点播源。");
        }

        return site.Api;
    }

    private static string RequireManifest(Site site)
    {
        if (string.IsNullOrWhiteSpace(site.NodeManifest))
        {
            throw new NodeSourceException("配置", $"站点 {site.Name} 缺少 nodeManifest（请重新同步配置源）");
        }

        return site.NodeManifest!;
    }

    #endregion

    #region 响应解析

    private static VodCatalogPage ParseCatalog(string payload)
    {
        var text = (payload ?? string.Empty).Trim();
        if (text.Length == 0)
        {
            return new VodCatalogPage();
        }

        if (text.StartsWith("<", StringComparison.Ordinal))
        {
            return ParseXmlCatalog(text);
        }

        using var doc = JsonDocument.Parse(text);
        var root = doc.RootElement;

        if (root.ValueKind == JsonValueKind.Array)
        {
            var listOnly = new VodCatalogPage();
            foreach (var element in root.EnumerateArray())
            {
                var item = ParseVodItem(element);
                if (item != null)
                {
                    listOnly.Items.Add(item);
                }
            }

            return listOnly;
        }

        if (root.ValueKind != JsonValueKind.Object)
        {
            throw new InvalidOperationException("Invalid VOD catalog response");
        }

        var catalog = new VodCatalogPage
        {
            Page = ReadInt(root, "page", 1),
            PageCount = ReadInt(root, "pagecount", 1),
            Limit = ReadInt(root, "limit", 20),
            Total = ReadInt(root, "total", 0),
            TotalCount = ReadInt(root, "total", 0)
        };

        if (root.TryGetProperty("class", out var classes) && classes.ValueKind == JsonValueKind.Array)
        {
            foreach (var element in classes.EnumerateArray())
            {
                catalog.Categories.Add(new VodCategory
                {
                    Id = ReadString(element, "type_id"),
                    Name = ReadString(element, "type_name")
                });
            }
        }

        // 分类筛选项：filters: { type_id: [ { key, name, init, value: [ { n, v } ] } ] }
        if (root.TryGetProperty("filters", out var filters) && filters.ValueKind == JsonValueKind.Object)
        {
            foreach (var categoryEntry in filters.EnumerateObject())
            {
                if (categoryEntry.Value.ValueKind != JsonValueKind.Array)
                {
                    continue;
                }

                var categoryFilters = new List<VodFilter>();
                foreach (var filterElement in categoryEntry.Value.EnumerateArray())
                {
                    if (filterElement.ValueKind != JsonValueKind.Object)
                    {
                        continue;
                    }

                    var filter = new VodFilter
                    {
                        Key = ReadString(filterElement, "key"),
                        Name = ReadString(filterElement, "name"),
                        Init = ReadString(filterElement, "init")
                    };

                    if (filterElement.TryGetProperty("value", out var values) && values.ValueKind == JsonValueKind.Array)
                    {
                        foreach (var valueElement in values.EnumerateArray())
                        {
                            filter.Values.Add(new VodFilterValue
                            {
                                Name = ReadString(valueElement, "n"),
                                Value = ReadString(valueElement, "v")
                            });
                        }
                    }

                    if (!string.IsNullOrEmpty(filter.Key))
                    {
                        categoryFilters.Add(filter);
                    }
                }

                catalog.Filters[categoryEntry.Name] = categoryFilters;
            }
        }

        if (TryGetList(root, out var list))
        {
            foreach (var element in list.EnumerateArray())
            {
                var item = ParseVodItem(element);
                if (item != null)
                {
                    catalog.Items.Add(item);
                }
            }
        }

        if (catalog.Categories.Count == 0 && catalog.Items.Count > 0)
        {
            catalog.Categories.Add(new VodCategory { Id = string.Empty, Name = "全部" });
        }

        return catalog;
    }

    private static VodSearchResult ParseSearch(string payload)
    {
        var catalog = ParseCatalog(payload);
        return new VodSearchResult
        {
            Items = catalog.Items,
            Page = catalog.Page,
            PageCount = catalog.PageCount,
            Limit = catalog.Limit,
            Total = catalog.Total
        };
    }

    private static VodDetail ParseDetail(string payload)
    {
        var text = (payload ?? string.Empty).Trim();
        if (text.Length == 0)
        {
            throw new InvalidOperationException("VOD detail not found");
        }

        if (text.StartsWith("<", StringComparison.Ordinal))
        {
            return ParseXmlDetail(text);
        }

        using var doc = JsonDocument.Parse(text);
        var root = doc.RootElement;

        JsonElement item;
        if (root.ValueKind == JsonValueKind.Array)
        {
            var enumerator = root.EnumerateArray();
            if (!enumerator.MoveNext())
            {
                throw new InvalidOperationException("VOD detail not found");
            }

            item = enumerator.Current;
        }
        else if (root.ValueKind == JsonValueKind.Object && TryGetList(root, out var list))
        {
            var enumerator = list.EnumerateArray();
            if (!enumerator.MoveNext())
            {
                throw new InvalidOperationException("VOD detail not found");
            }

            item = enumerator.Current;
        }
        else if (root.ValueKind == JsonValueKind.Object)
        {
            item = root;
        }
        else
        {
            throw new InvalidOperationException("Invalid VOD detail response");
        }

        return new VodDetail
        {
            Id = ReadString(item, "vod_id"),
            Name = ReadString(item, "vod_name"),
            Picture = ReadString(item, "vod_pic"),
            Type = ReadString(item, "type_name"),
            Year = ReadString(item, "vod_year"),
            Area = ReadString(item, "vod_area"),
            Director = ReadString(item, "vod_director"),
            Actor = ReadString(item, "vod_actor"),
            Description = ReadString(item, "vod_content"),
            Remarks = ReadString(item, "vod_remarks"),
            PlayFrom = NormalizeCatVodSeparators(ReadString(item, "vod_play_from")),
            PlayUrl = NormalizeCatVodSeparators(ReadString(item, "vod_play_url"))
        };
    }

    private static VodItem? ParseVodItem(JsonElement element)
    {
        if (element.ValueKind == JsonValueKind.String)
        {
            // 少数源会把列表项编码成 JSON 字符串。
            try
            {
                using var nested = JsonDocument.Parse(element.GetString() ?? string.Empty);
                return ParseVodItem(nested.RootElement);
            }
            catch
            {
                return null;
            }
        }

        if (element.ValueKind != JsonValueKind.Object)
        {
            return null;
        }

        var item = new VodItem
        {
            Id = ReadString(element, "vod_id"),
            Name = ReadString(element, "vod_name"),
            Picture = ReadString(element, "vod_pic"),
            Remarks = ReadString(element, "vod_remarks"),
            Content = ReadString(element, "vod_content"),
            Year = ReadString(element, "vod_year"),
            Area = ReadString(element, "vod_area"),
            Actor = ReadString(element, "vod_actor"),
            Director = ReadString(element, "vod_director"),
            Type = ReadString(element, "type_name"),
            Lang = ReadString(element, "vod_lang"),
            Tag = ReadString(element, "vod_tag")
        };

        if (string.IsNullOrEmpty(item.Id) && string.IsNullOrEmpty(item.Name))
        {
            return null;
        }

        return item;
    }

    private static PlayUrlResult ParsePlayResult(string payload)
    {
        var text = (payload ?? string.Empty).Trim();
        var result = new PlayUrlResult();

        if (text.Length == 0)
        {
            return result;
        }

        if (text.StartsWith("{", StringComparison.Ordinal))
        {
            using var doc = JsonDocument.Parse(text);
            var root = doc.RootElement;

            if (root.TryGetProperty("url", out var url))
            {
                // url 可能是字符串，也可能是 [候选…] / { name: url }（对齐 AinanPlayer 的 ExtractRealStreamUrl）。
                result.Url = ExtractStreamUrl(url);
            }

            // 网盘/直链蜘蛛会返回 header（Referer/User-Agent/Cookie），必须原样透传给 mpv。
            result.Headers = ReadPlayHeaders(root);

            if (root.TryGetProperty("parse", out var parse))
            {
                result.Type = parse.ValueKind switch
                {
                    JsonValueKind.String => parse.GetString() ?? string.Empty,
                    JsonValueKind.Number => parse.GetRawText(),
                    JsonValueKind.True => "1",
                    JsonValueKind.False => "0",
                    _ => string.Empty
                };
            }

            if (root.TryGetProperty("extra", out var extra))
            {
                result.Extra = extra.Clone();
            }

            if (string.IsNullOrEmpty(result.Url))
            {
                // 有的源直接返回 { "id": "http..." } 之类结构。
                foreach (var property in root.EnumerateObject())
                {
                    if (property.Value.ValueKind == JsonValueKind.String)
                    {
                        var candidate = property.Value.GetString() ?? string.Empty;
                        if (candidate.StartsWith("http", StringComparison.OrdinalIgnoreCase))
                        {
                            result.Url = candidate;
                            break;
                        }
                    }
                }
            }
        }
        else if (text.StartsWith("\"", StringComparison.Ordinal))
        {
            try
            {
                result.Url = JsonSerializer.Deserialize<string>(text) ?? string.Empty;
            }
            catch
            {
                result.Url = text.Trim('"');
            }
        }
        else
        {
            result.Url = text;
        }

        // PlaybackResolver 会把 ParsedUrl 当作最终播放地址，这里保持与 Url 一致。
        result.ParsedUrl = result.Url;
        return result;
    }

    /// <summary>url 可能是字符串 / 数组 / 对象，按 AinanPlayer 的 ExtractRealStreamUrl 取真实流地址。</summary>
    private static string ExtractStreamUrl(JsonElement url)
    {
        if (url.ValueKind == JsonValueKind.String)
        {
            return (url.GetString() ?? string.Empty).Trim();
        }

        if (url.ValueKind == JsonValueKind.Array)
        {
            var candidates = url.EnumerateArray()
                .Where(element => element.ValueKind == JsonValueKind.String)
                .Select(element => (element.GetString() ?? string.Empty).Trim())
                .Where(value => value.Length > 0)
                .ToList();

            var http = candidates.FirstOrDefault(IsHttpStream);
            if (http != null)
            {
                return http;
            }

            // TVBox 约定：数组第 0 项常是标签，第 1 项才是地址。
            if (candidates.Count > 1)
            {
                return candidates[1];
            }

            return candidates.Count > 0 ? candidates[^1] : string.Empty;
        }

        if (url.ValueKind == JsonValueKind.Object)
        {
            var values = url.EnumerateObject()
                .Select(property => property.Value.ValueKind == JsonValueKind.String
                    ? (property.Value.GetString() ?? string.Empty).Trim()
                    : string.Empty)
                .Where(value => value.Length > 0)
                .ToList();

            return values.FirstOrDefault(IsHttpStream) ?? (values.Count > 0 ? values[0] : string.Empty);
        }

        return url.ToString().Trim();
    }

    /// <summary>网盘分享链接（不是可直接播放的流地址）。</summary>
    private static bool IsNetdiskShareUrl(string value)
    {
        if (string.IsNullOrEmpty(value))
        {
            return false;
        }

        return value.Contains("pan.quark.cn", StringComparison.OrdinalIgnoreCase)
            || value.Contains("pan.uc.cn", StringComparison.OrdinalIgnoreCase)
            || value.Contains("alipan.com", StringComparison.OrdinalIgnoreCase)
            || value.Contains("aliyundrive.com", StringComparison.OrdinalIgnoreCase)
            || value.Contains("115.com/s/", StringComparison.OrdinalIgnoreCase)
            || value.Contains("pan.baidu.com", StringComparison.OrdinalIgnoreCase)
            || value.Contains("drive.uc.cn", StringComparison.OrdinalIgnoreCase);
    }

    private static bool IsHttpStream(string value) =>
        value.StartsWith("http://", StringComparison.OrdinalIgnoreCase)
        || value.StartsWith("https://", StringComparison.OrdinalIgnoreCase)
        || value.Contains(".m3u8", StringComparison.OrdinalIgnoreCase)
        || value.Contains(".mp4", StringComparison.OrdinalIgnoreCase);

    /// <summary>读取蜘蛛 play 响应里的 header；兼容对象与「JSON 字符串」两种形态。</summary>
    private static Dictionary<string, string>? ReadPlayHeaders(JsonElement root)
    {
        if (!root.TryGetProperty("header", out var header) && !root.TryGetProperty("headers", out header))
        {
            return null;
        }

        if (header.ValueKind == JsonValueKind.Object)
        {
            return ToHeaderDictionary(header);
        }

        if (header.ValueKind == JsonValueKind.String)
        {
            var raw = header.GetString();
            if (string.IsNullOrWhiteSpace(raw))
            {
                return null;
            }

            try
            {
                using var nested = JsonDocument.Parse(raw);
                if (nested.RootElement.ValueKind == JsonValueKind.Object)
                {
                    return ToHeaderDictionary(nested.RootElement);
                }
            }
            catch
            {
                // header 不是合法 JSON 时忽略，播放器仍可用默认请求头。
            }
        }

        return null;
    }

    private static Dictionary<string, string>? ToHeaderDictionary(JsonElement headerObject)
    {
        var dictionary = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var property in headerObject.EnumerateObject())
        {
            var value = property.Value.ValueKind == JsonValueKind.String
                ? property.Value.GetString()
                : property.Value.ToString();

            if (!string.IsNullOrWhiteSpace(value))
            {
                dictionary[property.Name] = value!;
            }
        }

        return dictionary.Count > 0 ? dictionary : null;
    }

    private static bool TryGetList(JsonElement root, out JsonElement list)
    {
        foreach (var key in new[] { "list", "data", "result" })
        {
            if (root.TryGetProperty(key, out var value) && value.ValueKind == JsonValueKind.Array)
            {
                list = value;
                return true;
            }
        }

        list = default;
        return false;
    }

    private static string ReadString(JsonElement element, string property)
    {
        if (element.ValueKind == JsonValueKind.Object
            && element.TryGetProperty(property, out var value))
        {
            if (value.ValueKind == JsonValueKind.String)
            {
                return (value.GetString() ?? string.Empty).Trim();
            }

            if (value.ValueKind == JsonValueKind.Number)
            {
                return value.GetRawText();
            }
        }

        return string.Empty;
    }

    private static int ReadInt(JsonElement element, string property, int fallback)
    {
        if (element.ValueKind == JsonValueKind.Object && element.TryGetProperty(property, out var value))
        {
            if (value.ValueKind == JsonValueKind.Number && value.TryGetInt32(out var number))
            {
                return number;
            }

            if (value.ValueKind == JsonValueKind.String && int.TryParse(value.GetString(), out var parsed))
            {
                return parsed;
            }
        }

        return fallback;
    }

    /// <summary>归一化全角分隔符（与 Android normalizeCatVodPlayback 对齐）。</summary>
    private static string NormalizeCatVodSeparators(string value)
    {
        if (string.IsNullOrEmpty(value))
        {
            return value ?? string.Empty;
        }

        return value
            .Replace('＆', '&')
            .Replace('＝', '=')
            .Replace('＄', '$')
            .Replace('＃', '#');
    }

    #endregion

    #region XML 回退

    private static VodCatalogPage ParseXmlCatalog(string xml)
    {
        var doc = XDocument.Parse(xml);
        var catalog = new VodCatalogPage();

        var classNode = doc.Descendants("class").FirstOrDefault();
        if (classNode != null)
        {
            foreach (var node in classNode.Elements("ty"))
            {
                catalog.Categories.Add(new VodCategory
                {
                    Id = node.Attribute("id")?.Value ?? string.Empty,
                    Name = node.Value
                });
            }
        }

        foreach (var node in doc.Descendants("video"))
        {
            var item = ParseXmlVodItem(node);
            if (item != null)
            {
                catalog.Items.Add(item);
            }
        }

        var pageNode = doc.Descendants("page").FirstOrDefault();
        catalog.Page = int.TryParse(pageNode?.Value, out var page) ? page : 1;

        var pageCountNode = doc.Descendants("pagecount").FirstOrDefault();
        catalog.PageCount = int.TryParse(pageCountNode?.Value, out var pageCount) ? pageCount : 1;

        if (catalog.Categories.Count == 0 && catalog.Items.Count > 0)
        {
            catalog.Categories.Add(new VodCategory { Id = string.Empty, Name = "全部" });
        }

        return catalog;
    }

    private static VodDetail ParseXmlDetail(string xml)
    {
        var doc = XDocument.Parse(xml);
        var node = doc.Descendants("video").FirstOrDefault();
        if (node == null)
        {
            throw new InvalidOperationException("VOD detail not found");
        }

        var detail = new VodDetail
        {
            Id = node.Element("id")?.Value ?? string.Empty,
            Name = node.Element("name")?.Value ?? string.Empty,
            Picture = node.Element("pic")?.Value ?? string.Empty,
            Remarks = node.Element("note")?.Value ?? string.Empty,
            Description = node.Element("des")?.Value ?? string.Empty,
            Year = node.Element("year")?.Value ?? string.Empty,
            Area = node.Element("area")?.Value ?? string.Empty,
            Actor = node.Element("actor")?.Value ?? string.Empty,
            Director = node.Element("director")?.Value ?? string.Empty,
            Type = node.Element("type")?.Value ?? string.Empty
        };

        var dlNode = node.Element("dl");
        if (dlNode != null)
        {
            var flags = new List<string>();
            var urls = new List<string>();

            foreach (var dd in dlNode.Elements("dd"))
            {
                flags.Add(dd.Attribute("flag")?.Value ?? "默认");
                urls.Add(dd.Value);
            }

            detail.PlayFrom = NormalizeCatVodSeparators(string.Join("$$$", flags));
            detail.PlayUrl = NormalizeCatVodSeparators(string.Join("$$$", urls));
        }

        return detail;
    }

    private static VodItem? ParseXmlVodItem(XElement node)
    {
        var item = new VodItem
        {
            Id = node.Element("id")?.Value ?? string.Empty,
            Name = node.Element("name")?.Value ?? string.Empty,
            Picture = node.Element("pic")?.Value ?? string.Empty,
            Remarks = node.Element("note")?.Value ?? string.Empty,
            Content = node.Element("des")?.Value ?? string.Empty,
            Year = node.Element("year")?.Value ?? string.Empty,
            Area = node.Element("area")?.Value ?? string.Empty,
            Actor = node.Element("actor")?.Value ?? string.Empty,
            Director = node.Element("director")?.Value ?? string.Empty,
            Type = node.Element("type")?.Value ?? string.Empty,
            Lang = node.Element("lang")?.Value ?? string.Empty
        };

        if (string.IsNullOrEmpty(item.Id) && string.IsNullOrEmpty(item.Name))
        {
            return null;
        }

        return item;
    }

    #endregion

    #region 执行与日志

    private void OnNodeStatusChanged(object? sender, NodeSourceStatus status)
    {
        if (status.State == NodeSourceState.Failed && !string.IsNullOrEmpty(status.Error))
        {
            ServiceError?.Invoke(this, new SpiderServiceErrorEventArgs
            {
                ErrorMessage = status.Error
            });
        }
    }

    /// <summary>
    /// 执行操作；失败且宿主不可用时重启一次再重试，避免无谓的多次等待。
    /// </summary>
    private async Task<T> ExecuteWithRetryAsync<T>(Func<Task<T>> operation, string operationName)
    {
        Exception? lastException = null;

        for (var attempt = 0; attempt < MaxRetries; attempt++)
        {
            try
            {
                return await operation().ConfigureAwait(false);
            }
            catch (Exception ex)
            {
                lastException = ex;
                System.Diagnostics.Debug.WriteLine($"{operationName} 失败 (尝试 {attempt + 1}/{MaxRetries}): {ex.Message}");

                if (attempt < MaxRetries - 1)
                {
                    await Task.Delay(RetryDelayMs * (attempt + 1)).ConfigureAwait(false);
                }
            }
        }

        throw new InvalidOperationException(
            $"{operationName} 失败：{lastException?.Message}",
            lastException);
    }

    private static void LogSpiderOperation(string operation, string siteKey, string details = "")
    {
        var message = $"[Spider] {operation} - 站点: {siteKey}";
        if (!string.IsNullOrEmpty(details))
        {
            message += $" - {details}";
        }

        System.Diagnostics.Debug.WriteLine(message);
    }

    #endregion
}

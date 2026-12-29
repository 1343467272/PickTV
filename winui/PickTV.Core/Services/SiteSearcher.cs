using PickTV.Core.Models;
using PickTV.Core.Services;
using System.Text.Json;
using System.Xml.Linq;

namespace PickTV.Core.Services;

public interface ISiteSearcher
{
    Task<List<MediaItem>> SearchSiteAsync(Site site, string keyword, int sourceId);
    Task<List<MediaItem>> SearchAllActiveSitesAsync(string keyword);
    Task<List<MediaItem>> QuickSearchAsync(string keyword, int maxResults = 20);
}

public class SiteSearcher : ISiteSearcher
{
    private readonly IHttpService _httpService;
    private readonly IDatabaseService _databaseService;
    private readonly ISourceSelectionService _sourceSelection;

    public SiteSearcher(
        IHttpService httpService,
        IDatabaseService databaseService,
        ISourceSelectionService sourceSelection)
    {
        _httpService = httpService;
        _databaseService = databaseService;
        _sourceSelection = sourceSelection;
    }

    public async Task<List<MediaItem>> SearchAllActiveSitesAsync(string keyword)
    {
        var results = new List<MediaItem>();

        // 只搜索「当前订阅源」的站点（多源拍平后搜索会命中上百个站点）
        var current = await _sourceSelection.GetCurrentSourceAsync();
        if (current == null)
        {
            return results;
        }

        var sites = await _sourceSelection.GetCurrentSitesAsync();

        var searchTasks = sites
            .Where(s => s.Searchable > 0 && s.Hide == 0)
            .Select(site => SearchSiteAsync(site, keyword, current.Id));

        var siteResults = await Task.WhenAll(searchTasks);

        foreach (var siteResult in siteResults)
        {
            results.AddRange(siteResult);
        }

        return results;
    }

    public async Task<List<MediaItem>> QuickSearchAsync(string keyword, int maxResults = 20)
    {
        var results = new List<MediaItem>();

        var current = await _sourceSelection.GetCurrentSourceAsync();
        if (current == null)
        {
            return results;
        }

        var sites = await _sourceSelection.GetCurrentSitesAsync();

        // 只搜索标记为快速搜索的站点
        var quickSearchSites = sites
            .Where(s => s.Searchable > 0 && s.Hide == 0 && s.QuickSearch == 1)
            .ToList();

        if (quickSearchSites.Count == 0)
        {
            // 如果没有快速搜索站点，使用前5个可搜索站点
            quickSearchSites = sites
                .Where(s => s.Searchable > 0 && s.Hide == 0)
                .Take(5)
                .ToList();
        }

        var searchTasks = quickSearchSites
            .Select(site => SearchSiteAsync(site, keyword, current.Id));

        var siteResults = await Task.WhenAll(searchTasks);

        foreach (var siteResult in siteResults)
        {
            results.AddRange(siteResult);
            if (results.Count >= maxResults)
                break;
        }

        return results.Take(maxResults).ToList();
    }

    public async Task<List<MediaItem>> SearchSiteAsync(Site site, string keyword, int sourceId)
    {
        try
        {
            return site.Type switch
            {
                0 => await SearchXmlSiteAsync(site, keyword, sourceId),
                1 => await SearchJsonSiteAsync(site, keyword, sourceId),
                4 => await SearchJsonBase64SiteAsync(site, keyword, sourceId),
                3 => new List<MediaItem>(), // Spider 暂不支持
                _ => new List<MediaItem>()
            };
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"Search error for site {site.Name}: {ex.Message}");
            return new List<MediaItem>();
        }
    }

    private async Task<List<MediaItem>> SearchJsonSiteAsync(Site site, string keyword, int sourceId)
    {
        // 构建搜索 URL: {api}?wd={keyword}
        var searchUrl = $"{site.Api}?wd={Uri.EscapeDataString(keyword)}";

        // 添加自定义 Headers
        var response = await _httpService.GetAsync(searchUrl, site.Header);

        // 解析 JSON 响应
        var json = JsonDocument.Parse(response);

        if (!json.RootElement.TryGetProperty("list", out var list))
            return new List<MediaItem>();

        var items = new List<MediaItem>();
        foreach (var item in list.EnumerateArray())
        {
            try
            {
                var mediaItem = new MediaItem
                {
                    SourceId = sourceId,
                    Title = GetJsonProperty(item, "vod_name") ?? "未知标题",
                    PosterUrl = GetJsonProperty(item, "vod_pic"),
                    Description = GetJsonProperty(item, "vod_blurb") ?? GetJsonProperty(item, "vod_content"),
                    RefId = GetJsonProperty(item, "vod_id"),
                    MediaType = "video",
                    StreamUrl = GetJsonProperty(item, "vod_play_url") ?? string.Empty
                };

                items.Add(mediaItem);
            }
            catch
            {
                // 忽略单个项目的解析错误
            }
        }

        return items;
    }

    private async Task<List<MediaItem>> SearchXmlSiteAsync(Site site, string keyword, int sourceId)
    {
        // XML 站点通常使用 ac=videolist 参数
        var searchUrl = $"{site.Api}?ac=videolist&wd={Uri.EscapeDataString(keyword)}";

        var response = await _httpService.GetAsync(searchUrl, site.Header);

        try
        {
            // 解析 XML
            var xml = XDocument.Parse(response);
            var items = new List<MediaItem>();

            // 常见的 XML 格式：
            // <rss><list><video>...</video></list></rss>
            // 或 <list><video>...</video></list>
            var videoElements = xml.Descendants("video");

            foreach (var video in videoElements)
            {
                try
                {
                    var mediaItem = new MediaItem
                    {
                        SourceId = sourceId,
                        Title = GetXmlElementValue(video, "name") ?? "未知标题",
                        PosterUrl = GetXmlElementValue(video, "pic"),
                        Description = GetXmlElementValue(video, "des") ?? GetXmlElementValue(video, "note"),
                        RefId = GetXmlElementValue(video, "id"),
                        MediaType = "video",
                        StreamUrl = GetXmlElementValue(video, "dl", "dd") ?? string.Empty
                    };

                    items.Add(mediaItem);
                }
                catch
                {
                    // 忽略单个项目的解析错误
                }
            }

            return items;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"XML parse error for site {site.Name}: {ex.Message}");
            return new List<MediaItem>();
        }
    }

    private string? GetXmlElementValue(XElement parent, params string[] possibleNames)
    {
        foreach (var name in possibleNames)
        {
            var element = parent.Element(name);
            if (element != null && !string.IsNullOrWhiteSpace(element.Value))
                return element.Value;
        }
        return null;
    }

    private async Task<List<MediaItem>> SearchJsonBase64SiteAsync(Site site, string keyword, int sourceId)
    {
        // Type 4: JSON + Base64 ext
        // 与 Type 1 类似，但 ext 参数需要 Base64 编码
        var searchUrl = $"{site.Api}?wd={Uri.EscapeDataString(keyword)}";

        if (!string.IsNullOrEmpty(site.Ext))
        {
            var extBase64 = Convert.ToBase64String(System.Text.Encoding.UTF8.GetBytes(site.Ext));
            searchUrl += $"&ext={Uri.EscapeDataString(extBase64)}";
        }

        var response = await _httpService.GetAsync(searchUrl, site.Header);
        var json = JsonDocument.Parse(response);

        if (!json.RootElement.TryGetProperty("list", out var list))
            return new List<MediaItem>();

        var items = new List<MediaItem>();
        foreach (var item in list.EnumerateArray())
        {
            try
            {
                var mediaItem = new MediaItem
                {
                    SourceId = sourceId,
                    Title = GetJsonProperty(item, "vod_name") ?? "未知标题",
                    PosterUrl = GetJsonProperty(item, "vod_pic"),
                    Description = GetJsonProperty(item, "vod_blurb") ?? GetJsonProperty(item, "vod_content"),
                    RefId = GetJsonProperty(item, "vod_id"),
                    MediaType = "video",
                    StreamUrl = GetJsonProperty(item, "vod_play_url") ?? string.Empty
                };

                items.Add(mediaItem);
            }
            catch
            {
                // 忽略单个项目的解析错误
            }
        }

        return items;
    }

    private string? GetJsonProperty(JsonElement element, string propertyName)
    {
        if (element.TryGetProperty(propertyName, out var property))
        {
            return property.ValueKind == JsonValueKind.String ? property.GetString() : property.ToString();
        }
        return null;
    }
}

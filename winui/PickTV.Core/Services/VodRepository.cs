using System;
using System.Collections.Generic;
using System.Linq;
using System.Text;
using System.Text.Json;
using System.Threading.Tasks;
using System.Xml.Linq;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// VOD 数据仓库实现
/// </summary>
public class VodRepository : IVodRepository
{
    private readonly ISpiderService _spiderService;
    private readonly IHttpService _httpService;
    private readonly IPlaybackResolver _playbackResolver;
    private readonly IType4SiteService _type4SiteService;
    private readonly IType5SiteService _type5SiteService;

    public VodRepository(
        ISpiderService spiderService,
        IHttpService httpService,
        IPlaybackResolver playbackResolver,
        IType4SiteService type4SiteService,
        IType5SiteService type5SiteService)
    {
        _spiderService = spiderService;
        _httpService = httpService;
        _playbackResolver = playbackResolver;
        _type4SiteService = type4SiteService;
        _type5SiteService = type5SiteService;
    }

    public async Task<VodCatalogPage> GetHomeCatalogAsync(Site site, int page = 1)
    {
        return site.Type switch
        {
            3 => await _spiderService.GetHomeContentAsync(site),
            4 => await _type4SiteService.GetHomeContentAsync(site),
            5 => await _type5SiteService.GetHomeContentAsync(site),
            0 => await GetXmlCatalogAsync(site, null, page),
            1 => await GetJsonCatalogAsync(site, null, page),
            _ => throw new NotSupportedException($"Site type {site.Type} is not supported")
        };
    }

    public async Task<VodCatalogPage> GetCategoryAsync(Site site, string categoryId, int page = 1, IReadOnlyDictionary<string, string>? extend = null)
    {
        return site.Type switch
        {
            3 => await _spiderService.GetCategoryContentAsync(site, categoryId, page, extend),
            4 => await _type4SiteService.GetCategoryContentAsync(site, categoryId, page),
            5 => await _type5SiteService.GetCategoryContentAsync(site, categoryId, page),
            0 => await GetXmlCatalogAsync(site, categoryId, page),
            1 => await GetJsonCatalogAsync(site, categoryId, page),
            _ => throw new NotSupportedException($"Site type {site.Type} is not supported")
        };
    }

    public async Task<List<VodItem>> SearchSiteAsync(Site site, string keyword)
    {
        if (site.Type == 3)
        {
            var result = await _spiderService.SearchAsync(site, keyword, 1);
            return result.Items;
        }

        if (site.Type == 4)
        {
            var result = await _type4SiteService.SearchAsync(site, keyword, 1);
            return result.Items;
        }

        if (site.Type == 5)
        {
            var result = await _type5SiteService.SearchAsync(site, keyword, 1);
            return result.Items;
        }

        return site.Type switch
        {
            0 => await SearchXmlAsync(site, keyword),
            1 => await SearchJsonAsync(site, keyword),
            _ => throw new NotSupportedException($"Site type {site.Type} is not supported")
        };
    }

    public async Task<VodItem> GetDetailAsync(Site site, string id)
    {
        if (site.Type == 3)
        {
            var detail = await _spiderService.GetDetailAsync(site, id);
            return ConvertVodDetailToVodItem(detail);
        }

        if (site.Type == 4)
        {
            var detail = await _type4SiteService.GetDetailAsync(site, id);
            return ConvertVodDetailToVodItem(detail);
        }

        if (site.Type == 5)
        {
            var detail = await _type5SiteService.GetDetailAsync(site, id);
            return ConvertVodDetailToVodItem(detail);
        }

        var items = site.Type switch
        {
            0 => await GetXmlDetailAsync(site, id),
            1 => await GetJsonDetailAsync(site, id),
            _ => throw new NotSupportedException($"Site type {site.Type} is not supported")
        };

        return items.FirstOrDefault() ?? throw new InvalidOperationException($"Detail not found for id: {id}");
    }

    public Task<PlaybackSource> ResolvePlaybackAsync(Site site, string flag, string url)
    {
        return _playbackResolver.ResolveAsync(site, flag, url);
    }

    #region JSON API (Type 1, 4)

    private async Task<VodCatalogPage> GetJsonCatalogAsync(Site site, string? categoryId, int page)
    {
        var url = BuildApiUrl(site, categoryId, page, null);
        var response = await _httpService.GetAsync(url, GetSiteHeaders(site));

        // Type 4: Base64 解码
        if (site.Type == 4)
        {
            response = DecodeBase64(response);
        }

        return ParseJsonCatalog(response);
    }

    private async Task<List<VodItem>> SearchJsonAsync(Site site, string keyword)
    {
        var url = BuildApiUrl(site, null, 1, keyword);
        var response = await _httpService.GetAsync(url, GetSiteHeaders(site));

        if (site.Type == 4)
        {
            response = DecodeBase64(response);
        }

        var catalog = ParseJsonCatalog(response);
        return catalog.Items;
    }

    private async Task<List<VodItem>> GetJsonDetailAsync(Site site, string id)
    {
        var url = $"{site.Api}?ac=detail&ids={id}";
        var response = await _httpService.GetAsync(url, GetSiteHeaders(site));

        if (site.Type == 4)
        {
            response = DecodeBase64(response);
        }

        var catalog = ParseJsonCatalog(response);
        return catalog.Items;
    }

    private VodCatalogPage ParseJsonCatalog(string json)
    {
        var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;

        var catalog = new VodCatalogPage();

        // 解析分类列表
        if (root.TryGetProperty("class", out var classArray) && classArray.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in classArray.EnumerateArray())
            {
                var category = new VodCategory
                {
                    Id = item.TryGetProperty("type_id", out var typeId) ? typeId.ToString() : "",
                    Name = item.TryGetProperty("type_name", out var typeName) ? typeName.GetString() ?? "" : ""
                };
                catalog.Categories.Add(category);
            }
        }

        // 解析影片列表
        if (root.TryGetProperty("list", out var listArray) && listArray.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in listArray.EnumerateArray())
            {
                var vodItem = ParseJsonVodItem(item);
                if (vodItem != null)
                    catalog.Items.Add(vodItem);
            }
        }

        // 解析分页信息
        if (root.TryGetProperty("page", out var page))
            catalog.Page = page.GetInt32();

        if (root.TryGetProperty("pagecount", out var pageCount))
            catalog.PageCount = pageCount.GetInt32();

        if (root.TryGetProperty("total", out var total))
            catalog.TotalCount = total.GetInt32();

        return catalog;
    }

    private VodItem? ParseJsonVodItem(JsonElement json)
    {
        var item = new VodItem
        {
            Id = json.TryGetProperty("vod_id", out var vodId) ? vodId.ToString() : "",
            Name = json.TryGetProperty("vod_name", out var vodName) ? vodName.GetString() ?? "" : "",
            Picture = json.TryGetProperty("vod_pic", out var vodPic) ? vodPic.GetString() ?? "" : "",
            Remarks = json.TryGetProperty("vod_remarks", out var vodRemarks) ? vodRemarks.GetString() ?? "" : "",
            Content = json.TryGetProperty("vod_content", out var vodContent) ? vodContent.GetString() ?? "" : "",
            Year = json.TryGetProperty("vod_year", out var vodYear) ? vodYear.GetString() ?? "" : "",
            Area = json.TryGetProperty("vod_area", out var vodArea) ? vodArea.GetString() ?? "" : "",
            Actor = json.TryGetProperty("vod_actor", out var vodActor) ? vodActor.GetString() ?? "" : "",
            Director = json.TryGetProperty("vod_director", out var vodDirector) ? vodDirector.GetString() ?? "" : "",
            Type = json.TryGetProperty("vod_type", out var vodType) ? vodType.GetString() ?? "" : "",
            Lang = json.TryGetProperty("vod_lang", out var vodLang) ? vodLang.GetString() ?? "" : ""
        };

        // 解析播放线路
        if (json.TryGetProperty("vod_play_from", out var vodPlayFrom) &&
            json.TryGetProperty("vod_play_url", out var vodPlayUrl))
        {
            var playFromStr = vodPlayFrom.GetString() ?? "";
            var playUrlStr = vodPlayUrl.GetString() ?? "";

            ParsePlayLines(item, playFromStr, playUrlStr);
        }

        return string.IsNullOrEmpty(item.Id) ? null : item;
    }

    #endregion

    #region XML API (Type 0)

    private async Task<VodCatalogPage> GetXmlCatalogAsync(Site site, string? categoryId, int page)
    {
        var url = BuildApiUrl(site, categoryId, page, null);
        var response = await _httpService.GetAsync(url, GetSiteHeaders(site));
        return ParseXmlCatalog(response);
    }

    private async Task<List<VodItem>> SearchXmlAsync(Site site, string keyword)
    {
        var url = BuildApiUrl(site, null, 1, keyword);
        var response = await _httpService.GetAsync(url, GetSiteHeaders(site));
        var catalog = ParseXmlCatalog(response);
        return catalog.Items;
    }

    private async Task<List<VodItem>> GetXmlDetailAsync(Site site, string id)
    {
        var url = $"{site.Api}?ac=detail&ids={id}";
        var response = await _httpService.GetAsync(url, GetSiteHeaders(site));
        var catalog = ParseXmlCatalog(response);
        return catalog.Items;
    }

    private VodCatalogPage ParseXmlCatalog(string xml)
    {
        var doc = XDocument.Parse(xml);
        var catalog = new VodCatalogPage();

        // 解析分类列表
        var classNodes = doc.Descendants("class")?.FirstOrDefault()?.Elements("ty");
        if (classNodes != null)
        {
            foreach (var node in classNodes)
            {
                var category = new VodCategory
                {
                    Id = node.Attribute("id")?.Value ?? "",
                    Name = node.Value
                };
                catalog.Categories.Add(category);
            }
        }

        // 解析影片列表
        var videoNodes = doc.Descendants("video");
        foreach (var node in videoNodes)
        {
            var vodItem = ParseXmlVodItem(node);
            if (vodItem != null)
                catalog.Items.Add(vodItem);
        }

        // 解析分页信息
        var pageNode = doc.Descendants("page").FirstOrDefault();
        if (pageNode != null)
        {
            catalog.Page = int.TryParse(pageNode.Value, out var p) ? p : 1;
        }

        var pageCountNode = doc.Descendants("pagecount").FirstOrDefault();
        if (pageCountNode != null)
        {
            catalog.PageCount = int.TryParse(pageCountNode.Value, out var pc) ? pc : 1;
        }

        return catalog;
    }

    private VodItem? ParseXmlVodItem(XElement node)
    {
        var item = new VodItem
        {
            Id = node.Element("id")?.Value ?? "",
            Name = node.Element("name")?.Value ?? "",
            Picture = node.Element("pic")?.Value ?? "",
            Remarks = node.Element("note")?.Value ?? "",
            Content = node.Element("des")?.Value ?? "",
            Year = node.Element("year")?.Value ?? "",
            Area = node.Element("area")?.Value ?? "",
            Actor = node.Element("actor")?.Value ?? "",
            Director = node.Element("director")?.Value ?? "",
            Type = node.Element("type")?.Value ?? "",
            Lang = node.Element("lang")?.Value ?? ""
        };

        // 解析播放线路
        var dlNode = node.Element("dl");
        if (dlNode != null)
        {
            var ddNodes = dlNode.Elements("dd");
            foreach (var dd in ddNodes)
            {
                var flag = dd.Attribute("flag")?.Value ?? "默认";
                var urlStr = dd.Value;

                var line = new PlayLine { Name = flag };

                var episodes = urlStr.Split("#", StringSplitOptions.RemoveEmptyEntries);
                for (int i = 0; i < episodes.Length; i++)
                {
                    var parts = episodes[i].Split("$", 2);
                    // 与安卓 Flag.setEpisodes 完全一致：有名字用名字（trim），没有名字用两位序号
                    // （"01"），否则会把播放地址当成集名，跨端显示/匹配都会不一致。
                    var fallbackName = (i + 1).ToString("00", System.Globalization.CultureInfo.InvariantCulture);
                    var episodeName = parts.Length > 1
                        ? (string.IsNullOrWhiteSpace(parts[0]) ? fallbackName : parts[0].Trim())
                        : fallbackName;
                    var episode = new Episode
                    {
                        Name = episodeName,
                        Url = parts.Length > 1 ? parts[1] : episodes[i],
                        Index = i
                    };
                    line.Episodes.Add(episode);
                }

                if (line.Episodes.Count > 0)
                    item.PlayLines.Add(line);
            }
        }

        return string.IsNullOrEmpty(item.Id) ? null : item;
    }

    #endregion

    #region Helper Methods

    private VodItem ConvertVodDetailToVodItem(VodDetail detail)
    {
        var item = new VodItem
        {
            Id = detail.Id,
            Name = detail.Name,
            Picture = detail.Picture,
            Type = detail.Type,
            Year = detail.Year,
            Area = detail.Area,
            Director = detail.Director,
            Actor = detail.Actor,
            Content = detail.Description,
            Remarks = detail.Remarks
        };

        if (!string.IsNullOrEmpty(detail.PlayFrom) && !string.IsNullOrEmpty(detail.PlayUrl))
        {
            ParsePlayLines(item, detail.PlayFrom, detail.PlayUrl);
        }

        return item;
    }

    private string BuildApiUrl(Site site, string? categoryId, int page, string? keyword)
    {
        var sb = new StringBuilder(site.Api);
        sb.Append("?ac=");

        if (!string.IsNullOrEmpty(keyword))
        {
            sb.Append("detail&wd=").Append(Uri.EscapeDataString(keyword));
        }
        else if (!string.IsNullOrEmpty(categoryId))
        {
            sb.Append("detail&t=").Append(categoryId);
        }
        else
        {
            sb.Append("list");
        }

        sb.Append("&pg=").Append(page);

        return sb.ToString();
    }

    private Dictionary<string, string>? GetSiteHeaders(Site site)
    {
        if (site.Header == null || !site.Header.Any())
            return null;

        return site.Header.ToDictionary(
            h => h.Key ?? "",
            h => h.Value ?? "");
    }

    private string DecodeBase64(string base64String)
    {
        try
        {
            var bytes = Convert.FromBase64String(base64String);
            return Encoding.UTF8.GetString(bytes);
        }
        catch
        {
            return base64String;
        }
    }

    private void ParsePlayLines(VodItem item, string playFromStr, string playUrlStr)
    {
        var playFroms = playFromStr.Split("$$$", StringSplitOptions.RemoveEmptyEntries);
        var playUrls = playUrlStr.Split("$$$", StringSplitOptions.RemoveEmptyEntries);

        for (int i = 0; i < Math.Min(playFroms.Length, playUrls.Length); i++)
        {
            var line = new PlayLine
            {
                Name = playFroms[i].Trim()
            };

            var episodes = playUrls[i].Split("#", StringSplitOptions.RemoveEmptyEntries);
            for (int j = 0; j < episodes.Length; j++)
            {
                var parts = episodes[j].Split("$", 2);
                // 与安卓 Flag.setEpisodes 完全一致：有名字用名字（trim），没有名字用两位序号（"01"）。
                var fallbackName = (j + 1).ToString("00", System.Globalization.CultureInfo.InvariantCulture);
                var episodeName = parts.Length > 1
                    ? (string.IsNullOrWhiteSpace(parts[0]) ? fallbackName : parts[0].Trim())
                    : fallbackName;
                var episode = new Episode
                {
                    Name = episodeName,
                    Url = parts.Length > 1 ? parts[1] : episodes[j],
                    Index = j
                };
                line.Episodes.Add(episode);
            }

            if (line.Episodes.Count > 0)
                item.PlayLines.Add(line);
        }
    }

    #endregion
}

using System;
using System.Collections.Generic;
using System.Text;
using System.Text.Json;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

public interface IType4SiteService
{
    Task<VodCatalogPage> GetHomeContentAsync(Site site);
    Task<VodCatalogPage> GetCategoryContentAsync(Site site, string categoryId, int page);
    Task<VodDetail> GetDetailAsync(Site site, string vodId);
    Task<VodCatalogPage> SearchAsync(Site site, string keyword, int page);
}

public class Type4SiteService : IType4SiteService
{
    private readonly IHttpService _httpService;

    public Type4SiteService(IHttpService httpService)
    {
        _httpService = httpService;
    }

    public async Task<VodCatalogPage> GetHomeContentAsync(Site site)
    {
        var url = site.Api;
        var response = await _httpService.GetAsync(url);
        return ParseResponse(response);
    }

    public async Task<VodCatalogPage> GetCategoryContentAsync(Site site, string categoryId, int page)
    {
        var url = $"{site.Api}?ac=videolist&t={categoryId}&pg={page}";
        var response = await _httpService.GetAsync(url);
        return ParseResponse(response);
    }

    public async Task<VodDetail> GetDetailAsync(Site site, string vodId)
    {
        var url = $"{site.Api}?ac=detail&ids={vodId}";
        var response = await _httpService.GetAsync(url);

        var json = JsonDocument.Parse(response);
        var root = json.RootElement;

        if (root.TryGetProperty("list", out var listElement))
        {
            var items = listElement.EnumerateArray();
            var first = items.FirstOrDefault();

            if (first.ValueKind != JsonValueKind.Undefined)
            {
                var detail = new VodDetail
                {
                    Id = GetStringProperty(first, "vod_id"),
                    Name = DecodeBase64IfNeeded(GetStringProperty(first, "vod_name")),
                    Picture = GetStringProperty(first, "vod_pic"),
                    Type = DecodeBase64IfNeeded(GetStringProperty(first, "type_name")),
                    Year = GetStringProperty(first, "vod_year"),
                    Area = DecodeBase64IfNeeded(GetStringProperty(first, "vod_area")),
                    Director = DecodeBase64IfNeeded(GetStringProperty(first, "vod_director")),
                    Actor = DecodeBase64IfNeeded(GetStringProperty(first, "vod_actor")),
                    Description = DecodeBase64IfNeeded(GetStringProperty(first, "vod_content")),
                    Remarks = DecodeBase64IfNeeded(GetStringProperty(first, "vod_remarks"))
                };

                // 解析播放地址
                if (first.TryGetProperty("vod_play_from", out var playFrom) &&
                    first.TryGetProperty("vod_play_url", out var playUrl))
                {
                    var fromList = DecodeBase64IfNeeded(playFrom.GetString() ?? string.Empty).Split('$');
                    var urlList = DecodeBase64IfNeeded(playUrl.GetString() ?? string.Empty).Split('$');

                    detail.PlayFrom = string.Join("$$$", fromList);
                    detail.PlayUrl = string.Join("$$$", urlList);
                }

                return detail;
            }
        }

        throw new InvalidOperationException($"Detail not found for vodId: {vodId}");
    }

    public async Task<VodCatalogPage> SearchAsync(Site site, string keyword, int page)
    {
        var url = $"{site.Api}?ac=videolist&wd={Uri.EscapeDataString(keyword)}&pg={page}";
        var response = await _httpService.GetAsync(url);
        return ParseResponse(response);
    }

    private VodCatalogPage ParseResponse(string response)
    {
        try
        {
            // Type 4是JSON格式，但某些数据可能是Base64编码
            var json = JsonDocument.Parse(response);
            var root = json.RootElement;

            var page = new VodCatalogPage
            {
                Items = new List<VodItem>(),
                Categories = new List<VodCategory>()
            };

            // 解析分类
            if (root.TryGetProperty("class", out var classElement))
            {
                foreach (var item in classElement.EnumerateArray())
                {
                    if (item.TryGetProperty("type_id", out var typeId) &&
                        item.TryGetProperty("type_name", out var typeName))
                    {
                        page.Categories.Add(new VodCategory
                        {
                            Id = typeId.GetString() ?? string.Empty,
                            Name = DecodeBase64IfNeeded(typeName.GetString() ?? string.Empty)
                        });
                    }
                }
            }

            // 解析视频列表
            if (root.TryGetProperty("list", out var listElement))
            {
                foreach (var item in listElement.EnumerateArray())
                {
                    var vodItem = new VodItem
                    {
                        Id = GetStringProperty(item, "vod_id"),
                        Name = DecodeBase64IfNeeded(GetStringProperty(item, "vod_name")),
                        Picture = GetStringProperty(item, "vod_pic"),
                        Type = DecodeBase64IfNeeded(GetStringProperty(item, "type_name")),
                        Year = GetStringProperty(item, "vod_year"),
                        Area = DecodeBase64IfNeeded(GetStringProperty(item, "vod_area")),
                        Remarks = DecodeBase64IfNeeded(GetStringProperty(item, "vod_remarks"))
                    };

                    page.Items.Add(vodItem);
                }
            }

            // 解析分页信息
            if (root.TryGetProperty("page", out var pageNum))
            {
                page.Page = pageNum.GetInt32();
            }

            if (root.TryGetProperty("pagecount", out var pageCount))
            {
                page.PageCount = pageCount.GetInt32();
            }

            if (root.TryGetProperty("total", out var total))
            {
                page.Total = total.GetInt32();
            }

            return page;
        }
        catch (Exception ex)
        {
            throw new InvalidOperationException($"Failed to parse Type 4 response: {ex.Message}", ex);
        }
    }

    private string GetStringProperty(JsonElement element, string propertyName)
    {
        if (element.TryGetProperty(propertyName, out var property))
        {
            return property.GetString() ?? string.Empty;
        }
        return string.Empty;
    }

    private string DecodeBase64IfNeeded(string text)
    {
        if (string.IsNullOrEmpty(text))
        {
            return text;
        }

        try
        {
            // 检查是否是Base64编码
            if (IsBase64String(text))
            {
                var bytes = Convert.FromBase64String(text);
                return Encoding.UTF8.GetString(bytes);
            }
        }
        catch
        {
            // 解码失败，返回原文
        }

        return text;
    }

    private bool IsBase64String(string text)
    {
        // 简单检查：Base64字符串长度是4的倍数，且只包含Base64字符
        if (text.Length % 4 != 0)
        {
            return false;
        }

        try
        {
            Convert.FromBase64String(text);
            return true;
        }
        catch
        {
            return false;
        }
    }
}

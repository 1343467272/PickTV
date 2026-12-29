using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

public interface IType5SiteService
{
    Task<VodCatalogPage> GetHomeContentAsync(Site site);
    Task<VodCatalogPage> GetCategoryContentAsync(Site site, string categoryId, int page);
    Task<VodDetail> GetDetailAsync(Site site, string vodId);
    Task<VodCatalogPage> SearchAsync(Site site, string keyword, int page);
}

public class Type5SiteService : IType5SiteService
{
    private readonly WebDavService _webDavService;
    private readonly Dictionary<string, bool> _connections = new();

    public Type5SiteService(WebDavService webDavService)
    {
        _webDavService = webDavService;
    }

    public async Task<VodCatalogPage> GetHomeContentAsync(Site site)
    {
        await EnsureConnectedAsync(site);
        var files = await _webDavService.GetFilesAsync("/");

        var page = new VodCatalogPage
        {
            Items = new List<VodItem>(),
            Categories = new List<VodCategory>
            {
                new VodCategory { Id = "video", Name = "视频" },
                new VodCategory { Id = "movie", Name = "电影" },
                new VodCategory { Id = "tv", Name = "电视剧" }
            }
        };

        // 将文件转换为视频
        foreach (var file in files.Take(20))
        {
            if (file.IsDirectory)
            {
                continue;
            }

            if (IsVideoFile(file.DisplayName))
            {
                var playUrl = GetFileUrl(site, file.Href);
                page.Items.Add(new VodItem
                {
                    Id = Uri.EscapeDataString(file.Href),
                    Name = GetFileNameWithoutExtension(file.DisplayName),
                    Picture = string.Empty,
                    Type = "视频",
                    Remarks = FormatFileSize(file.ContentLength)
                });
            }
        }

        return page;
    }

    public async Task<VodCatalogPage> GetCategoryContentAsync(Site site, string categoryId, int page)
    {
        await EnsureConnectedAsync(site);
        var path = categoryId == "video" ? "/" : $"/{categoryId}";

        var files = await _webDavService.GetFilesAsync(path);

        var vodPage = new VodCatalogPage
        {
            Items = new List<VodItem>(),
            Page = page,
            PageCount = 1
        };

        var skip = (page - 1) * 20;
        var videoFiles = files.Where(f => !f.IsDirectory && IsVideoFile(f.DisplayName))
                              .Skip(skip)
                              .Take(20);

        foreach (var file in videoFiles)
        {
            var playUrl = GetFileUrl(site, file.Href);
            vodPage.Items.Add(new VodItem
            {
                Id = Uri.EscapeDataString(file.Href),
                Name = GetFileNameWithoutExtension(file.DisplayName),
                Picture = string.Empty,
                Type = categoryId,
                Remarks = FormatFileSize(file.ContentLength)
            });
        }

        return vodPage;
    }

    public async Task<VodDetail> GetDetailAsync(Site site, string vodId)
    {
        await EnsureConnectedAsync(site);
        var path = Uri.UnescapeDataString(vodId);

        var dirPath = System.IO.Path.GetDirectoryName(path)?.Replace('\\', '/') ?? "/";
        var files = await _webDavService.GetFilesAsync(dirPath);
        var file = files.FirstOrDefault(f => f.Href == path);

        if (file == null)
        {
            throw new InvalidOperationException($"File not found: {path}");
        }

        var playUrl = GetFileUrl(site, file.Href);
        return new VodDetail
        {
            Id = vodId,
            Name = GetFileNameWithoutExtension(file.DisplayName),
            Picture = string.Empty,
            Type = "视频",
            Remarks = FormatFileSize(file.ContentLength),
            Description = $"文件路径: {file.Href}",
            PlayFrom = "WebDAV",
            PlayUrl = $"WebDAV${file.DisplayName}${playUrl}"
        };
    }

    public async Task<VodCatalogPage> SearchAsync(Site site, string keyword, int page)
    {
        await EnsureConnectedAsync(site);

        // WebDAV没有原生搜索，需要遍历所有文件
        var allFiles = await _webDavService.GetFilesAsync("/");

        var vodPage = new VodCatalogPage
        {
            Items = new List<VodItem>(),
            Page = page,
            PageCount = 1
        };

        var skip = (page - 1) * 20;
        var matchedFiles = allFiles.Where(f =>
            !f.IsDirectory &&
            IsVideoFile(f.DisplayName) &&
            f.DisplayName.Contains(keyword, StringComparison.OrdinalIgnoreCase))
            .Skip(skip)
            .Take(20);

        foreach (var file in matchedFiles)
        {
            vodPage.Items.Add(new VodItem
            {
                Id = Uri.EscapeDataString(file.Href),
                Name = GetFileNameWithoutExtension(file.DisplayName),
                Picture = string.Empty,
                Type = "搜索结果",
                Remarks = FormatFileSize(file.ContentLength)
            });
        }

        return vodPage;
    }

    private async Task EnsureConnectedAsync(Site site)
    {
        if (_connections.ContainsKey(site.Key))
        {
            return;
        }

        // 从站点Ext解析WebDAV连接信息
        // 格式: url|username|password
        if (string.IsNullOrEmpty(site.Ext))
        {
            throw new InvalidOperationException("WebDAV connection info not configured in site.Ext");
        }

        var parts = site.Ext.Split('|');
        if (parts.Length < 3)
        {
            throw new InvalidOperationException("Invalid WebDAV connection format. Expected: url|username|password");
        }

        var connected = await _webDavService.ConnectAsync(parts[0], parts[1], parts[2]);
        if (!connected)
        {
            throw new InvalidOperationException("Failed to connect to WebDAV server");
        }

        _connections[site.Key] = true;
    }

    private string GetFileUrl(Site site, string path)
    {
        // 从Ext提取基础URL
        var parts = site.Ext?.Split('|') ?? Array.Empty<string>();
        if (parts.Length == 0)
        {
            return path;
        }

        var baseUrl = parts[0].TrimEnd('/');
        return $"{baseUrl}{path}";
    }

    private bool IsVideoFile(string fileName)
    {
        var videoExtensions = new[] { ".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".m3u8", ".ts" };
        var ext = System.IO.Path.GetExtension(fileName).ToLowerInvariant();
        return videoExtensions.Contains(ext);
    }

    private string GetFileNameWithoutExtension(string fileName)
    {
        return System.IO.Path.GetFileNameWithoutExtension(fileName);
    }

    private string FormatFileSize(long size)
    {
        if (size < 1024)
            return $"{size} B";
        if (size < 1024 * 1024)
            return $"{size / 1024.0:F2} KB";
        if (size < 1024 * 1024 * 1024)
            return $"{size / (1024.0 * 1024):F2} MB";
        return $"{size / (1024.0 * 1024 * 1024):F2} GB";
    }
}

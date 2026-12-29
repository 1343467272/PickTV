using System;
using System.Collections.Generic;
using System.Linq;
using System.Net.Http;
using System.Text;
using System.Threading.Tasks;
using System.Xml.Linq;

namespace PickTV.Core.Services;

/// <summary>
/// WebDAV文件信息
/// </summary>
public class WebDavFile
{
    public string Href { get; set; } = string.Empty;
    public string DisplayName { get; set; } = string.Empty;
    public bool IsDirectory { get; set; }
    public long ContentLength { get; set; }
    public DateTime LastModified { get; set; }
    public string ContentType { get; set; } = string.Empty;
}

/// <summary>
/// WebDAV网盘服务
/// </summary>
public class WebDavService
{
    private readonly HttpClient _httpClient;
    private string? _baseUrl;
    private string? _username;
    private string? _password;

    public WebDavService(HttpClient httpClient)
    {
        _httpClient = httpClient;
    }

    /// <summary>
    /// 连接WebDAV服务器
    /// </summary>
    public async Task<bool> ConnectAsync(string baseUrl, string username, string password)
    {
        try
        {
            _baseUrl = baseUrl.TrimEnd('/');
            _username = username;
            _password = password;

            // 设置基本认证
            var authBytes = Encoding.UTF8.GetBytes($"{username}:{password}");
            var authHeader = Convert.ToBase64String(authBytes);
            _httpClient.DefaultRequestHeaders.Authorization =
                new System.Net.Http.Headers.AuthenticationHeaderValue("Basic", authHeader);

            // 测试连接
            var response = await _httpClient.SendAsync(new HttpRequestMessage(
                new HttpMethod("PROPFIND"), _baseUrl));

            return response.IsSuccessStatusCode;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"WebDAV连接失败: {ex.Message}");
            return false;
        }
    }

    /// <summary>
    /// 获取文件列表
    /// </summary>
    public async Task<List<WebDavFile>> GetFilesAsync(string path = "/")
    {
        if (string.IsNullOrEmpty(_baseUrl))
        {
            throw new InvalidOperationException("未连接到WebDAV服务器");
        }

        try
        {
            var url = $"{_baseUrl}{path}";
            var request = new HttpRequestMessage(new HttpMethod("PROPFIND"), url);

            // WebDAV PROPFIND 请求体
            var propfindXml = @"<?xml version=""1.0"" encoding=""utf-8"" ?>
<D:propfind xmlns:D=""DAV:"">
    <D:prop>
        <D:displayname/>
        <D:resourcetype/>
        <D:getcontentlength/>
        <D:getlastmodified/>
        <D:getcontenttype/>
    </D:prop>
</D:propfind>";

            request.Content = new StringContent(propfindXml, Encoding.UTF8, "application/xml");
            request.Headers.Add("Depth", "1");

            var response = await _httpClient.SendAsync(request);
            if (!response.IsSuccessStatusCode)
            {
                return new List<WebDavFile>();
            }

            var responseXml = await response.Content.ReadAsStringAsync();
            return ParsePropfindResponse(responseXml, path);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取WebDAV文件列表失败: {ex.Message}");
            return new List<WebDavFile>();
        }
    }

    /// <summary>
    /// 下载文件
    /// </summary>
    public async Task<byte[]?> DownloadFileAsync(string href)
    {
        if (string.IsNullOrEmpty(_baseUrl))
        {
            throw new InvalidOperationException("未连接到WebDAV服务器");
        }

        try
        {
            var url = $"{_baseUrl}{href}";
            var response = await _httpClient.GetAsync(url);

            if (response.IsSuccessStatusCode)
            {
                return await response.Content.ReadAsByteArrayAsync();
            }

            return null;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"下载文件失败: {ex.Message}");
            return null;
        }
    }

    /// <summary>
    /// 获取文件流URL
    /// </summary>
    public string GetFileUrl(string href)
    {
        if (string.IsNullOrEmpty(_baseUrl))
        {
            throw new InvalidOperationException("未连接到WebDAV服务器");
        }

        return $"{_baseUrl}{href}";
    }

    /// <summary>
    /// 搜索文件
    /// </summary>
    public async Task<List<WebDavFile>> SearchFilesAsync(string keyword, string rootPath = "/")
    {
        var allFiles = await GetFilesRecursiveAsync(rootPath);
        return allFiles.Where(f => f.DisplayName.Contains(keyword, StringComparison.OrdinalIgnoreCase))
            .ToList();
    }

    /// <summary>
    /// 递归获取所有文件
    /// </summary>
    private async Task<List<WebDavFile>> GetFilesRecursiveAsync(string path, int maxDepth = 3, int currentDepth = 0)
    {
        var results = new List<WebDavFile>();

        if (currentDepth >= maxDepth)
            return results;

        var files = await GetFilesAsync(path);
        results.AddRange(files.Where(f => !f.IsDirectory));

        var directories = files.Where(f => f.IsDirectory).ToList();
        foreach (var dir in directories)
        {
            var subFiles = await GetFilesRecursiveAsync(dir.Href, maxDepth, currentDepth + 1);
            results.AddRange(subFiles);
        }

        return results;
    }

    private List<WebDavFile> ParsePropfindResponse(string xml, string requestPath)
    {
        var files = new List<WebDavFile>();

        try
        {
            var doc = XDocument.Parse(xml);
            XNamespace davNs = "DAV:";

            var responses = doc.Descendants(davNs + "response");

            foreach (var response in responses)
            {
                var href = response.Element(davNs + "href")?.Value ?? "";

                // 跳过根路径本身
                if (href.TrimEnd('/') == requestPath.TrimEnd('/'))
                    continue;

                var propstat = response.Element(davNs + "propstat");
                if (propstat == null)
                    continue;

                var prop = propstat.Element(davNs + "prop");
                if (prop == null)
                    continue;

                var displayName = prop.Element(davNs + "displayname")?.Value ??
                    System.IO.Path.GetFileName(href.TrimEnd('/'));

                var resourceType = prop.Element(davNs + "resourcetype");
                var isDirectory = resourceType?.Element(davNs + "collection") != null;

                var contentLengthStr = prop.Element(davNs + "getcontentlength")?.Value;
                var contentLength = long.TryParse(contentLengthStr, out var len) ? len : 0;

                var lastModifiedStr = prop.Element(davNs + "getlastmodified")?.Value;
                var lastModified = DateTime.TryParse(lastModifiedStr, out var date) ? date : DateTime.Now;

                var contentType = prop.Element(davNs + "getcontenttype")?.Value ?? "";

                var file = new WebDavFile
                {
                    Href = href,
                    DisplayName = displayName,
                    IsDirectory = isDirectory,
                    ContentLength = contentLength,
                    LastModified = lastModified,
                    ContentType = contentType
                };

                files.Add(file);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"解析WebDAV响应失败: {ex.Message}");
        }

        return files;
    }

    /// <summary>
    /// 检查是否已连接
    /// </summary>
    public bool IsConnected()
    {
        return !string.IsNullOrEmpty(_baseUrl);
    }
}

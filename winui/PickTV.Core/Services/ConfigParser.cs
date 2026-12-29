using System.Text.Json;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

public interface IConfigParser
{
    Task<VodConfig> ParseConfigAsync(string url, string? username = null, string? password = null);
    Task<string> FetchConfigJsonAsync(string url, string? username = null, string? password = null);
}

public class ConfigParser : IConfigParser
{
    private readonly IHttpService _httpService;

    public ConfigParser(IHttpService httpService)
    {
        _httpService = httpService;
    }

    public async Task<string> FetchConfigJsonAsync(string url, string? username = null, string? password = null)
    {
        return await _httpService.GetWithAuthAsync(url, username, password);
    }

    public async Task<VodConfig> ParseConfigAsync(string url, string? username = null, string? password = null)
    {
        // 1. 下载配置文件
        var json = await FetchConfigJsonAsync(url, username, password);

        // 2. 解析 JSON
        var options = new JsonSerializerOptions
        {
            PropertyNameCaseInsensitive = true,
            AllowTrailingCommas = true,
            ReadCommentHandling = JsonCommentHandling.Skip
        };

        var config = JsonSerializer.Deserialize<VodConfig>(json, options);
        if (config == null)
            throw new InvalidOperationException("Failed to parse config JSON");

        // 3. 解析相对路径
        config = ResolveRelativePaths(config, url);

        return config;
    }

    private VodConfig ResolveRelativePaths(VodConfig config, string baseUrl)
    {
        var baseUri = new Uri(baseUrl);

        // 解析 spider 路径
        if (!string.IsNullOrEmpty(config.Spider))
        {
            config.Spider = ResolveUrl(config.Spider, baseUri);
        }

        // 解析 wallpaper 路径
        if (!string.IsNullOrEmpty(config.Wallpaper))
        {
            config.Wallpaper = ResolveUrl(config.Wallpaper, baseUri);
        }

        // 解析 logo 路径
        if (!string.IsNullOrEmpty(config.Logo))
        {
            config.Logo = ResolveUrl(config.Logo, baseUri);
        }

        // 解析每个站点的路径
        foreach (var site in config.Sites)
        {
            if (!string.IsNullOrEmpty(site.Ext) && ShouldResolveAsPath(site.Ext))
            {
                site.Ext = ResolveUrl(site.Ext, baseUri);
            }

            if (!string.IsNullOrEmpty(site.Jar))
            {
                site.Jar = ResolveUrl(site.Jar, baseUri);
            }

            if (!string.IsNullOrEmpty(site.Api) && ShouldResolveAsPath(site.Api))
            {
                site.Api = ResolveUrl(site.Api, baseUri);
            }
        }

        // 解析直播源路径
        foreach (var live in config.Lives)
        {
            if (!string.IsNullOrEmpty(live.Url))
            {
                live.Url = ResolveUrl(live.Url, baseUri);
            }

            if (!string.IsNullOrEmpty(live.Jar))
            {
                live.Jar = ResolveUrl(live.Jar, baseUri);
            }
        }

        return config;
    }

    private string ResolveUrl(string url, Uri baseUri)
    {
        if (string.IsNullOrEmpty(url))
            return url;

        // 如果是绝对 URL，直接返回
        if (Uri.TryCreate(url, UriKind.Absolute, out _))
            return url;

        // 如果是相对路径，解析为绝对路径
        if (IsRelativePath(url))
        {
            try
            {
                var resolved = new Uri(baseUri, url);
                return resolved.ToString();
            }
            catch
            {
                return url;
            }
        }

        return url;
    }

    /// <summary>
    /// 判断某字段是否应作为相对路径解析。CatVod/TVBox 的蜘蛛类名（csp_/py_/js_/nodejs_）、
    /// node:// 协议、以及 ext 里的 JSON（{...} / [...]）都不是路径，不能拼成 URL。
    /// </summary>
    private static bool ShouldResolveAsPath(string value)
    {
        if (string.IsNullOrEmpty(value))
        {
            return false;
        }

        var trimmed = value.TrimStart();
        if (trimmed.StartsWith("{", StringComparison.Ordinal) || trimmed.StartsWith("[", StringComparison.Ordinal))
        {
            return false;
        }

        if (value.StartsWith("csp_", StringComparison.OrdinalIgnoreCase)
            || value.StartsWith("py_", StringComparison.OrdinalIgnoreCase)
            || value.StartsWith("js_", StringComparison.OrdinalIgnoreCase)
            || value.StartsWith("nodejs_", StringComparison.OrdinalIgnoreCase)
            || value.StartsWith("node://", StringComparison.OrdinalIgnoreCase)
            || value.StartsWith("catvod://", StringComparison.OrdinalIgnoreCase))
        {
            return false;
        }

        return value.StartsWith("./") || value.StartsWith("../") || !value.Contains("://");
    }

    private bool IsRelativePath(string path)
    {
        if (string.IsNullOrEmpty(path))
            return false;

        return path.StartsWith("./") || path.StartsWith("../") || !path.Contains("://");
    }
}

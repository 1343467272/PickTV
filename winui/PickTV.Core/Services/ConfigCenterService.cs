using System;
using System.Collections.Generic;
using System.Linq;
using System.Net.Http;
using System.Text.Json;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 在线配置源
/// </summary>
public class OnlineConfigSource
{
    public string Id { get; set; } = string.Empty;
    public string Name { get; set; } = string.Empty;
    public string Description { get; set; } = string.Empty;
    public string Url { get; set; } = string.Empty;
    public string Author { get; set; } = string.Empty;
    public string Version { get; set; } = string.Empty;
    public string Category { get; set; } = string.Empty;
    public int Rating { get; set; }
    public int DownloadCount { get; set; }
    public DateTime UpdatedAt { get; set; }
    public List<string> Tags { get; set; } = new();
    public string? PreviewImage { get; set; }
}

/// <summary>
/// 配置中心服务 - 在线配置源市场
/// </summary>
public class ConfigCenterService
{
    private readonly HttpClient _httpClient;
    private readonly IDatabaseService _databaseService;
    private List<OnlineConfigSource> _cachedSources = new();

    // 配置源仓库 URL（可以是 GitHub、Gitee 或自建服务）
    private const string REPOSITORY_URL = "https://raw.githubusercontent.com/your-repo/picktv-configs/main/sources.json";

    public ConfigCenterService(HttpClient httpClient, IDatabaseService databaseService)
    {
        _httpClient = httpClient;
        _databaseService = databaseService;
    }

    /// <summary>
    /// 获取在线配置源列表
    /// </summary>
    public async Task<List<OnlineConfigSource>> GetOnlineSourcesAsync(bool forceRefresh = false)
    {
        if (_cachedSources.Any() && !forceRefresh)
        {
            return _cachedSources;
        }

        try
        {
            var response = await _httpClient.GetStringAsync(REPOSITORY_URL);
            var sources = JsonSerializer.Deserialize<List<OnlineConfigSource>>(response);

            if (sources != null)
            {
                _cachedSources = sources;
                return sources;
            }

            return new List<OnlineConfigSource>();
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取在线配置源失败: {ex.Message}");
            return new List<OnlineConfigSource>();
        }
    }

    /// <summary>
    /// 搜索配置源
    /// </summary>
    public async Task<List<OnlineConfigSource>> SearchSourcesAsync(string keyword)
    {
        var sources = await GetOnlineSourcesAsync();

        if (string.IsNullOrWhiteSpace(keyword))
        {
            return sources;
        }

        return sources.Where(s =>
            s.Name.Contains(keyword, StringComparison.OrdinalIgnoreCase) ||
            s.Description.Contains(keyword, StringComparison.OrdinalIgnoreCase) ||
            s.Tags.Any(t => t.Contains(keyword, StringComparison.OrdinalIgnoreCase))
        ).ToList();
    }

    /// <summary>
    /// 按分类筛选配置源
    /// </summary>
    public async Task<List<OnlineConfigSource>> GetSourcesByCategoryAsync(string category)
    {
        var sources = await GetOnlineSourcesAsync();
        return sources.Where(s => s.Category == category).ToList();
    }

    /// <summary>
    /// 获取热门配置源
    /// </summary>
    public async Task<List<OnlineConfigSource>> GetPopularSourcesAsync(int count = 10)
    {
        var sources = await GetOnlineSourcesAsync();
        return sources.OrderByDescending(s => s.DownloadCount)
                     .ThenByDescending(s => s.Rating)
                     .Take(count)
                     .ToList();
    }

    /// <summary>
    /// 安装配置源
    /// </summary>
    public async Task<bool> InstallSourceAsync(OnlineConfigSource onlineSource)
    {
        try
        {
            // 下载配置文件
            var configJson = await _httpClient.GetStringAsync(onlineSource.Url);

            // 解析配置
            var config = JsonSerializer.Deserialize<JsonElement>(configJson);

            // 创建 MediaSource
            var mediaSource = new MediaSource
            {
                Name = onlineSource.Name,
                Url = onlineSource.Url,
                Type = DetermineSourceType(config),
                ConfigJson = configJson,
                IsActive = true,
                CreatedAt = DateTime.Now,
                LastSyncedAt = DateTime.Now
            };

            // 保存到数据库
            await _databaseService.AddSourceAsync(mediaSource);

            // 增加下载计数（如果有服务端支持）
            await IncrementDownloadCountAsync(onlineSource.Id);

            return true;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"安装配置源失败: {ex.Message}");
            return false;
        }
    }

    /// <summary>
    /// 检查配置源更新
    /// </summary>
    public async Task<bool> CheckForUpdatesAsync(MediaSource localSource)
    {
        try
        {
            var onlineSources = await GetOnlineSourcesAsync();
            var onlineSource = onlineSources.FirstOrDefault(s => s.Url == localSource.Url);

            if (onlineSource == null)
            {
                return false;
            }

            // 下载最新配置
            var latestConfig = await _httpClient.GetStringAsync(onlineSource.Url);

            // 比较版本或内容
            if (latestConfig != localSource.ConfigJson)
            {
                return true; // 有更新
            }

            return false;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"检查更新失败: {ex.Message}");
            return false;
        }
    }

    /// <summary>
    /// 更新配置源
    /// </summary>
    public async Task<bool> UpdateSourceAsync(MediaSource localSource)
    {
        try
        {
            // 下载最新配置
            var latestConfig = await _httpClient.GetStringAsync(localSource.Url);

            // 更新本地配置
            localSource.ConfigJson = latestConfig;
            localSource.LastSyncedAt = DateTime.Now;

            await _databaseService.UpdateSourceAsync(localSource);

            return true;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"更新配置源失败: {ex.Message}");
            return false;
        }
    }

    /// <summary>
    /// 批量检查所有配置源的更新
    /// </summary>
    public async Task<List<MediaSource>> CheckAllSourcesForUpdatesAsync()
    {
        var sources = await _databaseService.GetSourcesAsync();
        var sourcesWithUpdates = new List<MediaSource>();

        foreach (var source in sources)
        {
            if (await CheckForUpdatesAsync(source))
            {
                sourcesWithUpdates.Add(source);
            }
        }

        return sourcesWithUpdates;
    }

    private string DetermineSourceType(JsonElement config)
    {
        // 根据配置内容判断类型
        if (config.TryGetProperty("type", out var typeElement))
        {
            return typeElement.GetString() ?? "vod";
        }

        // 默认为 VOD
        return "vod";
    }

    private async Task IncrementDownloadCountAsync(string sourceId)
    {
        // 如果有服务端 API 支持，可以增加下载计数
        // 这里只是占位实现
        await Task.CompletedTask;
    }

    /// <summary>
    /// 获取配置源分类列表
    /// </summary>
    public async Task<List<string>> GetCategoriesAsync()
    {
        var sources = await GetOnlineSourcesAsync();
        return sources.Select(s => s.Category)
                     .Distinct()
                     .OrderBy(c => c)
                     .ToList();
    }

    /// <summary>
    /// 评分配置源
    /// </summary>
    public async Task<bool> RateSourceAsync(string sourceId, int rating)
    {
        // 如果有服务端 API 支持，可以提交评分
        // 这里只是占位实现
        await Task.CompletedTask;
        return true;
    }
}

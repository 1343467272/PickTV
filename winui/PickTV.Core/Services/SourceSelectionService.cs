using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.Json;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 「当前订阅源」选择：应用只把当前源的站点呈现给首页/分类/搜索，
/// 避免多个源（一个 Node 源就有近百个站点）被拍平成一个大列表。
/// </summary>
public interface ISourceSelectionService
{
    /// <summary>当前源；没有启用源时返回 null。未显式选择过则回退到第一个启用源。</summary>
    Task<MediaSource?> GetCurrentSourceAsync();

    /// <summary>设置当前源（写入 AppSetting）。</summary>
    Task SetCurrentSourceAsync(int sourceId);

    /// <summary>当前源的站点（已过滤 Type 0-5），按配置顺序。</summary>
    Task<List<Site>> GetCurrentSitesAsync();

    /// <summary>当前源名称（用于 UI 展示）；没有源时返回空串。</summary>
    Task<string> GetCurrentSourceNameAsync();
}

public class SourceSelectionService : ISourceSelectionService
{
    /// <summary>AppSetting 键：当前订阅源 Id。</summary>
    public const string CurrentSourceSettingKey = "current.source.id";

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNameCaseInsensitive = true
    };

    private readonly IDatabaseService _databaseService;

    public SourceSelectionService(IDatabaseService databaseService)
    {
        _databaseService = databaseService;
    }

    public async Task<MediaSource?> GetCurrentSourceAsync()
    {
        var sources = await _databaseService.GetSourcesAsync();
        var active = sources.Where(source => source.IsActive).ToList();

        if (active.Count == 0)
        {
            return null;
        }

        var raw = await _databaseService.GetSettingAsync(CurrentSourceSettingKey);
        if (int.TryParse(raw, out var id))
        {
            var match = active.FirstOrDefault(source => source.Id == id);
            if (match != null)
            {
                return match;
            }
        }

        return active[0];
    }

    public async Task SetCurrentSourceAsync(int sourceId)
    {
        await _databaseService.SaveSettingAsync(CurrentSourceSettingKey, sourceId.ToString());
    }

    public async Task<List<Site>> GetCurrentSitesAsync()
    {
        var current = await GetCurrentSourceAsync();
        if (current == null || string.IsNullOrEmpty(current.ConfigJson))
        {
            return new List<Site>();
        }

        try
        {
            var config = JsonSerializer.Deserialize<VodConfig>(current.ConfigJson, JsonOptions);
            return config?.Sites?
                .Where(site => site.Type >= 0 && site.Type <= 5)
                .ToList() ?? new List<Site>();
        }
        catch
        {
            return new List<Site>();
        }
    }

    public async Task<string> GetCurrentSourceNameAsync()
    {
        var current = await GetCurrentSourceAsync();
        return current?.Name ?? string.Empty;
    }
}

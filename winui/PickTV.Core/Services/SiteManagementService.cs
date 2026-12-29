using PickTV.Core.Models;
using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.Json;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

/// <summary>
/// 站点管理服务 - 管理站点启用/禁用和分组
/// </summary>
public class SiteManagementService
{
    private readonly IDatabaseService _databaseService;
    private Dictionary<string, bool> _siteEnabledStates = new();
    private Dictionary<string, List<string>> _siteFavorites = new();

    public event EventHandler<Site>? SiteStateChanged;

    public SiteManagementService(IDatabaseService databaseService)
    {
        _databaseService = databaseService;
    }

    /// <summary>
    /// 初始化服务，加载站点状态
    /// </summary>
    public async Task InitializeAsync()
    {
        await LoadSiteStatesAsync();
    }

    /// <summary>
    /// 启用站点
    /// </summary>
    public async Task EnableSiteAsync(Site site)
    {
        var key = GetSiteKey(site);
        _siteEnabledStates[key] = true;
        await SaveSiteStatesAsync();
        SiteStateChanged?.Invoke(this, site);
    }

    /// <summary>
    /// 禁用站点
    /// </summary>
    public async Task DisableSiteAsync(Site site)
    {
        var key = GetSiteKey(site);
        _siteEnabledStates[key] = false;
        await SaveSiteStatesAsync();
        SiteStateChanged?.Invoke(this, site);
    }

    /// <summary>
    /// 切换站点启用状态
    /// </summary>
    public async Task ToggleSiteAsync(Site site)
    {
        var key = GetSiteKey(site);
        var currentState = IsSiteEnabled(site);
        _siteEnabledStates[key] = !currentState;
        await SaveSiteStatesAsync();
        SiteStateChanged?.Invoke(this, site);
    }

    /// <summary>
    /// 检查站点是否启用
    /// </summary>
    public bool IsSiteEnabled(Site site)
    {
        var key = GetSiteKey(site);
        return _siteEnabledStates.TryGetValue(key, out var enabled) ? enabled : true;
    }

    /// <summary>
    /// 添加站点到收藏
    /// </summary>
    public async Task AddToFavoritesAsync(string group, Site site)
    {
        if (!_siteFavorites.ContainsKey(group))
        {
            _siteFavorites[group] = new List<string>();
        }

        var key = GetSiteKey(site);
        if (!_siteFavorites[group].Contains(key))
        {
            _siteFavorites[group].Add(key);
            await SaveSiteStatesAsync();
        }
    }

    /// <summary>
    /// 从收藏移除站点
    /// </summary>
    public async Task RemoveFromFavoritesAsync(string group, Site site)
    {
        if (_siteFavorites.ContainsKey(group))
        {
            var key = GetSiteKey(site);
            _siteFavorites[group].Remove(key);
            await SaveSiteStatesAsync();
        }
    }

    /// <summary>
    /// 检查站点是否在收藏中
    /// </summary>
    public bool IsSiteInFavorites(string group, Site site)
    {
        if (!_siteFavorites.ContainsKey(group))
            return false;

        var key = GetSiteKey(site);
        return _siteFavorites[group].Contains(key);
    }

    /// <summary>
    /// 获取收藏的站点
    /// </summary>
    public List<string> GetFavoriteSites(string group)
    {
        return _siteFavorites.TryGetValue(group, out var sites) ? sites : new List<string>();
    }

    /// <summary>
    /// 根据分组获取站点
    /// </summary>
    public async Task<Dictionary<string, List<Site>>> GetSitesByGroupAsync()
    {
        var sources = await _databaseService.GetSourcesAsync();
        var activeSource = sources.FirstOrDefault(s => s.IsActive);

        if (activeSource == null || string.IsNullOrEmpty(activeSource.ConfigJson))
            return new Dictionary<string, List<Site>>();

        var config = JsonSerializer.Deserialize<VodConfig>(activeSource.ConfigJson);
        if (config == null)
            return new Dictionary<string, List<Site>>();

        var groups = new Dictionary<string, List<Site>>
        {
            ["4K资源"] = new List<Site>(),
            ["秒播资源"] = new List<Site>(),
            ["网盘资源"] = new List<Site>(),
            ["直播源"] = new List<Site>(),
            ["其他"] = new List<Site>()
        };

        foreach (var site in config.Sites.Where(s => s.Hide == 0))
        {
            var siteName = site.Name.ToLower();

            if (siteName.Contains("4k") || siteName.Contains("玩偶") || siteName.Contains("多多") ||
                siteName.Contains("虎斑") || siteName.Contains("木偶"))
            {
                groups["4K资源"].Add(site);
            }
            else if (siteName.Contains("秒播") || siteName.Contains("韩剧") || siteName.Contains("瓜子") ||
                     siteName.Contains("独播") || siteName.Contains("悦悦"))
            {
                groups["秒播资源"].Add(site);
            }
            else if (siteName.Contains("网盘") || siteName.Contains("115") || siteName.Contains("阿里") ||
                     siteName.Contains("云盘"))
            {
                groups["网盘资源"].Add(site);
            }
            else if (siteName.Contains("直播") || siteName.Contains("虎牙") || siteName.Contains("哔哩") ||
                     siteName.Contains("斗鱼") || site.Type == 2)
            {
                groups["直播源"].Add(site);
            }
            else
            {
                groups["其他"].Add(site);
            }
        }

        return groups;
    }

    /// <summary>
    /// 获取启用的站点列表
    /// </summary>
    public async Task<List<Site>> GetEnabledSitesAsync()
    {
        var sources = await _databaseService.GetSourcesAsync();
        var activeSource = sources.FirstOrDefault(s => s.IsActive);

        if (activeSource == null || string.IsNullOrEmpty(activeSource.ConfigJson))
            return new List<Site>();

        var config = JsonSerializer.Deserialize<VodConfig>(activeSource.ConfigJson);
        if (config == null)
            return new List<Site>();

        return config.Sites.Where(s => s.Hide == 0 && IsSiteEnabled(s)).ToList();
    }

    private string GetSiteKey(Site site)
    {
        return $"{site.Key}_{site.Name}";
    }

    private async Task LoadSiteStatesAsync()
    {
        try
        {
            var statesJson = await _databaseService.GetSettingAsync("site_enabled_states");
            if (!string.IsNullOrEmpty(statesJson))
            {
                _siteEnabledStates = JsonSerializer.Deserialize<Dictionary<string, bool>>(statesJson)
                    ?? new Dictionary<string, bool>();
            }

            var favoritesJson = await _databaseService.GetSettingAsync("site_favorites");
            if (!string.IsNullOrEmpty(favoritesJson))
            {
                _siteFavorites = JsonSerializer.Deserialize<Dictionary<string, List<string>>>(favoritesJson)
                    ?? new Dictionary<string, List<string>>();
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"加载站点状态失败: {ex.Message}");
        }
    }

    private async Task SaveSiteStatesAsync()
    {
        try
        {
            var statesJson = JsonSerializer.Serialize(_siteEnabledStates);
            await _databaseService.SaveSettingAsync("site_enabled_states", statesJson);

            var favoritesJson = JsonSerializer.Serialize(_siteFavorites);
            await _databaseService.SaveSettingAsync("site_favorites", favoritesJson);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"保存站点状态失败: {ex.Message}");
        }
    }
}

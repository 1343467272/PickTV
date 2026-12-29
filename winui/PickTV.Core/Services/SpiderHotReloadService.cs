using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

public interface ISpiderHotReloadService
{
    Task StartMonitoringAsync();
    Task StopMonitoringAsync();
    Task CheckUpdatesAsync();
    Task<bool> ReloadScriptAsync(string siteKey);
    bool IsMonitoring { get; }
    event EventHandler<ScriptReloadedEventArgs>? ScriptReloaded;
}

public class ScriptReloadedEventArgs : EventArgs
{
    public string SiteKey { get; set; } = string.Empty;
    public string SiteName { get; set; } = string.Empty;
    public bool Success { get; set; }
    public string? Error { get; set; }
}

public class SpiderHotReloadService : ISpiderHotReloadService
{
    private readonly INodeSourceManager _nodeSourceManager;
    private readonly IDatabaseService _databaseService;
    private Timer? _monitorTimer;
    private readonly Dictionary<string, Site> _monitoredSites;
    private readonly int _checkIntervalMinutes = 5;

    public bool IsMonitoring => _monitorTimer != null;

    public event EventHandler<ScriptReloadedEventArgs>? ScriptReloaded;

    public SpiderHotReloadService(
        INodeSourceManager nodeSourceManager,
        IDatabaseService databaseService)
    {
        _nodeSourceManager = nodeSourceManager;
        _databaseService = databaseService;
        _monitoredSites = new Dictionary<string, Site>();
    }

    public async Task StartMonitoringAsync()
    {
        if (IsMonitoring)
        {
            return;
        }

        await LoadMonitoredSitesAsync();

        _monitorTimer = new Timer(
            async _ => await CheckUpdatesAsync(),
            null,
            TimeSpan.FromMinutes(_checkIntervalMinutes),
            TimeSpan.FromMinutes(_checkIntervalMinutes)
        );
    }

    public Task StopMonitoringAsync()
    {
        _monitorTimer?.Dispose();
        _monitorTimer = null;
        return Task.CompletedTask;
    }

    public async Task CheckUpdatesAsync()
    {
        var sites = _monitoredSites.Values.ToList();

        foreach (var site in sites)
        {
            var manifest = site.NodeManifest;
            if (string.IsNullOrWhiteSpace(manifest))
            {
                continue;
            }

            try
            {
                // 清单未变化时开销极小（只下载 32 字节清单）。
                await _nodeSourceManager.CheckForUpdateAsync(manifest!);

                ScriptReloaded?.Invoke(this, new ScriptReloadedEventArgs
                {
                    SiteKey = site.Key,
                    SiteName = site.Name,
                    Success = true
                });
            }
            catch (Exception ex)
            {
                ScriptReloaded?.Invoke(this, new ScriptReloadedEventArgs
                {
                    SiteKey = site.Key,
                    SiteName = site.Name,
                    Success = false,
                    Error = ex.Message
                });
            }
        }
    }

    public async Task<bool> ReloadScriptAsync(string siteKey)
    {
        if (!_monitoredSites.TryGetValue(siteKey, out var site))
        {
            return false;
        }

        var manifest = site.NodeManifest;
        if (string.IsNullOrWhiteSpace(manifest))
        {
            return false;
        }

        try
        {
            await _nodeSourceManager.CheckForUpdateAsync(manifest!);

            ScriptReloaded?.Invoke(this, new ScriptReloadedEventArgs
            {
                SiteKey = site.Key,
                SiteName = site.Name,
                Success = true
            });

            return true;
        }
        catch (Exception ex)
        {
            ScriptReloaded?.Invoke(this, new ScriptReloadedEventArgs
            {
                SiteKey = site.Key,
                SiteName = site.Name,
                Success = false,
                Error = ex.Message
            });

            return false;
        }
    }

    private async Task LoadMonitoredSitesAsync()
    {
        _monitoredSites.Clear();

        var sites = await _databaseService.GetSitesAsync();
        var nodeSites = sites.Where(s => s.Type == 3 && !string.IsNullOrWhiteSpace(s.NodeManifest));

        foreach (var site in nodeSites)
        {
            _monitoredSites[site.Key] = site;
        }
    }
}

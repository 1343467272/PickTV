using CommunityToolkit.Mvvm.ComponentModel;
using PickTV.Core.Models;
using PickTV.Core.Services;
using System;
using System.Collections.ObjectModel;
using System.Linq;
using System.Text.Json;
using System.Threading.Tasks;

namespace PickTV.WinUI.ViewModels;

/// <summary>
/// 订阅管理（对齐 AinanPlayer 的 SubscriptionPage 行为）：
/// 添加/切换/重命名/刷新/删除订阅源，并展示当前激活源的站点列表。
/// 复用 PickTV 现有的 <see cref="ISourceLoader"/> + <see cref="IDatabaseService"/> 数据层。
/// </summary>
public partial class SubscriptionViewModel : ObservableObject
{
    private readonly IDatabaseService _databaseService;
    private readonly ISourceLoader _sourceLoader;
    private readonly ICredentialService _credentialService;
    private readonly ISourceSelectionService? _sourceSelection;

    [ObservableProperty]
    private ObservableCollection<SubscriptionItem> _subscriptions = new();

    [ObservableProperty]
    private ObservableCollection<Site> _currentSites = new();

    [ObservableProperty]
    private bool _isBusy;

    [ObservableProperty]
    private string _statusMessage = string.Empty;

    public SubscriptionViewModel(
        IDatabaseService databaseService,
        ISourceLoader sourceLoader,
        ICredentialService credentialService,
        ISourceSelectionService? sourceSelection = null)
    {
        _databaseService = databaseService;
        _sourceLoader = sourceLoader;
        _credentialService = credentialService;
        _sourceSelection = sourceSelection;
    }

    public string SiteCountText => Subscriptions.Count == 0 ? "尚无订阅源" : $"共 {Subscriptions.Count} 条";

    public string SitesHeaderText => CurrentSites.Count == 0
        ? "当前激活源包含站点列表"
        : $"当前激活源包含站点列表 ({CurrentSites.Count} 个)";

    public async Task LoadAsync()
    {
        var sources = await _databaseService.GetSourcesAsync();
        var current = _sourceSelection != null ? await _sourceSelection.GetCurrentSourceAsync() : null;

        // 原地更新，不要 Clear+Add：ListView 复用容器时，重建集合会让 RadioButton 保留用户
        // 点出来的本地勾选值，于是“点一下数据切了但单选框不动，要点第二下”。
        var incoming = new System.Collections.Generic.HashSet<int>();
        foreach (var source in sources)
        {
            incoming.Add(source.Id);

            var item = Subscriptions.FirstOrDefault(i => i.Id == source.Id);
            if (item == null)
            {
                item = new SubscriptionItem(source);
                Subscriptions.Add(item);
            }
            else
            {
                item.Apply(source);
            }

            item.Source.IsCurrent = current != null && source.Id == current.Id;
            item.SiteCount = CountSites(source);
            item.NotifyDerived();
        }

        for (var i = Subscriptions.Count - 1; i >= 0; i--)
        {
            if (!incoming.Contains(Subscriptions[i].Id))
            {
                Subscriptions.RemoveAt(i);
            }
        }

        CurrentSites.Clear();
        if (_sourceSelection != null)
        {
            foreach (var site in await _sourceSelection.GetCurrentSitesAsync())
            {
                CurrentSites.Add(site);
            }
        }

        OnPropertyChanged(nameof(SiteCountText));
        OnPropertyChanged(nameof(SitesHeaderText));
        StatusMessage = $"共 {Subscriptions.Count} 条订阅源";
    }

    /// <summary>添加订阅并在成功后切换为当前源。</summary>
    public async Task<string> AddAndSwitchAsync(string url, bool trusted)
    {
        var address = SourceAddress.Parse(url);
        var existing = Subscriptions.FirstOrDefault(
            item => string.Equals(item.Url, address.CleanUrl, StringComparison.OrdinalIgnoreCase));
        if (existing != null)
        {
            await SetCurrentAsync(existing.Source);
            return $"订阅源已存在，已切换至「{existing.Name}」。";
        }

        if (address.HasCredentials)
        {
            _credentialService.SaveCredential(address.CleanUrl, address.Username, address.Password, trusted);
        }
        else if (trusted)
        {
            _credentialService.SaveTrust(address.CleanUrl, true);
        }

        var source = await _sourceLoader.LoadSourceAsync(url, trusted);
        if (_sourceSelection != null)
        {
            await _sourceSelection.SetCurrentSourceAsync(source.Id);
        }

        await LoadAsync();
        return $"已添加并切换到「{source.Name}」，共 {CountSites(source)} 个站点。";
    }

    public async Task<string> SwitchAsync(SubscriptionItem item)
    {
        await SetCurrentAsync(item.Source);
        return $"已切换至「{item.Name}」，共 {item.SiteCount} 个站点。";
    }

    private async Task SetCurrentAsync(MediaSource source)
    {
        if (!source.IsActive)
        {
            source.IsActive = true;
            await _databaseService.UpdateSourceAsync(source);
        }

        if (_sourceSelection != null)
        {
            await _sourceSelection.SetCurrentSourceAsync(source.Id);
        }

        await LoadAsync();
    }

    public async Task<string> RenameAsync(SubscriptionItem item, string name)
    {
        item.Name = name;
        await _databaseService.UpdateSourceAsync(item.Source);
        await LoadAsync();
        return $"订阅源已重命名为「{name}」。";
    }

    public async Task<string> RefreshAsync(SubscriptionItem item)
    {
        await _sourceLoader.SyncSourceAsync(item.Source);
        await LoadAsync();
        return $"已刷新「{item.Name}」。";
    }

    public async Task<string> RefreshAllAsync()
    {
        var success = 0;
        var failed = 0;
        foreach (var item in Subscriptions.ToList())
        {
            try
            {
                await _sourceLoader.SyncSourceAsync(item.Source);
                success++;
            }
            catch
            {
                failed++;
            }
        }

        await LoadAsync();
        return failed == 0
            ? $"已成功刷新全部 {success} 个订阅源。"
            : $"已刷新 {success} 个订阅源，{failed} 个失败。";
    }

    public async Task<string> DeleteAsync(SubscriptionItem item)
    {
        await _databaseService.DeleteSourceAsync(item.Id);
        if (!string.IsNullOrEmpty(item.Url))
        {
            _credentialService.RemoveCredential(item.Url);
        }

        await LoadAsync();
        return $"已删除「{item.Name}」。";
    }

    private static int CountSites(MediaSource source)
    {
        if (string.IsNullOrEmpty(source.ConfigJson))
        {
            return 0;
        }

        try
        {
            var options = new JsonSerializerOptions { PropertyNameCaseInsensitive = true };
            var config = JsonSerializer.Deserialize<VodConfig>(source.ConfigJson, options);
            return config?.Sites?.Count ?? 0;
        }
        catch
        {
            return 0;
        }
    }
}

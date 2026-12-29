using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Microsoft.UI.Xaml;
using PickTV.Player.Services;

namespace PickTV.WinUI.ViewModels;

/// <summary>
/// 「mpv-Yaozhi 版本管理」对话框的视图模型：合并内置 / 已安装 / 在线版本，
/// 支持下载安装、切换（升级/降级）与删除。
/// </summary>
public partial class MpvVersionViewModel : ObservableObject
{
    private readonly MpvVersionManager _manager;
    private CancellationTokenSource? _cancellation;

    public MpvVersionViewModel(MpvVersionManager manager)
    {
        _manager = manager;
    }

    public ObservableCollection<MpvVersionItem> Versions { get; } = new();

    [ObservableProperty]
    private string _currentVersionText = "正在读取当前版本…";

    [ObservableProperty]
    private string _statusMessage = string.Empty;

    [ObservableProperty]
    [NotifyPropertyChangedFor(nameof(IsNotBusy))]
    private bool _isBusy;

    [ObservableProperty]
    private double _progressPercent;

    [ObservableProperty]
    private bool _progressIndeterminate;

    [ObservableProperty]
    private string _progressText = string.Empty;

    [ObservableProperty]
    private bool _progressVisible;

    [ObservableProperty]
    private string _routeMessage = string.Empty;

    public bool IsNotBusy => !IsBusy;

    /// <summary>刷新版本列表（启动对话框时调用）。</summary>
    public async Task LoadAsync(bool keepStatus = false, bool forceRefresh = false)
    {
        if (IsBusy)
        {
            return;
        }

        IsBusy = true;
        if (!keepStatus)
        {
            StatusMessage = "正在获取在线版本…";
        }

        try
        {
            var bundled = _manager.GetBundledVersion();
            var installed = _manager.GetInstalledVersions();
            var active = _manager.GetActiveVersion();

            IReadOnlyList<MpvVersionInfo> remote = Array.Empty<MpvVersionInfo>();
            var remoteOk = false;
            try
            {
                remote = await _manager.GetRemoteVersionsAsync(forceRefresh);
                remoteOk = true;
            }
            catch (Exception ex)
            {
                StatusMessage = "获取在线版本失败：" + ex.Message;
            }

            BuildVersions(bundled, installed, remote, active);

            RouteMessage = remoteOk && !string.IsNullOrWhiteSpace(_manager.LastRouteDescription)
                ? "GitHub 访问：" + _manager.LastRouteDescription
                : string.Empty;

            if (remoteOk && (string.IsNullOrWhiteSpace(StatusMessage) || StatusMessage == "正在获取在线版本…"))
            {
                StatusMessage = remote.Count == 0 ? "未获取到在线版本" : string.Empty;
            }
        }
        catch (Exception ex)
        {
            StatusMessage = "加载版本列表失败：" + ex.Message;
        }
        finally
        {
            IsBusy = false;
        }
    }

    [RelayCommand]
    private async Task RefreshAsync()
    {
        // 手动刷新时绕过缓存，强制重新走一遍网络通道。
        await LoadAsync(forceRefresh: true);
    }

    [RelayCommand]
    private void Cancel()
    {
        _cancellation?.Cancel();
    }

    /// <summary>列表主按钮：未安装则下载安装，已安装则切换。</summary>
    internal async Task RunPrimaryAsync(MpvVersionItem item)
    {
        if (IsBusy || item == null)
        {
            return;
        }

        if (item.Info.IsInstalled)
        {
            await ActivateAsync(item.Info);
        }
        else
        {
            await InstallAsync(item.Info);
        }
    }

    public async Task InstallAsync(MpvVersionInfo info)
    {
        if (IsBusy)
        {
            return;
        }

        IsBusy = true;
        ProgressVisible = true;
        ProgressPercent = 0;
        ProgressIndeterminate = false;
        ProgressText = "准备下载…";
        StatusMessage = string.Empty;
        var cancellation = new CancellationTokenSource();
        _cancellation = cancellation;

        var progress = new Progress<MpvVersionProgress>(value =>
        {
            ProgressText = string.IsNullOrWhiteSpace(value.Detail)
                ? value.Stage
                : $"{value.Stage} · {value.Detail}";
            if (value.Percentage >= 0)
            {
                ProgressIndeterminate = false;
                ProgressPercent = value.Percentage;
            }
            else
            {
                ProgressIndeterminate = true;
            }
        });

        try
        {
            var installed = await _manager.InstallAsync(info, progress, cancellation.Token);
            await _manager.ActivateAsync(installed);
            StatusMessage = $"已安装并切换到 {installed.DisplayName}，下次播放生效";
        }
        catch (OperationCanceledException)
        {
            StatusMessage = "已取消安装";
        }
        catch (Exception ex)
        {
            StatusMessage = "安装失败：" + ex.Message;
        }
        finally
        {
            cancellation.Dispose();
            _cancellation = null;
            IsBusy = false;
            ProgressVisible = false;
        }

        await LoadAsync(keepStatus: true);
    }

    public async Task ActivateAsync(MpvVersionInfo info)
    {
        if (IsBusy)
        {
            return;
        }

        IsBusy = true;
        try
        {
            await _manager.ActivateAsync(info);
            StatusMessage = $"已切换到 {info.DisplayName}，下次播放生效";
        }
        catch (Exception ex)
        {
            StatusMessage = "切换失败：" + ex.Message;
        }
        finally
        {
            IsBusy = false;
        }

        await LoadAsync(keepStatus: true);
    }

    public async Task RemoveVersionAsync(MpvVersionItem item)
    {
        if (IsBusy || item == null)
        {
            return;
        }

        try
        {
            _manager.Remove(item.Info);
            StatusMessage = $"已删除 {item.Info.DisplayName}";
        }
        catch (Exception ex)
        {
            StatusMessage = "删除失败：" + ex.Message;
        }

        await LoadAsync(keepStatus: true);
    }

    private void BuildVersions(
        MpvVersionInfo? bundled,
        IReadOnlyList<MpvVersionInfo> installed,
        IReadOnlyList<MpvVersionInfo> remote,
        MpvVersionInfo? active)
    {
        Versions.Clear();

        CurrentVersionText = active == null
            ? "当前使用：设置中手动指定的 mpv.exe（不在版本管理范围）"
            : $"当前使用：{active.DisplayName}";

        var ordered = new List<MpvVersionInfo>();

        if (bundled != null)
        {
            bundled.IsActive = IsActiveMatch(bundled, active);
            ordered.Add(bundled);
        }

        var installedVersions = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var version in installed.OrderByDescending(v => v.PublishedAt ?? DateTimeOffset.MinValue))
        {
            installedVersions.Add(version.Version);
            version.IsActive = IsActiveMatch(version, active);
            ordered.Add(version);
        }

        foreach (var version in remote.OrderByDescending(v => v.PublishedAt ?? DateTimeOffset.MinValue))
        {
            if (installedVersions.Contains(version.Version))
            {
                continue;
            }

            version.IsInstalled = false;
            version.IsActive = false;
            ordered.Add(version);
        }

        foreach (var version in ordered)
        {
            Versions.Add(new MpvVersionItem(version, ComputeRelation(version, active), this));
        }
    }

    private static bool IsActiveMatch(MpvVersionInfo candidate, MpvVersionInfo? active)
    {
        if (active == null)
        {
            return false;
        }

        if (candidate.IsBundled || active.IsBundled)
        {
            return candidate.IsBundled && active.IsBundled;
        }

        if (!string.IsNullOrWhiteSpace(candidate.Id) &&
            string.Equals(candidate.Id, active.Id, StringComparison.OrdinalIgnoreCase))
        {
            return true;
        }

        return !string.IsNullOrWhiteSpace(candidate.InstallPath) &&
               !string.IsNullOrWhiteSpace(active.InstallPath) &&
               string.Equals(candidate.InstallPath, active.InstallPath, StringComparison.OrdinalIgnoreCase);
    }

    private static string ComputeRelation(MpvVersionInfo candidate, MpvVersionInfo? active)
    {
        if (active == null || candidate.IsActive || candidate.IsBundled)
        {
            return string.Empty;
        }

        if (candidate.PublishedAt == null || active.PublishedAt == null)
        {
            return string.Empty;
        }

        if (candidate.PublishedAt > active.PublishedAt)
        {
            return "可升级";
        }

        if (candidate.PublishedAt < active.PublishedAt)
        {
            return "可降级";
        }

        return string.Empty;
    }
}

/// <summary>版本列表里的一项（不可变快照，操作后由视图模型整体重建）。</summary>
public sealed partial class MpvVersionItem : ObservableObject
{
    private readonly MpvVersionViewModel _owner;
    private readonly bool _canPrimary;

    public MpvVersionItem(MpvVersionInfo info, string relation, MpvVersionViewModel owner)
    {
        Info = info;
        _owner = owner;

        DisplayName = info.IsBundled
            ? info.DisplayName
            : (string.IsNullOrWhiteSpace(info.DisplayName) ? $"mpv-Yaozhi {info.Version}" : info.DisplayName);

        var details = new List<string>();
        details.Add(info.IsBundled ? "内置（随应用分发）" : info.IsInstalled ? "已安装" : "未安装");
        if (info.PublishedAt.HasValue)
        {
            details.Add(info.PublishedAt.Value.LocalDateTime.ToString("yyyy-MM-dd"));
        }
        if (info.SizeBytes > 0)
        {
            details.Add($"{info.SizeBytes / 1048576.0:F0} MB");
        }
        if (info.IsPrerelease)
        {
            details.Add("预览版");
        }
        DetailText = string.Join(" · ", details);

        if (info.IsActive)
        {
            PrimaryButtonText = "使用中";
            _canPrimary = false;
        }
        else if (info.IsInstalled)
        {
            PrimaryButtonText = info.IsBundled ? "使用内置版本" : "使用";
            _canPrimary = true;
        }
        else
        {
            PrimaryButtonText = "下载并安装";
            _canPrimary = true;
        }

        BadgeText = info.IsActive ? "使用中" : string.Empty;
        BadgeVisibility = info.IsActive ? Visibility.Visible : Visibility.Collapsed;
        RelationText = relation;
        RelationVisibility = string.IsNullOrEmpty(relation) ? Visibility.Collapsed : Visibility.Visible;
        RemoveVisibility = info.IsInstalled && !info.IsBundled && !info.IsActive
            ? Visibility.Visible
            : Visibility.Collapsed;
    }

    public MpvVersionInfo Info { get; }

    public string DisplayName { get; }

    public string DetailText { get; }

    public string BadgeText { get; }

    public Visibility BadgeVisibility { get; }

    public string RelationText { get; }

    public Visibility RelationVisibility { get; }

    public string PrimaryButtonText { get; }

    public Visibility RemoveVisibility { get; }

    private bool CanPrimary() => _canPrimary;

    [RelayCommand(CanExecute = nameof(CanPrimary))]
    private async Task PrimaryAsync()
    {
        await _owner.RunPrimaryAsync(this);
    }

    [RelayCommand]
    private async Task RemoveAsync()
    {
        await _owner.RemoveVersionAsync(this);
    }
}

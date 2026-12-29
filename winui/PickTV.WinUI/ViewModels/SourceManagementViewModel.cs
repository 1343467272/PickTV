using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Microsoft.UI.Xaml.Controls;
using PickTV.Core.Models;
using PickTV.Core.Services;
using PickTV.WinUI.Services;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.Threading.Tasks;

namespace PickTV.WinUI.ViewModels;

public partial class SourceManagementViewModel : ObservableObject
{
    private readonly IDatabaseService _databaseService;
    private readonly ISourceLoader _sourceLoader;
    private readonly ICredentialService _credentialService;
    private readonly INotificationService _notificationService;
    private readonly INodeSourceManager? _nodeSourceManager;
    private readonly ISourceSelectionService? _sourceSelection;

    /// <summary>
    /// 已落库的启用状态快照。ToggleSwitch 的 Toggled 对程序化赋值（x:Bind 渲染）同样触发，
    /// 用快照判断“值没有真正变化”，避免列表渲染时把 IsActive 反转写库。
    /// </summary>
    private readonly Dictionary<int, bool> _persistedStates = new();

    [ObservableProperty]
    private ObservableCollection<MediaSource> _sources = new();

    [ObservableProperty]
    private bool _isLoading;

    [ObservableProperty]
    private string? _statusMessage;

    public SourceManagementViewModel(
        IDatabaseService databaseService,
        ISourceLoader sourceLoader,
        ICredentialService credentialService,
        INotificationService notificationService,
        INodeSourceManager? nodeSourceManager = null,
        ISourceSelectionService? sourceSelection = null)
    {
        _databaseService = databaseService;
        _sourceLoader = sourceLoader;
        _credentialService = credentialService;
        _notificationService = notificationService;
        _nodeSourceManager = nodeSourceManager;
        _sourceSelection = sourceSelection;
    }

    [RelayCommand]
    private async Task LoadSourcesAsync()
    {
        IsLoading = true;
        StatusMessage = "加载配置源...";

        try
        {
            var sources = await _databaseService.GetSourcesAsync();

            // 标记「当前订阅源」（首页/分类/搜索只展示它的站点）
            var currentId = 0;
            if (_sourceSelection != null)
            {
                var current = await _sourceSelection.GetCurrentSourceAsync();
                currentId = current?.Id ?? 0;
            }

            // 先建立快照，再填充集合：列表渲染时 x:Bind 赋值触发的 Toggled 会被识别为“无变化”。
            _persistedStates.Clear();
            foreach (var source in sources)
            {
                _persistedStates[source.Id] = source.IsActive;
                source.IsCurrent = source.Id == currentId;
            }

            Sources.Clear();
            foreach (var source in sources)
            {
                Sources.Add(source);
            }

            StatusMessage = currentId != 0
                ? $"已加载 {sources.Count} 个配置源（当前源 Id={currentId}）"
                : $"已加载 {sources.Count} 个配置源";
        }
        catch (Exception ex)
        {
            StatusMessage = $"加载失败: {ex.Message}";
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private async Task AddSourceAsync()
    {
        // 此方法将在 View 中调用对话框后，使用对话框返回的 URL
        StatusMessage = "准备添加新配置源...";
        await Task.CompletedTask;
    }

    public async Task AddSourceFromDialogAsync(string url, bool isTrusted)
    {
        IsLoading = true;
        StatusMessage = "正在加载配置源...";

        try
        {
            // 解析 URL 提取凭据
            var address = SourceAddress.Parse(url);

            // 如果有凭据，保存到凭据服务（同时持久化信任标记）
            if (address.HasCredentials)
            {
                _credentialService.SaveCredential(
                    address.CleanUrl,
                    address.Username,
                    address.Password,
                    isTrusted);
            }
            else if (isTrusted)
            {
                _credentialService.SaveTrust(address.CleanUrl, true);
            }

            // 加载配置源
            var source = await _sourceLoader.LoadSourceAsync(url, isTrusted);

            // 刷新列表
            await LoadSourcesAsync();

            var siteCount = CountSites(source);
            StatusMessage = siteCount > 0
                ? $"成功添加配置源: {source.Name}（{siteCount} 个站点）"
                : $"成功添加配置源: {source.Name}";

            await _notificationService.ShowSuccessAsync(
                siteCount > 0
                    ? $"配置源 '{source.Name}' 已成功添加，共 {siteCount} 个站点。"
                    : $"配置源 '{source.Name}' 已成功添加",
                "添加成功");
        }
        catch (NodeSourceException ex)
        {
            StatusMessage = $"添加失败: {ex.Message}";
            await _notificationService.ShowErrorAsync(BuildNodeErrorMessage(ex), "无法添加 Node 点播源");
        }
        catch (System.NotSupportedException ex)
        {
            StatusMessage = $"不支持的源类型: {ex.Message}";
            await _notificationService.ShowWarningAsync(
                ex.Message.Contains("Node.js")
                    ? "此源需要 Node.js 支持。请确保已随应用打包 Node.js 运行时后重试。"
                    : ex.Message,
                "不支持的源类型");
        }
        catch (System.Exception ex)
        {
            StatusMessage = $"添加失败: {ex.Message}";
            await _notificationService.ShowErrorAsync($"无法添加配置源：{ex.Message}\n\n请检查 URL 是否正确，网络是否正常。", "添加失败");
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private async Task SyncSourceAsync(MediaSource source)
    {
        if (source == null) return;

        IsLoading = true;
        StatusMessage = $"正在同步 {source.Name}...";

        try
        {
            await _sourceLoader.SyncSourceAsync(source);
            await LoadSourcesAsync();
            StatusMessage = $"同步成功: {source.Name}";
            await _notificationService.ShowSuccessAsync($"配置源 '{source.Name}' 已同步", "同步成功");
        }
        catch (NodeSourceException ex)
        {
            StatusMessage = $"同步失败: {ex.Message}";
            await _notificationService.ShowErrorAsync(BuildNodeErrorMessage(ex), "同步失败");
        }
        catch (System.Exception ex)
        {
            StatusMessage = $"同步失败: {ex.Message}";
            await _notificationService.ShowErrorAsync($"同步失败：{ex.Message}", "同步失败");
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private async Task DeleteSourceAsync(MediaSource source)
    {
        if (source == null) return;

        // 确认删除
        var confirmed = await _notificationService.ShowConfirmAsync(
            $"确定要删除配置源 '{source.Name}' 吗？此操作不可恢复。",
            "确认删除");

        if (!confirmed) return;

        IsLoading = true;
        StatusMessage = $"正在删除 {source.Name}...";

        try
        {
            await _databaseService.DeleteSourceAsync(source.Id);
            Sources.Remove(source);
            _persistedStates.Remove(source.Id);

            if (source.Type == "node" && _nodeSourceManager != null)
            {
                try
                {
                    await _nodeSourceManager.StopAsync();
                }
                catch
                {
                    // 停宿主失败不影响删除结果。
                }
            }

            // 同时删除关联的凭据
            if (!string.IsNullOrEmpty(source.Url))
            {
                _credentialService.RemoveCredential(source.Url);
            }

            StatusMessage = $"已删除: {source.Name}";
            await _notificationService.ShowSuccessAsync($"配置源 '{source.Name}' 已删除", "删除成功");
        }
        catch (System.Exception ex)
        {
            StatusMessage = $"删除失败: {ex.Message}";
            await _notificationService.ShowErrorAsync($"删除失败：{ex.Message}", "删除失败");
        }
        finally
        {
            IsLoading = false;
        }
    }

    /// <summary>
    /// 由 ToggleSwitch.Toggled 调用。source.IsActive 已由 View 同步为开关的新值；
    /// 这里只负责“确实变化时”持久化，绝不自行取反。
    /// </summary>
    [RelayCommand]
    private async Task ToggleSourceAsync(MediaSource source)
    {
        if (source == null) return;

        if (_persistedStates.TryGetValue(source.Id, out var persisted) && persisted == source.IsActive)
        {
            // 绑定/重绘触发的 Toggled：状态未变化，忽略。
            return;
        }

        _persistedStates[source.Id] = source.IsActive;

        try
        {
            await _databaseService.UpdateSourceAsync(source);

            if (!source.IsActive && source.Type == "node" && _nodeSourceManager != null)
            {
                try
                {
                    await _nodeSourceManager.StopAsync();
                }
                catch
                {
                    // 停宿主失败不影响状态持久化。
                }
            }

            StatusMessage = $"{source.Name} 已{(source.IsActive ? "启用" : "禁用")}";
        }
        catch (Exception ex)
        {
            StatusMessage = $"更新状态失败: {ex.Message}";
        }
    }

    /// <summary>把某个源设为「当前订阅源」：首页/分类/搜索只加载它的站点。</summary>
    [RelayCommand]
    private async Task SetCurrentSourceAsync(MediaSource source)
    {
        if (source == null || _sourceSelection == null)
        {
            return;
        }

        try
        {
            await _sourceSelection.SetCurrentSourceAsync(source.Id);

            if (!source.IsActive)
            {
                source.IsActive = true;
                await _databaseService.UpdateSourceAsync(source);
                _persistedStates[source.Id] = true;
            }

            await LoadSourcesAsync();
            StatusMessage = $"当前订阅源已切换为: {source.Name}";
            await _notificationService.ShowSuccessAsync($"当前订阅源已切换为 '{source.Name}'", "切换成功");
        }
        catch (Exception ex)
        {
            StatusMessage = $"切换当前源失败: {ex.Message}";
        }
    }

    [RelayCommand]
    private async Task RefreshAllAsync()
    {
        IsLoading = true;
        StatusMessage = "正在刷新所有配置源...";

        try
        {
            int successCount = 0;
            int failCount = 0;

            foreach (var source in Sources)
            {
                try
                {
                    await _sourceLoader.SyncSourceAsync(source);
                    successCount++;
                }
                catch
                {
                    failCount++;
                }
            }

            await LoadSourcesAsync();
            StatusMessage = $"刷新完成: {successCount} 成功, {failCount} 失败";

            if (failCount == 0)
            {
                await _notificationService.ShowSuccessAsync($"已刷新 {successCount} 个配置源", "刷新成功");
            }
            else
            {
                await _notificationService.ShowWarningAsync($"{successCount} 成功, {failCount} 失败", "刷新完成");
            }
        }
        catch (Exception ex)
        {
            StatusMessage = $"刷新失败: {ex.Message}";
            await _notificationService.ShowErrorAsync($"刷新失败：{ex.Message}", "刷新失败");
        }
        finally
        {
            IsLoading = false;
        }
    }

    public string GetSourceDisplayInfo(MediaSource source)
    {
        if (source.LastSyncedAt.HasValue)
        {
            var timeSpan = DateTime.UtcNow - source.LastSyncedAt.Value;
            string timeAgo;

            if (timeSpan.TotalMinutes < 1)
                timeAgo = "刚刚";
            else if (timeSpan.TotalHours < 1)
                timeAgo = $"{(int)timeSpan.TotalMinutes} 分钟前";
            else if (timeSpan.TotalDays < 1)
                timeAgo = $"{(int)timeSpan.TotalHours} 小时前";
            else
                timeAgo = $"{(int)timeSpan.TotalDays} 天前";

            return $"最后同步: {timeAgo}";
        }

        return "未同步";
    }

    private static int CountSites(MediaSource source)
    {
        if (string.IsNullOrEmpty(source.ConfigJson))
        {
            return 0;
        }

        try
        {
            var options = new System.Text.Json.JsonSerializerOptions { PropertyNameCaseInsensitive = true };
            var config = System.Text.Json.JsonSerializer.Deserialize<VodConfig>(source.ConfigJson, options);
            return config?.Sites?.Count ?? 0;
        }
        catch
        {
            return 0;
        }
    }

    private static string BuildNodeErrorMessage(NodeSourceException ex)
    {
        if (ex.StatusCode is 401 or 403)
        {
            return $"鉴权失败（HTTP {ex.StatusCode}）：请确认 URL 中的用户名/密码正确后重新添加。";
        }

        return ex.Stage switch
        {
            "下载" => $"下载 Node 点播源失败：{ex.Message}",
            "校验" => $"脚本校验失败：{ex.Message}",
            "启动" => $"Node 宿主启动失败：{ex.Message}\n\n请确认已随应用打包 Node.js，并检查 %LOCALAPPDATA%\\PickTV\\node-source 下的 node.log。",
            "配置" => ex.Message,
            _ => ex.Message
        };
    }
}

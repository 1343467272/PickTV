using System;
using System.Collections.ObjectModel;
using System.Threading.Tasks;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using PickTV.Core.Models;
using PickTV.Core.Services;
using PickTV.WinUI.Services;

namespace PickTV.WinUI.ViewModels;

public partial class PushViewModel : ObservableObject
{
    private readonly PushService _pushService;
    private readonly INavigationService _navigationService;

    [ObservableProperty]
    private ObservableCollection<PushItem> _pushHistory = new();

    [ObservableProperty]
    private bool _isServiceRunning;

    [ObservableProperty]
    private bool _isEmpty = true;

    [ObservableProperty]
    private string? _statusMessage;

    [ObservableProperty]
    private bool _hasMessage;

    [ObservableProperty]
    private bool _autoPlayEnabled;

    public event EventHandler<PushItem>? AutoPlayRequested;

    public PushViewModel(INavigationService navigationService)
    {
        _navigationService = navigationService;

        // 创建推送配置
        var config = new PushConfiguration
        {
            IsEnabled = true,
            Port = 9978,
            AutoPlay = false,
            HistoryRetentionDays = 30
        };

        _pushService = new PushService(config);
        _pushService.PushReceived += OnPushReceived;
        _pushService.AutoPlayRequested += OnAutoPlayRequested;
        _autoPlayEnabled = config.AutoPlay;
    }

    public async Task InitializeAsync()
    {
        try
        {
            await _pushService.StartAsync();
            IsServiceRunning = true;
            StatusMessage = "推送服务已启动";
            HasMessage = true;

            // 加载历史记录
            LoadHistory();
        }
        catch (Exception ex)
        {
            StatusMessage = $"启动推送服务失败: {ex.Message}";
            HasMessage = true;
        }
    }

    private void OnPushReceived(object? sender, PushItem pushItem)
    {
        // 在 UI 线程上更新
        Microsoft.UI.Dispatching.DispatcherQueue.GetForCurrentThread()?.TryEnqueue(() =>
        {
            PushHistory.Insert(0, pushItem);
            IsEmpty = PushHistory.Count == 0;
            StatusMessage = $"收到新推送: {pushItem.Title}";
            HasMessage = true;
        });
    }

    private void OnAutoPlayRequested(object? sender, PushItem pushItem)
    {
        // 在 UI 线程上触发自动播放
        Microsoft.UI.Dispatching.DispatcherQueue.GetForCurrentThread()?.TryEnqueue(() =>
        {
            AutoPlayRequested?.Invoke(this, pushItem);
            StatusMessage = $"自动播放: {pushItem.Title}";
            HasMessage = true;
        });
    }

    private void LoadHistory()
    {
        var history = _pushService.GetHistory();
        PushHistory.Clear();

        foreach (var item in history)
        {
            PushHistory.Add(item);
        }

        IsEmpty = PushHistory.Count == 0;
    }

    [RelayCommand]
    private async Task ToggleServiceAsync()
    {
        try
        {
            if (IsServiceRunning)
            {
                _pushService.Stop();
                IsServiceRunning = false;
                StatusMessage = "推送服务已停止";
            }
            else
            {
                await _pushService.StartAsync();
                IsServiceRunning = true;
                StatusMessage = "推送服务已启动";
            }
            HasMessage = true;
        }
        catch (Exception ex)
        {
            StatusMessage = $"操作失败: {ex.Message}";
            HasMessage = true;
        }
    }

    [RelayCommand]
    private void ClearHistory()
    {
        _pushService.ClearHistory();
        PushHistory.Clear();
        IsEmpty = true;
        StatusMessage = "历史记录已清空";
        HasMessage = true;
    }

    [RelayCommand]
    private void PlayPushItem(PushItem pushItem)
    {
        if (pushItem == null)
            return;

        try
        {
            // 标记为已播放
            pushItem.IsPlayed = true;

            // 导航到播放器页面
            // 注意：这里需要根据推送的 URL 类型决定如何播放
            // 简化实现：直接使用 URL 播放
            StatusMessage = $"开始播放: {pushItem.Title}";
            HasMessage = true;

            // TODO: 实现实际的播放逻辑
            // 可能需要解析 URL，识别是直播还是点播
        }
        catch (Exception ex)
        {
            StatusMessage = $"播放失败: {ex.Message}";
            HasMessage = true;
        }
    }
}

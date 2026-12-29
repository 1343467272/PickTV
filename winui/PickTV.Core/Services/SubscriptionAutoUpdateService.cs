using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 订阅自动更新服务
/// </summary>
public class SubscriptionAutoUpdateService : IDisposable
{
    private readonly IDatabaseService _databaseService;
    private readonly ConfigCenterService _configCenterService;
    private Timer? _updateTimer;
    private bool _isRunning;

    // 更新间隔（默认 24 小时）
    private TimeSpan _updateInterval = TimeSpan.FromHours(24);

    public event EventHandler<SubscriptionUpdateEventArgs>? UpdateCompleted;

    public SubscriptionAutoUpdateService(
        IDatabaseService databaseService,
        ConfigCenterService configCenterService)
    {
        _databaseService = databaseService;
        _configCenterService = configCenterService;
    }

    /// <summary>
    /// 启动自动更新服务
    /// </summary>
    public void Start(TimeSpan? interval = null)
    {
        if (_isRunning)
            return;

        if (interval.HasValue)
        {
            _updateInterval = interval.Value;
        }

        _updateTimer = new Timer(
            OnTimerElapsed,
            null,
            TimeSpan.Zero, // 立即执行一次
            _updateInterval);

        _isRunning = true;
        System.Diagnostics.Debug.WriteLine("订阅自动更新服务已启动");
    }

    /// <summary>
    /// 停止自动更新服务
    /// </summary>
    public void Stop()
    {
        if (!_isRunning)
            return;

        _updateTimer?.Change(Timeout.Infinite, Timeout.Infinite);
        _isRunning = false;

        System.Diagnostics.Debug.WriteLine("订阅自动更新服务已停止");
    }

    private async void OnTimerElapsed(object? state)
    {
        try
        {
            await CheckAndUpdateSubscriptionsAsync();
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"自动更新订阅失败: {ex.Message}");
        }
    }

    /// <summary>
    /// 检查并更新所有订阅
    /// </summary>
    public async Task<SubscriptionUpdateResult> CheckAndUpdateSubscriptionsAsync()
    {
        var result = new SubscriptionUpdateResult
        {
            StartTime = DateTime.Now
        };

        try
        {
            // 获取所有活动的订阅
            var sources = await _databaseService.GetSourcesAsync();
            var activeSources = sources.Where(s => s.IsActive).ToList();

            result.TotalCount = activeSources.Count;

            foreach (var source in activeSources)
            {
                try
                {
                    // 检查是否有更新
                    bool hasUpdate = await _configCenterService.CheckForUpdatesAsync(source);

                    if (hasUpdate)
                    {
                        // 更新配置源
                        bool updated = await _configCenterService.UpdateSourceAsync(source);

                        if (updated)
                        {
                            result.UpdatedSources.Add(source);
                            System.Diagnostics.Debug.WriteLine($"已更新订阅: {source.Name}");
                        }
                        else
                        {
                            result.FailedSources.Add((source, "更新失败"));
                        }
                    }
                    else
                    {
                        result.UpToDateCount++;
                    }
                }
                catch (Exception ex)
                {
                    result.FailedSources.Add((source, ex.Message));
                    System.Diagnostics.Debug.WriteLine($"更新订阅失败 {source.Name}: {ex.Message}");
                }
            }

            result.EndTime = DateTime.Now;
            result.Success = true;

            // 触发事件
            UpdateCompleted?.Invoke(this, new SubscriptionUpdateEventArgs(result));
        }
        catch (Exception ex)
        {
            result.Success = false;
            result.ErrorMessage = ex.Message;
            System.Diagnostics.Debug.WriteLine($"检查订阅更新失败: {ex.Message}");
        }

        return result;
    }

    /// <summary>
    /// 手动更新指定订阅
    /// </summary>
    public async Task<bool> UpdateSubscriptionAsync(MediaSource source)
    {
        try
        {
            bool hasUpdate = await _configCenterService.CheckForUpdatesAsync(source);

            if (hasUpdate)
            {
                return await _configCenterService.UpdateSourceAsync(source);
            }

            return true; // 已是最新版本
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"更新订阅失败: {ex.Message}");
            return false;
        }
    }

    /// <summary>
    /// 设置更新间隔
    /// </summary>
    public void SetUpdateInterval(TimeSpan interval)
    {
        _updateInterval = interval;

        if (_isRunning && _updateTimer != null)
        {
            _updateTimer.Change(_updateInterval, _updateInterval);
        }
    }

    public void Dispose()
    {
        Stop();
        _updateTimer?.Dispose();
    }
}

/// <summary>
/// 订阅更新结果
/// </summary>
public class SubscriptionUpdateResult
{
    public DateTime StartTime { get; set; }
    public DateTime EndTime { get; set; }
    public bool Success { get; set; }
    public string? ErrorMessage { get; set; }
    public int TotalCount { get; set; }
    public int UpToDateCount { get; set; }
    public List<MediaSource> UpdatedSources { get; set; } = new();
    public List<(MediaSource Source, string Error)> FailedSources { get; set; } = new();

    public int UpdatedCount => UpdatedSources.Count;
    public int FailedCount => FailedSources.Count;
    public TimeSpan Duration => EndTime - StartTime;
}

/// <summary>
/// 订阅更新事件参数
/// </summary>
public class SubscriptionUpdateEventArgs : EventArgs
{
    public SubscriptionUpdateResult Result { get; }

    public SubscriptionUpdateEventArgs(SubscriptionUpdateResult result)
    {
        Result = result;
    }
}

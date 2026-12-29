using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

public interface IPerformanceMonitorService
{
    void StartMeasure(string operationName);
    long StopMeasure(string operationName);
    PerformanceMetrics GetMetrics();
    void LogPerformance(string operationName, long milliseconds);
}

public class PerformanceMetrics
{
    public long AppStartupTime { get; set; }
    public long AverageSearchTime { get; set; }
    public long AveragePlaybackStartTime { get; set; }
    public long CurrentMemoryUsage { get; set; }
    public Dictionary<string, long> OperationTimes { get; set; } = new();
}

public class PerformanceMonitorService : IPerformanceMonitorService
{
    private readonly Dictionary<string, Stopwatch> _activeTimers = new();
    private readonly Dictionary<string, List<long>> _operationHistory = new();
    private readonly object _lock = new object();

    private long _appStartupTime;
    private readonly Stopwatch _appStartupTimer = new();

    public PerformanceMonitorService()
    {
        _appStartupTimer.Start();
    }

    public void StartMeasure(string operationName)
    {
        lock (_lock)
        {
            if (_activeTimers.ContainsKey(operationName))
            {
                _activeTimers[operationName].Restart();
            }
            else
            {
                _activeTimers[operationName] = Stopwatch.StartNew();
            }
        }
    }

    public long StopMeasure(string operationName)
    {
        lock (_lock)
        {
            if (_activeTimers.TryGetValue(operationName, out var timer))
            {
                timer.Stop();
                var elapsed = timer.ElapsedMilliseconds;

                LogPerformance(operationName, elapsed);
                _activeTimers.Remove(operationName);

                return elapsed;
            }

            return 0;
        }
    }

    public void LogPerformance(string operationName, long milliseconds)
    {
        lock (_lock)
        {
            if (!_operationHistory.ContainsKey(operationName))
            {
                _operationHistory[operationName] = new List<long>();
            }

            _operationHistory[operationName].Add(milliseconds);

            // 保持最近100条记录
            if (_operationHistory[operationName].Count > 100)
            {
                _operationHistory[operationName].RemoveAt(0);
            }

            // 特殊处理应用启动时间
            if (operationName == "AppStartup" && _appStartupTime == 0)
            {
                _appStartupTime = milliseconds;
                _appStartupTimer.Stop();
            }

            // 记录到调试输出
            Debug.WriteLine($"[Performance] {operationName}: {milliseconds}ms");

            // 警告性能问题
            CheckPerformanceThresholds(operationName, milliseconds);
        }
    }

    public PerformanceMetrics GetMetrics()
    {
        lock (_lock)
        {
            var metrics = new PerformanceMetrics
            {
                AppStartupTime = _appStartupTime > 0 ? _appStartupTime : _appStartupTimer.ElapsedMilliseconds,
                CurrentMemoryUsage = GC.GetTotalMemory(false) / 1024 / 1024 // MB
            };

            // 计算搜索平均时间
            if (_operationHistory.TryGetValue("Search", out var searchTimes) && searchTimes.Count > 0)
            {
                metrics.AverageSearchTime = CalculateAverage(searchTimes);
            }

            // 计算播放启动平均时间
            if (_operationHistory.TryGetValue("PlaybackStart", out var playbackTimes) && playbackTimes.Count > 0)
            {
                metrics.AveragePlaybackStartTime = CalculateAverage(playbackTimes);
            }

            // 导出所有操作的平均时间
            foreach (var kvp in _operationHistory)
            {
                if (kvp.Value.Count > 0)
                {
                    metrics.OperationTimes[kvp.Key] = CalculateAverage(kvp.Value);
                }
            }

            return metrics;
        }
    }

    private long CalculateAverage(List<long> values)
    {
        if (values.Count == 0) return 0;

        long sum = 0;
        foreach (var value in values)
        {
            sum += value;
        }

        return sum / values.Count;
    }

    private void CheckPerformanceThresholds(string operationName, long milliseconds)
    {
        var warnings = new List<string>();

        switch (operationName)
        {
            case "AppStartup" when milliseconds > 3000:
                warnings.Add($"应用启动时间 {milliseconds}ms 超过目标 3000ms");
                break;

            case "Search" when milliseconds > 5000:
                warnings.Add($"搜索响应时间 {milliseconds}ms 超过目标 5000ms");
                break;

            case "PlaybackStart" when milliseconds > 2000:
                warnings.Add($"播放启动时间 {milliseconds}ms 超过目标 2000ms");
                break;
        }

        // 检查内存使用
        var memoryMB = GC.GetTotalMemory(false) / 1024 / 1024;
        if (memoryMB > 500)
        {
            warnings.Add($"内存占用 {memoryMB}MB 超过目标 500MB");
        }

        foreach (var warning in warnings)
        {
            Debug.WriteLine($"[Performance Warning] {warning}");
        }
    }
}

public static class PerformanceMonitorExtensions
{
    public static async Task<T> MeasureAsync<T>(
        this IPerformanceMonitorService monitor,
        string operationName,
        Func<Task<T>> operation)
    {
        monitor.StartMeasure(operationName);
        try
        {
            return await operation();
        }
        finally
        {
            monitor.StopMeasure(operationName);
        }
    }

    public static T Measure<T>(
        this IPerformanceMonitorService monitor,
        string operationName,
        Func<T> operation)
    {
        monitor.StartMeasure(operationName);
        try
        {
            return operation();
        }
        finally
        {
            monitor.StopMeasure(operationName);
        }
    }
}

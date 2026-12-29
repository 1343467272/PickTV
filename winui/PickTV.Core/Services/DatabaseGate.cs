using System.Threading;

namespace PickTV.Core.Services;

/// <summary>
/// AppDbContext 是单例（services.AddSingleton&lt;AppDbContext&gt;()），而 EF Core 不允许同一个
/// DbContext 并发执行操作，也不允许同一主键被两个不同实例同时跟踪。
/// 播放历史会被 UI 线程（切集/切线路）和后台进度定时器同时写，因此相关写入统一走这把门闸。
/// </summary>
internal static class DatabaseGate
{
    public static readonly SemaphoreSlim Instance = new(1, 1);
}

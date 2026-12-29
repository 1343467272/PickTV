using System;

namespace PickTV.Core.Services;

/// <summary>
/// 起播加速策略参数（对齐安卓 <c>StartupSetting</c> + <c>PlayerSetting.getStartBufferMs</c>）。
///
/// <para>涵盖三项措施：并线起播（多线路并发首字节探测取最快 CDN）、最终地址 preconnect、
/// 播放器快速起播缓冲。与 <see cref="PreloadOptions"/> 一样是纯数据 + 夹取，便于单元自检。</para>
/// </summary>
public sealed class StartupOptions
{
    public const int DefaultMaxLines = 3;
    public const int MinMaxLines = 2;
    public const int MaxMaxLines = 5;

    public const int DefaultProbeTimeoutMs = 2500;
    public const int MinProbeTimeoutMs = 800;
    public const int MaxProbeTimeoutMs = 8000;

    /// <summary>选中线路的优先窗口：窗口内只要它健康就直接用，不被更快的替代线路抢走。</summary>
    public const int DefaultSwitchAfterMs = 2000;
    public const int MinSwitchAfterMs = 0;
    public const int MaxSwitchAfterMs = 8000;

    /// <summary>播放器起播前需要缓冲的毫秒数（对齐安卓 <c>player_start_buffer_ms</c>）。</summary>
    public const int DefaultStartBufferMs = 500;
    public const int MinStartBufferMs = 0;
    public const int MaxStartBufferMs = 5000;

    /// <summary>打开历史页时预热最新多少条记录（对齐安卓 <c>list_preload_history_count</c>）。</summary>
    public const int DefaultHistoryPreloadCount = 5;
    public const int MinHistoryPreloadCount = 1;
    public const int MaxHistoryPreloadCount = 30;

    /// <summary>并线起播总开关。</summary>
    public bool RaceEnabled { get; set; } = true;

    /// <summary>并线时最多解析/探测的线路数（含用户选中线路）。</summary>
    public int MaxLines { get; set; } = DefaultMaxLines;

    /// <summary>单条线路首字节探测超时（毫秒）。</summary>
    public int ProbeTimeoutMs { get; set; } = DefaultProbeTimeoutMs;

    /// <summary>选中线路的优先窗口（毫秒）；0 表示不等立即比快。</summary>
    public int SwitchAfterMs { get; set; } = DefaultSwitchAfterMs;

    /// <summary>是否对最终播放地址做首字节 / 连接预热。</summary>
    public bool PreconnectEnabled { get; set; } = true;

    /// <summary>播放器起播前需要缓冲的毫秒数。</summary>
    public int StartBufferMs { get; set; } = DefaultStartBufferMs;

    /// <summary>列表点击 / 详情选线时预解析待看集。</summary>
    public bool DetailPreloadEnabled { get; set; } = true;

    /// <summary>打开历史页时预热最新若干条记录的当前集。</summary>
    public bool HistoryPreloadEnabled { get; set; } = true;

    /// <summary>历史页预热的最多条数。</summary>
    public int HistoryPreloadCount { get; set; } = DefaultHistoryPreloadCount;

    public void ApplyMaxLines(int lines) => MaxLines = Clamp(lines, MinMaxLines, MaxMaxLines);

    public void ApplyProbeTimeoutMs(int ms) => ProbeTimeoutMs = Clamp(ms, MinProbeTimeoutMs, MaxProbeTimeoutMs);

    public void ApplySwitchAfterMs(int ms) => SwitchAfterMs = Clamp(ms, MinSwitchAfterMs, MaxSwitchAfterMs);

    public void ApplyStartBufferMs(int ms) => StartBufferMs = Clamp(ms, MinStartBufferMs, MaxStartBufferMs);

    public void ApplyHistoryPreloadCount(int count)
        => HistoryPreloadCount = Clamp(count, MinHistoryPreloadCount, MaxHistoryPreloadCount);

    public static int Clamp(int value, int min, int max) => Math.Max(min, Math.Min(max, value));
}

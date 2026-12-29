using PickTV.Core.Models;
using System;
using System.Collections.Generic;

namespace PickTV.WinUI.ViewModels;

/// <summary>
/// 观看历史列表项。对齐 AinanPlayer 的 HistoryItem：直接展示历史自身的冗余字段
/// （VodName / EpName / SiteName / 进度），不再依赖已废弃的 PlaybackHistory.MediaItem 导航。
/// </summary>
public sealed class HistoryEntry
{
    public HistoryEntry(PlaybackHistory history)
    {
        History = history;
    }

    public PlaybackHistory History { get; }

    public string Title =>
        !string.IsNullOrWhiteSpace(History.Title) ? History.Title : "未知影片";

    public string? Poster =>
        string.IsNullOrWhiteSpace(History.Poster) ? null : History.Poster;

    public string SourceName => History.SourceName ?? string.Empty;

    public string EpisodeName => History.EpisodeName ?? string.Empty;

    public double Position => History.Position;

    public double Duration => History.Duration;

    public DateTime LastPlayedAt => History.LastPlayedAt;

    /// <summary>副标题：集名 · 站点名（对齐 AinanPlayer 的 EpName / SiteName 两行）。</summary>
    public string Subtitle
    {
        get
        {
            var parts = new List<string>();
            if (!string.IsNullOrWhiteSpace(EpisodeName))
            {
                parts.Add(EpisodeName);
            }

            if (!string.IsNullOrWhiteSpace(SourceName))
            {
                parts.Add(SourceName);
            }

            return string.Join(" · ", parts);
        }
    }

    public int ProgressPercent
    {
        get
        {
            if (History.Duration <= 0 || double.IsNaN(History.Duration) || double.IsInfinity(History.Duration))
            {
                return 0;
            }

            if (History.Position <= 0 || double.IsNaN(History.Position) || double.IsInfinity(History.Position))
            {
                return 0;
            }

            return (int)Math.Clamp(Math.Round(History.Position / History.Duration * 100.0), 0, 100);
        }
    }

    /// <summary>进度文本，格式对齐 AinanPlayer：进度 5% (02:16 / 43:33)。</summary>
    public string ProgressText
    {
        get
        {
            if (History.Duration > 0 && !double.IsNaN(History.Duration) && !double.IsInfinity(History.Duration))
            {
                var percent = ProgressPercent;
                if (percent >= 95)
                {
                    return "已看完 (100%)";
                }

                return $"进度 {percent}% ({FormatTime(History.Position)} / {FormatTime(History.Duration)})";
            }

            if (History.Position > 0 && !double.IsNaN(History.Position) && !double.IsInfinity(History.Position))
            {
                return "已观看 " + FormatTime(History.Position);
            }

            return "刚刚开始观看";
        }
    }

    public string LastPlayedText
    {
        get
        {
            var time = History.LastPlayedAt;
            if (time == default)
            {
                return string.Empty;
            }

            var today = DateTime.Today;
            if (time.Date == today)
            {
                return $"今天 {time:HH:mm}";
            }

            if (time.Date == today.AddDays(-1))
            {
                return $"昨天 {time:HH:mm}";
            }

            return time.Year == DateTime.Now.Year
                ? time.ToString("MM-dd HH:mm")
                : time.ToString("yyyy-MM-dd HH:mm");
        }
    }

    /// <summary>历史里的 Position/Duration 是毫秒（mpv 的秒 ×1000），这里按毫秒格式化。</summary>
    private static string FormatTime(double totalMilliseconds)
    {
        if (totalMilliseconds <= 0 || double.IsNaN(totalMilliseconds) || double.IsInfinity(totalMilliseconds))
        {
            return "00:00";
        }

        var time = TimeSpan.FromMilliseconds(totalMilliseconds);
        return time.TotalHours >= 1
            ? $"{(int)time.TotalHours:D2}:{time.Minutes:D2}:{time.Seconds:D2}"
            : $"{time.Minutes:D2}:{time.Seconds:D2}";
    }
}

using System;
using System.Linq;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 把一条观看历史映射回「线路 + 剧集」的纯逻辑（历史只存线名/集名/集号，不存剧集 URL）。
/// 历史页续播与历史预加载共用同一套匹配规则，避免两处行为漂移。
/// </summary>
public static class HistoryEpisodeMatcher
{
    /// <summary>按历史记录的线名选线路，找不到时退回第一条线路。</summary>
    public static PlayLine? PickLine(VodItem? detail, string? lineName)
    {
        if (detail?.PlayLines is not { Count: > 0 })
        {
            return null;
        }

        return detail.PlayLines.FirstOrDefault(l =>
                   string.Equals(l.Name, lineName, StringComparison.OrdinalIgnoreCase))
               ?? detail.PlayLines[0];
    }

    /// <summary>
    /// 在目标线路里找历史对应的那一集：先精确集名，再按集号（兼容「第21集」↔「21」这类换源后
    /// 集名格式变化），最后退回索引 / 第一集。
    /// </summary>
    public static Episode? FindEpisode(PlayLine? line, string? episodeName, int episodeIndex)
    {
        if (line?.Episodes == null || line.Episodes.Count == 0)
        {
            return null;
        }

        var exact = line.Episodes.FirstOrDefault(e =>
            string.Equals(e.Name, episodeName, StringComparison.OrdinalIgnoreCase));
        if (exact != null)
        {
            return exact;
        }

        var wanted = EpisodeNumber.Parse(episodeName)
                     ?? (episodeIndex >= 0 ? episodeIndex + 1 : (int?)null);
        if (wanted is int number)
        {
            var byNumber = line.Episodes.FirstOrDefault(e => EpisodeNumber.Parse(e.Name) == number);
            if (byNumber != null)
            {
                return byNumber;
            }

            if (number >= 1 && number <= line.Episodes.Count)
            {
                return line.Episodes[number - 1];
            }
        }

        return line.Episodes.FirstOrDefault(e => e.Index == episodeIndex)
               ?? line.Episodes.FirstOrDefault();
    }
}

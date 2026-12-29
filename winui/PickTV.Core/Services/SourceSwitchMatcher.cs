using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 播放器「换源」时把当前线路/剧集对齐到新片源：优先同名线路；
/// 剧集按集号（兼容换源后集名格式变化）→ 集名 → 索引依次匹配。
/// </summary>
public static class SourceSwitchMatcher
{
    /// <summary>
    /// 选一条可用线路：优先与 <paramref name="preferredLineName"/> 同名且确有剧集的线路，
    /// 否则退回第一条有剧集的线路；都没有返回 null。
    /// </summary>
    public static PlayLine? PickLine(IEnumerable<PlayLine>? lines, string? preferredLineName)
    {
        var playable = (lines ?? Enumerable.Empty<PlayLine>())
            .Where(line => line.Episodes.Count > 0)
            .ToList();
        if (playable.Count == 0)
        {
            return null;
        }

        if (!string.IsNullOrWhiteSpace(preferredLineName))
        {
            var sameName = playable.FirstOrDefault(line =>
                string.Equals(line.Name, preferredLineName, StringComparison.OrdinalIgnoreCase));
            if (sameName != null)
            {
                return sameName;
            }
        }

        return playable[0];
    }

    /// <summary>
    /// 在新线路里找当前正在看的那一集：先按集号（第5集/EP5/E05 都能对上），
    /// 再按集名精确匹配，再按索引夹取，最后退回第一集。
    /// </summary>
    public static Episode? FindEpisode(PlayLine? line, Episode? current)
    {
        if (line == null || line.Episodes.Count == 0)
        {
            return null;
        }

        if (current == null)
        {
            return line.Episodes[0];
        }

        var number = EpisodeNumber.Parse(current.Name);
        if (number.HasValue)
        {
            var byNumber = line.Episodes.FirstOrDefault(episode => EpisodeNumber.Parse(episode.Name) == number);
            if (byNumber != null)
            {
                return byNumber;
            }
        }

        if (!string.IsNullOrWhiteSpace(current.Name))
        {
            var byName = line.Episodes.FirstOrDefault(episode =>
                string.Equals(episode.Name, current.Name, StringComparison.OrdinalIgnoreCase));
            if (byName != null)
            {
                return byName;
            }
        }

        if (current.Index >= 0 && current.Index < line.Episodes.Count)
        {
            return line.Episodes[current.Index];
        }

        return line.Episodes[0];
    }
}

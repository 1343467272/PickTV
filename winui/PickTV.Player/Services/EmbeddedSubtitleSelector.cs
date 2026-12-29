using System.Collections.Generic;
using System.Linq;

namespace PickTV.Player.Services;

/// <summary>一条内嵌字幕轨（来自 mpv track-list）。</summary>
public sealed record EmbeddedSubtitleTrack(
    int Id,
    string? Title = null,
    string? Lang = null,
    bool Forced = false,
    bool Default = false,
    bool Selected = false);

/// <summary>
/// 从内嵌字幕轨里挑选副字幕（secondary-sid）候选（纯逻辑，便于单测）。
///
/// 规则（对齐安卓端「优先语言不同、非 forced 的完整轨」）：
///   1. 与主字幕语言不同 + 非 forced + default；
///   2. 与主字幕语言不同 + 非 forced；
///   3. 非 forced 的其它轨；
///   4. 任意其它轨（兜底）。
/// 没有候选或只有主字幕时返回 null（调用方应设置 secondary-sid=no）。
/// </summary>
public static class EmbeddedSubtitleSelector
{
    public static int? SelectSecondary(IReadOnlyList<EmbeddedSubtitleTrack> tracks, int? primaryId)
    {
        if (tracks == null || tracks.Count == 0)
        {
            return null;
        }

        var candidates = tracks.Where(track => track.Id != primaryId).ToList();
        if (candidates.Count == 0)
        {
            return null;
        }

        var primaryLang = primaryId.HasValue
            ? tracks.FirstOrDefault(track => track.Id == primaryId.Value)?.Lang
            : null;
        var hasPrimaryLang = !string.IsNullOrWhiteSpace(primaryLang);

        bool DifferentLanguage(EmbeddedSubtitleTrack track) =>
            hasPrimaryLang && !string.Equals(track.Lang, primaryLang, System.StringComparison.OrdinalIgnoreCase);

        var match = candidates.FirstOrDefault(track => DifferentLanguage(track) && !track.Forced && track.Default)
                    ?? candidates.FirstOrDefault(track => DifferentLanguage(track) && !track.Forced)
                    ?? candidates.FirstOrDefault(track => !track.Forced)
                    ?? candidates.FirstOrDefault();

        return match?.Id;
    }
}

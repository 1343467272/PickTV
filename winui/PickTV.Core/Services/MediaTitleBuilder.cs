using System;
using System.Text.RegularExpressions;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 构造给 uosc_danmaku / SMTC / mpv 播放列表用的媒体标题。
/// 只传剧名 +（能从集名解析出来的）标准集号，绝不把网盘文件名（大小、【标签】）塞进搜索词，
/// 否则 parse_title() 会把整串当成片名导致弹幕匹配失败。
/// </summary>
public static class MediaTitleBuilder
{
    public static string Build(VodItem? item, Episode? episode, PlayLine? line = null)
    {
        var title = item?.Name?.Trim() ?? string.Empty;
        if (string.IsNullOrWhiteSpace(title))
        {
            title = episode?.Name?.Trim() ?? string.Empty;
        }

        if (episode == null)
        {
            return title;
        }

        var name = episode.Name ?? string.Empty;

        var se = Regex.Match(name, @"[sS](\d{1,2})\s*[eE](\d{1,3})");
        if (se.Success)
        {
            return $"{title} S{int.Parse(se.Groups[1].Value):D2}E{int.Parse(se.Groups[2].Value):D2}".Trim();
        }

        var e = Regex.Match(name, @"(?:^|[^a-zA-Z0-9])[eE](\d{1,3})(?:[^0-9]|$)");
        if (e.Success)
        {
            return $"{title} E{int.Parse(e.Groups[1].Value):D2}".Trim();
        }

        var cn = Regex.Match(name, @"第\s*(\d{1,4})\s*[集话期]");
        if (cn.Success)
        {
            // uosc_danmaku 的 URL 分支只识别 SxxExx / Exx，这里统一转成 E 形式
            return $"{title} E{int.Parse(cn.Groups[1].Value):D2}".Trim();
        }

        // 多集剧集：用 1-based 集号，否则 uosc_danmaku 的 URL 自动加载分支不会触发
        if (episode.Index >= 0 && line != null && line.Episodes.Count > 1)
        {
            return $"{title} E{episode.Index + 1:D2}".Trim();
        }

        return title;
    }
}

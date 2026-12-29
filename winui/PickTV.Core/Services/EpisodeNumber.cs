using System.Text.RegularExpressions;

namespace PickTV.Core.Services;

/// <summary>
/// 从集名里解析集号（1-based）。换源 / 同步后按集号对齐用，兼容
/// 「第21集」「第21话」「EP21」「E21」「S01E21」「21」「21.」等常见写法。
/// </summary>
public static class EpisodeNumber
{
    public static int? Parse(string? name)
    {
        if (string.IsNullOrWhiteSpace(name))
        {
            return null;
        }

        var text = name.Trim();

        var cn = Regex.Match(text, @"第\s*(\d{1,4})\s*[集话期部]");
        if (cn.Success && int.TryParse(cn.Groups[1].Value, out var cnNumber))
        {
            return cnNumber;
        }

        var se = Regex.Match(text, @"[sS]\d{1,2}\s*[eE](\d{1,3})");
        if (se.Success && int.TryParse(se.Groups[1].Value, out var seNumber))
        {
            return seNumber;
        }

        var e = Regex.Match(text, @"(?:^|[^a-zA-Z0-9])[eE][pP]?(\d{1,3})(?:[^0-9]|$)");
        if (e.Success && int.TryParse(e.Groups[1].Value, out var eNumber))
        {
            return eNumber;
        }

        var plain = Regex.Match(text, @"^\s*(\d{1,4})\s*[\.、]?\s*$");
        if (plain.Success && int.TryParse(plain.Groups[1].Value, out var plainNumber))
        {
            return plainNumber;
        }

        return null;
    }
}

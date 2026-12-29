using System;
using System.Text.RegularExpressions;

namespace PickTV.Core.Services;

/// <summary>
/// 安卓 <c>com.fongmi.android.tv.bean.HistorySyncPolicy</c> 的 C# 移植。
/// 身份与冲突规则必须与安卓完全一致，否则两端双向同步会各自保留不同版本。
/// </summary>
public static class HistorySyncPolicy
{
    /// <summary>安卓 AppDatabase.SYMBOL。</summary>
    public const string Separator = "@@@";

    /// <summary>去首尾空白、把连续空白（含全角空格 \p{Z}）压成一个空格并转小写。</summary>
    public static string NormalizeName(string? value)
    {
        if (string.IsNullOrEmpty(value))
        {
            return string.Empty;
        }

        return Regex.Replace(value.Trim(), @"[\s\p{Z}]+", " ").ToLowerInvariant();
    }

    /// <summary>同一部剧的身份：优先规范化片名，片名为空时退回 key。</summary>
    public static string Identity(string? name, string? key)
    {
        var normalized = NormalizeName(name);
        return normalized.Length == 0 ? "key:" + Safe(key) : "name:" + normalized;
    }

    /// <summary>解析 <c>siteKey@@@vodId@@@cid</c> 的前两段。</summary>
    public static (string SiteKey, string VodId)? ParseKey(string? key)
    {
        var value = Safe(key);
        var parts = value.Split(new[] { Separator }, StringSplitOptions.None);
        if (parts.Length < 2 || parts[0].Length == 0 || parts[1].Length == 0)
        {
            return null;
        }

        return (parts[0], parts[1]);
    }

    /// <summary>规范键 <c>siteKey@@@vodId@@@cid</c>。</summary>
    public static string CanonicalKey(string? key, string? archiveSiteKey, int cid)
    {
        var parts = ParseKey(key);
        var siteKey = parts?.SiteKey ?? Safe(archiveSiteKey).Trim();
        var vodId = parts?.VodId ?? Safe(key);
        if (siteKey.Length == 0 || vodId.Length == 0)
        {
            return string.Empty;
        }

        return siteKey + Separator + vodId + Separator + cid;
    }

    /// <summary>跨端比较用：去掉末段 cid（WinUI 侧没有配置 cid）。</summary>
    public static string NormalizeKey(string? key)
    {
        var parts = ParseKey(key);
        return parts is { } p ? p.SiteKey + Separator + p.VodId : Safe(key);
    }

    /// <summary>冲突判定：新的 createTime 胜 → position 大者胜 → key 字典序小者胜。</summary>
    public static bool PreferCandidate(long candidateTime, long candidatePosition, string? candidateKey,
                                       long currentTime, long currentPosition, string? currentKey)
    {
        if (candidateTime != currentTime)
        {
            return candidateTime > currentTime;
        }

        if (candidatePosition != currentPosition)
        {
            return candidatePosition > currentPosition;
        }

        return string.CompareOrdinal(Safe(candidateKey), Safe(currentKey)) < 0;
    }

    private static string Safe(string? value) => value ?? string.Empty;
}

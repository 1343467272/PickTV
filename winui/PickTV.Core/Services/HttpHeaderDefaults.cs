using System;
using System.Collections.Generic;

namespace PickTV.Core.Services;

/// <summary>
/// 播放链路共用的默认请求头。
///
/// <para>mpv / 本机缓存代理 / 探测都应对同一地址发送同一 User-Agent：部分 CDN 按 UA 判定防盗链，
/// 缺失时返回 403 或不同 body（后者会让 HLS 内容探测失败）。对齐安卓 f1eb957 的
/// <c>MediaPrecache.withDefaultUa</c>。</para>
/// </summary>
public static class HttpHeaderDefaults
{
    /// <summary>与 <c>MpvLaunchOptions.DefaultUserAgent</c> 保持一致的浏览器 UA。</summary>
    public const string BrowserUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    /// <summary>复制一份请求头；若其中没有 User-Agent 则补上默认 UA。</summary>
    public static Dictionary<string, string> WithDefaultUserAgent(IReadOnlyDictionary<string, string>? headers)
    {
        var result = headers == null
            ? new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase)
            : new Dictionary<string, string>(headers, StringComparer.OrdinalIgnoreCase);

        foreach (var key in result.Keys)
        {
            if (string.Equals(key, "User-Agent", StringComparison.OrdinalIgnoreCase))
            {
                return result;
            }
        }

        result["User-Agent"] = BrowserUserAgent;
        return result;
    }

    /// <summary>请求头里是否已显式包含该名称（忽略大小写）。</summary>
    public static bool Has(IReadOnlyDictionary<string, string>? headers, string name)
    {
        if (headers == null)
        {
            return false;
        }

        foreach (var key in headers.Keys)
        {
            if (string.Equals(key, name, StringComparison.OrdinalIgnoreCase))
            {
                return true;
            }
        }

        return false;
    }
}

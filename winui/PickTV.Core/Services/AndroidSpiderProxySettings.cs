using System;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 「使用安卓蜘蛛代理」设置（默认关闭）。
///
/// <para>WinUI 的内置引擎是 Node 的 JS 引擎，无法执行 Android dex 蜘蛛（{@code csp_*Amns} 等）。
/// 打开本设置并填入手机地址后，{@link CatVodSpiderHost} 会把这类站点转发到手机端 PickTV 的
/// {@code /spider/<key>/3/<method>} 代理（由手机的 DexClassLoader 执行）。</para>
/// </summary>
public static class AndroidSpiderProxySettings
{
    public const string EnabledKey = "Spider.AndroidProxyEnabled";
    public const string HostKey = "Spider.AndroidProxyHost";

    private static volatile bool _enabled;
    private static volatile string _host = string.Empty;

    public static bool Enabled => _enabled;

    public static string Host => _host;

    /// <summary>开关打开且填了地址时才真正路由到手机。</summary>
    public static bool IsConfigured => _enabled && !string.IsNullOrWhiteSpace(_host);

    /// <summary>规整成 {@code http://host:port}（无 scheme 时补 http，去掉尾部斜杠）。</summary>
    public static string BaseUrl => NormalizeBaseUrl(_host);

    public static void Configure(bool enabled, string? host)
    {
        _enabled = enabled;
        _host = (host ?? string.Empty).Trim();
    }

    public static async Task LoadAsync(IConfigService config)
    {
        var enabled = await config.GetAsync(EnabledKey, false).ConfigureAwait(false);
        var host = await config.GetAsync(HostKey, string.Empty).ConfigureAwait(false);
        Configure(enabled, host);
    }

    public static string NormalizeBaseUrl(string? host)
    {
        var value = (host ?? string.Empty).Trim();
        if (value.Length == 0) return string.Empty;
        if (!value.StartsWith("http://", StringComparison.OrdinalIgnoreCase)
            && !value.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
        {
            value = "http://" + value;
        }
        return value.TrimEnd('/');
    }
}

/// <summary>
/// 「使用安卓蜘蛛代理」的纯路由规则（便于单测）：哪些站点该转发、端点 key 怎么取。
/// </summary>
public static class AndroidSpiderProxyRouting
{
    /// <summary>
    /// 仅 Type 3 的 CatVod 蜘蛛（{@code csp_*} 或 {@code /spider/*}）可能依赖 Android dex；
    /// Node 源（{@code node://local}）不走安卓代理。
    /// </summary>
    public static bool ShouldRoute(Site? site, bool configured)
    {
        if (!configured || site == null) return false;
        var api = site.Api ?? string.Empty;
        return api.StartsWith("csp_", StringComparison.OrdinalIgnoreCase)
            || api.StartsWith("/spider/", StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>
    /// 端点里的站点标识：优先原始配置 key（手机端按它查站点），其次去掉 nodejs_ 前缀的 key，
    /// 最后退回 {@code csp_} 后的类名（手机端也能按类名匹配）。
    /// </summary>
    public static string ResolveSiteKey(Site site)
    {
        if (!string.IsNullOrWhiteSpace(site.RawKey)) return site.RawKey.Trim();

        var key = site.Key ?? string.Empty;
        if (key.StartsWith("nodejs_", StringComparison.OrdinalIgnoreCase))
        {
            key = key.Substring("nodejs_".Length);
        }
        if (!string.IsNullOrWhiteSpace(key)) return key;

        var api = site.Api ?? string.Empty;
        if (api.StartsWith("csp_", StringComparison.OrdinalIgnoreCase)) return api.Substring(4);
        return key;
    }

    public static string BuildEndpoint(string baseUrl, Site site, string method)
    {
        if (method == "player") method = "play";
        var root = (baseUrl ?? string.Empty).Trim().TrimEnd('/');
        var key = Uri.EscapeDataString(ResolveSiteKey(site));
        return $"{root}/spider/{key}/3/{method}";
    }
}

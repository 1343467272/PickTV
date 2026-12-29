using System;
using System.Net;
using System.Net.Http;
using System.Net.Sockets;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Player.Services;

/// <summary>探测到的本地代理。</summary>
public readonly record struct LocalProxyInfo(int Port, string Scheme, string Name);

/// <summary>
/// 网络通道解析：设置里显式配置的代理、Windows 系统代理、常见本地代理端口。
///
/// 背景：系统代理经常是 Clash/mihomo 之类，其出口 IP 可能被 GitHub 限流（403），
/// 而直连反而可用；反之在受限网络里又只有代理可用。因此这里只负责给出候选，
/// 由 <see cref="MpvVersionManager"/> 依次尝试、选第一个真正可用的通道。
/// </summary>
public static class MpvProxyResolver
{
    /// <summary>常见本地代理端口（HTTP 优先，其次 SOCKS）。</summary>
    private static readonly (int Port, string Scheme, string Name)[] LocalProxyPorts =
    {
        (7890, "http", "Clash/Mihomo 混合端口"),
        (7897, "http", "Clash Verge 混合端口"),
        (10809, "http", "v2rayN HTTP"),
        (20171, "http", "Shadowsocks HTTP"),
        (1081, "http", "本地 HTTP 代理"),
        (2080, "http", "本地 HTTP 代理"),
        (8888, "http", "本地 HTTP 代理"),
        (8118, "http", "Privoxy"),
        (10808, "socks5", "v2rayN SOCKS"),
        (1080, "socks5", "SOCKS"),
    };

    /// <summary>把 "127.0.0.1:7890" / "http://host:port" / "socks5://host:port" 解析为代理。</summary>
    public static IWebProxy? TryCreate(string? address)
    {
        if (string.IsNullOrWhiteSpace(address))
        {
            return null;
        }

        var text = address.Trim();
        if (text.IndexOf("://", StringComparison.Ordinal) < 0)
        {
            text = "http://" + text;
        }

        return Uri.TryCreate(text, UriKind.Absolute, out var uri) && !string.IsNullOrEmpty(uri.Host)
            ? new WebProxy(uri)
            : null;
    }

    /// <summary>通道的显示名（用于 UI 提示与错误聚合）。</summary>
    public static string Describe(IWebProxy? proxy)
    {
        if (proxy == null)
        {
            return "直连";
        }

        try
        {
            return proxy.GetProxy(new Uri("https://api.github.com"))?.ToString() ?? "代理";
        }
        catch
        {
            return "代理";
        }
    }

    /// <summary>系统代理（Windows WinINET / 环境变量）；未配置系统代理时返回 null。</summary>
    public static IWebProxy? GetSystemProxy()
    {
        try
        {
            var proxy = HttpClient.DefaultProxy;
            var target = new Uri("https://api.github.com");
            var resolved = proxy?.GetProxy(target);
            if (resolved != null && !string.Equals(resolved.Host, target.Host, StringComparison.OrdinalIgnoreCase))
            {
                return proxy;
            }
        }
        catch
        {
            // DefaultProxy 不可用时退回环境变量。
        }

        foreach (var name in new[] { "HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy", "ALL_PROXY", "all_proxy" })
        {
            var proxy = TryCreate(Environment.GetEnvironmentVariable(name));
            if (proxy != null)
            {
                return proxy;
            }
        }

        return null;
    }

    /// <summary>按顺序探测第一个可连接的本地代理端口（短超时，不阻塞 UI）。</summary>
    public static async Task<LocalProxyInfo?> DetectLocalProxyAsync(
        TimeSpan timeout,
        CancellationToken cancellationToken = default)
    {
        foreach (var candidate in LocalProxyPorts)
        {
            cancellationToken.ThrowIfCancellationRequested();
            if (await CanConnectAsync(candidate.Port, timeout, cancellationToken).ConfigureAwait(false))
            {
                return new LocalProxyInfo(candidate.Port, candidate.Scheme, candidate.Name);
            }
        }

        return null;
    }

    private static async Task<bool> CanConnectAsync(int port, TimeSpan timeout, CancellationToken cancellationToken)
    {
        try
        {
            using var client = new TcpClient();
            using var linked = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            linked.CancelAfter(timeout);
            await client.ConnectAsync(IPAddress.Loopback, port, linked.Token).ConfigureAwait(false);
            return client.Connected;
        }
        catch
        {
            return false;
        }
    }
}

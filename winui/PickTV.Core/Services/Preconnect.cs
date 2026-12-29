using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 在播放器真正取流前预热最终 host 的 DNS / TCP / TLS 连接（对齐安卓 <c>Preconnect</c>）。
///
/// <para>安卓里探测与 ExoPlayer 共用 OkHttp 连接池，所以 HEAD 探测留下的连接会被播放器直接复用；
/// Windows 上 mpv 使用 FFmpeg 自己的网络栈，无法复用 .NET 的连接，但预热仍能让系统 DNS 缓存命中和
/// 提前排除不可达的 CDN。真正的价值与安卓一致：这是“结果已到手 → 首帧”那段等待的主体。</para>
///
/// <para>fire-and-forget：失败一律忽略，绝不影响播放。按 host 在短窗口内去重，避免竞速赢家被重复探测；
/// loopback（本机缓存代理）地址直接跳过。</para>
/// </summary>
public sealed class Preconnect
{
    private const long DedupeWindowMs = 30_000;
    private const int MaxHosts = 256;

    private readonly StartupProbe _probe;
    private readonly StartupSettingsService _settings;
    private readonly ConcurrentDictionary<string, long> _recent = new(StringComparer.OrdinalIgnoreCase);

    public Preconnect(StartupProbe probe, StartupSettingsService settings)
    {
        _probe = probe;
        _settings = settings;
    }

    /// <summary>预热一个已解析的播放源（无 URL / 需要嗅探时跳过）。</summary>
    public void Warm(PlaybackSource? source)
    {
        if (source == null || string.IsNullOrWhiteSpace(source.WebSniffUrl))
        {
            Warm(source?.Url, source?.Headers, source?.ManifestKind);
        }
    }

    /// <summary>预热指向 <paramref name="url"/> 的 host。</summary>
    public void Warm(string? url, IReadOnlyDictionary<string, string>? headers, string? format)
    {
        if (!_settings.Options.PreconnectEnabled)
        {
            return;
        }

        if (string.IsNullOrEmpty(url) || !url.StartsWith("http", StringComparison.OrdinalIgnoreCase))
        {
            return;
        }

        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri) || string.IsNullOrEmpty(uri.Host))
        {
            return;
        }

        var host = uri.Host;
        if (IsLoopback(host))
        {
            return;
        }

        var now = Environment.TickCount64;
        lock (_recent)
        {
            if (_recent.TryGetValue(host, out var last) && now - last < DedupeWindowMs)
            {
                return;
            }

            if (_recent.Count > MaxHosts)
            {
                _recent.Clear();
            }

            _recent[host] = now;
        }

        var timeout = _settings.Options.ProbeTimeoutMs;
        _ = Task.Run(async () =>
        {
            try
            {
                await _probe.ProbeAsync(url, headers, format, timeout).ConfigureAwait(false);
            }
            catch
            {
                // 预热失败绝不影响播放。
            }
        });
    }

    public static bool IsLoopback(string? host)
    {
        if (string.IsNullOrEmpty(host))
        {
            return true;
        }

        return string.Equals(host, "127.0.0.1", StringComparison.Ordinal)
            || string.Equals(host, "localhost", StringComparison.OrdinalIgnoreCase)
            || string.Equals(host, "::1", StringComparison.Ordinal)
            || string.Equals(host, "[::1]", StringComparison.Ordinal);
    }
}

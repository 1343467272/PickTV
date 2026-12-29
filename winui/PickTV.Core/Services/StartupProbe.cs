using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Net.Http;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

/// <summary>首字节探测结果。</summary>
public readonly record struct StartupProbeResult(bool Ok, long ElapsedMs, int Code, string Detail);

/// <summary>
/// 首字节探测（对齐安卓 <c>StartupProbe</c>），供并线起播选最快线路与 preconnect 使用。
///
/// <para>渐进式地址先发一次廉价的 HEAD；不支持 HEAD 时退回区间 GET。HLS 播放列表只能 GET 并检查
/// body 里的 <c>#EXTM3U</c>。任何失败都返回不健康结果，绝不抛异常，让竞速可以继续下一条线。</para>
/// </summary>
public sealed class StartupProbe
{
    public const int HlsReadLimit = 16 * 1024;
    public const int ProgressiveReadLimit = 32 * 1024;

    private readonly HttpClient _http;

    public StartupProbe()
        : this(CreateDefaultClient())
    {
    }

    /// <summary>测试用：注入自定义 HttpClient。</summary>
    public StartupProbe(HttpClient http) => _http = http ?? throw new ArgumentNullException(nameof(http));

    /// <summary>URL / format 是否描述一个 HLS 播放列表（需要读 body 而不是只看 HEAD）。</summary>
    public static bool IsHls(string? url, string? format)
    {
        if (!string.IsNullOrEmpty(format))
        {
            var value = format.ToLowerInvariant();
            if (value.Contains("mpegurl") || value.Contains("m3u"))
            {
                return true;
            }
        }

        if (string.IsNullOrEmpty(url))
        {
            return false;
        }

        // 代理播放列表把真实扩展名放在 query（如 ...&type=xxx.m3u8），因此检查整段 URL。
        var lower = url.ToLowerInvariant();
        return lower.Contains(".m3u8") || lower.Contains(".m3u");
    }

    public async Task<StartupProbeResult> ProbeAsync(
        string? url,
        IReadOnlyDictionary<string, string>? headers,
        string? format,
        int timeoutMs,
        CancellationToken cancellationToken = default)
    {
        if (string.IsNullOrEmpty(url) || !url.StartsWith("http", StringComparison.OrdinalIgnoreCase))
        {
            return new StartupProbeResult(false, 0, 0, "bad-url");
        }

        var timeout = Math.Max(500, timeoutMs);
        var hls = IsHls(url, format);
        var watch = Stopwatch.StartNew();

        if (!hls)
        {
            var head = await ExecuteAsync(url, headers, head: true, validateHls: false, timeout, cancellationToken)
                .ConfigureAwait(false);
            if (head.Ok)
            {
                return new StartupProbeResult(true, watch.ElapsedMilliseconds, head.Code, "head");
            }

            // 传输层失败（code==0）时区间 GET 也会同样失败，没必要再等一个超时。
            if (head.Code == 0)
            {
                return new StartupProbeResult(false, watch.ElapsedMilliseconds, 0, head.Detail);
            }
        }

        var get = await ExecuteAsync(url, headers, head: false, validateHls: hls, timeout, cancellationToken)
            .ConfigureAwait(false);
        return new StartupProbeResult(get.Ok, watch.ElapsedMilliseconds, get.Code, get.Detail);
    }

    private async Task<StartupProbeResult> ExecuteAsync(
        string url,
        IReadOnlyDictionary<string, string>? headers,
        bool head,
        bool validateHls,
        int timeoutMs,
        CancellationToken cancellationToken)
    {
        var watch = Stopwatch.StartNew();
        try
        {
            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            timeoutCts.CancelAfter(timeoutMs);

            using var request = new HttpRequestMessage(head ? HttpMethod.Head : HttpMethod.Get, url);
            if (!head)
            {
                request.Headers.TryAddWithoutValidation("Range", "bytes=0-" + (ProgressiveReadLimit - 1));
            }

            ApplyHeaders(request, headers);

            using var response = await _http
                .SendAsync(request, HttpCompletionOption.ResponseHeadersRead, timeoutCts.Token)
                .ConfigureAwait(false);

            var code = (int)response.StatusCode;
            if (!response.IsSuccessStatusCode)
            {
                return new StartupProbeResult(false, watch.ElapsedMilliseconds, code, "http-" + code);
            }

            if (head)
            {
                return new StartupProbeResult(true, watch.ElapsedMilliseconds, code, "head");
            }

            await using var stream = await response.Content.ReadAsStreamAsync(timeoutCts.Token).ConfigureAwait(false);
            if (validateHls)
            {
                var text = await ReadTextAsync(stream, HlsReadLimit, timeoutCts.Token).ConfigureAwait(false);
                var ok = text.Contains("#EXTM3U", StringComparison.Ordinal);
                return new StartupProbeResult(ok, watch.ElapsedMilliseconds, code, ok ? "hls" : "not-hls");
            }

            var bytes = await ReadBytesAsync(stream, ProgressiveReadLimit, timeoutCts.Token).ConfigureAwait(false);
            return new StartupProbeResult(bytes.Length > 0, watch.ElapsedMilliseconds, code, "bytes-" + bytes.Length);
        }
        catch (OperationCanceledException)
        {
            return new StartupProbeResult(false, watch.ElapsedMilliseconds, 0, "timeout");
        }
        catch (Exception ex)
        {
            return new StartupProbeResult(false, watch.ElapsedMilliseconds, 0, ex.GetType().Name);
        }
    }

    private static void ApplyHeaders(HttpRequestMessage request, IReadOnlyDictionary<string, string>? headers)
    {
        var effective = HttpHeaderDefaults.WithDefaultUserAgent(headers);
        foreach (var entry in effective)
        {
            if (string.IsNullOrWhiteSpace(entry.Key) || string.IsNullOrWhiteSpace(entry.Value))
            {
                continue;
            }

            try
            {
                request.Headers.TryAddWithoutValidation(entry.Key, entry.Value);
            }
            catch
            {
                // 单个非法头不影响探测。
            }
        }
    }

    private static async Task<string> ReadTextAsync(Stream stream, int limit, CancellationToken ct)
    {
        var data = await ReadBytesAsync(stream, limit, ct).ConfigureAwait(false);
        return data.Length == 0 ? string.Empty : Encoding.UTF8.GetString(data);
    }

    private static async Task<byte[]> ReadBytesAsync(Stream stream, int limit, CancellationToken ct)
    {
        var buffer = new byte[8192];
        using var output = new MemoryStream();
        var total = 0;
        while (total < limit)
        {
            var read = await stream.ReadAsync(buffer.AsMemory(0, Math.Min(buffer.Length, limit - total)), ct)
                .ConfigureAwait(false);
            if (read <= 0)
            {
                break;
            }

            output.Write(buffer, 0, read);
            total += read;
        }

        return output.ToArray();
    }

    private static HttpClient CreateDefaultClient()
    {
        var handler = new SocketsHttpHandler
        {
            AllowAutoRedirect = true,
            MaxAutomaticRedirections = 10,
            AutomaticDecompression = System.Net.DecompressionMethods.GZip
                | System.Net.DecompressionMethods.Deflate,
            ConnectTimeout = TimeSpan.FromSeconds(8),
            PooledConnectionLifetime = TimeSpan.FromMinutes(5),
            // 显式直连：探测用于判定 CDN 是否健康，绝不能走 Windows 系统代理（Clash 等）——
            // 系统代理对部分 CDN 会返回 404，导致竞速误判可用线路为不可用。
            UseProxy = false,
            Proxy = null,
        };

        return new HttpClient(handler)
        {
            Timeout = Timeout.InfiniteTimeSpan,
        };
    }
}

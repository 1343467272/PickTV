using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// Serves media to mpv through a loopback HTTP reverse proxy backed by a disk cache, so the part of
/// the next episode that was pre-fetched can be read locally on switch.
///
/// <p>The player only ever asks for tokens registered here - this is not an open proxy. HLS
/// playlists are rewritten so their segment/key/map/rendition URIs also come back through the proxy,
/// which means pre-cached segments are reused for adaptive streams too.</p>
/// </summary>
public interface IMediaCacheServer
{
    /// <summary>
    /// URL mpv should load; only valid after the URL was registered.
    /// <paramref name="seriesKey"/> 会作为代理 URL 的路径段（形如 <c>/&lt;seriesKey&gt;/play?u=…</c>），
    /// 供 mpv-Yaozhi 的 skip-segments.lua 把同一部剧的手动片头片尾模板稳定关联起来；
    /// 不传时会退化成用 <c>127.0.0.1:&lt;随机端口&gt;</c> 当剧集标识（跨会话即失效）。
    /// </summary>
    string BuildPlaybackUrl(string upstreamUrl, IReadOnlyDictionary<string, string>? headers, string? seriesKey = null);

    /// <summary>
    /// 注册一个「尚未解析」的剧集并返回 mpv 可加载的本机 URL；解析在首次请求该 URL 时才发生，
    /// 这样打开一部几十集的剧不会在起播前把所有集都解析一遍（对齐 AinanPlayer 的 /play/redirect）。
    /// <paramref name="seriesKey"/> 同上，用于跨集共享片头片尾模板。
    /// </summary>
    string RegisterEpisode(Func<CancellationToken, Task<PlaybackSource?>> resolver, string? seriesKey = null);

    /// <summary>Whether <paramref name="upstreamUrl"/> has data pre-fetched locally.</summary>
    bool HasPrefetch(string upstreamUrl);

    /// <summary>Pre-fetches the first <paramref name="fraction"/> (0..1) of the resource into the cache.</summary>
    Task PrefetchAsync(string upstreamUrl, IReadOnlyDictionary<string, string>? headers, double fraction, CancellationToken cancellationToken);

    /// <summary>
    /// 按「设置 → 网络」里的代理开关/地址重建回源 HttpClient（在应用启动、任何请求之前调用）。
    /// 未调用时保持构造时的**直连**默认值——绝不能沿用 .NET 默认的系统代理。
    /// </summary>
    Task LoadNetworkOptionsAsync(IConfigService configService);

    /// <summary>Total bytes of pre-fetched media cached on disk.</summary>
    long GetCacheSizeBytes();

    /// <summary>Deletes every pre-fetched media file.</summary>
    void Clear();

    /// <summary>Deletes files older than <paramref name="maxAge"/>, then oldest-first until under <paramref name="maxBytes"/>.</summary>
    void Prune(TimeSpan maxAge, long maxBytes);
}

public sealed class MediaCacheServer : IMediaCacheServer, IDisposable
{
    private static readonly TimeSpan UpstreamTimeout = TimeSpan.FromSeconds(30);
    private static readonly long UnknownSizeFallback = 8L * 1024 * 1024;

    /// <summary>非 faststart 渐进式文件的尾部缓存大小（moov atom 通常在这里）。</summary>
    private const long TailBytes = 4L * 1024L * 1024L;
    private static readonly string CRLF = Environment.NewLine;
    private const char LF = (char)10;
    private const char CR = (char)13;
    private const char Quote = (char)34;

    private HttpClient _http;
    private readonly string _cacheDir;

    /// <summary>当前 <see cref="_http"/> 生效的代理配置（用于避免设置保存时无谓地重建）。</summary>
    private (bool UseProxy, string? Address) _proxyConfig = (false, null);

    private readonly ConcurrentDictionary<string, SourceEntry> _sources = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<string, string> _formats = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<string, long> _prefetched = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<string, TailEntry> _tails = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<string, Func<CancellationToken, Task<PlaybackSource?>>> _resolvers = new(StringComparer.Ordinal);
    private readonly SemaphoreSlim _resolveGate = new(1, 1);
    private readonly object _gate = new();

    private TcpListener? _listener;
    private CancellationTokenSource? _acceptCts;
    private int _port;

    public MediaCacheServer()
        : this(Path.Combine(AppPaths.CacheDirectory, "precache"))
    {
    }

    /// <summary>Test seam: use an explicit cache directory instead of the app cache.</summary>
    public MediaCacheServer(string cacheDir)
    {
        _cacheDir = cacheDir;
        // 默认直连。mpv 自己取流时不使用任何代理（见 MpvLaunchOptions），本机缓存代理只是代替
        // mpv 去回源，因此这里也绝不能让 .NET 使用 Windows 系统代理：系统代理常是 Clash 之类，
        // 对部分 CDN（如 vip1.lz-cdn5.com）会返回 404，导致本机代理回 502、视频黑屏。
        _http = CreateHttpClient(useProxy: false, address: null);
    }

    /// <summary>
    /// 读取「设置 → 网络」里的代理开关/地址并据此重建回源 <see cref="HttpClient"/>。
    /// 在应用启动、任何播放/预取请求之前调用；未调用时保持构造时的直连默认值。
    /// </summary>
    public async Task LoadNetworkOptionsAsync(IConfigService configService)
    {
        if (configService == null)
        {
            return;
        }

        var useProxy = await configService.GetAsync("Network.UseProxy", false).ConfigureAwait(false);
        var configuredAddress = await configService.GetAsync("Network.ProxyAddress", string.Empty).ConfigureAwait(false);
        var address = string.IsNullOrWhiteSpace(configuredAddress) ? null : configuredAddress!.Trim();
        var target = (useProxy, address);
        if (target == _proxyConfig)
        {
            return;
        }

        var replacement = CreateHttpClient(target.useProxy, address);
        var previous = Interlocked.Exchange(ref _http, replacement);
        _proxyConfig = target;
        try
        {
            previous?.Dispose();
        }
        catch
        {
            // 旧客户端可能在途请求里被回收，忽略。
        }
    }

    /// <summary>
    /// 创建媒体代理回源用的 <see cref="HttpClientHandler"/>。测试可见。
    ///
    /// <paramref name="useProxy"/> 为 false 时**显式关闭系统代理**（关键修复：.NET 默认会走
    /// Windows 系统代理）；为 true 且地址合法时使用该地址，地址缺失则回退直连而不是系统代理。
    /// </summary>
    public static HttpClientHandler CreateHandler(bool useProxy, string? address)
    {
        var handler = new HttpClientHandler
        {
            AllowAutoRedirect = true,
            MaxAutomaticRedirections = 10,
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate,
        };

        var proxy = useProxy ? TryCreateProxy(address) : null;
        if (proxy != null)
        {
            handler.Proxy = proxy;
            handler.UseProxy = true;
        }
        else
        {
            handler.UseProxy = false;
        }

        return handler;
    }

    private static HttpClient CreateHttpClient(bool useProxy, string? address) =>
        new(CreateHandler(useProxy, address))
        {
            Timeout = UpstreamTimeout,
        };

    private static IWebProxy? TryCreateProxy(string? address)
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

    public bool IsRunning => _listener != null;

    public string BuildPlaybackUrl(
        string upstreamUrl,
        IReadOnlyDictionary<string, string>? headers,
        string? seriesKey = null)
    {
        EnsureStarted();
        var token = Register(upstreamUrl, headers);
        return BuildPlayUrl(token, seriesKey);
    }

    public string RegisterEpisode(
        Func<CancellationToken, Task<PlaybackSource?>> resolver,
        string? seriesKey = null)
    {
        EnsureStarted();
        var token = Guid.NewGuid().ToString("N")[..16];
        _resolvers[token] = resolver;
        return BuildPlayUrl(token, seriesKey);
    }

    /// <summary>
    /// 由「站点 + 影片」生成稳定、URL 安全、跨会话不变的剧集标识（16 位十六进制）。
    ///
    /// mpv-Yaozhi 的 skip-segments.lua 对 URL 流会用「上一级路径名」当手动片头片尾模板的
    /// 系列键：代理 URL 若是 <c>/play?u=…</c>，它取到的就是 <c>127.0.0.1:&lt;随机端口&gt;</c>，
    /// 换集会因端口变化而找不到模板。这里用一个稳定哈希作为路径段（<c>/&lt;key&gt;/play?u=…</c>），
    /// 让同一部剧的所有集、以及重启后的同一部剧都映射到同一个模板键。
    /// </summary>
    public static string BuildSeriesKey(string? siteKey, string? mediaId)
    {
        var raw = (siteKey ?? string.Empty).Trim() + "|" + (mediaId ?? string.Empty).Trim();
        if (raw == "|")
        {
            return string.Empty;
        }

        using var sha = SHA1.Create();
        var hash = sha.ComputeHash(Encoding.UTF8.GetBytes(raw));
        return Convert.ToHexString(hash)[..16].ToLowerInvariant();
    }

    private string BuildPlayUrl(string token, string? seriesKey)
    {
        var prefix = string.IsNullOrWhiteSpace(seriesKey)
            ? string.Empty
            : "/" + Uri.EscapeDataString(seriesKey!.Trim());
        return "http://127.0.0.1:" + _port + prefix + "/play?u=" + token;
    }

    public bool HasPrefetch(string upstreamUrl) => _prefetched.ContainsKey(upstreamUrl);

    public async Task PrefetchAsync(string upstreamUrl, IReadOnlyDictionary<string, string>? headers, double fraction, CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(upstreamUrl)) return;
        EnsureStarted();
        Register(upstreamUrl, headers);
        var fractionClamped = Math.Clamp(fraction, 0.01, 1.0);
        try
        {
            if (await IsHlsAsync(upstreamUrl, headers, cancellationToken).ConfigureAwait(false))
            {
                await PrefetchHlsAsync(upstreamUrl, headers, fractionClamped, cancellationToken).ConfigureAwait(false);
            }
            else
            {
                await PrefetchProgressiveAsync(upstreamUrl, headers, fractionClamped, cancellationToken).ConfigureAwait(false);
            }
        }
        catch
        {
            // Pre-caching is best-effort; playback falls back to the direct URL.
        }
    }

    // ---------- registration / keys ----------

    private string Register(string url, IReadOnlyDictionary<string, string>? headers, string? format = null)
    {
        var token = Token(url);
        _sources[token] = new SourceEntry(url, headers);
        if (format != null) _formats[token] = format;
        return token;
    }

    private static string Token(string url)
    {
        using var sha = SHA1.Create();
        var hash = sha.ComputeHash(Encoding.UTF8.GetBytes(url));
        return Convert.ToHexString(hash)[..16].ToLowerInvariant();
    }

    private string CachePath(string token) => Path.Combine(_cacheDir, token + ".bin");
    private string MetaPath(string token) => Path.Combine(_cacheDir, token + ".meta");
    private string TailPath(string token) => Path.Combine(_cacheDir, token + ".tail.bin");

    private void EnsureStarted()
    {
        if (_listener != null) return;
        lock (_gate)
        {
            if (_listener != null) return;
            Directory.CreateDirectory(_cacheDir);
            var listener = new TcpListener(IPAddress.Loopback, 0);
            listener.Start();
            _listener = listener;
            _port = ((IPEndPoint)listener.LocalEndpoint).Port;
            _acceptCts = new CancellationTokenSource();
            _ = Task.Run(() => AcceptLoopAsync(listener, _acceptCts.Token));
        }
    }

    // ---------- prefetch ----------

    private async Task<bool> IsHlsAsync(string url, IReadOnlyDictionary<string, string>? headers, CancellationToken ct)
    {
        var path = SafePath(url);
        if (path.EndsWith(".m3u8", StringComparison.OrdinalIgnoreCase)) return true;
        if (path.EndsWith(".mpd", StringComparison.OrdinalIgnoreCase)) return false;
        try
        {
            using var request = BuildRequest(url, headers);
            using var response = await _http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
            var contentType = response.Content.Headers.ContentType?.MediaType ?? string.Empty;
            if (contentType.Contains("mpegurl", StringComparison.OrdinalIgnoreCase)) return true;
            if (path.EndsWith(".mp4", StringComparison.OrdinalIgnoreCase)
                || path.EndsWith(".mkv", StringComparison.OrdinalIgnoreCase)
                || path.EndsWith(".flv", StringComparison.OrdinalIgnoreCase)) return false;
            if (!response.IsSuccessStatusCode) return false;
            await using var stream = await response.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
            var buffer = new byte[7];
            var read = await stream.ReadAsync(buffer.AsMemory(0, buffer.Length), ct).ConfigureAwait(false);
            return read >= 7 && Encoding.ASCII.GetString(buffer, 0, 7) == "#EXTM3U";
        }
        catch
        {
            return false;
        }
    }

    private async Task PrefetchProgressiveAsync(string url, IReadOnlyDictionary<string, string>? headers, double fraction, CancellationToken ct)
    {
        var token = Token(url);
        long total = await ContentLengthAsync(url, headers, ct).ConfigureAwait(false);
        long budget = total > 0 ? (long)(total * fraction) : UnknownSizeFallback;
        if (budget <= 0) return;

        using var request = BuildRequest(url, headers);
        request.Headers.TryAddWithoutValidation("Range", "bytes=0-" + (budget - 1));
        using var response = await _http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
        if (!response.IsSuccessStatusCode) return;
        await using var stream = await response.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
        var written = await WritePrefixAsync(token, stream, budget, ct).ConfigureAwait(false);
        if (written <= 0) return;
        WriteMeta(token, total, response.Content.Headers.ContentType?.MediaType ?? "application/octet-stream");
        _prefetched[url] = written;
        _formats[token] = "media";

        // 非 faststart 的 MP4 把 moov atom 放在文件尾部，播放器创建解码器前必须先读它；
        // 只缓存头部会把这趟尾部请求留给网络。这里另存一段尾部，供回源 range 请求命中。
        if (total > written + TailBytes)
        {
            await PrefetchTailAsync(token, url, headers, written, total, ct).ConfigureAwait(false);
        }
    }

    private async Task PrefetchTailAsync(
        string token,
        string url,
        IReadOnlyDictionary<string, string>? headers,
        long headBytes,
        long total,
        CancellationToken ct)
    {
        var length = Math.Min(TailBytes, total - headBytes);
        if (length <= 0) return;
        var start = total - length;
        try
        {
            using var request = BuildRequest(url, headers);
            request.Headers.TryAddWithoutValidation("Range", "bytes=" + start + "-" + (total - 1));
            using var response = await _http
                .SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct)
                .ConfigureAwait(false);
            if (!response.IsSuccessStatusCode) return;
            // 只有真的返回 206 才能确认拿到的是尾部；服务器忽略 Range 时返回整段，写入会错位。
            if (response.StatusCode != System.Net.HttpStatusCode.PartialContent) return;

            var path = TailPath(token);
            await using var stream = await response.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
            var written = await WriteToFileAsync(path, stream, length, ct).ConfigureAwait(false);
            if (written > 0)
            {
                _tails[token] = new TailEntry(start, written, total, path);
            }
        }
        catch
        {
            // 尾部预取是 best-effort。
        }
    }

    private async Task PrefetchHlsAsync(string url, IReadOnlyDictionary<string, string>? headers, double fraction, CancellationToken ct)
    {
        var baseUrl = url;
        var playlist = await FetchTextAsync(baseUrl, headers, ct).ConfigureAwait(false);
        if (playlist == null) return;

        if (playlist.Contains("#EXT-X-STREAM-INF", StringComparison.Ordinal))
        {
            var variant = PickVariant(playlist, baseUrl);
            if (variant == null) return;
            baseUrl = variant;
            playlist = await FetchTextAsync(baseUrl, headers, ct).ConfigureAwait(false);
            if (playlist == null) return;
        }

        await CacheWholeAsync(baseUrl, headers, ct).ConfigureAwait(false);
        _formats[Token(baseUrl)] = "hls";

        var (segments, durations) = ParseMedia(playlist, baseUrl);
        foreach (var extra in ParseExtraResources(playlist, baseUrl))
        {
            await CacheWholeAsync(extra, headers, ct).ConfigureAwait(false);
        }

        var total = durations.Sum();
        if (total <= 0) return;
        var target = total * fraction;
        double accumulated = 0;
        for (var i = 0; i < segments.Count; i++)
        {
            ct.ThrowIfCancellationRequested();
            await CacheWholeAsync(segments[i], headers, ct).ConfigureAwait(false);
            accumulated += durations[i];
            if (accumulated >= target) break;
        }

        _prefetched[url] = segments.Count;
    }

    private async Task CacheWholeAsync(string url, IReadOnlyDictionary<string, string>? headers, CancellationToken ct)
    {
        try
        {
            var token = Register(url, headers);
            using var request = BuildRequest(url, headers);
            using var response = await _http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode) return;
            await using var stream = await response.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
            var written = await WritePrefixAsync(token, stream, long.MaxValue, ct).ConfigureAwait(false);
            WriteMeta(token, written, response.Content.Headers.ContentType?.MediaType ?? "application/octet-stream");
        }
        catch
        {
            // best effort
        }
    }

    private async Task<long> ContentLengthAsync(string url, IReadOnlyDictionary<string, string>? headers, CancellationToken ct)
    {
        try
        {
            using var request = BuildRequest(url, headers);
            request.Method = HttpMethod.Head;
            using var response = await _http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
            var length = SizeOf(response);
            if (length > 0) return length;
        }
        catch
        {
            // 部分 CDN 的 HEAD 会被拒或返回 206/无长度，继续用区间 GET。
        }

        // 有些 CDN 对 HEAD 回 206 / 不给长度；要一个字节并从 Content-Range 读总长。
        try
        {
            using var request = BuildRequest(url, headers);
            request.Headers.TryAddWithoutValidation("Range", "bytes=0-0");
            using var response = await _http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
            return SizeOf(response);
        }
        catch
        {
            return -1;
        }
    }

    /// <summary>优先取 Content-Range 里的总长，其次 Content-Length。</summary>
    private static long SizeOf(HttpResponseMessage response)
    {
        try
        {
            if (response.Content.Headers.ContentRange?.Length is { } ranged && ranged > 0) return ranged;
            if (response.Content.Headers.ContentLength is { } length && length > 0) return length;
        }
        catch
        {
            // ignore
        }
        return -1;
    }

    private Task<long> WritePrefixAsync(string token, Stream source, long budget, CancellationToken ct)
        => WriteToFileAsync(CachePath(token), source, budget, ct);

    private static async Task<long> WriteToFileAsync(string path, Stream source, long budget, CancellationToken ct)
    {
        var directory = Path.GetDirectoryName(path);
        if (!string.IsNullOrEmpty(directory)) Directory.CreateDirectory(directory);
        var buffer = new byte[128 * 1024];
        long written = 0;
        await using var file = new FileStream(path, FileMode.Create, FileAccess.Write, FileShare.Read);
        while (written < budget)
        {
            ct.ThrowIfCancellationRequested();
            var toRead = (int)Math.Min(buffer.Length, budget - written);
            var read = await source.ReadAsync(buffer.AsMemory(0, toRead), ct).ConfigureAwait(false);
            if (read <= 0) break;
            await file.WriteAsync(buffer.AsMemory(0, read), ct).ConfigureAwait(false);
            written += read;
        }
        return written;
    }

    private void WriteMeta(string token, long total, string contentType)
    {
        try
        {
            File.WriteAllText(MetaPath(token), total.ToString(CultureInfo.InvariantCulture) + LF + contentType, Encoding.UTF8);
        }
        catch
        {
            // best effort
        }
    }

    private (long Total, string ContentType) ReadMeta(string token)
    {
        try
        {
            if (!File.Exists(MetaPath(token))) return (-1, "application/octet-stream");
            var lines = File.ReadAllLines(MetaPath(token));
            var total = lines.Length > 0 && long.TryParse(lines[0], NumberStyles.Integer, CultureInfo.InvariantCulture, out var value) ? value : -1;
            var contentType = lines.Length > 1 ? lines[1] : "application/octet-stream";
            return (total, contentType);
        }
        catch
        {
            return (-1, "application/octet-stream");
        }
    }

    // ---------- HTTP server ----------

    private async Task AcceptLoopAsync(TcpListener listener, CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            TcpClient client;
            try
            {
                client = await listener.AcceptTcpClientAsync(ct).ConfigureAwait(false);
            }
            catch
            {
                break;
            }
            _ = Task.Run(() => HandleClientAsync(client), CancellationToken.None);
        }
    }

    private async Task HandleClientAsync(TcpClient client)
    {
        try
        {
            using (client)
            await using (var stream = client.GetStream())
            {
                var request = await ReadRequestAsync(stream).ConfigureAwait(false);
                if (request == null) return;
                await RouteAsync(stream, request).ConfigureAwait(false);
            }
        }
        catch
        {
            // A failed request must never take the server down.
        }
    }

    private static async Task<HttpRequest?> ReadRequestAsync(NetworkStream stream)
    {
        var buffer = new byte[16 * 1024];
        var total = 0;
        while (total < buffer.Length)
        {
            var read = await stream.ReadAsync(buffer.AsMemory(total), CancellationToken.None).ConfigureAwait(false);
            if (read <= 0) return null;
            total += read;
            var text = Encoding.ASCII.GetString(buffer, 0, total);
            var end = text.IndexOf(CRLF + CRLF, StringComparison.Ordinal);
            if (end < 0) continue;
            var lines = text[..end].Split(CRLF);
            var parts = lines[0].Split(' ');
            if (parts.Length < 2) return null;
            var headers = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            for (var i = 1; i < lines.Length; i++)
            {
                var colon = lines[i].IndexOf(':');
                if (colon <= 0) continue;
                headers[lines[i][..colon].Trim()] = lines[i][(colon + 1)..].Trim();
            }
            return new HttpRequest(parts[0], parts[1], headers);
        }
        return null;
    }

    private async Task RouteAsync(NetworkStream stream, HttpRequest request)
    {
        var path = request.Target;
        var queryIndex = path.IndexOf('?');
        var route = queryIndex < 0 ? path : path[..queryIndex];
        var query = queryIndex < 0 ? string.Empty : path[(queryIndex + 1)..];
        var token = GetQueryValue(query, "u");
        if (string.IsNullOrEmpty(token))
        {
            await WriteErrorAsync(stream, 404, "Not Found").ConfigureAwait(false);
            return;
        }

        if (!_sources.TryGetValue(token, out var entry))
        {
            entry = await ResolveEpisodeAsync(token).ConfigureAwait(false);
            if (entry == null)
            {
                await WriteErrorAsync(stream, 404, "Not Found").ConfigureAwait(false);
                return;
            }
        }

        if (IsPlayRoute(route) && IsPlaylist(token, entry.Url))
        {
            await ServePlaylistAsync(stream, token, entry).ConfigureAwait(false);
            return;
        }

        await ServeResourceAsync(stream, token, entry, request.Headers).ConfigureAwait(false);
    }

    /// <summary>
    /// 是否为播放入口路径。剧集标识段会把路径变成 <c>/&lt;seriesKey&gt;/play</c>，
    /// 因此不能再只比较 <c>"/play"</c>；以 <c>/play</c> 结尾即视为播放入口（HLS 变体仍是裸 <c>/play</c>）。
    /// </summary>
    private static bool IsPlayRoute(string route) =>
        route.EndsWith("/play", StringComparison.Ordinal);

    /// <summary>
    /// 惰性解析一个已注册的剧集：解析成功后把结果写入 _sources[token]，之后的请求（含 HLS 分片）
    /// 都直接走常规代理逻辑。同一 token 的并发请求只解析一次。
    /// </summary>
    private async Task<SourceEntry?> ResolveEpisodeAsync(string token)
    {
        if (!_resolvers.TryGetValue(token, out var resolver))
        {
            return null;
        }

        await _resolveGate.WaitAsync().ConfigureAwait(false);
        try
        {
            if (_sources.TryGetValue(token, out var cached))
            {
                return cached;
            }

            if (!_resolvers.TryGetValue(token, out resolver))
            {
                return null;
            }

            PlaybackSource? source = null;
            try
            {
                source = await resolver(CancellationToken.None).ConfigureAwait(false);
            }
            catch
            {
                // 解析失败按 404 处理，mpv 会在该集上报错，不影响其它集。
            }

            _resolvers.TryRemove(token, out _);

            if (source == null || string.IsNullOrWhiteSpace(source.Url))
            {
                return null;
            }

            var resolved = new SourceEntry(source.Url!, source.Headers);
            _sources[token] = resolved;
            return resolved;
        }
        finally
        {
            _resolveGate.Release();
        }
    }

    private bool IsPlaylist(string token, string url)
    {
        if (_formats.TryGetValue(token, out var format) && format == "hls") return true;
        return SafePath(url).EndsWith(".m3u8", StringComparison.OrdinalIgnoreCase);
    }

    private async Task ServePlaylistAsync(NetworkStream stream, string token, SourceEntry entry)
    {
        var text = await FetchTextAsync(entry.Url, entry.Headers, CancellationToken.None).ConfigureAwait(false);
        if (text == null)
        {
            await WriteErrorAsync(stream, 502, "Upstream playlist unavailable").ConfigureAwait(false);
            return;
        }

        var rewritten = RewritePlaylist(text, entry.Url, (absolute, isPlaylist) =>
        {
            var childToken = Register(absolute, entry.Headers, isPlaylist ? "hls" : "media");
            return (isPlaylist ? "/play?u=" : "/raw?u=") + childToken;
        });

        var body = Encoding.UTF8.GetBytes(rewritten);
        var header = "HTTP/1.1 200 OK" + CRLF
            + "Content-Type: application/vnd.apple.mpegurl" + CRLF
            + "Content-Length: " + body.Length + CRLF
            + "Connection: close" + CRLF + CRLF;
        await stream.WriteAsync(Encoding.ASCII.GetBytes(header)).ConfigureAwait(false);
        await stream.WriteAsync(body).ConfigureAwait(false);
    }

    private async Task ServeResourceAsync(NetworkStream stream, string token, SourceEntry entry, IReadOnlyDictionary<string, string> requestHeaders)
    {
        var cachePath = CachePath(token);
        var cachedLength = File.Exists(cachePath) ? new FileInfo(cachePath).Length : 0;
        var (total, contentType) = ReadMeta(token);
        var range = ParseRange(requestHeaders.TryGetValue("Range", out var value) ? value : null);

        try
        {
            if (cachedLength > 0 && (range == null || range.Value.Start < cachedLength))
            {
                await ServeFromCacheAsync(stream, cachePath, cachedLength, total, contentType, entry, range).ConfigureAwait(false);
                return;
            }

            // 尾部缓存命中：播放器为 non-faststart MP4 读 moov atom 时会单独请求尾部 range，
            // 直接从本地尾部文件返回 206，省掉一次回源。
            if (range != null
                && _tails.TryGetValue(token, out var tail)
                && await TryServeTailAsync(stream, tail, range.Value, contentType).ConfigureAwait(false))
            {
                return;
            }

            await ProxyAsync(stream, entry, requestHeaders, contentType).ConfigureAwait(false);
        }
        catch
        {
            // Nothing else to do; mpv will surface the error.
        }
    }

    private async Task ServeFromCacheAsync(NetworkStream stream, string cachePath, long cachedLength, long total, string contentType, SourceEntry entry, (long Start, long? End)? range)
    {
        var start = range?.Start ?? 0;
        var end = range?.End ?? (total > 0 ? total - 1 : -1);
        var isPartial = range != null || total > 0;
        var status = isPartial ? "206 Partial Content" : "200 OK";
        var sb = new StringBuilder();
        sb.Append("HTTP/1.1 ").Append(status).Append(CRLF);
        sb.Append("Content-Type: ").Append(contentType).Append(CRLF);
        sb.Append("Accept-Ranges: bytes").Append(CRLF);
        if (end >= 0 && total > 0) sb.Append("Content-Range: bytes ").Append(start).Append('-').Append(end).Append('/').Append(total).Append(CRLF);
        if (end >= 0) sb.Append("Content-Length: ").Append(end - start + 1).Append(CRLF);
        sb.Append("Connection: close").Append(CRLF).Append(CRLF);
        await stream.WriteAsync(Encoding.ASCII.GetBytes(sb.ToString())).ConfigureAwait(false);

        var serveEnd = end >= 0 ? Math.Min(end, cachedLength - 1) : cachedLength - 1;
        if (serveEnd >= start)
        {
            await using var file = new FileStream(cachePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            file.Seek(start, SeekOrigin.Begin);
            var buffer = new byte[128 * 1024];
            var remaining = serveEnd - start + 1;
            while (remaining > 0)
            {
                var read = await file.ReadAsync(buffer.AsMemory(0, (int)Math.Min(buffer.Length, remaining))).ConfigureAwait(false);
                if (read <= 0) break;
                await stream.WriteAsync(buffer.AsMemory(0, read)).ConfigureAwait(false);
                remaining -= read;
            }
        }

        if (end < 0 || end >= cachedLength)
        {
            await CopyUpstreamAsync(stream, entry, cachedLength).ConfigureAwait(false);
        }
    }

    /// <summary>
    /// 当请求的 range 完整落在已缓存的尾部区间内时，从尾部文件返回 206；否则返回 false 交给回源。
    /// 跨边界（部分在尾部、部分不在）不处理，避免拼错数据。
    /// </summary>
    private async Task<bool> TryServeTailAsync(
        NetworkStream stream,
        TailEntry tail,
        (long Start, long? End) range,
        string contentType)
    {
        var start = range.Start;
        var end = range.End ?? tail.Total - 1;
        var tailEnd = tail.Start + tail.Length - 1;
        if (start < tail.Start || end > tailEnd || end < start)
        {
            return false;
        }

        if (!File.Exists(tail.Path))
        {
            return false;
        }

        var header = new StringBuilder();
        header.Append("HTTP/1.1 206 Partial Content").Append(CRLF);
        header.Append("Content-Type: ").Append(contentType).Append(CRLF);
        header.Append("Accept-Ranges: bytes").Append(CRLF);
        header.Append("Content-Range: bytes ").Append(start).Append('-').Append(end).Append('/').Append(tail.Total).Append(CRLF);
        header.Append("Content-Length: ").Append(end - start + 1).Append(CRLF);
        header.Append("Connection: close").Append(CRLF).Append(CRLF);
        await stream.WriteAsync(Encoding.ASCII.GetBytes(header.ToString())).ConfigureAwait(false);

        await using var file = new FileStream(tail.Path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
        file.Seek(start - tail.Start, SeekOrigin.Begin);
        var buffer = new byte[128 * 1024];
        var remaining = end - start + 1;
        while (remaining > 0)
        {
            var read = await file.ReadAsync(buffer.AsMemory(0, (int)Math.Min(buffer.Length, remaining))).ConfigureAwait(false);
            if (read <= 0) break;
            await stream.WriteAsync(buffer.AsMemory(0, read)).ConfigureAwait(false);
            remaining -= read;
        }

        return true;
    }

    private async Task ProxyAsync(NetworkStream stream, SourceEntry entry, IReadOnlyDictionary<string, string> requestHeaders, string contentType)
    {
        using var request = BuildRequest(entry.Url, entry.Headers);
        if (requestHeaders.TryGetValue("Range", out var range) && !string.IsNullOrWhiteSpace(range))
        {
            request.Headers.TryAddWithoutValidation("Range", range);
        }
        using var response = await _http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead).ConfigureAwait(false);
        var type = response.Content.Headers.ContentType?.MediaType ?? contentType;
        var length = response.Content.Headers.ContentLength;
        var sb = new StringBuilder();
        sb.Append("HTTP/1.1 ").Append((int)response.StatusCode).Append(' ').Append(response.ReasonPhrase).Append(CRLF);
        sb.Append("Content-Type: ").Append(type).Append(CRLF);
        sb.Append("Accept-Ranges: bytes").Append(CRLF);
        if (response.Content.Headers.ContentRange != null) sb.Append("Content-Range: ").Append(response.Content.Headers.ContentRange).Append(CRLF);
        if (length.HasValue) sb.Append("Content-Length: ").Append(length.Value).Append(CRLF);
        sb.Append("Connection: close").Append(CRLF).Append(CRLF);
        await stream.WriteAsync(Encoding.ASCII.GetBytes(sb.ToString())).ConfigureAwait(false);
        await using var upstream = await response.Content.ReadAsStreamAsync().ConfigureAwait(false);
        await upstream.CopyToAsync(stream, 128 * 1024).ConfigureAwait(false);
    }

    private async Task CopyUpstreamAsync(NetworkStream stream, SourceEntry entry, long offset)
    {
        using var request = BuildRequest(entry.Url, entry.Headers);
        request.Headers.TryAddWithoutValidation("Range", "bytes=" + offset + "-");
        using var response = await _http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead).ConfigureAwait(false);
        if (!response.IsSuccessStatusCode) return;
        // If the origin ignored our Range and returned the whole file, appending it after the cached
        // prefix would corrupt the response - bail out instead.
        if (offset > 0 && response.StatusCode == HttpStatusCode.OK) return;
        await using var upstream = await response.Content.ReadAsStreamAsync().ConfigureAwait(false);
        await upstream.CopyToAsync(stream, 128 * 1024).ConfigureAwait(false);
    }

    // ---------- helpers ----------

    private HttpRequestMessage BuildRequest(string url, IReadOnlyDictionary<string, string>? headers)
    {
        var request = new HttpRequestMessage(HttpMethod.Get, url);
        // 播放器（mpv）会下发默认 UA；代理/预取必须发同一个，否则按 UA 判定的 CDN 会返回
        // 403 或不同 body（HLS 内容探测会因此失败）。对齐安卓 f1eb957 的 withDefaultUa。
        var effective = HttpHeaderDefaults.WithDefaultUserAgent(headers);
        foreach (var header in effective)
        {
            if (string.IsNullOrWhiteSpace(header.Key) || string.IsNullOrWhiteSpace(header.Value)) continue;
            request.Headers.TryAddWithoutValidation(header.Key, header.Value);
        }
        return request;
    }

    private async Task<string?> FetchTextAsync(string url, IReadOnlyDictionary<string, string>? headers, CancellationToken ct)
    {
        try
        {
            using var request = BuildRequest(url, headers);
            using var response = await _http.SendAsync(request, HttpCompletionOption.ResponseContentRead, ct).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode) return null;
            return await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        }
        catch
        {
            return null;
        }
    }

    private static async Task WriteErrorAsync(NetworkStream stream, int status, string message)
    {
        var body = Encoding.UTF8.GetBytes(message);
        var header = "HTTP/1.1 " + status + " " + message + CRLF
            + "Content-Type: text/plain" + CRLF
            + "Content-Length: " + body.Length + CRLF
            + "Connection: close" + CRLF + CRLF;
        await stream.WriteAsync(Encoding.ASCII.GetBytes(header)).ConfigureAwait(false);
        await stream.WriteAsync(body).ConfigureAwait(false);
    }

    private static string GetQueryValue(string query, string key)
    {
        foreach (var pair in query.Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var equals = pair.IndexOf('=');
            if (equals <= 0) continue;
            if (pair[..equals] == key) return Uri.UnescapeDataString(pair[(equals + 1)..]);
        }
        return string.Empty;
    }

    private static (long Start, long? End)? ParseRange(string? range)
    {
        if (string.IsNullOrWhiteSpace(range) || !range.StartsWith("bytes=", StringComparison.OrdinalIgnoreCase)) return null;
        var spec = range["bytes=".Length..].Split(',')[0].Trim();
        var dash = spec.IndexOf('-');
        if (dash < 0) return null;
        var startText = spec[..dash];
        var endText = spec[(dash + 1)..];
        if (!long.TryParse(startText, out var start)) return null;
        long? end = string.IsNullOrEmpty(endText) ? null : (long.TryParse(endText, out var parsed) ? parsed : null);
        return (start, end);
    }

    private static string SafePath(string url)
    {
        try
        {
            return new Uri(url, UriKind.Absolute).AbsolutePath;
        }
        catch
        {
            return url;
        }
    }

    /// <summary>
    /// Rewrites an HLS playlist. <paramref name="mapUrl"/> receives an absolute child URL and whether
    /// that child is itself a playlist (variant/rendition) and returns the URL to substitute.
    /// </summary>
    public static string RewritePlaylist(string playlist, string baseUrl, Func<string, bool, string> mapUrl)
    {
        var builder = new StringBuilder(playlist.Length + 128);
        var pendingVariant = false;
        foreach (var raw in playlist.Split(LF))
        {
            var line = raw.TrimEnd(CR);
            if (line.StartsWith("#EXT-X-MEDIA:", StringComparison.Ordinal))
            {
                builder.Append(ReplaceUriAttribute(line, baseUrl, uri => mapUrl(uri, true))).Append(LF);
            }
            else if (line.StartsWith("#EXT-X-KEY:", StringComparison.Ordinal) || line.StartsWith("#EXT-X-MAP:", StringComparison.Ordinal))
            {
                builder.Append(ReplaceUriAttribute(line, baseUrl, uri => mapUrl(uri, false))).Append(LF);
            }
            else if (line.StartsWith("#EXT-X-STREAM-INF", StringComparison.Ordinal))
            {
                pendingVariant = true;
                builder.Append(line).Append(LF);
            }
            else if (line.StartsWith('#'))
            {
                builder.Append(line).Append(LF);
            }
            else if (line.Length > 0)
            {
                builder.Append(mapUrl(Resolve(baseUrl, line), pendingVariant)).Append(LF);
                pendingVariant = false;
            }
            else
            {
                builder.Append(LF);
            }
        }
        return builder.ToString();
    }

    private static string ReplaceUriAttribute(string line, string baseUrl, Func<string, string> map)
    {
        var marker = "URI=" + Quote;
        var index = line.IndexOf(marker, StringComparison.OrdinalIgnoreCase);
        if (index < 0) return line;
        var valueStart = index + marker.Length;
        var valueEnd = line.IndexOf(Quote, valueStart);
        if (valueEnd < 0) return line;
        var uri = Resolve(baseUrl, line[valueStart..valueEnd]);
        return line[..valueStart] + map(uri) + line[valueEnd..];
    }

    private static string Resolve(string baseUrl, string reference)
    {
        try
        {
            return Uri.TryCreate(new Uri(baseUrl, UriKind.Absolute), reference, out var absolute)
                ? absolute.ToString()
                : reference;
        }
        catch
        {
            return reference;
        }
    }

    private static string? PickVariant(string playlist, string baseUrl)
    {
        long bandwidth = -1;
        long best = -1;
        string? chosen = null;
        foreach (var raw in playlist.Split(LF))
        {
            var line = raw.TrimEnd(CR);
            if (line.StartsWith("#EXT-X-STREAM-INF", StringComparison.Ordinal))
            {
                bandwidth = ParseBandwidth(line);
            }
            else if (line.Length > 0 && !line.StartsWith('#'))
            {
                if (bandwidth > best)
                {
                    best = bandwidth;
                    chosen = Resolve(baseUrl, line);
                }
                bandwidth = -1;
            }
        }
        return chosen;
    }

    private static long ParseBandwidth(string line)
    {
        var index = line.IndexOf("BANDWIDTH=", StringComparison.OrdinalIgnoreCase);
        if (index < 0) return -1;
        index += "BANDWIDTH=".Length;
        var end = index;
        while (end < line.Length && char.IsDigit(line[end])) end++;
        return long.TryParse(line[index..end], out var value) ? value : -1;
    }

    private static (List<string> Segments, List<double> Durations) ParseMedia(string playlist, string baseUrl)
    {
        var segments = new List<string>();
        var durations = new List<double>();
        double pending = -1;
        foreach (var raw in playlist.Split(LF))
        {
            var line = raw.TrimEnd(CR);
            if (line.StartsWith("#EXTINF:", StringComparison.Ordinal))
            {
                var spec = line["#EXTINF:".Length..];
                var comma = spec.IndexOf(',');
                var value = comma >= 0 ? spec[..comma] : spec;
                pending = double.TryParse(value, NumberStyles.Float, CultureInfo.InvariantCulture, out var parsed) ? parsed : -1;
            }
            else if (line.Length > 0 && !line.StartsWith('#'))
            {
                if (pending >= 0)
                {
                    segments.Add(Resolve(baseUrl, line));
                    durations.Add(pending);
                    pending = -1;
                }
            }
        }
        return (segments, durations);
    }

    private static IEnumerable<string> ParseExtraResources(string playlist, string baseUrl)
    {
        foreach (var raw in playlist.Split(LF))
        {
            var line = raw.TrimEnd(CR);
            if (!line.StartsWith("#EXT-X-KEY:", StringComparison.Ordinal) && !line.StartsWith("#EXT-X-MAP:", StringComparison.Ordinal)) continue;
            var marker = "URI=" + Quote;
            var index = line.IndexOf(marker, StringComparison.OrdinalIgnoreCase);
            if (index < 0) continue;
            var valueStart = index + marker.Length;
            var valueEnd = line.IndexOf(Quote, valueStart);
            if (valueEnd < 0) continue;
            yield return Resolve(baseUrl, line[valueStart..valueEnd]);
        }
    }

    public long GetCacheSizeBytes()
    {
        try
        {
            if (!Directory.Exists(_cacheDir)) return 0;
            return Directory.EnumerateFiles(_cacheDir, "*.bin").Sum(path => new FileInfo(path).Length);
        }
        catch
        {
            return 0;
        }
    }

    public void Clear()
    {
        _tails.Clear();
        try
        {
            if (Directory.Exists(_cacheDir)) Directory.Delete(_cacheDir, recursive: true);
        }
        catch
        {
            // best effort
        }
    }

    public void Prune(TimeSpan maxAge, long maxBytes)
    {
        try
        {
            if (!Directory.Exists(_cacheDir)) return;
            var cutoff = DateTime.UtcNow - maxAge;
            var files = new List<FileInfo>();
            foreach (var path in Directory.EnumerateFiles(_cacheDir, "*.bin"))
            {
                var info = new FileInfo(path);
                if (info.LastWriteTimeUtc < cutoff)
                {
                    DeleteWithMeta(info);
                    continue;
                }
                files.Add(info);
            }

            long total = files.Sum(info => info.Length);
            if (total > maxBytes)
            {
                foreach (var info in files.OrderBy(info => info.LastWriteTimeUtc))
                {
                    if (total <= maxBytes) break;
                    total -= info.Length;
                    DeleteWithMeta(info);
                }
            }

            // 清掉已被剪枝（或丢失）的尾部缓存记录。
            foreach (var pair in _tails.ToArray())
            {
                if (!File.Exists(pair.Value.Path))
                {
                    _tails.TryRemove(pair.Key, out _);
                }
            }
        }
        catch
        {
            // best effort
        }
    }

    private void DeleteWithMeta(FileInfo file)
    {
        try
        {
            file.Delete();
        }
        catch
        {
            // ignore
        }
        try
        {
            var meta = Path.Combine(_cacheDir, Path.GetFileNameWithoutExtension(file.Name) + ".meta");
            if (File.Exists(meta)) File.Delete(meta);
        }
        catch
        {
            // ignore
        }
    }

    public void Dispose()
    {
        try
        {
            _acceptCts?.Cancel();
        }
        catch
        {
            // ignore
        }
        try
        {
            _listener?.Stop();
        }
        catch
        {
            // ignore
        }
        _listener = null;
        _http.Dispose();
    }

    private sealed record SourceEntry(string Url, IReadOnlyDictionary<string, string>? Headers);

    private sealed record TailEntry(long Start, long Length, long Total, string Path);

    private sealed record HttpRequest(string Method, string Target, Dictionary<string, string> Headers);
}

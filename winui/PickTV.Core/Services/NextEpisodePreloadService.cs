using System;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <inheritdoc />
public sealed class NextEpisodePreloadService : INextEpisodePreloadService, IDisposable
{
    private const string KeyEnabled = "Preload.Enabled";
    private const string KeyExpireMinutes = "Preload.ExpireMinutes";
    private const string KeyMaxEntries = "Preload.MaxEntries";
    private const string KeyProgressPercent = "Preload.ProgressPercent";
    private const string KeyCachePercent = "Preload.CachePercent";

    private static readonly TimeSpan CleanInterval = TimeSpan.FromHours(6);
    private static readonly TimeSpan MediaCacheMaxAge = TimeSpan.FromHours(6);
    private const long MediaCacheMaxBytes = 2L * 1024 * 1024 * 1024;

    private readonly IVodRepository _vodRepository;
    private readonly IConfigService _configService;
    private readonly IMediaCacheServer _mediaCache;
    private readonly object _gate = new();

    private CancellationTokenSource? _cts;
    private Timer? _timer;
    private bool _disposed;

    public NextEpisodePreloadService(IVodRepository vodRepository, IConfigService configService, PreloadCache cache, IMediaCacheServer mediaCache)
    {
        _vodRepository = vodRepository;
        _configService = configService;
        Cache = cache;
        _mediaCache = mediaCache;
    }

    public PreloadCache Cache { get; }

    public async Task LoadOptionsAsync()
    {
        try
        {
            var enabled = await _configService.GetAsync(KeyEnabled, true);
            var minutes = await _configService.GetAsync(KeyExpireMinutes, PreloadOptions.DefaultExpireMinutes);
            var maxEntries = await _configService.GetAsync(KeyMaxEntries, PreloadOptions.DefaultMaxEntries);
            var progressPercent = await _configService.GetAsync(KeyProgressPercent, PreloadOptions.DefaultProgressPercent);
            var cachePercent = await _configService.GetAsync(KeyCachePercent, PreloadOptions.DefaultCachePercent);

            Cache.Options.Enabled = enabled;
            Cache.Options.ApplyExpireMinutes(minutes);
            Cache.Options.ApplyMaxEntries(maxEntries);
            Cache.Options.ApplyProgressPercent(progressPercent);
            Cache.Options.ApplyCachePercent(cachePercent);
        }
        catch
        {
            // Settings are optional; keep the built-in defaults on failure.
        }
    }

    public void Preload(Site site, string flag, string? nextUrl)
    {
        if (_disposed || !Cache.Options.Enabled) return;
        if (site == null || string.IsNullOrWhiteSpace(nextUrl)) return;

        var key = PreloadCache.BuildKey(site.Key, flag, nextUrl);
        if (Cache.Contains(key)) return;

        CancellationTokenSource cts;
        lock (_gate)
        {
            _cts?.Cancel();
            _cts?.Dispose();
            cts = new CancellationTokenSource();
            _cts = cts;
        }

        _ = Task.Run(async () =>
        {
            try
            {
                var source = await _vodRepository.ResolvePlaybackAsync(site, flag, nextUrl);
                if (cts.IsCancellationRequested || _disposed) return;
                if (source != null) Cache.Put(key, source);
            }
            catch
            {
                // Preloading is opportunistic; failures are silently ignored and retried later.
            }
        }, cts.Token);
    }

    public void Cancel()
    {
        lock (_gate)
        {
            _cts?.Cancel();
        }
    }

    public void StartPeriodicCleanup()
    {
        if (_disposed || _timer != null) return;
        // Fire once immediately (also prunes a cache left over from a previous run), then every 6h.
        _timer = new Timer(_ =>
        {
            try
            {
                Cache.Prune();
                _mediaCache.Prune(MediaCacheMaxAge, MediaCacheMaxBytes);
            }
            catch
            {
                // Cleanup is best-effort.
            }
        }, null, TimeSpan.Zero, CleanInterval);
    }

    public void Dispose()
    {
        _disposed = true;
        lock (_gate)
        {
            _cts?.Cancel();
            _cts?.Dispose();
            _cts = null;
        }
        _timer?.Dispose();
        _timer = null;
    }
}

using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 预解析详情页即将播放的剧集（对齐安卓 <c>DetailPreloader</c>），让点击不必再等蜘蛛往返。
///
/// <ul>
///   <li><see cref="PreloadAtTap"/> 在列表点击时运行：拉详情放进 <see cref="DetailCache"/>（详情页秒开），
///       并解析第一条线路的首个可播集；</li>
///   <li><see cref="PreloadEpisode"/> 在详情页点某一集 / 起播前立即调用：起播页还在装配时解析就已并发进行；</li>
///   <li><see cref="PreloadLines"/> 在详情选线后预热其余线路（最多 <see cref="StartupOptions.MaxLines"/> 条），
///       因为切线路也会立即起播；</li>
///   <li><see cref="TryConsume"/> 让起播复用在途解析，避免重复请求。失败时调用方回退普通解析。</li>
/// </ul>
///
/// <para>只预解析链接、不预取媒体内容：Windows 端下一集内容预取已有独立机制
/// （<see cref="VodPlayerViewModel"/> 进度阈值 → <see cref="MediaCacheServer"/>）。</para>
/// </summary>
public sealed class DetailPreloader : IDisposable
{
    /// <summary>并发在途解析上限，限制快速连续点击造成的突发。</summary>
    private const int MaxInFlight = 10;

    private readonly IVodRepository _repository;
    private readonly PreloadCache _cache;
    private readonly DetailCache _details;
    private readonly StartupSettingsService _settings;
    private readonly ConcurrentDictionary<string, InFlight> _inFlight = new(StringComparer.Ordinal);
    private bool _disposed;

    public DetailPreloader(
        IVodRepository repository,
        PreloadCache cache,
        DetailCache details,
        StartupSettingsService settings)
    {
        _repository = repository;
        _cache = cache;
        _details = details;
        _settings = settings;
    }

    /// <summary>列表点击即预热详情与待看集；在后台执行，失败忽略。</summary>
    public void PreloadAtTap(Site? site, string? id)
    {
        if (!_settings.Options.DetailPreloadEnabled || _disposed)
        {
            return;
        }

        if (site == null || string.IsNullOrWhiteSpace(site.Key) || string.IsNullOrWhiteSpace(id))
        {
            return;
        }

        if (_details.Contains(site.Key, id))
        {
            return;
        }

        var key = DetailCache.BuildKey(site.Key, id);
        _ = Task.Run(async () =>
        {
            try
            {
                var detail = await _repository.GetDetailAsync(site, id).ConfigureAwait(false);
                if (detail == null || detail.PlayLines.Count == 0)
                {
                    return;
                }

                _details.Put(site.Key, id, detail);
                var line = detail.PlayLines.FirstOrDefault(l => l != null);
                var episode = line == null ? null : FirstPlayable(line);
                if (line == null || episode == null)
                {
                    return;
                }

                StartResolve(site, line.Name, episode.Url, episode.Name);
            }
            catch
            {
                // 预热是机会性的，失败不影响正常流程。
            }
        });
    }

    /// <summary>用户点了某一集 / 即将导航到播放页时调用，起播可复用在途解析。</summary>
    public void PreloadEpisode(Site? site, PlayLine? line, Episode? episode)
    {
        if (!_settings.Options.DetailPreloadEnabled || _disposed)
        {
            return;
        }

        if (site == null || line == null || episode == null)
        {
            return;
        }

        if (string.IsNullOrWhiteSpace(episode.Url)
            || !episode.Url.StartsWith("http", StringComparison.OrdinalIgnoreCase))
        {
            return;
        }

        StartResolve(site, line.Name, episode.Url, episode.Name);
    }

    /// <summary>详情页选线后预热选中线路及其余含同集线路的首个可播集。</summary>
    public void PreloadLines(Site? site, IReadOnlyList<PlayLine>? lines, PlayLine? selected)
    {
        if (!_settings.Options.DetailPreloadEnabled || _disposed)
        {
            return;
        }

        if (site == null || string.IsNullOrWhiteSpace(site.Key) || lines == null || selected == null)
        {
            return;
        }

        var max = _settings.Options.MaxLines;
        var count = 0;
        if (PreloadFirst(site, selected))
        {
            count++;
        }

        foreach (var line in lines)
        {
            if (count >= max)
            {
                break;
            }

            if (line == null || ReferenceEquals(line, selected)
                || string.Equals(line.Name, selected.Name, StringComparison.Ordinal))
            {
                continue;
            }

            if (PreloadFirst(site, line))
            {
                count++;
            }
        }
    }

    /// <summary>
    /// 若 <paramref name="key"/> 仍在解析，返回其完成 Task 并让调用方等待；否则返回 false，
    /// 调用方自行解析。返回的 Task 可能以 null 结束（解析失败），调用方需回退。
    /// </summary>
    public bool TryConsume(string? key, out Task<PlaybackSource?> pending)
    {
        pending = Task.FromResult<PlaybackSource?>(null);
        if (string.IsNullOrWhiteSpace(key) || _disposed)
        {
            return false;
        }

        if (_inFlight.TryGetValue(key!, out var inFlight))
        {
            pending = inFlight.Task;
            return true;
        }

        return false;
    }

    /// <summary>取消所有在途预解析；等待者会拿到 null 并回退普通解析。</summary>
    public void Cancel()
    {
        var pending = _inFlight.ToArray();
        foreach (var pair in pending)
        {
            _inFlight.TryRemove(pair.Key, out _);
            try
            {
                pair.Value.Cancel();
            }
            catch
            {
                // CTS 可能已被完成路径释放。
            }
        }
    }

    public void Dispose()
    {
        if (_disposed)
        {
            return;
        }

        _disposed = true;
        Cancel();
    }

    private bool PreloadFirst(Site site, PlayLine line)
    {
        var episode = FirstPlayable(line);
        if (episode == null)
        {
            return false;
        }

        return StartResolve(site, line.Name, episode.Url, episode.Name);
    }

    private bool StartResolve(Site site, string lineName, string url, string episodeName)
    {
        if (_disposed || _inFlight.Count >= MaxInFlight)
        {
            return false;
        }

        var key = PreloadCache.BuildKey(site.Key, lineName, url);
        if (_cache.Contains(key))
        {
            return false;
        }

        var inFlight = new InFlight();
        if (!_inFlight.TryAdd(key, inFlight))
        {
            inFlight.Dispose();
            return false;
        }

        _ = Task.Run(async () =>
        {
            PlaybackSource? source = null;
            try
            {
                source = await _repository.ResolvePlaybackAsync(site, lineName, url).ConfigureAwait(false);
                if (inFlight.IsCancelled || !StartupRace.IsPlayable(source))
                {
                    source = null;
                }
                else
                {
                    _cache.Put(key, source!);
                }
            }
            catch
            {
                source = null;
            }
            finally
            {
                _inFlight.TryRemove(key, out _);
                inFlight.Complete(source);
                inFlight.Dispose();
            }
        });

        return true;
    }

    private static Episode? FirstPlayable(PlayLine? line)
    {
        if (line?.Episodes == null)
        {
            return null;
        }

        foreach (var episode in line.Episodes)
        {
            if (episode == null)
            {
                continue;
            }

            var url = episode.Url;
            if (string.IsNullOrWhiteSpace(url) || !url.StartsWith("http", StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }

            return episode;
        }

        return null;
    }

    /// <summary>一次在途解析：TCS 供 consume 等待，CTS 供 cancel。</summary>
    private sealed class InFlight : IDisposable
    {
        private readonly CancellationTokenSource _cts = new();
        private readonly TaskCompletionSource<PlaybackSource?> _tcs =
            new(TaskCreationOptions.RunContinuationsAsynchronously);

        public Task<PlaybackSource?> Task => _tcs.Task;

        public bool IsCancelled
        {
            get
            {
                try
                {
                    return _cts.IsCancellationRequested;
                }
                catch
                {
                    return true;
                }
            }
        }

        public void Cancel()
        {
            try
            {
                _cts.Cancel();
            }
            catch
            {
                // 已释放。
            }
        }

        public void Complete(PlaybackSource? source) => _tcs.TrySetResult(source);

        public void Dispose()
        {
            try
            {
                _cts.Dispose();
            }
            catch
            {
                // 忽略重复释放。
            }
        }
    }
}

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>一条待预热的历史记录：站点 + 影片 + 线路/剧集定位。</summary>
public sealed record HistoryPreloadTarget(
    Site Site,
    string? MediaId,
    string? LineName,
    string? EpisodeName,
    int EpisodeIndex,
    string? Title);

/// <summary>
/// 历史页预加载（对齐安卓 <c>ListPreloader.preloadHistory</c>）。
///
/// <para>打开历史页时后台顺序预热最新 N 条记录的当前集：拉取详情放进 <see cref="DetailCache"/>
/// （续播页可直接复用，省掉详情往返），并把该集解析出的播放源放进 <see cref="PreloadCache"/>，
/// 键与 <c>VodPlayerViewModel.PlayEpisodeAsync</c> 查找的完全一致（起播直接命中）。顺序执行避免同时
/// 压垮蜘蛛宿主；generation + CancellationToken 让重新进入/离开历史页能作废上一批。重复的同一批
/// 会被跳过，避免同一帧内两次加载互相取消。</para>
///
/// <para>只预解析链接，不预取媒体内容。</para>
/// </summary>
public sealed class HistoryPreloader : IDisposable
{
    private const string Tag = "PickTVPreload";

    private readonly IVodRepository _repository;
    private readonly PreloadCache _cache;
    private readonly DetailCache _details;
    private readonly StartupSettingsService _settings;
    private readonly object _gate = new();

    private int _generation;
    private string _runningSignature = string.Empty;
    private CancellationTokenSource? _cts;
    private bool _disposed;

    public HistoryPreloader(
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

    /// <summary>预热最新 <paramref name="count"/> 条（默认取设置）历史记录的当前集。</summary>
    public void Preload(IReadOnlyList<HistoryPreloadTarget>? items, int? count = null)
    {
        if (_disposed || !_settings.Options.HistoryPreloadEnabled)
        {
            return;
        }

        var wanted = Math.Max(1, count ?? _settings.Options.HistoryPreloadCount);
        var targets = new List<HistoryPreloadTarget>();
        foreach (var item in items ?? Array.Empty<HistoryPreloadTarget>())
        {
            if (targets.Count >= wanted)
            {
                break;
            }

            if (item?.Site == null
                || string.IsNullOrWhiteSpace(item.Site.Key)
                || string.IsNullOrWhiteSpace(item.MediaId))
            {
                continue;
            }

            targets.Add(item);
        }

        if (targets.Count == 0)
        {
            return;
        }

        var signature = "history|" + string.Join("|", targets.Select(t =>
            t.Site.Key + "|" + t.MediaId + "|" + t.LineName + "|" + t.EpisodeName + "|" + t.EpisodeIndex));

        CancellationTokenSource cts;
        int generation;
        lock (_gate)
        {
            if (signature == _runningSignature)
            {
                Debug.WriteLine($"[{Tag}] history preload skip duplicate targets={targets.Count}");
                return;
            }

            _cts?.Cancel();
            _cts?.Dispose();
            cts = new CancellationTokenSource();
            _cts = cts;
            _runningSignature = signature;
            generation = ++_generation;
        }

        Debug.WriteLine($"[{Tag}] history preload start targets={targets.Count}");
        _ = Task.Run(async () =>
        {
            var cached = 0;
            try
            {
                foreach (var target in targets)
                {
                    if (cts.IsCancellationRequested || generation != _generation)
                    {
                        break;
                    }

                    try
                    {
                        var detail = await GetOrFetchDetailAsync(target).ConfigureAwait(false);
                        if (detail == null)
                        {
                            continue;
                        }

                        var line = HistoryEpisodeMatcher.PickLine(detail, target.LineName);
                        var episode = HistoryEpisodeMatcher.FindEpisode(line, target.EpisodeName, target.EpisodeIndex);
                        if (line == null || episode == null)
                        {
                            continue;
                        }

                        if (string.IsNullOrWhiteSpace(episode.Url)
                            || !episode.Url.StartsWith("http", StringComparison.OrdinalIgnoreCase))
                        {
                            continue;
                        }

                        var key = PreloadCache.BuildKey(target.Site.Key, line.Name, episode.Url);
                        if (_cache.Contains(key))
                        {
                            continue;
                        }

                        var source = await _repository
                            .ResolvePlaybackAsync(target.Site, line.Name, episode.Url)
                            .ConfigureAwait(false);

                        if (cts.IsCancellationRequested || generation != _generation)
                        {
                            break;
                        }

                        if (!StartupRace.IsPlayable(source))
                        {
                            continue;
                        }

                        _cache.Put(key, source);
                        cached++;
                        Debug.WriteLine($"[{Tag}] history preload cached site={target.Site.Key} line={line.Name} episode={episode.Name}");
                    }
                    catch (Exception ex)
                    {
                        Debug.WriteLine($"[{Tag}] history preload entry failed {ex.GetType().Name}");
                    }
                }
            }
            finally
            {
                lock (_gate)
                {
                    if (generation == _generation)
                    {
                        _runningSignature = string.Empty;
                    }
                }

                Debug.WriteLine($"[{Tag}] history preload done cached={cached} total={targets.Count}");
            }
        });
    }

    /// <summary>作废在途的一批预加载（离开历史页 / 重新加载历史时）。</summary>
    public void Cancel()
    {
        lock (_gate)
        {
            _generation++;
            _runningSignature = string.Empty;
            _cts?.Cancel();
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
        lock (_gate)
        {
            _cts?.Dispose();
            _cts = null;
        }
    }

    private async Task<VodItem?> GetOrFetchDetailAsync(HistoryPreloadTarget target)
    {
        var existing = _details.TryGet(target.Site.Key, target.MediaId);
        if (existing != null)
        {
            return existing.PlayLines.Count > 0 ? existing : null;
        }

        var detail = await _repository.GetDetailAsync(target.Site, target.MediaId!).ConfigureAwait(false);
        if (detail == null || detail.PlayLines.Count == 0)
        {
            return null;
        }

        _details.Put(target.Site.Key, target.MediaId, detail);
        return detail;
    }
}

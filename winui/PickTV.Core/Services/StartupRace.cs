using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>并线起播的胜出结果。</summary>
public sealed record StartupRaceOutcome(PlayLine WinnerLine, Episode WinnerEpisode, PlaybackSource Source, long ElapsedMs);

/// <summary>一条候选线路及其在该线路上的对应剧集。</summary>
public sealed record StartupRaceCandidate(PlayLine Line, Episode Episode);

/// <summary>
/// 并线起播（对齐安卓 <c>StartupRace</c>）。
///
/// <para>选中剧集会在最多 <see cref="StartupOptions.MaxLines"/> 条含同名/同集号剧集的线路上并发解析，
/// 每个解析出的地址做一次首字节探测（顺带预热 CDN），第一条健康线路起播。策略：用户选中的线路一旦健康
/// 立即胜出，并在 <see cref="StartupOptions.SwitchAfterMs"/> 的优先窗口内保持——只有过了窗口才允许更快的
/// 替代线路胜出，绝不因为“另一条稍快”就抢走可用选择。全部失败时返回 null，调用方回退普通单线解析。</para>
/// </summary>
public sealed class StartupRace
{
    private readonly StartupSettingsService _settings;
    private readonly StartupProbe _probe;

    public StartupRace(StartupSettingsService settings, StartupProbe probe)
    {
        _settings = settings;
        _probe = probe;
    }

    /// <summary>选中剧集是否具备并线起播资格。</summary>
    public static bool CanRace(StartupOptions? options, Site? site, Episode? episode)
    {
        if (options == null || !options.RaceEnabled)
        {
            return false;
        }

        if (site == null || string.IsNullOrWhiteSpace(site.Key))
        {
            return false;
        }

        if (episode == null)
        {
            return false;
        }

        var url = episode.Url;
        if (string.IsNullOrWhiteSpace(url) || !url.StartsWith("http", StringComparison.OrdinalIgnoreCase))
        {
            return false;
        }

        return true;
    }

    /// <summary>解析结果是否可直接播放（需要嗅探 / 空地址一律拒绝）。</summary>
    public static bool IsPlayable(PlaybackSource? source)
    {
        if (source == null)
        {
            return false;
        }

        if (!string.IsNullOrWhiteSpace(source.WebSniffUrl))
        {
            return false;
        }

        var url = source.Url;
        return !string.IsNullOrWhiteSpace(url) && url.StartsWith("http", StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>选中线路优先，随后是含同名/同集号剧集的其它线路，最多 <paramref name="maxLines"/> 条。</summary>
    public static List<StartupRaceCandidate> BuildCandidates(
        PlayLine selectedLine,
        Episode selectedEpisode,
        IReadOnlyList<PlayLine>? lines,
        int maxLines)
    {
        var candidates = new List<StartupRaceCandidate> { new(selectedLine, selectedEpisode) };
        if (lines == null)
        {
            return candidates;
        }

        var limit = Math.Max(1, maxLines);
        foreach (var line in lines)
        {
            if (candidates.Count >= limit)
            {
                break;
            }

            if (line == null || ReferenceEquals(line, selectedLine))
            {
                continue;
            }

            if (string.Equals(line.Name, selectedLine.Name, StringComparison.Ordinal))
            {
                continue;
            }

            var match = Match(line, selectedEpisode);
            if (match != null)
            {
                candidates.Add(new StartupRaceCandidate(line, match));
            }
        }

        return candidates;
    }

    /// <summary>在另一条线路上找同集：先按集名（忽略大小写），再按解析出的集号。</summary>
    public static Episode? Match(PlayLine? line, Episode? target)
    {
        if (line == null || target == null)
        {
            return null;
        }

        var episodes = line.Episodes;
        if (episodes == null || episodes.Count == 0)
        {
            return null;
        }

        foreach (var episode in episodes)
        {
            if (episode != null && string.Equals(episode.Name, target.Name, StringComparison.OrdinalIgnoreCase))
            {
                return episode;
            }
        }

        var number = EpisodeNumber.Parse(target.Name);
        if (number is int value)
        {
            foreach (var episode in episodes)
            {
                if (episode != null && EpisodeNumber.Parse(episode.Name) == value)
                {
                    return episode;
                }
            }
        }

        return null;
    }

    /// <summary>
    /// 启动一次竞速。返回 null 表示不具备竞速条件（关闭 / 非 http / 不足两条可用线路），
    /// 调用方必须走普通单线解析。
    /// </summary>
    public async Task<StartupRaceOutcome?> RaceAsync(
        string? siteKey,
        Site? site,
        PlayLine? selectedLine,
        Episode? selectedEpisode,
        IReadOnlyList<PlayLine>? lines,
        Func<PlayLine, Episode, Task<PlaybackSource?>> resolve,
        CancellationToken cancellationToken = default)
    {
        if (!CanRace(_settings.Options, site, selectedEpisode) || selectedLine == null || selectedEpisode == null || resolve == null)
        {
            return null;
        }

        var candidates = BuildCandidates(selectedLine, selectedEpisode, lines, _settings.Options.MaxLines);
        if (candidates.Count < 2)
        {
            return null;
        }

        var switchAfter = _settings.Options.SwitchAfterMs;
        var probeTimeout = _settings.Options.ProbeTimeoutMs;
        var decision = new Decision(selectedLine, candidates.Count);

        foreach (var candidate in candidates)
        {
            var local = candidate;
            _ = Task.Run(
                () => RunCandidateAsync(local, probeTimeout, resolve, decision, cancellationToken),
                CancellationToken.None);
        }

        if (switchAfter <= 0)
        {
            decision.OnDeadline();
        }
        else
        {
            _ = Task.Delay(switchAfter, CancellationToken.None)
                .ContinueWith(_ => decision.OnDeadline(), TaskScheduler.Default);
        }

        using var registration = cancellationToken.Register(decision.Cancel);
        return await decision.Result.ConfigureAwait(false);
    }

    private async Task RunCandidateAsync(
        StartupRaceCandidate candidate,
        int probeTimeout,
        Func<PlayLine, Episode, Task<PlaybackSource?>> resolve,
        Decision decision,
        CancellationToken cancellationToken)
    {
        PlaybackSource? source = null;
        var healthy = false;
        long elapsed = 0;
        try
        {
            source = await resolve(candidate.Line, candidate.Episode).ConfigureAwait(false);
            if (!IsPlayable(source))
            {
                source = null;
            }
            else
            {
                var watch = Stopwatch.StartNew();
                var probe = await _probe
                    .ProbeAsync(source!.Url, source.Headers, source.ManifestKind, probeTimeout, cancellationToken)
                    .ConfigureAwait(false);
                healthy = probe.Ok;
                elapsed = watch.ElapsedMilliseconds;
            }
        }
        catch
        {
            source = null;
            healthy = false;
        }
        finally
        {
            decision.OnDone(candidate, source, healthy, elapsed);
        }
    }

    /// <summary>竞速决策：选中线路优先，其次最快健康替代；全失败或取消则返回 null。</summary>
    private sealed class Decision
    {
        private readonly PlayLine _selected;
        private readonly TaskCompletionSource<StartupRaceOutcome?> _tcs =
            new(TaskCreationOptions.RunContinuationsAsynchronously);

        private int _remaining;
        private bool _decided;
        private bool _deadline;
        private StartupRaceCandidate? _bestAlternative;
        private PlaybackSource? _bestAlternativeSource;
        private long _bestAlternativeElapsed = long.MaxValue;

        public Decision(PlayLine selected, int total)
        {
            _selected = selected;
            _remaining = total;
        }

        public Task<StartupRaceOutcome?> Result => _tcs.Task;

        public void OnDone(StartupRaceCandidate candidate, PlaybackSource? source, bool healthy, long elapsedMs)
        {
            lock (this)
            {
                if (_decided)
                {
                    return;
                }

                var isSelected = ReferenceEquals(candidate.Line, _selected)
                    || string.Equals(candidate.Line.Name, _selected.Name, StringComparison.Ordinal);

                if (isSelected)
                {
                    if (healthy && source != null)
                    {
                        Decide(candidate, source, elapsedMs);
                        return;
                    }
                }
                else if (healthy && source != null && elapsedMs < _bestAlternativeElapsed)
                {
                    _bestAlternative = candidate;
                    _bestAlternativeSource = source;
                    _bestAlternativeElapsed = elapsedMs;
                }

                _remaining--;
                if (_remaining <= 0)
                {
                    if (_bestAlternative != null)
                    {
                        Decide(_bestAlternative, _bestAlternativeSource!, _bestAlternativeElapsed);
                    }
                    else
                    {
                        _decided = true;
                        _tcs.TrySetResult(null);
                    }

                    return;
                }

                if (_deadline && _bestAlternative != null)
                {
                    Decide(_bestAlternative, _bestAlternativeSource!, _bestAlternativeElapsed);
                }
            }
        }

        public void OnDeadline()
        {
            lock (this)
            {
                if (_decided)
                {
                    return;
                }

                _deadline = true;
                if (_bestAlternative != null)
                {
                    Decide(_bestAlternative, _bestAlternativeSource!, _bestAlternativeElapsed);
                }
            }
        }

        public void Cancel()
        {
            lock (this)
            {
                if (_decided)
                {
                    return;
                }

                _decided = true;
                _tcs.TrySetResult(null);
            }
        }

        private void Decide(StartupRaceCandidate candidate, PlaybackSource source, long elapsedMs)
        {
            _decided = true;
            _tcs.TrySetResult(new StartupRaceOutcome(candidate.Line, candidate.Episode, source, elapsedMs));
        }
    }
}

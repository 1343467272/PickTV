using System;
using System.Collections.Generic;
using System.IO;
using System.Collections.ObjectModel;
using System.Linq;
using System.Text;
using System.Threading.Tasks;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using PickTV.Core.Models;
using PickTV.Core.Services;
using PickTV.Network.WatchParty;

namespace PickTV.WinUI.ViewModels;

public partial class VodPlayerViewModel : ObservableObject
{
    private readonly IVodRepository _vodRepository;
    private readonly IDatabaseService _databaseService;
    private readonly ISourceSelectionService _sourceSelection;
    private readonly INextEpisodePreloadService _preload;
    private readonly IMediaCacheServer _mediaCache;
    private readonly StartupTrace _startupTrace;
    private readonly StartupRace _startupRace;
    private readonly Preconnect _preconnect;
    private readonly DetailPreloader _detailPreloader;
    private readonly ICastHistoryReporter _castReporter;

    /// <summary>本集是否已触发过下一集内容预取。</summary>
    private bool _mediaPrefetchStarted;
    private CancellationTokenSource? _mediaPrefetchCts;

    /// <summary>本集并线起播/解析的取消源；离开播放页或切集时作废。</summary>
    private CancellationTokenSource? _playCts;

    [ObservableProperty]
    private VodItem? _mediaItem;

    [ObservableProperty]
    private Site? _site;

    [ObservableProperty]
    private ObservableCollection<PlayLine> _playLines = new();

    [ObservableProperty]
    private PlayLine? _selectedLine;

    [ObservableProperty]
    private ObservableCollection<Episode> _episodes = new();

    /// <summary>选集列表的 UI 投影：额外带「当前播放集」高亮标记，供播放页侧边栏绑定。</summary>
    [ObservableProperty]
    private ObservableCollection<EpisodeItemViewModel> _episodeItems = new();

    [ObservableProperty]
    private Episode? _currentEpisode;

    [ObservableProperty]
    // 默认收起：播放页以 mpv-Yaozhi 原生界面（uosc + 弹幕）为主，线路/选集按需展开
    private bool _isSidebarOpen;

    [ObservableProperty]
    private bool _isLoading;

    [ObservableProperty]
    private string? _errorMessage;

    [ObservableProperty]
    private string? _currentPlaybackUrl;

    [ObservableProperty]
    private PlaybackSource? _currentPlaybackSource;

    /// <summary>播放器内切集用的临时 m3u 播放列表；非空时播放页调用 LoadPlaylist 而非 loadfile。</summary>
    [ObservableProperty]
    private string? _currentPlaylistPath;

    /// <summary>播放列表中当前集的索引（与 Episodes 对齐）；-1 表示不在播放列表模式。</summary>
    [ObservableProperty]
    private int _currentPlaylistIndex = -1;

    /// <summary>上次播放进度（秒）。在覆盖历史前读出，供播放页续播。</summary>
    public double ResumePositionSeconds { get; private set; }

    /// <summary>InitializeAsync 装配线路期间抑制 OnSelectedLineChanged 的自动起播。</summary>
    private bool _suppressLineAutoPlay;

    /// <summary>续播诊断日志：%LOCALAPPDATA%\PickTV\resume.log（定位“从头播放”问题）。</summary>
    private static void LogResume(string message)
    {
        try
        {
            var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PickTV");
            Directory.CreateDirectory(dir);
            File.AppendAllText(Path.Combine(dir, "resume.log"),
                $"[{DateTime.Now:HH:mm:ss.fff}] {message}{Environment.NewLine}", System.Text.Encoding.UTF8);
        }
        catch
        {
            // 诊断日志失败不影响播放。
        }
    }

    public VodPlayerViewModel(
        IVodRepository vodRepository,
        IDatabaseService databaseService,
        ISourceSelectionService sourceSelection,
        INextEpisodePreloadService preload,
        IMediaCacheServer mediaCache,
        StartupTrace startupTrace,
        StartupRace startupRace,
        Preconnect preconnect,
        DetailPreloader detailPreloader,
        ICastHistoryReporter castReporter)
    {
        _vodRepository = vodRepository;
        _databaseService = databaseService;
        _sourceSelection = sourceSelection;
        _preload = preload;
        _mediaCache = mediaCache;
        _startupTrace = startupTrace;
        _startupRace = startupRace;
        _preconnect = preconnect;
        _detailPreloader = detailPreloader;
        _castReporter = castReporter;
    }

    public async Task InitializeAsync(
        Site site,
        VodItem mediaItem,
        PlayLine playLine,
        Episode episode)
    {
        Site = site;
        MediaItem = mediaItem;

        PlayLines.Clear();
        foreach (var line in mediaItem.PlayLines)
        {
            PlayLines.Add(line);
        }

        // 初次装配时 SelectedLine 的赋值会触发 OnSelectedLineChanged；此时 CurrentEpisode 还是
        // 上一条记录（或 null），若让它顺手起播会与下面的 PlayEpisodeAsync 并发，续播点可能被
        // 另一条路径以 0 覆盖。这里抑制初始装配期间的自动起播。
        _suppressLineAutoPlay = true;
        try
        {
            SelectedLine = playLine;
        }
        finally
        {
            _suppressLineAutoPlay = false;
        }

        await PlayEpisodeAsync(episode);
    }

    /// <summary>
    /// 播放器「换源」：在另一个站点加载同一部影片并就地切换，按集号对齐当前集、
    /// 保留当前播放进度（先给新「站点+影片」写一条历史，续播逻辑据此 seek）。
    /// 返回是否切换成功；失败信息写在 <see cref="ErrorMessage"/>。
    /// </summary>
    public async Task<bool> SwitchSourceAsync(Site site, VodItem searchItem, long positionMs, long durationMs)
    {
        if (site == null || searchItem == null || string.IsNullOrWhiteSpace(searchItem.Id))
        {
            return false;
        }

        // 点到当前源：不重载，直接当成功。
        if (Site != null && MediaItem != null
            && string.Equals(site.Key, Site.Key, StringComparison.OrdinalIgnoreCase)
            && string.Equals(searchItem.Id, MediaItem.Id, StringComparison.OrdinalIgnoreCase))
        {
            return true;
        }

        VodItem? detail;
        try
        {
            detail = await _vodRepository.GetDetailAsync(site, searchItem.Id);
        }
        catch (Exception ex)
        {
            ErrorMessage = "换源加载详情失败：" + ex.Message;
            return false;
        }

        if (detail == null)
        {
            ErrorMessage = "换源失败：该片源取不到详情";
            return false;
        }

        var line = SourceSwitchMatcher.PickLine(detail.PlayLines, SelectedLine?.Name);
        if (line == null)
        {
            ErrorMessage = "换源失败：该片源没有可用线路";
            return false;
        }

        var episode = SourceSwitchMatcher.FindEpisode(line, CurrentEpisode);
        if (episode == null)
        {
            ErrorMessage = "换源失败：该片源没有可用剧集";
            return false;
        }

        var previousHistoryId = Site != null && MediaItem != null ? $"{Site.Key}_{MediaItem.Id}" : null;
        var switchedTrace = $"switch source {Site?.Key}->{site.Key} item={MediaItem?.Id}->{detail.Id} " +
                            $"line={SelectedLine?.Name}->{line.Name} ep={CurrentEpisode?.Name}->{episode.Name} " +
                            $"pos={positionMs}";
        LogResume(switchedTrace);

        // 先把当前进度写进新「站点+影片」的历史，InitializeAsync→PlayEpisodeAsync 会据此续播。
        if (positionMs > 0)
        {
            try
            {
                await SavePlaybackHistoryForAsync(site, detail, line, episode, positionMs, durationMs);
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine($"换源写历史失败（不影响切换）: {ex.Message}");
            }
        }

        await InitializeAsync(site, detail, line, episode);

        // 换源后历史迁移到新「站点+影片」，删掉旧记录，避免同一部剧残留两条（对齐历史页换源）。
        var newHistoryId = $"{site.Key}_{detail.Id}";
        if (!string.IsNullOrEmpty(previousHistoryId)
            && !string.Equals(previousHistoryId, newHistoryId, StringComparison.Ordinal))
        {
            try
            {
                await _databaseService.DeletePlaybackHistoryAsync(previousHistoryId);
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine($"换源删除旧历史失败: {ex.Message}");
            }
        }

        return true;
    }

    partial void OnSelectedLineChanged(PlayLine? value)
    {
        if (value == null)
            return;

        Episodes.Clear();
        foreach (var ep in value.Episodes)
        {
            Episodes.Add(ep);
        }

        // UI 投影与 Episodes 同步重建；线路切换时 CurrentEpisode 可能没变（不触发
        // OnCurrentEpisodeChanged），所以重建后必须立刻重算一次高亮。
        RebuildEpisodeItems();

        if (_suppressLineAutoPlay)
        {
            return;
        }

        if (CurrentEpisode != null)
        {
            var matchingEpisode = Episodes.FirstOrDefault(e => e.Index == CurrentEpisode.Index);
            if (matchingEpisode != null)
            {
                _ = PlayEpisodeAsync(matchingEpisode);
            }
        }
    }

    /// <summary>用 Episodes 重建选集 UI 投影，并同步当前集高亮。</summary>
    private void RebuildEpisodeItems()
    {
        EpisodeItems.Clear();
        foreach (var episode in Episodes)
        {
            EpisodeItems.Add(new EpisodeItemViewModel(episode));
        }

        UpdateCurrentEpisodeHighlight();
    }

    partial void OnCurrentEpisodeChanged(Episode? value)
    {
        UpdateCurrentEpisodeHighlight();
    }

    /// <summary>把「当前播放集」标记同步到选集列表（优先按 Index 匹配，兼容换线路后实例变化）。</summary>
    private void UpdateCurrentEpisodeHighlight()
    {
        foreach (var item in EpisodeItems)
        {
            item.IsCurrent = IsSameEpisode(item.Episode, CurrentEpisode);
        }
    }

    private static bool IsSameEpisode(Episode candidate, Episode? current)
    {
        if (current == null)
        {
            return false;
        }

        if (ReferenceEquals(candidate, current))
        {
            return true;
        }

        if (candidate.Index >= 0 && current.Index >= 0 && candidate.Index == current.Index)
        {
            return true;
        }

        return !string.IsNullOrEmpty(candidate.Url)
            && string.Equals(candidate.Url, current.Url, StringComparison.Ordinal);
    }

    /// <summary>历史记录里存的那一集是否就是 <paramref name="episode"/>（决定是否沿用旧进度）。</summary>
    private static bool IsSameHistoryEpisode(PlaybackHistory history, Episode episode)
    {
        if (history.EpisodeIndex >= 0 && episode.Index >= 0)
        {
            return history.EpisodeIndex == episode.Index;
        }

        return !string.IsNullOrEmpty(history.EpisodeName)
            && string.Equals(history.EpisodeName, episode.Name, StringComparison.Ordinal);
    }

    /// <summary>给本机缓存代理用的稳定剧集标识（站点 + 影片），同一部剧跨集、跨会话不变。</summary>
    private string BuildSeriesKey() => MediaCacheServer.BuildSeriesKey(Site?.Key, MediaItem?.Id);

    [RelayCommand]
    private async Task SwitchLineAsync(PlayLine line)
    {
        SelectedLine = line;
    }

    [RelayCommand]
    private async Task PlayEpisodeAsync(Episode episode)
    {
        WatchPartyDiagnostics.Log($"player play episode={episode.Name} idx={episode.Index} line={SelectedLine?.Name}");

        if (Site == null || MediaItem == null || SelectedLine == null)
            return;

        try
        {
            IsLoading = true;
            ErrorMessage = null;
            CurrentEpisode = episode;
            _startupTrace.Begin(Site.Key, SelectedLine.Name, episode.Name);

            // 新一集开始：重置本集的媒体预取状态
            _mediaPrefetchStarted = false;
            _mediaPrefetchCts?.Cancel();

            // 本集的解析/竞速取消源；上一集的作废。
            _playCts?.Cancel();
            _playCts?.Dispose();
            _playCts = new CancellationTokenSource();

            // 先读取上次进度用于续播——必须在下面覆盖历史之前读，否则续播点会被清零。
            // 历史按「站点+影片」一条：只有记录里的集与本次要播的集相同才沿用它的进度，
            // 否则换集必须从 0 开始，不能把上一集的进度套到这一集。
            var previousHistory = await GetLastPlaybackHistoryAsync();
            var sameEpisode = previousHistory != null && IsSameHistoryEpisode(previousHistory, episode);
            ResumePositionSeconds = sameEpisode && previousHistory!.Position > 0
                ? previousHistory.Position / 1000.0
                : 0;
            LogResume($"play episode={episode.Name} idx={episode.Index} prevPos={(previousHistory?.Position ?? -1)} sameEp={sameEpisode} resumeSec={ResumePositionSeconds:F1}");

            // 命中预加载缓存时跳过蜘蛛往返；命中后消费该条目，避免可能过期的签名地址被重播，
            // 刷新时自然会重新解析。未命中则照常在途预解析 / 并线起播 / 单线解析。
            var lineName = SelectedLine.Name;
            var cacheKey = PreloadCache.BuildKey(Site.Key, lineName, episode.Url);
            PlaybackSource playbackSource;
            if (_preload.Cache.TryGet(cacheKey, out var cached) && cached != null)
            {
                _preload.Cache.Remove(cacheKey);
                playbackSource = cached;
                _startupTrace.Resolved("cache", cached.WebSniffUrl != null);
            }
            else if (_detailPreloader.TryConsume(cacheKey, out var pending))
            {
                // 详情点击时已在解析：等它，而不是再发一次蜘蛛请求。
                var preloaded = await pending;
                if (preloaded != null)
                {
                    playbackSource = preloaded;
                    _startupTrace.Resolved("detail", preloaded.WebSniffUrl != null);
                }
                else
                {
                    playbackSource = await _vodRepository.ResolvePlaybackAsync(Site, lineName, episode.Url);
                    _startupTrace.Resolved("single", playbackSource.WebSniffUrl != null);
                }
            }
            else
            {
                // 并线起播：多线路并发解析 + 首字节探测取最快；不足两条可用线路时返回 null，
                // 回退普通单线解析（对齐安卓 StartupRace.start）。
                var raced = await _startupRace.RaceAsync(
                    Site.Key,
                    Site,
                    SelectedLine,
                    episode,
                    PlayLines,
                    async (line, ep) => (PlaybackSource?)await _vodRepository.ResolvePlaybackAsync(Site, line.Name, ep.Url),
                    _playCts.Token);
                if (raced != null)
                {
                    playbackSource = raced.Source;
                    _startupTrace.Resolved("race", false);
                }
                else
                {
                    playbackSource = await _vodRepository.ResolvePlaybackAsync(Site, lineName, episode.Url);
                    _startupTrace.Resolved("single", playbackSource.WebSniffUrl != null);
                }
            }

            // 结果已到手：立刻预热最终 CDN host（写在本机代理包装之前，针对真实地址）。
            _preconnect.Warm(playbackSource);

            var episodeIndex = Episodes.IndexOf(episode);
            var useInPlayerPlaylist = Episodes.Count > 1 && episodeIndex >= 0;

            // 若本集内容已预取到本地，通过本地缓存代理加载以命中已缓存前缀。
            // 播放列表模式由 BuildInPlayerPlaylist 统一走代理，这里不再重复包一层。
            if (!useInPlayerPlaylist
                && !string.IsNullOrEmpty(playbackSource.Url)
                && _preload.Cache.Options.Enabled
                && _mediaCache.HasPrefetch(playbackSource.Url))
            {
                playbackSource.Url = _mediaCache.BuildPlaybackUrl(playbackSource.Url, playbackSource.Headers, BuildSeriesKey());
            }

            CurrentPlaybackSource = playbackSource;

            // 起播后立刻在后台预解析下一集。
            var nextEpisode = GetNextEpisode(episode);
            if (nextEpisode != null)
            {
                _preload.Preload(Site, lineName, nextEpisode.Url);
            }

            if (!string.IsNullOrEmpty(playbackSource.Url))
            {
                if (useInPlayerPlaylist)
                {
                    // 多集：把整部剧作为 mpv 播放列表塞进去。起播后即可用播放器内的播放列表
                    // （F7 / SHIFT+ENTER）切集；当前集用刚解析出的地址，其余集注册为惰性解析 URL。
                    CurrentPlaylistIndex = episodeIndex;
                    CurrentPlaylistPath = BuildInPlayerPlaylist(episodeIndex, playbackSource);
                    CurrentPlaybackUrl = null;
                }
                else
                {
                    CurrentPlaylistPath = null;
                    CurrentPlaylistIndex = -1;
                    CurrentPlaybackUrl = playbackSource.Url;
                }
            }
            else if (!string.IsNullOrEmpty(playbackSource.WebSniffUrl))
            {
                ErrorMessage = "需要网页嗅探，此功能尚未实现";
            }
            else
            {
                ErrorMessage = "无法解析播放地址";
            }

            // 同一部剧共用一条历史记录：解析成功后立刻把它更新成「当前集」，
            // 这样历史列表不会停留在上一集，也不会因按集建 Id 而产生重复记录。
            // 同集才沿用旧进度；换集写 0，真实进度随后由播放页定时器写回。
            if (!string.IsNullOrEmpty(playbackSource.Url) || !string.IsNullOrEmpty(playbackSource.WebSniffUrl))
            {
                try
                {
                    await SavePlaybackHistoryAsync(
                        episode,
                        sameEpisode ? (long)previousHistory!.Position : 0,
                        sameEpisode ? (long)previousHistory!.Duration : 0);
                }
                catch (Exception historyEx)
                {
                    System.Diagnostics.Debug.WriteLine($"保存播放历史失败（不影响播放）: {historyEx.Message}");
                }
            }
        }
        catch (Exception ex)
        {
            _startupTrace.Fail("error");
            ErrorMessage = $"播放失败：{ex.Message}";
            System.Diagnostics.Debug.WriteLine($"PlayEpisodeAsync error: {ex}");
        }
        finally
        {
            IsLoading = false;
        }
    }

    /// <summary>
    /// 生成播放器内切集用的 m3u：当前集用已解析地址（经本机缓存代理，带防盗链头），
    /// 其余集注册惰性解析 URL（选中时才解析）。返回临时文件路径。
    /// </summary>
    private string BuildInPlayerPlaylist(int selectedIndex, PlaybackSource selectedSource)
    {
        // 上一次切集生成的临时播放列表不再需要，避免 Temp 目录堆积。
        TryDeleteFile(CurrentPlaylistPath);

        var lineName = SelectedLine!.Name;
        var site = Site!;

        var builder = new StringBuilder();
        builder.AppendLine("#EXTM3U");

        for (var i = 0; i < Episodes.Count; i++)
        {
            var episode = Episodes[i];
            string url;
            if (i == selectedIndex && !string.IsNullOrEmpty(selectedSource.Url))
            {
                url = _mediaCache.BuildPlaybackUrl(selectedSource.Url!, selectedSource.Headers, BuildSeriesKey());
            }
            else
            {
                var episodeUrl = episode.Url;
                url = _mediaCache.RegisterEpisode(
                    async _ => await _vodRepository.ResolvePlaybackAsync(site, lineName, episodeUrl).ConfigureAwait(false),
                    BuildSeriesKey());
            }

            // #EXTINF 标题交给 uosc_danmaku 匹配弹幕（"剧名 E01"），播放器内的播放列表也显示它。
            builder.Append("#EXTINF:-1,").Append(MediaTitleBuilder.Build(MediaItem, episode, SelectedLine)).AppendLine();
            builder.AppendLine(url);
        }

        var path = Path.Combine(Path.GetTempPath(), $"picktv_playlist_{Guid.NewGuid():N}.m3u");
        File.WriteAllText(path, builder.ToString(), new UTF8Encoding(false));
        return path;
    }

    /// <summary>删除临时播放列表文件；失败不影响播放。</summary>
    private static void TryDeleteFile(string? path)
    {
        if (string.IsNullOrEmpty(path))
        {
            return;
        }

        try
        {
            if (File.Exists(path))
            {
                File.Delete(path);
            }
        }
        catch
        {
            // 临时文件删除失败不影响播放。
        }
    }

    /// <summary>
    /// 用户在 mpv 播放器内切集（playlist-pos 变化）时同步 App：更新当前集、写历史、预解析下一集。
    /// 不重新解析/加载——mpv 已经通过本机代理加载了目标集。
    /// </summary>
    public async Task OnInPlayerEpisodeChangedAsync(int index)
    {
        WatchPartyDiagnostics.Log($"player playlist-pos -> {index}");
        if (Site == null || MediaItem == null || SelectedLine == null)
        {
            return;
        }

        if (index < 0 || index >= Episodes.Count)
        {
            return;
        }

        var episode = Episodes[index];
        if (IsSameEpisode(episode, CurrentEpisode))
        {
            return;
        }

        CurrentEpisode = episode;
        CurrentPlaylistIndex = index;

        try
        {
            await SavePlaybackHistoryAsync(episode, 0, 0);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"播放器内切集写历史失败: {ex.Message}");
        }

        var next = GetNextEpisode(episode);
        if (next != null)
        {
            _preload.Preload(Site, SelectedLine.Name, next.Url);
        }
    }

    [RelayCommand]
    private async Task PlayNextEpisodeAsync()
    {
        if (CurrentEpisode == null || Episodes.Count == 0)
            return;

        var currentIndex = Episodes.IndexOf(CurrentEpisode);
        if (currentIndex >= 0 && currentIndex < Episodes.Count - 1)
        {
            await PlayEpisodeAsync(Episodes[currentIndex + 1]);
        }
    }

    [RelayCommand]
    private async Task PlayPreviousEpisodeAsync()
    {
        if (CurrentEpisode == null || Episodes.Count == 0)
            return;

        var currentIndex = Episodes.IndexOf(CurrentEpisode);
        if (currentIndex > 0)
        {
            await PlayEpisodeAsync(Episodes[currentIndex - 1]);
        }
    }

    /// <summary>Returns the episode after <paramref name="current"/> in the active line, or null.</summary>
    private Episode? GetNextEpisode(Episode current)
    {
        var index = Episodes.IndexOf(current);
        return index >= 0 && index < Episodes.Count - 1 ? Episodes[index + 1] : null;
    }

    /// <summary>
    /// 播放进度超过设置阈值后，把下一集内容的前 N% 预取进本地缓存（供缓存代理复用）。
    /// 由播放页的进度定时器调用；每集只触发一次。
    /// </summary>
    public async Task MaybePrefetchNextMediaAsync(double positionSeconds, double durationSeconds)
    {
        if (_mediaPrefetchStarted || durationSeconds <= 0) return;
        var options = _preload.Cache.Options;
        if (!options.Enabled) return;
        if (positionSeconds * 100.0 < durationSeconds * options.ProgressPercent) return;
        _mediaPrefetchStarted = true;
        if (CurrentEpisode == null || Site == null || SelectedLine == null) return;

        var next = GetNextEpisode(CurrentEpisode);
        if (next == null) return;

        var key = PreloadCache.BuildKey(Site.Key, SelectedLine.Name, next.Url);
        if (!_preload.Cache.TryGet(key, out var source) || source == null) return;
        if (string.IsNullOrWhiteSpace(source.Url)) return;

        try
        {
            _mediaPrefetchCts?.Cancel();
            _mediaPrefetchCts?.Dispose();
            _mediaPrefetchCts = new CancellationTokenSource();
            await _mediaCache.PrefetchAsync(source.Url, source.Headers, options.CachePercent / 100.0, _mediaPrefetchCts.Token);
        }
        catch (OperationCanceledException)
        {
            // 切集 / 退出时的正常取消。
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"媒体预取失败: {ex.Message}");
        }
    }

    /// <summary>Cancels the in-flight next-episode preload (called when leaving the player).</summary>
    public void CancelPreload()
    {
        _preload.Cancel();
        _mediaPrefetchCts?.Cancel();
        _detailPreloader.Cancel();
        _playCts?.Cancel();
        _startupTrace.Cancel();
    }

    [RelayCommand]
    private void ToggleSidebar()
    {
        IsSidebarOpen = !IsSidebarOpen;
    }

    public async Task UpdatePlaybackProgressAsync(long positionMs, long durationMs)
    {
        if (CurrentEpisode == null || MediaItem == null || SelectedLine == null)
            return;

        try
        {
            await SavePlaybackHistoryAsync(CurrentEpisode, positionMs, durationMs);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"UpdatePlaybackProgressAsync error: {ex}");
        }
    }

    private async Task SavePlaybackHistoryAsync(
        Episode episode,
        long positionMs,
        long durationMs = 0)
    {
        if (MediaItem == null || Site == null || SelectedLine == null)
            return;

        await SavePlaybackHistoryForAsync(Site, MediaItem, SelectedLine, episode, positionMs, durationMs);
    }

    /// <summary>给指定的「站点 + 影片」写一条历史（换源时用新源写入当前进度，实现续播）。</summary>
    private async Task SavePlaybackHistoryForAsync(
        Site site,
        VodItem media,
        PlayLine line,
        Episode episode,
        long positionMs,
        long durationMs)
    {
        var history = await BuildPlaybackHistoryForAsync(site, media, line, episode, positionMs, durationMs);
        await _databaseService.SavePlaybackHistoryAsync(history);
    }

    /// <summary>构造一条历史记录（与播放页写入保持同一主键与字段）。</summary>
    private async Task<PlaybackHistory> BuildPlaybackHistoryForAsync(
        Site site,
        VodItem media,
        PlayLine line,
        Episode episode,
        long positionMs,
        long durationMs)
    {
        var configUrl = (await _sourceSelection.GetCurrentSourceAsync())?.Url;
        return new PlaybackHistory
        {
            // 同一部剧只保留一条历史（对齐安卓 History.getKey = 站点+vodId）：切集更新同一条。
            // 旧版本按「站点 + 影片 + 集名」存储，看多集就会留下多条重复记录。
            Id = $"{site.Key}_{media.Id}",
            MediaId = media.Id,
            Title = media.Name,
            Poster = media.Picture,
            SourceId = site.Key,
            SourceName = site.Name,
            ConfigUrl = configUrl,
            MediaType = "vod",
            LineName = line.Name,
            EpisodeName = episode.Name,
            EpisodeIndex = episode.Index,
            Position = positionMs,
            Duration = durationMs,
            LastPlayedAt = DateTime.Now
        };
    }

    /// <summary>
    /// 播放器关闭 / 停止（非暂停）时，把当前进度回传给投屏来源手机；
    /// 仅当本次播放的仍是那次投屏的内容时才回传。
    /// </summary>
    public async Task ReportCastProgressAsync(long positionMs, long durationMs)
    {
        var origin = _castReporter.Origin;
        if (origin == null || MediaItem == null || Site == null || SelectedLine == null || CurrentEpisode == null)
        {
            return;
        }

        if (!string.Equals(origin.LocalSiteKey, Site.Key, StringComparison.Ordinal)
            || !string.Equals(origin.LocalMediaId, MediaItem.Id, StringComparison.Ordinal))
        {
            return;
        }

        try
        {
            var history = await BuildPlaybackHistoryForAsync(Site, MediaItem, SelectedLine, CurrentEpisode, positionMs, durationMs);
            await _castReporter.ReportAsync(history);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"ReportCastProgressAsync error: {ex}");
        }
    }

    public async Task<PlaybackHistory?> GetLastPlaybackHistoryAsync()
    {
        if (MediaItem == null || Site == null || SelectedLine == null || CurrentEpisode == null)
            return null;

        try
        {
            var configUrl = (await _sourceSelection.GetCurrentSourceAsync())?.Url;
            var allHistory = await _databaseService.GetPlaybackHistoriesAsync(configUrl);

            // 同一部剧只有一条记录（Id = 站点+vodId）。按站点精确匹配即可，
            // 不再依赖线路/集名——换线路后 LineName 会变，强求线路相同会把进度清零。
            var forMedia = allHistory.Where(h => h.MediaId == MediaItem.Id).ToList();
            var match =
                forMedia.FirstOrDefault(h => string.Equals(h.SourceId, Site.Key, StringComparison.OrdinalIgnoreCase))
                ?? forMedia.FirstOrDefault(h => string.IsNullOrEmpty(h.SourceId));

            LogResume(
                $"lookup media={MediaItem.Id} site={Site.Key} epIndex={CurrentEpisode.Index} cfg={configUrl} " +
                $"count={allHistory.Count} forMedia={forMedia.Count} -> {(match == null ? "NULL" : match.Id + " pos=" + match.Position)}; " +
                "candidates=" + string.Join(" | ", forMedia.Select(h => $"{h.SourceId}/idx{h.EpisodeIndex}/pos{h.Position}")));
            return match;
        }
        catch
        {
            return null;
        }
    }
}

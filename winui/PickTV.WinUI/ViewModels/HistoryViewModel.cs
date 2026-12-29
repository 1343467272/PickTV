using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using PickTV.Core.Models;
using PickTV.Core.Services;
using PickTV.WinUI.Services;
using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.Diagnostics;
using System.Linq;
using System.Threading.Tasks;

namespace PickTV.WinUI.ViewModels;

/// <summary>
/// 观看历史。数据来自 <see cref="IDatabaseService.GetPlaybackHistoriesAsync"/>——也就是
/// VodPlayerViewModel 实际写入的那张 PlaybackHistory 表（对齐 AinanPlayer 的 history.json）。
/// 旧实现读的是 IPTV 的 IMediaService/SourceRepository 通道且依赖 MediaItem 导航，VOD 历史永远为空。
/// </summary>
public partial class HistoryViewModel : ObservableObject
{
    private readonly IDatabaseService _databaseService;
    private readonly IVodRepository _vodRepository;
    private readonly INavigationService _navigationService;
    private readonly INotificationService _notificationService;
    private readonly ISourceSelectionService _sourceSelection;

    [ObservableProperty]
    private ObservableCollection<HistoryEntry> _historyItems = new();

    [ObservableProperty]
    private bool _isLoading;

    [ObservableProperty]
    private bool _isEmpty;

    private readonly DetailPreloader _detailPreloader;
    private readonly DetailCache _detailCache;
    private readonly HistoryPreloader _historyPreloader;

    public HistoryViewModel(
        IDatabaseService databaseService,
        IVodRepository vodRepository,
        INavigationService navigationService,
        INotificationService notificationService,
        ISourceSelectionService sourceSelection,
        DetailPreloader detailPreloader,
        DetailCache detailCache,
        HistoryPreloader historyPreloader)
    {
        _databaseService = databaseService;
        _vodRepository = vodRepository;
        _navigationService = navigationService;
        _notificationService = notificationService;
        _sourceSelection = sourceSelection;
        _detailPreloader = detailPreloader;
        _detailCache = detailCache;
        _historyPreloader = historyPreloader;
    }

    [RelayCommand]
    private async Task LoadHistoryAsync()
    {
        IsLoading = true;

        try
        {
            // 只展示「当前选中订阅源」的历史；不同配置源互不混合。
            var configUrl = (await _sourceSelection.GetCurrentSourceAsync())?.Url;
            var history = await _databaseService.GetPlaybackHistoriesAsync(configUrl);

            // 同一部剧只保留最近一条：优先按规范化片名归并（安卓同步过来的记录可能被映射到
            // 不同站点/不同 ID，如 dex 蜘蛛的 ID 与 Windows JS 引擎的不是同一套），片名为空时
            // 退回「站点+影片 ID」。同时跳过旧 IPTV 通道写入的空壳记录。
            var grouped = history
                .Where(item => !(string.IsNullOrWhiteSpace(item.Title) && string.IsNullOrWhiteSpace(item.MediaId)))
                .GroupBy(item => HistorySyncPolicy.Identity(
                    item.Title,
                    (item.SourceId ?? string.Empty) + "\u0001" + (item.MediaId ?? string.Empty)))
                .ToList();

            HistoryItems.Clear();
            foreach (var group in grouped.OrderByDescending(g => g.Max(item => item.LastPlayedAt)))
            {
                var keep = group.OrderByDescending(item => item.LastPlayedAt).First();
                HistoryItems.Add(new HistoryEntry(keep));

                foreach (var duplicate in group.Where(item => !ReferenceEquals(item, keep)))
                {
                    try
                    {
                        await _databaseService.DeletePlaybackHistoryAsync(duplicate.Id);
                    }
                    catch (Exception ex)
                    {
                        Debug.WriteLine($"清理重复历史失败: {ex.Message}");
                    }
                }
            }

            IsEmpty = HistoryItems.Count == 0;

            // 列表就绪后预热最新若干条的当前集：点「继续播放」时详情与解析链接已在手边。
            await PreloadNewestAsync();
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"加载观看历史失败: {ex}");
            HistoryItems.Clear();
            IsEmpty = true;
        }
        finally
        {
            IsLoading = false;
        }
    }

    /// <summary>
    /// 把最新若干条历史解析成 <see cref="HistoryPreloadTarget"/> 交给
    /// <see cref="HistoryPreloader"/> 预热（对齐安卓 ListPreloader.preloadHistory）。
    /// 只取本地站点表里能匹配到站点的记录，其余（跨端同步后站点已不存在的）留给续播时的兜底。
    /// </summary>
    private async Task PreloadNewestAsync()
    {
        try
        {
            var sites = await _databaseService.GetSitesAsync();
            var byKey = new Dictionary<string, Site>(StringComparer.OrdinalIgnoreCase);
            foreach (var site in sites)
            {
                if (!string.IsNullOrWhiteSpace(site.Key))
                {
                    byKey.TryAdd(site.Key, site);
                }
            }

            var targets = new List<HistoryPreloadTarget>();
            foreach (var entry in HistoryItems)
            {
                var history = entry.History;
                if (history == null || string.IsNullOrWhiteSpace(history.MediaId))
                {
                    continue;
                }

                if (!byKey.TryGetValue(history.SourceId ?? string.Empty, out var site))
                {
                    continue;
                }

                targets.Add(new HistoryPreloadTarget(
                    site,
                    history.MediaId,
                    history.LineName,
                    history.EpisodeName,
                    history.EpisodeIndex,
                    history.Title));
            }

            _historyPreloader.Preload(targets);
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"历史预加载准备失败（不影响列表）: {ex.Message}");
        }
    }

    /// <summary>离开历史页时作废在途预加载（对齐安卓 HistoryActivity.onDestroy 的 ListPreloader.cancel）。</summary>
    public void CancelPreloads()
    {
        _historyPreloader.Cancel();
    }

    [RelayCommand]
    private async Task ClearHistoryAsync()
    {
        try
        {
            var configUrl = (await _sourceSelection.GetCurrentSourceAsync())?.Url;
            await _databaseService.ClearPlaybackHistoriesAsync(configUrl);
            HistoryItems.Clear();
            IsEmpty = true;
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"清空观看历史失败: {ex}");
            await _notificationService.ShowErrorAsync($"清空历史失败：{ex.Message}", "清空历史");
        }
    }

    [RelayCommand]
    private async Task RemoveHistoryAsync(HistoryEntry? entry)
    {
        if (entry == null)
        {
            return;
        }

        try
        {
            await _databaseService.DeletePlaybackHistoryAsync(entry.History.Id);
            HistoryItems.Remove(entry);
            IsEmpty = HistoryItems.Count == 0;
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"删除历史失败: {ex}");
            await _notificationService.ShowErrorAsync($"删除失败：{ex.Message}", "观看历史");
        }
    }

    /// <summary>
    /// 继续播放：用历史里的 SiteKey / VodId / 线路 / 剧集重建播放参数，直接回到播放页。
    /// 续播位置由 VodPlayerViewModel 从同一张历史表读出。任一环节对不上就退回详情页。
    /// </summary>
    [RelayCommand]
    private async Task ResumeAsync(HistoryEntry? entry)
    {
        if (entry?.History is not { } history)
        {
            return;
        }

        if (string.IsNullOrWhiteSpace(history.MediaId) && string.IsNullOrWhiteSpace(history.Title))
        {
            await _notificationService.ShowWarningAsync("这条历史缺少影片信息，无法继续播放。", "无法继续播放");
            return;
        }

        IsLoading = true;
        try
        {
            var sites = await _databaseService.GetSitesAsync();
            var site = sites.FirstOrDefault(s =>
                string.Equals(s.Key, history.SourceId, StringComparison.OrdinalIgnoreCase));

            // 1) 先用历史里记录的站点 + 影片 ID 取详情。历史页预热过时直接复用缓存，省一次蜘蛛往返。
            VodItem? detail = null;
            if (site != null && !string.IsNullOrWhiteSpace(history.MediaId))
            {
                detail = _detailCache.Take(site.Key, history.MediaId);
            }

            if (detail == null && site != null)
            {
                detail = await TryGetDetailAsync(site, history.MediaId);
            }

            // 2) ID 取不到可播线路时按片名找回：安卓端用的是 dex 蜘蛛（csp_*Guard），
            //    与 Windows 内置 JS 引擎的影片 ID 不是同一套，同步过来的记录常出现这种情况。
            //    先在原站点按片名搜，再在当前源其它站点聚合搜索（对齐详情页的「一键全网聚合搜索」）。
            if (detail?.PlayLines is not { Count: > 0 })
            {
                var fallback = await FindPlayableDetailByTitleAsync(history.Title, site, history.SourceName);
                if (fallback.HasValue)
                {
                    site = fallback.Value.Site;
                    detail = fallback.Value.Detail;
                }
            }

            if (site == null || detail?.PlayLines is not { Count: > 0 })
            {
                await _notificationService.ShowWarningAsync("该影片已无法获取详情。", "无法继续播放");
                return;
            }

            var line = detail.PlayLines.FirstOrDefault(l =>
                           string.Equals(l.Name, history.LineName, StringComparison.OrdinalIgnoreCase))
                       ?? detail.PlayLines[0];

            var episode = FindEpisode(line, history);

            if (episode == null)
            {
                _detailPreloader.PreloadAtTap(site, detail.Id);
                _navigationService.NavigateTo(typeof(Views.VodDetailPage), new Dictionary<string, object>
                {
                    ["Site"] = site,
                    ["Item"] = detail
                });
                return;
            }

            // 换源命中后把历史记录迁移到新站点/新影片 ID（保留原集号与进度），否则播放页按
            // 「站点+影片」查不到旧记录，就会从第 1 集、0 进度重新开始。
            await MigrateHistoryAsync(history, site, detail, line, episode);

            // 立即开始解析；播放页装配期间解析并发进行（对齐安卓 DetailPreloader.consume）。
            _detailPreloader.PreloadEpisode(site, line, episode);

            _navigationService.NavigateTo(typeof(Views.VodPlayerPage), new Dictionary<string, object>
            {
                ["Site"] = site,
                ["MediaItem"] = detail,
                ["PlayLine"] = line,
                ["Episode"] = episode
            });
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"继续播放失败: {ex}");
            await _notificationService.ShowErrorAsync($"继续播放失败：{ex.Message}", "播放失败");
        }
        finally
        {
            IsLoading = false;
        }
    }

    /// <summary>按历史记录的影片 ID 取详情；失败（ID 不匹配等）返回 null，交给片名兜底。</summary>
    private async Task<VodItem?> TryGetDetailAsync(Site site, string? mediaId)
    {
        if (string.IsNullOrWhiteSpace(mediaId))
        {
            return null;
        }

        try
        {
            return await _vodRepository.GetDetailAsync(site, mediaId);
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"按历史 ID 取详情失败（{site.Name}/{mediaId}）: {ex.Message}");
            return null;
        }
    }

    /// <summary>
    /// 在目标线路里找历史记录对应的那一集：先精确集名，再按集号（兼容「第21集」↔「21」这类
    /// 换源后集名格式变化），最后退回索引 / 第一集。
    /// </summary>
    private static Episode? FindEpisode(PlayLine line, PlaybackHistory history)
        => HistoryEpisodeMatcher.FindEpisode(line, history.EpisodeName, history.EpisodeIndex);

    /// <summary>
    /// 把历史记录迁移到换源后命中的「站点 + 影片 ID」上，并保留原集号与播放进度；
    /// ID 未变时只刷新集名/线路等字段。换源（ID 变）时删除旧记录，避免同一部剧残留两条。
    /// </summary>
    private async Task MigrateHistoryAsync(
        PlaybackHistory history,
        Site site,
        VodItem detail,
        PlayLine line,
        Episode episode)
    {
        var newId = $"{site.Key}_{detail.Id}";
        var identityChanged = !string.Equals(newId, history.Id, StringComparison.Ordinal);

        var migrated = new PlaybackHistory
        {
            Id = newId,
            MediaId = detail.Id,
            Title = string.IsNullOrWhiteSpace(detail.Name) ? history.Title : detail.Name,
            Poster = string.IsNullOrWhiteSpace(detail.Picture) ? history.Poster : detail.Picture,
            SourceId = site.Key,
            SourceName = site.Name,
            ConfigUrl = history.ConfigUrl,
            MediaType = "vod",
            LineName = line.Name,
            EpisodeName = episode.Name,
            EpisodeIndex = episode.Index,
            Position = history.Position,
            Duration = history.Duration,
            Speed = history.Speed <= 0 ? 1.0 : history.Speed,
            LastPlayedAt = DateTime.Now
        };

        await _databaseService.SavePlaybackHistoryAsync(migrated);

        // 只有换源（ID 变了）时才删旧记录；ID 未变属于同一行的字段刷新。
        if (identityChanged)
        {
            try
            {
                await _databaseService.DeletePlaybackHistoryAsync(history.Id);
            }
            catch (Exception ex)
            {
                Debug.WriteLine($"删除迁移前的历史失败: {ex.Message}");
            }
        }
    }

    /// <summary>
    /// ID 取不到可播线路时，按片名找回：先搜原站点，再在当前订阅源的其它可搜索站点里聚合搜索，
    /// 返回第一个确有播放线路的站点 + 详情。
    /// </summary>
    private async Task<(Site Site, VodItem Detail)?> FindPlayableDetailByTitleAsync(
        string? title,
        Site? preferredSite,
        string? sourceName)
    {
        var keyword = title?.Trim();
        if (string.IsNullOrEmpty(keyword))
        {
            return null;
        }

        if (preferredSite is { Searchable: > 0 })
        {
            var local = await SearchSiteForTitleAsync(preferredSite, keyword);
            if (local.HasValue)
            {
                return local;
            }
        }

        var candidates = (await _sourceSelection.GetCurrentSitesAsync())
            .Where(s => s.Searchable > 0 && s.Hide == 0)
            .Where(s => preferredSite == null
                        || !string.Equals(s.Key, preferredSite.Key, StringComparison.OrdinalIgnoreCase))
            .ToList();

        // 同类站点优先：只按「站点名的分类前缀」排序，短剧记录会先搜其它短剧站点
        // （如「都市超级医圣」只在「短剧|小猫」有），避免排在 15 名开外搜不到。
        var priorityName = !string.IsNullOrWhiteSpace(sourceName) ? sourceName : preferredSite?.Name;
        var ordered = candidates
            .OrderByDescending(s => SiteCategoryScore(s, priorityName))
            .ThenByDescending(s => s.QuickSearch == 1)
            .Take(24)
            .ToList();

        foreach (var batch in ordered.Chunk(5))
        {
            var tasks = batch.Select(s => SearchSiteForTitleAsync(s, keyword)).ToList();
            var hits = await Task.WhenAll(tasks);
            foreach (var hit in hits)
            {
                if (hit.HasValue)
                {
                    return hit;
                }
            }
        }

        return null;
    }

    /// <summary>聚合搜索排序：站点名包含来源站点分类前缀（如「短剧」）时优先。</summary>
    private static int SiteCategoryScore(Site site, string? sourceName)
    {
        if (string.IsNullOrWhiteSpace(sourceName))
        {
            return 0;
        }

        var category = sourceName
            .Split(new[] { '|', '｜', '┃', '/', '，', ',' }, StringSplitOptions.RemoveEmptyEntries)
            .FirstOrDefault()?.Trim();

        if (string.IsNullOrEmpty(category) || category.Length < 2)
        {
            return 0;
        }

        return (site.Name ?? string.Empty).Contains(category, StringComparison.Ordinal) ? 1 : 0;
    }

    private async Task<(Site Site, VodItem Detail)?> SearchSiteForTitleAsync(Site site, string keyword)
    {
        try
        {
            var items = await _vodRepository.SearchSiteAsync(site, keyword);
            if (items.Count == 0)
            {
                return null;
            }

            var match = items.FirstOrDefault(i => string.Equals(i.Name, keyword, StringComparison.OrdinalIgnoreCase))
                        ?? items.FirstOrDefault(i => i.Name.Contains(keyword, StringComparison.OrdinalIgnoreCase));
            if (match == null)
            {
                return null;
            }

            var detail = await _vodRepository.GetDetailAsync(site, match.Id);
            return detail?.PlayLines is { Count: > 0 } ? (site, detail) : null;
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"按片名搜索站点 {site.Name} 失败: {ex.Message}");
            return null;
        }
    }
}

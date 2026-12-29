using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Threading.Tasks;
using PickTV.Core.Models;
using PickTV.Core.Services;

namespace PickTV.WinUI.Services;

public interface ICastReceiver
{
    /// <summary>处理安卓端 <c>POST /action?do=cast</c>（在后台线程调用，内部切回 UI 线程）。</summary>
    void Handle(HistorySyncDevice device, HistorySyncConfig config, HistorySyncItem history);
}

/// <summary>
/// 接收安卓端投屏：解析手机带来的 config/device/history，在电脑端定位同一配置源/站点/剧集并起播；
/// 同时记下投屏来源，供「关闭播放器 / 停止播放」时把进度回传手机（见 <see cref="ICastHistoryReporter"/>）。
/// </summary>
public sealed class CastReceiverService : ICastReceiver
{
    private readonly IDatabaseService _databaseService;
    private readonly IVodRepository _vodRepository;
    private readonly ISourceSelectionService _sourceSelection;
    private readonly INavigationService _navigationService;
    private readonly INotificationService _notificationService;
    private readonly ICastHistoryReporter _reporter;
    private readonly DetailPreloader _detailPreloader;
    private readonly IHistorySyncService _historySync;

    public CastReceiverService(
        IDatabaseService databaseService,
        IVodRepository vodRepository,
        ISourceSelectionService sourceSelection,
        INavigationService navigationService,
        INotificationService notificationService,
        ICastHistoryReporter reporter,
        DetailPreloader detailPreloader,
        IHistorySyncService historySync)
    {
        _databaseService = databaseService;
        _vodRepository = vodRepository;
        _sourceSelection = sourceSelection;
        _navigationService = navigationService;
        _notificationService = notificationService;
        _reporter = reporter;
        _detailPreloader = detailPreloader;
        _historySync = historySync;
    }

    public void Handle(HistorySyncDevice device, HistorySyncConfig config, HistorySyncItem history)
    {
        var dispatcher = App.Current?.MainWindow?.DispatcherQueue;
        if (dispatcher == null)
        {
            Debug.WriteLine("[Cast] no dispatcher, drop cast");
            return;
        }

        dispatcher.TryEnqueue(() => _ = HandleAsync(device, config, history));
    }

    private async Task HandleAsync(HistorySyncDevice device, HistorySyncConfig config, HistorySyncItem history)
    {
        try
        {
            // 1) 源匹配：手机投屏的配置源与电脑当前源不同时，尽量切到电脑上已有的同一份源。
            var current = await _sourceSelection.GetCurrentSourceAsync();
            var targetUrl = config?.Url;
            if (!UrlsMatch(current?.Url, targetUrl))
            {
                var sources = await _databaseService.GetSourcesAsync();
                var match = sources.FirstOrDefault(s => UrlsMatch(s.Url, targetUrl));
                if (match != null)
                {
                    await _sourceSelection.SetCurrentSourceAsync(match.Id);
                    Debug.WriteLine($"[Cast] switched source to {match.Name} ({match.Url})");
                }
                else
                {
                    Debug.WriteLine($"[Cast] no local source for {targetUrl}, fallback to current");
                }
            }

            // 2) 把手机历史里的站点映射到本机当前源的站点。
            var site = await _historySync.ResolveLocalSiteAsync(history);
            if (site == null)
            {
                await _notificationService.ShowWarningAsync(
                    "电脑上没有找到该投屏对应的站点。请先在电脑端添加并启用与手机相同的配置源。", "投屏失败");
                return;
            }

            var mediaId = HistorySyncPolicy.ParseKey(history.Key)?.VodId ?? string.Empty;
            if (string.IsNullOrWhiteSpace(mediaId))
            {
                await _notificationService.ShowWarningAsync("投屏内容缺少影片 ID，无法播放。", "投屏失败");
                return;
            }

            var detail = await _vodRepository.GetDetailAsync(site, mediaId);
            if (detail?.PlayLines is not { Count: > 0 })
            {
                await _notificationService.ShowWarningAsync(
                    $"无法获取《{history.VodName}》的播放详情，可能该影片已下架。", "投屏失败");
                return;
            }

            var line = HistoryEpisodeMatcher.PickLine(detail, history.VodFlag) ?? detail.PlayLines[0];
            var episode = FindEpisode(line, history);
            if (episode == null)
            {
                await _notificationService.ShowWarningAsync("投屏内容里没有可播放的剧集。", "投屏失败");
                return;
            }

            var configUrl = string.IsNullOrWhiteSpace(targetUrl) ? current?.Url : targetUrl;

            _reporter.SetOrigin(new CastOrigin
            {
                DeviceIp = device?.Ip ?? string.Empty,
                DeviceName = device?.Name ?? "手机",
                ConfigUrl = configUrl ?? string.Empty,
                LocalSiteKey = site.Key,
                LocalMediaId = detail.Id,
                OriginalItem = history
            });

            // 3) 写入一条本地历史（含投屏进度），播放页据此续播。
            await _databaseService.SavePlaybackHistoryAsync(new PlaybackHistory
            {
                Id = $"{site.Key}_{detail.Id}",
                MediaId = detail.Id,
                Title = detail.Name,
                Poster = detail.Picture,
                SourceId = site.Key,
                SourceName = site.Name,
                ConfigUrl = configUrl,
                MediaType = "vod",
                LineName = line.Name,
                EpisodeName = episode.Name,
                EpisodeIndex = episode.Index,
                Position = Math.Max(0, history.Position),
                Duration = Math.Max(0, history.Duration),
                Speed = history.Speed <= 0 ? 1.0 : history.Speed,
                LastPlayedAt = DateTime.Now
            });

            _detailPreloader.PreloadEpisode(site, line, episode);

            _navigationService.NavigateTo(typeof(Views.VodPlayerPage), new Dictionary<string, object>
            {
                ["Site"] = site,
                ["MediaItem"] = detail,
                ["PlayLine"] = line,
                ["Episode"] = episode
            });

            Debug.WriteLine($"[Cast] playing {detail.Name} site={site.Key} ep={episode.Name} pos={history.Position}");
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"[Cast] failed: {ex}");
            try
            {
                await _notificationService.ShowWarningAsync($"接收投屏失败：{ex.Message}", "投屏失败");
            }
            catch
            {
                // 通知失败忽略。
            }
        }
    }

    /// <summary>安卓投屏给的是真实剧集地址；优先按 URL 命中，再按备注集名 / 集号匹配。</summary>
    private static Episode? FindEpisode(PlayLine line, HistorySyncItem history)
    {
        if (!string.IsNullOrWhiteSpace(history.EpisodeUrl))
        {
            var byUrl = line.Episodes.FirstOrDefault(e =>
                string.Equals(e.Url, history.EpisodeUrl, StringComparison.Ordinal));
            if (byUrl != null)
            {
                return byUrl;
            }
        }

        var index = -1;
        if (history.EpisodeUrl is { } raw && raw.StartsWith("ep:", StringComparison.OrdinalIgnoreCase))
        {
            int.TryParse(raw.AsSpan(3), out index);
        }

        return HistoryEpisodeMatcher.FindEpisode(line, history.VodRemarks, index);
    }

    private static bool UrlsMatch(string? a, string? b)
    {
        if (string.IsNullOrWhiteSpace(a) || string.IsNullOrWhiteSpace(b))
        {
            return false;
        }

        static string Normalize(string url) => url.Trim().TrimEnd('/').ToLowerInvariant();
        return string.Equals(Normalize(a), Normalize(b), StringComparison.Ordinal);
    }
}

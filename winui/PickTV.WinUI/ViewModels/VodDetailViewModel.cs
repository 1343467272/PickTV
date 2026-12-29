using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.Linq;
using System.Threading.Tasks;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using PickTV.Core.Models;
using PickTV.Core.Services;
using PickTV.WinUI.Services;

namespace PickTV.WinUI.ViewModels;

public partial class VodDetailViewModel : ObservableObject
{
    private readonly IVodRepository _vodRepository;
    private readonly INavigationService _navigationService;
    private readonly IDatabaseService _databaseService;
    private readonly ISourceSelectionService _sourceSelection;
    private readonly ISpiderService _spiderService;
    private readonly DetailCache _detailCache;
    private readonly DetailPreloader _detailPreloader;

    [ObservableProperty]
    private VodItem _mediaItem = new();

    [ObservableProperty]
    private ObservableCollection<PlayLine> _playLines = new();

    [ObservableProperty]
    private PlayLine? _selectedLine;

    [ObservableProperty]
    private ObservableCollection<Episode> _episodes = new();

    [ObservableProperty]
    private bool _isLoading;

    [ObservableProperty]
    private string? _errorMessage;

    [ObservableProperty]
    private bool _isFavorite;

    private Site _site = null!;

    /// <summary>是否正在做「全网聚合搜索」。</summary>
    [ObservableProperty]
    private bool _isAggregating;

    /// <summary>聚合搜索进度/结果提示。</summary>
    [ObservableProperty]
    private string? _aggregateStatus;

    /// <summary>聚合搜索时按钮禁用，避免重复触发。</summary>
    public bool CanAggregateSearch => !IsAggregating;

    public VodDetailViewModel(
        IVodRepository vodRepository,
        INavigationService navigationService,
        IDatabaseService databaseService,
        ISourceSelectionService sourceSelection,
        ISpiderService spiderService,
        DetailCache detailCache,
        DetailPreloader detailPreloader)
    {
        _vodRepository = vodRepository;
        _navigationService = navigationService;
        _databaseService = databaseService;
        _sourceSelection = sourceSelection;
        _spiderService = spiderService;
        _detailCache = detailCache;
        _detailPreloader = detailPreloader;
    }

    public async Task LoadDetailAsync(Site site, string id)
    {
        _site = site;

        try
        {
            IsLoading = true;
            ErrorMessage = null;

            // 列表点击预热过详情时直接复用，省掉一次蜘蛛往返（对齐安卓 DetailCache.take）。
            var cached = _detailCache.Take(site.Key, id);
            MediaItem = cached ?? await _vodRepository.GetDetailAsync(site, id);

            // “配置|中心”条目在引擎里没有线路，引擎通过 messageToDart 请求打开内置配置中心网页。
            if (await TryOpenConfigCenterWebViewAsync())
            {
                return;
            }

            SyncPlayLines();

            await CheckFavoriteStatusAsync();
        }
        catch (Exception ex)
        {
            ErrorMessage = $"加载详情失败：{ex.Message}";
            System.Diagnostics.Debug.WriteLine($"LoadDetailAsync error: {ex}");
        }
        finally
        {
            IsLoading = false;
        }
    }

    public async Task LoadDetailAsync(Site site, VodItem item)
    {
        _site = site;

        try
        {
            IsLoading = true;
            ErrorMessage = null;

            VodItem detail = item;

            // 列表项通常没有简介/线路，需要再取一次详情。
            if (string.IsNullOrEmpty(item.Content) || item.PlayLines.Count == 0)
            {
                // 列表点击预热过详情时直接复用；命中的条目取出即消费，避免陈旧剧集被重放。
                var cachedDetail = _detailCache.Take(site.Key, item.Id);
                if (cachedDetail != null)
                {
                    detail = MergeWithFallback(cachedDetail, item);
                }
                else
                {
                    try
                    {
                        // 有些榜单/索引源的 /detail 会返回空对象，此时必须回退到列表项信息，
                        // 否则标题、海报都会变空（聚合搜索也会因为没片名而无法工作）。
                        detail = MergeWithFallback(await _vodRepository.GetDetailAsync(site, item.Id), item);
                    }
                    catch (Exception ex)
                    {
                        System.Diagnostics.Debug.WriteLine($"详情接口不可用，回退列表项: {ex.Message}");
                        detail = item;
                    }
                }
            }

            MediaItem = detail;

            // “配置|中心”条目在引擎里没有线路，引擎通过 messageToDart 请求打开内置配置中心网页。
            if (await TryOpenConfigCenterWebViewAsync())
            {
                return;
            }

            SyncPlayLines();
            await CheckFavoriteStatusAsync();
        }
        catch (Exception ex)
        {
            ErrorMessage = $"加载详情失败：{ex.Message}";
            System.Diagnostics.Debug.WriteLine($"LoadDetailAsync error: {ex}");
        }
        finally
        {
            IsLoading = false;
        }
    }

    /// <summary>
    /// CatVod 引擎的“配置|中心”站点（key=baseset）没有可播放线路：引擎的 detail 会触发
    /// messageToDart({action:"openInternalWebview", opt:{url:"http://127.0.0.1:端口/website"}})。
    /// WinUI 宿主拦截该请求并交给内置 WebView（ConfigCenterPage）打开，否则引擎里的网盘登录 /
    /// 服务管理页面永远打不开。
    /// </summary>
    private async Task<bool> TryOpenConfigCenterWebViewAsync()
    {
        var url = await _spiderService.TakePendingWebViewUrlAsync();
        if (string.IsNullOrWhiteSpace(url))
        {
            return false;
        }

        _navigationService.NavigateTo(typeof(Views.ConfigCenterPage), url);
        return true;
    }

    /// <summary>
    /// 用列表项信息补齐详情里为空的字段（榜单源详情常常只有 vod_id）。
    /// </summary>
    private static VodItem MergeWithFallback(VodItem detail, VodItem fallback)
    {
        if (detail == null)
        {
            return fallback;
        }

        return new VodItem
        {
            Id = string.IsNullOrEmpty(detail.Id) ? fallback.Id : detail.Id,
            Name = string.IsNullOrEmpty(detail.Name) ? fallback.Name : detail.Name,
            Picture = string.IsNullOrEmpty(detail.Picture) ? fallback.Picture : detail.Picture,
            Remarks = string.IsNullOrEmpty(detail.Remarks) ? fallback.Remarks : detail.Remarks,
            Content = string.IsNullOrEmpty(detail.Content) ? fallback.Content : detail.Content,
            Year = string.IsNullOrEmpty(detail.Year) ? fallback.Year : detail.Year,
            Area = string.IsNullOrEmpty(detail.Area) ? fallback.Area : detail.Area,
            Actor = string.IsNullOrEmpty(detail.Actor) ? fallback.Actor : detail.Actor,
            Director = string.IsNullOrEmpty(detail.Director) ? fallback.Director : detail.Director,
            Type = string.IsNullOrEmpty(detail.Type) ? fallback.Type : detail.Type,
            Lang = string.IsNullOrEmpty(detail.Lang) ? fallback.Lang : detail.Lang,
            Tag = detail.Tag ?? fallback.Tag,
            PlayLines = detail.PlayLines is { Count: > 0 } ? detail.PlayLines : fallback.PlayLines
        };
    }

    /// <summary>把详情里的线路同步到可绑定的集合，并默认选中第一条。</summary>
    private void SyncPlayLines()
    {
        PlayLines.Clear();

        if (MediaItem?.PlayLines != null)
        {
            foreach (var line in MediaItem.PlayLines)
            {
                PlayLines.Add(line);
            }
        }

        if (PlayLines.Count > 0)
        {
            SelectedLine = PlayLines[0];
        }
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

        // 选线后立即预热选中线路及其它含同集的线路：切线路也会马上起播（对齐安卓 DetailPreloader.preload）。
        _detailPreloader.PreloadLines(_site, PlayLines, value);
    }

    /// <summary>是否存在可播放线路；无线路时禁用「播放」。</summary>
    public bool HasPlayableLines => MediaItem?.PlayLines is { Count: > 0 };

    /// <summary>加载完成仍无线路时展示提示（榜单/索引类站点）。</summary>
    public bool ShowNoLineHint => !IsLoading && MediaItem != null && !HasPlayableLines;

    partial void OnIsLoadingChanged(bool value)
    {
        OnPropertyChanged(nameof(ShowNoLineHint));
    }

    partial void OnMediaItemChanged(VodItem value)
    {
        OnPropertyChanged(nameof(HasPlayableLines));
        OnPropertyChanged(nameof(ShowNoLineHint));
    }

    partial void OnIsAggregatingChanged(bool value)
    {
        OnPropertyChanged(nameof(CanAggregateSearch));
    }

    /// <summary>
    /// 无内置线路时：用片名在当前源的所有可搜索站点里聚合搜索，
    /// 找到第一个真正有播放线路的站点后直接进入播放页。
    /// </summary>
    [RelayCommand]
    private async Task AggregateSearchAndPlayAsync()
    {
        if (IsAggregating)
        {
            return;
        }

        var keyword = MediaItem?.Name;
        if (string.IsNullOrWhiteSpace(keyword))
        {
            AggregateStatus = "当前条目没有可用于搜索的名称";
            return;
        }

        try
        {
            IsAggregating = true;
            ErrorMessage = null;
            AggregateStatus = "正在全网聚合搜索…";

            // 只搜「当前订阅源」里的站点；优先快速搜索站点，并排除当前站点自身。
            var sites = (await _sourceSelection.GetCurrentSitesAsync())
                .Where(s => s.Searchable > 0 && s.Hide == 0)
                .OrderByDescending(s => s.QuickSearch == 1)
                .Where(s => !string.Equals(s.Key, _site.Key, StringComparison.OrdinalIgnoreCase))
                .Take(15)
                .ToList();

            if (sites.Count == 0)
            {
                AggregateStatus = "当前源没有其它可搜索的站点";
                return;
            }

            var searched = 0;
            foreach (var batch in sites.Chunk(5))
            {
                var tasks = batch.Select(site => TryFindPlayableAsync(site, keyword)).ToList();
                var hits = await Task.WhenAll(tasks);
                searched += batch.Length;

                foreach (var hit in hits)
                {
                    if (hit is null)
                    {
                        continue;
                    }

                    var (foundSite, foundDetail) = hit.Value;
                    AggregateStatus = $"已在「{foundSite.Name}」找到可播放线路，正在打开…";
                    NavigateToPlay(foundSite, foundDetail);
                    return;
                }

                AggregateStatus = $"已搜索 {searched}/{sites.Count} 个站点…";
            }

            AggregateStatus = "全网搜索完成，未找到可播放的线路";
        }
        catch (Exception ex)
        {
            AggregateStatus = $"聚合搜索失败：{ex.Message}";
            System.Diagnostics.Debug.WriteLine($"AggregateSearchAndPlayAsync error: {ex}");
        }
        finally
        {
            IsAggregating = false;
        }
    }

    private async Task<(Site Site, VodItem Detail)?> TryFindPlayableAsync(Site site, string keyword)
    {
        try
        {
            var items = await _vodRepository.SearchSiteAsync(site, keyword);
            if (items.Count == 0)
            {
                return null;
            }

            var match = items.FirstOrDefault(i =>
                    string.Equals(i.Name, keyword, StringComparison.OrdinalIgnoreCase))
                ?? items.FirstOrDefault();
            if (match == null)
            {
                return null;
            }

            var detail = await _vodRepository.GetDetailAsync(site, match.Id);
            return detail?.PlayLines is { Count: > 0 } ? (site, detail) : null;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"聚合搜索站点 {site.Name} 失败: {ex.Message}");
            return null;
        }
    }

    private void NavigateToPlay(Site site, VodItem detail)
    {
        var line = detail.PlayLines.FirstOrDefault();
        var episode = line?.Episodes.FirstOrDefault();
        if (line == null || episode == null)
        {
            return;
        }

        // 导航前就开始解析，播放页装配期间解析并发进行。
        _detailPreloader.PreloadEpisode(site, line, episode);

        var parameter = new Dictionary<string, object>
        {
            ["Site"] = site,
            ["MediaItem"] = detail,
            ["PlayLine"] = line,
            ["Episode"] = episode
        };

        _navigationService.NavigateTo(typeof(Views.VodPlayerPage), parameter);
    }

    [RelayCommand]
    private void SelectLine(PlayLine line)
    {
        SelectedLine = line;
    }

    [RelayCommand]
    private async Task PlayAsync(Episode? episode = null)
    {
        if (SelectedLine == null)
            return;

        episode ??= SelectedLine.Episodes.FirstOrDefault();
        if (episode == null)
            return;

        // 点击即预解析；播放页 InitializeAsync 会复用在途解析结果（对齐安卓 DetailPreloader.consume）。
        _detailPreloader.PreloadEpisode(_site, SelectedLine, episode);

        var parameter = new Dictionary<string, object>
        {
            ["Site"] = _site,
            ["MediaItem"] = MediaItem,
            ["PlayLine"] = SelectedLine,
            ["Episode"] = episode
        };

        _navigationService.NavigateTo(typeof(Views.VodPlayerPage), parameter);
    }

    [RelayCommand]
    private async Task ToggleFavoriteAsync()
    {
        try
        {
            if (IsFavorite)
            {
                await _databaseService.DeleteFavoriteAsync(MediaItem.Id);
                IsFavorite = false;
            }
            else
            {
                var favorite = new Favorite
                {
                    Id = Guid.NewGuid().ToString(),
                    MediaId = MediaItem.Id,
                    Title = MediaItem.Name,
                    Poster = MediaItem.Picture,
                    SourceId = _site.Key,
                    SourceName = _site.Name,
                    MediaType = "vod",
                    AddedAt = DateTime.Now
                };

                await _databaseService.SaveFavoriteAsync(favorite);
                IsFavorite = true;
            }
        }
        catch (Exception ex)
        {
            ErrorMessage = $"收藏操作失败：{ex.Message}";
        }
    }

    private async Task CheckFavoriteStatusAsync()
    {
        try
        {
            var favorites = await _databaseService.GetFavoritesAsync();
            IsFavorite = favorites.Any(f => f.MediaId == MediaItem.Id);
        }
        catch
        {
            IsFavorite = false;
        }
    }
}

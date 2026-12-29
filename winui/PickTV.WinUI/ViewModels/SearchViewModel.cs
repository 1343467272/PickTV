using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Microsoft.UI.Xaml.Controls;
using PickTV.Core.Models;
using PickTV.Core.Services;
using PickTV.WinUI.Services;
using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.Linq;
using System.Threading.Tasks;

namespace PickTV.WinUI.ViewModels;

public partial class SearchViewModel : ObservableObject
{
    private static readonly System.Text.Json.JsonSerializerOptions ConfigJsonOptions = new()
    {
        PropertyNameCaseInsensitive = true
    };

    private readonly IVodRepository _vodRepository;
    private readonly IDatabaseService _databaseService;
    private readonly INotificationService _notificationService;
    private readonly INavigationService _navigationService;
    private readonly ISourceSelectionService _sourceSelection;

    [ObservableProperty]
    private string _searchKeyword = string.Empty;

    [ObservableProperty]
    private ObservableCollection<VodItem> _searchResults = new();

    [ObservableProperty]
    private ObservableCollection<SearchResultGroup> _groupedResults = new();

    [ObservableProperty]
    private ObservableCollection<Site> _availableSites = new();

    [ObservableProperty]
    private ObservableCollection<Site> _selectedSites = new();

    [ObservableProperty]
    private bool _isSearching;

    [ObservableProperty]
    private bool _hasSearched;

    [ObservableProperty]
    private string _emptyText = "输入关键词开始搜索";

    [ObservableProperty]
    private bool _isMultiSiteMode = true;

    [ObservableProperty]
    private int _totalResults;

    [ObservableProperty]
    private int _searchedSites;

    [ObservableProperty]
    private ObservableCollection<string> _searchHistory = new();

    [ObservableProperty]
    private ObservableCollection<string> _hotSearchKeywords = new();

    [ObservableProperty]
    private string _selectedCategory = "全部";

    [ObservableProperty]
    private string _selectedYear = "全部";

    [ObservableProperty]
    private string _selectedArea = "全部";

    [ObservableProperty]
    private string _sortBy = "相关度";

    /// <summary>页面是否仍然处于激活状态。搜索是边搜边显示、可能很慢；用户先点进
    /// 详情/播放页后它才结束时，不能再弹「搜索完成」模态框——那种弹窗会盖在播放页的
    /// mpv 视频窗口之后，既看不见又阻断整个界面的鼠标输入。</summary>
    public bool IsActive { get; set; } = true;

    private const int MaxHistoryItems = 20;

    private readonly DetailPreloader _detailPreloader;

    public SearchViewModel(
        IVodRepository vodRepository,
        IDatabaseService databaseService,
        INotificationService notificationService,
        INavigationService navigationService,
        ISourceSelectionService sourceSelection,
        DetailPreloader detailPreloader)
    {
        _navigationService = navigationService;
        _sourceSelection = sourceSelection;
        _vodRepository = vodRepository;
        _databaseService = databaseService;
        _notificationService = notificationService;
        _detailPreloader = detailPreloader;
    }

    public async Task InitializeAsync()
    {
        await LoadAvailableSitesAsync();
        await LoadSearchHistoryAsync();
        LoadHotSearchKeywords();
    }

    private async Task LoadSearchHistoryAsync()
    {
        try
        {
            var history = await _databaseService.GetSearchHistoryAsync(MaxHistoryItems);
            SearchHistory.Clear();
            foreach (var item in history)
            {
                SearchHistory.Add(item);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"加载搜索历史失败: {ex.Message}");
        }
    }

    private void LoadHotSearchKeywords()
    {
        HotSearchKeywords.Clear();
        var keywords = new[] { "斗罗大陆", "庆余年", "三体", "狂飙", "漫长的季节", "繁花", "我的阿勒泰", "黑神话悟空" };
        foreach (var keyword in keywords)
        {
            HotSearchKeywords.Add(keyword);
        }
    }

    private async Task LoadAvailableSitesAsync()
    {
        try
        {
            // 只搜索「当前订阅源」的站点
            var sites = await _sourceSelection.GetCurrentSitesAsync();

            AvailableSites.Clear();
            SelectedSites.Clear();

            foreach (var site in sites)
            {
                if (site.Searchable == 1 && site.Type >= 0 && site.Type <= 5)
                {
                    AvailableSites.Add(site);
                    SelectedSites.Add(site); // 默认全选
                }
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"Failed to load sites: {ex.Message}");
        }
    }

    [RelayCommand]
    private async Task SearchAsync()
    {
        if (string.IsNullOrWhiteSpace(SearchKeyword))
        {
            return;
        }

        IsSearching = true;
        HasSearched = true;
        SearchResults.Clear();
        GroupedResults.Clear();
        TotalResults = 0;
        SearchedSites = 0;

        try
        {
            await SaveSearchHistoryAsync(SearchKeyword);

            if (IsMultiSiteMode)
            {
                await SearchMultipleSitesAsync();
            }
            else
            {
                await SearchSingleSiteAsync();
            }

            EmptyText = TotalResults == 0 ? "未找到相关内容" : string.Empty;

            if (TotalResults > 0 && IsActive)
            {
                await _notificationService.ShowInfoAsync($"在 {SearchedSites} 个站点找到 {TotalResults} 个结果", "搜索完成");
            }
        }
        catch (Exception ex)
        {
            EmptyText = "搜索失败，请重试";
            if (IsActive)
            {
                await _notificationService.ShowErrorAsync($"搜索出错：{ex.Message}", "搜索失败");
            }
        }
        finally
        {
            IsSearching = false;
        }
    }

    private async Task SearchMultipleSitesAsync()
    {
        // 逐站点流式追加：哪个站点先返回就先展示，不必等所有站点搜完。
        var pending = SelectedSites
            .Select(site => SearchSiteAsync(site, SearchKeyword))
            .ToList();

        var total = 0;

        while (pending.Count > 0)
        {
            var finished = await Task.WhenAny(pending);
            pending.Remove(finished);

            var result = await finished;
            if (result.Items.Count == 0)
            {
                continue;
            }

            SearchedSites++;
            total += result.Items.Count;
            TotalResults = total;

            GroupedResults.Add(new SearchResultGroup
            {
                SiteName = result.SiteName,
                Site = result.Site,
                Items = new ObservableCollection<VodItem>(result.Items)
            });

            foreach (var item in result.Items)
            {
                SearchResults.Add(item);
            }
        }
    }

    private async Task SearchSingleSiteAsync()
    {
        if (SelectedSites.Count == 0)
            return;

        var site = SelectedSites[0];
        var result = await SearchSiteAsync(site, SearchKeyword);

        SearchedSites = 1;
        TotalResults = result.Items.Count;

        if (result.Items.Count > 0)
        {
            GroupedResults.Add(new SearchResultGroup
            {
                SiteName = result.SiteName,
                Site = result.Site,
                Items = new ObservableCollection<VodItem>(result.Items)
            });
        }

        foreach (var item in result.Items)
        {
            SearchResults.Add(item);
        }
    }

    private async Task<SiteSearchResult> SearchSiteAsync(Site site, string keyword)
    {
        try
        {
            var results = await _vodRepository.SearchSiteAsync(site, keyword);
            return new SiteSearchResult
            {
                SiteName = site.Name,
                Site = site,
                Items = results
            };
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"Failed to search site {site.Name}: {ex.Message}");
            return new SiteSearchResult
            {
                SiteName = site.Name,
                Items = new List<VodItem>()
            };
        }
    }

    private async Task SaveSearchHistoryAsync(string keyword)
    {
        try
        {
            await _databaseService.AddSearchHistoryAsync(keyword);

            if (SearchHistory.Contains(keyword))
            {
                SearchHistory.Remove(keyword);
            }
            SearchHistory.Insert(0, keyword);

            while (SearchHistory.Count > MaxHistoryItems)
            {
                SearchHistory.RemoveAt(SearchHistory.Count - 1);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"保存搜索历史失败: {ex.Message}");
        }
    }

    [RelayCommand]
    private void ClearSearch()
    {
        SearchKeyword = string.Empty;
        SearchResults.Clear();
        GroupedResults.Clear();
        HasSearched = false;
        EmptyText = "输入关键词开始搜索";
        TotalResults = 0;
        SearchedSites = 0;
    }

    [RelayCommand]
    private void SelectSearchHistory(string keyword)
    {
        SearchKeyword = keyword;
        _ = SearchAsync();
    }

    [RelayCommand]
    private async Task ClearSearchHistoryAsync()
    {
        try
        {
            await _databaseService.ClearSearchHistoryAsync();
            SearchHistory.Clear();
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"清除搜索历史失败: {ex.Message}");
        }
    }

    [RelayCommand]
    private void NavigateToDetail(VodItem vodItem)
    {
        if (vodItem == null)
            return;

        // 结果必须带上所属站点，否则详情页无法请求详情接口。
        // 历史实现用 App.Current.MainWindow.Content as Frame（恒为 null）且只传匿名对象，因此点击无反应。
        var site = GroupedResults.FirstOrDefault(group => group.Items.Contains(vodItem))?.Site
                   ?? SelectedSites.FirstOrDefault();

        if (site == null)
        {
            _ = _notificationService.ShowWarningAsync("没有可用的站点，请先选择站点后重新搜索", "无法打开详情");
            return;
        }

        // 列表点击即预热详情与待看集（对齐安卓 DetailPreloader.preloadAtTap）。
        _detailPreloader.PreloadAtTap(site, vodItem.Id);

        var parameter = new Dictionary<string, object>
        {
            ["Site"] = site,
            ["Item"] = vodItem
        };

        _navigationService.NavigateTo(typeof(Views.VodDetailPage), parameter);
    }

    [RelayCommand]
    private void ToggleSiteSelection(Site site)
    {
        if (SelectedSites.Contains(site))
        {
            SelectedSites.Remove(site);
        }
        else
        {
            SelectedSites.Add(site);
        }
    }

    [RelayCommand]
    private void SelectAllSites()
    {
        SelectedSites.Clear();
        foreach (var site in AvailableSites)
        {
            SelectedSites.Add(site);
        }
    }

    [RelayCommand]
    private void DeselectAllSites()
    {
        SelectedSites.Clear();
    }

    [RelayCommand]
    private void ApplyFilters()
    {
        FilterAndSortResults();
    }

    partial void OnSelectedCategoryChanged(string value)
    {
        FilterAndSortResults();
    }

    partial void OnSelectedYearChanged(string value)
    {
        FilterAndSortResults();
    }

    partial void OnSelectedAreaChanged(string value)
    {
        FilterAndSortResults();
    }

    partial void OnSortByChanged(string value)
    {
        FilterAndSortResults();
    }

    private void FilterAndSortResults()
    {
        if (!HasSearched || IsSearching)
            return;

        var filteredGroups = new List<SearchResultGroup>();

        foreach (var group in GroupedResults.ToList())
        {
            var filtered = group.Items.AsEnumerable();

            if (SelectedCategory != "全部")
            {
                filtered = filtered.Where(v => v.Type == SelectedCategory);
            }

            if (SelectedYear != "全部")
            {
                filtered = filtered.Where(v => v.Year == SelectedYear);
            }

            if (SelectedArea != "全部")
            {
                filtered = filtered.Where(v => v.Area == SelectedArea);
            }

            var sorted = SortBy switch
            {
                "时间" => filtered.OrderByDescending(v => v.Year),
                "名称" => filtered.OrderBy(v => v.Name),
                _ => filtered
            };

            var filteredList = sorted.ToList();
            if (filteredList.Count > 0)
            {
                filteredGroups.Add(new SearchResultGroup
                {
                    SiteName = group.SiteName,
                    // 必须保留站点，否则筛选后点击结果无法定位到详情接口所属站点。
                    Site = group.Site,
                    Items = new ObservableCollection<VodItem>(filteredList)
                });
            }
        }

        GroupedResults.Clear();
        foreach (var group in filteredGroups)
        {
            GroupedResults.Add(group);
        }
    }
}

public class SearchResultGroup
{
    public string SiteName { get; set; } = string.Empty;

    /// <summary>该组结果所属的站点（点击结果时用于打开详情）。</summary>
    public Site? Site { get; set; }

    public ObservableCollection<VodItem> Items { get; set; } = new();
}

public class SiteSearchResult
{
    public string SiteName { get; set; } = string.Empty;

    public Site? Site { get; set; }

    public List<VodItem> Items { get; set; } = new();
}


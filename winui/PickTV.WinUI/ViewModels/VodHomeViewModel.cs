using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.Linq;
using System.Text.Json;
using System.Threading.Tasks;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using PickTV.Core.Models;
using PickTV.Core.Services;
using PickTV.WinUI.Services;

namespace PickTV.WinUI.ViewModels;

public partial class VodHomeViewModel : ObservableObject
{
    private readonly IVodRepository _vodRepository;
    private readonly IDatabaseService _databaseService;
    private readonly INavigationService _navigationService;
    private readonly ISourceSelectionService _sourceSelection;
    private readonly ISourceLoader _sourceLoader;

    /// <summary>记住上次选中的站点，刷新后尽量保持。</summary>
    private string? _lastSelectedSiteKey;

    [ObservableProperty]
    private string _currentSourceName = string.Empty;

    [ObservableProperty]
    private ObservableCollection<Site> _sites = new();

    [ObservableProperty]
    private Site? _selectedSite;

    [ObservableProperty]
    private ObservableCollection<VodCategory> _categories = new();

    [ObservableProperty]
    private VodCategory? _selectedCategory;

    [ObservableProperty]
    private ObservableCollection<VodItem> _mediaItems = new();

    [ObservableProperty]
    private ObservableCollection<VodItem> _featuredItems = new();

    [ObservableProperty]
    private ObservableCollection<VodItem> _recentItems = new();

    [ObservableProperty]
    private bool _isLoading;

    [ObservableProperty]
    private string? _errorMessage;

    [ObservableProperty]
    private int _currentPage = 1;

    [ObservableProperty]
    private ObservableCollection<int> _skeletonItems = new(Enumerable.Range(0, 6));

    [ObservableProperty]
    private string _searchQuery = string.Empty;

    [ObservableProperty]
    private ObservableCollection<string> _searchSuggestions = new();

    [ObservableProperty]
    private bool _isSearching;

    private readonly DetailPreloader _detailPreloader;

    public VodHomeViewModel(
        IVodRepository vodRepository,
        IDatabaseService databaseService,
        INavigationService navigationService,
        ISourceSelectionService sourceSelection,
        ISourceLoader sourceLoader,
        DetailPreloader detailPreloader)
    {
        _vodRepository = vodRepository;
        _databaseService = databaseService;
        _navigationService = navigationService;
        _sourceSelection = sourceSelection;
        _sourceLoader = sourceLoader;
        _detailPreloader = detailPreloader;
    }

    public async Task InitializeAsync()
    {
        System.Diagnostics.Debug.WriteLine("[VodHomeViewModel] InitializeAsync 开始");
        try
        {
            IsLoading = true;
            ErrorMessage = null;

            // 只加载「当前订阅源」的站点：多个源（一个 Node 源就有近百个站点）拍平后会无法使用。
            var current = await _sourceSelection.GetCurrentSourceAsync();
            if (current == null)
            {
                ErrorMessage = "没有活动的配置源，请先添加配置源";
                return;
            }

            // Node 源 / CatVod(Erxiao) 型 JSON 源都不像普通 JSON 源那样即取即用：先拉起宿主/引擎
            // 并刷新站点，再进入首页，否则首次目录请求撞上冷启动失败，只能手动“重试”。
            // EnsureSourceReadyAsync 对不需要预热的源会直接返回。
            try
            {
                await _sourceLoader.EnsureSourceReadyAsync(current);
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine($"[VodHomeViewModel] 源预热失败: {ex.Message}");
            }

            // 重新读取，拿到刷新后的 ConfigJson / 名称。
            current = await _sourceSelection.GetCurrentSourceAsync() ?? current;

            var sites = await _sourceSelection.GetCurrentSitesAsync();
            System.Diagnostics.Debug.WriteLine($"[VodHomeViewModel] 当前源={current.Name}, 站点数={sites.Count}");

            Sites.Clear();
            foreach (var site in sites)
            {
                Sites.Add(site);
            }

            CurrentSourceName = current.Name;

            if (Sites.Count > 0)
            {
                SelectedSite = Sites.FirstOrDefault(site => site.Key == _lastSelectedSiteKey) ?? Sites[0];
            }
            else
            {
                ErrorMessage = "配置源中没有可用的站点";
            }
        }
        catch (Exception ex)
        {
            ErrorMessage = $"初始化失败：{ex.Message}";
            System.Diagnostics.Debug.WriteLine($"[VodHomeViewModel] 异常: {ex}");
        }
        finally
        {
            IsLoading = false;
            System.Diagnostics.Debug.WriteLine("[VodHomeViewModel] InitializeAsync 结束");
        }
    }

    partial void OnSelectedSiteChanged(Site? value)
    {
        if (value != null)
        {
            _lastSelectedSiteKey = value.Key;
            _ = LoadHomeCatalogAsync();
        }
    }

    [RelayCommand]
    private async Task LoadHomeCatalogAsync()
    {
        if (SelectedSite == null)
            return;

        try
        {
            IsLoading = true;
            ErrorMessage = null;
            CurrentPage = 1;

            VodCatalogPage catalog;
            if (IsNodeSite(SelectedSite))
            {
                // Node 源冷启动（下载脚本 / 拉起 node.exe / 首个管网请求）比 JSON 源慢得多；
                // 多给几次自动重试，别让用户手动点“重试”。
                int[] delays = { 600, 1500, 3000 };
                catalog = null!;
                for (var attempt = 0; ; attempt++)
                {
                    try
                    {
                        catalog = await _vodRepository.GetHomeCatalogAsync(SelectedSite, CurrentPage);
                        break;
                    }
                    catch (Exception) when (attempt < delays.Length)
                    {
                        await Task.Delay(delays[attempt]);
                    }
                }
            }
            else
            {
                catalog = await _vodRepository.GetHomeCatalogAsync(SelectedSite, CurrentPage);
            }

            // 有些站点（如「短剧|星芽」）的 home/homeVod 只返回分类、不返回影片，首页会整页空白，
            // 用户以为“打不开该站点的视频”。无影片时自动加载第一个分类，保证首页有内容可点。
            if (catalog.Items.Count == 0 && catalog.Categories.Count > 0)
            {
                var firstCategory = catalog.Categories.FirstOrDefault(c => !string.IsNullOrEmpty(c.Id));
                if (firstCategory != null)
                {
                    try
                    {
                        var categoryCatalog = await _vodRepository.GetCategoryAsync(
                            SelectedSite,
                            firstCategory.Id,
                            1);
                        if (categoryCatalog.Items.Count > 0)
                        {
                            catalog = new VodCatalogPage
                            {
                                Items = categoryCatalog.Items,
                                Categories = catalog.Categories,
                                Page = categoryCatalog.Page,
                                PageCount = categoryCatalog.PageCount,
                                TotalCount = categoryCatalog.TotalCount,
                                Limit = categoryCatalog.Limit,
                                Total = categoryCatalog.Total
                            };
                            SelectedCategory = firstCategory;
                        }
                    }
                    catch (Exception ex)
                    {
                        System.Diagnostics.Debug.WriteLine($"首页兜底加载第一个分类失败: {ex.Message}");
                    }
                }
            }

            ApplyCatalog(catalog);
        }
        catch (Exception ex)
        {
            ErrorMessage = $"加载失败：{ex.Message}";
            System.Diagnostics.Debug.WriteLine($"LoadHomeCatalogAsync error: {ex}");
        }
        finally
        {
            IsLoading = false;
        }
    }

    /// <summary>把首页目录结果投影到可绑定的集合（分类 / 影片 / 轮播 / 最近更新）。</summary>
    private void ApplyCatalog(VodCatalogPage catalog)
    {
        Categories.Clear();
        foreach (var cat in catalog.Categories)
        {
            Categories.Add(cat);
        }

        MediaItems.Clear();
        foreach (var item in catalog.Items)
        {
            MediaItems.Add(item);
        }

        // 加载推荐内容（取前5个作为轮播）
        FeaturedItems.Clear();
        var featuredCount = Math.Min(5, catalog.Items.Count);
        for (int i = 0; i < featuredCount; i++)
        {
            FeaturedItems.Add(catalog.Items[i]);
        }

        // 加载最近更新（取6-15个）
        RecentItems.Clear();
        var recentStart = Math.Min(5, catalog.Items.Count);
        var recentEnd = Math.Min(15, catalog.Items.Count);
        for (int i = recentStart; i < recentEnd; i++)
        {
            RecentItems.Add(catalog.Items[i]);
        }

        if (Categories.Count == 0 && MediaItems.Count > 0)
        {
            Categories.Add(new VodCategory { Id = "", Name = "全部" });
        }
    }

    private static bool IsNodeSite(Site? site) =>
        site?.Api?.StartsWith("node://", StringComparison.OrdinalIgnoreCase) == true;

    [RelayCommand]
    private async Task SelectCategoryAsync(VodCategory category)
    {
        if (SelectedSite == null || category == null)
            return;

        SelectedCategory = category;

        try
        {
            IsLoading = true;
            ErrorMessage = null;
            CurrentPage = 1;

            if (string.IsNullOrEmpty(category.Id))
            {
                await LoadHomeCatalogAsync();
                return;
            }

            var catalog = await _vodRepository.GetCategoryAsync(
                SelectedSite,
                category.Id,
                CurrentPage);

            MediaItems.Clear();
            foreach (var item in catalog.Items)
            {
                MediaItems.Add(item);
            }
        }
        catch (Exception ex)
        {
            ErrorMessage = $"加载分类失败：{ex.Message}";
            System.Diagnostics.Debug.WriteLine($"SelectCategoryAsync error: {ex}");
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private async Task LoadMoreAsync()
    {
        if (SelectedSite == null || IsLoading)
            return;

        try
        {
            IsLoading = true;
            CurrentPage++;

            VodCatalogPage catalog;

            if (SelectedCategory != null && !string.IsNullOrEmpty(SelectedCategory.Id))
            {
                catalog = await _vodRepository.GetCategoryAsync(
                    SelectedSite,
                    SelectedCategory.Id,
                    CurrentPage);
            }
            else
            {
                catalog = await _vodRepository.GetHomeCatalogAsync(SelectedSite, CurrentPage);
            }

            foreach (var item in catalog.Items)
            {
                MediaItems.Add(item);
            }
        }
        catch (Exception ex)
        {
            ErrorMessage = $"加载更多失败：{ex.Message}";
            CurrentPage--;
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private void NavigateToDetail(VodItem item)
    {
        if (SelectedSite == null || item == null)
            return;

        // 列表点击即预热详情与待看集（对齐安卓 DetailPreloader.preloadAtTap）。
        _detailPreloader.PreloadAtTap(SelectedSite, item.Id);

        var parameter = new Dictionary<string, object>
        {
            ["Site"] = SelectedSite,
            ["Item"] = item
        };

        _navigationService.NavigateTo(typeof(Views.VodDetailPage), parameter);
    }

    [RelayCommand]
    private async Task RefreshAsync()
    {
        await LoadHomeCatalogAsync();
    }

    [RelayCommand]
    private async Task SearchAsync()
    {
        if (SelectedSite == null || string.IsNullOrWhiteSpace(SearchQuery))
            return;

        try
        {
            IsSearching = true;
            IsLoading = true;
            ErrorMessage = null;

            var results = await _vodRepository.SearchSiteAsync(SelectedSite, SearchQuery);

            MediaItems.Clear();
            foreach (var item in results)
            {
                MediaItems.Add(item);
            }

            // Add to search history
            if (!SearchSuggestions.Contains(SearchQuery))
            {
                SearchSuggestions.Insert(0, SearchQuery);
                if (SearchSuggestions.Count > 10)
                {
                    SearchSuggestions.RemoveAt(SearchSuggestions.Count - 1);
                }
            }
        }
        catch (Exception ex)
        {
            ErrorMessage = $"搜索失败：{ex.Message}";
        }
        finally
        {
            IsSearching = false;
            IsLoading = false;
        }
    }

    [RelayCommand]
    private void ClearSearch()
    {
        SearchQuery = string.Empty;
        IsSearching = false;
        _ = LoadHomeCatalogAsync();
    }
}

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

/// <summary>
/// 分类页层级路径中的一项（分类根节点或下钻的目录项）。
/// </summary>
public sealed class CategoryCrumb
{
    public string Id { get; set; } = string.Empty;

    public string Name { get; set; } = string.Empty;
}

public partial class CategoryViewModel : ObservableObject
{
    private readonly IVodRepository _vodRepository;
    private readonly IDatabaseService _databaseService;
    private readonly INavigationService _navigationService;
    private readonly ISourceSelectionService _sourceSelection;

    /// <summary>当前分类/目录的 extend（CatVod filters 选择值），key → value。</summary>
    private readonly Dictionary<string, string> _extend = new();

    /// <summary>各分类的筛选定义缓存：type_id → filters。</summary>
    private readonly Dictionary<string, List<VodFilter>> _filtersByCategory = new();

    /// <summary>下钻路径，[0] 为当前选中的一级分类，末尾为当前目录。</summary>
    private readonly List<CategoryCrumb> _path = new();

    /// <summary>加载序号，用于丢弃被更新请求取代的过期结果。</summary>
    private int _loadToken;

    [ObservableProperty]
    private ObservableCollection<Site> _sites = new();

    [ObservableProperty]
    private Site? _selectedSite;

    [ObservableProperty]
    private ObservableCollection<VodCategory> _categories = new();

    [ObservableProperty]
    private ObservableCollection<VodItem> _vodItems = new();

    [ObservableProperty]
    private VodCategory? _selectedCategory;

    [ObservableProperty]
    private bool _isLoading;

    [ObservableProperty]
    private bool _isLoadingVods;

    [ObservableProperty]
    private string? _errorMessage;

    [ObservableProperty]
    private int _currentPage = 1;

    [ObservableProperty]
    private bool _hasMorePages = true;

    /// <summary>当前分类的筛选项（首页/分类响应里的 filters）。</summary>
    [ObservableProperty]
    private ObservableCollection<VodFilter> _activeFilters = new();

    /// <summary>下钻面包屑。</summary>
    [ObservableProperty]
    private ObservableCollection<CategoryCrumb> _breadcrumbs = new();

    /// <summary>是否处于子目录（可返回上一级）。</summary>
    [ObservableProperty]
    private bool _canGoBack;

    /// <summary>系统提示（如"该分类没有更多数据"）。</summary>
    [ObservableProperty]
    private string? _statusMessage;

    /// <summary>
    /// 筛选栏 / 面包屑这类由 code-behind 生成的 UI 需要重建时触发。
    /// </summary>
    public event EventHandler? UiChromeChanged;

    private readonly DetailPreloader _detailPreloader;

    public CategoryViewModel(
        IVodRepository vodRepository,
        IDatabaseService databaseService,
        INavigationService navigationService,
        ISourceSelectionService sourceSelection,
        DetailPreloader detailPreloader)
    {
        _vodRepository = vodRepository;
        _databaseService = databaseService;
        _navigationService = navigationService;
        _sourceSelection = sourceSelection;
        _detailPreloader = detailPreloader;
    }

    partial void OnSelectedSiteChanged(Site? value)
    {
        if (value != null)
        {
            _ = LoadCategoriesAsync();
        }
    }

    partial void OnSelectedCategoryChanged(VodCategory? value)
    {
        if (value == null)
        {
            return;
        }

        // 切换一级分类：重置下钻路径与筛选条件
        _path.Clear();
        _path.Add(new CategoryCrumb { Id = value.Id, Name = value.Name });
        _extend.Clear();
        CurrentPage = 1;
        SyncBreadcrumbs();
        _ = LoadVodsByCategoryAsync();
    }

    public async Task InitializeAsync()
    {
        try
        {
            IsLoading = true;
            ErrorMessage = null;

            // 与首页一致：只展示「当前订阅源」的站点
            var current = await _sourceSelection.GetCurrentSourceAsync();
            if (current == null)
            {
                ErrorMessage = "没有活动的配置源";
                return;
            }

            var sites = await _sourceSelection.GetCurrentSitesAsync();
            Sites.Clear();
            foreach (var site in sites)
            {
                Sites.Add(site);
            }

            if (Sites.Count > 0)
            {
                SelectedSite = Sites[0];
            }
            else
            {
                ErrorMessage = "配置源中没有可用的站点";
            }
        }
        catch (Exception ex)
        {
            ErrorMessage = $"初始化失败: {ex.Message}";
        }
        finally
        {
            IsLoading = false;
        }
    }

    private async Task LoadCategoriesAsync()
    {
        if (SelectedSite == null)
            return;

        try
        {
            IsLoading = true;
            ErrorMessage = null;

            var catalog = await _vodRepository.GetHomeCatalogAsync(SelectedSite, 1);

            // 首页响应里通常带有全部分类的 filters，先缓存起来，切换分类时即可立即显示筛选栏
            _filtersByCategory.Clear();
            foreach (var pair in catalog.Filters)
            {
                _filtersByCategory[pair.Key] = pair.Value;
            }

            Categories.Clear();
            VodItems.Clear();
            _path.Clear();
            Breadcrumbs.Clear();
            CanGoBack = false;
            ActiveFilters.Clear();
            _extend.Clear();

            foreach (var category in catalog.Categories)
            {
                Categories.Add(category);
            }

            if (Categories.Count == 0)
            {
                ErrorMessage = "该站点暂无分类信息";
            }
            else
            {
                SelectedCategory = Categories[0];
                // SelectedCategory 与当前值相同时不会触发 OnSelectedCategoryChanged，
                // 这里兜底保证首屏一定会加载内容。
                if (_path.Count == 0)
                {
                    _path.Add(new CategoryCrumb { Id = Categories[0].Id, Name = Categories[0].Name });
                    SyncBreadcrumbs();
                    await LoadVodsByCategoryAsync();
                }
            }
        }
        catch (Exception ex)
        {
            ErrorMessage = $"加载分类失败: {ex.Message}";
        }
        finally
        {
            IsLoading = false;
        }
    }

    private string? CurrentCategoryId => _path.Count > 0 ? _path[^1].Id : SelectedCategory?.Id;

    private async Task LoadVodsByCategoryAsync()
    {
        var categoryId = CurrentCategoryId;
        if (SelectedSite == null || string.IsNullOrEmpty(categoryId))
            return;

        var token = ++_loadToken;

        try
        {
            IsLoadingVods = true;
            ErrorMessage = null;
            StatusMessage = null;

            var result = await _vodRepository.GetCategoryAsync(
                SelectedSite,
                categoryId,
                CurrentPage,
                _extend);

            if (token != _loadToken)
            {
                // 已被更新的请求取代，丢弃过期结果
                return;
            }

            if (CurrentPage == 1)
            {
                VodItems.Clear();
            }

            foreach (var vod in result.Items)
            {
                VodItems.Add(vod);
            }

            HasMorePages = CurrentPage < result.PageCount;

            // 分类响应里可能带回该分类最新的 filters，覆盖首页缓存
            if (result.Filters.TryGetValue(categoryId, out var fresh) && fresh.Count > 0)
            {
                _filtersByCategory[categoryId] = fresh;
            }

            UpdateActiveFilters(categoryId);

            if (VodItems.Count == 0 && !HasMorePages)
            {
                StatusMessage = "该分类下暂无可播放的内容";
            }
        }
        catch (Exception ex)
        {
            if (token == _loadToken)
            {
                ErrorMessage = $"加载内容失败: {ex.Message}";
            }
        }
        finally
        {
            if (token == _loadToken)
            {
                IsLoadingVods = false;
            }
        }
    }

    private void UpdateActiveFilters(string categoryId)
    {
        ActiveFilters.Clear();

        if (_filtersByCategory.TryGetValue(categoryId, out var filters) && filters != null)
        {
            foreach (var filter in filters)
            {
                if (!_extend.ContainsKey(filter.Key))
                {
                    _extend[filter.Key] = filter.Init ?? string.Empty;
                }

                ActiveFilters.Add(filter);
            }
        }

        RaiseUiChromeChanged();
    }

    /// <summary>读取某筛选键当前选择值（供 code-behind 恢复 ComboBox 选中项）。</summary>
    public string GetFilterValue(string key)
    {
        return _extend.TryGetValue(key, out var value) ? value : string.Empty;
    }

    /// <summary>
    /// 用户切换某个筛选项：写入 extend、回到第 1 页并重新加载。
    /// </summary>
    public void SetFilterValue(string key, string? value)
    {
        if (string.IsNullOrEmpty(key))
        {
            return;
        }

        _extend[key] = value ?? string.Empty;
        CurrentPage = 1;
        _ = LoadVodsByCategoryAsync();
    }

    private void SyncBreadcrumbs()
    {
        Breadcrumbs.Clear();
        foreach (var crumb in _path)
        {
            Breadcrumbs.Add(crumb);
        }

        CanGoBack = _path.Count > 1;
        RaiseUiChromeChanged();
    }

    private void RaiseUiChromeChanged() => UiChromeChanged?.Invoke(this, EventArgs.Empty);

    [RelayCommand]
    private async Task RefreshAsync()
    {
        CurrentPage = 1;
        await LoadVodsByCategoryAsync();
    }

    [RelayCommand]
    private async Task LoadMoreAsync()
    {
        if (!HasMorePages || IsLoadingVods)
            return;

        CurrentPage++;
        await LoadVodsByCategoryAsync();
    }

    /// <summary>点击目录项（vod_tag = folder/action）时下钻。</summary>
    [RelayCommand]
    private async Task OpenFolderAsync(VodItem? item)
    {
        if (item == null || !item.IsFolder)
        {
            return;
        }

        _path.Add(new CategoryCrumb
        {
            Id = item.Id,
            Name = string.IsNullOrWhiteSpace(item.Name) ? "子分类" : item.Name
        });

        _extend.Clear();
        CurrentPage = 1;
        SyncBreadcrumbs();
        await LoadVodsByCategoryAsync();
    }

    /// <summary>返回上一级目录。</summary>
    [RelayCommand]
    private async Task GoBackAsync()
    {
        if (_path.Count <= 1)
        {
            return;
        }

        _path.RemoveAt(_path.Count - 1);
        _extend.Clear();
        CurrentPage = 1;
        SyncBreadcrumbs();
        await LoadVodsByCategoryAsync();
    }

    /// <summary>点面包屑直接跳到某一级。</summary>
    [RelayCommand]
    private async Task GoToCrumbAsync(CategoryCrumb? crumb)
    {
        if (crumb == null)
        {
            return;
        }

        var index = _path.FindIndex(c => c.Id == crumb.Id && c.Name == crumb.Name);
        if (index < 0 || index == _path.Count - 1)
        {
            return;
        }

        _path.RemoveRange(index + 1, _path.Count - index - 1);
        _extend.Clear();
        CurrentPage = 1;
        SyncBreadcrumbs();
        await LoadVodsByCategoryAsync();
    }

    [RelayCommand]
    private void NavigateToDetail(VodItem vodItem)
    {
        if (vodItem == null || SelectedSite == null)
            return;

        // 列表点击即预热详情与待看集（对齐安卓 DetailPreloader.preloadAtTap）。
        _detailPreloader.PreloadAtTap(SelectedSite, vodItem.Id);

        // 之前这里用 App.Current.MainWindow.Content as Frame —— MainWindow.Content 是根 Grid，
        // 转换结果恒为 null，导致点击影片没有任何反应。
        var parameter = new Dictionary<string, object>
        {
            ["Site"] = SelectedSite,
            ["Item"] = vodItem
        };

        _navigationService.NavigateTo(typeof(Views.VodDetailPage), parameter);
    }
}

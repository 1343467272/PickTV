using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using PickTV.Core.Models;
using PickTV.Core.Services;

namespace PickTV.WinUI.ViewModels;

/// <summary>换源搜索结果里的一项：某个站点上搜到的同一部影片。</summary>
public sealed class SourceSwitchItem
{
    public required Site Site { get; init; }

    public required VodItem Item { get; init; }

    /// <summary>是否就是当前正在播放的站点+影片。</summary>
    public bool IsCurrent { get; init; }

    public string Title => string.IsNullOrWhiteSpace(Item.Name) ? Item.Id : Item.Name;

    public string SiteName => Site.Name;

    public string Badge => IsCurrent ? "当前" : string.Empty;
}

/// <summary>
/// 播放器「换源」面板：按当前片名在当前订阅源的各站点里聚合搜索，
/// 列出可切换的站点/影片（对齐 TVBox 的换源）。只负责搜索与呈现，真正的切换由播放页执行。
/// </summary>
public partial class SourceSwitchViewModel : ObservableObject
{
    private static readonly Regex NonWord = new("[\\s\\p{P}\\p{S}]+", RegexOptions.Compiled);

    private readonly IVodRepository _repository;
    private readonly ISourceSelectionService _sourceSelection;
    private CancellationTokenSource? _cts;
    private Site? _currentSite;

    public SourceSwitchViewModel(IVodRepository repository, ISourceSelectionService sourceSelection)
    {
        _repository = repository;
        _sourceSelection = sourceSelection;
    }

    public ObservableCollection<SourceSwitchItem> Results { get; } = new();

    [ObservableProperty]
    private string _keyword = string.Empty;

    [ObservableProperty]
    private bool _isSearching;

    [ObservableProperty]
    private string _statusText = "输入片名后开始搜索其它站点";

    [ObservableProperty]
    private string _errorText = string.Empty;

    private string? _currentItemId;

    /// <summary>打开面板时调用：带入当前片名、当前站点与影片 Id（用于标记「当前」项）。</summary>
    public void Configure(string? keyword, Site? currentSite, string? currentItemId)
    {
        _currentSite = currentSite;
        _currentItemId = currentItemId;
        Keyword = keyword ?? string.Empty;
    }

    [RelayCommand]
    private async Task SearchAsync()
    {
        var keyword = (Keyword ?? string.Empty).Trim();
        if (string.IsNullOrEmpty(keyword))
        {
            StatusText = "请输入片名";
            return;
        }

        _cts?.Cancel();
        _cts?.Dispose();
        _cts = new CancellationTokenSource();
        var token = _cts.Token;

        IsSearching = true;
        ErrorText = string.Empty;
        Results.Clear();
        StatusText = "正在搜索其它站点…";

        try
        {
            var sites = (await _sourceSelection.GetCurrentSitesAsync())
                .Where(site => site.Searchable > 0 && site.Hide == 0)
                .ToList();

            if (sites.Count == 0)
            {
                StatusText = "当前订阅源没有可搜索的站点";
                return;
            }

            // 同分类（站点名前缀，如「短剧」）与快速搜索站点优先，先出结果。
            var ordered = sites
                .OrderByDescending(site => SiteCategoryScore(site, _currentSite))
                .ThenByDescending(site => site.QuickSearch == 1)
                .ToList();

            var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            var count = 0;

            foreach (var batch in ordered.Chunk(6))
            {
                if (token.IsCancellationRequested)
                {
                    break;
                }

                var tasks = batch.Select(site => SearchSiteAsync(site, keyword, token)).ToList();
                var batchHits = await Task.WhenAll(tasks);
                if (token.IsCancellationRequested)
                {
                    break;
                }

                foreach (var hit in batchHits.SelectMany(list => list))
                {
                    var key = hit.Site.Key + "|" + hit.Item.Id;
                    if (!seen.Add(key))
                    {
                        continue;
                    }

                    Results.Add(hit);
                    count++;
                    if (count >= 60)
                    {
                        break;
                    }
                }

                StatusText = count == 0 ? "正在搜索其它站点…" : $"已找到 {count} 个片源，继续搜索…";

                if (count >= 60)
                {
                    break;
                }
            }

            StatusText = Results.Count == 0
                ? "没有搜到其它片源，可换个片名再试"
                : $"找到 {Results.Count} 个片源，点击即可切换";
        }
        catch (OperationCanceledException)
        {
            // 面板关闭或重新搜索，忽略。
        }
        catch (Exception ex)
        {
            ErrorText = "搜索失败：" + ex.Message;
            StatusText = string.Empty;
        }
        finally
        {
            IsSearching = false;
        }
    }

    /// <summary>面板关闭时取消在途搜索。</summary>
    public void Cancel()
    {
        try
        {
            _cts?.Cancel();
        }
        catch
        {
            // 忽略。
        }
    }

    private async Task<List<SourceSwitchItem>> SearchSiteAsync(Site site, string keyword, CancellationToken token)
    {
        var hits = new List<SourceSwitchItem>();
        try
        {
            var items = await _repository.SearchSiteAsync(site, keyword);
            foreach (var item in items)
            {
                if (token.IsCancellationRequested)
                {
                    break;
                }

                if (string.IsNullOrWhiteSpace(item.Id) || !IsReasonableMatch(item.Name, keyword))
                {
                    continue;
                }

                hits.Add(new SourceSwitchItem
                {
                    Site = site,
                    Item = item,
                    IsCurrent = IsCurrent(site, item),
                });
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"换源搜索站点 {site.Name} 失败: {ex.Message}");
        }

        return hits;
    }

    private bool IsCurrent(Site site, VodItem item)
        => _currentSite != null
           && string.Equals(site.Key, _currentSite.Key, StringComparison.OrdinalIgnoreCase)
           && string.Equals(item.Id, _currentItemId, StringComparison.OrdinalIgnoreCase);

    /// <summary>聚合搜索排序：站点名包含当前站点分类前缀（如「短剧」）时优先。</summary>
    private static int SiteCategoryScore(Site site, Site? current)
    {
        var category = CategoryPrefix(current?.Name);
        if (string.IsNullOrEmpty(category) || category.Length < 2)
        {
            return 0;
        }

        return (site.Name ?? string.Empty).Contains(category, StringComparison.Ordinal) ? 1 : 0;
    }

    private static string? CategoryPrefix(string? name)
    {
        if (string.IsNullOrWhiteSpace(name))
        {
            return null;
        }

        return name.Split(new[] { '|', '｜', '┃', '/', '，', ',' }, StringSplitOptions.RemoveEmptyEntries)
            .FirstOrDefault()?.Trim();
    }

    /// <summary>去掉空白与标点后比较，用于按片名去重/过滤。</summary>
    private static string Normalize(string? value)
        => string.IsNullOrWhiteSpace(value) ? string.Empty : NonWord.Replace(value, string.Empty);

    public static bool IsReasonableMatch(string? candidate, string keyword)
    {
        var left = Normalize(candidate);
        var right = Normalize(keyword);
        if (left.Length == 0 || right.Length == 0)
        {
            return false;
        }

        return left.Contains(right, StringComparison.Ordinal) || right.Contains(left, StringComparison.Ordinal);
    }
}

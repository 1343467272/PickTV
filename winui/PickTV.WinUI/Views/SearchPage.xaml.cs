using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using PickTV.Core.Models;
using PickTV.WinUI.ViewModels;
using System;
using System.Collections.Specialized;
using System.Linq;
using System.Threading.Tasks;

namespace PickTV.WinUI.Views;

public sealed partial class SearchPage : Page
{
    public SearchViewModel ViewModel { get; }

    public SearchPage()
    {
        InitializeComponent();

        ViewModel = App.Current.Services.GetService<SearchViewModel>()
            ?? throw new InvalidOperationException("SearchViewModel not found");

        DataContext = ViewModel;

        // 结果按站点流式追加：每个站点返回就立刻生成一组卡片。
        ViewModel.GroupedResults.CollectionChanged += OnGroupedResultsChanged;
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);

        ViewModel.IsActive = true;

        // 必须加载「当前源」的可搜索站点，否则 SelectedSites 为空 → 搜索不会发出任何请求。
        await ViewModel.InitializeAsync();
    }

    protected override void OnNavigatedFrom(NavigationEventArgs e)
    {
        // 搜索可能仍在后台流式进行。离开本页后不再弹完成/失败模态框，
        // 否则弹窗会出现在详情页/播放页并被 mpv 视频窗口盖住，阻断输入。
        ViewModel.IsActive = false;
        base.OnNavigatedFrom(e);
    }

    private void OnGroupedResultsChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        switch (e.Action)
        {
            case NotifyCollectionChangedAction.Add:
                if (e.NewItems != null)
                {
                    foreach (var group in e.NewItems.OfType<SearchResultGroup>())
                    {
                        AppendGroup(group);
                    }
                }
                break;

            case NotifyCollectionChangedAction.Reset:
                ResultsPanel.Children.Clear();
                break;

            default:
                RebuildAllGroups();
                break;
        }
    }

    private void RebuildAllGroups()
    {
        ResultsPanel.Children.Clear();
        foreach (var group in ViewModel.GroupedResults)
        {
            AppendGroup(group);
        }
    }

    private void AppendGroup(SearchResultGroup group)
    {
        var header = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = 8,
            VerticalAlignment = VerticalAlignment.Center
        };

        header.Children.Add(new TextBlock
        {
            Text = group.SiteName,
            Style = (Microsoft.UI.Xaml.Style)Application.Current.Resources["SubtitleTextBlockStyle"]
        });

        header.Children.Add(new TextBlock
        {
            Text = $"({group.Items.Count})",
            Opacity = 0.6,
            VerticalAlignment = VerticalAlignment.Center
        });

        ResultsPanel.Children.Add(header);

        var grid = new GridView
        {
            ItemsSource = group.Items,
            SelectionMode = ListViewSelectionMode.None,
            IsItemClickEnabled = true,
            ItemTemplate = (DataTemplate)Resources["VodResultCard"]
        };

        grid.ItemClick += OnItemClick;
        ResultsPanel.Children.Add(grid);

        // 边搜边显示
        EmptyState.Visibility = Visibility.Collapsed;
        ResultsScroll.Visibility = Visibility.Visible;
    }

    private async void OnSearchSubmitted(AutoSuggestBox sender, AutoSuggestBoxQuerySubmittedEventArgs args)
    {
        await RunSearchAsync(args.QueryText);
    }

    private async void OnSearchButtonClick(object sender, RoutedEventArgs e)
    {
        await RunSearchAsync(SearchBox.Text);
    }

    private async Task RunSearchAsync(string? query)
    {
        if (string.IsNullOrWhiteSpace(query))
            return;

        ViewModel.SearchKeyword = query;

        ShowLoading();
        await ViewModel.SearchCommand.ExecuteAsync(null);
        ShowResults();
    }

    private void OnSearchTextChanged(AutoSuggestBox sender, AutoSuggestBoxTextChangedEventArgs args)
    {
        if (args.Reason == AutoSuggestionBoxTextChangeReason.UserInput)
        {
            if (string.IsNullOrWhiteSpace(sender.Text))
            {
                ViewModel.ClearSearchCommand.Execute(null);
                ShowEmpty();
            }
        }
    }

    private void OnItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is VodItem item)
        {
            // 结果已带所属站点，直接打开详情页（此前只传匿名对象/MainWindow.Content，点击无反应）。
            ViewModel.NavigateToDetailCommand.Execute(item);
        }
    }

    private void ShowLoading()
    {
        EmptyState.Visibility = Visibility.Collapsed;
        ResultsScroll.Visibility = Visibility.Collapsed;
        ResultsPanel.Children.Clear();
        LoadingRing.IsActive = true;
        LoadingRing.Visibility = Visibility.Visible;
    }

    private void ShowResults()
    {
        LoadingRing.IsActive = false;
        LoadingRing.Visibility = Visibility.Collapsed;

        if (ViewModel.TotalResults > 0)
        {
            EmptyState.Visibility = Visibility.Collapsed;
            ResultsScroll.Visibility = Visibility.Visible;
        }
        else
        {
            EmptyText.Text = "未找到相关内容";
            EmptyState.Visibility = Visibility.Visible;
            ResultsScroll.Visibility = Visibility.Collapsed;
        }
    }

    private void ShowEmpty()
    {
        LoadingRing.IsActive = false;
        LoadingRing.Visibility = Visibility.Collapsed;
        ResultsScroll.Visibility = Visibility.Collapsed;
        ResultsPanel.Children.Clear();
        EmptyText.Text = "输入关键词开始搜索";
        EmptyState.Visibility = Visibility.Visible;
    }
}

using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using PickTV.Core.Services;
using PickTV.WinUI.Services;
using PickTV.WinUI.ViewModels;
using System;
using System.Collections.Generic;

namespace PickTV.WinUI.Views;

public sealed partial class HistoryPage : Page
{
    public HistoryViewModel ViewModel { get; }

    public HistoryPage()
    {
        InitializeComponent();

        ViewModel = App.Current.Services.GetService<HistoryViewModel>()
            ?? throw new InvalidOperationException("HistoryViewModel not found");

        DataContext = ViewModel;
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);

        ShowLoading();
        await ViewModel.LoadHistoryCommand.ExecuteAsync(null);
        UpdateUI();
    }

    protected override void OnNavigatingFrom(NavigatingCancelEventArgs e)
    {
        // 离开历史页时作废在途预加载，避免后台继续占用蜘蛛宿主。
        ViewModel.CancelPreloads();
        base.OnNavigatingFrom(e);
    }

    private async void OnClearHistoryClick(object sender, RoutedEventArgs e)
    {
        var dialog = new ContentDialog
        {
            Title = "清空历史",
            Content = "确定要清空当前片源的所有观看历史吗？此操作不可恢复。\n（不同片源的历史相互独立）",
            PrimaryButtonText = "确定",
            CloseButtonText = "取消",
            XamlRoot = Content.XamlRoot
        };

        var result = await DialogGate.ShowAsync(dialog);
        if (result == ContentDialogResult.Primary)
        {
            await ViewModel.ClearHistoryCommand.ExecuteAsync(null);
            UpdateUI();
        }
    }

    private async void OnItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is HistoryEntry entry)
        {
            await ViewModel.ResumeCommand.ExecuteAsync(entry);
        }
    }

    private async void OnResumeClick(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement element && element.Tag is HistoryEntry entry)
        {
            await ViewModel.ResumeCommand.ExecuteAsync(entry);
        }
    }

    private async void OnRemoveClick(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement element && element.Tag is HistoryEntry entry)
        {
            await ViewModel.RemoveHistoryCommand.ExecuteAsync(entry);
            UpdateUI();
        }
    }

    private void ShowLoading()
    {
        EmptyState.Visibility = Visibility.Collapsed;
        HistoryList.Visibility = Visibility.Collapsed;
        LoadingRing.IsActive = true;
        LoadingRing.Visibility = Visibility.Visible;
    }

    private void UpdateUI()
    {
        LoadingRing.IsActive = false;
        LoadingRing.Visibility = Visibility.Collapsed;

        if (ViewModel.IsEmpty)
        {
            EmptyState.Visibility = Visibility.Visible;
            HistoryList.Visibility = Visibility.Collapsed;
        }
        else
        {
            EmptyState.Visibility = Visibility.Collapsed;
            HistoryList.Visibility = Visibility.Visible;
        }
    }
}

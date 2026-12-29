using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using PickTV.WinUI.ViewModels;
using System;

namespace PickTV.WinUI.Views;

public sealed partial class FavoritesPage : Page
{
    public FavoritesViewModel ViewModel { get; }

    public FavoritesPage()
    {
        InitializeComponent();

        ViewModel = App.Current.Services.GetService<FavoritesViewModel>()
            ?? throw new InvalidOperationException("FavoritesViewModel not found");

        DataContext = ViewModel;
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);

        ShowLoading();
        await ViewModel.LoadFavoritesCommand.ExecuteAsync(null);
        UpdateUI();
    }

    private void OnItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is PickTV.Core.Models.Favorite favorite && favorite.MediaItem != null)
        {
            // 导航到播放器页面
            Frame.Navigate(typeof(PlayerPage), favorite.MediaItem);
        }
    }

    private async void OnRemoveFavoriteClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button button && button.Tag is PickTV.Core.Models.Favorite favorite)
        {
            await ViewModel.RemoveFavoriteCommand.ExecuteAsync(favorite);
            UpdateUI();
        }
    }

    private void ShowLoading()
    {
        EmptyState.Visibility = Visibility.Collapsed;
        FavoritesList.Visibility = Visibility.Collapsed;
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
            FavoritesList.Visibility = Visibility.Collapsed;
        }
        else
        {
            EmptyState.Visibility = Visibility.Collapsed;
            FavoritesList.Visibility = Visibility.Visible;
        }
    }
}

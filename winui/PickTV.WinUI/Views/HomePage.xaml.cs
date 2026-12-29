using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Navigation;
using PickTV.Core.Models;
using PickTV.WinUI.ViewModels;
using System;

namespace PickTV.WinUI.Views;

public sealed partial class HomePage : Page
{
    public VodHomeViewModel ViewModel { get; }

    private readonly DispatcherTimer _heroTimer = new() { Interval = TimeSpan.FromSeconds(5) };
    private int _currentHeroIndex;

    public HomePage()
    {
        this.InitializeComponent();
        ViewModel = App.Current.Services.GetRequiredService<VodHomeViewModel>();

        _heroTimer.Tick += (_, _) => NextBanner();
        ViewModel.FeaturedItems.CollectionChanged += (_, _) => ResetHero();
        Loaded += (_, _) => ResetHero();
        Unloaded += (_, _) => _heroTimer.Stop();
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        await ViewModel.InitializeAsync();
    }

    /// <summary>FeaturedItems 变化后从头开始展示并重启自动轮播。</summary>
    private void ResetHero()
    {
        if (ViewModel.FeaturedItems.Count == 0)
        {
            _heroTimer.Stop();
            BannerContainer.Visibility = Visibility.Collapsed;
            return;
        }

        BannerContainer.Visibility = Visibility.Visible;
        _currentHeroIndex = 0;
        DisplayHeroItem(0, isNext: true);
        _heroTimer.Stop();
        _heroTimer.Start();
    }

    private void DisplayHeroItem(int index, bool isNext)
    {
        var items = ViewModel.FeaturedItems;
        if (items.Count == 0 || index < 0 || index >= items.Count)
        {
            return;
        }

        var item = items[index];
        HeroTitle.Text = item.Name;
        HeroSubText.Text = string.IsNullOrEmpty(item.Remarks)
            ? (item.Content ?? string.Empty)
            : item.Remarks;

        if (!string.IsNullOrEmpty(item.Picture))
        {
            try
            {
                var source = new BitmapImage(new Uri(item.Picture));
                HeroBgImage.Source = source;
                HeroPosterImage.Source = source;
            }
            catch
            {
                // 海报 URL 非法时保留上一张。
            }
        }

        if (!string.IsNullOrEmpty(item.Remarks))
        {
            HeroBadgeText.Text = item.Remarks;
            HeroBadge.Visibility = Visibility.Visible;
        }
        else
        {
            HeroBadge.Visibility = Visibility.Collapsed;
        }

        AnimateBannerTransition(isNext);
    }

    /// <summary>淡入 + 左右滑动，对齐 AinanPlayer 的 AnimateBannerTransition。</summary>
    private void AnimateBannerTransition(bool isNext)
    {
        var storyboard = new Storyboard();

        var fade = new DoubleAnimation
        {
            From = 0.2,
            To = 1.0,
            Duration = TimeSpan.FromMilliseconds(320),
            EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
        };
        Storyboard.SetTarget(fade, HeroContentArea);
        Storyboard.SetTargetProperty(fade, "Opacity");
        storyboard.Children.Add(fade);

        var slide = new DoubleAnimation
        {
            From = isNext ? 40 : -40,
            To = 0,
            Duration = TimeSpan.FromMilliseconds(320),
            EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
        };
        Storyboard.SetTarget(slide, HeroTranslate);
        Storyboard.SetTargetProperty(slide, "X");
        storyboard.Children.Add(slide);

        storyboard.Begin();
    }

    private void NextBanner()
    {
        var count = ViewModel.FeaturedItems.Count;
        if (count == 0)
        {
            return;
        }

        _currentHeroIndex = (_currentHeroIndex + 1) % count;
        DisplayHeroItem(_currentHeroIndex, isNext: true);
        _heroTimer.Stop();
        _heroTimer.Start();
    }

    private void PrevBanner()
    {
        var count = ViewModel.FeaturedItems.Count;
        if (count == 0)
        {
            return;
        }

        _currentHeroIndex = (_currentHeroIndex - 1 + count) % count;
        DisplayHeroItem(_currentHeroIndex, isNext: false);
        _heroTimer.Stop();
        _heroTimer.Start();
    }

    private VodItem? CurrentHeroItem()
    {
        var items = ViewModel.FeaturedItems;
        return _currentHeroIndex >= 0 && _currentHeroIndex < items.Count ? items[_currentHeroIndex] : null;
    }

    private void PrevBanner_Click(object sender, RoutedEventArgs e) => PrevBanner();

    private void NextBanner_Click(object sender, RoutedEventArgs e) => NextBanner();

    private void HeroBg_Tapped(object sender, TappedRoutedEventArgs e)
    {
        var item = CurrentHeroItem();
        if (item != null)
        {
            ViewModel.NavigateToDetailCommand.Execute(item);
        }
    }

    private void HeroPlayBtn_Click(object sender, RoutedEventArgs e)
    {
        var item = CurrentHeroItem();
        if (item != null)
        {
            ViewModel.NavigateToDetailCommand.Execute(item);
        }
    }

    private void HeroDetailBtn_Click(object sender, RoutedEventArgs e)
    {
        var item = CurrentHeroItem();
        if (item != null)
        {
            ViewModel.NavigateToDetailCommand.Execute(item);
        }
    }

    private void MediaItem_Click(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is VodItem item)
        {
            ViewModel.NavigateToDetailCommand.Execute(item);
        }
    }

    private void MediaItem_Tapped(object sender, TappedRoutedEventArgs e)
    {
        if (sender is FrameworkElement element && element.DataContext is VodItem item)
        {
            ViewModel.NavigateToDetailCommand.Execute(item);
        }
    }

    private void QuickFavorites_Click(object sender, RoutedEventArgs e)
    {
        Frame.Navigate(typeof(FavoritesPage));
    }

    private void QuickHistory_Click(object sender, RoutedEventArgs e)
    {
        Frame.Navigate(typeof(HistoryPage));
    }

    private void CategoryCard_Tapped(object sender, TappedRoutedEventArgs e)
    {
        if (sender is FrameworkElement element && element.Tag is string categoryName)
        {
            Frame.Navigate(typeof(CategoryPage), categoryName);
        }
    }
}

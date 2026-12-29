using System;
using System.Diagnostics;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using PickTV.WinUI.Services;
using PickTV.WinUI.Views;

namespace PickTV.WinUI;

public sealed partial class MainWindow : Window
{
    private readonly INavigationService _navigationService;

    // 进入全屏前的导航面板状态，退出全屏时原样恢复。
    // 之前退出时硬编码 PaneDisplayMode=Auto + IsPaneVisible=true，会把用户本已收起的
    // 面板强行展开：布局按「展开」算偏移，面板视觉却仍是收起，AppBar 左侧便出现空白缺口。
    private bool _fullScreenChromeSaved;
    private bool _savedPaneVisible;
    private bool _savedPaneToggleVisible;
    private bool _savedPaneOpen;
    private NavigationViewPaneDisplayMode _savedPaneDisplayMode = NavigationViewPaneDisplayMode.Left;

    public MainWindow(INavigationService navigationService)
    {
        InitializeComponent();

        _navigationService = navigationService;

        // 关键：把内容 Frame 交给导航服务，否则 ViewModel 调用 NavigateTo 会抛
        // "Frame not initialized"（被全局异常处理吞掉，表现为点击影视剧没有任何反应）。
        _navigationService.Frame = ContentFrame;

        ContentFrame.Navigated += OnContentFrameNavigated;

        Title = "PickTV";

        // 设置初始页面
        ContentFrame.Navigate(typeof(HomePage));
        NavView.SelectedItem = NavView.MenuItems[0];
        UpdateBackButton();
    }

    private void OnContentFrameNavigated(object sender, NavigationEventArgs e)
    {
        UpdateBackButton();
    }

    private void OnBackRequested(NavigationView sender, NavigationViewBackRequestedEventArgs args)
    {
        if (ContentFrame.CanGoBack)
        {
            ContentFrame.GoBack();
        }

        UpdateBackButton();
    }

    private void UpdateBackButton()
    {
        NavView.IsBackEnabled = ContentFrame.CanGoBack;
    }

    private void OnNavigationSelectionChanged(NavigationView sender, NavigationViewSelectionChangedEventArgs args)
    {
        if (args.SelectedItemContainer is NavigationViewItem item)
        {
            var tag = item.Tag?.ToString();

            switch (tag)
            {
                case "home":
                    ContentFrame.Navigate(typeof(HomePage));
                    break;
                case "vod":
                    ContentFrame.Navigate(typeof(HomePage));
                    break;
                case "category":
                    ContentFrame.Navigate(typeof(CategoryPage));
                    break;
                case "live":
                    ContentFrame.Navigate(typeof(LivePage));
                    break;
                case "search":
                    ContentFrame.Navigate(typeof(SearchPage));
                    break;
                case "favorites":
                    ContentFrame.Navigate(typeof(FavoritesPage));
                    break;
                case "history":
                    ContentFrame.Navigate(typeof(HistoryPage));
                    break;
                case "local":
                    ContentFrame.Navigate(typeof(LocalPage));
                    break;
                case "sources":
                    ContentFrame.Navigate(typeof(SubscriptionPage));
                    break;
                case "debug":
                    ContentFrame.Navigate(typeof(DebugPage));
                    break;
                case "settings":
                    ContentFrame.Navigate(typeof(SettingsPage));
                    break;
            }

            UpdateBackButton();
        }
    }

        /// <summary>窗口是否处于视频全屏。</summary>
        public bool IsFullScreen =>
            AppWindow is { } window && window.Presenter.Kind == AppWindowPresenterKind.FullScreen;

        /// <summary>全屏状态变化（进入/退出）。</summary>
        public event EventHandler<bool>? FullScreenChanged;

        public void ToggleFullScreen() => SetFullScreen(!IsFullScreen);

        /// <summary>
        /// 视频全屏。对齐 AinanPlayer：进入全屏时隐藏导航面板（PaneDisplayMode=LeftMinimal，
        /// IsPaneVisible/IsPaneToggleButtonVisible=false），退出时恢复；同时切换 AppWindow 的
        /// FullScreen presenter，让视频填满整屏而不是只放大窗口。
        /// </summary>
        public void SetFullScreen(bool isFullScreen)
        {
            try
            {
                if (isFullScreen)
                {
                    if (!_fullScreenChromeSaved)
                    {
                        _savedPaneVisible = NavView.IsPaneVisible;
                        _savedPaneToggleVisible = NavView.IsPaneToggleButtonVisible;
                        _savedPaneOpen = NavView.IsPaneOpen;
                        _savedPaneDisplayMode = NavView.PaneDisplayMode;
                        _fullScreenChromeSaved = true;
                    }

                    NavView.IsPaneVisible = false;
                    NavView.IsPaneToggleButtonVisible = false;
                    NavView.PaneDisplayMode = NavigationViewPaneDisplayMode.LeftMinimal;
                    AppWindow.SetPresenter(AppWindowPresenterKind.FullScreen);
                }
                else
                {
                    // 恢复进入全屏前的状态，而不是一律展开（见字段注释）。
                    if (_fullScreenChromeSaved)
                    {
                        NavView.PaneDisplayMode = _savedPaneDisplayMode;
                        NavView.IsPaneVisible = _savedPaneVisible;
                        NavView.IsPaneToggleButtonVisible = _savedPaneToggleVisible;
                        NavView.IsPaneOpen = _savedPaneOpen;
                        _fullScreenChromeSaved = false;
                    }

                    AppWindow.SetPresenter(AppWindowPresenterKind.Default);
                }

                // presenter 切换会异步改变窗口尺寸；等下一拍强制布局一次，清掉切换期间
                // 残留的旧布局（否则内容区/AppBar 可能停在旧位置留下缺口）。
                NavView.DispatcherQueue.TryEnqueue(() => NavView.UpdateLayout());

                FullScreenChanged?.Invoke(this, isFullScreen);
            }
            catch (Exception ex)
            {
                Debug.WriteLine($"SetFullScreen failed: {ex.Message}");
            }
        }
    }

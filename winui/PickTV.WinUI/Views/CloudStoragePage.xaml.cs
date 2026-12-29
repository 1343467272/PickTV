using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PickTV.Core.Services;
using PickTV.WinUI.Services;
using PickTV.WinUI.ViewModels;
using System;
using System.Linq;

namespace PickTV.WinUI.Views;

public sealed partial class CloudStoragePage : Page
{
    public CloudStorageViewModel ViewModel { get; }

    public CloudStoragePage()
    {
        this.InitializeComponent();

        // 从依赖注入容器获取ViewModel
        ViewModel = App.Current.Services.GetService(typeof(CloudStorageViewModel)) as CloudStorageViewModel
            ?? new CloudStorageViewModel(
                App.Current.Services.GetService(typeof(CloudStorageService)) as CloudStorageService
                ?? throw new InvalidOperationException("CloudStorageService not registered"));

        ViewModel.VideoPlayRequested += OnVideoPlayRequested;
        ViewModel.QualitySelectionRequested += OnQualitySelectionRequested;
    }

    private void OnSearchSubmitted(AutoSuggestBox sender, AutoSuggestBoxQuerySubmittedEventArgs args)
    {
        ViewModel.SearchCommand.Execute(null);
    }

    private void OnFileClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is CloudFile file)
        {
            ViewModel.OpenFileCommand.Execute(file);
        }
    }

    private void OnPlayClick(object sender, RoutedEventArgs e)
    {
        if (sender is MenuFlyoutItem item && item.DataContext is CloudFile file)
        {
            ViewModel.PlayFileCommand.Execute(file);
        }
    }

    private void OnSelectQualityClick(object sender, RoutedEventArgs e)
    {
        if (sender is MenuFlyoutItem item && item.DataContext is CloudFile file)
        {
            ViewModel.ShowQualitySelectionCommand.Execute(file);
        }
    }

    private void OnOpenFolderClick(object sender, RoutedEventArgs e)
    {
        if (sender is MenuFlyoutItem item && item.DataContext is CloudFile file)
        {
            ViewModel.OpenFileCommand.Execute(file);
        }
    }

    private void OnAddAccountClick(object sender, RoutedEventArgs e)
    {
        // Flyout会自动显示
    }

    private async void OnAddAliDriveClick(object sender, RoutedEventArgs e)
    {
        var dialog = new ContentDialog
        {
            Title = "添加阿里云盘账户",
            Content = CreateAliDriveInputPanel(),
            PrimaryButtonText = "添加",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = this.XamlRoot
        };

        var result = await DialogGate.ShowAsync(dialog);
        if (result == ContentDialogResult.Primary)
        {
            var panel = dialog.Content as StackPanel;
            var refreshTokenBox = panel?.Children.OfType<TextBox>().FirstOrDefault();
            if (refreshTokenBox != null && !string.IsNullOrWhiteSpace(refreshTokenBox.Text))
            {
                await ViewModel.AddAliDriveAccountCommand.ExecuteAsync(refreshTokenBox.Text);
            }
        }
    }

    private async void OnAddPan115Click(object sender, RoutedEventArgs e)
    {
        var dialog = new ContentDialog
        {
            Title = "添加115网盘账户",
            Content = CreatePan115InputPanel(),
            PrimaryButtonText = "添加",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = this.XamlRoot
        };

        var result = await DialogGate.ShowAsync(dialog);
        if (result == ContentDialogResult.Primary)
        {
            var panel = dialog.Content as StackPanel;
            var cookieBox = panel?.Children.OfType<TextBox>().FirstOrDefault();
            if (cookieBox != null && !string.IsNullOrWhiteSpace(cookieBox.Text))
            {
                await ViewModel.AddPan115AccountCommand.ExecuteAsync(cookieBox.Text);
            }
        }
    }

    private async void OnAddBaiduNetdiskClick(object sender, RoutedEventArgs e)
    {
        var dialog = new ContentDialog
        {
            Title = "添加百度网盘账户",
            Content = CreateBaiduNetdiskInputPanel(),
            PrimaryButtonText = "添加",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = this.XamlRoot
        };

        var result = await DialogGate.ShowAsync(dialog);
        if (result == ContentDialogResult.Primary)
        {
            var panel = dialog.Content as StackPanel;
            var accessTokenBox = panel?.Children.OfType<TextBox>().FirstOrDefault();
            if (accessTokenBox != null && !string.IsNullOrWhiteSpace(accessTokenBox.Text))
            {
                await ViewModel.AddBaiduNetdiskAccountCommand.ExecuteAsync(accessTokenBox.Text);
            }
        }
    }

    private StackPanel CreateAliDriveInputPanel()
    {
        var panel = new StackPanel { Spacing = 12 };

        panel.Children.Add(new TextBlock
        {
            Text = "请输入阿里云盘的 Refresh Token:",
            TextWrapping = TextWrapping.Wrap
        });

        panel.Children.Add(new TextBox
        {
            PlaceholderText = "refresh_token",
            AcceptsReturn = false
        });

        panel.Children.Add(new HyperlinkButton
        {
            Content = "如何获取 Refresh Token？",
            NavigateUri = new Uri("https://github.com/messense/aliyundrive-webdav#%E8%8E%B7%E5%8F%96-refresh_token")
        });

        return panel;
    }

    private StackPanel CreatePan115InputPanel()
    {
        var panel = new StackPanel { Spacing = 12 };

        panel.Children.Add(new TextBlock
        {
            Text = "请输入115网盘的 Cookie:",
            TextWrapping = TextWrapping.Wrap
        });

        panel.Children.Add(new TextBox
        {
            PlaceholderText = "Cookie",
            AcceptsReturn = true,
            Height = 120
        });

        panel.Children.Add(new TextBlock
        {
            Text = "提示：打开115网盘网页版，登录后在浏览器开发者工具中复制 Cookie",
            FontSize = 12,
            Foreground = (Microsoft.UI.Xaml.Media.Brush)Application.Current.Resources["TextFillColorSecondaryBrush"],
            TextWrapping = TextWrapping.Wrap
        });

        return panel;
    }

    private StackPanel CreateBaiduNetdiskInputPanel()
    {
        var panel = new StackPanel { Spacing = 12 };

        panel.Children.Add(new TextBlock
        {
            Text = "请输入百度网盘的 Access Token:",
            TextWrapping = TextWrapping.Wrap
        });

        panel.Children.Add(new TextBox
        {
            PlaceholderText = "access_token",
            AcceptsReturn = false
        });

        panel.Children.Add(new HyperlinkButton
        {
            Content = "如何获取 Access Token？",
            NavigateUri = new Uri("https://openapi.baidu.com/oauth/2.0/authorize?response_type=token&client_id=你的AppKey&redirect_uri=oob&scope=basic,netdisk")
        });

        return panel;
    }

    private void OnVideoPlayRequested(object? sender, VideoPlayRequestedEventArgs e)
    {
        // 导航到播放页面或触发播放事件
        // 这里需要与主窗口或播放器集成
        var mainWindow = App.Current.MainWindow;
        // TODO: 调用主窗口的播放方法
        // mainWindow?.PlayVideo(e.Url, e.Title);
    }

    private async void OnQualitySelectionRequested(object? sender, QualitySelectionEventArgs e)
    {
        var panel = new StackPanel { Spacing = 8 };

        foreach (var quality in e.QualityUrls)
        {
            var button = new Button
            {
                Content = quality.Key,
                HorizontalAlignment = HorizontalAlignment.Stretch,
                Tag = quality.Value
            };
            button.Click += (s, args) =>
            {
                if (s is Button btn && btn.Tag is string url)
                {
                    // 触发播放
                    OnVideoPlayRequested(this, new VideoPlayRequestedEventArgs
                    {
                        Url = url,
                        Title = $"{e.File.Name} ({quality.Key})"
                    });
                }
            };
            panel.Children.Add(button);
        }

        var dialog = new ContentDialog
        {
            Title = "选择清晰度",
            Content = panel,
            CloseButtonText = "取消",
            XamlRoot = this.XamlRoot
        };

        await DialogGate.ShowAsync(dialog);
    }
}

using PickTV.WinUI.Services;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using PickTV.Core.Models;
using PickTV.Core.Services;
using System;
using System.Collections.Generic;
using System.Threading.Tasks;

namespace PickTV.WinUI.Views;

public sealed partial class PlayerPage : Page
{
    private readonly IMediaService _mediaService;
    private readonly DanmakuService _danmakuService;
    private MediaItem? _currentMedia;
    private bool _isFavorited;

    public PlayerPage()
    {
        InitializeComponent();

        // 从 App 获取服务实例
        _mediaService = App.Current.Services.GetService<IMediaService>()
            ?? throw new InvalidOperationException("MediaService not found");
        _danmakuService = App.Current.Services.GetService<DanmakuService>()
            ?? throw new InvalidOperationException("DanmakuService not found");
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);

        if (e.Parameter is MediaItem mediaItem)
        {
            _currentMedia = mediaItem;
            await LoadMediaAsync(mediaItem);
        }
        else if (e.Parameter is string url)
        {
            // 直接播放 URL
            await LoadUrlAsync(url);
        }
    }

    private async Task LoadMediaAsync(MediaItem mediaItem)
    {
        try
        {
            // 更新 UI
            VideoTitle.Text = mediaItem.Title;
            VideoSource.Text = $"来源：{mediaItem.Source}";
            // 在线字幕搜索默认用影片标题做关键字
            Player.MediaTitle = mediaItem.Title;

            // 加载弹幕
            List<Danmaku>? danmakuList = null;
            if (!string.IsNullOrEmpty(mediaItem.DanmakuUrl))
            {
                danmakuList = await _danmakuService.LoadDanmakuAsync(mediaItem.DanmakuUrl);
            }

            // 加载媒体 (弹幕功能暂时禁用，需要播放器支持)
            Player.LoadMedia(mediaItem.StreamUrl);

            // 记录播放历史
            await _mediaService.AddToHistoryAsync(mediaItem.Id);

            // 检查收藏状态
            _isFavorited = await _mediaService.IsFavoritedAsync(mediaItem.Id);
            UpdateFavoriteButton();
        }
        catch (Exception ex)
        {
            await ShowErrorDialogAsync($"加载媒体失败：{ex.Message}");
        }
    }

    private async Task LoadUrlAsync(string url)
    {
        try
        {
            VideoTitle.Text = "外部视频";
            VideoSource.Text = $"来源：{new Uri(url).Host}";
            Player.MediaTitle = "外部视频";

            Player.LoadMedia(url);
        }
        catch (Exception ex)
        {
            await ShowErrorDialogAsync($"加载视频失败：{ex.Message}");
        }
    }

    private async void OnFavoriteClick(object sender, RoutedEventArgs e)
    {
        if (_currentMedia == null) return;

        try
        {
            if (_isFavorited)
            {
                await _mediaService.RemoveFromFavoritesAsync(_currentMedia.Id);
                _isFavorited = false;
            }
            else
            {
                await _mediaService.AddToFavoritesAsync(_currentMedia.Id);
                _isFavorited = true;
            }

            UpdateFavoriteButton();
        }
        catch (Exception ex)
        {
            await ShowErrorDialogAsync($"操作失败：{ex.Message}");
        }
    }

    private void UpdateFavoriteButton()
    {
        FavoriteIcon.Glyph = _isFavorited ? "" : "";
        FavoriteButton.Content = CreateButtonContent(
            _isFavorited ? "" : "",
            _isFavorited ? "已收藏" : "收藏"
        );
    }

    private StackPanel CreateButtonContent(string iconGlyph, string text)
    {
        var panel = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = 8
        };

        panel.Children.Add(new FontIcon
        {
            Glyph = iconGlyph,
            FontSize = 16
        });

        panel.Children.Add(new TextBlock
        {
            Text = text
        });

        return panel;
    }

    private async void OnShareClick(object sender, RoutedEventArgs e)
    {
        if (_currentMedia == null) return;

        try
        {
            // 创建分享链接
            var shareUrl = $"picktv://play?id={_currentMedia.Id}";

            // 复制到剪贴板
            var dataPackage = new Windows.ApplicationModel.DataTransfer.DataPackage();
            dataPackage.SetText(shareUrl);
            Windows.ApplicationModel.DataTransfer.Clipboard.SetContent(dataPackage);

            await ShowInfoDialogAsync("分享链接已复制到剪贴板");
        }
        catch (Exception ex)
        {
            await ShowErrorDialogAsync($"分享失败：{ex.Message}");
        }
    }

    private async void OnDownloadClick(object sender, RoutedEventArgs e)
    {
        if (_currentMedia == null) return;

        // 下载功能将在后续实现
        await ShowInfoDialogAsync("下载功能即将推出");
    }

    private async Task ShowErrorDialogAsync(string message)
    {
        var dialog = new ContentDialog
        {
            Title = "错误",
            Content = message,
            CloseButtonText = "确定",
            XamlRoot = Content.XamlRoot
        };

        await DialogGate.ShowAsync(dialog);
    }

    private async Task ShowInfoDialogAsync(string message)
    {
        var dialog = new ContentDialog
        {
            Title = "提示",
            Content = message,
            CloseButtonText = "确定",
            XamlRoot = Content.XamlRoot
        };

        await DialogGate.ShowAsync(dialog);
    }
}

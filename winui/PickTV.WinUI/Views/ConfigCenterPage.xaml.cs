using System;
using System.Diagnostics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using PickTV.WinUI.Services;

namespace PickTV.WinUI.Views;

/// <summary>
/// Node 点播源的配置中心（网盘授权 / 服务管理 / 热更新）。
/// 宿主自身在 http://127.0.0.1:&lt;port&gt;/website 提供该网页。
/// </summary>
public sealed partial class ConfigCenterPage : Page
{
    private string _url = string.Empty;

    public ConfigCenterPage()
    {
        InitializeComponent();
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);

        _url = e.Parameter as string ?? string.Empty;
        UrlText.Text = _url;

        if (string.IsNullOrWhiteSpace(_url))
        {
            return;
        }

        try
        {
            await Web.EnsureCoreWebView2Async();
            Web.Source = new Uri(_url);
        }
        catch (Exception ex)
        {
            await DialogGate.ShowAsync(new ContentDialog
            {
                Title = "配置中心打开失败",
                Content = $"WebView2 初始化失败：{ex.Message}\n\n请确认已安装 Microsoft Edge WebView2 Runtime。",
                CloseButtonText = "确定",
                XamlRoot = Content.XamlRoot
            });
        }
    }

    private void OnRefreshClick(object sender, RoutedEventArgs e)
    {
        if (!string.IsNullOrWhiteSpace(_url))
        {
            try
            {
                Web.Source = new Uri(_url);
            }
            catch (Exception ex)
            {
                Debug.WriteLine($"refresh config center failed: {ex.Message}");
            }
        }
    }

    private void OnOpenExternalClick(object sender, RoutedEventArgs e)
    {
        if (string.IsNullOrWhiteSpace(_url))
        {
            return;
        }

        try
        {
            Process.Start(new ProcessStartInfo { FileName = _url, UseShellExecute = true });
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"open external failed: {ex.Message}");
        }
    }
}

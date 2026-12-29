using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using PickTV.WinUI.Services;
using PickTV.WinUI.ViewModels;
using System;
using System.IO;
using System.Threading.Tasks;

namespace PickTV.WinUI.Views;

/// <summary>订阅管理页（对齐 AinanPlayer 的 SubscriptionPage：加/切/改名/刷新/删除 + 站点列表）。</summary>
public sealed partial class SubscriptionPage : Page
{
    public SubscriptionViewModel ViewModel { get; }

    public SubscriptionPage()
    {
        InitializeComponent();
        ViewModel = App.Current.Services.GetRequiredService<SubscriptionViewModel>();
        DataContext = ViewModel;
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        try
        {
            await ViewModel.LoadAsync();
        }
        catch (Exception ex)
        {
            ShowStatus("错误", "加载订阅源失败: " + ex.Message, InfoBarSeverity.Error);
        }
    }

    private void ShowStatus(string title, string message, InfoBarSeverity severity)
    {
        StatusBar.Title = title;
        StatusBar.Message = message;
        StatusBar.Severity = severity;
        StatusBar.IsOpen = true;
    }

    private async void OnAddSubClick(object sender, RoutedEventArgs e)
    {
        var url = SubUrlBox.Text.Trim();
        if (string.IsNullOrEmpty(url))
        {
            return;
        }

        AddSubBtn.IsEnabled = false;
        StatusBar.IsOpen = false;
        try
        {
            var trusted = url.EndsWith(".js.md5", StringComparison.OrdinalIgnoreCase)
                          || url.EndsWith(".js", StringComparison.OrdinalIgnoreCase);
            ShowStatus("更新中", "正在解析并加载订阅源...", InfoBarSeverity.Informational);
            var message = await ViewModel.AddAndSwitchAsync(url, trusted);
            SubUrlBox.Text = string.Empty;
            ShowStatus("成功", message, InfoBarSeverity.Success);
        }
        catch (Exception ex)
        {
            ShowStatus("错误", "导入失败: " + ex.Message, InfoBarSeverity.Error);
        }
        finally
        {
            AddSubBtn.IsEnabled = true;
        }
    }

    private async Task SwitchToAsync(SubscriptionItem item)
    {
        if (item.IsCurrent)
        {
            return;
        }

        try
        {
            ShowStatus("切换中", $"正在切换「{item.Name}」...", InfoBarSeverity.Informational);
            var message = await ViewModel.SwitchAsync(item);
            ShowStatus("成功", message, InfoBarSeverity.Success);
        }
        catch (Exception ex)
        {
            try
            {
                var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PickTV");
                Directory.CreateDirectory(dir);
                File.AppendAllText(Path.Combine(dir, "switch-error.log"),
                    $"[{DateTime.Now:HH:mm:ss.fff}] {ex}{Environment.NewLine}{Environment.NewLine}", System.Text.Encoding.UTF8);
            }
            catch
            {
                // 诊断日志失败不影响错误提示。
            }

            ShowStatus("错误", "切换失败: " + ex.Message, InfoBarSeverity.Error);
            await ViewModel.LoadAsync();
        }
    }

    private async void OnSubRadioClick(object sender, RoutedEventArgs e)
    {
        if (sender is RadioButton { Tag: SubscriptionItem item })
        {
            await SwitchToAsync(item);
        }
    }

    private async void OnSubItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is SubscriptionItem item)
        {
            await SwitchToAsync(item);
        }
    }

    private async void OnRenameClick(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: SubscriptionItem item })
        {
            return;
        }

        var box = new TextBox
        {
            Text = item.Name,
            PlaceholderText = "请输入订阅源自定义名称",
            HorizontalAlignment = HorizontalAlignment.Stretch,
            Margin = new Thickness(0, 12, 0, 0)
        };
        box.SelectAll();

        var dialog = new ContentDialog
        {
            Title = "重命名订阅源",
            Content = box,
            PrimaryButtonText = "保存",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = Content.XamlRoot
        };

        if (await DialogGate.ShowAsync(dialog) != ContentDialogResult.Primary)
        {
            return;
        }

        var name = box.Text.Trim();
        if (string.IsNullOrEmpty(name))
        {
            return;
        }

        try
        {
            var message = await ViewModel.RenameAsync(item, name);
            ShowStatus("成功", message, InfoBarSeverity.Success);
        }
        catch (Exception ex)
        {
            ShowStatus("错误", "重命名失败: " + ex.Message, InfoBarSeverity.Error);
        }
    }

    private async void OnRefreshClick(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: SubscriptionItem item })
        {
            return;
        }

        try
        {
            ShowStatus("更新中", $"正在刷新「{item.Name}」...", InfoBarSeverity.Informational);
            var message = await ViewModel.RefreshAsync(item);
            ShowStatus("成功", message, InfoBarSeverity.Success);
        }
        catch (Exception ex)
        {
            ShowStatus("错误", "刷新失败: " + ex.Message, InfoBarSeverity.Error);
        }
    }

    private async void OnRefreshAllClick(object sender, RoutedEventArgs e)
    {
        RefreshAllBtn.IsEnabled = false;
        try
        {
            ShowStatus("更新中", "正在从云端拉取所有订阅源与爬虫更新...", InfoBarSeverity.Informational);
            var message = await ViewModel.RefreshAllAsync();
            ShowStatus("同步完成", message, InfoBarSeverity.Success);
        }
        catch (Exception ex)
        {
            ShowStatus("错误", "刷新失败: " + ex.Message, InfoBarSeverity.Error);
        }
        finally
        {
            RefreshAllBtn.IsEnabled = true;
        }
    }

    private async void OnDeleteClick(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: SubscriptionItem item })
        {
            return;
        }

        var dialog = new ContentDialog
        {
            Title = "删除订阅源",
            Content = $"确定要删除「{item.Name}」吗？此操作不可恢复。",
            PrimaryButtonText = "删除",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Close,
            XamlRoot = Content.XamlRoot
        };

        if (await DialogGate.ShowAsync(dialog) != ContentDialogResult.Primary)
        {
            return;
        }

        try
        {
            var message = await ViewModel.DeleteAsync(item);
            ShowStatus("成功", message, InfoBarSeverity.Success);
        }
        catch (Exception ex)
        {
            ShowStatus("错误", "删除失败: " + ex.Message, InfoBarSeverity.Error);
        }
    }
}

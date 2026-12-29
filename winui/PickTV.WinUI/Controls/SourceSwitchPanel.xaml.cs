using System;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using PickTV.Core.Models;
using PickTV.WinUI.ViewModels;
using Windows.System;

namespace PickTV.WinUI.Controls;

/// <summary>换源选择结果：目标站点 + 影片（详情由播放页按需加载）。</summary>
public sealed class SourceSwitchSelection : EventArgs
{
    public SourceSwitchSelection(Site site, VodItem item)
    {
        Site = site;
        Item = item;
    }

    public Site Site { get; }

    public VodItem Item { get; }
}

/// <summary>播放器「换源」侧边面板：搜索其它站点并选择切换。</summary>
public sealed partial class SourceSwitchPanel : UserControl
{
    private SourceSwitchViewModel? _viewModel;

    public SourceSwitchPanel()
    {
        InitializeComponent();
    }

    public SourceSwitchViewModel? ViewModel
    {
        get => _viewModel;
        set
        {
            _viewModel = value;
            DataContext = value;
        }
    }

    /// <summary>用户选中了某个其它片源。</summary>
    public event EventHandler<SourceSwitchSelection>? SourceSelected;

    /// <summary>用户点了收起按钮。</summary>
    public event EventHandler? CloseRequested;

    /// <summary>面板被收起时停止在途搜索。</summary>
    public void StopSearch() => _viewModel?.Cancel();

    private void Close_Click(object sender, RoutedEventArgs e)
    {
        _viewModel?.Cancel();
        CloseRequested?.Invoke(this, EventArgs.Empty);
    }

    private void Keyword_KeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Enter && _viewModel != null)
        {
            _viewModel.SearchCommand.Execute(null);
            e.Handled = true;
        }
    }

    private void Result_ItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is SourceSwitchItem item)
        {
            SourceSelected?.Invoke(this, new SourceSwitchSelection(item.Site, item.Item));
        }
    }
}

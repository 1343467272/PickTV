using System;
using System.Linq;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using PickTV.Core.Models;
using PickTV.WinUI.ViewModels;

namespace PickTV.WinUI.Views;

public sealed partial class CategoryPage : Page
{
    public CategoryViewModel ViewModel { get; }

    public CategoryPage()
    {
        this.InitializeComponent();
        ViewModel = App.Current.Services.GetService<CategoryViewModel>()
            ?? throw new InvalidOperationException("CategoryViewModel not registered");
        this.DataContext = ViewModel;

        // 筛选栏 / 面包屑由 code-behind 生成，ViewModel 更新后重建
        ViewModel.UiChromeChanged += OnUiChromeChanged;
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        await ViewModel.InitializeAsync();
        RebuildChrome();
    }

    private void OnUiChromeChanged(object? sender, EventArgs e) => RebuildChrome();

    private void RebuildChrome()
    {
        RebuildFilterPanel();
        RebuildBreadcrumbBar();
    }

    /// <summary>
    /// 根据当前分类的 filters 生成筛选条件（下拉框 / 文本框）。
    /// </summary>
    private void RebuildFilterPanel()
    {
        FilterPanel.Children.Clear();

        foreach (var filter in ViewModel.ActiveFilters)
        {
            var current = ViewModel.GetFilterValue(filter.Key);

            if (filter.Values.Count > 0)
            {
                var combo = new ComboBox
                {
                    Header = filter.Name,
                    MinWidth = 120,
                    Tag = filter.Key
                };

                combo.ItemsSource = filter.Values;
                combo.DisplayMemberPath = nameof(VodFilterValue.Name);
                combo.SelectedItem = filter.Values.FirstOrDefault(v => v.Value == current)
                    ?? filter.Values.FirstOrDefault();
                combo.SelectionChanged += OnFilterSelectionChanged;
                FilterPanel.Children.Add(combo);
            }
            else
            {
                var textBox = new TextBox
                {
                    Header = filter.Name,
                    MinWidth = 120,
                    Tag = filter.Key,
                    Text = current ?? string.Empty
                };

                textBox.LostFocus += OnFilterTextLostFocus;
                textBox.KeyDown += OnFilterTextKeyDown;
                FilterPanel.Children.Add(textBox);
            }
        }

        FilterPanel.Visibility = FilterPanel.Children.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void OnFilterSelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (sender is ComboBox combo && combo.Tag is string key && combo.SelectedItem is VodFilterValue value)
        {
            if (string.Equals(ViewModel.GetFilterValue(key), value.Value, StringComparison.Ordinal))
            {
                return;
            }

            ViewModel.SetFilterValue(key, value.Value);
        }
    }

    private void OnFilterTextLostFocus(object sender, RoutedEventArgs e)
    {
        if (sender is TextBox textBox && textBox.Tag is string key)
        {
            if (string.Equals(ViewModel.GetFilterValue(key), textBox.Text, StringComparison.Ordinal))
            {
                return;
            }

            ViewModel.SetFilterValue(key, textBox.Text);
        }
    }

    private void OnFilterTextKeyDown(object sender, Microsoft.UI.Xaml.Input.KeyRoutedEventArgs e)
    {
        if (e.Key != Windows.System.VirtualKey.Enter || sender is not TextBox textBox || textBox.Tag is not string key)
        {
            return;
        }

        if (!string.Equals(ViewModel.GetFilterValue(key), textBox.Text, StringComparison.Ordinal))
        {
            ViewModel.SetFilterValue(key, textBox.Text);
        }
        else
        {
            ViewModel.RefreshCommand.Execute(null);
        }
    }

    /// <summary>
    /// 下钻面包屑：返回按钮 + 各级路径。
    /// </summary>
    private void RebuildBreadcrumbBar()
    {
        BreadcrumbBar.Children.Clear();

        var crumbs = ViewModel.Breadcrumbs;
        if (crumbs.Count == 0)
        {
            BreadcrumbBar.Visibility = Visibility.Collapsed;
            return;
        }

        BreadcrumbBar.Visibility = Visibility.Visible;

        if (ViewModel.CanGoBack)
        {
            var back = new Button
            {
                Content = "返回",
                Padding = new Thickness(10, 4, 10, 4)
            };
            ToolTipService.SetToolTip(back, "返回上一级");
            back.Click += (_, _) => ViewModel.GoBackCommand.Execute(null);
            BreadcrumbBar.Children.Add(back);
        }

        for (var i = 0; i < crumbs.Count; i++)
        {
            var crumb = crumbs[i];
            if (i > 0)
            {
                BreadcrumbBar.Children.Add(new FontIcon
                {
                    Glyph = "\uE76C",
                    FontSize = 10,
                    VerticalAlignment = VerticalAlignment.Center
                });
            }

            if (i == crumbs.Count - 1)
            {
                BreadcrumbBar.Children.Add(new TextBlock
                {
                    Text = crumb.Name,
                    VerticalAlignment = VerticalAlignment.Center,
                    Style = (Microsoft.UI.Xaml.Style)Application.Current.Resources["BodyStrongTextBlockStyle"]
                });
            }
            else
            {
                var link = new Button
                {
                    Content = crumb.Name,
                    Padding = new Thickness(10, 4, 10, 4)
                };
                link.Click += (_, _) => ViewModel.GoToCrumbCommand.Execute(crumb);
                BreadcrumbBar.Children.Add(link);
            }
        }
    }

    private async void VodItem_Click(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is not VodItem item)
        {
            return;
        }

        if (item.IsFolder)
        {
            await ViewModel.OpenFolderCommand.ExecuteAsync(item);
            return;
        }

        ViewModel.NavigateToDetailCommand.Execute(item);
    }
}

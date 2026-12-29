using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using PickTV.Core.Models;
using PickTV.WinUI.ViewModels;
using System.Collections.Generic;

namespace PickTV.WinUI.Views;

public sealed partial class VodDetailPage : Page
{
    public VodDetailViewModel ViewModel { get; }

    public VodDetailPage()
    {
        this.InitializeComponent();
        ViewModel = App.Current.Services.GetRequiredService<VodDetailViewModel>();

        // 线路按钮用代码后置生成，避免 XAML 中 ItemsControl+DataTemplate 触发 XamlCompiler 崩溃
        ViewModel.PlayLines.CollectionChanged += (_, _) => RefreshPlayLines();
    }

    private void RefreshPlayLines()
    {
        PlayLinesPanel.Children.Clear();

        foreach (var line in ViewModel.PlayLines)
        {
            var button = new Button
            {
                Content = line.Name,
                Margin = new Thickness(0, 0, 8, 0),
                Tag = line
            };

            button.Click += OnPlayLineClick;
            PlayLinesPanel.Children.Add(button);
        }
    }

    private void OnPlayLineClick(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement element && element.Tag is PlayLine line)
        {
            ViewModel.SelectLineCommand.Execute(line);
        }
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);

        if (e.Parameter is Dictionary<string, object> parameters)
        {
            if (parameters.TryGetValue("Site", out var siteObj) && siteObj is Site site)
            {
                if (parameters.TryGetValue("Item", out var itemObj) && itemObj is VodItem item)
                {
                    await ViewModel.LoadDetailAsync(site, item);
                    RefreshPlayLines();
                }
                else if (parameters.TryGetValue("Id", out var idObj) && idObj is string id)
                {
                    await ViewModel.LoadDetailAsync(site, id);
                }
            }
        }
    }

    private void Episode_Click(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is Episode episode)
        {
            ViewModel.PlayCommand.Execute(episode);
        }
    }
}

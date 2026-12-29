using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PickTV.Core.Models;
using PickTV.WinUI.ViewModels;

namespace PickTV.WinUI.Views;

public sealed partial class PushPage : Page
{
    public PushViewModel ViewModel { get; }

    public PushPage()
    {
        this.InitializeComponent();
        ViewModel = App.Current.Services.GetRequiredService<PushViewModel>();
        this.Loaded += OnPageLoaded;
    }

    private async void OnPageLoaded(object sender, RoutedEventArgs e)
    {
        await ViewModel.InitializeAsync();
    }

    private void OnPlayClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button button && button.Tag is PushItem pushItem)
        {
            ViewModel.PlayPushItemCommand.Execute(pushItem);
        }
    }
}

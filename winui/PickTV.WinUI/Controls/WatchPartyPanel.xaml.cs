using System;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PickTV.WinUI.Services;
using PickTV.WinUI.ViewModels;

namespace PickTV.WinUI.Controls;

/// <summary>一起看侧边面板：承载 UI 与 LiveKit 的 WebView2 桥。</summary>
public sealed partial class WatchPartyPanel : UserControl
{
    private LiveKitWebViewRealtime? _realtime;
    private WatchPartyViewModel? _viewModel;
    private bool _realtimeAttached;

    public WatchPartyPanel()
    {
        InitializeComponent();
        Loaded += OnLoaded;
    }

    public WatchPartyViewModel? ViewModel
    {
        get => _viewModel;
        set
        {
            _viewModel = value;
            DataContext = value;
            TryAttachRealtime();
        }
    }

    /// <summary>用户点了收起按钮。</summary>
    public event EventHandler? CloseRequested;

    private void OnLoaded(object sender, RoutedEventArgs e) => TryAttachRealtime();

    private void TryAttachRealtime()
    {
        if (_realtimeAttached || _viewModel == null)
        {
            return;
        }

        _realtimeAttached = true;
        _realtime = new LiveKitWebViewRealtime(PartyWebView);
        _viewModel.AttachRealtime(_realtime);
    }

    private void Close_Click(object sender, RoutedEventArgs e) => CloseRequested?.Invoke(this, EventArgs.Empty);

    /// <summary>点击成员名字：弹出该成员音量滑杆（0-200%），对齐安卓端的“对方音量”。</summary>
    private async void ParticipantVolume_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not FrameworkElement { DataContext: WatchPartyParticipantItem item } ||
            _viewModel == null ||
            item.IsSelf)
        {
            return;
        }

        var slider = new Slider
        {
            Minimum = 0,
            Maximum = 200,
            StepFrequency = 5,
            Value = Math.Round(item.Volume * 100),
            Width = 260,
        };
        var valueText = new TextBlock { Text = $"{slider.Value:0}%" };
        slider.ValueChanged += (_, args) =>
        {
            valueText.Text = $"{args.NewValue:0}%";
            _ = _viewModel.SetParticipantVolumeAsync(item, args.NewValue / 100.0);
        };

        var content = new StackPanel { Spacing = 8 };
        content.Children.Add(new TextBlock
        {
            Text = "调节该成员在你这里的音量（100% 为原始音量，最高 200%）",
            TextWrapping = TextWrapping.Wrap,
        });
        content.Children.Add(valueText);
        content.Children.Add(slider);

        var dialog = new ContentDialog
        {
            Title = $"对方音量 · {item.Nickname}",
            Content = content,
            PrimaryButtonText = "确定",
            SecondaryButtonText = "重置",
            XamlRoot = XamlRoot,
        };

        var result = await dialog.ShowAsync();
        if (result == ContentDialogResult.Secondary)
        {
            _ = _viewModel.SetParticipantVolumeAsync(item, 1.0);
        }
    }

    private void GrantControl_Click(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { DataContext: WatchPartyParticipantItem item })
        {
            _viewModel?.ToggleParticipantControlCommand.Execute(item);
        }
    }

    private void Kick_Click(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { DataContext: WatchPartyParticipantItem item })
        {
            _viewModel?.KickParticipantCommand.Execute(item);
        }
    }
}

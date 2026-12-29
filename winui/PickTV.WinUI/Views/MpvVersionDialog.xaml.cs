using System;
using System.Diagnostics;
using System.IO;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PickTV.Player.Services;
using PickTV.WinUI.ViewModels;

namespace PickTV.WinUI.Views;

/// <summary>
/// 「mpv-Yaozhi 版本管理」对话框：列出内置 / 已安装 / 在线版本，支持下载安装、切换（升级/降级）、删除。
/// </summary>
public sealed partial class MpvVersionDialog : ContentDialog
{
    public MpvVersionViewModel ViewModel { get; }

    public MpvVersionDialog()
    {
        InitializeComponent();

        ViewModel = App.Current.Services.GetService<MpvVersionViewModel>()
            ?? new MpvVersionViewModel(new MpvVersionManager());
        DataContext = ViewModel;

        Opened += OnOpened;
    }

    private async void OnOpened(ContentDialog sender, ContentDialogOpenedEventArgs args)
    {
        try
        {
            await ViewModel.LoadAsync();
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"加载 mpv 版本列表失败: {ex.Message}");
        }
    }

    private void OnOpenVersionsFolderClick(object sender, RoutedEventArgs e)
    {
        try
        {
            var path = MpvPaths.VersionsRoot;
            Directory.CreateDirectory(path);
            Process.Start(new ProcessStartInfo { FileName = path, UseShellExecute = true });
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"打开版本目录失败: {ex.Message}");
        }
    }
}

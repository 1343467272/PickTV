using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using System;
using System.Collections.Generic;
using Windows.Storage;
using Windows.Storage.Pickers;

namespace PickTV.WinUI.Views;

public sealed partial class LocalPage : Page
{
    private readonly List<StorageFile> _localFiles = new();

    public LocalPage()
    {
        InitializeComponent();
    }

    private async void OnAddFileClick(object sender, RoutedEventArgs e)
    {
        var picker = new FileOpenPicker();
        picker.FileTypeFilter.Add(".mp4");
        picker.FileTypeFilter.Add(".mkv");
        picker.FileTypeFilter.Add(".avi");
        picker.FileTypeFilter.Add(".flv");
        picker.FileTypeFilter.Add(".mov");
        picker.FileTypeFilter.Add(".wmv");

        // 获取窗口句柄
        var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(App.Current.MainWindow);
        WinRT.Interop.InitializeWithWindow.Initialize(picker, hwnd);

        var files = await picker.PickMultipleFilesAsync();
        if (files != null && files.Count > 0)
        {
            foreach (var file in files)
            {
                _localFiles.Add(file);
            }

            UpdateUI();
        }
    }

    private async void OnAddFolderClick(object sender, RoutedEventArgs e)
    {
        var picker = new FolderPicker();
        picker.FileTypeFilter.Add("*");

        var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(App.Current.MainWindow);
        WinRT.Interop.InitializeWithWindow.Initialize(picker, hwnd);

        var folder = await picker.PickSingleFolderAsync();
        if (folder != null)
        {
            // 扫描文件夹中的媒体文件
            await ScanFolderAsync(folder);
            UpdateUI();
        }
    }

    private async System.Threading.Tasks.Task ScanFolderAsync(StorageFolder folder)
    {
        var files = await folder.GetFilesAsync();
        var mediaExtensions = new[] { ".mp4", ".mkv", ".avi", ".flv", ".mov", ".wmv" };

        foreach (var file in files)
        {
            foreach (var ext in mediaExtensions)
            {
                if (file.FileType.Equals(ext, StringComparison.OrdinalIgnoreCase))
                {
                    _localFiles.Add(file);
                    break;
                }
            }
        }

        // 递归扫描子文件夹
        var subFolders = await folder.GetFoldersAsync();
        foreach (var subFolder in subFolders)
        {
            await ScanFolderAsync(subFolder);
        }
    }

    private void UpdateUI()
    {
        if (_localFiles.Count > 0)
        {
            EmptyState.Visibility = Visibility.Collapsed;
            MediaList.Visibility = Visibility.Visible;
        }
        else
        {
            EmptyState.Visibility = Visibility.Visible;
            MediaList.Visibility = Visibility.Collapsed;
        }
    }

    private void OnItemClick(object sender, ItemClickEventArgs e)
    {
        // 播放选中的文件
    }
}

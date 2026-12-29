using System;
using System.Threading;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace PickTV.WinUI.Services;

/// <summary>
/// 全局 ContentDialog 门闸。
///
/// WinUI 同一时刻只允许一个 ContentDialog 打开，否则抛
/// "Only a single ContentDialog can be open at any time."（crash.log 中出现过）。
/// 通知弹窗与页面自建弹窗必须走同一把锁。
/// </summary>
public static class DialogGate
{
    private static readonly SemaphoreSlim Gate = new(1, 1);

    /// <summary>是否有 ContentDialog 正在显示。</summary>
    public static bool IsOpen { get; private set; }

    /// <summary>
    /// 弹窗显示 / 关闭通知。播放器的 mpv 宿主是主窗口拥有的独立顶层窗口，永远盖在
    /// WinUI 内容岛之上；若弹窗打开时不隐藏它，弹窗会被视频窗口遮住，用户的点击又会被
    /// 弹窗的模态遮罩吞掉，表现为「按钮点了没反应」且无法退出。订阅方据此临时隐藏视频窗口。
    /// </summary>
    public static event Action? DialogOpened;
    public static event Action? DialogClosed;

    public static async Task<ContentDialogResult> ShowAsync(ContentDialog dialog)
    {
        await Gate.WaitAsync();
        try
        {
            if (dialog.XamlRoot == null && App.Current?.MainWindow?.Content is FrameworkElement root)
            {
                dialog.XamlRoot = root.XamlRoot;
            }

            IsOpen = true;
            DialogOpened?.Invoke();
            try
            {
                return await dialog.ShowAsync();
            }
            finally
            {
                IsOpen = false;
                DialogClosed?.Invoke();
            }
        }
        finally
        {
            Gate.Release();
        }
    }
}

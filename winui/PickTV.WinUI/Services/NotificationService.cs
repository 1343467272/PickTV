using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml;
using System;
using System.Threading.Tasks;

namespace PickTV.WinUI.Services;

public interface INotificationService
{
    Task ShowSuccessAsync(string message, string? title = null);
    Task ShowErrorAsync(string message, string? title = null);
    Task ShowWarningAsync(string message, string? title = null);
    Task ShowInfoAsync(string message, string? title = null);
    Task<bool> ShowConfirmAsync(string message, string title = "确认", string primaryButtonText = "确定", string closeButtonText = "取消");
}

public class NotificationService : INotificationService
{
    private ContentDialog CreateDialog(string message, string? title, InfoBarSeverity severity)
    {
        var dialog = new ContentDialog
        {
            Title = title ?? GetDefaultTitle(severity),
            Content = message,
            CloseButtonText = "确定"
        };

        return dialog;
    }

    private string GetDefaultTitle(InfoBarSeverity severity)
    {
        return severity switch
        {
            InfoBarSeverity.Success => "成功",
            InfoBarSeverity.Error => "错误",
            InfoBarSeverity.Warning => "警告",
            InfoBarSeverity.Informational => "提示",
            _ => "通知"
        };
    }

    public async Task ShowSuccessAsync(string message, string? title = null)
    {
        var dialog = CreateDialog(message, title, InfoBarSeverity.Success);
        await ShowDialogAsync(dialog);
    }

    public async Task ShowErrorAsync(string message, string? title = null)
    {
        var dialog = CreateDialog(message, title, InfoBarSeverity.Error);
        await ShowDialogAsync(dialog);
    }

    public async Task ShowWarningAsync(string message, string? title = null)
    {
        var dialog = CreateDialog(message, title, InfoBarSeverity.Warning);
        await ShowDialogAsync(dialog);
    }

    public async Task ShowInfoAsync(string message, string? title = null)
    {
        var dialog = CreateDialog(message, title, InfoBarSeverity.Informational);
        await ShowDialogAsync(dialog);
    }

    public async Task<bool> ShowConfirmAsync(string message, string title = "确认", string primaryButtonText = "确定", string closeButtonText = "取消")
    {
        var dialog = new ContentDialog
        {
            Title = title,
            Content = message,
            PrimaryButtonText = primaryButtonText,
            CloseButtonText = closeButtonText,
            DefaultButton = ContentDialogButton.Primary
        };

        var result = await ShowDialogAsync(dialog);
        return result == ContentDialogResult.Primary;
    }

    private async Task<ContentDialogResult> ShowDialogAsync(ContentDialog dialog)
    {
        try
        {
            // 与页面自建弹窗共用同一门闸，避免 "Only a single ContentDialog can be open at any time."
            return await DialogGate.ShowAsync(dialog);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"Failed to show dialog: {ex.Message}");
            return ContentDialogResult.None;
        }
    }
}

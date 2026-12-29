using PickTV.WinUI.Services;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PickTV.Player.Services;
using System;
using System.Diagnostics;
using System.IO;

namespace PickTV.WinUI.Views;

public sealed partial class DebugPage : Page
{
    private readonly string _logDirectory;

    public DebugPage()
    {
        InitializeComponent();
        _logDirectory = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "PickTV"
        );

        Loaded += OnPageLoaded;
    }

    private void OnPageLoaded(object sender, RoutedEventArgs e)
    {
        // 自动检测 MPV
        TestMpvLibrary();

        // 显示系统信息
        ShowSystemInfo();

        // 检测数据库
        TestDatabase();
    }

    private void OnTestMpvClick(object sender, RoutedEventArgs e)
    {
        TestMpvLibrary();
    }

    private void TestMpvLibrary()
    {
        try
        {
            var result = MpvLibraryTest.TestLibrary();
            MpvStatusText.Text = result;
        }
        catch (Exception ex)
        {
            MpvStatusText.Text = $"✗ 测试失败: {ex.Message}";
        }
    }

    private void OnTestDatabaseClick(object sender, RoutedEventArgs e)
    {
        TestDatabase();
    }

    private void TestDatabase()
    {
        try
        {
            var dbPath = Path.Combine(_logDirectory, "app.db");
            var exists = File.Exists(dbPath);

            var result = exists
                ? $"✓ 数据库文件存在\n  路径: {dbPath}\n  大小: {new FileInfo(dbPath).Length} 字节"
                : $"✗ 数据库文件不存在\n  预期路径: {dbPath}";

            DatabaseStatusText.Text = result;
        }
        catch (Exception ex)
        {
            DatabaseStatusText.Text = $"✗ 数据库检测失败: {ex.Message}";
        }
    }

    private void ShowSystemInfo()
    {
        try
        {
            var info = $"操作系统: {Environment.OSVersion}\n";
            info += $"CLR 版本: {Environment.Version}\n";
            info += $"处理器数: {Environment.ProcessorCount}\n";
            info += $"64位系统: {Environment.Is64BitOperatingSystem}\n";
            info += $"64位进程: {Environment.Is64BitProcess}\n";
            info += $"工作目录: {Environment.CurrentDirectory}\n";
            info += $"应用数据: {_logDirectory}\n";

            SystemInfoText.Text = info;
        }
        catch (Exception ex)
        {
            SystemInfoText.Text = $"✗ 无法获取系统信息: {ex.Message}";
        }
    }

    private void OnOpenCrashLogClick(object sender, RoutedEventArgs e)
    {
        OpenLogFile("crash.log");
    }

    private void OnOpenPlayerLogClick(object sender, RoutedEventArgs e)
    {
        OpenLogFile("player.log");
    }

    private void OnOpenLogFolderClick(object sender, RoutedEventArgs e)
    {
        try
        {
            if (!Directory.Exists(_logDirectory))
            {
                Directory.CreateDirectory(_logDirectory);
            }

            Process.Start(new ProcessStartInfo
            {
                FileName = _logDirectory,
                UseShellExecute = true
            });
        }
        catch (Exception ex)
        {
            ShowError($"无法打开日志目录: {ex.Message}");
        }
    }

    private void OpenLogFile(string fileName)
    {
        try
        {
            var filePath = Path.Combine(_logDirectory, fileName);

            if (!File.Exists(filePath))
            {
                ShowError($"日志文件不存在: {fileName}");
                return;
            }

            Process.Start(new ProcessStartInfo
            {
                FileName = filePath,
                UseShellExecute = true
            });
        }
        catch (Exception ex)
        {
            ShowError($"无法打开日志文件: {ex.Message}");
        }
    }

    private async void ShowError(string message)
    {
        var dialog = new ContentDialog
        {
            Title = "错误",
            Content = message,
            CloseButtonText = "确定",
            XamlRoot = this.XamlRoot
        };

        await DialogGate.ShowAsync(dialog);
    }
}

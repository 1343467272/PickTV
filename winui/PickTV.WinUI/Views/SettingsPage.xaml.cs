using PickTV.WinUI.Services;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PickTV.WinUI.ViewModels;
using System;
using System.IO;
using System.Text;
using Windows.Storage;

namespace PickTV.WinUI.Views;

public sealed partial class SettingsPage : Page
{
    public SettingsViewModel ViewModel { get; }

    public SettingsPage()
    {
        InitializeComponent();

        ViewModel = App.Current.Services.GetService<SettingsViewModel>()
            ?? throw new InvalidOperationException("SettingsViewModel not found");

        DataContext = ViewModel;

        // 页面每次加载都重新读一次设置，避免构造函数里 fire-and-forget 的异步加载与绑定初始化竞争。
        Loaded += OnSettingsPageLoaded;
    }

    private async void OnSettingsPageLoaded(object sender, RoutedEventArgs e)
    {
        try
        {
            await ViewModel.LoadSettingsCommand.ExecuteAsync(null);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"重新加载设置失败: {ex.Message}");
        }
    }

    private void OnManageSourcesClick(object sender, RoutedEventArgs e)
    {
        Frame.Navigate(typeof(SourceManagementPage));
    }

    private async void OnManageMpvVersionsClick(object sender, RoutedEventArgs e)
    {
        try
        {
            var dialog = new MpvVersionDialog();
            await DialogGate.ShowAsync(dialog);

            // 版本管理可能改写了 Player.MpvPath；回读一次，避免随后「保存设置」把旧路径写回去。
            await ViewModel.LoadSettingsCommand.ExecuteAsync(null);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"打开 mpv 版本管理失败: {ex.Message}");
        }
    }

    private async void OnNodeDiagnosticClick(object sender, RoutedEventArgs e)
    {
        var sb = new StringBuilder();
        sb.AppendLine("=== Node.js 诊断信息 ===\n");

        var baseDir = AppContext.BaseDirectory;
        sb.AppendLine($"应用程序目录: {baseDir}\n");

        var assetsDir = Path.Combine(baseDir, "Assets");
        sb.AppendLine($"Assets 目录: {assetsDir}");
        sb.AppendLine($"存在: {Directory.Exists(assetsDir)}\n");

        if (Directory.Exists(assetsDir))
        {
            sb.AppendLine("Assets 内容:");
            foreach (var item in Directory.GetFileSystemEntries(assetsDir))
            {
                sb.AppendLine($"  - {Path.GetFileName(item)}");
            }
            sb.AppendLine();
        }

        var nodejsDir = Path.Combine(assetsDir, "nodejs");
        sb.AppendLine($"nodejs 目录: {nodejsDir}");
        sb.AppendLine($"存在: {Directory.Exists(nodejsDir)}\n");

        if (Directory.Exists(nodejsDir))
        {
            sb.AppendLine("nodejs 内容:");
            foreach (var item in Directory.GetFileSystemEntries(nodejsDir))
            {
                var fileInfo = new FileInfo(item);
                sb.AppendLine($"  - {Path.GetFileName(item)} ({fileInfo.Length / 1024 / 1024} MB)");
            }
            sb.AppendLine();
        }

        var nodeExe = Path.Combine(nodejsDir, "node.exe");
        sb.AppendLine($"node.exe: {nodeExe}");
        sb.AppendLine($"存在: {File.Exists(nodeExe)}\n");

        var nodeSourceCache = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "PickTV",
            "node-source");
        sb.AppendLine($"Node 点播源缓存: {nodeSourceCache}");
        sb.AppendLine($"存在: {Directory.Exists(nodeSourceCache)}\n");

        if (File.Exists(nodeExe))
        {
            try
            {
                var process = new System.Diagnostics.Process
                {
                    StartInfo = new System.Diagnostics.ProcessStartInfo
                    {
                        FileName = nodeExe,
                        Arguments = "--version",
                        RedirectStandardOutput = true,
                        RedirectStandardError = true,
                        UseShellExecute = false,
                        CreateNoWindow = true
                    }
                };
                process.Start();
                var output = await process.StandardOutput.ReadToEndAsync();
                var error = await process.StandardError.ReadToEndAsync();
                await process.WaitForExitAsync();

                sb.AppendLine("测试 node.exe --version:");
                sb.AppendLine($"退出代码: {process.ExitCode}");
                sb.AppendLine($"输出: {output.Trim()}");
                if (!string.IsNullOrEmpty(error))
                    sb.AppendLine($"错误: {error}");
            }
            catch (Exception ex)
            {
                sb.AppendLine($"测试 Node.js 失败: {ex.Message}");
            }
        }

        var diagnosticDialog = new ContentDialog
        {
            Title = "Node.js 诊断",
            Content = new ScrollViewer
            {
                Content = new TextBlock
                {
                    Text = sb.ToString(),
                    FontFamily = new Microsoft.UI.Xaml.Media.FontFamily("Consolas"),
                    IsTextSelectionEnabled = true
                },
                MaxHeight = 500
            },
            CloseButtonText = "关闭",
            XamlRoot = Content.XamlRoot
        };
        await DialogGate.ShowAsync(diagnosticDialog);
    }
}

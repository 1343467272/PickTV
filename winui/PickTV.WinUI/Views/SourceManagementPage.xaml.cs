using PickTV.WinUI.Services;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using PickTV.WinUI.ViewModels;
using System;
using System.IO;
using System.Linq;
using System.Text;

namespace PickTV.WinUI.Views;

public sealed partial class SourceManagementPage : Page
{
    public SourceManagementViewModel ViewModel { get; }

    public bool ShowEmptyState => !ViewModel.IsLoading && ViewModel.Sources.Count == 0;

    public SourceManagementPage()
    {
        InitializeComponent();

        ViewModel = App.Current.Services.GetService<SourceManagementViewModel>()
            ?? throw new InvalidOperationException("SourceManagementViewModel not found");

        DataContext = ViewModel;
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        await ViewModel.LoadSourcesCommand.ExecuteAsync(null);
    }

    private async void OnAddSourceClick(object sender, RoutedEventArgs e)
    {
        var dialog = new ContentDialog
        {
            Title = "添加配置源",
            PrimaryButtonText = "添加",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = Content.XamlRoot
        };

        // 创建对话框内容
        var stackPanel = new StackPanel { Spacing = 12, Width = 500 };

        // URL 输入框
        var urlTextBox = new TextBox
        {
            PlaceholderText = "配置源 URL",
            Header = "URL"
        };
        stackPanel.Children.Add(urlTextBox);

        // 示例说明
        var examplesText = new TextBlock
        {
            Text = "示例:\nhttp://domain.com/config.json\nhttp://user:pass@domain.com/index.js.md5",
            Foreground = (Microsoft.UI.Xaml.Media.Brush)Application.Current.Resources["TextFillColorSecondaryBrush"],
            FontSize = 12,
            Margin = new Thickness(0, -8, 0, 0)
        };
        stackPanel.Children.Add(examplesText);

        // 信任选项（仅对 Node.js 源显示）
        var trustCheckBox = new CheckBox
        {
            Content = "信任此源（允许执行脚本）",
            Visibility = Visibility.Collapsed
        };
        stackPanel.Children.Add(trustCheckBox);

        // Node.js 源警告
        var nodeWarning = new InfoBar
        {
            Severity = InfoBarSeverity.Warning,
            Message = "此源包含可执行脚本，请确认来源可信",
            IsOpen = false,
            Margin = new Thickness(0, 8, 0, 0)
        };
        stackPanel.Children.Add(nodeWarning);

        // URL 改变时检查是否为 Node.js 源
        var trustAutoChecked = false;
        urlTextBox.TextChanged += (s, args) =>
        {
            var url = urlTextBox.Text.Trim();
            var isNodeSource = url.EndsWith(".js.md5", StringComparison.OrdinalIgnoreCase);

            trustCheckBox.Visibility = isNodeSource ? Visibility.Visible : Visibility.Collapsed;
            nodeWarning.IsOpen = isNodeSource;

            // Node 源默认勾选信任（用户仍可取消），避免因忘记勾选而无法执行脚本。
            if (isNodeSource && !trustAutoChecked)
            {
                trustCheckBox.IsChecked = true;
                trustAutoChecked = true;
            }
        };

        dialog.Content = stackPanel;

        var result = await DialogGate.ShowAsync(dialog);

        if (result == ContentDialogResult.Primary)
        {
            var url = urlTextBox.Text.Trim();
            if (!string.IsNullOrEmpty(url))
            {
                var isTrusted = trustCheckBox.IsChecked ?? false;
                await ViewModel.AddSourceFromDialogAsync(url, isTrusted);
            }
        }
    }

    /// <summary>
    /// 打开 Node 点播源的配置中心（宿主提供的 /website 页面：网盘授权、服务管理、热更新）。
    /// </summary>
    private async void OnOpenConfigCenterClick(object sender, RoutedEventArgs e)
    {
        try
        {
            var nodeManager = App.Current.Services.GetService<PickTV.Core.Services.INodeSourceManager>();
            var navigation = App.Current.Services.GetService<PickTV.WinUI.Services.INavigationService>();
            var database = App.Current.Services.GetService<PickTV.Core.Services.IDatabaseService>();
            var notifications = App.Current.Services.GetService<PickTV.WinUI.Services.INotificationService>();

            if (nodeManager == null || navigation == null || database == null)
            {
                return;
            }

            var sources = await database.GetSourcesAsync();
            var nodeSource = sources.FirstOrDefault(source =>
                source.Type == "node" && !string.IsNullOrWhiteSpace(source.Url));

            if (nodeSource == null)
            {
                if (notifications != null)
                {
                    await notifications.ShowWarningAsync("请先添加一个以 .js.md5 结尾的 Node 点播源", "没有可用的 Node 点播源");
                }

                return;
            }

            // MediaSource.Url 保存的就是去掉凭据的清单地址
            var url = await nodeManager.GetConfigCenterUrlAsync(nodeSource.Url);
            navigation.NavigateTo(typeof(PickTV.WinUI.Views.ConfigCenterPage), url);
        }
        catch (Exception ex)
        {
            var notifications = App.Current.Services.GetService<PickTV.WinUI.Services.INotificationService>();
            if (notifications != null)
            {
                await notifications.ShowErrorAsync($"打开配置中心失败：{ex.Message}", "配置中心");
            }
        }
    }

    private async void OnNodeDiagnosticClick(object sender, RoutedEventArgs e)
    {
        var sb = new StringBuilder();
        sb.AppendLine("=== Node.js 诊断信息 ===\n");

        // AppContext.BaseDirectory
        var baseDir = AppContext.BaseDirectory;
        sb.AppendLine($"应用程序目录: {baseDir}\n");

        // 检查 Assets 目录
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

        // 检查 nodejs 目录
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

        // 检查 node.exe
        var nodeExe = Path.Combine(nodejsDir, "node.exe");
        sb.AppendLine($"node.exe: {nodeExe}");
        sb.AppendLine($"存在: {File.Exists(nodeExe)}\n");

        // 检查 Node 点播源缓存目录与宿主状态
        var nodeSourceManager = App.Current.Services.GetService<PickTV.Core.Services.INodeSourceManager>();
        if (nodeSourceManager != null)
        {
            var cacheDir = nodeSourceManager.GetCacheDirectory();
            sb.AppendLine($"node-source 缓存目录: {cacheDir}");
            sb.AppendLine($"存在: {Directory.Exists(cacheDir)}");
            sb.AppendLine($"宿主运行中: {nodeSourceManager.IsRunning} (端口 {nodeSourceManager.Port})");
            sb.AppendLine($"状态: {nodeSourceManager.Status}\n");
        }

        // 测试 Node.js 版本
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

    private async void OnSetCurrentSourceClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button button && button.Tag is PickTV.Core.Models.MediaSource source)
        {
            await ViewModel.SetCurrentSourceCommand.ExecuteAsync(source);
        }
    }

    private async void OnSyncSourceClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button button && button.Tag is PickTV.Core.Models.MediaSource source)
        {
            await ViewModel.SyncSourceCommand.ExecuteAsync(source);
        }
    }

    private async void OnDeleteSourceClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button button && button.Tag is PickTV.Core.Models.MediaSource source)
        {
            await ViewModel.DeleteSourceCommand.ExecuteAsync(source);
        }
    }

    private async void OnSourceToggled(object sender, RoutedEventArgs e)
    {
        if (sender is ToggleSwitch toggle && toggle.DataContext is PickTV.Core.Models.MediaSource source)
        {
            // 把开关的新值同步到模型（即使绑定顺序不同也保持一致），命令内部只做“确有变化才落库”。
            source.IsActive = toggle.IsOn;
            await ViewModel.ToggleSourceCommand.ExecuteAsync(source);
        }
    }

    private async void OnTestNodeStartupClick(object sender, RoutedEventArgs e)
    {
        var logFile = Path.Combine(Path.GetTempPath(), "PickTV_NodeRuntime.log");

        // 清空旧日志
        try
        {
            if (File.Exists(logFile))
                File.Delete(logFile);
        }
        catch { }

        var sb = new StringBuilder();
        sb.AppendLine("=== 测试 Node.js 运行时启动 ===\n");
        sb.AppendLine($"日志文件: {logFile}\n");

        try
        {
            var nodeService = App.Current.Services.GetService<PickTV.Core.Services.INodeRuntimeService>();
            if (nodeService == null)
            {
                sb.AppendLine("错误: NodeRuntimeService 未注册");
            }
            else
            {
                sb.AppendLine("正在检查 Node.js 运行时...");
                var available = await nodeService.IsNodeAvailableAsync();

                if (available)
                {
                    sb.AppendLine("✓ Node.js 运行时可用!");
                    var version = await nodeService.GetNodeVersionAsync();
                    sb.AppendLine($"版本: {version}");
                    var path = await nodeService.GetNodePathAsync();
                    sb.AppendLine($"路径: {path}");
                }
                else
                {
                    sb.AppendLine("✗ Node.js 运行时不可用");
                    sb.AppendLine($"\n详细日志已保存到:\n{logFile}");

                    // 读取日志文件内容
                    if (File.Exists(logFile))
                    {
                        sb.AppendLine("\n最近的日志:");
                        var logLines = File.ReadAllLines(logFile);
                        var lastLines = logLines.TakeLast(20);
                        foreach (var line in lastLines)
                        {
                            sb.AppendLine(line);
                        }
                    }
                }
            }
        }
        catch (Exception ex)
        {
            sb.AppendLine($"异常: {ex.Message}");
            sb.AppendLine($"\n堆栈跟踪:\n{ex.StackTrace}");
        }

        var resultDialog = new ContentDialog
        {
            Title = "Node.js 启动测试",
            Content = new ScrollViewer
            {
                Content = new TextBlock
                {
                    Text = sb.ToString(),
                    FontFamily = new Microsoft.UI.Xaml.Media.FontFamily("Consolas"),
                    IsTextSelectionEnabled = true
                },
                MaxHeight = 600
            },
            CloseButtonText = "关闭",
            XamlRoot = Content.XamlRoot
        };
        await DialogGate.ShowAsync(resultDialog);
    }
}

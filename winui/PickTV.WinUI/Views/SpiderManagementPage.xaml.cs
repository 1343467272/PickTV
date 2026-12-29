using PickTV.WinUI.Services;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PickTV.Core.Services;
using System;
using System.Diagnostics;
using System.IO;
using System.Text;
using Windows.Storage;

namespace PickTV.WinUI.Views;

public sealed partial class SpiderManagementPage : Page
{
    private readonly ISpiderService? _spiderService;
    private readonly INodeRuntimeService? _nodeRuntimeService;
    private readonly INodeSourceManager? _nodeSourceManager;
    private readonly StringBuilder _logBuffer = new();

    public SpiderManagementPage()
    {
        InitializeComponent();

        _spiderService = App.Current.Services.GetService<ISpiderService>();
        _nodeRuntimeService = App.Current.Services.GetService<INodeRuntimeService>();
        _nodeSourceManager = App.Current.Services.GetService<INodeSourceManager>();

        if (_spiderService != null)
        {
            _spiderService.ServiceStarted += OnServiceStarted;
            _spiderService.ServiceStopped += OnServiceStopped;
            _spiderService.ServiceError += OnServiceError;
        }

        Loaded += OnPageLoaded;
    }

    private async void OnPageLoaded(object sender, RoutedEventArgs e)
    {
        await RefreshStatusAsync();
        await DetectNodeAsync();
    }

    private async void OnStartServerClick(object sender, RoutedEventArgs e)
    {
        if (_spiderService == null)
        {
            AddLog("错误: Spider 服务未初始化");
            return;
        }

        try
        {
            StartServerButton.IsEnabled = false;
            AddLog("正在启动 Spider 服务器...");

            await _spiderService.InitializeAsync();
            await _spiderService.StartServerAsync();

            AddLog("Spider 服务器启动成功");
            await RefreshStatusAsync();
        }
        catch (Exception ex)
        {
            AddLog($"启动失败: {ex.Message}");
        }
        finally
        {
            StartServerButton.IsEnabled = true;
        }
    }

    private async void OnStopServerClick(object sender, RoutedEventArgs e)
    {
        if (_spiderService == null)
        {
            AddLog("错误: Spider 服务未初始化");
            return;
        }

        try
        {
            StopServerButton.IsEnabled = false;
            AddLog("正在停止 Spider 服务器...");

            await _spiderService.StopServerAsync();

            AddLog("Spider 服务器已停止");
            await RefreshStatusAsync();
        }
        catch (Exception ex)
        {
            AddLog($"停止失败: {ex.Message}");
        }
        finally
        {
            StopServerButton.IsEnabled = true;
        }
    }

    private async void OnRestartServerClick(object sender, RoutedEventArgs e)
    {
        if (_spiderService == null)
        {
            AddLog("错误: Spider 服务未初始化");
            return;
        }

        try
        {
            AddLog("正在重启 Spider 服务器...");

            await _spiderService.RestartServerAsync();

            AddLog("Spider 服务器重启成功");
            await RefreshStatusAsync();
        }
        catch (Exception ex)
        {
            AddLog($"重启失败: {ex.Message}");
        }
    }

    private async void OnRefreshStatusClick(object sender, RoutedEventArgs e)
    {
        await RefreshStatusAsync();
    }

    private async void OnDetectNodeClick(object sender, RoutedEventArgs e)
    {
        await DetectNodeAsync();
    }

    private void OnOpenCacheFolderClick(object sender, RoutedEventArgs e)
    {
        if (_nodeSourceManager == null)
        {
            AddLog("错误: Node 点播源服务未初始化");
            return;
        }

        try
        {
            var cacheDir = _nodeSourceManager.GetCacheDirectory();

            if (!string.IsNullOrEmpty(cacheDir) && Directory.Exists(cacheDir))
            {
                Process.Start(new ProcessStartInfo
                {
                    FileName = cacheDir,
                    UseShellExecute = true
                });
            }
            else
            {
                AddLog("缓存目录不存在");
            }
        }
        catch (Exception ex)
        {
            AddLog($"打开缓存文件夹失败: {ex.Message}");
        }
    }

    private async void OnClearCacheClick(object sender, RoutedEventArgs e)
    {
        if (_nodeSourceManager == null)
        {
            AddLog("错误: Node 点播源服务未初始化");
            return;
        }

        var dialog = new ContentDialog
        {
            Title = "清除缓存",
            Content = "确定要清除所有 Node 点播源脚本缓存吗？（宿主会先停止）",
            PrimaryButtonText = "确定",
            CloseButtonText = "取消",
            XamlRoot = Content.XamlRoot
        };

        var result = await DialogGate.ShowAsync(dialog);
        if (result == ContentDialogResult.Primary)
        {
            try
            {
                await _nodeSourceManager.StopAsync();
                var cacheDir = _nodeSourceManager.GetCacheDirectory();
                if (Directory.Exists(cacheDir))
                {
                    Directory.Delete(cacheDir, true);
                }

                Directory.CreateDirectory(cacheDir);
                AddLog("缓存已清除");
            }
            catch (Exception ex)
            {
                AddLog($"清除缓存失败: {ex.Message}");
            }
        }
    }

    private void OnClearLogClick(object sender, RoutedEventArgs e)
    {
        _logBuffer.Clear();
        LogText.Text = "暂无日志";
    }

    private async System.Threading.Tasks.Task RefreshStatusAsync()
    {
        if (_spiderService == null)
        {
            ServerStatusText.Text = "服务未初始化";
            ServerPortText.Text = "-";
            LoadedScriptsText.Text = "0";
            StartServerButton.IsEnabled = false;
            StopServerButton.IsEnabled = false;
            return;
        }

        var isRunning = _spiderService.IsServerRunning;
        ServerStatusText.Text = isRunning ? "运行中" : "已停止";
        ServerStatusText.Foreground = isRunning
            ? new Microsoft.UI.Xaml.Media.SolidColorBrush(Microsoft.UI.Colors.Green)
            : new Microsoft.UI.Xaml.Media.SolidColorBrush(Microsoft.UI.Colors.Gray);

        StartServerButton.IsEnabled = !isRunning;
        StopServerButton.IsEnabled = isRunning;

        if (_nodeSourceManager != null)
        {
            try
            {
                CachePathText.Text = _nodeSourceManager.GetCacheDirectory();
            }
            catch
            {
                CachePathText.Text = "获取失败";
            }
        }

        await System.Threading.Tasks.Task.CompletedTask;
    }

    private async System.Threading.Tasks.Task DetectNodeAsync()
    {
        if (_nodeRuntimeService == null)
        {
            NodeVersionText.Text = "Node 运行时服务未初始化";
            NodePathText.Text = "-";
            RuntimeDirText.Text = "-";
            return;
        }

        try
        {
            var isAvailable = await _nodeRuntimeService.IsNodeAvailableAsync();

            if (isAvailable)
            {
                var version = await _nodeRuntimeService.GetNodeVersionAsync();
                var path = await _nodeRuntimeService.GetNodePathAsync();
                var runtimeDir = _nodeRuntimeService.GetRuntimeDirectory();

                NodeVersionText.Text = version;
                NodePathText.Text = path;
                RuntimeDirText.Text = runtimeDir;

                AddLog($"Node.js 检测成功: {version}");
            }
            else
            {
                NodeVersionText.Text = "未检测到";
                NodePathText.Text = "未找到";
                RuntimeDirText.Text = _nodeRuntimeService.GetRuntimeDirectory();

                AddLog("Node.js 未检测到，请确保已安装 Node.js");
            }
        }
        catch (Exception ex)
        {
            NodeVersionText.Text = "检测失败";
            NodePathText.Text = ex.Message;
            AddLog($"Node.js 检测失败: {ex.Message}");
        }
    }

    private void AddLog(string message)
    {
        var timestamp = DateTime.Now.ToString("HH:mm:ss");
        _logBuffer.AppendLine($"[{timestamp}] {message}");
        LogText.Text = _logBuffer.ToString();
    }

    private void OnServiceStarted(object? sender, SpiderServiceEventArgs e)
    {
        DispatcherQueue.TryEnqueue(() =>
        {
            AddLog($"服务事件: {e.Message}");
            _ = RefreshStatusAsync();
        });
    }

    private void OnServiceStopped(object? sender, SpiderServiceEventArgs e)
    {
        DispatcherQueue.TryEnqueue(() =>
        {
            AddLog($"服务事件: {e.Message}");
            _ = RefreshStatusAsync();
        });
    }

    private void OnServiceError(object? sender, SpiderServiceErrorEventArgs e)
    {
        DispatcherQueue.TryEnqueue(() =>
        {
            AddLog($"服务错误: {e.ErrorMessage}");
        });
    }
}

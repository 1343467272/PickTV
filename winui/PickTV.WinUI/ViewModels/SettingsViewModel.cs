using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Microsoft.UI.Xaml;
using PickTV.Core.Services;
using PickTV.Player.Services;
using PickTV.WinUI.Services;
using System;
using System.Collections.ObjectModel;
using System.Diagnostics;
using System.IO;
using System.Threading.Tasks;

namespace PickTV.WinUI.ViewModels;

public partial class SettingsViewModel : ObservableObject
{
    private readonly IConfigService _configService;
    private readonly INextEpisodePreloadService _preload;
    private readonly IMediaCacheServer _mediaCache;

    // 加载期间置 >0：避免把刚读出来的值再写回去，也让开关改动的当下就落盘。
    private int _settingsLoadDepth;

    // 弹幕设置
    [ObservableProperty]
    private bool _isDanmakuEnabled = true;

    [ObservableProperty]
    private double _danmakuOpacity = 1.0;

    [ObservableProperty]
    private double _danmakuSpeed = 1.0;

    [ObservableProperty]
    private int _danmakuFontSize = 25;

    // 播放器设置
    [ObservableProperty]
    private bool _isHardwareAccelEnabled = true;

    [ObservableProperty]
    private bool _autoPlayNext = true;

    [ObservableProperty]
    private bool _rememberPlaybackPosition = true;

    [ObservableProperty]
    private int _skipOpeningSeconds = 0;

    [ObservableProperty]
    private int _skipEndingSeconds = 0;

    // 界面设置
    [ObservableProperty]
    private int _selectedThemeIndex = 0; // 0=跟随系统, 1=浅色, 2=深色

    [ObservableProperty]
    private ObservableCollection<string> _themeOptions = new() { "跟随系统", "浅色主题", "深色主题" };

    [ObservableProperty]
    private bool _useCompactMode = false;

    [ObservableProperty]
    private ObservableCollection<string> _accentOptions = new()
    {
        "默认（蓝）", "紫色", "绿色", "红色", "橙色", "青色"
    };

    [ObservableProperty]
    private int _selectedAccentIndex = 0;

    [ObservableProperty]
    private bool _showCardSubtitle = true;

    [ObservableProperty]
    private bool _showCardBadge = false;

    // 网络设置
    [ObservableProperty]
    private int _requestTimeout = 30;

    [ObservableProperty]
    private int _maxConcurrentRequests = 5;

    [ObservableProperty]
    private bool _useProxy = false;

    [ObservableProperty]
    private string _proxyAddress = string.Empty;

    // Spider 设置
    [ObservableProperty]
    private bool _enableSpider = true;

    [ObservableProperty]
    private int _spiderTimeout = 60;

    [ObservableProperty]
    private string _nodeJsPath = string.Empty;

    /// <summary>把 csp_*（Android dex）蜘蛛转发到手机端执行；默认关闭。</summary>
    [ObservableProperty]
    private bool _useAndroidSpiderProxy = false;

    [ObservableProperty]
    private string _androidSpiderProxyHost = string.Empty;

    // MPV 播放器设置
    [ObservableProperty]
    private string _mpvExePath = string.Empty;

    [ObservableProperty]
    private bool _preferProcessMode = false;

    [ObservableProperty]
    private string _mpvStatus = string.Empty;

    // 一起看（watch party）设置：服务器地址默认留空，由用户填写或从邀请链接带入。
    [ObservableProperty]
    private string _watchPartyServer = string.Empty;

    [ObservableProperty]
    private string _watchPartyNickname = string.Empty;

    // 建房密钥（服务端 CREATE_KEY）；安卓端同样需要它才能建房。
    [ObservableProperty]
    private string _watchPartyCreateKey = string.Empty;

    // 缓存设置
    [ObservableProperty]
    private long _cacheSize = 0;

    [ObservableProperty]
    private int _maxCacheSizeMB = 500;

    [ObservableProperty]
    private int _cacheDays = 7;

    // 预加载下一集
    [ObservableProperty]
    private bool _preloadNext = true;

    [ObservableProperty]
    private int _preloadProgressPercent = 80;

    [ObservableProperty]
    private int _preloadCachePercent = 10;

    [ObservableProperty]
    private string _preloadCacheInfo = string.Empty;

    // 应用信息
    [ObservableProperty]
    private string _appVersion =
        typeof(SettingsViewModel).Assembly.GetName().Version?.ToString(3) ?? "5.5.26";

    [ObservableProperty]
    private string _appDataPath = string.Empty;

    [ObservableProperty]
    private string _statusMessage = string.Empty;

    public SettingsViewModel(IConfigService configService, INextEpisodePreloadService preload, IMediaCacheServer mediaCache)
    {
        _configService = configService;
        _preload = preload;
        _mediaCache = mediaCache;
        _ = LoadSettingsAsync();
        _ = CalculateCacheSizeAsync();
        RefreshPreloadCacheStats();
        AppDataPath = AppPaths.LocalRoot;
    }

    /// <summary>一起看设置诊断日志（%LOCALAPPDATA%\PickTV\watchparty-settings.log）。</summary>
    private static void LogWatchPartySettings(string message)
    {
        try
        {
            var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PickTV");
            Directory.CreateDirectory(dir);
            File.AppendAllText(
                Path.Combine(dir, "watchparty-settings.log"),
                $"[{DateTime.Now:HH:mm:ss.fff}] {message}{Environment.NewLine}",
                System.Text.Encoding.UTF8);
        }
        catch
        {
            // 诊断日志失败不影响设置。
        }
    }

    [RelayCommand]
    private async Task LoadSettingsAsync()
    {
        _settingsLoadDepth++;
        try
        {
            // 弹幕设置
            IsDanmakuEnabled = await _configService.GetAsync("Danmaku.Enabled", true);
            DanmakuOpacity = await _configService.GetAsync("Danmaku.Opacity", 1.0);
            DanmakuSpeed = await _configService.GetAsync("Danmaku.Speed", 1.0);
            DanmakuFontSize = await _configService.GetAsync("Danmaku.FontSize", 25);

            // 播放器设置
            IsHardwareAccelEnabled = await _configService.GetAsync("Player.HardwareAccel", true);
            AutoPlayNext = await _configService.GetAsync("Player.AutoPlayNext", true);
            RememberPlaybackPosition = await _configService.GetAsync("Player.RememberPosition", true);
            SkipOpeningSeconds = await _configService.GetAsync("Player.SkipOpening", 0);
            SkipEndingSeconds = await _configService.GetAsync("Player.SkipEnding", 0);

            // 界面设置
            SelectedThemeIndex = await _configService.GetAsync("UI.Theme", 0);
            UseCompactMode = await _configService.GetAsync("UI.CompactMode", false);
            SelectedAccentIndex = await _configService.GetAsync("UI.AccentIndex", 0);
            ShowCardSubtitle = await _configService.GetAsync("UI.ShowCardSubtitle", true);
            ShowCardBadge = await _configService.GetAsync("UI.ShowCardBadge", false);

            // 网络设置
            RequestTimeout = await _configService.GetAsync("Network.Timeout", 30);
            MaxConcurrentRequests = await _configService.GetAsync("Network.MaxConcurrent", 5);
            UseProxy = await _configService.GetAsync("Network.UseProxy", false);
            ProxyAddress = await _configService.GetAsync("Network.ProxyAddress", string.Empty) ?? string.Empty;

            // Spider 设置
            EnableSpider = await _configService.GetAsync("Spider.Enabled", true);
            SpiderTimeout = await _configService.GetAsync("Spider.Timeout", 60);
            NodeJsPath = await _configService.GetAsync("Spider.NodePath", string.Empty) ?? string.Empty;
            UseAndroidSpiderProxy = await _configService.GetAsync(AndroidSpiderProxySettings.EnabledKey, false);
            AndroidSpiderProxyHost = await _configService.GetAsync(AndroidSpiderProxySettings.HostKey, string.Empty) ?? string.Empty;
            AndroidSpiderProxySettings.Configure(UseAndroidSpiderProxy, AndroidSpiderProxyHost);

            // MPV 播放器设置
            MpvExePath = await _configService.GetAsync("Player.MpvPath", string.Empty) ?? string.Empty;
            PreferProcessMode = await _configService.GetAsync("Player.PreferProcessMode", true);

            // 一起看设置
            WatchPartyServer = await _configService.GetAsync("WatchParty.Server", string.Empty) ?? string.Empty;
            WatchPartyNickname = await _configService.GetAsync("WatchParty.Nickname", string.Empty) ?? string.Empty;
            WatchPartyCreateKey = await _configService.GetAsync("WatchParty.CreateKey", string.Empty) ?? string.Empty;
            LogWatchPartySettings($"load server='{WatchPartyServer}' nickname='{WatchPartyNickname}' createKey={(string.IsNullOrEmpty(WatchPartyCreateKey) ? "(空)" : "(已设置)")}");
            try { MpvStatus = DescribeMpvAvailability(MpvPlayerFactory.Detect()); }
            catch (Exception detectEx) { MpvStatus = "检测播放内核失败：" + detectEx.Message; }

            // 缓存设置
            MaxCacheSizeMB = await _configService.GetAsync("Cache.MaxSizeMB", 500);
            CacheDays = await _configService.GetAsync("Cache.Days", 7);

            // 预加载下一集
            PreloadNext = await _configService.GetAsync("Preload.Enabled", true);
            PreloadProgressPercent = await _configService.GetAsync("Preload.ProgressPercent", 80);
            PreloadCachePercent = await _configService.GetAsync("Preload.CachePercent", 10);
            RefreshPreloadCacheStats();
        }
        catch (Exception ex)
        {
            StatusMessage = $"加载设置失败: {ex.Message}";
        }
        finally
        {
            _settingsLoadDepth--;
        }
    }

    /// <summary>
    /// 安卓蜘蛛代理的开关/地址一改动就立即落盘并生效（对齐用户对开关的直觉），
    /// 不必再滚到页面底部点「保存设置」——否则改完再进设置页会看到开关又回到默认的关闭。
    /// </summary>
    partial void OnUseAndroidSpiderProxyChanged(bool value) => QueueAndroidSpiderProxyAutoSave();

    partial void OnAndroidSpiderProxyHostChanged(string value) => QueueAndroidSpiderProxyAutoSave();

    private void QueueAndroidSpiderProxyAutoSave()
    {
        if (_settingsLoadDepth > 0) return;
        _ = SaveAndroidSpiderProxyAsync();
    }

    private async Task SaveAndroidSpiderProxyAsync()
    {
        try
        {
            await _configService.SetAsync(AndroidSpiderProxySettings.EnabledKey, UseAndroidSpiderProxy);
            await _configService.SetAsync(AndroidSpiderProxySettings.HostKey, AndroidSpiderProxyHost?.Trim() ?? string.Empty);
            AndroidSpiderProxySettings.Configure(UseAndroidSpiderProxy, AndroidSpiderProxyHost);
            StatusMessage = !UseAndroidSpiderProxy
                ? "安卓蜘蛛代理已关闭"
                : string.IsNullOrWhiteSpace(AndroidSpiderProxyHost)
                    ? "已开启安卓蜘蛛代理，请填入安卓设备地址"
                    : "安卓蜘蛛代理已保存";
        }
        catch (Exception ex)
        {
            StatusMessage = $"保存安卓蜘蛛代理设置失败: {ex.Message}";
        }
    }

    [RelayCommand]
    private async Task SaveSettingsAsync()
    {
        try
        {
            // 弹幕设置
            await _configService.SetAsync("Danmaku.Enabled", IsDanmakuEnabled);
            await _configService.SetAsync("Danmaku.Opacity", DanmakuOpacity);
            await _configService.SetAsync("Danmaku.Speed", DanmakuSpeed);
            await _configService.SetAsync("Danmaku.FontSize", DanmakuFontSize);

            // 播放器设置
            await _configService.SetAsync("Player.HardwareAccel", IsHardwareAccelEnabled);
            await _configService.SetAsync("Player.AutoPlayNext", AutoPlayNext);
            await _configService.SetAsync("Player.RememberPosition", RememberPlaybackPosition);
            await _configService.SetAsync("Player.SkipOpening", SkipOpeningSeconds);
            await _configService.SetAsync("Player.SkipEnding", SkipEndingSeconds);

            // 界面设置
            await _configService.SetAsync("UI.Theme", SelectedThemeIndex);
            await _configService.SetAsync("UI.CompactMode", UseCompactMode);
            await _configService.SetAsync("UI.AccentIndex", SelectedAccentIndex);
            await _configService.SetAsync("UI.ShowCardSubtitle", ShowCardSubtitle);
            await _configService.SetAsync("UI.ShowCardBadge", ShowCardBadge);
            UiPreferences.ShowCardSubtitle = ShowCardSubtitle;
            UiPreferences.ShowCardBadge = ShowCardBadge;

            // 网络设置
            await _configService.SetAsync("Network.Timeout", RequestTimeout);
            await _configService.SetAsync("Network.MaxConcurrent", MaxConcurrentRequests);
            await _configService.SetAsync("Network.UseProxy", UseProxy);
            await _configService.SetAsync("Network.ProxyAddress", ProxyAddress);

            // 代理开关/地址立即应用到媒体缓存代理的回源请求，无需重启。
            await _mediaCache.LoadNetworkOptionsAsync(_configService);

            // Spider 设置
            await _configService.SetAsync("Spider.Enabled", EnableSpider);
            await _configService.SetAsync("Spider.Timeout", SpiderTimeout);
            await _configService.SetAsync("Spider.NodePath", NodeJsPath);
            await _configService.SetAsync(AndroidSpiderProxySettings.EnabledKey, UseAndroidSpiderProxy);
            await _configService.SetAsync(AndroidSpiderProxySettings.HostKey, AndroidSpiderProxyHost?.Trim() ?? string.Empty);
            // 立即生效，无需重启
            AndroidSpiderProxySettings.Configure(UseAndroidSpiderProxy, AndroidSpiderProxyHost);

            // MPV 播放器设置：同时立即生效，无需重启
            await _configService.SetAsync("Player.MpvPath", MpvExePath ?? string.Empty);
            await _configService.SetAsync("Player.PreferProcessMode", PreferProcessMode);
            MpvPlayerFactory.ConfiguredPath = string.IsNullOrWhiteSpace(MpvExePath) ? null : MpvExePath!.Trim();
            MpvPlayerFactory.PreferProcessMode = PreferProcessMode;

            // 一起看设置
            LogWatchPartySettings($"save server='{WatchPartyServer}' nickname='{WatchPartyNickname}' createKey={(string.IsNullOrEmpty(WatchPartyCreateKey) ? "(空)" : "(已设置)")}");
            await _configService.SetAsync("WatchParty.Server", WatchPartyServer?.Trim() ?? string.Empty);
            await _configService.SetAsync("WatchParty.Nickname", WatchPartyNickname?.Trim() ?? string.Empty);
            await _configService.SetAsync("WatchParty.CreateKey", WatchPartyCreateKey?.Trim() ?? string.Empty);

            // 缓存设置
            await _configService.SetAsync("Cache.MaxSizeMB", MaxCacheSizeMB);
            await _configService.SetAsync("Cache.Days", CacheDays);

            // 预加载下一集：写盘后立刻重载，使开关即时生效
            await _configService.SetAsync("Preload.Enabled", PreloadNext);
            await _configService.SetAsync("Preload.ProgressPercent", PreloadProgressPercent);
            await _configService.SetAsync("Preload.CachePercent", PreloadCachePercent);
            await _preload.LoadOptionsAsync();

            StatusMessage = "设置已保存";
        }
        catch (Exception ex)
        {
            StatusMessage = $"保存设置失败: {ex.Message}";
        }
    }

    [RelayCommand]
    private async Task ResetSettingsAsync()
    {
        // 弹幕设置
        IsDanmakuEnabled = true;
        DanmakuOpacity = 1.0;
        DanmakuSpeed = 1.0;
        DanmakuFontSize = 25;

        // 播放器设置
        IsHardwareAccelEnabled = true;
        AutoPlayNext = true;
        RememberPlaybackPosition = true;
        SkipOpeningSeconds = 0;
        SkipEndingSeconds = 0;

        // 界面设置
        SelectedThemeIndex = 0;
        UseCompactMode = false;
        SelectedAccentIndex = 0;
        ShowCardSubtitle = true;
        ShowCardBadge = false;

        // 网络设置
        RequestTimeout = 30;
        MaxConcurrentRequests = 5;
        UseProxy = false;
        ProxyAddress = string.Empty;

        // Spider 设置
        EnableSpider = true;
        SpiderTimeout = 60;
        NodeJsPath = string.Empty;
        UseAndroidSpiderProxy = false;
        AndroidSpiderProxyHost = string.Empty;

        // MPV 播放器设置
        MpvExePath = string.Empty;
        PreferProcessMode = true;
        MpvStatus = string.Empty;

        // 缓存设置
        MaxCacheSizeMB = 500;
        CacheDays = 7;

        // 预加载下一集
        PreloadNext = true;
        PreloadProgressPercent = 80;
        PreloadCachePercent = 10;

        await SaveSettingsAsync();
        StatusMessage = "设置已重置为默认值";
    }

    [RelayCommand]
    private void OpenAbout()
    {
        StatusMessage = "关于对话框功能待实现";
    }

    [RelayCommand]
    private void OpenLogs()
    {
        try
        {
            var logsPath = AppPaths.LogsDirectory;
            if (Directory.Exists(logsPath))
            {
                Process.Start(new ProcessStartInfo
                {
                    FileName = logsPath,
                    UseShellExecute = true
                });
            }
            else
            {
                StatusMessage = "日志文件夹不存在";
            }
        }
        catch (Exception ex)
        {
            StatusMessage = $"打开日志文件夹失败: {ex.Message}";
        }
    }

    [RelayCommand]
    private void OpenDataFolder()
    {
        try
        {
            var dataPath = AppPaths.LocalRoot;
            Process.Start(new ProcessStartInfo
            {
                FileName = dataPath,
                UseShellExecute = true
            });
        }
        catch (Exception ex)
        {
            StatusMessage = $"打开数据文件夹失败: {ex.Message}";
        }
    }

    /// <summary>选择 mpv.exe（非打包应用必须给 FileOpenPicker 指定窗口句柄）。</summary>
    [RelayCommand]
    private async Task BrowseMpvExeAsync()
    {
        try
        {
            var picker = new Windows.Storage.Pickers.FileOpenPicker
            {
                SuggestedStartLocation = Windows.Storage.Pickers.PickerLocationId.ComputerFolder
            };
            picker.FileTypeFilter.Add(".exe");

            var window = App.Current.MainWindow;
            if (window != null)
            {
                var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(window);
                WinRT.Interop.InitializeWithWindow.Initialize(picker, hwnd);
            }

            var file = await picker.PickSingleFileAsync();
            if (file != null)
            {
                MpvExePath = file.Path;
                MpvStatus = $"已选择：{file.Path}";
            }
        }
        catch (Exception ex)
        {
            MpvStatus = $"选择 mpv.exe 失败：{ex.Message}";
        }
    }

    /// <summary>自动检测并把结果回填到路径框。</summary>
    [RelayCommand]
    private void AutoDetectMpv()
    {
        try
        {
            var saved = MpvPlayerFactory.ConfiguredPath;
            var savedPrefer = MpvPlayerFactory.PreferProcessMode;

            MpvPlayerFactory.ConfiguredPath = null;
            MpvPlayerFactory.PreferProcessMode = PreferProcessMode;

            var availability = MpvPlayerFactory.Detect();

            MpvPlayerFactory.ConfiguredPath = saved;
            MpvPlayerFactory.PreferProcessMode = savedPrefer;

            if (availability.IsAvailable)
            {
                MpvExePath = availability.ExecutablePath ?? MpvExePath;
                MpvStatus = DescribeMpvAvailability(availability);
            }
            else
            {
                MpvStatus = "未检测到 mpv：" + (availability.Error ?? "未知原因");
            }
        }
        catch (Exception ex)
        {
            MpvStatus = $"检测失败：{ex.Message}";
        }
    }

    /// <summary>按当前路径框内容测试 mpv 是否可用。</summary>
    [RelayCommand]
    private void TestMpv()
    {
        try
        {
            var path = MpvExePath?.Trim();
            MpvPlayerFactory.ConfiguredPath = string.IsNullOrWhiteSpace(path) ? null : path;
            MpvPlayerFactory.PreferProcessMode = PreferProcessMode;

            var availability = MpvPlayerFactory.Detect();
            MpvStatus = availability.IsAvailable
                ? "✓ " + DescribeMpvAvailability(availability)
                : "✗ " + (availability.Error ?? "未找到可用的 mpv");
        }
        catch (Exception ex)
        {
            MpvStatus = $"测试失败：{ex.Message}";
        }
    }

    [RelayCommand]
    private void ClearMpvPath()
    {
        MpvExePath = string.Empty;
        MpvPlayerFactory.ConfiguredPath = null;
        MpvStatus = "已清除，将自动检测 mpv";
    }

    private static string DescribeMpvAvailability(MpvAvailability availability)
    {
        var mode = availability.Mode == MpvPlayerMode.LibMpv
            ? "libmpv (mpv-2.dll)"
            : "mpv.exe (进程模式)";
        var target = availability.LibraryPath ?? availability.ExecutablePath ?? "(未知路径)";
        var version = string.IsNullOrWhiteSpace(availability.Version) ? string.Empty : $" | {availability.Version}";
        return $"{mode} → {target}{version}";
    }

    partial void OnPreferProcessModeChanged(bool value)
    {
        // 立即生效，无需点保存
        MpvPlayerFactory.PreferProcessMode = value;
    }

    partial void OnShowCardSubtitleChanged(bool value)
    {
        UiPreferences.ShowCardSubtitle = value;
    }

    partial void OnShowCardBadgeChanged(bool value)
    {
        UiPreferences.ShowCardBadge = value;
    }

    [RelayCommand]
    private async Task ClearCacheAsync()
    {
        try
        {
            var cachePath = AppPaths.CacheDirectory;
            if (Directory.Exists(cachePath))
            {
                Directory.Delete(cachePath, true);
                Directory.CreateDirectory(cachePath);
                await CalculateCacheSizeAsync();
                StatusMessage = "缓存已清除";
            }
            else
            {
                StatusMessage = "缓存文件夹不存在";
            }
        }
        catch (Exception ex)
        {
            StatusMessage = $"清除缓存失败: {ex.Message}";
        }
    }

    [RelayCommand]
    private void ClearPreloadCache()
    {
        try
        {
            var removed = _preload.Cache.Clear();
            _mediaCache.Clear();
            RefreshPreloadCacheStats();
            StatusMessage = $"预加载缓存已清除（{removed} 条）";
        }
        catch (Exception ex)
        {
            StatusMessage = $"清除预加载缓存失败: {ex.Message}";
        }
    }

    private void RefreshPreloadCacheStats()
    {
        try
        {
            var stats = _preload.Cache.GetStats();
            PreloadCacheInfo = $"预加载缓存：{stats.Count} 条 / {FormatBytes(stats.SizeBytes)}；媒体内容缓存 {FormatBytes(_mediaCache.GetCacheSizeBytes())}";
        }
        catch
        {
            PreloadCacheInfo = string.Empty;
        }
    }

    private static string FormatBytes(long bytes)
    {
        if (bytes < 1024) return $"{bytes} B";
        if (bytes < 1024 * 1024) return $"{bytes / 1024.0:F1} KB";
        return $"{bytes / (1024.0 * 1024.0):F1} MB";
    }

    [RelayCommand]
    private async Task CalculateCacheSizeAsync()
    {
        try
        {
            var cachePath = AppPaths.CacheDirectory;
            if (Directory.Exists(cachePath))
            {
                var dirInfo = new DirectoryInfo(cachePath);
                long size = 0;
                foreach (var file in dirInfo.GetFiles("*", SearchOption.AllDirectories))
                {
                    size += file.Length;
                }
                CacheSize = size / (1024 * 1024); // Convert to MB
            }
            else
            {
                CacheSize = 0;
            }
        }
        catch (Exception ex)
        {
            StatusMessage = $"计算缓存大小失败: {ex.Message}";
        }
        await Task.CompletedTask;
    }

    partial void OnSelectedThemeIndexChanged(int value)
    {
        ApplyTheme(value);
    }

    /// <summary>预置的强调色（ARGB）。</summary>
    private static readonly uint[] AccentPalette =
    {
        0xFF0078D4, // 默认蓝
        0xFF8B5CF6, // 紫
        0xFF107C10, // 绿
        0xFFE81123, // 红
        0xFFF7630C, // 橙
        0xFF00B7C3  // 青
    };

    partial void OnSelectedAccentIndexChanged(int value)
    {
        if (value < 0 || value >= AccentPalette.Length)
        {
            return;
        }

        var argb = AccentPalette[value];
        ApplyAccentColor(Windows.UI.Color.FromArgb(
            (byte)((argb >> 24) & 0xFF),
            (byte)((argb >> 16) & 0xFF),
            (byte)((argb >> 8) & 0xFF),
            (byte)(argb & 0xFF)));
    }

    /// <summary>覆盖应用级 SystemAccentColor 资源（与 ThemeService 相同做法）。</summary>
    private static void ApplyAccentColor(Windows.UI.Color color)
    {
        try
        {
            var resources = Application.Current.Resources;
            resources["SystemAccentColor"] = color;
            resources["SystemAccentColorLight1"] = BlendAccent(color, 0.2f, true);
            resources["SystemAccentColorLight2"] = BlendAccent(color, 0.4f, true);
            resources["SystemAccentColorLight3"] = BlendAccent(color, 0.6f, true);
            resources["SystemAccentColorDark1"] = BlendAccent(color, 0.2f, false);
            resources["SystemAccentColorDark2"] = BlendAccent(color, 0.4f, false);
            resources["SystemAccentColorDark3"] = BlendAccent(color, 0.6f, false);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"应用强调色失败: {ex.Message}");
        }
    }

    private static Windows.UI.Color BlendAccent(Windows.UI.Color color, float amount, bool lighten)
    {
        return lighten
            ? Windows.UI.Color.FromArgb(
                color.A,
                (byte)Math.Min(255, color.R + (255 - color.R) * amount),
                (byte)Math.Min(255, color.G + (255 - color.G) * amount),
                (byte)Math.Min(255, color.B + (255 - color.B) * amount))
            : Windows.UI.Color.FromArgb(
                color.A,
                (byte)(color.R * (1 - amount)),
                (byte)(color.G * (1 - amount)),
                (byte)(color.B * (1 - amount)));
    }

    private void ApplyTheme(int themeIndex)
    {
        if (App.Current.MainWindow == null) return;

        var theme = themeIndex switch
        {
            1 => ElementTheme.Light,
            2 => ElementTheme.Dark,
            _ => ElementTheme.Default
        };

        if (App.Current.MainWindow.Content is FrameworkElement rootElement)
        {
            rootElement.RequestedTheme = theme;
        }
    }
}

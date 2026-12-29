using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using PickTV.Core.Services;
using PickTV.Player.Services;
using PickTV.Player.Scripting;
using PickTV.WinUI.Services;
using PickTV.WinUI.ViewModels;
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading.Tasks;

namespace PickTV.WinUI.Controls;

public sealed partial class MediaPlayerControl : UserControl
{
    private IMpvPlayer? _mpvPlayer;
    private MpvEmbeddedSurface? _surface;
    private MpvConfigManager? _configManager;
    private MpvScriptManager? _scriptManager;
    private LuaBridge? _luaBridge;
    private PickTV.Player.Audio.AudioManager? _audioManager;
    private PickTV.Player.Video.ShaderManager? _shaderManager;
    private PickTV.Player.Video.ColorManager? _colorManager;
    private bool _isPlaying;
    private bool _isUserSeeking;
    private DispatcherTimer? _updateTimer;

    // 字幕：搜索 / 设置 / Token
    private SubtitleSearchService? _subtitleSearchService;
    private SubtitleSettingsService? _subtitleSettingsService;
    private SubtitleTokenService? _subtitleTokenService;
    private SubtitleSearchViewModel? _subtitleSearch;
    private SubtitleProviderRegistry? _subtitleProviders;
    private bool _subtitleSourceSyncing;
    private SubtitleSettingsViewModel? _subtitleSettings;
    private bool _suppressSubtitleSettingsEvents;
    private bool _subtitleFeaturesReady;

    /// <summary>当前影片标题；由宿主页面设置，作为在线字幕搜索的默认关键字。</summary>
    public string? MediaTitle { get; set; }

    public MediaPlayerControl()
    {
        InitializeComponent();
        InitializePlayer();

        // 添加键盘快捷键支持
        this.KeyDown += OnKeyDown;
        this.Unloaded += OnControlUnloaded;
    }

    private void OnKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (_mpvPlayer == null) return;

        switch (e.Key)
        {
            case Windows.System.VirtualKey.Space:
                TogglePlayPause();
                e.Handled = true;
                break;
            case Windows.System.VirtualKey.Left:
                _mpvPlayer.Seek(_mpvPlayer.GetPosition() - 5);
                e.Handled = true;
                break;
            case Windows.System.VirtualKey.Right:
                _mpvPlayer.Seek(_mpvPlayer.GetPosition() + 5);
                e.Handled = true;
                break;
            case Windows.System.VirtualKey.Up:
                AdjustVolume(5);
                e.Handled = true;
                break;
            case Windows.System.VirtualKey.Down:
                AdjustVolume(-5);
                e.Handled = true;
                break;
            case Windows.System.VirtualKey.F:
                ToggleFullscreen();
                e.Handled = true;
                break;
            case Windows.System.VirtualKey.S:
                TakeScreenshot();
                e.Handled = true;
                break;
        }
    }

    private void TogglePlayPause()
    {
        if (_isPlaying)
        {
            _mpvPlayer?.Pause();
        }
        else
        {
            _mpvPlayer?.Play();
        }
    }

    private int _lastVolume = 100;

    private void AdjustVolume(int delta)
    {
        if (_mpvPlayer == null) return;

        // 进程模式无法同步读取 volume，本地维护一个音量值，避免每次从 0 重新计算。
        _lastVolume = Math.Clamp(_lastVolume + delta, 0, 100);
        _mpvPlayer.SetProperty("volume", _lastVolume);
        UpdateVolumeIcon(_lastVolume);
    }

    private void UpdateVolumeIcon(int volume)
    {
        VolumeIcon.Glyph = volume switch
        {
            0 => "", // 静音
            <= 33 => "", // 低音量
            <= 66 => "", // 中音量
            _ => "" // 高音量
        };
    }

    private bool _isFullscreen = false;

    private void ToggleFullscreen()
    {
        var appWindow = App.Current.MainWindow;
        if (appWindow == null) return;

        _isFullscreen = !_isFullscreen;

        if (_isFullscreen)
        {
            // 进入全屏
            FullscreenIcon.Glyph = ""; // 退出全屏图标
        }
        else
        {
            // 退出全屏
            FullscreenIcon.Glyph = ""; // 全屏图标
        }

        FullscreenChanged?.Invoke(this, _isFullscreen);
    }

    public event EventHandler<bool>? FullscreenChanged;

    private async void InitializePlayer()
    {
        try
        {
            // 使用工厂创建 MPV 播放器（自动选择 DLL 或进程模式）
            _mpvPlayer = MpvPlayerFactory.Create();

            // 创建配置管理器
            _configManager = new MpvConfigManager(_mpvPlayer);

            // 等待控件加载完成后获取窗口句柄
            this.Loaded += OnControlLoaded;

            // 设置事件处理
            _mpvPlayer.PositionChanged += OnPositionChanged;
            _mpvPlayer.DurationChanged += OnDurationChanged;
            _mpvPlayer.EndReached += OnEndReached;
            _mpvPlayer.ErrorOccurred += OnErrorOccurred;
            _mpvPlayer.PauseChanged += OnPauseChanged;

            // 启动更新定时器
            _updateTimer = new DispatcherTimer
            {
                Interval = TimeSpan.FromMilliseconds(500)
            };
            _updateTimer.Tick += OnUpdateTimerTick;
            _updateTimer.Start();
        }
        catch (Exception ex)
        {
            ShowError($"播放器初始化失败: {ex.Message}");
        }
    }

    private async void OnControlLoaded(object sender, RoutedEventArgs e)
    {
        try
        {
            if (_mpvPlayer == null)
            {
                // Unloaded 已释放播放器（同一实例被复用）；新实例会在构造函数里重新创建。
                return;
            }

            // 与 VodPlayerPage 统一：只读 bundle 配置 + 状态目录 + uosc/uosc_danmaku + 快速起播缓冲
            var launchOptions = new MpvLaunchOptions
            {
                StartBufferMs = App.Current.Services.GetService(typeof(StartupSettingsService)) is StartupSettingsService startup
                    ? startup.Options.StartBufferMs
                    : null,
            };
            launchOptions.ApplyTo(_mpvPlayer!);

            // 用本控件自己的子宿主窗口嵌入 mpv（与 VodPlayerPage 一致），避免视频铺满整个窗口。
            var mainWindow = App.Current.MainWindow!;
            var fallbackHandle = WinRT.Interop.WindowNative.GetWindowHandle(mainWindow);
            _surface = new MpvEmbeddedSurface();
            if (!_surface.Create(VideoContainer, mainWindow, _mpvPlayer!))
            {
                _surface.Dispose();
                _surface = null;
            }

            // 初始化 MPV 渲染
            _mpvPlayer?.Initialize(_surface is { IsCreated: true } surface ? surface.Handle : fallbackHandle);

            // 初始化脚本系统（bundle/scripts 由 mpv 通过 --config-dir 自动加载）
            var configDir = _configManager!.GetConfigDirectory();
            _scriptManager = new MpvScriptManager(_mpvPlayer!, configDir);
            _scriptManager.Initialize();

            // 初始化 Lua 桥接
            _luaBridge = new LuaBridge(_mpvPlayer!, _scriptManager);

            // 初始化音视频管理器
            _audioManager = new PickTV.Player.Audio.AudioManager(_mpvPlayer!);
            _shaderManager = new PickTV.Player.Video.ShaderManager(_mpvPlayer!, configDir);
            _colorManager = new PickTV.Player.Video.ColorManager(_mpvPlayer!);

            InitializeSubtitleFeatures();

            System.Diagnostics.Debug.WriteLine("播放器完全初始化");
        }
        catch (Exception ex)
        {
            ShowError($"MPV 渲染初始化失败: {ex.Message}");
        }
    }

    public void LoadMedia(string url)
    {
        _ = LoadMediaAsync(url);
    }

    public async Task LoadMediaAsync(string url)
    {
        try
        {
            LoadingOverlay.Visibility = Visibility.Visible;
            _mpvPlayer?.LoadMedia(url);
        }
        catch (Exception ex)
        {
            ShowError($"加载媒体失败: {ex.Message}");
        }
    }

    public void Play()
    {
        _mpvPlayer?.Play();
        _isPlaying = true;
        PlayPauseIcon.Glyph = ""; // 暂停图标
        LoadingOverlay.Visibility = Visibility.Collapsed;
    }

    public void Pause()
    {
        _mpvPlayer?.Pause();
        _isPlaying = false;
        PlayPauseIcon.Glyph = ""; // 播放图标
    }

    public void Stop()
    {
        _mpvPlayer?.Stop();
        _isPlaying = false;
        PlayPauseIcon.Glyph = "";
        ProgressSlider.Value = 0;
        TimeDisplay.Text = "00:00 / 00:00";
    }

    private void OnPlayPauseClick(object sender, RoutedEventArgs e)
    {
        if (_isPlaying)
            Pause();
        else
            Play();
    }

    private void OnProgressChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        if (_isUserSeeking && _mpvPlayer != null)
        {
            var duration = _mpvPlayer.GetDuration();
            var position = (e.NewValue / 100.0) * duration;
            _mpvPlayer.Seek(position);
        }
    }

    private void OnProgressPointerPressed(object sender, PointerRoutedEventArgs e)
    {
        _isUserSeeking = true;
    }

    private void OnProgressPointerReleased(object sender, PointerRoutedEventArgs e)
    {
        _isUserSeeking = false;
    }

    private void OnVolumeClick(object sender, RoutedEventArgs e)
    {
        // TODO: 显示音量滑块
    }

    private void OnSettingsClick(object sender, RoutedEventArgs e)
    {
        // TODO: 显示播放器设置
    }

    private void OnSpeedClick(object sender, RoutedEventArgs e)
    {
        SpeedPanel.Visibility = SpeedPanel.Visibility == Visibility.Visible
            ? Visibility.Collapsed
            : Visibility.Visible;
    }

    private void OnSpeedSelected(object sender, RoutedEventArgs e)
    {
        if (sender is Button button && button.Tag is string speedStr)
        {
            if (double.TryParse(speedStr, out double speed))
            {
                _mpvPlayer?.SetProperty("speed", speed);
                SpeedText.Text = $"{speed}x";
                SpeedPanel.Visibility = Visibility.Collapsed;
            }
        }
    }

    private void OnPlaylistClick(object sender, RoutedEventArgs e)
    {
        PlaylistPanel.Visibility = PlaylistPanel.Visibility == Visibility.Visible
            ? Visibility.Collapsed
            : Visibility.Visible;
    }

    private void OnPlaylistItemClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button button && button.Tag != null)
        {
            PlaylistItemSelected?.Invoke(this, button.Tag);
            PlaylistPanel.Visibility = Visibility.Collapsed;
        }
    }

    public event EventHandler<object>? PlaylistItemSelected;

    public void SetPlaylist(System.Collections.IEnumerable playlist)
    {
        PlaylistItems.ItemsSource = playlist;
    }

    private void OnFullscreenClick(object sender, RoutedEventArgs e)
    {
        ToggleFullscreen();
    }

    private void OnSubtitleClick(object sender, RoutedEventArgs e)
    {
        LoadSubtitleTracks();
        SubtitlePanel.Visibility = SubtitlePanel.Visibility == Visibility.Visible
            ? Visibility.Collapsed
            : Visibility.Visible;
        AudioTrackPanel.Visibility = Visibility.Collapsed;
    }

    private void OnAudioTrackClick(object sender, RoutedEventArgs e)
    {
        LoadAudioTracks();
        AudioTrackPanel.Visibility = AudioTrackPanel.Visibility == Visibility.Visible
            ? Visibility.Collapsed
            : Visibility.Visible;
        SubtitlePanel.Visibility = Visibility.Collapsed;
    }

    private void LoadSubtitleTracks()
    {
        if (_mpvPlayer == null) return;

        try
        {
            var trackCountStr = _mpvPlayer.GetPropertyString("track-list/count");
            if (!int.TryParse(trackCountStr, out int trackCount)) return;

            var subtitles = new System.Collections.ObjectModel.ObservableCollection<TrackInfo>();

            foreach (var track in ReadEmbeddedSubtitleTracks())
            {
                var suffix = track.Forced ? " · forced" : track.Default ? " · 默认" : string.Empty;
                var title = string.IsNullOrWhiteSpace(track.Title)
                    ? $"字幕 {track.Id}" + (string.IsNullOrWhiteSpace(track.Lang) ? string.Empty : $" ({track.Lang})")
                    : track.Title!;
                subtitles.Add(new TrackInfo
                {
                    Id = track.Id.ToString(),
                    Title = title + suffix
                });
            }

            SubtitleTracks.ItemsSource = subtitles;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"加载字幕轨道失败: {ex.Message}");
        }
    }

    private void LoadAudioTracks()
    {
        if (_mpvPlayer == null) return;

        try
        {
            var trackCountStr = _mpvPlayer.GetPropertyString("track-list/count");
            if (!int.TryParse(trackCountStr, out int trackCount)) return;

            var audioTracks = new System.Collections.ObjectModel.ObservableCollection<TrackInfo>();

            for (int i = 0; i < trackCount; i++)
            {
                var typeStr = _mpvPlayer.GetPropertyString($"track-list/{i}/type");
                if (typeStr == "audio")
                {
                    var idStr = _mpvPlayer.GetPropertyString($"track-list/{i}/id");
                    var title = _mpvPlayer.GetPropertyString($"track-list/{i}/title");
                    var lang = _mpvPlayer.GetPropertyString($"track-list/{i}/lang");

                    audioTracks.Add(new TrackInfo
                    {
                        Id = idStr,
                        Title = !string.IsNullOrEmpty(title) ? title : $"音轨 {i + 1} ({lang})"
                    });
                }
            }

            AudioTracks.ItemsSource = audioTracks;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"加载音轨失败: {ex.Message}");
        }
    }

    private void OnSubtitleSelected(object sender, RoutedEventArgs e)
    {
        if (sender is Button button && _mpvPlayer != null)
        {
            var trackId = button.Tag?.ToString();
            if (trackId == "-1")
            {
                _mpvPlayer.SetProperty("sid", "no");
            }
            else
            {
                _mpvPlayer.SetProperty("sid", trackId);
            }

            // 切换主字幕后重新评估内嵌轨自动副字幕。
            EvaluateAutoSecondary();
            LoadSubtitleTracks();
            SubtitlePanel.Visibility = Visibility.Collapsed;
        }
    }

    private void OnSecondarySubtitleSelected(object sender, RoutedEventArgs e)
    {
        if (sender is Button button && _mpvPlayer != null)
        {
            var trackId = button.Tag?.ToString();
            if (string.Equals(trackId, "-1", StringComparison.Ordinal))
            {
                _mpvPlayer.SetProperty("secondary-sid", "no");
            }
            else if (!string.IsNullOrWhiteSpace(trackId))
            {
                _mpvPlayer.SetProperty("secondary-sid", trackId!);
            }

            SubtitlePanel.Visibility = Visibility.Collapsed;
        }
    }

    private void OnAudioTrackSelected(object sender, RoutedEventArgs e)
    {
        if (sender is Button button && _mpvPlayer != null)
        {
            var trackId = button.Tag?.ToString();
            _mpvPlayer.SetProperty("aid", trackId);
            AudioTrackPanel.Visibility = Visibility.Collapsed;
        }
    }

    private void OnLoadExternalSubtitle(object sender, RoutedEventArgs e)
    {
        _ = LoadExternalSubtitleAsync();
    }

    private async Task LoadExternalSubtitleAsync()
    {
        try
        {
            var picker = new Windows.Storage.Pickers.FileOpenPicker();
            picker.FileTypeFilter.Add(".srt");
            picker.FileTypeFilter.Add(".ass");
            picker.FileTypeFilter.Add(".ssa");
            picker.FileTypeFilter.Add(".vtt");
            // 放宽到 mpv 原生支持的全部文本字幕格式（含 TTML/DFXP）
            picker.FileTypeFilter.Add(".ttml");
            picker.FileTypeFilter.Add(".dfxp");
            picker.FileTypeFilter.Add(".xml");

            var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(App.Current.MainWindow);
            WinRT.Interop.InitializeWithWindow.Initialize(picker, hwnd);

            var file = await picker.PickSingleFileAsync();
            if (file != null && _mpvPlayer != null)
            {
                _mpvPlayer.Command(new[] { "sub-add", file.Path });
                SubtitlePanel.Visibility = Visibility.Collapsed;
                System.Diagnostics.Debug.WriteLine($"已加载外挂字幕: {file.Path}");
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"加载外挂字幕失败: {ex.Message}");
        }
    }

    private void OnPipClick(object sender, RoutedEventArgs e)
    {
        _ = EnterPictureInPictureAsync();
    }

    private async Task EnterPictureInPictureAsync()
    {
        try
        {
            var appWindow = Microsoft.UI.Windowing.AppWindow.GetFromWindowId(
                Microsoft.UI.Win32Interop.GetWindowIdFromWindow(
                    WinRT.Interop.WindowNative.GetWindowHandle(App.Current.MainWindow)));

            if (appWindow != null)
            {
                // 进入紧凑模式（类似 PiP）
                var presenter = Microsoft.UI.Windowing.CompactOverlayPresenter.Create();
                appWindow.SetPresenter(presenter);

                System.Diagnostics.Debug.WriteLine("已进入画中画模式");
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"进入画中画失败: {ex.Message}");
        }
    }

    // ===================== 字幕功能（搜索 / 设置 / 内嵌轨自动副字幕） =====================

    private void InitializeSubtitleFeatures()
    {
        if (_subtitleFeaturesReady || _mpvPlayer == null) return;

        try
        {
            var services = App.Current?.Services;
            var config = services?.GetService(typeof(IConfigService)) as IConfigService;
            if (config == null)
            {
                System.Diagnostics.Debug.WriteLine("字幕功能未初始化：IConfigService 不可用");
                return;
            }

            var http = services?.GetService(typeof(System.Net.Http.HttpClient)) as System.Net.Http.HttpClient;
            _subtitleSearchService = new SubtitleSearchService(http);
            _subtitleSettingsService = new SubtitleSettingsService(config, _mpvPlayer);
            _subtitleSettings = new SubtitleSettingsViewModel(_subtitleSettingsService);
            _subtitleSettings.PropertyChanged += (_, _) => DispatcherQueue.TryEnqueue(RefreshSubtitleSettingsUi);

            var selection = services?.GetService(typeof(ISourceSelectionService)) as ISourceSelectionService;
            if (selection != null)
            {
                _subtitleTokenService = new SubtitleTokenService(config, selection);
                _subtitleProviders = SubtitleProviderRegistry.CreateDefault(
                    http ?? new System.Net.Http.HttpClient(), _subtitleSearchService);
                _subtitleSearch = new SubtitleSearchViewModel(_subtitleSearchService, _subtitleProviders, _subtitleTokenService);
                _subtitleSearch.PropertyChanged += (_, _) => DispatcherQueue.TryEnqueue(RefreshSubtitleSearchUi);
                _subtitleSearch.SubtitleReady += OnSubtitleDownloaded;
            }

            _mpvPlayer.FileLoaded += OnMpvFileLoaded;
            _subtitleFeaturesReady = true;
            _ = LoadSubtitleFeatureStateAsync();
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"初始化字幕功能失败: {ex.Message}");
        }
    }

    private async Task LoadSubtitleFeatureStateAsync()
    {
        try
        {
            if (_subtitleSettings != null)
            {
                await _subtitleSettings.InitializeAsync();
                _subtitleSettingsService?.ApplyToPlayer();
                RefreshSubtitleSettingsUi();
            }

            if (_subtitleSearch != null)
            {
                await _subtitleSearch.InitializeAsync();
                RefreshSubtitleSearchUi();
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"加载字幕设置失败: {ex.Message}");
        }
    }

    private void OnMpvFileLoaded(object? sender, EventArgs e)
    {
        DispatcherQueue.TryEnqueue(() =>
        {
            _subtitleSettingsService?.ApplyToPlayer();
            EvaluateAutoSecondary();
        });
    }

    /// <summary>读取内嵌字幕轨（需要 libmpv 进程内模式；mpv.exe 进程模式读不到属性时返回空列表）。</summary>
    private List<EmbeddedSubtitleTrack> ReadEmbeddedSubtitleTracks()
    {
        var tracks = new List<EmbeddedSubtitleTrack>();
        if (_mpvPlayer == null) return tracks;

        try
        {
            if (!int.TryParse(_mpvPlayer.GetPropertyString("track-list/count"), out var count))
            {
                return tracks;
            }

            for (var i = 0; i < count; i++)
            {
                if (!string.Equals(_mpvPlayer.GetPropertyString($"track-list/{i}/type"), "sub", StringComparison.Ordinal))
                {
                    continue;
                }

                if (!int.TryParse(_mpvPlayer.GetPropertyString($"track-list/{i}/id"), out var id))
                {
                    continue;
                }

                tracks.Add(new EmbeddedSubtitleTrack(
                    id,
                    _mpvPlayer.GetPropertyString($"track-list/{i}/title"),
                    _mpvPlayer.GetPropertyString($"track-list/{i}/lang"),
                    IsTruthy(_mpvPlayer.GetPropertyString($"track-list/{i}/forced")),
                    IsTruthy(_mpvPlayer.GetPropertyString($"track-list/{i}/default")),
                    IsTruthy(_mpvPlayer.GetPropertyString($"track-list/{i}/selected"))));
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"读取内嵌字幕轨失败: {ex.Message}");
        }

        return tracks;
    }

    private static bool IsTruthy(string? value) =>
        string.Equals(value, "yes", StringComparison.OrdinalIgnoreCase) ||
        string.Equals(value, "true", StringComparison.OrdinalIgnoreCase);

    private static int? ParseTrackId(string? value)
    {
        if (string.IsNullOrWhiteSpace(value) ||
            string.Equals(value, "no", StringComparison.OrdinalIgnoreCase) ||
            string.Equals(value, "auto", StringComparison.OrdinalIgnoreCase))
        {
            return null;
        }

        return int.TryParse(value, out var id) ? id : null;
    }

    /// <summary>按「自动副字幕」开关重新评估 secondary-sid（换集、切换主字幕、开关变化时调用）。</summary>
    private void EvaluateAutoSecondary()
    {
        if (_mpvPlayer == null || _subtitleSettingsService == null) return;

        try
        {
            if (!_subtitleSettingsService.AutoSecondaryEnabled)
            {
                _mpvPlayer.SetProperty("secondary-sid", "no");
                return;
            }

            var tracks = ReadEmbeddedSubtitleTracks();
            if (tracks.Count == 0)
            {
                // 进程模式无法读取 track-list：交给 mpv 的 auto 规则挑选语言不同的轨。
                _mpvPlayer.SetProperty("secondary-sid", "auto");
                return;
            }

            var primary = ParseTrackId(_mpvPlayer.GetPropertyString("sid"));
            var secondary = EmbeddedSubtitleSelector.SelectSecondary(tracks, primary);
            _mpvPlayer.SetProperty("secondary-sid", secondary.HasValue ? secondary.Value.ToString() : "no");
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"自动副字幕评估失败: {ex.Message}");
        }
    }

    // ---------- 搜索面板 ----------

    private void OnOpenSubtitleSearch(object sender, RoutedEventArgs e)
    {
        SubtitleSearchPanel.Visibility = Visibility.Visible;
        SubtitleSettingsPanel.Visibility = Visibility.Collapsed;
        SubtitlePanel.Visibility = Visibility.Collapsed;
        _ = OpenSubtitleSearchAsync();
    }

    private async Task OpenSubtitleSearchAsync()
    {
        if (_subtitleSearch == null)
        {
            SubtitleSearchStatus.Text = "字幕搜索不可用（服务未初始化）";
            return;
        }

        await _subtitleSearch.InitializeAsync();
        if (string.IsNullOrWhiteSpace(SubtitleSearchKeywordBox.Text))
        {
            SubtitleSearchKeywordBox.Text = ResolveSearchKeyword();
        }

        RefreshSubtitleSearchUi();
    }

    private string ResolveSearchKeyword()
    {
        if (!string.IsNullOrWhiteSpace(MediaTitle))
        {
            return MediaTitle!.Trim();
        }

        var title = _mpvPlayer?.GetPropertyString("media-title");
        if (!string.IsNullOrWhiteSpace(title))
        {
            return title.Trim();
        }

        var path = _mpvPlayer?.GetPropertyString("path");
        return string.IsNullOrWhiteSpace(path) ? string.Empty : Path.GetFileNameWithoutExtension(path);
    }

    private void RefreshSubtitleSearchUi()
    {
        if (_subtitleSearch == null) return;

        SubtitleSearchResults.ItemsSource = _subtitleSearch.Results;
        SubtitleSearchStatus.Text = _subtitleSearch.StatusMessage;
        SubtitleSearchProgress.IsActive = _subtitleSearch.IsBusy;
        SubtitleSearchLoadMoreButton.IsEnabled = _subtitleSearch.CanLoadMore && !_subtitleSearch.IsBusy;
        SubtitleTokenStatus.Text = _subtitleSearch.TokenStatus;
        SubtitleKeyLabel.Text = _subtitleSearch.KeyLabel;
        SubtitleKeyGuide.Text = _subtitleSearch.KeyGuide;
        SyncSubtitleSourceSelection();
        // 不覆盖用户正在输入的 Token。
        if (SubtitleTokenBox.FocusState == FocusState.Unfocused &&
            !string.Equals(SubtitleTokenBox.Text, _subtitleSearch.TokenInput, StringComparison.Ordinal))
        {
            SubtitleTokenBox.Text = _subtitleSearch.TokenInput;
        }
    }

    private async void OnSubtitleSearch(object sender, RoutedEventArgs e)
    {
        if (_subtitleSearch == null) return;
        _subtitleSearch.Keyword = SubtitleSearchKeywordBox.Text;
        await _subtitleSearch.SearchAsync();
        RefreshSubtitleSearchUi();
    }

    private async void OnSubtitleSearchLoadMore(object sender, RoutedEventArgs e)
    {
        if (_subtitleSearch == null) return;
        await _subtitleSearch.LoadMoreAsync();
        RefreshSubtitleSearchUi();
    }

    private async void OnSubtitleSearchItemClick(object sender, RoutedEventArgs e)
    {
        if (_subtitleSearch == null || sender is not Button button) return;
        if (button.Tag is SubtitleSearchItem item)
        {
            await _subtitleSearch.OpenAsync(item);
        }

        RefreshSubtitleSearchUi();
    }

    private async void OnSubtitleSourceChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_subtitleSourceSyncing || _subtitleSearch == null) return;
        if (SubtitleSourceBox.SelectedItem is not SubtitleSourceInfo source) return;
        await _subtitleSearch.SelectSourceAsync(source);
        RefreshSubtitleSearchUi();
    }

    /// <summary>把 ViewModel 里的来源选择同步到下拉框（避免触发 SelectionChanged 递归）。</summary>
    private void SyncSubtitleSourceSelection()
    {
        if (_subtitleSearch == null) return;
        if (SubtitleSourceBox.ItemsSource == null)
        {
            SubtitleSourceBox.ItemsSource = _subtitleSearch.Sources;
        }

        if (ReferenceEquals(SubtitleSourceBox.SelectedItem, _subtitleSearch.SelectedSource)) return;
        _subtitleSourceSyncing = true;
        try
        {
            SubtitleSourceBox.SelectedItem = _subtitleSearch.SelectedSource;
        }
        finally
        {
            _subtitleSourceSyncing = false;
        }
    }

    private async void OnSubtitleTokenSave(object sender, RoutedEventArgs e)
    {
        if (_subtitleSearch == null) return;
        _subtitleSearch.TokenInput = SubtitleTokenBox.Text;
        await _subtitleSearch.SaveTokenAsync();
        RefreshSubtitleSearchUi();
    }

    private void OnSubtitleSearchClose(object sender, RoutedEventArgs e)
    {
        _subtitleSearch?.Cancel();
        SubtitleSearchPanel.Visibility = Visibility.Collapsed;
    }

    private void OnSubtitleDownloaded(object? sender, SubtitleDownloadResult result) => _ = ApplyDownloadedSubtitleAsync(result);

    /// <summary>下载/解压完成后：选择文件 → 选择角色（主/副）→ sub-add + sid / secondary-sid。</summary>
    private async Task ApplyDownloadedSubtitleAsync(SubtitleDownloadResult result)
    {
        try
        {
            if (_mpvPlayer == null) return;

            var files = result.SubtitleFiles
                .Where(File.Exists)
                .Distinct(StringComparer.OrdinalIgnoreCase)
                .ToList();
            if (files.Count == 0)
            {
                SubtitleSearchStatus.Text = "没有可用的字幕文件";
                return;
            }

            var chosen = files[0];
            if (files.Count > 1)
            {
                var list = new ListView
                {
                    ItemsSource = files.Select(Path.GetFileName).ToList(),
                    SelectedIndex = 0,
                    MaxHeight = 320,
                    MinWidth = 320
                };
                var pickerDialog = new ContentDialog
                {
                    Title = "选择字幕文件",
                    Content = new ScrollViewer { Content = list },
                    PrimaryButtonText = "下一步",
                    CloseButtonText = "取消",
                    DefaultButton = ContentDialogButton.Primary
                };
                if (await DialogGate.ShowAsync(pickerDialog) != ContentDialogResult.Primary)
                {
                    return;
                }

                var index = list.SelectedIndex >= 0 ? list.SelectedIndex : 0;
                chosen = files[Math.Min(index, files.Count - 1)];
            }

            var roleDialog = new ContentDialog
            {
                Title = "应用字幕",
                Content = Path.GetFileName(chosen),
                PrimaryButtonText = "设为主字幕",
                SecondaryButtonText = "设为副字幕",
                CloseButtonText = "取消",
                DefaultButton = ContentDialogButton.Primary
            };
            var role = await DialogGate.ShowAsync(roleDialog);
            if (role == ContentDialogResult.None)
            {
                return;
            }

            var before = ReadEmbeddedSubtitleTracks().Select(track => track.Id).ToHashSet();
            var previousSid = _mpvPlayer.GetPropertyString("sid");

            _mpvPlayer.Command(new[] { "sub-add", chosen, "select" });
            await Task.Delay(400);

            var newId = ReadEmbeddedSubtitleTracks().FirstOrDefault(track => !before.Contains(track.Id))?.Id;
            LoadSubtitleTracks();

            if (role == ContentDialogResult.Primary)
            {
                if (newId.HasValue)
                {
                    _mpvPlayer.SetProperty("sid", newId.Value.ToString());
                }

                SubtitleSearchStatus.Text = "已设为主字幕：" + Path.GetFileName(chosen);
                EvaluateAutoSecondary();
                return;
            }

            if (newId.HasValue)
            {
                _mpvPlayer.SetProperty("secondary-sid", newId.Value.ToString());
                _mpvPlayer.SetProperty("sid", ParseTrackId(previousSid)?.ToString() ?? "no");
                SubtitleSearchStatus.Text = "已设为副字幕：" + Path.GetFileName(chosen);
            }
            else
            {
                SubtitleSearchStatus.Text = "字幕已加载，但当前模式读不到轨道 id（mpv.exe 进程模式）；请在字幕列表里点该轨道的“副”按钮";
            }
        }
        catch (Exception ex)
        {
            SubtitleSearchStatus.Text = "应用字幕失败：" + ex.Message;
        }
    }

    // ---------- 设置面板 ----------

    private void OnOpenSubtitleSettings(object sender, RoutedEventArgs e)
    {
        SubtitleSettingsPanel.Visibility = Visibility.Visible;
        SubtitleSearchPanel.Visibility = Visibility.Collapsed;
        SubtitlePanel.Visibility = Visibility.Collapsed;
        RefreshSubtitleSettingsUi();
    }

    private void OnSubtitleSettingsClose(object sender, RoutedEventArgs e)
    {
        SubtitleSettingsPanel.Visibility = Visibility.Collapsed;
    }

    private void RefreshSubtitleSettingsUi()
    {
        if (_subtitleSettings == null) return;

        _suppressSubtitleSettingsEvents = true;
        try
        {
            SubFontSizeSlider.Value = _subtitleSettings.FontSize;
            SubPosSlider.Value = _subtitleSettings.Position;
            SubDelaySlider.Value = _subtitleSettings.Delay;
            SubAlphaSlider.Value = _subtitleSettings.Alpha;
            SubBorderSizeSlider.Value = _subtitleSettings.BorderSize;
            SelectColor(SubTextColorBox, _subtitleSettings.TextColor);
            SelectColor(SubBorderColorBox, _subtitleSettings.BorderColor);
            SelectColor(SubBackColorBox, _subtitleSettings.BackColor);
            SubFontBox.Text = _subtitleSettings.FontName;
            AutoSecondarySwitch.IsOn = _subtitleSettings.AutoSecondaryEnabled;
            SecondaryPosSlider.Value = _subtitleSettings.SecondaryPosition;
            SecondaryPosSlider.IsEnabled = _subtitleSettings.SecondaryPositionEnabled;
            SecondaryPosNote.Text = _subtitleSettings.SecondaryNote;
            SubtitleFontsDirText.Text = "字体目录：" + _subtitleSettings.FontsDirectory;
            SubtitleSettingsStatus.Text = _subtitleSettings.StatusMessage;
        }
        finally
        {
            _suppressSubtitleSettingsEvents = false;
        }
    }

    private static void SelectColor(ComboBox box, string color)
    {
        foreach (var item in box.Items.OfType<ComboBoxItem>())
        {
            if (string.Equals(item.Tag?.ToString(), color, StringComparison.OrdinalIgnoreCase))
            {
                box.SelectedItem = item;
                return;
            }
        }

        if (box.SelectedIndex < 0)
        {
            box.SelectedIndex = 0;
        }
    }

    private static string? SelectedColorTag(ComboBox box) => (box.SelectedItem as ComboBoxItem)?.Tag?.ToString();

    private async void OnSubFontSizeChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (_suppressSubtitleSettingsEvents || _subtitleSettings == null) return;
        await _subtitleSettings.ApplyFontSizeAsync(e.NewValue);
    }

    private async void OnSubPosChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (_suppressSubtitleSettingsEvents || _subtitleSettings == null) return;
        await _subtitleSettings.ApplyPositionAsync(e.NewValue);
    }

    private async void OnSubDelayChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (_suppressSubtitleSettingsEvents || _subtitleSettings == null) return;
        await _subtitleSettings.ApplyDelayAsync(e.NewValue);
    }

    private async void OnSubAlphaChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (_suppressSubtitleSettingsEvents || _subtitleSettings == null) return;
        await _subtitleSettings.ApplyAlphaAsync(e.NewValue);
    }

    private async void OnSubBorderSizeChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (_suppressSubtitleSettingsEvents || _subtitleSettings == null) return;
        await _subtitleSettings.ApplyBorderSizeAsync(e.NewValue);
    }

    private async void OnSubTextColorChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_suppressSubtitleSettingsEvents || _subtitleSettings == null) return;
        var color = SelectedColorTag(SubTextColorBox);
        if (color != null) await _subtitleSettings.ApplyTextColorAsync(color);
    }

    private async void OnSubBorderColorChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_suppressSubtitleSettingsEvents || _subtitleSettings == null) return;
        var color = SelectedColorTag(SubBorderColorBox);
        if (color != null) await _subtitleSettings.ApplyBorderColorAsync(color);
    }

    private async void OnSubBackColorChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_suppressSubtitleSettingsEvents || _subtitleSettings == null) return;
        var color = SelectedColorTag(SubBackColorBox);
        if (color != null) await _subtitleSettings.ApplyBackColorAsync(color);
    }

    private async void OnSubFontApply(object sender, RoutedEventArgs e)
    {
        if (_subtitleSettings == null) return;
        await _subtitleSettings.ApplyFontNameAsync(SubFontBox.Text);
    }

    private async void OnSubFontImport(object sender, RoutedEventArgs e)
    {
        if (_subtitleSettings == null) return;
        try
        {
            var picker = new Windows.Storage.Pickers.FileOpenPicker();
            picker.FileTypeFilter.Add(".ttf");
            picker.FileTypeFilter.Add(".otf");
            picker.FileTypeFilter.Add(".ttc");
            var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(App.Current.MainWindow);
            WinRT.Interop.InitializeWithWindow.Initialize(picker, hwnd);
            var file = await picker.PickSingleFileAsync();
            if (file == null) return;
            await _subtitleSettings.ImportFontAsync(file.Path);
        }
        catch (Exception ex)
        {
            SubtitleSettingsStatus.Text = "导入字体失败：" + ex.Message;
        }
    }

    private async void OnAutoSecondaryToggled(object sender, RoutedEventArgs e)
    {
        if (_suppressSubtitleSettingsEvents || _subtitleSettings == null) return;
        await _subtitleSettings.ApplyAutoSecondaryAsync(AutoSecondarySwitch.IsOn);
        EvaluateAutoSecondary();
    }

    private async void OnSecondaryPosChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (_suppressSubtitleSettingsEvents || _subtitleSettings == null) return;
        if (!_subtitleSettings.SecondaryPositionEnabled) return;
        await _subtitleSettings.ApplySecondaryPositionAsync(e.NewValue);
    }

    private async void OnSubtitleSettingsReset(object sender, RoutedEventArgs e)
    {
        if (_subtitleSettings == null) return;
        await _subtitleSettings.ResetAsync();
        RefreshSubtitleSettingsUi();
    }

    private class TrackInfo
    {
        public string Id { get; set; } = string.Empty;
        public string Title { get; set; } = string.Empty;
    }

    private void OnPauseChanged(object? sender, bool isPaused)
    {
        DispatcherQueue.TryEnqueue(() =>
        {
            _isPlaying = !isPaused;
            PlayPauseIcon.Glyph = isPaused ? "" : ""; // 播放/暂停图标
        });
    }

    public void ShowUoscMenu()
    {
        _luaBridge?.ShowMenu();
    }

    public void ShowPlaylist()
    {
        _luaBridge?.ShowPlaylist();
    }

    public void TakeScreenshot()
    {
        _luaBridge?.Screenshot();

        // 如果 Lua bridge 不可用，使用备用方法
        if (_luaBridge == null && _mpvPlayer != null)
        {
            try
            {
                var screenshotPath = Path.Combine(
                    Environment.GetFolderPath(Environment.SpecialFolder.MyPictures),
                    "PickTV",
                    $"screenshot_{DateTime.Now:yyyyMMdd_HHmmss}.png"
                );

                Directory.CreateDirectory(Path.GetDirectoryName(screenshotPath)!);

                // 使用 MPV 命令截图
                _mpvPlayer.Command(new[] { "screenshot", "video" });

                System.Diagnostics.Debug.WriteLine($"截图已保存到: {screenshotPath}");
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine($"截图失败: {ex.Message}");
            }
        }
    }

    private void OnUpdateTimerTick(object? sender, object e)
    {
        if (_mpvPlayer == null || _isUserSeeking) return;

        try
        {
            var position = _mpvPlayer.GetPosition();
            var duration = _mpvPlayer.GetDuration();

            if (duration > 0)
            {
                ProgressSlider.Value = (position / duration) * 100;
                TimeDisplay.Text = $"{FormatTime(position)} / {FormatTime(duration)}";
            }
        }
        catch
        {
            // 忽略更新错误
        }
    }

    private void OnPositionChanged(object? sender, double position)
    {
        // MPV 事件处理
    }

    private void OnDurationChanged(object? sender, double duration)
    {
        // MPV 事件处理
    }

    private void OnEndReached(object? sender, EventArgs e)
    {
        DispatcherQueue.TryEnqueue(() =>
        {
            Stop();
        });
    }

    private void OnErrorOccurred(object? sender, string error)
    {
        DispatcherQueue.TryEnqueue(() =>
        {
            ShowError(error);
        });
    }

    private void ShowError(string message)
    {
        LoadingOverlay.Visibility = Visibility.Collapsed;

        // 记录错误到日志
        try
        {
            var logPath = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "PickTV",
                "player.log"
            );

            Directory.CreateDirectory(Path.GetDirectoryName(logPath)!);
            File.AppendAllText(logPath, $"[{DateTime.Now}] Player Error: {message}\n");
        }
        catch { }

        // 在 UI 上显示错误（可以改为显示 ContentDialog）
        DispatcherQueue.TryEnqueue(() =>
        {
            // TODO: 显示用户友好的错误提示
            System.Diagnostics.Debug.WriteLine($"Player Error: {message}");
        });
    }

    private void OnControlUnloaded(object sender, RoutedEventArgs e)
    {
        _updateTimer?.Stop();
        _subtitleSearch?.Cancel();

        try
        {
            if (_mpvPlayer != null)
            {
                _mpvPlayer.FileLoaded -= OnMpvFileLoaded;
            }
        }
        catch
        {
            // 退出路径忽略。
        }

        try
        {
            _mpvPlayer?.Stop();
            _mpvPlayer?.Dispose();
        }
        catch
        {
            // 退出路径不再抛错。
        }

        _mpvPlayer = null;

        _surface?.Dispose();
        _surface = null;
    }

    private static string FormatTime(double seconds)
    {
        var ts = TimeSpan.FromSeconds(seconds);
        return ts.Hours > 0
            ? $"{ts.Hours:D2}:{ts.Minutes:D2}:{ts.Seconds:D2}"
            : $"{ts.Minutes:D2}:{ts.Seconds:D2}";
    }

    ~MediaPlayerControl()
    {
        _updateTimer?.Stop();
        _mpvPlayer?.Dispose();
    }
}

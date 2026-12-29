using Microsoft.Extensions.DependencyInjection;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using PickTV.Core.Models;
using PickTV.Core.Services;
using PickTV.Network.WatchParty;
using PickTV.Player.Services;
using PickTV.WinUI.Controls;
using PickTV.WinUI.Services;
using PickTV.WinUI.ViewModels;
using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Linq;

namespace PickTV.WinUI.Views;

public sealed partial class VodPlayerPage : Page
{
    public VodPlayerViewModel ViewModel { get; }
    private IMpvPlayer? _mpvPlayer;
    private MpvEmbeddedSurface? _mpvSurface;
    private System.Timers.Timer? _progressTimer;
    private readonly StartupTrace _startupTrace;
    private readonly StartupSettingsService _startupSettings;
    private readonly WatchPartyViewModel _partyViewModel;
    private readonly WatchPartyMediaResolver _partyResolver;
    private readonly SourceSwitchViewModel _sourceSwitchViewModel;

    // 一起看：把 mpv 的属性事件识别成「本机用户操作」并上报（控件是 mpv 自带的 uosc，
    // XAML 拿不到点击事件）。对齐安卓 PlaybackActivity 的播放回调 + 抑制窗口策略。
    private MpvWatchPartyPlayback? _partyPlayback;
    private readonly WatchPartyLocalActionDetector _partyDetector = new();
    private long _lastPartyPositionCheckMs;

    // 导航代次：OnNavigatedTo 是 async void，若解析很慢、用户中途退出，
    // await 之后的续体会在“已离开本页”后仍去创建播放器/宿主窗口，导致
    // 一个孤儿视频窗浮在新页面上（表现为退不出播放界面）。用它作废过期续体。
    private int _navigationVersion;

    public VodPlayerPage()
    {
        this.InitializeComponent();
        ViewModel = App.Current.Services.GetRequiredService<VodPlayerViewModel>();
        _startupTrace = App.Current.Services.GetRequiredService<StartupTrace>();
        _startupSettings = App.Current.Services.GetRequiredService<StartupSettingsService>();
        ViewModel.PropertyChanged += ViewModel_PropertyChanged;

        // 一起看：房间会话是单例（跨播放页存活），这里只挂载当前影片/播放器/片源解析器。
        _partyResolver = App.Current.Services.GetRequiredService<WatchPartyMediaResolver>();
        _partyViewModel = App.Current.Services.GetRequiredService<WatchPartyViewModel>();
        _partyViewModel.AttachMedia(BuildPartyMedia);
        _partyViewModel.AttachMediaLoader(LoadRoomMediaAsync);
        PartyPanel.ViewModel = _partyViewModel;
        PartyPanel.CloseRequested += (_, _) => PartyPanel.Visibility = Visibility.Collapsed;
        _ = InitializePartyAsync();

        // 换源：与一起看互斥占用右侧同一列。
        _sourceSwitchViewModel = App.Current.Services.GetRequiredService<SourceSwitchViewModel>();
        SourcePanel.ViewModel = _sourceSwitchViewModel;
        SourcePanel.CloseRequested += (_, _) => SourcePanel.Visibility = Visibility.Collapsed;
        SourcePanel.SourceSelected += SourcePanel_SourceSelected;

        // 播放器区域尺寸 / DPI 变化由 MpvEmbeddedSurface 自行订阅并同步。
        if (App.Current.MainWindow is MainWindow mainWindow)
        {
            mainWindow.FullScreenChanged += OnFullScreenChanged;
        }
    }

    /// <summary>载入一起看设置，并消费启动时收到的一起看邀请（展开面板并预填）。</summary>
    private async Task InitializePartyAsync()
    {
        await _partyViewModel.InitializeAsync();

        var invite = WatchPartyActivation.PendingInvite;
        if (invite != null)
        {
            WatchPartyActivation.PendingInvite = null;
            PartyPanel.Visibility = Visibility.Visible;
            _partyViewModel.Server = invite.Server;
            _partyViewModel.RoomCodeInput = invite.RoomCode;
            _partyViewModel.StatusText = $"收到一起看邀请：房间 {invite.RoomCode}，点击「加入房间」";
        }
    }

    private void OnFullScreenChanged(object? sender, bool isFullScreen)
    {
        UpdateFullScreenChrome(isFullScreen);
    }

    /// <summary>全屏时收起 40px 应用条，让视频铺满整屏（对齐 AinanPlayer）。</summary>
    private void UpdateFullScreenChrome(bool isFullScreen)
    {
        // 行高是 Auto，AppBar 收起后该行自然变为 0，视频铺满整屏。
        AppBar.Visibility = isFullScreen ? Visibility.Collapsed : Visibility.Visible;
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);

        // 直接关闭整个窗口（不是返回）时也要把投屏进度回传手机。
        if (App.Current?.MainWindow is { } castWindow)
        {
            castWindow.Closed -= OnCastReportWindowClosed;
            castWindow.Closed += OnCastReportWindowClosed;
        }

        // 记下本次导航代次；离开页面时会自增，使这里的异步续体失效。
        var version = ++_navigationVersion;

        if (e.Parameter is Dictionary<string, object> parameters)
        {
            if (parameters.TryGetValue("Site", out var siteObj) && siteObj is Site site &&
                parameters.TryGetValue("MediaItem", out var itemObj) && itemObj is VodItem item &&
                parameters.TryGetValue("PlayLine", out var lineObj) && lineObj is PlayLine line &&
                parameters.TryGetValue("Episode", out var episodeObj) && episodeObj is Episode episode)
            {
                await ViewModel.InitializeAsync(site, item, line, episode);

                // 解析期间用户可能已经点了返回/切到别的页面：此时绝不能再建播放器，
                // 否则新宿主窗口会浮在新页面之上，看起来“退不出播放界面”。
                if (version != _navigationVersion)
                {
                    Debug.WriteLine("VodPlayerPage: navigation superseded during resolve, skip player init");
                    return;
                }

                InitializeMpvPlayer();

                // InitializeAsync 里已经解析好播放地址（早于播放器创建，PropertyChanged 会因
                // _mpvPlayer == null 被忽略），这里必须补一次起播，否则解析成功也不会 loadfile。
                if (!string.IsNullOrEmpty(ViewModel.CurrentPlaylistPath))
                {
                    PlayPlaylist(ViewModel.CurrentPlaylistPath, ViewModel.CurrentPlaylistIndex);
                }
                else if (!string.IsNullOrEmpty(ViewModel.CurrentPlaybackUrl))
                {
                    PlayUrl(ViewModel.CurrentPlaybackUrl);
                }
            }
        }
    }

    protected override void OnNavigatingFrom(NavigatingCancelEventArgs e)
    {
        // 先作废在途的 OnNavigatedTo 续体，再清理播放器；顺序不能反。
        _navigationVersion++;
        base.OnNavigatingFrom(e);
        if (App.Current?.MainWindow is { } castWindow)
        {
            castWindow.Closed -= OnCastReportWindowClosed;
        }

        ViewModel.CancelPreload();
        ReportCastProgress();
        CleanupMpvPlayer();

        // 离开播放页不退出一看房间：只解绑当前播放器/面板，房间会话保留。
        // 否则房主换片（导航到新播放页）会直接退房，加入者就永远不跟随切换影片。
        _partyPlayback = null;
        _partyDetector.Reset();
        _lastPartyPositionCheckMs = 0;
        _sourceSwitchViewModel.Cancel();
        SourcePanel.Visibility = Visibility.Collapsed;
        _partyViewModel.DetachPlayback();
        _partyViewModel.DetachMedia();
        _partyViewModel.DetachMediaLoader();
        _partyViewModel.DetachRealtime();
        _partyViewModel.IsPanelOpen = false;

        if (App.Current.MainWindow is MainWindow mainWindow)
        {
            mainWindow.FullScreenChanged -= OnFullScreenChanged;
            if (mainWindow.IsFullScreen)
            {
                mainWindow.SetFullScreen(false);
            }
        }
    }

    private void ViewModel_PropertyChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(ViewModel.CurrentPlaylistPath))
        {
            if (_mpvPlayer == null)
            {
                // 播放器还没创建；创建后由 OnNavigatedTo 统一起播。
                return;
            }

            if (!string.IsNullOrEmpty(ViewModel.CurrentPlaylistPath))
            {
                PlayPlaylist(ViewModel.CurrentPlaylistPath, ViewModel.CurrentPlaylistIndex);
            }

            return;
        }

        if (e.PropertyName == nameof(ViewModel.CurrentPlaybackUrl))
        {
            if (_mpvPlayer == null)
            {
                // 播放器还没创建（首帧地址在 InitializeAsync 里解析）；创建后由 OnNavigatedTo 统一起播。
                return;
            }

            if (!string.IsNullOrEmpty(ViewModel.CurrentPlaybackUrl))
            {
                PlayUrl(ViewModel.CurrentPlaybackUrl);
            }
        }
        else if (e.PropertyName == nameof(ViewModel.CurrentEpisode))
        {
            // 切集/自动连播后，把当前集滚进选集列表视野（侧栏收起时不需要）。
            if (ViewModel.IsSidebarOpen)
            {
                DispatcherQueue.TryEnqueue(ScrollToCurrentEpisode);
            }
        }
        else if (e.PropertyName == nameof(ViewModel.IsSidebarOpen) && ViewModel.IsSidebarOpen)
        {
            // 展开侧栏后等一次布局，再把当前集定位到可视区域。
            DispatcherQueue.TryEnqueue(ScrollToCurrentEpisode);
        }
    }

    /// <summary>把当前播放的那一集滚动到选集列表的可视区域。</summary>
    private void ScrollToCurrentEpisode()
    {
        try
        {
            var current = ViewModel.EpisodeItems.FirstOrDefault(item => item.IsCurrent);
            if (current != null)
            {
                EpisodesList.ScrollIntoView(current);
            }
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"ScrollToCurrentEpisode failed: {ex.Message}");
        }
    }

    /// <summary>应用条「一起看」按钮：展开/收起面板（展开时收起换源面板）。</summary>
    private void PartyToggleButton_Click(object sender, RoutedEventArgs e)
    {
        var open = PartyPanel.Visibility != Visibility.Visible;
        PartyPanel.Visibility = open ? Visibility.Visible : Visibility.Collapsed;
        if (open)
        {
            SourcePanel.ViewModel?.Cancel();
            SourcePanel.Visibility = Visibility.Collapsed;
        }
    }

    /// <summary>应用条「换源」按钮：展开面板并按当前片名搜索其它站点（与一起看互斥）。</summary>
    private void SourceSwitchButton_Click(object sender, RoutedEventArgs e)
    {
        if (SourcePanel.Visibility == Visibility.Visible)
        {
            SourcePanel.ViewModel?.Cancel();
            SourcePanel.Visibility = Visibility.Collapsed;
            return;
        }

        PartyPanel.Visibility = Visibility.Collapsed;
        SourcePanel.Visibility = Visibility.Visible;

        var title = ViewModel.MediaItem?.Name ?? ViewModel.CurrentEpisode?.Name ?? string.Empty;
        _sourceSwitchViewModel.Configure(title, ViewModel.Site, ViewModel.MediaItem?.Id);
        if (!string.IsNullOrWhiteSpace(title))
        {
            _sourceSwitchViewModel.SearchCommand.Execute(null);
        }
    }

    /// <summary>换源面板选中了另一站点：带当前进度切换到该片的详情。</summary>
    private async void SourcePanel_SourceSelected(object? sender, SourceSwitchSelection e)
    {
        if (ViewModel.MediaItem == null)
        {
            return;
        }

        var positionMs = (long)((_mpvPlayer?.GetPosition() ?? 0) * 1000);
        var durationMs = (long)((_mpvPlayer?.GetDuration() ?? 0) * 1000);

        SourcePanel.ViewModel?.Cancel();
        SourcePanel.Visibility = Visibility.Collapsed;

        try
        {
            WatchPartyDiagnostics.Log($"page switch source site={e.Site.Key} item={e.Item.Id} pos={positionMs}");
            var ok = await ViewModel.SwitchSourceAsync(e.Site, e.Item, positionMs, durationMs);
            if (!ok)
            {
                // 详情里没有可用线路/剧集：保留面板让用户另选一个（错误由 InfoBar 显示）。
                SourcePanel.Visibility = Visibility.Visible;
            }
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"换源失败: {ex}");
            ViewModel.ErrorMessage = "换源失败：" + ex.Message;
            SourcePanel.Visibility = Visibility.Visible;
        }
    }

    /// <summary>把当前影片/线路/集信息交给一起看，用于创建房间时广播媒体描述。</summary>
    private MediaDescriptor BuildPartyMedia() => new()
    {
        // 优先用配置原始 key（与安卓一致）；没有时退回归一化 key。
        SiteKey = !string.IsNullOrEmpty(ViewModel.Site?.RawKey)
            ? ViewModel.Site!.RawKey
            : ViewModel.Site?.Key ?? string.Empty,
        VodId = ViewModel.MediaItem?.Id ?? string.Empty,
        VodName = ViewModel.MediaItem?.Name ?? string.Empty,
        VodPic = ViewModel.MediaItem?.Picture ?? string.Empty,
        Flag = ViewModel.SelectedLine?.Name ?? string.Empty,
        EpisodeName = ViewModel.CurrentEpisode?.Name ?? string.Empty,
        EpisodeIndex = ViewModel.CurrentEpisode?.Index ?? 0,
    };

    /// <summary>一起看：解析房主片源并在当前播放页就地切换（不重新导航，保留房间会话）。</summary>
    private async Task LoadRoomMediaAsync(MediaDescriptor media, SourceBundle? bundle)
    {
        var resolution = await _partyResolver.ResolveAsync(media, bundle);
        await ViewModel.InitializeAsync(resolution.Site, resolution.Detail, resolution.Line, resolution.Episode);
    }

    /// <summary>把 IMpvPlayer 适配成一起看的播放状态读写接口（两种内核通用）。</summary>
    private sealed class MpvWatchPartyPlayback : IWatchPartyPlayback
    {
        private readonly Func<IMpvPlayer?> _player;

        public MpvWatchPartyPlayback(Func<IMpvPlayer?> player) => _player = player;

        /// <summary>最近一次「应用远端状态」写入播放器的时间；属性事件在此时刻附近到达的当回响忽略。</summary>
        public DateTime LastProgrammaticWriteUtc { get; private set; } = DateTime.MinValue;

        private void MarkProgrammatic() => LastProgrammaticWriteUtc = DateTime.UtcNow;

        public long PositionMs => (long)((_player()?.GetPosition() ?? 0) * 1000);

        public long DurationMs => (long)((_player()?.GetDuration() ?? 0) * 1000);

        public bool Playing
        {
            get
            {
                var value = _player()?.GetPropertyString("pause");
                return value == "no" || value == "false";
            }
        }

        public double Speed
        {
            get
            {
                var value = _player()?.GetPropertyString("speed");
                return double.TryParse(
                    value,
                    System.Globalization.NumberStyles.Float,
                    System.Globalization.CultureInfo.InvariantCulture,
                    out var speed) && speed > 0
                    ? speed
                    : 1;
            }
        }

        public void SeekMs(long positionMs)
        {
            MarkProgrammatic();
            _player()?.Seek(positionMs / 1000.0);
        }

        public void SetPaused(bool paused)
        {
            var player = _player();
            if (player == null)
            {
                return;
            }

            MarkProgrammatic();
            if (paused)
            {
                player.Pause();
            }
            else
            {
                player.Play();
            }
        }

        public void SetSpeed(double speed)
        {
            MarkProgrammatic();
            _player()?.SetProperty("speed", speed);
        }
    }

    private void InitializeMpvPlayer()
    {
        try
        {
            // 播放列表模式下每条 #EXTINF 自带标题，绝不能设全局 force-media-title，
            // 否则所有集会显示同一个标题、弹幕也匹配不到。单集模式才设。
            var usePlaylist = !string.IsNullOrEmpty(ViewModel.CurrentPlaylistPath);
            var mediaTitle = usePlaylist
                ? null
                : MediaTitleBuilder.Build(ViewModel.MediaItem, ViewModel.CurrentEpisode, ViewModel.SelectedLine);
            var mainWindow = App.Current.MainWindow!;

            var launchOptions = new MpvLaunchOptions
            {
                MediaTitle = mediaTitle,
                Headers = ViewModel.CurrentPlaybackSource?.Headers,
                // 快速起播缓冲（对齐安卓 player_start_buffer_ms）。
                StartBufferMs = _startupSettings.Options.StartBufferMs,
            };

            _mpvPlayer = MpvPlayerFactory.Create(null, launchOptions);

            if (_mpvPlayer != null)
            {
                // 订阅 MPV 事件
                _mpvPlayer.PositionChanged += OnPositionChanged;
                _mpvPlayer.DurationChanged += OnDurationChanged;
                _mpvPlayer.EndReached += OnEndReached;
                _mpvPlayer.ErrorOccurred += OnErrorOccurred;
                _mpvPlayer.PropertyChanged += OnMpvPropertyChanged; // 仅用于弹幕诊断日志
                _mpvPlayer.PlaylistPosChanged += OnPlaylistPosChanged; // 播放器内切集
                _mpvPlayer.FileLoaded += OnMpvFileLoaded; // 起播打点 ready
                _mpvPlayer.FirstFrameRendered += OnMpvFirstFrameRendered; // 起播打点 firstFrame
                _mpvPlayer.PauseChanged += OnPartyPauseChanged; // 一起看：识别用户播放/暂停

                // 一起看同步读写当前播放器的位置/暂停/倍速。
                _partyPlayback = new MpvWatchPartyPlayback(() => _mpvPlayer);
                _partyViewModel.AttachPlayback(_partyPlayback);

                // 用专用子窗口作为 mpv 的渲染目标，并按 PlayerContainer 定位：
                // 直接传主窗口句柄会让视频铺满整个窗口（覆盖导航栏与控制栏）。
                var mainHwnd = WinRT.Interop.WindowNative.GetWindowHandle(mainWindow);
                _mpvSurface = new MpvEmbeddedSurface();
                if (!_mpvSurface.Create(PlayerContainer, mainWindow, _mpvPlayer))
                {
                    _mpvSurface.Dispose();
                    _mpvSurface = null;
                }

                _mpvPlayer.Initialize(_mpvSurface is { IsCreated: true } surface ? surface.Handle : mainHwnd);

                // 启动进度更新定时器
                _progressTimer = new System.Timers.Timer(5000); // 每5秒保存进度
                _progressTimer.Elapsed += async (s, e) =>
                {
                    try
                    {
                        if (_mpvPlayer != null)
                        {
                            var position = _mpvPlayer.GetPosition();
                            var duration = _mpvPlayer.GetDuration();
                            await ViewModel.UpdatePlaybackProgressAsync(
                                (long)(position * 1000),
                                (long)(duration * 1000));

                            // 进度超过阈值后预取下一集内容；涉及 ObservableCollection，切回 UI 线程。
                            DispatcherQueue.TryEnqueue(async () =>
                            {
                                try
                                {
                                    await ViewModel.MaybePrefetchNextMediaAsync(position, duration);
                                }
                                catch (Exception prefetchEx)
                                {
                                    Debug.WriteLine($"Prefetch error: {prefetchEx.Message}");
                                }
                            });
                        }
                    }
                    catch (Exception ex)
                    {
                        Debug.WriteLine($"Progress update error: {ex.Message}");
                    }
                };
                _progressTimer.Start();

                Debug.WriteLine("MPV player initialized successfully");
            }
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"Failed to initialize MPV player: {ex.Message}");
            ViewModel.ErrorMessage = $"播放器初始化失败：{ex.Message}";
        }
    }

    /// <summary>
    /// 把 mpv 宿主子窗口移动到 PlayerContainer 所在矩形。
    /// 注意：MpvWindowHost 是主窗口的 WS_CHILD 子窗口，Win32 的 SetWindowPos 对子窗口使用
    /// **父窗口客户区坐标**（不是屏幕坐标）。TransformToVisual(null) 得到的正是客户区坐标（DIP），
    /// 因此这里绝不能再 ClientToScreen —— 否则主窗口一旦不在屏幕 (0,0)，视频会整体偏移
    /// 「主窗口屏幕位置」那么多，表现为左上黑边、右下画面被裁掉。
    /// </summary>
    private void UpdateMpvBounds()
    {
        try
        {
            _mpvSurface?.UpdateBounds();
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"UpdateMpvBounds failed: {ex.Message}");
        }
    }

    private void OnCastReportWindowClosed(object sender, WindowEventArgs args)
    {
        ReportCastProgress();
    }

    /// <summary>关闭播放器 / 播完停止时，把进度回传给投屏来源手机（暂停不触发）。</summary>
    private void ReportCastProgress()
    {
        var player = _mpvPlayer;
        if (player == null)
        {
            return;
        }

        try
        {
            var position = player.GetPosition();
            var duration = player.GetDuration();
            _ = ViewModel.ReportCastProgressAsync((long)(position * 1000), (long)(duration * 1000));
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"Report cast progress failed: {ex.Message}");
        }
    }

    private void CleanupMpvPlayer()
    {
        // 先把宿主窗口藏起来，让视频立刻从界面上消失；即使后面的播放器销毁很慢/异常，
        // 也不会出现“视频窗还浮在界面上、退不出去”的观感。
        try
        {
            _mpvSurface?.Hide();
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"Error hiding MPV surface: {ex.Message}");
        }

        try
        {
            _progressTimer?.Stop();
            _progressTimer?.Dispose();
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"Error stopping progress timer: {ex.Message}");
        }
        finally
        {
            _progressTimer = null;
        }

        var player = _mpvPlayer;
        _mpvPlayer = null;
        if (player != null)
        {
            player.PositionChanged -= OnPositionChanged;
            player.DurationChanged -= OnDurationChanged;
            player.EndReached -= OnEndReached;
            player.ErrorOccurred -= OnErrorOccurred;
            player.PropertyChanged -= OnMpvPropertyChanged;
            player.PlaylistPosChanged -= OnPlaylistPosChanged;
            player.FileLoaded -= OnMpvFileLoaded;
            player.FirstFrameRendered -= OnMpvFirstFrameRendered;
            player.PauseChanged -= OnPartyPauseChanged;

            try
            {
                player.Stop();
            }
            catch (Exception ex)
            {
                Debug.WriteLine($"Error stopping MPV player: {ex.Message}");
            }

            try
            {
                player.Dispose();
            }
            catch (Exception ex)
            {
                Debug.WriteLine($"Error disposing MPV player: {ex.Message}");
            }
        }

        // 关键：宿主 popup 必须无条件销毁。之前这行与播放器销毁在同一个 try 里、且排在
        // Dispose 之后，一旦播放器销毁抛异常就被跳过，popup（WS_POPUP 顶层窗口）会永远
        // 留在主窗口最前面，用户就“退不出播放界面”。
        try
        {
            _mpvSurface?.Dispose();
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"Error disposing MPV surface: {ex.Message}");
        }
        finally
        {
            _mpvSurface = null;
        }

        TryDeletePlaylistFile();
    }

    /// <summary>删除本次播放生成的临时 m3u 播放列表。</summary>
    private void TryDeletePlaylistFile()
    {
        var path = ViewModel.CurrentPlaylistPath;
        if (string.IsNullOrEmpty(path))
        {
            return;
        }

        try
        {
            if (File.Exists(path))
            {
                File.Delete(path);
            }
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"删除播放列表失败: {ex.Message}");
        }
    }

    /// <summary>
    /// uosc_danmaku 的弹幕条数。弹幕开关 / 提前 / 延后 / 计数现在全部由 mpv 原生界面（uosc 底栏 +
    /// uosc_danmaku 自己的按钮和 OSD）提供，应用侧不再重复一套控件，这里只留诊断日志。
    /// </summary>
    private void OnMpvPropertyChanged(object? sender, MpvPropertyChangeEventArgs e)
    {
        if (e.PropertyName == "speed")
        {
            // 一起看：识别用户调整倍速（事件线程 → UI 线程）。
            var now = Environment.TickCount64;
            DispatcherQueue.TryEnqueue(() => HandlePartySpeed(now));
            return;
        }

        if (e.PropertyName != "danmaku-count")
        {
            return;
        }

        Debug.WriteLine($"uosc_danmaku count: {e.Format}");
    }

    private void PlayUrl(string url)
    {
        WatchPartyDiagnostics.Log("page PlayUrl " + (url?.Length > 80 ? url[..80] : url));
        try
        {
            if (_mpvPlayer == null)
            {
                ViewModel.ErrorMessage = "播放器未初始化";
                return;
            }

            ViewModel.ErrorMessage = null;
            Debug.WriteLine($"Playing URL: {url}");

            // 换集时同步刷新 mpv 的标题。force-media-title 只在 InitializeMpvPlayer() 里设过一次，
            // 之后切集不会更新：uosc/OSD 以及 uosc_danmaku 的匹配词会一直停留在第一集
            // （表现为标题栏已经是第 3 集、播放器仍显示第 1 集）。必须在 loadfile 之前设置，
            // uosc 才会在 file-loaded 时读到新标题。
            var mediaTitle = MediaTitleBuilder.Build(ViewModel.MediaItem, ViewModel.CurrentEpisode, ViewModel.SelectedLine);
            if (!string.IsNullOrWhiteSpace(mediaTitle))
            {
                _mpvPlayer.SetProperty("force-media-title", mediaTitle);
            }

            // 续播：MpvProcessPlayer 在 file-loaded 后一次性 seek，避免文件加载前 seek 丢失。
            // ResumePositionSeconds 由 VodPlayerViewModel 在覆盖历史前读出。
            _startupTrace.Submitted();
            _mpvPlayer.LoadMedia(url, ViewModel.ResumePositionSeconds);
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"Error playing URL: {ex.Message}");
            ViewModel.ErrorMessage = $"播放失败：{ex.Message}";
        }
    }

    private void PlayPlaylist(string playlistPath, int index)
    {
        try
        {
            if (_mpvPlayer == null)
            {
                ViewModel.ErrorMessage = "播放器未初始化";
                return;
            }

            ViewModel.ErrorMessage = null;
            WatchPartyDiagnostics.Log($"page PlayPlaylist start={index} path={playlistPath}");
            Debug.WriteLine($"Playing playlist: {playlistPath} start={index}");
            _startupTrace.Submitted();
            _mpvPlayer.LoadPlaylist(playlistPath, index, ViewModel.ResumePositionSeconds);
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"Error playing playlist: {ex.Message}");
            ViewModel.ErrorMessage = $"播放失败：{ex.Message}";
        }
    }

    /// <summary>mpv 播放列表当前项变化：用户可能在播放器内切集，同步 App 状态。</summary>
    private void OnPlaylistPosChanged(object? sender, int index)
    {
        WatchPartyDiagnostics.Log($"page playlist-pos event {index}");
        DispatcherQueue.TryEnqueue(async () =>
        {
            try
            {
                await ViewModel.OnInPlayerEpisodeChangedAsync(index);
            }
            catch (Exception ex)
            {
                Debug.WriteLine($"处理播放器内切集失败: {ex.Message}");
            }
        });
    }

    /// <summary>mpv file-loaded：起播打点 ready（对齐安卓 STATE_READY）。</summary>
    private void OnMpvFileLoaded(object? sender, EventArgs e)
    {
        _startupTrace.Ready();

        // 换集/起播：清空一起看的位置基线并压住一小段，避免把加载跳变误判成用户拖动。
        _partyDetector.Reset();
        _lastPartyPositionCheckMs = 0;
        _partyDetector.Suppress(Environment.TickCount64, 1500);
    }

    /// <summary>首个视频帧已渲染：关闭起播打点（对齐安卓 onRenderedFirstFrame）。</summary>
    private void OnMpvFirstFrameRendered(object? sender, EventArgs e)
    {
        _startupTrace.FirstFrame();
    }

    /// <summary>
    /// mpv time-pos 变化（事件线程）。一起看用它识别「用户拖动进度」：
    /// 位置相对上次采样出现明显跳变即视为用户操作，并立即上报。
    /// </summary>
    private void OnPositionChanged(object? sender, double position)
    {
        var adapter = _partyPlayback;
        if (adapter == null)
        {
            return;
        }

        var now = Environment.TickCount64;

        // 限流：time-pos 变化很频繁，200ms 采样一次足够识别拖动了。
        if (now - _lastPartyPositionCheckMs < 200)
        {
            return;
        }

        _lastPartyPositionCheckMs = now;
        var positionMs = (long)(position * 1000);
        DispatcherQueue.TryEnqueue(() => HandlePartyPosition(positionMs, now));
    }

    private void HandlePartyPosition(long positionMs, long nowMs)
    {
        var adapter = _partyPlayback;
        if (adapter == null)
        {
            return;
        }

        if ((DateTime.UtcNow - adapter.LastProgrammaticWriteUtc).TotalMilliseconds
            < WatchPartyLocalActionDetector.DefaultSuppressMs)
        {
            _partyDetector.Suppress(nowMs);
        }

        if (_partyDetector.OnPosition(positionMs, adapter.Playing, adapter.Speed, nowMs) == WatchPartyLocalAction.Seek)
        {
            WatchPartyDiagnostics.Log($"local seek pos={positionMs}");
            _partyViewModel.NotifyLocalPlaybackAction("SEEK");
        }
    }

    /// <summary>mpv pause 属性变化（事件线程）→ 识别用户播放/暂停。</summary>
    private void OnPartyPauseChanged(object? sender, bool paused)
    {
        var now = Environment.TickCount64;
        DispatcherQueue.TryEnqueue(() => HandlePartyPause(paused, now));
    }

    private void HandlePartyPause(bool paused, long nowMs)
    {
        var adapter = _partyPlayback;
        if (adapter == null)
        {
            return;
        }

        if ((DateTime.UtcNow - adapter.LastProgrammaticWriteUtc).TotalMilliseconds
            < WatchPartyLocalActionDetector.DefaultSuppressMs)
        {
            _partyDetector.Suppress(nowMs);
        }

        var action = _partyDetector.OnPauseChanged(paused, nowMs);
        if (action == WatchPartyLocalAction.Pause)
        {
            _partyViewModel.NotifyLocalPlaybackAction("PAUSE");
        }
        else if (action == WatchPartyLocalAction.Play)
        {
            _partyViewModel.NotifyLocalPlaybackAction("PLAY");
        }
    }

    /// <summary>mpv speed 属性变化（事件线程）→ 识别用户调整倍速。</summary>
    private void HandlePartySpeed(long nowMs)
    {
        var adapter = _partyPlayback;
        if (adapter == null)
        {
            return;
        }

        if ((DateTime.UtcNow - adapter.LastProgrammaticWriteUtc).TotalMilliseconds
            < WatchPartyLocalActionDetector.DefaultSuppressMs)
        {
            _partyDetector.Suppress(nowMs);
        }

        if (_partyDetector.OnSpeedChanged(adapter.Speed, nowMs) == WatchPartyLocalAction.Speed)
        {
            _partyViewModel.NotifyLocalPlaybackAction("SET_SPEED");
        }
    }

    private void OnDurationChanged(object? sender, double duration)
    {
        Debug.WriteLine($"Duration: {duration:F2}s");
    }

    private async void OnEndReached(object? sender, EventArgs e)
    {
        WatchPartyDiagnostics.Log("page OnEndReached");
        Debug.WriteLine("Video ended");

        // 播完即停止：把最终进度回传投屏来源手机（暂停不触发）。
        ReportCastProgress();

        // 播放列表模式下由 mpv 原生推进到下一集（playlist-pos 回调会同步 App），
        // App 不再重复切集，否则一次播完会跳两集。
        if (!string.IsNullOrEmpty(ViewModel.CurrentPlaylistPath))
        {
            return;
        }

        // 自动播放下一集
        DispatcherQueue.TryEnqueue(async () =>
        {
            await ViewModel.PlayNextEpisodeCommand.ExecuteAsync(null);
        });
    }

    private void BackButton_Click(object sender, RoutedEventArgs e)
    {
        // 备用返回入口：即使左侧导航被 mpv 宿主窗口遮挡、或处于全屏收起状态，
        // 播放页自身也能返回，避免“进了播放界面出不去”。
        if (Frame.CanGoBack)
        {
            Frame.GoBack();
        }
        else
        {
            Frame.Navigate(typeof(HomePage));
        }
    }

    private void EpisodesList_ItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is EpisodeItemViewModel item)
        {
            ViewModel.PlayEpisodeCommand.Execute(item.Episode);
        }
    }

    private void OnErrorOccurred(object? sender, string error)
    {
        Debug.WriteLine($"MPV error: {error}");
        _startupTrace.Fail("error");

        DispatcherQueue.TryEnqueue(() =>
        {
            ViewModel.ErrorMessage = $"播放错误：{error}";
        });
    }
}

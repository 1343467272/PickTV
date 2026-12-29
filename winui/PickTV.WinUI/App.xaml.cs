using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.UI.Xaml;
using PickTV.Core.Database;
using PickTV.Core.Services;
using PickTV.WinUI.Services;
using System;
using System.IO;
using System.Net.Http;

namespace PickTV.WinUI;

public partial class App : Application
{
    private IHost _host;
    private Window? _window;

    public static new App Current => (App)Application.Current;
    public IServiceProvider Services => _host.Services;
    public MainWindow? MainWindow => _window as MainWindow;

    public App()
    {
        InitializeComponent();

        // 全局异常处理
        UnhandledException += OnUnhandledException;

        _host = Host.CreateDefaultBuilder()
            .ConfigureServices(ConfigureServices)
            .Build();
    }

    private void OnUnhandledException(object sender, Microsoft.UI.Xaml.UnhandledExceptionEventArgs e)
    {
        // 记录异常到文件
        var logPath = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "PickTV",
            "crash.log"
        );

        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(logPath)!);
            File.AppendAllText(logPath, $"[{DateTime.Now}] {e.Exception}\n\n");
        }
        catch
        {
            // 忽略日志写入错误
        }

        e.Handled = true;
    }

    private void ConfigureServices(IServiceCollection services)
    {
        // Windows
        services.AddSingleton<MainWindow>();

        // Services
        services.AddSingleton<INavigationService, NavigationService>();
        services.AddSingleton<INotificationService, NotificationService>();
        services.AddSingleton<IThemePreviewService, ThemePreviewService>();
        services.AddSingleton<IPerformanceMonitorService, PerformanceMonitorService>();

        // ViewModels
        services.AddTransient<ViewModels.HomeViewModel>();
        services.AddTransient<ViewModels.SearchViewModel>();
        services.AddTransient<ViewModels.HistoryViewModel>();
        services.AddTransient<ViewModels.FavoritesViewModel>();
        services.AddTransient<ViewModels.SettingsViewModel>();
        services.AddTransient<ViewModels.MpvVersionViewModel>();
        services.AddTransient<ViewModels.SourceManagementViewModel>();
        services.AddTransient<ViewModels.SubscriptionViewModel>();

        // VOD ViewModels
        services.AddTransient<ViewModels.VodHomeViewModel>();
        services.AddTransient<ViewModels.VodDetailViewModel>();
        services.AddTransient<ViewModels.VodPlayerViewModel>();
        services.AddTransient<ViewModels.SourceSwitchViewModel>();
        services.AddTransient<ViewModels.CategoryViewModel>();

        // Database
        services.AddSingleton<AppDbContext>();

        // Core Services
        services.AddSingleton<IDatabaseService, DatabaseService>();
        services.AddSingleton<ISourceSelectionService, SourceSelectionService>();
        services.AddSingleton<ISiteSearcher, SiteSearcher>();
        services.AddSingleton<IMediaService, MediaService>();
        services.AddSingleton<DanmakuService>();
        services.AddSingleton<ICredentialService, CredentialService>();
        services.AddSingleton<IConfigParser, ConfigParser>();
        services.AddSingleton<IConfigService, ConfigService>();
        services.AddSingleton<Core.Services.INodeRuntimeService, Core.Services.NodeRuntimeService>();
        services.AddSingleton<PickTV.Core.Services.ICatVodSpiderHost, PickTV.Core.Services.CatVodSpiderHost>();
        services.AddSingleton<ISourceLoader, SourceLoader>();
        // 局域网历史同步（对齐安卓 SyncDialog，端口 9978）
        services.AddSingleton<IHistorySyncService, HistorySyncService>();
        services.AddSingleton<HistorySyncServer>();
        // 接收安卓投屏（/action?do=cast）+ 播放结束后把进度回传投屏来源手机
        services.AddSingleton<ICastHistoryReporter, CastHistoryReporter>();
        services.AddSingleton<ICastReceiver, CastReceiverService>();

        // mpv-Yaozhi 版本管理（下载 / 升级 / 降级；注入 IConfigService 以便写入 Player.MpvPath）
        services.AddSingleton<PickTV.Player.Services.MpvVersionManager>();

        // Node 点播源（.js.md5）宿主
        services.AddSingleton<INodeSourceManager, NodeSourceManager>();

        // Spider Services（Type 3 适配层）
        services.AddSingleton<ISpiderService, SpiderService>();
        services.AddSingleton<ISpiderHotReloadService, SpiderHotReloadService>();
        services.AddSingleton<ISpiderDebugService, SpiderDebugService>();
        services.AddSingleton<ISpiderTestService, SpiderTestService>();

        // VOD Services
        services.AddSingleton<IVodRepository, VodRepository>();
        services.AddSingleton<IPlaybackResolver, PlaybackResolver>();

        // 一起看：订阅源共享与房主片源解析（房主带 sourceBundle，加入者缺站点时导入）。
        services.AddSingleton<PickTV.Network.WatchParty.WatchPartyMediaResolver>();
        // 一起看房间会话设为单例：跨播放页导航存活，房主换片后仍留在房间并广播新影片。
        services.AddSingleton<ViewModels.WatchPartyViewModel>();
        // B 站番剧原生取流（Windows 无法跑订阅里的 Android Dex 蜘蛛，JS 移植版对番剧只回试看）。
        services.AddSingleton<IBilibiliBangumiResolver, BilibiliBangumiResolver>();

        // 预加载下一集：缓存解析结果，定期自动清理 + 设置页手动清理
        services.AddSingleton<PreloadCache>();
        services.AddSingleton<INextEpisodePreloadService, NextEpisodePreloadService>();

        // 下一集媒体内容预取：本地缓存反向代理，mpv 通过它读取已缓存的前缀
        services.AddSingleton<IMediaCacheServer, MediaCacheServer>();

        // 起播加速（对齐安卓 f1eb957 + af827c6）：详情点击预热 / 并线起播 / preconnect / 端到端打点
        services.AddSingleton<StartupSettingsService>();
        services.AddSingleton<StartupTrace>();
        // 显式用探测自带的直连 HttpClient：DI 里注册的 HttpClient 会走系统代理，竞速会误判。
        services.AddSingleton<StartupProbe>(_ => new StartupProbe());
        services.AddSingleton<Preconnect>();
        services.AddSingleton<StartupRace>();
        services.AddSingleton<DetailCache>();
        services.AddSingleton<DetailPreloader>();
        services.AddSingleton<HistoryPreloader>();
        services.AddSingleton<IVideoQualityService, VideoQualityService>();
        services.AddSingleton<ISubscriptionShareService, SubscriptionShareService>();
        services.AddSingleton<IType4SiteService, Type4SiteService>();
        services.AddSingleton<IType5SiteService, Type5SiteService>();
        services.AddSingleton<IDownloadManagerService, DownloadManagerService>();
        services.AddSingleton<IXunleiService, XunleiService>();
        services.AddSingleton<WebDavService>();

        // Network Services - 配置 HttpClient 支持重定向
        services.AddSingleton<HttpClient>(sp =>
        {
            var handler = new System.Net.Http.HttpClientHandler
            {
                AllowAutoRedirect = true,
                MaxAutomaticRedirections = 10,
                AutomaticDecompression = System.Net.DecompressionMethods.GZip | System.Net.DecompressionMethods.Deflate
            };

            var client = new HttpClient(handler)
            {
                Timeout = TimeSpan.FromSeconds(30)
            };

            // 强制使用 HTTP/1.1，避免 HTTP/2 可能导致的兼容性问题
            client.DefaultRequestVersion = new Version(1, 1);
            client.DefaultVersionPolicy = System.Net.Http.HttpVersionPolicy.RequestVersionOrLower;

            return client;
        });
        services.AddSingleton<Core.Services.IHttpService, Network.Services.HttpService>();
    }

    protected override async void OnLaunched(LaunchActivatedEventArgs args)
    {
        // 一起看邀请：picktv://party?server=&room=（由安装器注册的 URL 协议触发）。
        try
        {
            var activation = Microsoft.Windows.AppLifecycle.AppInstance.GetCurrent().GetActivatedEventArgs();
            if (activation.Kind == Microsoft.Windows.AppLifecycle.ExtendedActivationKind.Protocol &&
                activation.Data is Windows.ApplicationModel.Activation.ProtocolActivatedEventArgs protocol)
            {
                PickTV.WinUI.Services.WatchPartyActivation.Capture(protocol.Uri?.ToString());
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"解析一起看邀请失败: {ex.Message}");
        }

        // 未打包应用的兜底：命令行里可能直接带 picktv://party 参数。
        try
        {
            foreach (var argument in Environment.GetCommandLineArgs())
            {
                if (argument.StartsWith("picktv://", StringComparison.OrdinalIgnoreCase))
                {
                    PickTV.WinUI.Services.WatchPartyActivation.Capture(argument);
                }
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"解析命令行一起看邀请失败: {ex.Message}");
        }

        // 测试 MPV 是否可用（libmpv 或 mpv.exe 进程模式），并写入 startup.log 便于无调试器时排障。
        // 放到后台线程：Detect() 会执行一次 `mpv.exe --version`，不能阻塞 UI 启动。
        _ = Task.Run(() =>
        {
            try
            {
                var mpvTestResult = PickTV.Player.Services.MpvLibraryTest.TestLibrary();
                System.Diagnostics.Debug.WriteLine("=== MPV 库测试 ===");
                System.Diagnostics.Debug.WriteLine(mpvTestResult);
                System.Diagnostics.Debug.WriteLine("==================");

                var startupLogPath = Path.Combine(
                    Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                    "PickTV",
                    "startup.log");

                Directory.CreateDirectory(Path.GetDirectoryName(startupLogPath)!);
                File.AppendAllText(
                    startupLogPath,
                    $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss}] === MPV ==={Environment.NewLine}{mpvTestResult}{Environment.NewLine}");
            }
            catch
            {
                // 启动日志写入失败不影响启动。
            }
        });

        // 应用「设置 → MPV 播放器」里配置的路径 / 进程模式偏好
        try
        {
            var appConfig = _host.Services.GetService<PickTV.Core.Services.IConfigService>();
            if (appConfig != null)
            {
                var mpvPath = await appConfig.GetAsync("Player.MpvPath", string.Empty);
                if (!string.IsNullOrWhiteSpace(mpvPath))
                {
                    PickTV.Player.Services.MpvPlayerFactory.ConfiguredPath = mpvPath;
                }

                // 默认进程模式（稳定）；勾选关闭后才使用 libmpv 内核（需 mpv-2.dll / libmpv-2.dll）。
                PickTV.Player.Services.MpvPlayerFactory.PreferProcessMode =
                    await appConfig.GetAsync("Player.PreferProcessMode", true);

                // 调试时才把 mpv 自身日志落到状态目录（默认 --log-file=，避免凭据落盘）
                PickTV.Player.Services.MpvLaunchOptions.DebugLog =
                    await appConfig.GetAsync("Player.MpvDebugLog", false);

                PickTV.WinUI.Services.UiPreferences.ShowCardSubtitle =
                    await appConfig.GetAsync("UI.ShowCardSubtitle", true);
                PickTV.WinUI.Services.UiPreferences.ShowCardBadge =
                    await appConfig.GetAsync("UI.ShowCardBadge", false);

                // 「设置 → Spider 设置 → 使用安卓蜘蛛代理」（默认关闭）：开机即生效，无需先打开设置页。
                await PickTV.Core.Services.AndroidSpiderProxySettings.LoadAsync(appConfig);

                // 清理已移除功能的废弃配置键（原生 GPU 叠加层 / 高级弹幕特效），避免残留。
                foreach (var staleKey in new[]
                {
                    "Danmaku.NativeOverlay",
                    "Danmaku.EngineVersion",
                    "Danmaku.Fx.Enabled",
                    "Danmaku.Fx.Auto",
                    "Danmaku.Fx.RandomColor",
                    "Danmaku.Fx.Gradient",
                    "Danmaku.Fx.Trail",
                    "Danmaku.Fx.Bubble",
                    "Danmaku.Fx.Heart",
                    "Danmaku.Fx.Particle",
                    "Danmaku.Fx.Wave",
                    "Danmaku.Fx.Badge",
                    "Danmaku.Fx.StyleMode",
                })
                {
                    if (await appConfig.ContainsKeyAsync(staleKey))
                    {
                        await appConfig.RemoveAsync(staleKey);
                    }
                }
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"应用 mpv 设置失败: {ex.Message}");
        }

        // 预加载下一集：加载开关/过期策略，并启动定期自动清理。
        try
        {
            var preload = _host.Services.GetService<INextEpisodePreloadService>();
            if (preload != null)
            {
                await preload.LoadOptionsAsync();
                preload.StartPeriodicCleanup();
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"初始化预加载下一集失败: {ex.Message}");
        }

        // 起播加速：加载并线起播 / preconnect / 快速起播缓冲参数（读取失败保持默认值）。
        try
        {
            var startupSettings = _host.Services.GetService<StartupSettingsService>();
            var startupConfig = _host.Services.GetService<IConfigService>();
            if (startupSettings != null && startupConfig != null)
            {
                await startupSettings.LoadOptionsAsync(startupConfig);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"初始化起播加速设置失败: {ex.Message}");
        }

        // 媒体缓存代理：按「设置 → 网络」决定回源是否走代理。必须显式直连，否则 .NET 会落到
        // Windows 系统代理（Clash 等），部分 CDN 经系统代理返回 404 → 本机代理回 502 → 视频黑屏。
        try
        {
            var mediaCache = _host.Services.GetService<IMediaCacheServer>();
            var networkConfig = _host.Services.GetService<IConfigService>();
            if (mediaCache != null && networkConfig != null)
            {
                await mediaCache.LoadNetworkOptionsAsync(networkConfig);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"初始化媒体缓存代理网络设置失败: {ex.Message}");
        }

        // 启动时把 mpv 侧（mpv.log / recent.json / skip-segments-cache.json 等）可能残留的
        // 带凭据 URL（夸克 pst）脱敏。
        try
        {
            PickTV.Player.Services.MpvStateScrubber.ScrubAll();
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"mpv 状态脱敏失败: {ex.Message}");
        }

        // 初始化数据库
        var dbService = _host.Services.GetRequiredService<IDatabaseService>();
        try
        {
            await dbService.InitializeDatabaseAsync();
        }
        catch (Exception ex)
        {
            // 记录数据库初始化错误
            var logPath = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "PickTV",
                "crash.log"
            );
            try
            {
                Directory.CreateDirectory(Path.GetDirectoryName(logPath)!);
                File.AppendAllText(logPath, $"[{DateTime.Now}] Database Init Error: {ex}\n\n");
            }
            catch { }
        }

        // 预热 Node 运行时；当前源是 Node 源时提前把宿主拉起来，做到打开软件即加载（不必手动刷新）
        _ = Task.Run(async () =>
        {
            try
            {
                var spiderService = _host.Services.GetService<ISpiderService>();
                if (spiderService != null)
                {
                    await spiderService.InitializeAsync();
                    System.Diagnostics.Debug.WriteLine("Node 运行时已就绪");
                }

                var selection = _host.Services.GetService<ISourceSelectionService>();
                var loader = _host.Services.GetService<ISourceLoader>();
                var current = selection == null ? null : await selection.GetCurrentSourceAsync();
                if (current != null && loader != null)
                {
                    await loader.EnsureSourceReadyAsync(current);
                    System.Diagnostics.Debug.WriteLine($"订阅源已预热: {current.Name}");
                }
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine($"Node 运行时就绪检查失败: {ex.Message}");
            }
        });

        // 一次性把升级前 ConfigUrl 为空的旧历史归入当前订阅源；此后不同配置源的历史各自分区。
        _ = Task.Run(async () =>
        {
            try
            {
                var selection = _host.Services.GetService<ISourceSelectionService>();
                var database = _host.Services.GetService<IDatabaseService>();
                var current = selection == null ? null : await selection.GetCurrentSourceAsync();
                if (database != null && current != null && !string.IsNullOrWhiteSpace(current.Url))
                {
                    await database.BackfillPlaybackHistoryConfigUrlAsync(current.Url);
                }
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine($"历史订阅源迁移失败: {ex.Message}");
            }
        });

        // 启动自同步：当前订阅源超过 6 小时未同步时后台刷新（参考 AinanPlayer 的「智能更新机制」）
        _ = Task.Run(async () =>
        {
            try
            {
                var selection = _host.Services.GetService<ISourceSelectionService>();
                var loader = _host.Services.GetService<ISourceLoader>();
                if (selection == null || loader == null)
                {
                    return;
                }

                var current = await selection.GetCurrentSourceAsync();
                if (current == null)
                {
                    return;
                }

                // Node 源由上面的预热负责拉起并刷新站点；这里不重启宿主，避免和首页首次加载打架。
                if (loader.IsNodeSource(current.Url))
                {
                    return;
                }

                var last = current.LastSyncedAt;
                if (last.HasValue && (DateTime.UtcNow - last.Value) < TimeSpan.FromHours(6))
                {
                    return;
                }

                await loader.SyncSourceAsync(current);
                System.Diagnostics.Debug.WriteLine($"启动自同步完成: {current.Name}");
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine($"启动自同步失败: {ex.Message}");
            }
        });

        // 局域网历史同步服务端：安卓扫描 9978 端口的 /device 发现本机，再 POST /action?do=sync 推送历史。
        try
        {
            _host.Services.GetService<HistorySyncServer>()?.Start();
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"历史同步服务启动失败: {ex.Message}");
        }

        _window = _host.Services.GetRequiredService<MainWindow>();

        // 未打包（WindowsPackageType=None）时标题栏/任务栏图标取 exe 图标；这里再显式设置一次，
        // 确保用的是与安卓版一致的 Assets\app.ico。
        try
        {
            var iconPath = System.IO.Path.Combine(AppContext.BaseDirectory, "Assets", "app.ico");
            if (System.IO.File.Exists(iconPath))
            {
                _window.AppWindow.SetIcon(iconPath);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"设置应用图标失败: {ex.Message}");
        }

        // 退出时回收 Node 宿主子进程，避免残留 node.exe
        var nodeSourceManager = _host.Services.GetService<INodeSourceManager>();
        var catVodHost = _host.Services.GetService<PickTV.Core.Services.ICatVodSpiderHost>();
        if (nodeSourceManager != null)
        {
            _window.Closed += async (_, _) =>
            {
                try
                {
                    await nodeSourceManager.StopAsync();
                }
                catch
                {
                    // 退出路径不再抛错。
                }

                try
                {
                    if (catVodHost != null)
                    {
                        await catVodHost.StopAsync();
                    }
                }
                catch
                {
                    // 退出路径不再抛错。
                }
            };

            AppDomain.CurrentDomain.ProcessExit += (_, _) =>
            {
                try
                {
                    _host.Services.GetService<HistorySyncServer>()?.Stop();
                }
                catch
                {
                    // 进程正在退出，忽略。
                }

                try
                {
                    nodeSourceManager.StopAsync().GetAwaiter().GetResult();
                }
                catch
                {
                    // 进程正在退出，忽略。
                }
            };
        }

        _window.Activate();
    }
}

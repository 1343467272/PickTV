using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;

namespace PickTV.Player.Services;

/// <summary>MPV 的可用模式。</summary>
public enum MpvPlayerMode
{
    /// <summary>没有可用的 mpv。</summary>
    None = 0,

    /// <summary>进程内模式：mpv-2.dll（libmpv）。</summary>
    LibMpv = 1,

    /// <summary>进程模式：mpv.exe + JSON IPC（mpv-Yaozhi 发行版即此模式）。</summary>
    Process = 2
}

/// <summary>MPV 可用性探测结果。</summary>
public sealed class MpvAvailability
{
    public MpvPlayerMode Mode { get; init; } = MpvPlayerMode.None;

    /// <summary>mpv-2.dll 的路径（DLL 模式）。</summary>
    public string? LibraryPath { get; init; }

    /// <summary>mpv.exe 的路径（进程模式）。</summary>
    public string? ExecutablePath { get; init; }

    /// <summary>libmpv API 版本或 mpv.exe 的版本首行。</summary>
    public string? Version { get; init; }

    /// <summary>降级/失败原因（可空）。</summary>
    public string? Error { get; init; }

    /// <summary>已搜索的目录，便于排障。</summary>
    public string SearchDescription { get; init; } = string.Empty;

    public bool IsAvailable => Mode != MpvPlayerMode.None;
}

/// <summary>
/// MPV 播放器工厂：探测可用的 mpv 并选择进程内（libmpv）或进程（mpv.exe）模式。
/// </summary>
public static class MpvPlayerFactory
{
    private static readonly object DetectionCacheLock = new();
    private static readonly Dictionary<string, MpvAvailability> DetectionCache = new(StringComparer.OrdinalIgnoreCase);

    private static string? _configuredPath;
    private static bool _preferProcessMode;

    /// <summary>
    /// 启动时由 App 从设置（AppSetting: Player.MpvPath）注入的 mpv.exe 路径；
    /// 设置后优先于自动探测。
    /// </summary>
    public static string? ConfiguredPath
    {
        get => _configuredPath;
        set
        {
            _configuredPath = value;
            InvalidateDetectionCache();
        }
    }

    /// <summary>
    /// 为 true 时即使存在 mpv-2.dll（libmpv）也优先使用 mpv.exe 进程模式。
    /// mpv-Yaozhi 属于进程模式（带 lua 脚本 / portable_config）。
    /// </summary>
    public static bool PreferProcessMode
    {
        get => _preferProcessMode;
        set
        {
            _preferProcessMode = value;
            InvalidateDetectionCache();
        }
    }

    /// <summary>
    /// 探测顺序（与 Create 保持一致）：应用程序目录 → 当前目录 → PATH → Program Files\mpv →
    /// %LOCALAPPDATA%\PickTV → 开发期的 mpv-Yaozhi 解压目录 / PICKTV_MPV_SOURCE。
    /// </summary>
    public static IReadOnlyList<string> GetSearchDirectories()
    {
        var directories = new List<string>();

        void Add(string? directory)
        {
            if (string.IsNullOrWhiteSpace(directory))
            {
                return;
            }

            var normalized = directory!.Trim().TrimEnd('\\', '/');
            if (normalized.Length > 0 && !directories.Contains(normalized))
            {
                directories.Add(normalized);
            }
        }

        // 用户配置的 mpv.exe 所在目录（版本化 mpv-Yaozhi）也纳入搜索：
        // 便于在其旁边放 libmpv-2.dll，且 libmpv 模式仍用它对应的 bundle portable_config。
        if (!string.IsNullOrWhiteSpace(ConfiguredPath))
        {
            try { Add(Path.GetDirectoryName(ConfiguredPath)); } catch { }
        }

        Add(AppContext.BaseDirectory);
        Add(Environment.CurrentDirectory);
        Add(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "mpv"));
        Add(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PickTV"));
        Add(MpvPaths.StateRoot);

        var userProfile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        if (!string.IsNullOrEmpty(userProfile))
        {
            Add(Path.Combine(userProfile, "Downloads", "mpv-Yaozhi"));
            Add(Path.Combine(userProfile, "Downloads", "Compressed", "mpv-Yaozhi"));
        }

        Add(Environment.GetEnvironmentVariable("PICKTV_MPV_SOURCE"));

        return directories;
    }

    /// <summary>探测可用的 mpv（结果缓存；ConfiguredPath/PreferProcessMode 变化时失效）。</summary>
    public static MpvAvailability Detect(string? extraDirectory = null)
    {
        var key = extraDirectory ?? string.Empty;
        lock (DetectionCacheLock)
        {
            if (DetectionCache.TryGetValue(key, out var cached))
            {
                return cached;
            }
        }

        var result = DetectCore(extraDirectory);

        lock (DetectionCacheLock)
        {
            DetectionCache[key] = result;
        }

        return result;
    }

    /// <summary>清除探测缓存（设置变更时调用）。</summary>
    public static void InvalidateDetectionCache()
    {
        lock (DetectionCacheLock)
        {
            DetectionCache.Clear();
        }
    }

    private static MpvAvailability DetectCore(string? extraDirectory = null)
    {
        var directories = new List<string>();
        if (!string.IsNullOrWhiteSpace(extraDirectory))
        {
            directories.Add(extraDirectory!);
        }

        directories.AddRange(GetSearchDirectories());

        var description = string.Join(" | ", directories);

        var configuredExe = (!string.IsNullOrWhiteSpace(ConfiguredPath) && File.Exists(ConfiguredPath) &&
                             ConfiguredPath!.EndsWith(".exe", StringComparison.OrdinalIgnoreCase))
            ? ConfiguredPath
            : null;

        // 1) libmpv：只要用户没有选择「优先进程模式」就优先，**不受 Player.MpvPath 影响**——
        //    Player.MpvPath 只决定进程模式用哪个 mpv.exe、以及 bundle portable_config 指向哪个版本。
        if (!PreferProcessMode)
        {
            string? dllPath = null;
            foreach (var directory in directories)
            {
                dllPath = MpvNativeLibrary.FindInDirectory(directory);
                if (dllPath != null)
                {
                    break;
                }
            }

            // 再兜底 MpvNativeLibrary 的完整候选（应用目录 / 当前目录 / %LOCALAPPDATA%\PickTV\mpv / PATH）。
            dllPath ??= MpvNativeLibrary.ResolvePath();

            if (dllPath != null)
            {
                if (MpvLibraryTest.TryGetLibMpvApiVersion(out var apiVersion, out var libError))
                {
                    return new MpvAvailability
                    {
                        Mode = MpvPlayerMode.LibMpv,
                        LibraryPath = dllPath,
                        Version = apiVersion,
                        SearchDescription = description
                    };
                }

                if (configuredExe != null)
                {
                    return new MpvAvailability
                    {
                        Mode = MpvPlayerMode.Process,
                        ExecutablePath = configuredExe,
                        Version = ProbeExecutableVersion(configuredExe),
                        Error = $"libmpv 加载失败，已回退进程模式：{libError}",
                        SearchDescription = description
                    };
                }

                var executable = FindExecutable(directories);
                if (executable != null)
                {
                    return new MpvAvailability
                    {
                        Mode = MpvPlayerMode.Process,
                        ExecutablePath = executable,
                        Version = ProbeExecutableVersion(executable),
                        Error = $"libmpv 加载失败，已回退进程模式：{libError}",
                        SearchDescription = description
                    };
                }

                return new MpvAvailability
                {
                    Mode = MpvPlayerMode.None,
                    LibraryPath = dllPath,
                    Error = $"libmpv 加载失败：{libError}",
                    SearchDescription = description
                };
            }
        }

        // 2) mpv.exe 进程模式：用户显式配置的 mpv.exe 优先
        if (configuredExe != null)
        {
            return new MpvAvailability
            {
                Mode = MpvPlayerMode.Process,
                ExecutablePath = configuredExe,
                Version = ProbeExecutableVersion(configuredExe),
                SearchDescription = description
            };
        }

        var exePath = FindExecutable(directories);
        if (exePath != null)
        {
            return new MpvAvailability
            {
                Mode = MpvPlayerMode.Process,
                ExecutablePath = exePath,
                Version = ProbeExecutableVersion(exePath),
                SearchDescription = description
            };
        }

        return new MpvAvailability
        {
            Mode = MpvPlayerMode.None,
            Error = "未找到 mpv-2.dll 或 mpv.exe",
            SearchDescription = description
        };
    }

    public static IMpvPlayer Create(string? mpvPath = null, MpvLaunchOptions? launchOptions = null)
    {
        // 调用方显式传入的路径优先（明确要求用哪个 exe/dll）。
        if (!string.IsNullOrWhiteSpace(mpvPath) && File.Exists(mpvPath))
        {
            return mpvPath!.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)
                ? new MpvProcessPlayer(mpvPath, launchOptions)
                : new MpvPlayer(launchOptions);
        }

        // 用户选择 libmpv：只要 DLL 可用就用 libmpv；Player.MpvPath 只影响进程模式与 bundle 版本。
        if (!PreferProcessMode && MpvNativeLibrary.Exists &&
            MpvLibraryTest.TryGetLibMpvApiVersion(out _, out _))
        {
            return new MpvPlayer(launchOptions);
        }

        var availability = Detect();

        return availability.Mode switch
        {
            MpvPlayerMode.LibMpv => new MpvPlayer(launchOptions),
            MpvPlayerMode.Process => new MpvProcessPlayer(availability.ExecutablePath!, launchOptions),
            _ => throw new FileNotFoundException(BuildNotFoundMessage(availability))
        };
    }

    public static string BuildNotFoundMessage(MpvAvailability availability)
    {
        var message = "未找到可用的 mpv。请把 mpv-Yaozhi 的 mpv.exe、lua51.dll、portable_config 放到应用程序目录，"
                      + "或设置 PICKTV_MPV_SOURCE 后重新构建（详见 MPV_YAOZHI_SETUP.md）。";

        if (!string.IsNullOrEmpty(availability.Error))
        {
            message += " 详情：" + availability.Error;
        }

        if (!string.IsNullOrEmpty(availability.SearchDescription))
        {
            message += " 已搜索：" + availability.SearchDescription;
        }

        return message;
    }

    private static string? FindExecutable(IEnumerable<string> directories)
    {
        foreach (var directory in directories)
        {
            try
            {
                var exePath = Path.Combine(directory, "mpv.exe");
                if (File.Exists(exePath))
                {
                    return exePath;
                }
            }
            catch
            {
                // 非法路径，跳过。
            }
        }

        var pathEnv = Environment.GetEnvironmentVariable("PATH");
        if (pathEnv != null)
        {
            foreach (var part in pathEnv.Split(';', StringSplitOptions.RemoveEmptyEntries))
            {
                try
                {
                    var exePath = Path.Combine(part.Trim(), "mpv.exe");
                    if (File.Exists(exePath))
                    {
                        return exePath;
                    }
                }
                catch
                {
                    // 忽略非法 PATH 项。
                }
            }
        }

        return null;
    }

    /// <summary>执行 <c>mpv.exe --version</c> 并返回首行（不可用时返回 null）。</summary>
    public static string? ProbeExecutableVersion(string exePath)
    {
        try
        {
            using var process = Process.Start(new ProcessStartInfo
            {
                FileName = exePath,
                Arguments = "--version",
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            });

            if (process == null)
            {
                return null;
            }

            var readTask = process.StandardOutput.ReadToEndAsync();
            if (!process.WaitForExit(5000))
            {
                try
                {
                    process.Kill();
                }
                catch
                {
                    // 忽略。
                }

                return null;
            }

            var text = readTask.GetAwaiter().GetResult();
            var firstLine = text.Split('\n')[0].Trim();
            return firstLine.Length == 0 ? null : firstLine;
        }
        catch
        {
            return null;
        }
    }
}

/// <summary>
/// MPV 播放器接口 - 统一 DLL 和进程模式
/// </summary>
public interface IMpvPlayer : IDisposable
{
    // 事件
    event EventHandler<double>? PositionChanged;
    event EventHandler<double>? DurationChanged;
    event EventHandler? EndReached;
    event EventHandler<string>? ErrorOccurred;
    event EventHandler? FileLoaded;

    /// <summary>首个视频帧已解码渲染（进程模式观察 video-format；对齐安卓 onRenderedFirstFrame）。</summary>
    event EventHandler? FirstFrameRendered;

    event EventHandler<bool>? PauseChanged;
    event EventHandler<MpvPropertyChangeEventArgs>? PropertyChanged;
    event EventHandler<string>? LogMessage;

    /// <summary>mpv 播放列表当前项变化（进程模式观察 playlist-pos；在播放器内切集时触发）。</summary>
    event EventHandler<int>? PlaylistPosChanged;

    // 方法
    void Initialize(IntPtr windowHandle);
    void LoadMedia(string url);
    void LoadMedia(string url, double startSeconds);

    /// <summary>加载多集播放列表（m3u 文件）并跳到 <paramref name="startIndex"/>；用于播放器内切集。</summary>
    void LoadPlaylist(string playlistPath, int startIndex, double startSeconds);

    /// <summary>在已加载的播放列表内跳集（不重新解析）。</summary>
    void SetPlaylistPosition(int index);

    /// <summary>uosc 菜单当前是否打开（用于决定点击是否应转发给 uosc）。</summary>
    bool IsUoscMenuOpen { get; }

    /// <summary>
    /// uosc 文本输入是否激活（mpv 的 input-ime 属性，uosc 在搜索框打开时置 true）。
    /// 宿主窗口据此按需启用系统 IME：只有文本输入时才让输入法接管按键，平时不抢播放快捷键。
    /// </summary>
    bool IsImeActive { get; }
    void Play();
    void Pause();
    void Stop();
    void Seek(double position);
    double GetPosition();
    double GetDuration();
    void SetProperty(string name, object value);
    void SetOptionString(string name, string value);
    void Command(string[] args);
    string GetPropertyString(string name);
}

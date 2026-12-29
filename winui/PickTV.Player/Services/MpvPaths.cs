using System;
using System.IO;

namespace PickTV.Player.Services;

/// <summary>
/// mpv-Yaozhi 集成的路径单一事实来源。
///
/// 配置分层（对齐 AinanPlayer）：
///   - <b>只读 bundle</b>：&lt;mpv.exe 目录&gt;\portable_config（随发行版分发，含 uosc / uosc_danmaku /
///     adaptive-quality / ai-interpolation / dynamic-crop / shaders / vs 等）；
///   - <b>可写状态</b>：%LOCALAPPDATA%\PickTV\mpv（断点续播、最近播放、弹幕历史、日志、截图、着色器缓存）。
///
/// 这样应用更新/构建不会再覆盖或删除用户的运行态。
/// </summary>
public static class MpvPaths
{
    /// <summary>%LOCALAPPDATA%\PickTV（其它应用数据同目录）。</summary>
    public static string LocalRoot { get; } = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "PickTV");

    /// <summary>内置 mpv-Yaozhi（随应用分发）所在目录，即应用目录。</summary>
    public static string BundledDirectory => AppContext.BaseDirectory;

    /// <summary>内置 mpv.exe 的完整路径。</summary>
    public static string BundledExecutablePath => Path.Combine(BundledDirectory, "mpv.exe");

    /// <summary>内置 mpv.exe 是否存在。</summary>
    public static bool BundledExecutableExists => File.Exists(BundledExecutablePath);

    /// <summary>实际使用的 mpv.exe 所在目录（跟随设置页里显式配置的路径）。</summary>
    public static string MpvDirectory
    {
        get
        {
            var configured = MpvPlayerFactory.ConfiguredPath;
            if (!string.IsNullOrWhiteSpace(configured) && File.Exists(configured))
            {
                try
                {
                    var dir = Path.GetDirectoryName(configured);
                    if (!string.IsNullOrEmpty(dir))
                    {
                        return dir;
                    }
                }
                catch
                {
                    // 非法路径，退回默认。
                }
            }

            if (BundledExecutableExists)
            {
                return BundledDirectory;
            }

            try
            {
                var detected = MpvPlayerFactory.Detect().ExecutablePath;
                if (!string.IsNullOrWhiteSpace(detected))
                {
                    var dir = Path.GetDirectoryName(detected);
                    if (!string.IsNullOrEmpty(dir))
                    {
                        return dir;
                    }
                }
            }
            catch
            {
                // 探测失败，退回应用目录。
            }

            return AppContext.BaseDirectory;
        }
    }

    /// <summary>测试用：覆盖 bundle 配置目录（生产环境保持 null）。</summary>
    public static string? BundleConfigDirOverride { get; set; }

    /// <summary>只读的 mpv-Yaozhi 配置目录（bundle）。</summary>
    public static string BundleConfigDir => BundleConfigDirOverride ?? Path.Combine(MpvDirectory, "portable_config");

    /// <summary>可写的运行态根目录。</summary>
    public static string StateRoot { get; } = Path.Combine(LocalRoot, "mpv");

    /// <summary>应用内下载的 mpv-Yaozhi 版本目录（每个版本一个子目录）。</summary>
    public static string VersionsRoot => Path.Combine(StateRoot, "versions");

    /// <summary>版本发行的下载缓存目录。</summary>
    public static string DownloadsDir => Path.Combine(StateRoot, "downloads");

    public static string WatchLaterDir => Path.Combine(StateRoot, "watch_later");

    public static string CacheDir => Path.Combine(StateRoot, "cache");

    public static string ShaderCacheDir => Path.Combine(CacheDir, "shaders_cache");

    public static string FilesDir => Path.Combine(StateRoot, "files");

    public static string LogsDir => Path.Combine(StateRoot, "logs");

    public static string ScreenshotsDir => Path.Combine(StateRoot, "screenshots");

    /// <summary>可选的用户覆盖配置（存在才通过 --include 加载）。</summary>
    public static string UserConfPath => Path.Combine(StateRoot, "user.conf");

    public static string DebugLogPath => Path.Combine(LogsDir, "mpv.log");

    public static string DanmakuHistoryPath => Path.Combine(FilesDir, "danmaku-history.json");

    public static string MpvHistoryPath => Path.Combine(FilesDir, "mpvHistory.log");

    /// <summary>旧版本在 %LOCALAPPDATA%\PickTV\portable_config 下生成过最小配置，仅用于兼容清理。</summary>
    public static string LegacyConfigDir => Path.Combine(LocalRoot, "portable_config");

    /// <summary>bundle 是否存在（不存在则不传 --config-dir，回退 mpv 默认配置）。</summary>
    public static bool BundleExists => File.Exists(Path.Combine(BundleConfigDir, "mpv.conf"));

    /// <summary>
    /// uosc_danmaku 默认把弹幕开关持久化在 history_path（danmaku-history.json）的 "show_danmaku" 里，
    /// 缺失时默认 false（关闭），导致 file-loaded 时直接 return、永远不自动匹配。
    /// 首次运行（或文件里没有该键）时写入 true，让弹幕开箱即用；用户手动关闭后不再覆盖。
    /// </summary>
    public static void SeedDanmakuEnabled()
    {
        try
        {
            EnsureState();
            var path = DanmakuHistoryPath;
            if (File.Exists(path))
            {
                var text = File.ReadAllText(path);
                if (!string.IsNullOrWhiteSpace(text) &&
                    text.IndexOf("show_danmaku", StringComparison.OrdinalIgnoreCase) >= 0)
                {
                    return;
                }
            }

            File.WriteAllText(path, "{\"show_danmaku\":true}");
        }
        catch
        {
            // 状态目录不可写时忽略。
        }
    }

    private static bool _danmakuManualLockChecked;

    // 用功能性代码片段当标记：无论注释怎么写，只要该保护已存在就跳过，避免重复插入。
    private const string DanmakuGuardMarker = "if not from_menu and not request_options.from_history";
    private const string DanmakuResolverMarker = "if not from_menu and DANMAKU.manual_lock_path";
    private const string DanmakuLockMarker = "DANMAKU.manual_lock_path = mp.get_property";

    private const string DanmakuManualLockGuard =
        "    -- PickTV: 本机已手动选定弹幕的同一媒体，忽略迟到的自动匹配结果，避免覆盖手动选择。\n" +
        "    if not from_menu and not request_options.from_history\n" +
        "        and DANMAKU.manual_lock_path ~= nil\n" +
        "        and DANMAKU.manual_lock_path == get_current_path() then\n" +
        "        msg.info(\"已手动选择弹幕，忽略自动匹配结果\")\n" +
        "        return\n" +
        "    end\n";

    private const string DanmakuManualLockResolver =
        "    -- PickTV: 手动选择优先，自动原生解析不得覆盖同一媒体的手动选择。\n" +
        "    if not from_menu and DANMAKU.manual_lock_path ~= nil\n" +
        "        and DANMAKU.manual_lock_path == get_current_path() then\n" +
        "        return false\n" +
        "    end\n";

    private const string DanmakuManualLockSet =
        "    -- PickTV: 锁住当前媒体，之后的异步自动匹配不得覆盖这次手动选择。\n" +
        "    DANMAKU.manual_lock_path = mp.get_property(\"path\")\n";

    /// <summary>
    /// 自愈补丁：uosc_danmaku 的自动哈希/剧集匹配是异步的，常在用户手动选定弹幕之后才返回，
    /// 从而覆盖手动选择并改写弹幕历史——表现为「手动搜索点击后仍加载自动匹配的弹幕」、
    /// 「下次播放又回到自动匹配的源」。这里往 uosc_danmaku 脚本里插入一个手动选择锁，
    /// 让手动选择在同一媒体上优先。补丁是插入式的：脚本里已含标记、或锚点对不上（上游改版）
    /// 就跳过，绝不破坏脚本。
    /// </summary>
    public static void EnsureDanmakuManualLockPatch()
    {
        if (_danmakuManualLockChecked)
        {
            return;
        }

        _danmakuManualLockChecked = true;
        try
        {
            var scripts = Path.Combine(BundleConfigDir, "scripts", "uosc_danmaku");
            var dandanplay = Path.Combine(scripts, "apis", "dandanplay.lua");
            PatchDanmakuFile(
                dandanplay,
                DanmakuGuardMarker,
                "function set_episode_id(input, from_menu, api_server, episode_number, request_options)",
                "request_options = request_options or {}",
                DanmakuManualLockGuard);
            // 新版本（含原生解析器）额外保护：自动解析同样不得覆盖手动选择。
            PatchDanmakuFile(
                dandanplay,
                DanmakuResolverMarker,
                "local function load_resolved_source(query, from_menu)",
                "local function load_resolved_source(query, from_menu)",
                DanmakuManualLockResolver);
            PatchDanmakuFile(
                Path.Combine(scripts, "modules", "menu.lua"),
                DanmakuLockMarker,
                "mp.register_script_message(\"load-danmaku\", function(",
                "DANMAKU.episode = episodeTitle",
                DanmakuManualLockSet);
        }
        catch
        {
            // 补丁失败不影响播放：弹幕仍可手动选择，只是缺少「手动优先」保护。
        }
    }

    private static void PatchDanmakuFile(string path, string marker, string anchor, string insertAfter, string insertion)
    {
        if (!File.Exists(path))
        {
            return;
        }

        var text = File.ReadAllText(path);
        if (text.Contains(marker, StringComparison.Ordinal))
        {
            return;
        }

        var anchorIndex = text.IndexOf(anchor, StringComparison.Ordinal);
        if (anchorIndex < 0)
        {
            return;
        }

        var lineIndex = text.IndexOf(insertAfter, anchorIndex, StringComparison.Ordinal);
        if (lineIndex < 0)
        {
            return;
        }

        var lineEnd = text.IndexOf('\n', lineIndex);
        if (lineEnd < 0)
        {
            return;
        }

        File.WriteAllText(path, text.Insert(lineEnd + 1, insertion));
    }

    /// <summary>创建运行态目录。</summary>
    public static void EnsureState()
    {
        foreach (var dir in new[]
                 {
                     StateRoot, VersionsRoot, DownloadsDir,
                     WatchLaterDir, CacheDir, ShaderCacheDir, FilesDir, LogsDir, ScreenshotsDir
                 })
        {
            try
            {
                Directory.CreateDirectory(dir);
            }
            catch
            {
                // 只读环境（例如打包后无写权限）忽略，播放降级但不崩。
            }
        }
    }
}

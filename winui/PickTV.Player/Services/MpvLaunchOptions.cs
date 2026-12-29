using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using PickTV.Core.Services;

namespace PickTV.Player.Services;

/// <summary>
/// 一次播放的 mpv 启动参数集合（进程模式必须在 Initialize() 之前下发）。
/// 两条播放路径（VodPlayerPage / MediaPlayerControl）共用同一份构造逻辑，保证行为一致。
/// </summary>
public sealed class MpvLaunchOptions
{
    /// <summary>
    /// 蜘蛛未返回 User-Agent 时下发的默认 UA（对齐 AinanPlayer「始终设置 --user-agent」的做法）。
    /// 部分 CDN 按 UA/防盗链判定：mpv 默认 UA 与 okhttp 都返回 403，浏览器 UA 放行
    /// （如超星 p.ananas.chaoxing.com 的 HLS 分片）。
    /// </summary>
    public const string DefaultUserAgent = HttpHeaderDefaults.BrowserUserAgent;

    /// <summary>是否把 mpv 自身日志写到 &lt;state&gt;\logs\mpv.log（默认关闭，避免把带凭据的 URL 落盘）。</summary>
    public static bool DebugLog { get; set; }

    /// <summary>给 uosc_danmaku / SMTC 用的媒体标题（建议 "{剧名} {集名}"）。</summary>
    public string? MediaTitle { get; init; }

    /// <summary>防盗链请求头（Referer / User-Agent 等）。</summary>
    public IReadOnlyDictionary<string, string>? Headers { get; init; }

    /// <summary>
    /// 起播前需要缓冲的毫秒数（对齐安卓 <c>player_start_buffer_ms</c>，默认 500）。
    /// mpv 的对应概念是 cache-pause-wait；同时显式 cache-pause-initial=no，保证起播不等缓存填满。
    /// </summary>
    public int? StartBufferMs { get; init; }

    /// <summary>把参数下发给播放器；进程模式会在 Initialize() 时转换为命令行参数。</summary>
    public void ApplyTo(IMpvPlayer player)
    {
        MpvPaths.EnsureState();
        // uosc_danmaku 默认关闭；首次播放时打开，否则它不会自动匹配弹幕。
        MpvPaths.SeedDanmakuEnabled();
        // 让「手动选定的弹幕」优先于迟到的自动匹配（脚本未打补丁时才插入，幂等）。
        MpvPaths.EnsureDanmakuManualLockPatch();

        // 1) 配置分层：只读 bundle + 可选用户覆盖
        if (MpvPaths.BundleExists)
        {
            player.SetOptionString("config-dir", MpvPaths.BundleConfigDir);
        }

        if (File.Exists(MpvPaths.UserConfPath))
        {
            player.SetOptionString("include", MpvPaths.UserConfPath);
        }

        // 2) 运行态重定向（跨构建/更新保留）
        player.SetOptionString("watch-later-dir", MpvPaths.WatchLaterDir);
        player.SetOptionString("gpu-shader-cache-dir", MpvPaths.ShaderCacheDir);
        player.SetOptionString("screenshot-directory", MpvPaths.ScreenshotsDir);

        // 3) 日志：默认关闭（--log-file= 不生成文件）
        player.SetOptionString("log-file", DebugLog ? MpvPaths.DebugLogPath : string.Empty);

        // 4) uosc_danmaku 靠 media-title 匹配；同时供 Windows SMTC 显示
        if (!string.IsNullOrWhiteSpace(MediaTitle))
        {
            player.SetOptionString("force-media-title", MediaTitle!);
        }

        // 5) 脚本覆盖：弹幕历史/最近播放落到状态目录；关闭会写入签名直链的最近播放条目的直链保存
        var scriptOpts = new List<string>
        {
            // uosc 原生界面（对齐 AinanPlayer）：顶栏常显、左上返回按钮、标题。键名与 AinanPlayer 完全一致。
            "uosc-top_bar=always",
            "uosc-top_bar_controls=back",
            "uosc_top_bar_title=yes",
            // 底栏/进度条沿用 bundle 的 uosc.conf（controls_persistency=idle）：鼠标靠近底部时显示、移开后自动隐藏。
            // 与 AinanPlayer 一致，不强制常显。
            "recentmenu-keep_signed_urls=no",
            "recentmenu-path=" + Path.Combine(MpvPaths.FilesDir, "recent.json"),
            // 跳过片头片尾由 mpv-Yaozhi 的 skip-segments.lua 提供。用户在播放器里标记的片头/片尾
            // 模板只会在 file-loaded 触发的 lookup() 里按集重新读取并套用；而 lookup() 的第一道
            // 闸门就是脚本的 enabled 选项。之前下发 enabled=no 时，手动标记能在当前集立即生效
            // （确认编辑时直接 apply），但换集后 file-loaded 不再 lookup，模板便再也套不上，
            // 表现为“在播放器内设置好的跳过片头片尾，更换集数后失效”。必须保持 enabled=yes。
            "skip_segments-enabled=yes",
            "uosc_danmaku-history_path=" + MpvPaths.DanmakuHistoryPath,
            // simplehistory 把 log_path 当目录，最终写 <dir>/mpvHistory.log
            "simplehistory-log_path=" + MpvPaths.FilesDir,
        };

        // 5b) thumbfast 进度条缩略图助手：libmpv 进程内模式下 mpv 不是独立进程，
        //     thumbfast 必须另起一个 mpv.exe 子进程来解码缩略图；而它默认的
        //     mpv_path=mpv 只按 PATH / 应用目录解析，命中不了用户配置的 mpv-Yaozhi
        //     版本目录（如 %LOCALAPPDATA%\PickTV\mpv\versions\<版本>\mpv.exe），
        //     子进程创建失败便弹出「thumbfast: ERROR! cannot create mpv subprocess」。
        //     这里在进程内模式下显式下发实际 exe 路径（命令行 script-opts 优先级高于
        //     portable_config/script-opts/thumbfast.conf 里的 mpv_path=mpv，因此能覆盖）。
        if (player is MpvPlayer)
        {
            var thumbfastMpvPath = ResolveThumbfastMpvPath();
            if (!string.IsNullOrEmpty(thumbfastMpvPath))
            {
                scriptOpts.Add("thumbfast-mpv_path=" + thumbfastMpvPath);
            }
        }

        player.SetOptionString("script-opts", string.Join(",", scriptOpts));

        // 6) 防盗链请求头（对齐 AinanPlayer）：
        //    - 始终下发 --user-agent：蜘蛛给了就用蜘蛛的，没给就用默认浏览器 UA；
        //    - Referer 单独走 --referrer；
        //    - 其余头走 --http-header-fields；UA/Referer 不再重复塞进去，避免重复请求头。
        var uaPair = Headers?.FirstOrDefault(
            h => string.Equals(h.Key, "User-Agent", StringComparison.OrdinalIgnoreCase));
        var userAgent = uaPair?.Value;
        player.SetOptionString(
            "user-agent",
            string.IsNullOrWhiteSpace(userAgent) ? DefaultUserAgent : userAgent!);

        var refererPair = Headers?.FirstOrDefault(
            h => string.Equals(h.Key, "Referer", StringComparison.OrdinalIgnoreCase));
        var referer = refererPair?.Value;
        if (!string.IsNullOrWhiteSpace(referer))
        {
            player.SetOptionString("referrer", referer!);
        }

        if (Headers is { Count: > 0 })
        {
            var fields = Headers
                .Where(h => !string.IsNullOrWhiteSpace(h.Key) && !string.IsNullOrWhiteSpace(h.Value))
                .Where(h => !string.Equals(h.Key, "User-Agent", StringComparison.OrdinalIgnoreCase)
                            && !string.Equals(h.Key, "Referer", StringComparison.OrdinalIgnoreCase))
                .Select(h => h.Key + ": " + h.Value)
                .ToList();

            if (fields.Count > 0)
            {
                player.SetOptionString("http-header-fields", string.Join(",", fields));
            }
        }

        // 7) 快速起播缓冲（对齐安卓 player_start_buffer_ms）：
        //    显式 cache-pause-initial=no，起播不等缓存；把欠载后的恢复等待收到设置值，
        //    而不是 mpv 默认的 3 秒。范围夹取由 StartupOptions 负责，这里再兜底一次。
        player.SetOptionString("cache-pause-initial", "no");
        var startBufferMs = Math.Clamp(StartBufferMs ?? 500, 0, 5000);
        player.SetOptionString(
            "cache-pause-wait",
            (startBufferMs / 1000.0).ToString("0.###", CultureInfo.InvariantCulture));
    }

    /// <summary>
    /// 解析 thumbfast 缩略图助手要用的真实 mpv.exe。
    ///
    /// 仅 libmpv（进程内）模式需要：没有独立 mpv 进程时，thumbfast 必须另起一个
    /// mpv.exe 才能生成进度条缩略图，而它的默认 mpv_path=mpv 依赖 PATH/应用目录，
    /// 解析不到用户配置的 mpv-Yaozhi 版本目录。取 <see cref="MpvPaths.MpvDirectory"/>
    /// （设置里配置的 mpv.exe → 内置 mpv.exe → 自动探测）旁边的 mpv.exe，与当前
    /// bundle portable_config 同源，保证缩略图助手与主播放器是同一份发行版。
    /// </summary>
    private static string? ResolveThumbfastMpvPath()
    {
        try
        {
            var candidate = Path.Combine(MpvPaths.MpvDirectory, "mpv.exe");
            return File.Exists(candidate) ? candidate : null;
        }
        catch
        {
            // 非法路径/探测异常时不下发，退回 thumbfast 自身默认行为。
            return null;
        }
    }
}

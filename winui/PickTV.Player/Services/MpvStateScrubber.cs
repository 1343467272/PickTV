using System;
using System.IO;
using System.Text;
using PickTV.Core.Services;

namespace PickTV.Player.Services;

/// <summary>
/// mpv 侧状态脱敏器。
///
/// mpv-Yaozhi 的脚本会把播放地址写进日志与状态文件（simplehistory / recentmenu / skip-segments），
/// 而网盘代理地址里的 pst 参数是 base64 打包的 Cookie + 请求头。这里复用
/// <see cref="SensitiveLogRedactor"/> 在启动/播放前后把这些文件里的敏感值替换为 &lt;redacted&gt;。
/// </summary>
public static class MpvStateScrubber
{
    /// <summary>可能落盘 URL 的状态文件（相对目录）。</summary>
    private static readonly string[] RelativePaths =
    {
        Path.Combine("files", "mpv.log"),
        Path.Combine("files", "recent.json"),
        Path.Combine("files", "skip-segments-cache.json"),
        Path.Combine("files", "mpvHistory.log"),
        Path.Combine("files", "danmaku-history.json"),
    };

    private const long MaxScrubBytes = 8 * 1024 * 1024;

    /// <summary>脱敏所有已知位置（状态目录 + bundle + 旧配置目录）。</summary>
    public static void ScrubAll()
    {
        ScrubDirectory(MpvPaths.StateRoot);
        ScrubDirectory(MpvPaths.BundleConfigDir);
        ScrubDirectory(MpvPaths.LegacyConfigDir);
    }

    private static void ScrubDirectory(string root)
    {
        if (string.IsNullOrWhiteSpace(root) || !Directory.Exists(root))
        {
            return;
        }

        foreach (var relative in RelativePaths)
        {
            ScrubFile(Path.Combine(root, relative));
        }
    }

    /// <summary>逐行脱敏一个文件；内容未变化时不写回。</summary>
    public static void ScrubFile(string path)
    {
        try
        {
            if (!File.Exists(path))
            {
                return;
            }

            var info = new FileInfo(path);
            if (info.Length == 0 || info.Length > MaxScrubBytes)
            {
                return;
            }

            var original = File.ReadAllText(path);
            if (original.IndexOf("pst=", StringComparison.OrdinalIgnoreCase) < 0 &&
                original.IndexOf("__pus=", StringComparison.OrdinalIgnoreCase) < 0 &&
                original.IndexOf("eyJ1cmwi", StringComparison.OrdinalIgnoreCase) < 0 &&
                original.IndexOf("cookie", StringComparison.OrdinalIgnoreCase) < 0)
            {
                return;
            }

            var redacted = SensitiveLogRedactor.Redact(original);
            if (!string.Equals(redacted, original, StringComparison.Ordinal))
            {
                File.WriteAllText(path, redacted, new UTF8Encoding(false));
            }
        }
        catch
        {
            // 读/写失败不影响播放。
        }
    }
}

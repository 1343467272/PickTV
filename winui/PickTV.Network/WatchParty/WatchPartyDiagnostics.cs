using System;
using System.IO;

namespace PickTV.Network.WatchParty;

/// <summary>一起看诊断日志：%LOCALAPPDATA%\PickTV\watchparty.log（排障用，失败静默）。</summary>
public static class WatchPartyDiagnostics
{
    private static readonly object Gate = new();

    public static void Log(string message)
    {
        try
        {
            var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PickTV");
            Directory.CreateDirectory(dir);
            lock (Gate)
            {
                File.AppendAllText(
                    Path.Combine(dir, "watchparty.log"),
                    $"[{DateTime.Now:HH:mm:ss.fff}] {message}{Environment.NewLine}",
                    System.Text.Encoding.UTF8);
            }
        }
        catch
        {
            // 诊断日志失败不影响功能。
        }
    }
}

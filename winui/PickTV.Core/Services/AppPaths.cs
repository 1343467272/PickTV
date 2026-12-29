using System;
using System.IO;

namespace PickTV.Core.Services;

/// <summary>
/// 应用数据路径统一入口。
///
/// 注意：本项目是**非打包** WinUI 3 应用（`WindowsPackageType=None`），
/// 进程没有包标识，`Windows.Storage.ApplicationData.Current` 会抛异常，
/// 因此所有本地数据（数据库/凭据/缓存/日志/设置）都必须落到 %LOCALAPPDATA%\PickTV。
/// </summary>
public static class AppPaths
{
    /// <summary>应用数据根目录：%LOCALAPPDATA%\PickTV</summary>
    public static string LocalRoot { get; } = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "PickTV");

    public static string DatabasePath => Path.Combine(LocalRoot, "app.db");

    public static string ConfigPath => Path.Combine(LocalRoot, "config.json");

    public static string SettingsPath => Path.Combine(LocalRoot, "settings.json");

    public static string SchemaLogPath => Path.Combine(LocalRoot, "schema.log");

    public static string PlayerLogPath => Path.Combine(LocalRoot, "player.log");

    public static string StartupLogPath => Path.Combine(LocalRoot, "startup.log");

    /// <summary>起播端到端打点日志（click→resolved→submitted→firstFrame）。</summary>
    public static string StartupTraceLogPath => Path.Combine(LocalRoot, "startup-trace.log");

    public static string CrashLogPath => Path.Combine(LocalRoot, "crash.log");

    public static string CacheDirectory => Path.Combine(LocalRoot, "cache");

    public static string LogsDirectory => Path.Combine(LocalRoot, "logs");

    public static string EnsureCreated()
    {
        Directory.CreateDirectory(LocalRoot);
        return LocalRoot;
    }
}

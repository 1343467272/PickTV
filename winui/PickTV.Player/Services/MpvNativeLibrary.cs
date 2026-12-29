using System;
using System.Collections.Generic;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;

namespace PickTV.Player.Services;

/// <summary>
/// libmpv 原生库定位与解析。
///
/// 官方 mpv dev 构建把库命名为 <c>libmpv-2.dll</c>，而本项目旧代码按 <c>mpv-2.dll</c> 命名。
/// 这里注册 <see cref="NativeLibrary.SetDllImportResolver"/>：所有对 <c>"mpv-2.dll"</c> 的
/// P/Invoke 会自动映射到实际存在的 <c>libmpv-2.dll</c> / <c>mpv-2.dll</c>（应用目录、
/// 当前目录、PATH、%LOCALAPPDATA%\PickTV\mpv），从而同时兼容两种发行命名。
/// </summary>
public static class MpvNativeLibrary
{
    private const string LogicalName = "mpv-2.dll";

    /// <summary>候选文件名（顺序即优先级）。</summary>
    public static readonly string[] FileNames = { "libmpv-2.dll", "mpv-2.dll" };

    private static int _resolverRegistered;

    /// <summary>该目录下是否存在 libmpv（返回实际路径，否则 null）。</summary>
    public static string? FindInDirectory(string? directory)
    {
        if (string.IsNullOrWhiteSpace(directory))
        {
            return null;
        }

        foreach (var name in FileNames)
        {
            try
            {
                var path = Path.Combine(directory!, name);
                if (File.Exists(path))
                {
                    return path;
                }
            }
            catch
            {
                // 非法路径，跳过。
            }
        }

        return null;
    }

    /// <summary>在候选目录里找到实际可用的 libmpv 路径（不存在返回 null）。</summary>
    public static string? ResolvePath()
    {
        foreach (var directory in CandidateDirectories())
        {
            var path = FindInDirectory(directory);
            if (path != null)
            {
                return path;
            }
        }

        return null;
    }

    public static bool Exists => ResolvePath() != null;

    /// <summary>幂等注册 DllImport 解析器（必须在首次 P/Invoke 之前调用）。</summary>
    public static void EnsureResolver()
    {
        if (Interlocked.Exchange(ref _resolverRegistered, 1) != 0)
        {
            return;
        }

        try
        {
            NativeLibrary.SetDllImportResolver(typeof(MpvNativeLibrary).Assembly, Resolve);
        }
        catch
        {
            // 解析器每个程序集只能注册一次；重复注册忽略。
        }
    }

    private static IntPtr Resolve(string libraryName, Assembly assembly, DllImportSearchPath? searchPath)
    {
        if (!string.Equals(libraryName, LogicalName, StringComparison.OrdinalIgnoreCase))
        {
            return IntPtr.Zero;
        }

        foreach (var directory in CandidateDirectories())
        {
            var path = FindInDirectory(directory);
            if (path == null)
            {
                continue;
            }

            if (NativeLibrary.TryLoad(path, out var handle))
            {
                return handle;
            }
        }

        return IntPtr.Zero;
    }

    private static IEnumerable<string> CandidateDirectories()
    {
        yield return AppContext.BaseDirectory;
        yield return Environment.CurrentDirectory;

        string? localMpv = null;
        try
        {
            localMpv = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "PickTV",
                "mpv");
        }
        catch
        {
            // 忽略。
        }

        if (!string.IsNullOrEmpty(localMpv))
        {
            yield return localMpv!;
        }

        // PATH 里的任意目录（官方 dev 包解压后常见）。
        var pathEnv = Environment.GetEnvironmentVariable("PATH");
        if (!string.IsNullOrEmpty(pathEnv))
        {
            foreach (var part in pathEnv!.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries))
            {
                yield return part.Trim();
            }
        }
    }
}

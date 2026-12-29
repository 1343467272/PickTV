using System;
using System.Collections.Generic;
using System.IO;
using System.Text.Json;
using PickTV.Core.Services;

namespace PickTV.WinUI.Services;

/// <summary>
/// 轻量键值设置存储（替代 Windows.Storage.ApplicationData.Current.LocalSettings）。
///
/// 非打包 WinUI 3 应用没有包标识，`ApplicationData.Current` 会抛异常，
/// 故改用 %LOCALAPPDATA%\PickTV\settings.json。
/// </summary>
internal static class LocalSettingsStore
{
    private static readonly object Gate = new();
    private static Dictionary<string, string>? _values;

    private static Dictionary<string, string> Values
    {
        get
        {
            if (_values != null)
            {
                return _values;
            }

            lock (Gate)
            {
                if (_values != null)
                {
                    return _values;
                }

                try
                {
                    _values = File.Exists(AppPaths.SettingsPath)
                        ? JsonSerializer.Deserialize<Dictionary<string, string>>(File.ReadAllText(AppPaths.SettingsPath))
                          ?? new Dictionary<string, string>()
                        : new Dictionary<string, string>();
                }
                catch
                {
                    _values = new Dictionary<string, string>();
                }

                return _values;
            }
        }
    }

    public static string? Get(string key)
    {
        return Values.TryGetValue(key, out var value) ? value : null;
    }

    public static bool TryGetBool(string key, out bool value)
    {
        value = false;
        var raw = Get(key);
        return raw != null && bool.TryParse(raw, out value);
    }

    public static bool TryGetInt(string key, out int value)
    {
        value = 0;
        var raw = Get(key);
        return raw != null && int.TryParse(raw, out value);
    }

    public static void Set(string key, string value)
    {
        lock (Gate)
        {
            Values[key] = value;

            try
            {
                AppPaths.EnsureCreated();
                File.WriteAllText(AppPaths.SettingsPath, JsonSerializer.Serialize(Values));
            }
            catch
            {
                // 设置落盘失败不影响运行。
            }
        }
    }

    public static void Set(string key, bool value) => Set(key, value ? "true" : "false");

    public static void Set(string key, int value) => Set(key, value.ToString());

    public static void Set(string key, uint value) => Set(key, value.ToString());
}

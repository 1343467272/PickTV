using System;
using System.Globalization;
using System.IO;
using System.Threading.Tasks;
using PickTV.Core.Services;

namespace PickTV.Player.Services;

/// <summary>某个 mpv 属性的可用性（用于对老版本 mpv 做明确降级提示）。</summary>
public enum SubtitlePropertySupport
{
    Unknown,
    Supported,
    Unsupported
}

/// <summary>
/// 字幕设置（mpv 属性 + 持久化）。
///
/// 与安卓端 SubtitleSetting 对标的桌面实现：
///   - 数值/颜色/字体等偏好持久化在 IConfigService（%LOCALAPPDATA%\PickTV\config.json）；
///   - 改动立即通过 IMpvPlayer.SetProperty 作用到当前播放，并在每次换集（FileLoaded）后重放；
///   - 字体导入 = 复制到 mpv 字体目录并重新下发 sub-fonts-dir。
/// </summary>
public sealed class SubtitleSettingsService
{
    public const string KeyFontSize = "Subtitle.FontSize";
    public const string KeyPosition = "Subtitle.Position";
    public const string KeyTextColor = "Subtitle.TextColor";
    public const string KeyBorderSize = "Subtitle.BorderSize";
    public const string KeyBorderColor = "Subtitle.BorderColor";
    public const string KeyBackColor = "Subtitle.BackColor";
    public const string KeyAlpha = "Subtitle.Alpha";
    public const string KeyDelay = "Subtitle.Delay";
    public const string KeyFont = "Subtitle.Font";
    public const string KeyFontsDirectory = "Subtitle.FontsDir";
    public const string KeySecondaryPosition = "Subtitle.SecondaryPosition";
    public const string KeyAutoSecondary = "Subtitle.AutoSecondaryEnabled";

    public const double DefaultFontSize = 55;
    public const double DefaultPosition = 100;
    public const double DefaultBorderSize = 3;
    public const double DefaultAlpha = 1;
    public const double DefaultDelay = 0;
    public const double DefaultSecondaryPosition = 100;
    public const string DefaultTextColor = "#FFFFFFFF";
    public const string DefaultBorderColor = "#FF000000";
    public const string DefaultBackColor = "#00000000";

    /// <summary>secondary-sub-pos 需要 mpv 0.36+。</summary>
    public static readonly Version MinimumSecondaryPositionVersion = new(0, 36);

    private readonly IConfigService _config;
    private IMpvPlayer? _player;

    public SubtitleSettingsService(IConfigService config, IMpvPlayer? player = null)
    {
        _config = config;
        _player = player;
    }

    public double FontSize { get; private set; } = DefaultFontSize;

    public double Position { get; private set; } = DefaultPosition;

    public string TextColor { get; private set; } = DefaultTextColor;

    public double BorderSize { get; private set; } = DefaultBorderSize;

    public string BorderColor { get; private set; } = DefaultBorderColor;

    public string BackColor { get; private set; } = DefaultBackColor;

    public double Alpha { get; private set; } = DefaultAlpha;

    public double Delay { get; private set; } = DefaultDelay;

    public string Font { get; private set; } = string.Empty;

    public string FontsDirectory { get; private set; } = DefaultFontsDirectory;

    public double SecondaryPosition { get; private set; } = DefaultSecondaryPosition;

    public bool AutoSecondaryEnabled { get; private set; }

    public SubtitlePropertySupport SecondaryPositionSupport { get; private set; } = SubtitlePropertySupport.Unknown;

    public string SecondaryPositionNote { get; private set; } = string.Empty;

    public static string DefaultFontsDirectory => Path.Combine(MpvPaths.StateRoot, "fonts");

    /// <summary>切换播放器实例（同一控件重建播放器时复用同一份设置）。</summary>
    public void Attach(IMpvPlayer? player) => _player = player;

    public async Task LoadAsync()
    {
        FontSize = await GetDoubleAsync(KeyFontSize, DefaultFontSize).ConfigureAwait(false);
        Position = await GetDoubleAsync(KeyPosition, DefaultPosition).ConfigureAwait(false);
        TextColor = NormalizeColor(await GetStringAsync(KeyTextColor, DefaultTextColor).ConfigureAwait(false), DefaultTextColor);
        BorderSize = await GetDoubleAsync(KeyBorderSize, DefaultBorderSize).ConfigureAwait(false);
        BorderColor = NormalizeColor(await GetStringAsync(KeyBorderColor, DefaultBorderColor).ConfigureAwait(false), DefaultBorderColor);
        BackColor = NormalizeColor(await GetStringAsync(KeyBackColor, DefaultBackColor).ConfigureAwait(false), DefaultBackColor);
        Alpha = Math.Clamp(await GetDoubleAsync(KeyAlpha, DefaultAlpha).ConfigureAwait(false), 0, 1);
        Delay = Math.Clamp(await GetDoubleAsync(KeyDelay, DefaultDelay).ConfigureAwait(false), -30, 30);
        Font = await GetStringAsync(KeyFont, string.Empty).ConfigureAwait(false);
        FontsDirectory = await GetStringAsync(KeyFontsDirectory, DefaultFontsDirectory).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(FontsDirectory))
        {
            FontsDirectory = DefaultFontsDirectory;
        }

        SecondaryPosition = Math.Clamp(await GetDoubleAsync(KeySecondaryPosition, DefaultSecondaryPosition).ConfigureAwait(false), 0, 150);
        AutoSecondaryEnabled = await _config.GetAsync(KeyAutoSecondary, false).ConfigureAwait(false);
    }

    /// <summary>把当前设置下发给 mpv（换集/初始化后调用）。</summary>
    public void ApplyToPlayer()
    {
        if (_player == null)
        {
            return;
        }

        SetProperty("sub-font-size", (int)Math.Round(FontSize));
        SetProperty("sub-pos", (int)Math.Round(Position));
        SetProperty("sub-color", TextColor);
        SetProperty("sub-border-size", BorderSize);
        SetProperty("sub-border-color", BorderColor);
        SetProperty("sub-back-color", BackColor);
        SetProperty("sub-alpha", Alpha);
        SetProperty("sub-delay", Delay);
        SetProperty("sub-fonts-dir", FontsDirectory);
        if (!string.IsNullOrWhiteSpace(Font))
        {
            SetProperty("sub-font", Font);
        }

        ApplySecondaryPosition();
    }

    public async Task SetFontSizeAsync(double value)
    {
        FontSize = Math.Clamp(value, 10, 200);
        await _config.SetAsync(KeyFontSize, FontSize).ConfigureAwait(false);
        SetProperty("sub-font-size", (int)Math.Round(FontSize));
    }

    public async Task SetPositionAsync(double value)
    {
        Position = Math.Clamp(value, 0, 150);
        await _config.SetAsync(KeyPosition, Position).ConfigureAwait(false);
        SetProperty("sub-pos", (int)Math.Round(Position));
    }

    public async Task SetTextColorAsync(string value)
    {
        TextColor = NormalizeColor(value, DefaultTextColor);
        await _config.SetAsync(KeyTextColor, TextColor).ConfigureAwait(false);
        SetProperty("sub-color", TextColor);
    }

    public async Task SetBorderSizeAsync(double value)
    {
        BorderSize = Math.Clamp(value, 0, 10);
        await _config.SetAsync(KeyBorderSize, BorderSize).ConfigureAwait(false);
        SetProperty("sub-border-size", BorderSize);
    }

    public async Task SetBorderColorAsync(string value)
    {
        BorderColor = NormalizeColor(value, DefaultBorderColor);
        await _config.SetAsync(KeyBorderColor, BorderColor).ConfigureAwait(false);
        SetProperty("sub-border-color", BorderColor);
    }

    public async Task SetBackColorAsync(string value)
    {
        BackColor = NormalizeColor(value, DefaultBackColor);
        await _config.SetAsync(KeyBackColor, BackColor).ConfigureAwait(false);
        SetProperty("sub-back-color", BackColor);
    }

    public async Task SetAlphaAsync(double value)
    {
        Alpha = Math.Clamp(value, 0, 1);
        await _config.SetAsync(KeyAlpha, Alpha).ConfigureAwait(false);
        SetProperty("sub-alpha", Alpha);
    }

    public async Task SetDelayAsync(double seconds)
    {
        Delay = Math.Clamp(seconds, -30, 30);
        await _config.SetAsync(KeyDelay, Delay).ConfigureAwait(false);
        SetProperty("sub-delay", Delay);
    }

    public async Task SetFontAsync(string fontName)
    {
        Font = fontName?.Trim() ?? string.Empty;
        await _config.SetAsync(KeyFont, Font).ConfigureAwait(false);
        SetProperty("sub-font", string.IsNullOrWhiteSpace(Font) ? "sans-serif" : Font);
    }

    public async Task SetSecondaryPositionAsync(double value)
    {
        SecondaryPosition = Math.Clamp(value, 0, 150);
        await _config.SetAsync(KeySecondaryPosition, SecondaryPosition).ConfigureAwait(false);
        ApplySecondaryPosition();
    }

    public async Task SetAutoSecondaryEnabledAsync(bool enabled)
    {
        AutoSecondaryEnabled = enabled;
        await _config.SetAsync(KeyAutoSecondary, enabled).ConfigureAwait(false);
    }

    /// <summary>把字体文件复制到 mpv 字体目录并重新下发 sub-fonts-dir，返回目标路径。</summary>
    public async Task<string> ImportFontAsync(string sourcePath)
    {
        if (string.IsNullOrWhiteSpace(sourcePath) || !File.Exists(sourcePath))
        {
            throw new FileNotFoundException("字体文件不存在", sourcePath);
        }

        Directory.CreateDirectory(FontsDirectory);
        var target = EnsureUniquePath(Path.Combine(FontsDirectory, SanitizeFileName(Path.GetFileName(sourcePath))));
        File.Copy(sourcePath, target, overwrite: false);

        await _config.SetAsync(KeyFontsDirectory, FontsDirectory).ConfigureAwait(false);
        // 重复下发同一目录可触发 mpv 重新扫描字体。
        SetProperty("sub-fonts-dir", FontsDirectory);
        return target;
    }

    public async Task ResetAsync()
    {
        FontSize = DefaultFontSize;
        Position = DefaultPosition;
        TextColor = DefaultTextColor;
        BorderSize = DefaultBorderSize;
        BorderColor = DefaultBorderColor;
        BackColor = DefaultBackColor;
        Alpha = DefaultAlpha;
        Delay = DefaultDelay;
        Font = string.Empty;
        SecondaryPosition = DefaultSecondaryPosition;

        await _config.SetAsync(KeyFontSize, FontSize).ConfigureAwait(false);
        await _config.SetAsync(KeyPosition, Position).ConfigureAwait(false);
        await _config.SetAsync(KeyTextColor, TextColor).ConfigureAwait(false);
        await _config.SetAsync(KeyBorderSize, BorderSize).ConfigureAwait(false);
        await _config.SetAsync(KeyBorderColor, BorderColor).ConfigureAwait(false);
        await _config.SetAsync(KeyBackColor, BackColor).ConfigureAwait(false);
        await _config.SetAsync(KeyAlpha, Alpha).ConfigureAwait(false);
        await _config.SetAsync(KeyDelay, Delay).ConfigureAwait(false);
        await _config.SetAsync(KeyFont, Font).ConfigureAwait(false);
        await _config.SetAsync(KeySecondaryPosition, SecondaryPosition).ConfigureAwait(false);

        ApplyToPlayer();
    }

    /// <summary>
    /// 探测 secondary-sub-pos 支持情况：
    ///   - mpv-version 属性 / mpv.exe --version 首行能解析出 0.x 时按版本判断（0.36+ 支持）；
    ///   - 否则尝试读回属性（libmpv 进程内模式可行）；
    ///   - 都拿不到时标记 Unknown，UI 给出「无法确认版本」的降级提示。
    /// </summary>
    public void ProbeCapabilities()
    {
        var versionText = _player?.GetPropertyString("mpv-version");
        var version = ParseMpvVersion(versionText);
        if (version == null)
        {
            version = ParseMpvVersion(MpvPlayerFactory.Detect().Version);
        }

        if (version != null)
        {
            SecondaryPositionSupport = version >= MinimumSecondaryPositionVersion
                ? SubtitlePropertySupport.Supported
                : SubtitlePropertySupport.Unsupported;
            SecondaryPositionNote = SecondaryPositionSupport == SubtitlePropertySupport.Supported
                ? "mpv " + version + " 支持 secondary-sub-pos"
                : "当前 mpv " + version + " 不支持 secondary-sub-pos（需 0.36+），副字幕位置已跳过";
            return;
        }

        var probe = _player?.GetPropertyString("secondary-sub-pos");
        if (!string.IsNullOrWhiteSpace(probe))
        {
            SecondaryPositionSupport = SubtitlePropertySupport.Supported;
            SecondaryPositionNote = "已确认 mpv 支持 secondary-sub-pos";
            return;
        }

        SecondaryPositionSupport = SubtitlePropertySupport.Unknown;
        SecondaryPositionNote = "无法确认 mpv 版本；若副字幕位置无效请升级到 mpv 0.36+";
    }

    /// <summary>解析形如 "mpv 0.38.0" / "0.38.0" 的版本；libmpv 客户端 API 版本（如 2.3.0）会被忽略。</summary>
    public static Version? ParseMpvVersion(string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
        {
            return null;
        }

        var parts = text.Split(new[] { ' ', '\t', '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries);
        foreach (var part in parts)
        {
            var token = part.Trim();
            if (!token.StartsWith("0.", StringComparison.Ordinal))
            {
                continue;
            }

            var end = 0;
            while (end < token.Length && (char.IsDigit(token[end]) || token[end] == '.'))
            {
                end++;
            }

            var numeric = token[..end].TrimEnd('.');
            if (Version.TryParse(numeric, out var parsed))
            {
                return parsed;
            }
        }

        return null;
    }

    private void ApplySecondaryPosition()
    {
        if (SecondaryPositionSupport == SubtitlePropertySupport.Unsupported)
        {
            return;
        }

        SetProperty("secondary-sub-pos", (int)Math.Round(SecondaryPosition));
    }

    private void SetProperty(string name, object value)
    {
        try
        {
            _player?.SetProperty(name, value);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"设置字幕属性 {name} 失败: {ex.Message}");
        }
    }

    private async Task<double> GetDoubleAsync(string key, double defaultValue)
    {
        var value = await _config.GetAsync<double?>(key, null).ConfigureAwait(false);
        return value ?? defaultValue;
    }

    private async Task<string> GetStringAsync(string key, string defaultValue)
    {
        var value = await _config.GetAsync<string?>(key, null).ConfigureAwait(false);
        return string.IsNullOrWhiteSpace(value) ? defaultValue : value!;
    }

    private static string NormalizeColor(string? value, string fallback)
    {
        if (string.IsNullOrWhiteSpace(value))
        {
            return fallback;
        }

        var text = value.Trim();
        if (!text.StartsWith('#'))
        {
            text = "#" + text;
        }

        var hex = text[1..];
        if (hex.Length == 6 && int.TryParse(hex, NumberStyles.HexNumber, CultureInfo.InvariantCulture, out _))
        {
            return "#FF" + hex.ToUpperInvariant();
        }

        if (hex.Length == 8 && int.TryParse(hex, NumberStyles.HexNumber, CultureInfo.InvariantCulture, out _))
        {
            return "#" + hex.ToUpperInvariant();
        }

        return fallback;
    }

    private static string SanitizeFileName(string name)
    {
        var invalid = Path.GetInvalidFileNameChars();
        var builder = new System.Text.StringBuilder(name.Length);
        foreach (var ch in name)
        {
            builder.Append(Array.IndexOf(invalid, ch) >= 0 ? '_' : ch);
        }

        var sanitized = builder.ToString().Trim();
        return string.IsNullOrWhiteSpace(sanitized) ? "font.ttf" : sanitized;
    }

    private static string EnsureUniquePath(string path)
    {
        if (!File.Exists(path))
        {
            return path;
        }

        var directory = Path.GetDirectoryName(path) ?? string.Empty;
        var name = Path.GetFileNameWithoutExtension(path);
        var extension = Path.GetExtension(path);
        for (var i = 2; ; i++)
        {
            var candidate = Path.Combine(directory, name + " (" + i + ")" + extension);
            if (!File.Exists(candidate))
            {
                return candidate;
            }
        }
    }
}

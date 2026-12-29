using CommunityToolkit.Mvvm.ComponentModel;
using PickTV.Player.Services;
using System;
using System.Threading.Tasks;

namespace PickTV.WinUI.ViewModels;

/// <summary>
/// 字幕设置面板的 ViewModel：读写 <see cref="SubtitleSettingsService"/>，并暴露 mpv 能力（如 secondary-sub-pos 支持情况）。
/// </summary>
public partial class SubtitleSettingsViewModel : ObservableObject
{
    private readonly SubtitleSettingsService _settings;

    [ObservableProperty]
    private double _fontSize;

    [ObservableProperty]
    private double _position;

    [ObservableProperty]
    private string _textColor = string.Empty;

    [ObservableProperty]
    private double _borderSize;

    [ObservableProperty]
    private string _borderColor = string.Empty;

    [ObservableProperty]
    private string _backColor = string.Empty;

    [ObservableProperty]
    private double _alpha;

    [ObservableProperty]
    private double _delay;

    [ObservableProperty]
    private string _fontName = string.Empty;

    [ObservableProperty]
    private double _secondaryPosition;

    [ObservableProperty]
    private bool _autoSecondaryEnabled;

    [ObservableProperty]
    private bool _secondaryPositionEnabled = true;

    [ObservableProperty]
    private string _secondaryNote = string.Empty;

    [ObservableProperty]
    private string _statusMessage = string.Empty;

    public SubtitleSettingsViewModel(SubtitleSettingsService settings)
    {
        _settings = settings;
    }

    public SubtitleSettingsService Settings => _settings;

    public string FontsDirectory => _settings.FontsDirectory;

    public async Task InitializeAsync()
    {
        await _settings.LoadAsync().ConfigureAwait(true);
        _settings.ProbeCapabilities();
        Sync();
    }

    /// <summary>把服务里的当前值同步到可观察属性（供 UI 初始化/重置后刷新）。</summary>
    public void Sync()
    {
        FontSize = _settings.FontSize;
        Position = _settings.Position;
        TextColor = _settings.TextColor;
        BorderSize = _settings.BorderSize;
        BorderColor = _settings.BorderColor;
        BackColor = _settings.BackColor;
        Alpha = _settings.Alpha;
        Delay = _settings.Delay;
        FontName = _settings.Font;
        SecondaryPosition = _settings.SecondaryPosition;
        AutoSecondaryEnabled = _settings.AutoSecondaryEnabled;
        SecondaryNote = _settings.SecondaryPositionNote;
        SecondaryPositionEnabled = _settings.SecondaryPositionSupport != SubtitlePropertySupport.Unsupported;
    }

    public async Task ApplyFontSizeAsync(double value)
    {
        await _settings.SetFontSizeAsync(value).ConfigureAwait(true);
        FontSize = _settings.FontSize;
        StatusMessage = "字号 " + (int)Math.Round(_settings.FontSize);
    }

    public async Task ApplyPositionAsync(double value)
    {
        await _settings.SetPositionAsync(value).ConfigureAwait(true);
        Position = _settings.Position;
        StatusMessage = "位置 " + (int)Math.Round(_settings.Position);
    }

    public async Task ApplyTextColorAsync(string value)
    {
        await _settings.SetTextColorAsync(value).ConfigureAwait(true);
        TextColor = _settings.TextColor;
        StatusMessage = "文字颜色 " + _settings.TextColor;
    }

    public async Task ApplyBorderSizeAsync(double value)
    {
        await _settings.SetBorderSizeAsync(value).ConfigureAwait(true);
        BorderSize = _settings.BorderSize;
        StatusMessage = "描边宽度 " + _settings.BorderSize.ToString("0.#");
    }

    public async Task ApplyBorderColorAsync(string value)
    {
        await _settings.SetBorderColorAsync(value).ConfigureAwait(true);
        BorderColor = _settings.BorderColor;
        StatusMessage = "描边颜色 " + _settings.BorderColor;
    }

    public async Task ApplyBackColorAsync(string value)
    {
        await _settings.SetBackColorAsync(value).ConfigureAwait(true);
        BackColor = _settings.BackColor;
        StatusMessage = "背景颜色 " + _settings.BackColor;
    }

    public async Task ApplyAlphaAsync(double value)
    {
        await _settings.SetAlphaAsync(value).ConfigureAwait(true);
        Alpha = _settings.Alpha;
        StatusMessage = "不透明度 " + _settings.Alpha.ToString("0.00");
    }

    public async Task ApplyDelayAsync(double value)
    {
        await _settings.SetDelayAsync(value).ConfigureAwait(true);
        Delay = _settings.Delay;
        StatusMessage = "字幕延时 " + _settings.Delay.ToString("0.0") + "s";
    }

    public async Task ApplyFontNameAsync(string value)
    {
        await _settings.SetFontAsync(value).ConfigureAwait(true);
        FontName = _settings.Font;
        StatusMessage = string.IsNullOrWhiteSpace(_settings.Font) ? "已恢复默认字体" : "字体 " + _settings.Font;
    }

    public async Task ApplySecondaryPositionAsync(double value)
    {
        await _settings.SetSecondaryPositionAsync(value).ConfigureAwait(true);
        SecondaryPosition = _settings.SecondaryPosition;
        StatusMessage = "副字幕位置 " + (int)Math.Round(_settings.SecondaryPosition);
    }

    public async Task ApplyAutoSecondaryAsync(bool enabled)
    {
        await _settings.SetAutoSecondaryEnabledAsync(enabled).ConfigureAwait(true);
        AutoSecondaryEnabled = _settings.AutoSecondaryEnabled;
        StatusMessage = enabled ? "已开启内嵌轨自动副字幕" : "已关闭自动副字幕";
    }

    public async Task ImportFontAsync(string path)
    {
        try
        {
            var target = await _settings.ImportFontAsync(path).ConfigureAwait(true);
            StatusMessage = "字体已导入：" + target;
        }
        catch (Exception ex)
        {
            StatusMessage = "导入字体失败：" + ex.Message;
        }
    }

    public async Task ResetAsync()
    {
        await _settings.ResetAsync().ConfigureAwait(true);
        Sync();
        StatusMessage = "已恢复字幕默认设置";
    }
}

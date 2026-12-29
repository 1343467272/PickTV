using Microsoft.UI.Xaml;
using System;
using System.Collections.Generic;
using System.Threading.Tasks;
using Windows.UI;

namespace PickTV.WinUI.Services;

public interface IThemePreviewService
{
    Task<List<ThemeInfo>> GetAvailableThemesAsync();
    Task ApplyThemePreviewAsync(ThemeInfo theme);
    Task RevertThemePreviewAsync();
    Task SaveThemeAsync(ThemeInfo theme);
    ThemeInfo GetCurrentTheme();
}

public class ThemeInfo
{
    public string Name { get; set; } = string.Empty;
    public string DisplayName { get; set; } = string.Empty;
    public ElementTheme BaseTheme { get; set; }
    public Dictionary<string, Color> Colors { get; set; } = new();
    public bool IsCustom { get; set; }
    public string? PreviewImagePath { get; set; }
}

public class ThemePreviewService : IThemePreviewService
{
    private ThemeInfo? _originalTheme;
    private readonly List<ThemeInfo> _builtInThemes;

    public ThemePreviewService()
    {
        _builtInThemes = InitializeBuiltInThemes();
    }

    public Task<List<ThemeInfo>> GetAvailableThemesAsync()
    {
        return Task.FromResult(_builtInThemes);
    }

    public Task ApplyThemePreviewAsync(ThemeInfo theme)
    {
        // 保存当前主题以便恢复
        if (_originalTheme == null)
        {
            _originalTheme = GetCurrentTheme();
        }

        // 应用主题
        ApplyTheme(theme);

        return Task.CompletedTask;
    }

    public Task RevertThemePreviewAsync()
    {
        if (_originalTheme != null)
        {
            ApplyTheme(_originalTheme);
            _originalTheme = null;
        }

        return Task.CompletedTask;
    }

    public async Task SaveThemeAsync(ThemeInfo theme)
    {
        // 保存主题设置到本地
        var settingsService = App.Current.Services.GetService(typeof(Core.Services.IDatabaseService))
            as Core.Services.IDatabaseService;

        if (settingsService != null)
        {
            await settingsService.SaveSettingAsync("app_theme", theme.Name);
        }

        _originalTheme = null;
    }

    public ThemeInfo GetCurrentTheme()
    {
        var window = App.Current.MainWindow;
        if (window?.Content is FrameworkElement rootElement)
        {
            var baseTheme = rootElement.ActualTheme;
            var themeName = baseTheme == ElementTheme.Dark ? "dark" : "light";

            return _builtInThemes.Find(t => t.Name == themeName) ?? _builtInThemes[0];
        }

        return _builtInThemes[0];
    }

    private void ApplyTheme(ThemeInfo theme)
    {
        var window = App.Current.MainWindow;
        if (window?.Content is FrameworkElement rootElement)
        {
            rootElement.RequestedTheme = theme.BaseTheme;

            // 应用自定义颜色
            if (theme.IsCustom && theme.Colors.Count > 0)
            {
                ApplyCustomColors(theme.Colors);
            }
        }
    }

    private void ApplyCustomColors(Dictionary<string, Color> colors)
    {
        var resources = Application.Current.Resources;

        foreach (var (key, color) in colors)
        {
            if (resources.ContainsKey(key))
            {
                resources[key] = color;
            }
        }
    }

    private List<ThemeInfo> InitializeBuiltInThemes()
    {
        return new List<ThemeInfo>
        {
            new ThemeInfo
            {
                Name = "light",
                DisplayName = "浅色主题",
                BaseTheme = ElementTheme.Light,
                IsCustom = false
            },
            new ThemeInfo
            {
                Name = "dark",
                DisplayName = "深色主题",
                BaseTheme = ElementTheme.Dark,
                IsCustom = false
            },
            new ThemeInfo
            {
                Name = "auto",
                DisplayName = "跟随系统",
                BaseTheme = ElementTheme.Default,
                IsCustom = false
            },
            new ThemeInfo
            {
                Name = "blue",
                DisplayName = "蓝色主题",
                BaseTheme = ElementTheme.Dark,
                IsCustom = true,
                Colors = new Dictionary<string, Color>
                {
                    ["SystemAccentColor"] = Color.FromArgb(255, 0, 120, 215),
                    ["SystemAccentColorLight1"] = Color.FromArgb(255, 76, 160, 224),
                    ["SystemAccentColorLight2"] = Color.FromArgb(255, 129, 186, 232),
                    ["SystemAccentColorDark1"] = Color.FromArgb(255, 0, 99, 177),
                    ["SystemAccentColorDark2"] = Color.FromArgb(255, 0, 82, 147)
                }
            },
            new ThemeInfo
            {
                Name = "purple",
                DisplayName = "紫色主题",
                BaseTheme = ElementTheme.Dark,
                IsCustom = true,
                Colors = new Dictionary<string, Color>
                {
                    ["SystemAccentColor"] = Color.FromArgb(255, 136, 23, 152),
                    ["SystemAccentColorLight1"] = Color.FromArgb(255, 171, 71, 188),
                    ["SystemAccentColorLight2"] = Color.FromArgb(255, 206, 124, 222),
                    ["SystemAccentColorDark1"] = Color.FromArgb(255, 107, 17, 120),
                    ["SystemAccentColorDark2"] = Color.FromArgb(255, 84, 13, 94)
                }
            },
            new ThemeInfo
            {
                Name = "green",
                DisplayName = "绿色主题",
                BaseTheme = ElementTheme.Dark,
                IsCustom = true,
                Colors = new Dictionary<string, Color>
                {
                    ["SystemAccentColor"] = Color.FromArgb(255, 16, 124, 16),
                    ["SystemAccentColorLight1"] = Color.FromArgb(255, 76, 164, 76),
                    ["SystemAccentColorLight2"] = Color.FromArgb(255, 135, 200, 135),
                    ["SystemAccentColorDark1"] = Color.FromArgb(255, 13, 103, 13),
                    ["SystemAccentColorDark2"] = Color.FromArgb(255, 10, 80, 10)
                }
            },
            new ThemeInfo
            {
                Name = "red",
                DisplayName = "红色主题",
                BaseTheme = ElementTheme.Dark,
                IsCustom = true,
                Colors = new Dictionary<string, Color>
                {
                    ["SystemAccentColor"] = Color.FromArgb(255, 232, 17, 35),
                    ["SystemAccentColorLight1"] = Color.FromArgb(255, 239, 82, 95),
                    ["SystemAccentColorLight2"] = Color.FromArgb(255, 245, 147, 156),
                    ["SystemAccentColorDark1"] = Color.FromArgb(255, 194, 14, 29),
                    ["SystemAccentColorDark2"] = Color.FromArgb(255, 154, 11, 23)
                }
            }
        };
    }
}

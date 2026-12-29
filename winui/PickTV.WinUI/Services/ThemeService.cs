using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Media;
using System;
using Windows.UI;

namespace PickTV.WinUI.Services;

/// <summary>
/// 主题管理服务
/// </summary>
public class ThemeService
{
    private readonly Application _app;
    private bool _followSystem = false;

    public ThemeService(Application app)
    {
        _app = app;
        LoadThemeSettings();
    }

    public void SetTheme(ElementTheme theme)
    {
        if (Application.Current.Resources["ApplicationTheme"] is ElementTheme)
        {
            Application.Current.RequestedTheme = ConvertToAppTheme(theme);
        }
        SaveThemeSettings(theme);
    }

    public ElementTheme GetCurrentTheme()
    {
        return ConvertFromAppTheme(Application.Current.RequestedTheme);
    }

    public void ToggleTheme()
    {
        var current = GetCurrentTheme();
        var newTheme = current == ElementTheme.Dark ? ElementTheme.Light : ElementTheme.Dark;
        SetTheme(newTheme);
    }

    public void SetFollowSystem(bool followSystem)
    {
        _followSystem = followSystem;
        if (followSystem)
        {
            SetTheme(ElementTheme.Default);
        }
        SaveFollowSystemSetting(followSystem);
    }

    public bool IsFollowingSystem()
    {
        return _followSystem;
    }

    public void SetAccentColor(Color color)
    {
        try
        {
            var resources = Application.Current.Resources;
            resources["SystemAccentColor"] = color;
            resources["SystemAccentColorLight1"] = LightenColor(color, 0.2f);
            resources["SystemAccentColorLight2"] = LightenColor(color, 0.4f);
            resources["SystemAccentColorLight3"] = LightenColor(color, 0.6f);
            resources["SystemAccentColorDark1"] = DarkenColor(color, 0.2f);
            resources["SystemAccentColorDark2"] = DarkenColor(color, 0.4f);
            resources["SystemAccentColorDark3"] = DarkenColor(color, 0.6f);

            SaveAccentColor(color);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"Failed to set accent color: {ex.Message}");
        }
    }

    private Color LightenColor(Color color, float amount)
    {
        return Color.FromArgb(
            color.A,
            (byte)Math.Min(255, color.R + (255 - color.R) * amount),
            (byte)Math.Min(255, color.G + (255 - color.G) * amount),
            (byte)Math.Min(255, color.B + (255 - color.B) * amount)
        );
    }

    private Color DarkenColor(Color color, float amount)
    {
        return Color.FromArgb(
            color.A,
            (byte)(color.R * (1 - amount)),
            (byte)(color.G * (1 - amount)),
            (byte)(color.B * (1 - amount))
        );
    }

    private void LoadThemeSettings()
    {
        try
        {
            if (LocalSettingsStore.TryGetBool("FollowSystem", out var followSystem))
            {
                _followSystem = followSystem;
            }

            if (!_followSystem && LocalSettingsStore.TryGetInt("Theme", out var themeValue))
            {
                SetTheme((ElementTheme)themeValue);
            }

            if (LocalSettingsStore.TryGetInt("AccentColor", out var accentColor))
            {
                var colorValue = (uint)accentColor;
                var color = Color.FromArgb(
                    (byte)((colorValue >> 24) & 0xFF),
                    (byte)((colorValue >> 16) & 0xFF),
                    (byte)((colorValue >> 8) & 0xFF),
                    (byte)(colorValue & 0xFF)
                );
                SetAccentColor(color);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"Failed to load theme settings: {ex.Message}");
        }
    }

    private void SaveThemeSettings(ElementTheme theme)
    {
        try
        {
            LocalSettingsStore.Set("Theme", (int)theme);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"Failed to save theme settings: {ex.Message}");
        }
    }

    private void SaveFollowSystemSetting(bool followSystem)
    {
        try
        {
            LocalSettingsStore.Set("FollowSystem", followSystem);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"Failed to save follow system setting: {ex.Message}");
        }
    }

    private void SaveAccentColor(Color color)
    {
        try
        {
            var colorValue = (uint)((color.A << 24) | (color.R << 16) | (color.G << 8) | color.B);
            LocalSettingsStore.Set("AccentColor", (int)colorValue);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"Failed to save accent color: {ex.Message}");
        }
    }

    private ApplicationTheme ConvertToAppTheme(ElementTheme theme)
    {
        return theme == ElementTheme.Dark ? ApplicationTheme.Dark : ApplicationTheme.Light;
    }

    private ElementTheme ConvertFromAppTheme(ApplicationTheme theme)
    {
        return theme == ApplicationTheme.Dark ? ElementTheme.Dark : ElementTheme.Light;
    }
}

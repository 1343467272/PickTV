using Microsoft.UI.Xaml;
using System;

namespace PickTV.WinUI.Helpers;

public static class ThemeHelper
{
    public static event EventHandler<ElementTheme>? ThemeChanged;

    private static ElementTheme _currentTheme = ElementTheme.Default;

    public static ElementTheme CurrentTheme
    {
        get => _currentTheme;
        set
        {
            if (_currentTheme != value)
            {
                _currentTheme = value;
                ThemeChanged?.Invoke(null, value);
            }
        }
    }

    public static void ApplyTheme(FrameworkElement element)
    {
        if (element != null)
        {
            element.RequestedTheme = CurrentTheme;
        }
    }

    public static void ToggleTheme()
    {
        CurrentTheme = CurrentTheme switch
        {
            ElementTheme.Light => ElementTheme.Dark,
            ElementTheme.Dark => ElementTheme.Light,
            _ => GetSystemTheme()
        };
    }

    public static ElementTheme GetSystemTheme()
    {
        var uiSettings = new Windows.UI.ViewManagement.UISettings();
        var foreground = uiSettings.GetColorValue(Windows.UI.ViewManagement.UIColorType.Foreground);
        return foreground.R + foreground.G + foreground.B > 384 ? ElementTheme.Dark : ElementTheme.Light;
    }
}

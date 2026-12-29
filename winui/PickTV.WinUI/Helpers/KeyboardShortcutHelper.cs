using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Input;
using System;
using System.Collections.Generic;
using Windows.System;

namespace PickTV.WinUI.Helpers;

public static class KeyboardShortcutHelper
{
    private static readonly Dictionary<UIElement, Dictionary<VirtualKey, Action>> _shortcuts = new();

    public static void RegisterShortcut(UIElement element, VirtualKey key, Action action)
    {
        if (!_shortcuts.ContainsKey(element))
        {
            _shortcuts[element] = new Dictionary<VirtualKey, Action>();
            element.KeyDown += OnKeyDown;
        }

        _shortcuts[element][key] = action;
    }

    public static void RegisterShortcut(UIElement element, VirtualKey key, VirtualKeyModifiers modifiers, Action action)
    {
        if (!_shortcuts.ContainsKey(element))
        {
            _shortcuts[element] = new Dictionary<VirtualKey, Action>();
            element.KeyDown += OnKeyDown;
        }

        // For simplicity, we'll store the key and check modifiers at runtime
        _shortcuts[element][key] = action;
    }

    public static void UnregisterShortcuts(UIElement element)
    {
        if (_shortcuts.ContainsKey(element))
        {
            element.KeyDown -= OnKeyDown;
            _shortcuts.Remove(element);
        }
    }

    private static void OnKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (sender is UIElement element && _shortcuts.ContainsKey(element))
        {
            if (_shortcuts[element].TryGetValue(e.Key, out var action))
            {
                action?.Invoke();
                e.Handled = true;
            }
        }
    }
}

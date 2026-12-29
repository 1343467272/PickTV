using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Windows.Input;

namespace PickTV.WinUI.Services;

/// <summary>
/// 全局快捷键服务
/// </summary>
public class HotkeyService : IDisposable
{
    private Dictionary<int, Action> _hotkeyActions = new();
    private int _currentId = 0;

    [DllImport("user32.dll")]
    private static extern bool RegisterHotKey(IntPtr hWnd, int id, uint fsModifiers, uint vk);

    [DllImport("user32.dll")]
    private static extern bool UnregisterHotKey(IntPtr hWnd, int id);

    // 修饰键
    private const uint MOD_ALT = 0x0001;
    private const uint MOD_CONTROL = 0x0002;
    private const uint MOD_SHIFT = 0x0004;
    private const uint MOD_WIN = 0x0008;

    public bool RegisterHotkey(IntPtr windowHandle, uint modifiers, uint key, Action action)
    {
        var id = _currentId++;
        if (RegisterHotKey(windowHandle, id, modifiers, key))
        {
            _hotkeyActions[id] = action;
            return true;
        }
        return false;
    }

    public void UnregisterAll(IntPtr windowHandle)
    {
        foreach (var id in _hotkeyActions.Keys)
        {
            UnregisterHotKey(windowHandle, id);
        }
        _hotkeyActions.Clear();
    }

    public void Dispose()
    {
        _hotkeyActions.Clear();
    }
}

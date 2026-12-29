using System;

namespace PickTV.Player.Services;

/// <summary>
/// 键盘转发器：把宿主窗口 / XAML 内容收到的按键转换成 mpv 的 `keydown` / `keyup` / `keypress`
/// 命令，经 IPC 送给 mpv。对齐 AinanPlayer 的 `MapVkToMpvKey` + `InstanceWndProc` 逻辑。
///
/// 为什么需要：mpv 在 `--wid` 嵌入模式下的子窗口是 `WS_DISABLED`，收不到键盘，所以必须由宿主转发。
/// F/ESC 被拦截为应用窗口全屏切换（与 AinanPlayer 一致），其余按键交给 mpv（input.conf 绑定）。
/// </summary>
public sealed class MpvInputForwarder
{
    private readonly IMpvPlayer _player;
    private readonly Action _toggleFullScreen;
    private readonly Func<bool> _isFullScreen;

    public MpvInputForwarder(IMpvPlayer player, Action toggleFullScreen, Func<bool> isFullScreen)
    {
        _player = player;
        _toggleFullScreen = toggleFullScreen;
        _isFullScreen = isFullScreen;
    }

    /// <summary>处理按键按下；返回 true 表示已消费（调用方不应再处理）。</summary>
    public bool HandleKeyDown(int virtualKey)
    {
        // SPACE：菜单打开时交给 uosc（用于菜单内空格），否则直接切暂停。
        if (virtualKey == 0x20)
        {
            if (_player.IsUoscMenuOpen)
            {
                _player.Command(new[] { "keydown", "SPACE" });
            }
            else
            {
                _player.Command(new[] { "cycle", "pause" });
            }
            return true;
        }

        var key = MapVkToMpvKey(virtualKey);
        if (string.IsNullOrEmpty(key))
        {
            return false;
        }

        switch (key)
        {
            case "f":
                // 与 AinanPlayer 一致：F 切换应用窗口全屏（input.conf 里 F 被绑成了字幕字体切换）。
                _toggleFullScreen();
                return true;

            case "ESC":
                if (_player.IsUoscMenuOpen)
                {
                    _player.Command(new[] { "keypress", "ESC" });
                }
                else if (_isFullScreen())
                {
                    _toggleFullScreen();
                }
                else
                {
                    _player.Command(new[] { "keypress", "ESC" });
                }
                return true;

            default:
                _player.Command(new[] { "keydown", key });
                return true;
        }
    }

    /// <summary>处理按键抬起。</summary>
    public bool HandleKeyUp(int virtualKey)
    {
        if (virtualKey == 0x20)
        {
            if (_player.IsUoscMenuOpen)
            {
                _player.Command(new[] { "keyup", "SPACE" });
            }
            return true;
        }

        var key = MapVkToMpvKey(virtualKey);
        if (!string.IsNullOrEmpty(key))
        {
            _player.Command(new[] { "keyup", key });
            return true;
        }

        return false;
    }

    /// <summary>处理字符输入（菜单搜索等）。</summary>
    public bool HandleChar(char character)
    {
        if (character == ' ')
        {
            return true;
        }

        if (character >= ' ' && character != '\u007f')
        {
            _player.Command(new[] { "keypress", character.ToString() });
        }

        return true;
    }

    /// <summary>
    /// 把 IME 组合完成的文本逐字送给 mpv（mpv 认得 Unicode 字符作为键，uosc 的 any_unicode
    /// 绑定会把它插入搜索框）。用于中文/日文等输入法。
    /// </summary>
    public bool HandleText(string text)
    {
        if (string.IsNullOrEmpty(text))
        {
            return false;
        }

        var sent = false;
        foreach (var ch in text)
        {
            if (ch < ' ' || ch == '\u007f')
            {
                continue;
            }

            _player.Command(new[] { "keypress", ch.ToString() });
            sent = true;
        }

        return sent;
    }

    /// <summary>Virtual-Key → mpv 键名（复刻 AinanPlayer.MapVkToMpvKey）。</summary>
    public static string MapVkToMpvKey(int vk)
    {
        switch (vk)
        {
            case 8: return "BS";
            case 9: return "TAB";
            case 13: return "ENTER";
            case 27: return "ESC";
            case 32: return "SPACE";
            case 33: return "PGUP";
            case 34: return "PGDWN";
            case 35: return "END";
            case 36: return "HOME";
            case 37: return "LEFT";
            case 38: return "UP";
            case 39: return "RIGHT";
            case 40: return "DOWN";
            case 46: return "DEL";
        }

        if (vk >= 48 && vk <= 57)
        {
            return ((char)vk).ToString();
        }

        if (vk >= 65 && vk <= 90)
        {
            return ((char)(vk + 32)).ToString();
        }

        if (vk >= 96 && vk <= 105)
        {
            return "KP" + (vk - 96);
        }

        switch (vk)
        {
            case 106: return "KP_MULTIPLY";
            case 107: return "KP_ADD";
            case 109: return "KP_SUBTRACT";
            case 110: return "KP_DEC";
            case 111: return "KP_DIVIDE";
        }

        if (vk >= 112 && vk <= 123)
        {
            return "F" + (vk - 111);
        }

        switch (vk)
        {
            case 186: return ";";
            case 187: return "=";
            case 188: return ",";
            case 189: return "-";
            case 190: return ".";
            case 191: return "/";
            case 192: return "`";
            case 219: return "[";
            case 220: return "\\";
            case 221: return "]";
            case 222: return "'";
            default: return string.Empty;
        }
    }
}

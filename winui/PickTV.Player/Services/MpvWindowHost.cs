using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;

namespace PickTV.Player.Services;

/// <summary>
/// mpv 的宿主窗口。对齐 AinanPlayer/CatPawPlayer 的做法：
///   - 不是主窗口的 WS_CHILD 子窗口，而是一个由主窗口拥有（owner）的 **WS_POPUP | WS_EX_TOOLWINDOW** 顶层窗口，
///     用 **屏幕坐标** 定位到播放区。这样它完全位于 WinUI 内容岛（DesktopChildSiteBridge）之上，
///     既不会被 XAML 覆盖，也能正常收到鼠标/键盘消息；
///   - 在自注册的 WndProc 里把鼠标事件通过 mpv IPC 转发给 mpv 进程
///     （mouse / keydown / keyup），因为 mpv 在 Windows 嵌入模式下自身的子窗口收不到鼠标。
/// </summary>
public sealed class MpvWindowHost : IDisposable
{
    private const int WS_POPUP = unchecked((int)0x80000000);
    private const int WS_VISIBLE = 0x10000000;
    private const int WS_CLIPSIBLINGS = 0x04000000;
    private const int WS_CLIPCHILDREN = 0x02000000;
    private const int WS_EX_TOOLWINDOW = 0x00000080;

    private const uint SWP_NOZORDER = 0x0004;
    private const uint SWP_NOACTIVATE = 0x0010;
    private const uint SWP_NOMOVE = 0x0002;
    private const uint SWP_NOSIZE = 0x0001;
    private const uint SWP_SHOWWINDOW = 0x0040;
    private const int SW_HIDE = 0;
    private const int SW_SHOW = 5;

    private const uint WM_SETCURSOR = 0x0020;
    private const uint WM_KEYDOWN = 0x0100;
    private const uint WM_KEYUP = 0x0101;
    private const uint WM_CHAR = 0x0102;
    private const uint WM_SYSKEYDOWN = 0x0104;
    private const uint WM_SYSKEYUP = 0x0105;
    private const uint WM_MOUSEMOVE = 0x0200;
    private const uint WM_LBUTTONDOWN = 0x0201;
    private const uint WM_LBUTTONUP = 0x0202;
    private const uint WM_LBUTTONDBLCLK = 0x0203;
    private const uint WM_RBUTTONDOWN = 0x0204;
    private const uint WM_RBUTTONUP = 0x0205;
    private const uint WM_MOUSEWHEEL = 0x020A;

    // IME / 组合输入
    private const uint WM_IME_SETCONTEXT = 0x0281;
    private const uint WM_IME_STARTCOMPOSITION = 0x010D;
    private const uint WM_IME_ENDCOMPOSITION = 0x010E;
    private const uint WM_IME_COMPOSITION = 0x010F;
    private const uint WM_IME_CHAR = 0x0286;
    private const int VK_PROCESSKEY = 0xE5;
    private const int GCS_COMPSTR = 0x0008;
    private const int GCS_RESULTSTR = 0x0800;
    private const uint IACE_DEFAULT = 0x0010;
    /// <summary>自定义消息：把「uosc 文本输入是否激活」从事件线程同步到 UI 线程后启用 IME。</summary>
    private const uint WM_APP_IME_SYNC = 0x8000 + 0x0001;

    private const int GWLP_USERDATA = -21;
    private const int IDC_ARROW = 32512;

    private const string WindowClassName = "PickTVMpvHostClass";

    private delegate IntPtr WndProcDelegate(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    // 委托必须保持存活，否则窗口类回调会被 GC 回收。
    private static readonly WndProcDelegate StaticWndProc = WindowProc;
    private static bool _classRegistered;

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct WNDCLASSEX
    {
        public uint cbSize;
        public uint style;
        public IntPtr lpfnWndProc;
        public int cbClsExtra;
        public int cbWndExtra;
        public IntPtr hInstance;
        public IntPtr hIcon;
        public IntPtr hCursor;
        public IntPtr hbrBackground;
        [MarshalAs(UnmanagedType.LPWStr)] public string lpszMenuName;
        [MarshalAs(UnmanagedType.LPWStr)] public string lpszClassName;
        public IntPtr hIconSm;
    }

    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern ushort RegisterClassEx(ref WNDCLASSEX lpwcx);

    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateWindowEx(
        int dwExStyle,
        string lpClassName,
        string lpWindowName,
        int dwStyle,
        int x,
        int y,
        int nWidth,
        int nHeight,
        IntPtr hWndParent,
        IntPtr hMenu,
        IntPtr hInstance,
        IntPtr lpParam);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool DestroyWindow(IntPtr hWnd);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);

    [DllImport("user32.dll")]
    private static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);

    [DllImport("user32.dll")]
    private static extern IntPtr DefWindowProc(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll")]
    private static extern IntPtr LoadCursor(IntPtr hInstance, IntPtr lpCursorName);

    [DllImport("user32.dll")]
    private static extern IntPtr SetCursor(IntPtr hCursor);

    [DllImport("user32.dll")]
    private static extern IntPtr SetFocus(IntPtr hWnd);

    [DllImport("user32.dll")]
    private static extern bool GetClientRect(IntPtr hWnd, out RECT lpRect);

    [StructLayout(LayoutKind.Sequential)]
    private struct RECT
    {
        public int Left;
        public int Top;
        public int Right;
        public int Bottom;
    }

    [DllImport("user32.dll", EntryPoint = "GetWindowLongPtrW", SetLastError = true)]
    private static extern IntPtr GetWindowLongPtr64(IntPtr hWnd, int nIndex);

    [DllImport("user32.dll", EntryPoint = "GetWindowLongW", SetLastError = true)]
    private static extern int GetWindowLong32(IntPtr hWnd, int nIndex);

    [DllImport("user32.dll", EntryPoint = "SetWindowLongPtrW", SetLastError = true)]
    private static extern IntPtr SetWindowLongPtr64(IntPtr hWnd, int nIndex, IntPtr dwNewLong);

    [DllImport("user32.dll", EntryPoint = "SetWindowLongW", SetLastError = true)]
    private static extern int SetWindowLong32(IntPtr hWnd, int nIndex, int dwNewLong);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr GetModuleHandle(string? lpModuleName);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool PostMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    [DllImport("imm32.dll")]
    private static extern IntPtr ImmGetContext(IntPtr hWnd);

    [DllImport("imm32.dll")]
    private static extern bool ImmReleaseContext(IntPtr hWnd, IntPtr hIMC);

    [DllImport("imm32.dll")]
    private static extern IntPtr ImmAssociateContext(IntPtr hWnd, IntPtr hIMC);

    [DllImport("imm32.dll")]
    private static extern bool ImmAssociateContextEx(IntPtr hWnd, IntPtr hIMC, uint dwFlags);

    [DllImport("imm32.dll", CharSet = CharSet.Unicode)]
    private static extern int ImmGetCompositionStringW(IntPtr hIMC, int dwIndex, byte[]? lpBuf, int dwBufLen);

    [DllImport("imm32.dll")]
    private static extern IntPtr ImmCreateContext();

    [DllImport("imm32.dll")]
    private static extern bool ImmDestroyContext(IntPtr hIMC);

    private GCHandle _selfHandle;
    private IMpvPlayer? _player;
    private MpvInputForwarder? _inputForwarder;
    private bool _clickPendingInVideoArea;

    // IME 状态：只有 uosc 文本输入激活时才让输入法接管宿主窗口的按键。
    private IntPtr _savedImeContext;
    private IntPtr _createdImeContext;
    private bool _imeEnabled;
    private bool _imeComposing;
    private bool _imeResultHandled;

    public IntPtr Handle { get; private set; }

    public bool IsCreated => Handle != IntPtr.Zero;

    /// <summary>绑定播放器，用于把宿主窗口收到的鼠标消息通过 IPC 转发给 mpv，并同步 IME 状态。</summary>
    public void AttachPlayer(IMpvPlayer player)
    {
        if (_player != null)
        {
            _player.PropertyChanged -= OnPlayerPropertyChanged;
        }

        _player = player;

        if (_player != null)
        {
            _player.PropertyChanged += OnPlayerPropertyChanged;
        }
    }

    /// <summary>uosc 打开/关闭文本搜索框时会改 mpv 的 input-ime；跨线程 post 到窗口线程再启用 IME。</summary>
    private void OnPlayerPropertyChanged(object? sender, MpvPropertyChangeEventArgs e)
    {
        if (!string.Equals(e.PropertyName, "input-ime", StringComparison.Ordinal))
        {
            return;
        }

        LogIme($"player input-ime -> {_player?.IsImeActive} (handle={(Handle != IntPtr.Zero)})");
        if (Handle == IntPtr.Zero)
        {
            return;
        }

        PostMessage(Handle, WM_APP_IME_SYNC, _player?.IsImeActive == true ? new IntPtr(1) : IntPtr.Zero, IntPtr.Zero);
    }

    /// <summary>绑定键盘转发器（宿主窗口拿到焦点时的按键走这里）。</summary>
    public void AttachInput(MpvInputForwarder forwarder) => _inputForwarder = forwarder;

    /// <summary>创建宿主 popup 窗口（owner = 主窗口，x/y/width/height 为屏幕像素）。</summary>
    public bool Create(IntPtr owner, int x, int y, int width, int height)
    {
        if (Handle != IntPtr.Zero)
        {
            return true;
        }

        if (!OperatingSystem.IsWindows() || owner == IntPtr.Zero)
        {
            return false;
        }

        EnsureClassRegistered();

        _selfHandle = GCHandle.Alloc(this);

        Handle = CreateWindowEx(
            WS_EX_TOOLWINDOW,
            WindowClassName,
            "PickTV mpv host",
            WS_POPUP | WS_VISIBLE | WS_CLIPSIBLINGS | WS_CLIPCHILDREN,
            x,
            y,
            Math.Max(1, width),
            Math.Max(1, height),
            owner,
            IntPtr.Zero,
            GetModuleHandle(null),
            IntPtr.Zero);

        if (Handle == IntPtr.Zero)
        {
            _selfHandle.Free();
            return false;
        }

        SetWindowLongPtr(Handle, GWLP_USERDATA, GCHandle.ToIntPtr(_selfHandle));

        // 初始禁用 IME 并保存原始上下文：只有 uosc 文本搜索框激活（mpv input-ime=true）时才恢复，
        // 平时不让输入法抢 f/空格 等播放快捷键。
        _savedImeContext = ImmAssociateContext(Handle, IntPtr.Zero);
        _imeEnabled = false;
        return true;
    }

    private static void EnsureClassRegistered()
    {
        if (_classRegistered)
        {
            return;
        }

        var windowClass = new WNDCLASSEX
        {
            cbSize = (uint)Marshal.SizeOf<WNDCLASSEX>(),
            // CS_HREDRAW | CS_VREDRAW | CS_DBLCLKS：双击消息需要 CS_DBLCLKS。
            style = 11,
            lpfnWndProc = Marshal.GetFunctionPointerForDelegate(StaticWndProc),
            hInstance = GetModuleHandle(null),
            hCursor = LoadCursor(IntPtr.Zero, (IntPtr)IDC_ARROW),
            hbrBackground = IntPtr.Zero,
            lpszMenuName = string.Empty,
            lpszClassName = WindowClassName,
        };

        // 类已注册时 RegisterClassEx 返回 0 并置 ERROR_CLASS_ALREADY_EXISTS(1410)；两种情况都继续。
        RegisterClassEx(ref windowClass);
        _classRegistered = true;
    }

    private static MpvWindowHost? GetHost(IntPtr hWnd)
    {
        var pointer = GetWindowLongPtr(hWnd, GWLP_USERDATA);
        if (pointer == IntPtr.Zero)
        {
            return null;
        }

        try
        {
            return GCHandle.FromIntPtr(pointer).Target as MpvWindowHost;
        }
        catch
        {
            return null;
        }
    }

    private static IntPtr WindowProc(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam)
    {
        var host = GetHost(hWnd);

        switch (msg)
        {
            case WM_SETCURSOR:
                SetCursor(LoadCursor(IntPtr.Zero, (IntPtr)IDC_ARROW));
                return new IntPtr(1);

            case WM_MOUSEMOVE:
                ForwardMouse(host, lParam);
                break;

            case WM_LBUTTONDOWN:
                SetFocus(hWnd);
                ForwardMouse(host, lParam);
                if (host != null && ShouldForwardAsControl(host, hWnd, lParam))
                {
                    host._clickPendingInVideoArea = false;
                    ForwardKey(host, "keydown", "MBTN_LEFT");
                }
                else if (host != null)
                {
                    // 视频区域：uosc 的 mbtn_left 绑定此时处于禁用状态，按下先不转发，等抬起时直接切暂停。
                    host._clickPendingInVideoArea = true;
                }
                return IntPtr.Zero;

            case WM_LBUTTONUP:
                ForwardMouse(host, lParam);
                if (host != null && host._clickPendingInVideoArea)
                {
                    host._clickPendingInVideoArea = false;
                    host._player?.Command(new[] { "cycle", "pause" });
                }
                else
                {
                    ForwardKey(host, "keyup", "MBTN_LEFT");
                }
                return IntPtr.Zero;

            case WM_LBUTTONDBLCLK:
                ForwardMouse(host, lParam);
                ForwardKey(host, "keypress", "MBTN_LEFT_DBL");
                return IntPtr.Zero;

            case WM_RBUTTONDOWN:
                SetFocus(hWnd);
                ForwardMouse(host, lParam);
                ForwardKey(host, "keydown", "MBTN_RIGHT");
                return IntPtr.Zero;

            case WM_RBUTTONUP:
                ForwardMouse(host, lParam);
                ForwardKey(host, "keyup", "MBTN_RIGHT");
                return IntPtr.Zero;

            case WM_MOUSEWHEEL:
                ForwardMouse(host, lParam);
                var delta = (short)((((long)wParam) >> 16) & 0xFFFF);
                ForwardKey(host, "keypress", delta > 0 ? "WHEEL_UP" : "WHEEL_DOWN");
                return IntPtr.Zero;

            case WM_KEYDOWN:
            case WM_SYSKEYDOWN:
                // 组合输入中（或输入法已消费该键 → VK_PROCESSKEY）时，按键归输入法，不能转发给 mpv，
                // 否则拼音字母会被 uosc 当成正文插进搜索框。
                if (host != null && (host._imeComposing || wParam.ToInt32() == VK_PROCESSKEY))
                {
                    LogIme($"WM_KEYDOWN vk={wParam.ToInt32()} composing={host._imeComposing} -> IME");
                    break;
                }

                if (host?._imeEnabled == true)
                {
                    LogIme($"WM_KEYDOWN vk={wParam.ToInt32()} -> forward");
                }

                if (host?._inputForwarder?.HandleKeyDown(wParam.ToInt32()) == true)
                {
                    return IntPtr.Zero;
                }
                break;

            case WM_KEYUP:
            case WM_SYSKEYUP:
                if (host != null && (host._imeComposing || wParam.ToInt32() == VK_PROCESSKEY))
                {
                    break;
                }

                if (host?._inputForwarder?.HandleKeyUp(wParam.ToInt32()) == true)
                {
                    return IntPtr.Zero;
                }
                break;

            case WM_CHAR:
                if (host?._imeEnabled == true)
                {
                    LogIme($"WM_CHAR {(int)wParam.ToInt32()} composing={host?._imeComposing}");
                }

                if (host?._imeComposing == true)
                {
                    return IntPtr.Zero;
                }

                if (host?._inputForwarder?.HandleChar((char)wParam.ToInt32()) == true)
                {
                    return IntPtr.Zero;
                }
                break;

            case WM_IME_STARTCOMPOSITION:
                LogIme("WM_IME_STARTCOMPOSITION");
                if (host != null)
                {
                    host._imeComposing = true;
                    host._imeResultHandled = false;
                }
                break;

            case WM_IME_ENDCOMPOSITION:
                LogIme("WM_IME_ENDCOMPOSITION");
                if (host != null)
                {
                    host._imeComposing = false;
                }
                break;

            case WM_IME_COMPOSITION:
                host?.HandleImeComposition(lParam);
                return IntPtr.Zero;

            case WM_IME_CHAR:
                // 结果串已在 WM_IME_COMPOSITION 里转发过时不再重复；仅覆盖只发 WM_IME_CHAR 的输入法。
                LogIme($"WM_IME_CHAR {(int)wParam.ToInt32()} handled={host?._imeResultHandled}");
                if (host is { _imeResultHandled: false })
                {
                    host._inputForwarder?.HandleChar((char)wParam.ToInt32());
                }
                return IntPtr.Zero;

            case WM_APP_IME_SYNC:
                LogIme($"WM_APP_IME_SYNC enabled={wParam != IntPtr.Zero}");
                host?.SetImeEnabled(wParam != IntPtr.Zero);
                return IntPtr.Zero;
        }

        return DefWindowProc(hWnd, msg, wParam, lParam);
    }

    /// <summary>
    /// 是否应把这次单击转发给 uosc（而不是当作视频区点击去切暂停）：
    /// uosc 菜单打开时任何位置都算；否则按控件区（顶/底）判断。
    /// </summary>
    private static bool ShouldForwardAsControl(MpvWindowHost host, IntPtr hWnd, IntPtr lParam)
    {
        if (host._player?.IsUoscMenuOpen == true)
        {
            return true;
        }

        return IsInControlRegion(hWnd, lParam);
    }

    /// <summary>
    /// 判断点击是否落在 uosc 的控件区（底部控制条 / 进度条，或顶部状态条）。
    /// 对齐 AinanPlayer：顶部约 8%、底部约 28%（下限 60/220px）视为控件区。
    /// </summary>
    private static bool IsInControlRegion(IntPtr hWnd, IntPtr lParam)
    {
        if (!GetClientRect(hWnd, out var rect))
        {
            return false;
        }

        var height = rect.Bottom - rect.Top;
        if (height <= 0)
        {
            return false;
        }

        var y = (short)(((long)lParam >> 16) & 0xFFFF);
        var topRegion = Math.Max(60, (int)(height * 0.08));
        var bottomRegion = Math.Max(220, (int)(height * 0.28));
        return y <= topRegion || y >= height - bottomRegion;
    }

    private static void ForwardMouse(MpvWindowHost? host, IntPtr lParam)
    {
        if (host?._player == null)
        {
            return;
        }

        var raw = (long)lParam;
        var x = (short)(raw & 0xFFFF);
        var y = (short)((raw >> 16) & 0xFFFF);
        host._player.Command(new[] { "mouse", x.ToString(), y.ToString() });
    }

    private static void ForwardKey(MpvWindowHost? host, string command, string key)
    {
        host?._player?.Command(new[] { command, key });
    }

    /// <summary>
    /// 在窗口线程上启用/禁用系统 IME。启用时恢复创建窗口时保存的 IME 上下文；若窗口本来就没有
    /// 上下文，则先按默认上下文关联，再退回 ImmCreateContext 显式创建，确保输入法能真正接管。
    /// </summary>
    private void SetImeEnabled(bool enabled)
    {
        if (Handle == IntPtr.Zero)
        {
            LogIme($"SetImeEnabled({enabled}) skipped: Handle=0");
            return;
        }

        if (enabled == _imeEnabled)
        {
            LogIme($"SetImeEnabled({enabled}) skipped: already {_imeEnabled}");
            return;
        }

        _imeEnabled = enabled;
        if (enabled)
        {
            if (_savedImeContext != IntPtr.Zero)
            {
                ImmAssociateContext(Handle, _savedImeContext);
            }
            else
            {
                ImmAssociateContextEx(Handle, IntPtr.Zero, IACE_DEFAULT);
                var current = ImmGetContext(Handle);
                if (current != IntPtr.Zero)
                {
                    ImmReleaseContext(Handle, current);
                }
                else
                {
                    var created = ImmCreateContext();
                    if (created != IntPtr.Zero)
                    {
                        _createdImeContext = created;
                        ImmAssociateContext(Handle, created);
                    }
                }
            }

            // 文本输入激活时把焦点收进宿主窗口：否则按键会走 XAML 的 PreviewKeyDown，
            // 那条路径只用宿主窗口之外（WinUI）的 IME 上下文，中文不会进 mpv。
            SetFocus(Handle);
        }
        else
        {
            var previous = ImmAssociateContext(Handle, IntPtr.Zero);
            if (previous != IntPtr.Zero)
            {
                _savedImeContext = previous;
            }
        }

        var probe = ImmGetContext(Handle);
        if (probe != IntPtr.Zero)
        {
            ImmReleaseContext(Handle, probe);
        }

        LogIme($"SetImeEnabled({enabled}) saved={_savedImeContext} created={_createdImeContext} himc={(probe != IntPtr.Zero)}");
    }

    private static readonly object ImeLogGate = new();

    /// <summary>IME 诊断日志（%LOCALAPPDATA%\PickTV\ime.log），用于定位输入法问题。</summary>
    private static void LogIme(string message)
    {
        try
        {
            var directory = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "PickTV");
            Directory.CreateDirectory(directory);
            lock (ImeLogGate)
            {
                File.AppendAllText(
                    Path.Combine(directory, "ime.log"),
                    DateTime.Now.ToString("HH:mm:ss.fff") + " [host] " + message + Environment.NewLine);
            }
        }
        catch
        {
            // 诊断日志失败不影响播放。
        }
    }

    /// <summary>读取 IME 组合结果，逐字转发给 mpv（uosc 的 any_unicode 绑定会插入搜索框）。</summary>
    private void HandleImeComposition(IntPtr lParam)
    {
        var flags = lParam.ToInt64();
        var himc = ImmGetContext(Handle);
        if (himc == IntPtr.Zero)
        {
            return;
        }

        try
        {
            if ((flags & GCS_RESULTSTR) != 0)
            {
                var result = GetCompositionString(himc, GCS_RESULTSTR);
                LogIme($"WM_IME_COMPOSITION result='{result}'");
                if (!string.IsNullOrEmpty(result))
                {
                    _imeResultHandled = true;
                    _inputForwarder?.HandleText(result);
                }
            }

            if ((flags & GCS_COMPSTR) != 0)
            {
                var composing = GetCompositionString(himc, GCS_COMPSTR);
                LogIme($"WM_IME_COMPOSITION comp='{composing}'");
                _imeComposing = !string.IsNullOrEmpty(composing);
            }
        }
        finally
        {
            ImmReleaseContext(Handle, himc);
        }
    }

    private string GetCompositionString(IntPtr himc, int index)
    {
        var size = ImmGetCompositionStringW(himc, index, null, 0);
        if (size <= 0)
        {
            return string.Empty;
        }

        var buffer = new byte[size];
        var written = ImmGetCompositionStringW(himc, index, buffer, size);
        return written <= 0 ? string.Empty : Encoding.Unicode.GetString(buffer, 0, written);
    }

    /// <summary>按屏幕坐标定位并显示宿主窗口。</summary>
    public void SetBounds(int screenX, int screenY, int width, int height)
    {
        if (Handle == IntPtr.Zero)
        {
            return;
        }

        SetWindowPos(
            Handle,
            IntPtr.Zero,
            screenX,
            screenY,
            Math.Max(1, width),
            Math.Max(1, height),
            SWP_NOZORDER | SWP_NOACTIVATE);
    }

    public void Show()
    {
        if (Handle == IntPtr.Zero)
        {
            return;
        }

        ShowWindow(Handle, SW_SHOW);
    }

    public void Hide()
    {
        if (Handle == IntPtr.Zero)
        {
            return;
        }

        ShowWindow(Handle, SW_HIDE);
    }

    public void Dispose()
    {
        if (_player != null)
        {
            _player.PropertyChanged -= OnPlayerPropertyChanged;
            _player = null;
        }

        if (Handle != IntPtr.Zero)
        {
            // 恢复创建时保存的 IME 上下文，再销毁窗口（避免残留 IME 状态）。
            if (_imeEnabled && _savedImeContext != IntPtr.Zero)
            {
                ImmAssociateContext(Handle, _savedImeContext);
            }

            DestroyWindow(Handle);
            Handle = IntPtr.Zero;
        }

        if (_createdImeContext != IntPtr.Zero)
        {
            ImmDestroyContext(_createdImeContext);
            _createdImeContext = IntPtr.Zero;
        }

        _inputForwarder = null;

        if (_selfHandle.IsAllocated)
        {
            _selfHandle.Free();
        }
    }

    private static IntPtr GetWindowLongPtr(IntPtr hWnd, int nIndex)
    {
        return IntPtr.Size == 8
            ? GetWindowLongPtr64(hWnd, nIndex)
            : new IntPtr(GetWindowLong32(hWnd, nIndex));
    }

    private static IntPtr SetWindowLongPtr(IntPtr hWnd, int nIndex, IntPtr value)
    {
        return IntPtr.Size == 8
            ? SetWindowLongPtr64(hWnd, nIndex, value)
            : new IntPtr(SetWindowLong32(hWnd, nIndex, value.ToInt32()));
    }
}

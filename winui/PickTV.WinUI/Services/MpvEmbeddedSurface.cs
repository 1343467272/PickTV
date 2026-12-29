using System;
using System.Runtime.InteropServices;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using PickTV.Player.Services;
using Windows.Foundation;

namespace PickTV.WinUI.Services;

/// <summary>
/// 把 mpv 嵌入到某个 XAML 元素区域的共享帮助类。
/// 宿主是主窗口拥有的 WS_POPUP | WS_EX_TOOLWINDOW 顶层窗口（见 <see cref="MpvWindowHost"/>），
/// 因此这里用 **屏幕坐标** 定位，并跟随尺寸 / DPI / 窗口移动重算边界。
/// VodPlayerPage 与 MediaPlayerControl 共用，避免两套实现分叉。
/// </summary>
public sealed class MpvEmbeddedSurface : IDisposable
{
    [StructLayout(LayoutKind.Sequential)]
    private struct POINT
    {
        public int X;
        public int Y;
    }

    [DllImport("user32.dll")]
    private static extern bool ClientToScreen(IntPtr hWnd, ref POINT lpPoint);

    private MpvWindowHost? _host;
    private FrameworkElement? _container;
    private Window? _window;
    private IntPtr _owner;
    private bool _xamlRootSubscribed;
    private bool _keyboardAttached;
    private MpvInputForwarder? _inputForwarder;
    private bool _disposed;
    private bool _hasBounds;
    private (int x, int y, int width, int height) _lastBounds;

    public IntPtr Handle => _host is { IsCreated: true } ? _host.Handle : IntPtr.Zero;

    public bool IsCreated => _host is { IsCreated: true };

    public bool Create(FrameworkElement container, Window window, IMpvPlayer player)
    {
        if (_disposed)
        {
            throw new ObjectDisposedException(nameof(MpvEmbeddedSurface));
        }

        _container = container;
        _window = window;
        _owner = WinRT.Interop.WindowNative.GetWindowHandle(window);

        _host = new MpvWindowHost();
        _host.AttachPlayer(player);
        _inputForwarder = new MpvInputForwarder(player, ToggleWindowFullScreen, IsWindowFullScreen);
        _host.AttachInput(_inputForwarder);

        // 先按当前布局算一次屏幕坐标；尚未布局（0 尺寸）时用占位矩形，Loaded 后会再算。
        var (x, y, width, height) = ComputeScreenBounds();
        if (!_host.Create(_owner, x, y, width, height))
        {
            _host.Dispose();
            _host = null;
            return false;
        }

        container.SizeChanged += OnContainerSizeChanged;
        container.Loaded += OnContainerLoaded;
        // SizeChanged 触发时元素位置往往还没更新（arrange 尚未结束），只靠它会用
        // 「旧位置 + 新尺寸」摆窗口；LayoutUpdated 在布局完成后触发，用它兜底重算。
        container.LayoutUpdated += OnContainerLayoutUpdated;
        AttachXamlRoot();

        // 模态弹窗必须能被看见/点到：弹窗期间隐藏视频顶层窗口（见 DialogGate）。
        DialogGate.DialogOpened += OnDialogOpened;
        DialogGate.DialogClosed += OnDialogClosed;

        if (window.AppWindow != null)
        {
            window.AppWindow.Changed += OnAppWindowChanged;
        }

        UpdateBounds();
        return true;
    }

    private void OnContainerSizeChanged(object sender, SizeChangedEventArgs e)
    {
        // 延后到布局完成后再算边界，避免 TransformToVisual 仍返回旧位置。
        var dispatcher = _container?.DispatcherQueue;
        if (dispatcher == null || !dispatcher.TryEnqueue(UpdateBoundsIfChanged))
        {
            UpdateBoundsIfChanged();
        }
    }

    private void OnContainerLayoutUpdated(object? sender, object e) => UpdateBoundsIfChanged();

    private void OnDialogOpened() => Hide();

    private void OnDialogClosed() => UpdateBounds();

    private void OnContainerLoaded(object sender, RoutedEventArgs e)
    {
        AttachXamlRoot();
        AttachKeyboard();
        UpdateBounds();
    }

    /// <summary>把窗口内容的 PreviewKeyDown/Up 接到键盘转发器，保证 XAML 拿焦点时按键也能到 mpv。</summary>
    private void AttachKeyboard()
    {
        if (_keyboardAttached || _window?.Content is not UIElement content)
        {
            return;
        }

        content.PreviewKeyDown += OnPreviewKeyDown;
        content.PreviewKeyUp += OnPreviewKeyUp;
        _keyboardAttached = true;
    }

    private void OnPreviewKeyDown(object sender, Microsoft.UI.Xaml.Input.KeyRoutedEventArgs e)
    {
        if (_inputForwarder != null && _inputForwarder.HandleKeyDown((int)e.Key))
        {
            e.Handled = true;
        }
    }

    private void OnPreviewKeyUp(object sender, Microsoft.UI.Xaml.Input.KeyRoutedEventArgs e)
    {
        if (_inputForwarder != null && _inputForwarder.HandleKeyUp((int)e.Key))
        {
            e.Handled = true;
        }
    }

    private void ToggleWindowFullScreen()
    {
        if (_window is MainWindow main)
        {
            main.ToggleFullScreen();
        }
    }

    private bool IsWindowFullScreen()
    {
        return _window is MainWindow main && main.IsFullScreen;
    }

    private void AttachXamlRoot()
    {
        if (_xamlRootSubscribed || _container?.XamlRoot == null)
        {
            return;
        }

        _container.XamlRoot.Changed += OnXamlRootChanged;
        _xamlRootSubscribed = true;
    }

    private void OnXamlRootChanged(XamlRoot sender, XamlRootChangedEventArgs args) => UpdateBounds();

    private void OnAppWindowChanged(AppWindow sender, AppWindowChangedEventArgs args) => UpdateBounds();

    /// <summary>容器元素 → 屏幕像素矩形（DIP → 客户区像素 → 屏幕像素）。</summary>
    private (int x, int y, int width, int height) ComputeScreenBounds()
    {
        if (_container == null)
        {
            return (0, 0, 16, 16);
        }

        var xamlRoot = _container.XamlRoot;
        if (xamlRoot == null || _container.ActualWidth <= 0 || _container.ActualHeight <= 0)
        {
            return (0, 0, 16, 16);
        }

        var scale = xamlRoot.RasterizationScale;
        var transform = _container.TransformToVisual(null);
        var bounds = transform.TransformBounds(new Rect(0, 0, _container.ActualWidth, _container.ActualHeight));

        var point = new POINT
        {
            X = (int)Math.Round(bounds.X * scale),
            Y = (int)Math.Round(bounds.Y * scale),
        };
        ClientToScreen(_owner, ref point);

        return (
            point.X,
            point.Y,
            Math.Max(1, (int)Math.Round(bounds.Width * scale)),
            Math.Max(1, (int)Math.Round(bounds.Height * scale)));
    }

    /// <summary>把 mpv 宿主 popup 移动到容器元素所在屏幕矩形（强制，即使边界未变）。</summary>
    public void UpdateBounds()
    {
        if (_disposed || _host is not { IsCreated: true })
        {
            return;
        }

        ApplyBounds(ComputeScreenBounds());
    }

    /// <summary>边界变化时才移动窗口；LayoutUpdated 会高频触发，避免无谓的 SetWindowPos。</summary>
    private void UpdateBoundsIfChanged()
    {
        if (_disposed || _host is not { IsCreated: true })
        {
            return;
        }

        var bounds = ComputeScreenBounds();
        if (_hasBounds && bounds == _lastBounds)
        {
            return;
        }

        ApplyBounds(bounds);
    }

    private void ApplyBounds((int x, int y, int width, int height) bounds)
    {
        _lastBounds = bounds;
        _hasBounds = true;
        _host!.SetBounds(bounds.x, bounds.y, bounds.width, bounds.height);
        _host.Show();
    }

    public void Hide() => _host?.Hide();

    public void Dispose()
    {
        if (_disposed)
        {
            return;
        }

        _disposed = true;

        DialogGate.DialogOpened -= OnDialogOpened;
        DialogGate.DialogClosed -= OnDialogClosed;

        if (_container != null)
        {
            _container.SizeChanged -= OnContainerSizeChanged;
            _container.Loaded -= OnContainerLoaded;
            _container.LayoutUpdated -= OnContainerLayoutUpdated;
            if (_xamlRootSubscribed && _container.XamlRoot != null)
            {
                _container.XamlRoot.Changed -= OnXamlRootChanged;
            }
            _xamlRootSubscribed = false;
            _container = null;
        }

        if (_window?.AppWindow != null)
        {
            _window.AppWindow.Changed -= OnAppWindowChanged;
        }

        if (_keyboardAttached && _window?.Content is UIElement content)
        {
            content.PreviewKeyDown -= OnPreviewKeyDown;
            content.PreviewKeyUp -= OnPreviewKeyUp;
        }
        _keyboardAttached = false;
        _inputForwarder = null;
        _window = null;

        _host?.Dispose();
        _host = null;
    }
}

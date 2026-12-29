namespace PickTV.TranscodeTray;

/// <summary>What the tray icon is currently showing.</summary>
internal enum ServerState
{
    Stopped,
    Starting,
    Running,
    Stopping,
}

/// <summary>
/// The tray application: a notification-area icon whose menu starts and stops the transcode
/// service, shows where the phone should connect, and opens the settings dialog.
///
/// <para>There is deliberately no main window. The window handle of the settings form is used to
/// marshal the async health polling back onto the UI thread.</para>
/// </summary>
internal sealed class TrayApplicationContext : ApplicationContext
{
    private readonly AppSettings _settings;
    private readonly ServerProcess _server = new();
    private readonly NotifyIcon _icon;
    private readonly System.Windows.Forms.Timer _timer;

    /// <summary>
    /// A never-shown form whose only job is to own a window handle. Background events (the child
    /// process exiting) and the one-shot auto-start both marshal through it onto the UI thread.
    /// </summary>
    private readonly Form _marshal = new() { ShowInTaskbar = false, FormBorderStyle = FormBorderStyle.None, Size = new Size(1, 1) };

    private readonly ToolStripMenuItem _statusItem;
    private readonly ToolStripMenuItem _addressItem;
    private readonly ToolStripMenuItem _startItem;
    private readonly ToolStripMenuItem _stopItem;
    private readonly ToolStripMenuItem _restartItem;
    private readonly ToolStripMenuItem _autostartItem;
    private bool _busy;
    private bool _crashReported;
    private ServerState _state = ServerState.Stopped;
    private ServerHealth _last = new();

    public TrayApplicationContext(AppSettings settings)
    {
        _settings = settings;
        _ = _marshal.Handle;

        _statusItem = new ToolStripMenuItem("状态：未运行") { Enabled = false };
        _addressItem = new ToolStripMenuItem("复制服务地址") { Enabled = false };
        _addressItem.Click += (_, _) => CopyAddress();

        _startItem = new ToolStripMenuItem("启动服务", null, async (_, _) => await StartAsync()) { Font = new Font(SystemFonts.MenuFont!, FontStyle.Bold) };
        _stopItem = new ToolStripMenuItem("停止服务", null, async (_, _) => await StopAsync());
        _restartItem = new ToolStripMenuItem("重启服务", null, async (_, _) => await RestartAsync());
        _autostartItem = new ToolStripMenuItem("开机自启", null, (_, _) => ToggleStartWithWindows())
        {
            CheckOnClick = false,
            Checked = ShellIntegration.IsStartWithWindows(),
        };

        ContextMenuStrip menu = new();
        menu.Items.AddRange(
        [
            _statusItem,
            _addressItem,
            new ToolStripSeparator(),
            _startItem,
            _stopItem,
            _restartItem,
            new ToolStripSeparator(),
            new ToolStripMenuItem("设置…", null, (_, _) => ShowSettings()),
            _autostartItem,
            new ToolStripSeparator(),
            new ToolStripMenuItem("打开日志", null, (_, _) => OpenLog()),
            new ToolStripMenuItem("打开工作目录", null, (_, _) => RevealWorkDir()),
            new ToolStripMenuItem("清空工作目录", null, (_, _) => ClearWorkDir()),
            new ToolStripMenuItem("添加防火墙规则…", null, (_, _) => AddFirewallRule()),
            new ToolStripSeparator(),
            new ToolStripMenuItem("退出", null, async (_, _) => await ExitAsync()),
        ]);

        _icon = new NotifyIcon
        {
            Icon = TrayIcons.Stopped,
            Text = "PickTV 转码服务",
            ContextMenuStrip = menu,
            Visible = true,
        };
        _icon.DoubleClick += (_, _) => ShowSettings();

        _server.Exited += (_, message) => Post(() =>
        {
            _server.Forget();
            if (_crashReported) return;
            _crashReported = true;
            _icon.ShowBalloonTip(6000, "PickTV 转码服务已退出", message, ToolTipIcon.Warning);
        });

        _timer = new System.Windows.Forms.Timer { Interval = 3000 };
        _timer.Tick += async (_, _) => await RefreshAsync();
        _timer.Start();

        ApplyDefaults(settings);
        UpdateMenu();
        if (settings.AutoStart)
        {
            // A one-shot timer rather than a direct call: the message loop must be running before
            // the first start attempt, otherwise the balloon tips and menu updates go nowhere.
            System.Windows.Forms.Timer autoStart = new() { Interval = 250 };
            autoStart.Tick += async (_, _) =>
            {
                autoStart.Stop();
                autoStart.Dispose();
                await StartAsync();
            };
            autoStart.Start();
        }
        else
        {
            _ = RefreshAsync();
        }
    }

    /// <summary>Fills in the paths the user never configured, so a fresh install works as-is.</summary>
    private static void ApplyDefaults(AppSettings settings) => settings.ApplyPathDefaults();

    private void Post(Action action)
    {
        if (!_marshal.IsHandleCreated) return;
        _marshal.BeginInvoke(action);
    }

    private async Task RefreshAsync()
    {
        if (_busy) return;
        ServerHealth health = await _server.ProbeAsync(_settings);
        _last = health;
        _state = health.Running ? ServerState.Running : ServerState.Stopped;
        if (health.Running) _crashReported = false;
        UpdateMenu();
    }

    private async Task StartAsync()
    {
        if (_busy) return;
        _busy = true;
        _state = ServerState.Starting;
        UpdateMenu();
        try
        {
            ServerHealth health = await _server.StartAsync(_settings);
            _last = health;
            _state = health.Running ? ServerState.Running : ServerState.Stopped;
            if (!health.Running)
            {
                _icon.ShowBalloonTip(8000, "无法启动转码服务", health.Error, ToolTipIcon.Error);
            }
            else if (!health.Owned)
            {
                _icon.ShowBalloonTip(5000, "转码服务已在运行", $"{_settings.ClientAddress()} 上的服务由其他程序启动，托盘只做监控。", ToolTipIcon.Info);
            }
        }
        finally
        {
            _busy = false;
            UpdateMenu();
        }
    }

    private async Task StopAsync()
    {
        if (_busy) return;
        _busy = true;
        _state = ServerState.Stopping;
        UpdateMenu();
        try
        {
            string error = await _server.StopAsync(_settings);
            _last = new ServerHealth();
            _state = ServerState.Stopped;
            if (error.Length > 0) _icon.ShowBalloonTip(8000, "停止转码服务失败", error, ToolTipIcon.Error);
        }
        finally
        {
            _busy = false;
            UpdateMenu();
        }
    }

    private async Task RestartAsync()
    {
        if (_busy) return;
        _busy = true;
        try
        {
            _state = ServerState.Stopping;
            UpdateMenu();
            await _server.StopAsync(_settings);
            _server.Forget();
            _state = ServerState.Starting;
            UpdateMenu();
            _last = await _server.StartAsync(_settings);
            _state = _last.Running ? ServerState.Running : ServerState.Stopped;
            if (!_last.Running) _icon.ShowBalloonTip(8000, "重启转码服务失败", _last.Error, ToolTipIcon.Error);
        }
        finally
        {
            _busy = false;
            UpdateMenu();
        }
    }

    private void UpdateMenu()
    {
        _icon.Icon = _state switch
        {
            ServerState.Running => TrayIcons.Running,
            ServerState.Starting or ServerState.Stopping => TrayIcons.Busy,
            _ => TrayIcons.Stopped,
        };

        _statusItem.Text = _state switch
        {
            ServerState.Starting => "状态：正在启动…",
            ServerState.Stopping => "状态：正在停止…",
            ServerState.Running => $"状态：运行中（{_last.Encoder}，{_last.Sessions} 路会话）",
            _ => "状态：未运行",
        };
        _addressItem.Text = $"复制服务地址：{_settings.ClientAddress()}";
        _addressItem.Enabled = _state == ServerState.Running;
        _startItem.Enabled = !_busy && _state == ServerState.Stopped;
        _stopItem.Enabled = !_busy && _state == ServerState.Running;
        _restartItem.Enabled = !_busy && _state == ServerState.Running;

        string text = _state == ServerState.Running
            ? $"PickTV 转码服务 · {_last.Encoder} · {_settings.ClientAddress()}"
            : "PickTV 转码服务 · 已停止";
        _icon.Text = text.Length > 62 ? text[..62] : text;
    }

    private void CopyAddress()
    {
        try
        {
            Clipboard.SetText(_settings.ClientAddress());
            _icon.ShowBalloonTip(3000, "已复制", $"{_settings.ClientAddress()}\n填到手机端“Windows 端地址”里。", ToolTipIcon.Info);
        }
        catch
        {
            // Another process can hold the clipboard; copying again usually succeeds.
        }
    }

    private void ToggleStartWithWindows()
    {
        bool wanted = !ShellIntegration.IsStartWithWindows();
        if (ShellIntegration.SetStartWithWindows(wanted))
        {
            _autostartItem.Checked = wanted;
            _settings.StartWithWindows = wanted;
            try { _settings.Save(); } catch { /* not fatal */ }
        }
        else
        {
            _icon.ShowBalloonTip(5000, "开机自启设置失败", "无法写入当前用户的启动项。", ToolTipIcon.Error);
        }
    }

    private void ShowSettings()
    {
        using SettingsForm form = new(_settings, _server, this);
        form.ShowDialog();
        _autostartItem.Checked = ShellIntegration.IsStartWithWindows();
        _last = form.Health;
        _state = _last.Running ? ServerState.Running : ServerState.Stopped;
        UpdateMenu();
        // A port change means the tracked process no longer matches the configured address.
        _ = RefreshAsync();
    }

    private void OpenLog()
    {
        string path = AppPaths.LogFile(_settings);
        if (!File.Exists(path))
        {
            _icon.ShowBalloonTip(4000, "暂无日志", "服务还没有在这个端口上运行过。", ToolTipIcon.Info);
            return;
        }
        if (!ShellIntegration.Reveal(path))
            _icon.ShowBalloonTip(4000, "无法打开日志", path, ToolTipIcon.Warning);
    }

    private void RevealWorkDir()
    {
        Directory.CreateDirectory(AppPaths.WorkDir);
        if (!ShellIntegration.Reveal(AppPaths.WorkDir))
            _icon.ShowBalloonTip(4000, "无法打开工作目录", AppPaths.WorkDir, ToolTipIcon.Warning);
    }

    private void ClearWorkDir()
    {
        if (_state == ServerState.Running)
        {
            _icon.ShowBalloonTip(4000, "请先停止服务", "服务运行时不能清空工作目录。", ToolTipIcon.Warning);
            return;
        }
        try
        {
            if (Directory.Exists(AppPaths.WorkDir))
            {
                Directory.Delete(AppPaths.WorkDir, true);
            }
            Directory.CreateDirectory(AppPaths.WorkDir);
            _icon.ShowBalloonTip(3000, "已清空", AppPaths.WorkDir, ToolTipIcon.Info);
        }
        catch (Exception ex)
        {
            _icon.ShowBalloonTip(5000, "清空失败", ex.Message, ToolTipIcon.Error);
        }
    }

    private void AddFirewallRule()
    {
        if (!ShellIntegration.AddFirewallRule(_settings.Port, out string error))
        {
            _icon.ShowBalloonTip(6000, "添加防火墙规则失败", error.Length > 0 ? error : "用户取消了授权。", ToolTipIcon.Warning);
            return;
        }
        _icon.ShowBalloonTip(4000, "已请求添加防火墙规则", $"入站 TCP {_settings.Port}（专用/域网络）。", ToolTipIcon.Info);
    }

    private async Task ExitAsync()
    {
        _timer.Stop();
        _icon.Visible = false;
        if (_server.OwnsRunning)
        {
            await _server.StopAsync(_settings);
        }
        _server.Dispose();
        _icon.Dispose();
        _marshal.Dispose();
        ExitThread();
    }

    /// <summary>Called by the settings dialog when the port or executable changed.</summary>
    public void OnSettingsChanged()
    {
        _autostartItem.Checked = ShellIntegration.IsStartWithWindows();
        UpdateMenu();
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            _timer.Dispose();
            _icon.Dispose();
            _server.Dispose();
            _marshal.Dispose();
        }
        base.Dispose(disposing);
    }
}

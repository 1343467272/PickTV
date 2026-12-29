namespace PickTV.TranscodeTray;

/// <summary>
/// Settings window: the only real window in the tray application. It edits the same
/// <see cref="AppSettings"/> instance the tray holds, and shows live service status plus a log tail
/// so a failed start can be diagnosed without leaving the dialog.
/// </summary>
internal sealed class SettingsForm : Form
{
    private static readonly (string Label, string Value)[] Codecs =
    [
        ("自动（优先 NVIDIA）", "auto"),
        ("hevc_nvenc（NVIDIA 显卡）", "hevc_nvenc"),
        ("hevc_qsv（Intel 核显）", "hevc_qsv"),
        ("libx265（CPU 软件编码）", "libx265"),
    ];

    private readonly AppSettings _settings;
    private readonly ServerProcess _server;
    private readonly TrayApplicationContext _tray;
    private readonly System.Windows.Forms.Timer _poll = new() { Interval = 2000 };

    private readonly NumericUpDown _port = new() { Minimum = 1024, Maximum = 65535, Width = 100 };
    private readonly TextBox _serverPath = new() { Dock = DockStyle.Fill };
    private readonly NumericUpDown _maxSessions = new() { Minimum = 1, Maximum = 8, Width = 100 };
    private readonly ComboBox _codec = new() { DropDownStyle = ComboBoxStyle.DropDownList, Width = 220 };
    private readonly NumericUpDown _crf = new() { Minimum = 0, Maximum = 51, Width = 100 };
    private readonly NumericUpDown _memLimit = new() { Minimum = 0, Maximum = 32768, Increment = 512, Width = 110 };
    private readonly CheckBox _tenBit = new() { Text = "10 位编码（HEVC Main10，与 Anime4K 不兼容）", AutoSize = true };
    private readonly TextBox _ffmpeg = new() { Dock = DockStyle.Fill };
    private readonly TextBox _shaders = new() { Dock = DockStyle.Fill };
    private readonly CheckBox _autoStart = new() { Text = "托盘启动时自动启动服务", AutoSize = true };
    private readonly CheckBox _startWithWindows = new() { Text = "随 Windows 登录启动托盘", AutoSize = true };
    private readonly Label _status = new() { AutoSize = true, Text = "状态：检查中…" };
    private readonly TextBox _log = new()
    {
        Multiline = true,
        ReadOnly = true,
        ScrollBars = ScrollBars.Both,
        WordWrap = false,
        Dock = DockStyle.Fill,
        Font = new Font("Consolas", 9f),
        BackColor = SystemColors.Window,
    };

    public ServerHealth Health { get; private set; } = new();

    public SettingsForm(AppSettings settings, ServerProcess server, TrayApplicationContext tray)
    {
        _settings = settings;
        _server = server;
        _tray = tray;

        Text = "PickTV 转码服务";
        Font = SystemFonts.MessageBoxFont;
        FormBorderStyle = FormBorderStyle.Sizable;
        StartPosition = FormStartPosition.CenterScreen;
        MinimizeBox = false;
        ClientSize = new Size(680, 620);
        MinimumSize = new Size(640, 560);

        Controls.Add(BuildLayout());
        LoadSettings(settings);

        _poll.Tick += async (_, _) => await PollAsync();
        _poll.Start();
        _ = PollAsync();
    }

    private Control BuildLayout()
    {
        TableLayoutPanel root = new()
        {
            Dock = DockStyle.Fill,
            ColumnCount = 1,
            RowCount = 5,
            Padding = new Padding(12),
        };
        root.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        root.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        root.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        root.RowStyles.Add(new RowStyle(SizeType.Percent, 100f));
        root.RowStyles.Add(new RowStyle(SizeType.AutoSize));

        TableLayoutPanel service = Grid(7);
        AddRow(service, 0, "服务端口", _port);
        AddRow(service, 1, "服务程序", WithButton(_serverPath, "浏览…", BrowseServer));
        AddRow(service, 2, "最大会话数", _maxSessions);
        AddRow(service, 3, "视频编码器", _codec);
        AddRow(service, 4, "质量 CRF", _crf);
        AddRow(service, 5, "内存上限 (MB)", _memLimit);
        service.Controls.Add(_tenBit, 1, 6);
        root.Controls.Add(Titled("服务", service), 0, 0);

        TableLayoutPanel paths = Grid(2);
        AddRow(paths, 0, "ffmpeg 路径", WithButton(_ffmpeg, "浏览…", () => BrowseFile(_ffmpeg, "ffmpeg 可执行文件")));
        AddRow(paths, 1, "Anime4K 着色器目录", WithButton(_shaders, "浏览…", () => BrowseFolder(_shaders)));
        root.Controls.Add(Titled("路径", paths), 0, 1);

        FlowLayoutPanel startup = new() { AutoSize = true, FlowDirection = FlowDirection.TopDown, WrapContents = false };
        startup.Controls.Add(_autoStart);
        startup.Controls.Add(_startWithWindows);
        root.Controls.Add(Titled("启动", startup), 0, 2);

        root.Controls.Add(Titled("日志", _log, fill: true), 0, 3);

        FlowLayoutPanel actions = new() { AutoSize = true, Dock = DockStyle.Fill, FlowDirection = FlowDirection.LeftToRight };
        Button copy = new() { Text = "复制服务地址", AutoSize = true };
        copy.Click += (_, _) =>
        {
            try { Clipboard.SetText(_settings.ClientAddress()); } catch { /* clipboard busy */ }
        };
        Button openLog = new() { Text = "打开日志文件", AutoSize = true };
        openLog.Click += (_, _) =>
        {
            string path = AppPaths.LogFile(_settings);
            if (File.Exists(path)) ShellIntegration.Reveal(path);
            else MessageBox.Show(this, "该端口还没有日志。", Text, MessageBoxButtons.OK, MessageBoxIcon.Information);
        };
        Button firewall = new() { Text = "添加防火墙规则…", AutoSize = true };
        firewall.Click += (_, _) =>
        {
            if (!ShellIntegration.AddFirewallRule(_settings.Port, out string error))
                MessageBox.Show(this, error.Length > 0 ? error : "用户取消了授权。", Text, MessageBoxButtons.OK, MessageBoxIcon.Warning);
        };
        Button save = new() { Text = "保存", AutoSize = true, DialogResult = DialogResult.None };
        save.Click += (_, _) => SaveAndClose();
        Button cancel = new() { Text = "取消", AutoSize = true, DialogResult = DialogResult.Cancel };

        actions.Controls.Add(copy);
        actions.Controls.Add(openLog);
        actions.Controls.Add(firewall);
        actions.Controls.Add(save);
        actions.Controls.Add(cancel);
        actions.SetFlowBreak(firewall, true);
        actions.Controls.Add(_status);
        root.Controls.Add(actions, 0, 4);

        AcceptButton = save;
        CancelButton = cancel;
        return root;
    }

    private static TableLayoutPanel Grid(int rows)
    {
        TableLayoutPanel grid = new()
        {
            Dock = DockStyle.Fill,
            ColumnCount = 2,
            RowCount = rows,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
        };
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 130f));
        grid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100f));
        for (int i = 0; i < rows; i++) grid.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        return grid;
    }

    private static void AddRow(TableLayoutPanel grid, int row, string label, Control field)
    {
        grid.Controls.Add(new Label { Text = label, AutoSize = true, Anchor = AnchorStyles.Left, Margin = new Padding(3, 7, 3, 3) }, 0, row);
        field.Anchor = AnchorStyles.Left | AnchorStyles.Right;
        grid.Controls.Add(field, 1, row);
    }

    private static Control WithButton(TextBox box, string text, Action onClick)
    {
        TableLayoutPanel panel = new() { ColumnCount = 2, RowCount = 1, AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, Dock = DockStyle.Fill };
        panel.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100f));
        panel.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        Button button = new() { Text = text, AutoSize = true };
        button.Click += (_, _) => onClick();
        panel.Controls.Add(box, 0, 0);
        panel.Controls.Add(button, 1, 0);
        return panel;
    }

    private static GroupBox Titled(string title, Control content, bool fill = false)
    {
        GroupBox box = new()
        {
            Text = title,
            Dock = DockStyle.Fill,
            Padding = new Padding(8),
            // Group boxes around a single row size to their content; the log viewer instead takes
            // whatever vertical space is left in the dialog.
            AutoSize = !fill,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
        };
        content.Dock = DockStyle.Fill;
        box.Controls.Add(content);
        return box;
    }

    private void LoadSettings(AppSettings settings)
    {
        _port.Value = Math.Clamp(settings.Port, (int)_port.Minimum, (int)_port.Maximum);
        _serverPath.Text = settings.ServerPath;
        _maxSessions.Value = Math.Clamp(settings.MaxSessions, (int)_maxSessions.Minimum, (int)_maxSessions.Maximum);
        _codec.Items.AddRange(Codecs.Select(c => (object)c.Label).ToArray());
        int index = Array.FindIndex(Codecs, c => c.Value == settings.VideoCodec);
        _codec.SelectedIndex = index >= 0 ? index : 0;
        _crf.Value = Math.Clamp(settings.Crf, (int)_crf.Minimum, (int)_crf.Maximum);
        _memLimit.Value = Math.Clamp(settings.MemLimitMb, (int)_memLimit.Minimum, (int)_memLimit.Maximum);
        _tenBit.Checked = settings.TenBit;
        _ffmpeg.Text = settings.FFmpegPath;
        _shaders.Text = settings.ShaderRoot;
        _autoStart.Checked = settings.AutoStart;
        _startWithWindows.Checked = ShellIntegration.IsStartWithWindows();
    }

    private async Task PollAsync()
    {
        Health = await _server.ProbeAsync(_settings);
        _status.Text = Health.Running
            ? $"状态：运行中 · {Health.Encoder} · {Health.Sessions} 路会话 · {_settings.ClientAddress()}"
            : $"状态：已停止{(Health.Error.Length > 0 ? $"（{Health.Error}）" : "")}";

        string[] lines = _server.RecentLog;
        string text = lines.Length == 0 ? "（暂无日志）" : string.Join(Environment.NewLine, lines);
        if (_log.Text != text)
        {
            _log.Text = text;
            _log.SelectionStart = _log.TextLength;
            _log.ScrollToCaret();
        }
    }

    private void SaveAndClose()
    {
        int previousPort = _settings.Port;
        _settings.Port = (int)_port.Value;
        _settings.ServerPath = _serverPath.Text.Trim();
        _settings.MaxSessions = (int)_maxSessions.Value;
        _settings.VideoCodec = Codecs[Math.Max(0, _codec.SelectedIndex)].Value;
        _settings.Crf = (int)_crf.Value;
        _settings.MemLimitMb = (int)_memLimit.Value;
        _settings.TenBit = _tenBit.Checked;
        _settings.FFmpegPath = _ffmpeg.Text.Trim();
        _settings.ShaderRoot = _shaders.Text.Trim();
        _settings.AutoStart = _autoStart.Checked;

        if (_settings.FFmpegPath.Length > 0 && !File.Exists(_settings.FFmpegPath))
        {
            DialogResult answer = MessageBox.Show(this, "ffmpeg 路径不存在，仍然保存？", Text, MessageBoxButtons.YesNo, MessageBoxIcon.Warning);
            if (answer != DialogResult.Yes) return;
        }

        bool startupChanged = _startWithWindows.Checked != ShellIntegration.IsStartWithWindows();
        if (startupChanged && !ShellIntegration.SetStartWithWindows(_startWithWindows.Checked))
        {
            MessageBox.Show(this, "无法写入开机启动项。", Text, MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }
        _settings.StartWithWindows = _startWithWindows.Checked;

        try
        {
            _settings.Save();
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, $"无法保存配置：{ex.Message}", Text, MessageBoxButtons.OK, MessageBoxIcon.Error);
            return;
        }

        _tray.OnSettingsChanged();
        if (previousPort != _settings.Port && Health.Running)
        {
            MessageBox.Show(this, "端口已更改，请重启服务使其生效。", Text, MessageBoxButtons.OK, MessageBoxIcon.Information);
        }
        DialogResult = DialogResult.OK;
        Close();
    }

    private void BrowseServer()
    {
        if (BrowseFile(_serverPath, "转码服务程序")) return;
        if (AppPaths.ResolveServerExe(_settings) is string found) _serverPath.Text = found;
    }

    private bool BrowseFile(TextBox target, string title)
    {
        using OpenFileDialog dialog = new()
        {
            Title = title,
            Filter = "可执行文件 (*.exe)|*.exe|所有文件 (*.*)|*.*",
            CheckFileExists = true,
        };
        string current = target.Text.Trim();
        if (current.Length > 0)
        {
            try { dialog.InitialDirectory = Path.GetDirectoryName(current); } catch { /* ignore */ }
        }
        if (dialog.ShowDialog(this) != DialogResult.OK) return false;
        target.Text = dialog.FileName;
        return true;
    }

    private void BrowseFolder(TextBox target)
    {
        using FolderBrowserDialog dialog = new() { Description = "Anime4K glsl 目录", UseDescriptionForTitle = true, ShowNewFolderButton = false };
        if (Directory.Exists(target.Text.Trim())) dialog.SelectedPath = target.Text.Trim();
        if (dialog.ShowDialog(this) != DialogResult.OK) return;
        target.Text = dialog.SelectedPath;
    }

    protected override void OnFormClosed(FormClosedEventArgs e)
    {
        _poll.Stop();
        _poll.Dispose();
        base.OnFormClosed(e);
    }
}

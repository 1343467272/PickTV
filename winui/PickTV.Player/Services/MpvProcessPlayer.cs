using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Pipes;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Services;

namespace PickTV.Player.Services;

/// <summary>
/// MPV 进程管理器 - 通过 Windows 命名管道 JSON IPC 与 mpv.exe 通信。
/// mpv-Yaozhi 发行版只有 mpv.exe（没有 libmpv），播放走的就是这条路径。
///
/// 两个关键点：
///   1. mpv 在 Windows 上把 --input-ipc-server 的值当作命名管道名（内部为 \\.\pipe\&lt;name&gt;），
///      因此这里使用裸管道名，客户端用同名 NamedPipeClientStream 连接；
///   2. MpvLaunchOptions / SetOptionString 设置的选项必须在 Initialize() 之前下发——
///      进程模式下那时的 IPC 尚未建立，运行时 set_property 会丢失，只能作为命令行参数传入。
/// </summary>
public class MpvProcessPlayer : IMpvPlayer
{
    private Process? _mpvProcess;
    private StreamWriter? _mpvInput;
    private NamedPipeClientStream? _ipcPipe;
    private StreamWriter? _logWriter;
    private CancellationTokenSource? _eventLoopCts;
    private Task? _eventLoopTask;
    private bool _disposed;
    private bool _initialized;
    private readonly string _mpvExecutablePath;
    private readonly string _ipcPipeName;
    private readonly string _logPath;
    private readonly MpvLaunchOptions? _launchOptions;
    private readonly object _logLock = new();

    /// <summary>
    /// player.log 大小上限；超过后滚动到 player.log.1（只保留一份）。
    /// 可用环境变量 PICKTV_PLAYER_LOG_MAX_BYTES 覆盖（最小 1 KB），便于排查/验证。
    /// </summary>
    private static readonly long MaxLogBytes = ReadMaxLogBytes();

    private static long ReadMaxLogBytes()
    {
        var raw = Environment.GetEnvironmentVariable("PICKTV_PLAYER_LOG_MAX_BYTES");
        return long.TryParse(raw, out var value) && value >= 1024
            ? value
            : 4 * 1024 * 1024;
    }

    private long _logBytes;

    /// <summary>Initialize 之前设置的选项，启动时按插入顺序作为命令行参数下发。</summary>
    private readonly List<KeyValuePair<string, string>> _startupOptions = new();

    /// <summary>最近一次观察到的播放状态（进程模式无法同步读取属性，这里缓存事件值）。</summary>
    private readonly object _stateLock = new();
    private double _lastPositionSeconds;
    private double _lastDurationSeconds;
    private bool _lastPaused;
    private double _lastSpeed = 1;
    private double _pendingStartSeconds = -1;
    private volatile bool _isUoscMenuOpen;
    private volatile bool _awaitingFirstFrame;
    private volatile bool _isImeActive;

    // 事件定义
    public event EventHandler<double>? PositionChanged;
    public event EventHandler<double>? DurationChanged;
    public event EventHandler? EndReached;
    public event EventHandler<string>? ErrorOccurred;
    public event EventHandler? FileLoaded;
    public event EventHandler? FirstFrameRendered;
    public event EventHandler<bool>? PauseChanged;
    public event EventHandler<MpvPropertyChangeEventArgs>? PropertyChanged;
    public event EventHandler<string>? LogMessage;
    public event EventHandler<int>? PlaylistPosChanged;

    public MpvProcessPlayer(string mpvExecutablePath, MpvLaunchOptions? launchOptions = null)
    {
        _mpvExecutablePath = mpvExecutablePath;
        _launchOptions = launchOptions;
        _ipcPipeName = "picktv-mpv-" + Guid.NewGuid().ToString("N");

        var logDirectory = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "PickTV");
        _logPath = Path.Combine(logDirectory, "player.log");
    }

    public void Initialize(IntPtr windowHandle)
    {
        if (_initialized)
        {
            return;
        }

        try
        {
            OpenLog();

            // 启动前：下发 MpvLaunchOptions（config-dir / 状态目录 / 弹幕标题 / 请求头）。
            // 状态文件脱敏已在 App.OnLaunched 完成，这里不再同步扫盘（避免阻塞 UI 线程）。
            _launchOptions?.ApplyTo(this);

            var workingDirectory = Path.GetDirectoryName(_mpvExecutablePath);
            var startInfo = new ProcessStartInfo
            {
                FileName = _mpvExecutablePath,
                UseShellExecute = false,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                RedirectStandardInput = true,
                CreateNoWindow = true,
                WorkingDirectory = string.IsNullOrEmpty(workingDirectory) ? AppContext.BaseDirectory : workingDirectory!
            };

            // 固定启动参数（可单测：见 PickTV.Core.Services.MpvLaunchArguments）。
            foreach (var argument in MpvLaunchArguments.BuildFixedArguments(_ipcPipeName, windowHandle))
            {
                startInfo.ArgumentList.Add(argument);
            }

            // 启动前设置的选项必须走命令行。
            foreach (var option in _startupOptions)
            {
                startInfo.ArgumentList.Add("--" + option.Key + "=" + option.Value);
            }

            _startupOptions.Clear();

            // 记录实际命令行（脱敏后），便于验收启动参数。
            WriteLog("mpv command: \"" + _mpvExecutablePath + "\" " + string.Join(" ", startInfo.ArgumentList));

            _mpvProcess = Process.Start(startInfo);
            if (_mpvProcess == null)
            {
                throw new Exception("Failed to start MPV process");
            }

            // 与 node 宿主共用同一个 Job Object：应用被强杀/崩溃时 mpv 也会被回收
            try
            {
                PickTV.Core.Services.ChildProcessTracker.Shared.TryAssign(_mpvProcess.Id);
            }
            catch
            {
                // 兜底回收不可用不影响播放。
            }

            _mpvInput = _mpvProcess.StandardInput;
            var process = _mpvProcess;
            _ = Task.Run(() => PumpToLogAsync(process.StandardOutput, "[stdout] "));
            _ = Task.Run(() => PumpToLogAsync(process.StandardError, "[stderr] "));

            if (!TryConnectIpcPipe(8000))
            {
                throw new Exception(
                    "无法连接 mpv 的 IPC 命名管道 " + _ipcPipeName +
                    "（mpv.exe 可能启动失败或被拦截，日志: " + _logPath + "）");
            }

            _initialized = true;

            StartEventLoop();

            // bundle 的 mpv.conf 设了 input-default-bindings=no，mpv 启动时不会加载 input.conf，
            // 命令行 / --include 也覆盖不了（配置文件优先）；这里在运行时用 keybind 重新注册 input.conf 的快捷键。
            _ = ApplyInputConfKeybindsAsync();

            WriteLog("MPV process mode started: " + _mpvExecutablePath);
            LogMessage?.Invoke(this, "MPV 进程模式已启动: " + _mpvExecutablePath);
        }
        catch (Exception ex)
        {
            ErrorOccurred?.Invoke(this, "MPV 进程初始化失败: " + ex.Message);
            throw;
        }
    }

    /// <summary>反复尝试连接命名管道，直到超时。</summary>
    private bool TryConnectIpcPipe(int totalTimeoutMs)
    {
        var deadline = Environment.TickCount64 + totalTimeoutMs;

        while (Environment.TickCount64 < deadline)
        {
            NamedPipeClientStream? pipe = null;
            try
            {
                pipe = new NamedPipeClientStream(".", _ipcPipeName, PipeDirection.InOut, PipeOptions.Asynchronous);
                pipe.Connect(300);
                _ipcPipe = pipe;
                return true;
            }
            catch
            {
                pipe?.Dispose();

                if (_mpvProcess != null && _mpvProcess.HasExited)
                {
                    WriteLog("mpv.exe exited before IPC pipe was ready, exit code " + _mpvProcess.ExitCode);
                    return false;
                }

                Thread.Sleep(150);
            }
        }

        return false;
    }

    private void StartEventLoop()
    {
        _eventLoopCts = new CancellationTokenSource();
        _eventLoopTask = Task.Run(() => EventLoop(_eventLoopCts.Token));
    }

    private async Task EventLoop(CancellationToken cancellationToken)
    {
        try
        {
            // 注意：id 必须是数字，否则 mpv 返回 "invalid parameter" 且不会推送属性变化。
            await SendCommandAsync(new object[] { "observe_property", 1, "time-pos" });
            await SendCommandAsync(new object[] { "observe_property", 2, "duration" });
            await SendCommandAsync(new object[] { "observe_property", 3, "pause" });
            await SendCommandAsync(new object[] { "observe_property", 4, "eof-reached" });
            // uosc_danmaku 匹配到的弹幕条数（0 表示还没匹配上）
            await SendCommandAsync(new object[] { "observe_property", 5, "user-data/uosc_danmaku/danmaku-count" });
            // uosc 菜单是否打开（uosc 在菜单开启/关闭时写这个属性）；用于把菜单内点击转发给 uosc
            await SendCommandAsync(new object[] { "observe_property", 6, "user-data/uosc/menu/type" });
            // 播放列表当前项：用户在 mpv 内切集时同步回 App（刷新历史/侧栏高亮/弹幕标题）。
            await SendCommandAsync(new object[] { "observe_property", 7, "playlist-pos" });
            // 首帧信号：video-format 在首个视频帧解码后由 null 变为具体格式（对齐安卓 onRenderedFirstFrame）。
            await SendCommandAsync(new object[] { "observe_property", 8, "video-format" });
            // uosc 文本输入状态：搜索框打开时 uosc 置 input-ime=true，宿主窗口据此启用系统 IME。
            await SendCommandAsync(new object[] { "observe_property", 9, "input-ime" });
            // 倍速：进程模式无法同步读属性，只能 observe 后缓存（一起看进度同步需要）。
            await SendCommandAsync(new object[] { "observe_property", 10, "speed" });

            if (_ipcPipe != null && _ipcPipe.IsConnected)
            {
                using var reader = new StreamReader(_ipcPipe, Encoding.UTF8, leaveOpen: true);
                while (!cancellationToken.IsCancellationRequested && _ipcPipe.IsConnected)
                {
                    var line = await reader.ReadLineAsync();
                    if (line != null)
                    {
                        ProcessEvent(line);
                    }
                }
            }
        }
        catch (Exception ex)
        {
            ErrorOccurred?.Invoke(this, "Event loop error: " + ex.Message);
        }
    }

    private void ProcessEvent(string jsonEvent)
    {
        try
        {
            if (!MpvEventParser.TryParse(jsonEvent, out var message))
            {
                return;
            }

            // 命令错误回包（原先被静默忽略）。
            if (message.HasError)
            {
                WriteLog("mpv command error: " + message.Error + " | " + jsonEvent);
                LogMessage?.Invoke(this, "mpv error: " + message.Error);
            }

            if (string.Equals(message.Event, "property-change", StringComparison.Ordinal))
            {
                switch (message.Name)
                {
                    case "time-pos":
                        if (message.Number is double position)
                        {
                            lock (_stateLock)
                            {
                                _lastPositionSeconds = position;
                            }
                            PositionChanged?.Invoke(this, position);
                        }
                        break;

                    case "duration":
                        if (message.Number is double duration)
                        {
                            lock (_stateLock)
                            {
                                _lastDurationSeconds = duration;
                            }
                            DurationChanged?.Invoke(this, duration);
                        }
                        break;

                    case "pause":
                        if (message.Flag is bool isPaused)
                        {
                            lock (_stateLock)
                            {
                                _lastPaused = isPaused;
                            }

                            PauseChanged?.Invoke(this, isPaused);
                        }
                        break;

                    case "speed":
                        if (message.Number is double speedValue && speedValue > 0)
                        {
                            lock (_stateLock)
                            {
                                _lastSpeed = speedValue;
                            }

                            // 一起看要识别用户调整倍速并上报（对齐安卓 onPlaybackParametersChanged）。
                            PropertyChanged?.Invoke(this, new MpvPropertyChangeEventArgs("speed", speedValue));
                        }
                        break;

                    case "eof-reached":
                        if (message.Flag == true)
                        {
                            EndReached?.Invoke(this, EventArgs.Empty);
                        }
                        break;

                    case "playlist-pos":
                        if (message.Number is double playlistPosition)
                        {
                            PlaylistPosChanged?.Invoke(this, (int)playlistPosition);
                        }
                        break;

                    case "video-format":
                        if (_awaitingFirstFrame && !message.IsNullData && !string.IsNullOrEmpty(message.StringValue))
                        {
                            _awaitingFirstFrame = false;
                            FirstFrameRendered?.Invoke(this, EventArgs.Empty);
                        }
                        break;

                    case "input-ime":
                        _isImeActive = message.Flag == true;
                        // 宿主窗口订阅 PropertyChanged 来同步启用/禁用 OS IME（需要 marshal 到 UI 线程）。
                        PropertyChanged?.Invoke(this, new MpvPropertyChangeEventArgs("input-ime", _isImeActive));
                        break;

                    case "user-data/uosc/menu/type":
                        _isUoscMenuOpen = !message.IsNullData
                            && !string.IsNullOrEmpty(message.StringValue)
                            && !string.Equals(message.StringValue, "undefined", StringComparison.OrdinalIgnoreCase)
                            && !string.Equals(message.StringValue, "none", StringComparison.OrdinalIgnoreCase);
                        break;

                    case "user-data/uosc_danmaku/danmaku-count":
                    {
                        var count = message.Number.HasValue
                            ? message.Number.Value.ToString("0", System.Globalization.CultureInfo.InvariantCulture)
                            : (message.StringValue ?? "0");
                        WriteLog("danmaku-count property-change: " + count);
                        PropertyChanged?.Invoke(this, new MpvPropertyChangeEventArgs("danmaku-count", count));
                        break;
                    }
                }
            }
            else if (string.Equals(message.Event, "file-loaded", StringComparison.Ordinal))
            {
                ApplyPendingStart();
                FileLoaded?.Invoke(this, EventArgs.Empty);

                // 文件加载后 uosc_danmaku 才真正开始写 danmaku-count；重新 observe 一次，
                // 让 UI 立刻拿到初始值（否则开关默认关闭时永远收不到 property-change）。
                _ = SendCommandAsync(new object[] { "observe_property", 5, "user-data/uosc_danmaku/danmaku-count" });
            }
        }
        catch (Exception ex)
        {
            LogMessage?.Invoke(this, "Error processing event: " + ex.Message);
        }
    }

    /// <summary>
    /// 把 bundle 的 input.conf 绑定在运行时用 mpv 的 `keybind` 命令重新注册。
    /// 背景：bundle 的 mpv.conf 设了 `input-default-bindings=no`，mpv 启动时不会加载 input.conf，
    /// 且该选项在配置文件里优先于命令行，无法用 `--input-default-bindings=yes` / `--include` 覆盖；
    /// 运行时 `keybind` 不受影响，F/ENTER/空格 等快捷键因此可以恢复。
    /// </summary>
    private async Task ApplyInputConfKeybindsAsync()
    {
        try
        {
            var inputConf = Path.Combine(MpvPaths.BundleConfigDir, "input.conf");
            if (!File.Exists(inputConf))
            {
                return;
            }

            var applied = 0;
            foreach (var raw in File.ReadLines(inputConf))
            {
                var line = raw.Trim();
                if (line.Length == 0 || line[0] == '#' || line[0] == '{')
                {
                    continue;
                }

                var parts = line.Split(new[] { ' ', '\t' }, 2, StringSplitOptions.RemoveEmptyEntries);
                if (parts.Length < 2)
                {
                    continue;
                }

                var key = parts[0];
                var command = parts[1].Trim();

                // 去掉行内注释（input.conf 用 " #menu:" 之类）。
                var comment = command.IndexOf(" #", StringComparison.Ordinal);
                if (comment >= 0)
                {
                    command = command.Substring(0, comment).Trim();
                }

                if (command.Length == 0 || command[0] == '{')
                {
                    continue;
                }

                // 鼠标绑定交给 uosc + 宿主转发，避免运行时 keybind 与之冲突。
                if (key.Contains("MBTN", StringComparison.OrdinalIgnoreCase)
                    || key.Contains("WHEEL", StringComparison.OrdinalIgnoreCase)
                    || key.Contains("MOUSE", StringComparison.OrdinalIgnoreCase))
                {
                    continue;
                }

                await SendCommandAsync(new object[] { "keybind", key, command });
                applied++;
            }

            WriteLog("input.conf keybinds applied: " + applied);
        }
        catch (Exception ex)
        {
            LogMessage?.Invoke(this, "apply input.conf keybinds failed: " + ex.Message);
        }
    }

    /// <summary>把 LoadMedia(url, start) 的续播点在该文件 file-loaded 后一次性生效。</summary>
    private void ApplyPendingStart()
    {
        double start;
        lock (_stateLock)
        {
            start = _pendingStartSeconds;
            _pendingStartSeconds = -1;
        }

        if (start > 1.0)
        {
            SendCommand(new[] { "seek", start.ToString(System.Globalization.CultureInfo.InvariantCulture), "absolute" });
            WriteLog("resume seek applied: " + start.ToString("F1", System.Globalization.CultureInfo.InvariantCulture) + "s");
        }
    }

    public bool IsUoscMenuOpen => _isUoscMenuOpen;

    public bool IsImeActive => _isImeActive;

    public void LoadMedia(string url) => LoadMedia(url, 0);

    public void LoadMedia(string url, double startSeconds)
    {
        lock (_stateLock)
        {
            _lastPositionSeconds = 0;
            _lastDurationSeconds = 0;
            _pendingStartSeconds = startSeconds;
        }

        _awaitingFirstFrame = true;
        SendCommand(new[] { "loadfile", url });
    }

    public void LoadPlaylist(string playlistPath, int startIndex, double startSeconds)
    {
        lock (_stateLock)
        {
            _lastPositionSeconds = 0;
            _lastDurationSeconds = 0;
            _pendingStartSeconds = startSeconds;
        }

        _awaitingFirstFrame = true;
        // 播放列表模式下每条 #EXTINF 自带标题，清掉全局 force-media-title，避免所有集显示同一标题。
        SendCommand(new object[] { "set_property", "force-media-title", "" });
        SendCommand(new object[] { "loadlist", playlistPath, "replace" });
        SendCommand(new object[]
        {
            "set_property",
            "playlist-pos",
            startIndex.ToString(System.Globalization.CultureInfo.InvariantCulture)
        });
    }

    public void SetPlaylistPosition(int index)
    {
        SendCommand(new object[]
        {
            "set_property",
            "playlist-pos",
            index.ToString(System.Globalization.CultureInfo.InvariantCulture)
        });
    }

    public void Play()
    {
        SetProperty("pause", "no");
    }

    public void Pause()
    {
        SetProperty("pause", "yes");
    }

    public void Stop()
    {
        SendCommand(new[] { "stop" });
    }

    public void Seek(double position)
    {
        SendCommand(new[] { "seek", position.ToString(System.Globalization.CultureInfo.InvariantCulture), "absolute" });
    }

    public double GetPosition()
    {
        // 进程模式通过属性观察异步更新，这里返回最近一次缓存值。
        lock (_stateLock)
        {
            return _lastPositionSeconds;
        }
    }

    public double GetDuration()
    {
        lock (_stateLock)
        {
            return _lastDurationSeconds;
        }
    }

    public void SetProperty(string name, object value)
    {
        SendCommand(new[] { "set_property", name, value?.ToString() ?? string.Empty });
    }

    public void SetOptionString(string name, string value)
    {
        if (!_initialized)
        {
            // 启动前：缓冲，Initialize 时按插入顺序作为命令行参数下发。
            var index = _startupOptions.FindIndex(
                option => string.Equals(option.Key, name, StringComparison.OrdinalIgnoreCase));
            if (index >= 0)
            {
                _startupOptions[index] = new KeyValuePair<string, string>(name, value);
            }
            else
            {
                _startupOptions.Add(new KeyValuePair<string, string>(name, value));
            }
            return;
        }

        SendCommand(new[] { "set_property", name, value });
    }

    public void Command(string[] args)
    {
        SendCommand(args);
    }

    /// <summary>
    /// 发送命令。参数用 object[]，因为 mpv 的 observe_property 第一个参数（id）必须是数字，
    /// 传字符串会被拒绝（error: invalid parameter）——这曾导致所有属性观察（time-pos/duration/pause/
    /// eof-reached/弹幕数）全部失效。
    /// </summary>
    private void SendCommand(object[] args)
    {
        _ = SendCommandAsync(args);
    }

    public string GetPropertyString(string name)
    {
        // 进程模式无法同步读取属性；对少数已 observe 的属性返回缓存值，
        // 供一起看判断播放/暂停与倍速（否则会一直上报「暂停」）。
        lock (_stateLock)
        {
            return name switch
            {
                "pause" => _lastPaused ? "yes" : "no",
                "speed" => _lastSpeed.ToString(System.Globalization.CultureInfo.InvariantCulture),
                _ => string.Empty,
            };
        }
    }

    private async Task SendCommandAsync(object[] args)
    {
        try
        {
            var command = System.Text.Json.JsonSerializer.Serialize(new { command = args });

            if (_ipcPipe != null && _ipcPipe.IsConnected)
            {
                var bytes = Encoding.UTF8.GetBytes(command + "\n");
                await _ipcPipe.WriteAsync(bytes, 0, bytes.Length).ConfigureAwait(false);
                await _ipcPipe.FlushAsync().ConfigureAwait(false);
            }
            else
            {
                LogMessage?.Invoke(this, "IPC 未连接，命令被忽略: " + string.Join(" ", args));
            }
        }
        catch (Exception ex)
        {
            LogMessage?.Invoke(this, "Failed to send command: " + ex.Message);
        }
    }

    private void OpenLog()
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(_logPath)!);
            _logWriter = new StreamWriter(_logPath, append: false) { AutoFlush = true };
            _logBytes = 0;
        }
        catch
        {
            _logWriter = null;
        }
    }

    private void WriteLog(string message)
    {
        lock (_logLock)
        {
            try
            {
                if (_logWriter == null)
                {
                    return;
                }

                // 网盘代理 URL（pst 里含夸克 Cookie）等敏感值不能落盘。
                var text = DateTime.Now.ToString("HH:mm:ss.fff") + " " + SensitiveLogRedactor.Redact(message);
                var bytes = Encoding.UTF8.GetByteCount(text) + 1;

                if (_logBytes + bytes > MaxLogBytes)
                {
                    RotateLog();
                    if (_logWriter == null)
                    {
                        return;
                    }
                }

                _logWriter.WriteLine(text);
                _logBytes += bytes;
            }
            catch
            {
                // 忽略日志写入失败。
            }
        }
    }

    /// <summary>日志超过上限时滚到 player.log.1（只保留一份），避免长会话把磁盘写满。</summary>
    private void RotateLog()
    {
        try
        {
            _logWriter?.Flush();
            _logWriter?.Dispose();
            _logWriter = null;

            var backup = _logPath + ".1";
            if (File.Exists(backup))
            {
                File.Delete(backup);
            }

            if (File.Exists(_logPath))
            {
                File.Move(_logPath, backup);
            }

            _logWriter = new StreamWriter(_logPath, append: false) { AutoFlush = true };
            _logBytes = 0;
        }
        catch
        {
            // 轮转失败就继续写；把计数清零，下次再试。
            _logBytes = 0;
        }
    }

    private async Task PumpToLogAsync(StreamReader reader, string prefix)
    {
        try
        {
            while (true)
            {
                var line = await reader.ReadLineAsync().ConfigureAwait(false);
                if (line == null)
                {
                    break;
                }

                WriteLog(prefix + line);
            }
        }
        catch
        {
            // 进程退出时管道关闭。
        }
    }

    public void Dispose()
    {
        if (_disposed)
        {
            return;
        }

        _disposed = true;

        try
        {
            if (_ipcPipe != null && _ipcPipe.IsConnected)
            {
                SendCommand(new[] { "quit" });
            }
        }
        catch
        {
            // 忽略。
        }

        _eventLoopCts?.Cancel();

        try
        {
            _eventLoopTask?.Wait(1000);
        }
        catch
        {
            // 忽略。
        }

        _ipcPipe?.Dispose();
        _ipcPipe = null;
        _mpvInput?.Dispose();
        _mpvInput = null;

        if (_mpvProcess != null)
        {
            try
            {
                if (!_mpvProcess.HasExited)
                {
                    _mpvProcess.WaitForExit(2000);
                }

                if (!_mpvProcess.HasExited)
                {
                    _mpvProcess.Kill(entireProcessTree: true);
                }
            }
            catch
            {
                // 忽略。
            }

            _mpvProcess.Dispose();
            _mpvProcess = null;
        }

        lock (_logLock)
        {
            try
            {
                _logWriter?.Flush();
                _logWriter?.Dispose();
            }
            catch
            {
                // 忽略。
            }

            _logWriter = null;
        }

        // 退出后：mpv 的脚本可能刚把带凭据的 URL 写进状态文件，统一脱敏。
        MpvStateScrubber.ScrubAll();
    }
}

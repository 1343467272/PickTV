using System.Diagnostics;
using System.Text.Json;

namespace PickTV.TranscodeTray;

/// <summary>Result of asking the service how it is doing.</summary>
internal sealed class ServerHealth
{
    public bool Running { get; init; }

    /// <summary>True when the process answering is one we started ourselves.</summary>
    public bool Owned { get; init; }

    public string Encoder { get; init; } = "";

    public int Sessions { get; init; }

    /// <summary>Transport or HTTP failure, empty when the probe succeeded.</summary>
    public string Error { get; init; } = "";
}

/// <summary>
/// Owns the transcode-server child process.
///
/// <para>The tray starts the service with an explicit work directory and log file, and stops it by
/// calling POST /v1/shutdown, so the Go side terminates its own ffmpeg children. Killing the
/// process tree is only the fallback when the service does not answer.</para>
/// </summary>
internal sealed class ServerProcess : IDisposable
{
    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(3) };

    private readonly object _gate = new();
    private readonly LinkedList<string> _recent = new();
    private Process? _proc;
    private StreamWriter? _log;
    private string _logPath = "";
    private volatile bool _stopping;

    /// <summary>Raised when the child process ends without the tray asking it to.</summary>
    public event EventHandler<string>? Exited;

    /// <summary>Raised for every line the service writes, so the UI can show a live tail.</summary>
    public event EventHandler<string>? LogLine;

    /// <summary>Newest log lines, capped so a long-running service cannot grow the tray's memory.</summary>
    public string[] RecentLog
    {
        get { lock (_gate) return _recent.ToArray(); }
    }

    public bool OwnsRunning
    {
        get
        {
            lock (_gate) return _proc is { HasExited: false };
        }
    }

    /// <summary>Asks /healthz. Never throws: a dead port comes back as <see cref="ServerHealth.Error"/>.</summary>
    public async Task<ServerHealth> ProbeAsync(AppSettings settings, CancellationToken token = default)
    {
        try
        {
            using HttpResponseMessage response = await Http.GetAsync(HealthUrl(settings), token).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode)
                return new ServerHealth { Error = $"HTTP {(int)response.StatusCode}" };

            await using Stream stream = await response.Content.ReadAsStreamAsync(token).ConfigureAwait(false);
            using JsonDocument doc = await JsonDocument.ParseAsync(stream, cancellationToken: token).ConfigureAwait(false);
            JsonElement root = doc.RootElement;
            return new ServerHealth
            {
                Running = true,
                Owned = OwnsRunning,
                Encoder = root.TryGetProperty("encoder", out JsonElement encoder) ? encoder.GetString() ?? "" : "",
                Sessions = root.TryGetProperty("sessions", out JsonElement sessions) && sessions.TryGetInt32(out int count) ? count : 0,
            };
        }
        catch (Exception ex)
        {
            return new ServerHealth { Error = Describe(ex) };
        }
    }

    /// <summary>
    /// Starts the service and waits for it to answer /healthz. When a service is already listening
    /// on the port the call reports success without taking ownership: a manually started server
    /// keeps working and the tray simply monitors it.
    /// </summary>
    public async Task<ServerHealth> StartAsync(AppSettings settings, CancellationToken token = default)
    {
        ServerHealth existing = await ProbeAsync(settings, token).ConfigureAwait(false);
        if (existing.Running) return existing;

        string? exe = AppPaths.ResolveServerExe(settings);
        if (exe is null)
            return new ServerHealth { Error = "找不到 transcode-server.exe，请在“设置”里指定路径。" };

        Directory.CreateDirectory(AppPaths.WorkDir);
        string logPath = AppPaths.LogFile(settings);
        Directory.CreateDirectory(Path.GetDirectoryName(logPath)!);
        RotateLog(logPath);
        lock (_gate) _logPath = logPath;

        ProcessStartInfo info = new()
        {
            FileName = exe,
            WorkingDirectory = Path.GetDirectoryName(exe)!,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        foreach (string argument in settings.BuildArguments()) info.ArgumentList.Add(argument);

        Process process = new() { StartInfo = info, EnableRaisingEvents = true };
        process.OutputDataReceived += (_, e) => Append(e.Data);
        process.ErrorDataReceived += (_, e) => Append(e.Data);
        process.Exited += (_, _) =>
        {
            int code = -1;
            try { code = process.ExitCode; } catch { /* already gone */ }
            // A stop that we asked for is not news; anything else is a crash worth reporting.
            bool expected = _stopping;
            // Waiting for exit does not mean the redirected readers have delivered their last
            // lines, so drain them before the process handle is disposed.
            _ = Task.Run(async () =>
            {
                await DrainAsync(process).ConfigureAwait(false);
                Append($"--- 服务进程已退出（代码 {code}）---");
                if (!expected) Exited?.Invoke(this, $"服务已退出（代码 {code}）。");
            });
        };

        try
        {
            if (!process.Start())
                return new ServerHealth { Error = "无法启动服务进程。" };
        }
        catch (Exception ex)
        {
            process.Dispose();
            return new ServerHealth { Error = $"启动失败：{Describe(ex)}" };
        }

        lock (_gate) _proc = process;
        process.BeginOutputReadLine();
        process.BeginErrorReadLine();
        Append($"--- 已启动 {exe} {string.Join(' ', settings.BuildArguments())} ---");

        // The first health check also covers encoder probing, which shells out to ffmpeg and can
        // take a few seconds on a cold start.
        DateTime deadline = DateTime.UtcNow + settings.StartTimeout;
        while (DateTime.UtcNow < deadline)
        {
            await Task.Delay(400, token).ConfigureAwait(false);
            if (process.HasExited)
                return new ServerHealth { Error = $"服务启动后立即退出。\n{Tail()}" };

            ServerHealth health = await ProbeAsync(settings, token).ConfigureAwait(false);
            if (health.Running) return health;
        }

        return new ServerHealth { Error = $"服务在 {settings.StartTimeout.TotalSeconds:0} 秒内没有响应，请查看日志。\n{Tail()}" };
    }

    /// <summary>Stops the service, preferring the service's own clean shutdown path.</summary>
    public async Task<string> StopAsync(AppSettings settings, CancellationToken token = default)
    {
        _stopping = true;
        try
        {
            try
            {
                using HttpRequestMessage request = new(HttpMethod.Post, $"http://127.0.0.1:{settings.Port}/v1/shutdown");
                using HttpResponseMessage response = await Http.SendAsync(request, token).ConfigureAwait(false);
            }
            catch
            {
                // An old service without the endpoint, or one that already stopped: fall through.
            }

            Process? process;
            lock (_gate) process = _proc;

            if (process is null)
                return await WaitForPortClosedAsync(settings, token).ConfigureAwait(false)
                    ? ""
                    : "服务未响应停止请求（可能由外部启动且版本较旧），请手动结束该进程。";

            if (await WaitForExitAsync(process, TimeSpan.FromSeconds(8), token).ConfigureAwait(false))
                return "";

            try
            {
                process.Kill(entireProcessTree: true);
            }
            catch (Exception ex)
            {
                return $"服务未正常退出，强制结束失败：{Describe(ex)}";
            }

            bool killed = await WaitForExitAsync(process, TimeSpan.FromSeconds(5), token).ConfigureAwait(false);
            return killed ? "" : "服务未正常退出，且无法结束该进程。";
        }
        finally
        {
            _stopping = false;
            lock (_gate)
            {
                _proc?.Dispose();
                _proc = null;
            }
            CloseLog();
        }
    }

    /// <summary>Forgets the tracked process, e.g. after the user restarted the service by hand.</summary>
    public void Forget()
    {
        lock (_gate)
        {
            _proc?.Dispose();
            _proc = null;
        }
    }

    public void Dispose()
    {
        Process? process;
        lock (_gate)
        {
            process = _proc;
            _proc = null;
        }
        process?.Dispose();
        CloseLog();
    }

    private async Task<bool> WaitForPortClosedAsync(AppSettings settings, CancellationToken token)
    {
        DateTime deadline = DateTime.UtcNow + TimeSpan.FromSeconds(8);
        while (DateTime.UtcNow < deadline)
        {
            await Task.Delay(400, token).ConfigureAwait(false);
            ServerHealth health = await ProbeAsync(settings, token).ConfigureAwait(false);
            if (!health.Running) return true;
        }
        return false;
    }

    private static async Task<bool> WaitForExitAsync(Process process, TimeSpan timeout, CancellationToken token)
    {
        using CancellationTokenSource timeoutSource = CancellationTokenSource.CreateLinkedTokenSource(token);
        timeoutSource.CancelAfter(timeout);
        bool exited;
        try
        {
            await process.WaitForExitAsync(timeoutSource.Token).ConfigureAwait(false);
            exited = true;
        }
        catch (OperationCanceledException)
        {
            exited = process.HasExited;
        }
        if (exited) await DrainAsync(process).ConfigureAwait(false);
        return exited;
    }

    /// <summary>
    /// WaitForExitAsync returns as soon as the process exits, which can be before the redirected
    /// output readers have delivered their final lines — that is how the service's own shutdown
    /// message was being lost. The parameterless WaitForExit does wait for the readers, so it runs
    /// on a worker with a bound: a stuck reader must not hang the tray.
    /// </summary>
    private static async Task DrainAsync(Process process)
    {
        Task drain = Task.Run(() =>
        {
            try { process.WaitForExit(); }
            catch { /* disposed or already drained */ }
        });
        await Task.WhenAny(drain, Task.Delay(TimeSpan.FromSeconds(2))).ConfigureAwait(false);
    }

    private static string HealthUrl(AppSettings settings) => $"http://127.0.0.1:{settings.Port}/healthz";

    private void Append(string? line)
    {
        if (string.IsNullOrWhiteSpace(line)) return;
        lock (_gate)
        {
            _recent.AddLast(line);
            while (_recent.Count > 200) _recent.RemoveFirst();

            if (_logPath.Length > 0)
            {
                try
                {
                    // Opened with FileShare.ReadWrite so "打开日志" works while the service runs.
                    _log ??= new StreamWriter(new FileStream(_logPath, FileMode.Append, FileAccess.Write, FileShare.ReadWrite)) { AutoFlush = true };
                    _log.WriteLine($"{DateTime.Now:HH:mm:ss} {line}");
                }
                catch
                {
                    // One failed write (the file can be briefly locked by an editor, or by Windows
                    // while another process still holds it) must not silence the log for the rest of
                    // the session: drop the writer and try again with the next line.
                    try { _log?.Dispose(); } catch { /* already gone */ }
                    _log = null;
                }
            }
        }
        LogLine?.Invoke(this, line);
    }

    /// <summary>Keeps one previous log file so a long-lived install cannot grow without bound.</summary>
    private static void RotateLog(string logPath)
    {
        try
        {
            FileInfo info = new(logPath);
            if (!info.Exists || info.Length < 2 * 1024 * 1024) return;
            string previous = logPath + ".1";
            File.Delete(previous);
            File.Move(logPath, previous);
        }
        catch
        {
            // Rotation is best effort; the service can still append to the existing file.
        }
    }

    private void CloseLog()
    {
        lock (_gate)
        {
            try { _log?.Dispose(); } catch { /* already gone */ }
            _log = null;
        }
    }

    private string Tail() => string.Join('\n', RecentLog.TakeLast(8));

    internal static string Describe(Exception ex) => ex switch
    {
        HttpRequestException => "无法连接服务端口",
        TaskCanceledException or OperationCanceledException => "连接超时",
        _ => ex.Message,
    };
}

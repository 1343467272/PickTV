using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Services;

namespace PickTV.WinUI.Services;

/// <summary>
/// 兼容安卓端的局域网历史同步服务端：固定监听 9978（安卓 ScanTask 只扫这个端口），
/// 提供 <c>GET /device</c> 供安卓扫描发现，<c>POST /action?do=sync</c> 接收并回推历史。
/// 用 TcpListener 手写最小 HTTP，避开 HttpListener 需要 urlacl 的问题。
/// </summary>
public sealed class HistorySyncServer : IDisposable
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNameCaseInsensitive = true,
        DefaultIgnoreCondition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull
    };

    private readonly IHistorySyncService _sync;
    private readonly ICastReceiver _cast;
    private TcpListener? _listener;
    private CancellationTokenSource? _cts;

    public HistorySyncServer(IHistorySyncService sync, ICastReceiver cast)
    {
        _sync = sync;
        _cast = cast;
    }

    public int Port { get; private set; }

    // 诊断日志：%LOCALAPPDATA%\PickTV\history-sync.log，用来确认安卓端到底发了什么。
    private static readonly object LogLock = new();
    private static readonly string LogPath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "PickTV", "history-sync.log");

    private static void Log(string message)
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(LogPath)!);
            lock (LogLock)
            {
                File.AppendAllText(LogPath, $"[{DateTime.Now:HH:mm:ss.fff}] {message}{Environment.NewLine}", Encoding.UTF8);
            }
        }
        catch
        {
            // 日志失败不影响同步。
        }
    }

    private static string Shorten(string? value, int max) =>
        string.IsNullOrEmpty(value) ? "<empty>" : (value.Length <= max ? value : value[..max] + "…");

    public void Start()
    {
        if (_listener != null)
        {
            return;
        }

        for (var port = 9978; port < 9999; port++)
        {
            try
            {
                var listener = new TcpListener(IPAddress.Any, port);
                listener.Start();
                _listener = listener;
                Port = port;
                break;
            }
            catch
            {
                // 端口被占用，尝试下一个。
            }
        }

        if (_listener == null)
        {
            System.Diagnostics.Debug.WriteLine("[HistorySync] 9978-9998 端口均不可用，局域网同步服务未启动");
            return;
        }

        _sync.EndpointBaseUrl = $"http://{HistorySyncService.GetLocalIp()}:{Port}";
        _cts = new CancellationTokenSource();
        _ = AcceptLoopAsync(_cts.Token);
        HistorySyncService.Trace = Log;
        Log($"listening on 0.0.0.0:{Port}, endpoint={_sync.EndpointBaseUrl}");
        System.Diagnostics.Debug.WriteLine($"[HistorySync] 监听 http://0.0.0.0:{Port}");
    }

    public void Stop()
    {
        try
        {
            _cts?.Cancel();
            _listener?.Stop();
        }
        catch
        {
            // 退出路径忽略。
        }
        finally
        {
            _listener = null;
        }
    }

    private async Task AcceptLoopAsync(CancellationToken ct)
    {
        var listener = _listener;
        if (listener == null)
        {
            return;
        }

        while (!ct.IsCancellationRequested)
        {
            TcpClient client;
            try
            {
                client = await listener.AcceptTcpClientAsync(ct);
            }
            catch
            {
                break;
            }

            _ = HandleClientAsync(client, ct);
        }
    }

    private async Task HandleClientAsync(TcpClient client, CancellationToken ct)
    {
        try
        {
            using (client)
            {
                client.NoDelay = true;
                using var stream = client.GetStream();
                var request = await ReadRequestAsync(stream, ct);
                if (request == null)
                {
                    return;
                }

                var (method, path, query, body) = request.Value;
                var remoteIp = (client.Client.RemoteEndPoint as IPEndPoint)?.Address.ToString() ?? "?";
                Log($"{method} {path}?{query} from {remoteIp} bodyLen={body?.Length ?? 0}");
                if (string.Equals(method, "GET", StringComparison.OrdinalIgnoreCase)
                    && string.Equals(path, "/device", StringComparison.OrdinalIgnoreCase))
                {
                    var json = JsonSerializer.Serialize(_sync.BuildLocalDevice(), JsonOptions);
                    await WriteResponseAsync(stream, 200, "application/json", json, ct);
                    return;
                }

                if (string.Equals(method, "POST", StringComparison.OrdinalIgnoreCase)
                    && string.Equals(path, "/action", StringComparison.OrdinalIgnoreCase))
                {
                    var form = ParseForm(query);
                    foreach (var pair in ParseForm(body))
                    {
                        form[pair.Key] = pair.Value;
                    }

                    // 安卓 CastDialog：POST /action?do=cast，表单 device/config/history。
                    if (form.TryGetValue("do", out var action)
                        && string.Equals(action, "cast", StringComparison.OrdinalIgnoreCase))
                    {
                        HandleCast(form);
                        await WriteResponseAsync(stream, 200, "text/plain", "OK", ct);
                        return;
                    }

                    var type = form.TryGetValue("type", out var kind) ? kind : "history";
                    if (!string.Equals(type, "history", StringComparison.OrdinalIgnoreCase))
                    {
                        await WriteResponseAsync(stream, 200, "application/json", "{}", ct);
                        return;
                    }

                    var mode = form.TryGetValue("mode", out var value) ? value : "0";
                    var force = form.TryGetValue("force", out var forced) && string.Equals(forced, "true", StringComparison.OrdinalIgnoreCase);
                    Log($"  action keys=[{string.Join(",", form.Keys)}] mode={mode} force={force}");
                    if (form.TryGetValue("config", out var configJson))
                    {
                        Log("  config=" + Shorten(configJson, 300));
                    }

                    if (form.TryGetValue("targets", out var targetsJson))
                    {
                        Log($"  targets len={targetsJson?.Length ?? 0}");
                    }

                    if (form.TryGetValue("device", out var deviceJson))
                    {
                        Log("  device=" + Shorten(deviceJson, 200));
                    }

                    try
                    {
                        var result = await _sync.HandleIncomingAsync(form, mode, force, ct);
                        Log($"  done imported={result.Imported} updated={result.Updated} skipped={result.Skipped} configMismatch={result.ConfigMismatch}");
                        System.Diagnostics.Debug.WriteLine($"[HistorySync] 收到同步 mode={mode} 新增={result.Imported} 更新={result.Updated} 跳过={result.Skipped}");
                    }
                    catch (Exception ex)
                    {
                        Log("  ERROR " + ex);
                        System.Diagnostics.Debug.WriteLine($"[HistorySync] 处理同步失败: {ex.Message}");
                    }

                    await WriteResponseAsync(stream, 200, "application/json", "{}", ct);
                    return;
                }

                await WriteResponseAsync(stream, 404, "text/plain", string.Empty, ct);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"[HistorySync] 连接处理失败: {ex.Message}");
        }
    }

    /// <summary>处理安卓投屏：解析 device/config/history 并交给 <see cref="ICastReceiver"/>。</summary>
    private void HandleCast(IReadOnlyDictionary<string, string> form)
    {
        try
        {
            var device = form.TryGetValue("device", out var deviceJson)
                ? JsonSerializer.Deserialize<HistorySyncDevice>(deviceJson, JsonOptions)
                : null;
            var config = form.TryGetValue("config", out var configJson)
                ? JsonSerializer.Deserialize<HistorySyncConfig>(configJson, JsonOptions)
                : null;
            var history = form.TryGetValue("history", out var historyJson)
                ? JsonSerializer.Deserialize<HistorySyncItem>(historyJson, JsonOptions)
                : null;

            Log($"  cast from={device?.Name} ip={device?.Ip} vod={history?.VodName} key={history?.Key}");
            if (history == null)
            {
                Log("  cast missing history payload");
                return;
            }

            _cast.Handle(device ?? new HistorySyncDevice(), config ?? new HistorySyncConfig(), history);
        }
        catch (Exception ex)
        {
            Log("  cast ERROR " + ex.Message);
        }
    }

    private static async Task<(string Method, string Path, string Query, string Body)?> ReadRequestAsync(NetworkStream stream, CancellationToken ct)
    {
        var header = new MemoryStream();
        var buffer = new byte[1];
        while (header.Length < 16 * 1024)
        {
            var read = await stream.ReadAsync(buffer.AsMemory(0, 1), ct);
            if (read == 0)
            {
                return null;
            }

            header.WriteByte(buffer[0]);
            var length = header.Length;
            if (length >= 4
                && header.GetBuffer()[length - 4] == (byte)'\r'
                && header.GetBuffer()[length - 3] == (byte)'\n'
                && header.GetBuffer()[length - 2] == (byte)'\r'
                && header.GetBuffer()[length - 1] == (byte)'\n')
            {
                break;
            }
        }

        var headerText = Encoding.ASCII.GetString(header.GetBuffer(), 0, (int)header.Length);
        var lines = headerText.Split("\r\n", StringSplitOptions.RemoveEmptyEntries);
        if (lines.Length == 0)
        {
            return null;
        }

        var requestLine = lines[0].Split(' ');
        if (requestLine.Length < 2)
        {
            return null;
        }

        var method = requestLine[0];
        var target = requestLine[1];
        var path = target;
        var query = string.Empty;
        var q = target.IndexOf('?');
        if (q >= 0)
        {
            path = target[..q];
            query = target[(q + 1)..];
        }

        var contentLength = 0;
        foreach (var line in lines)
        {
            var colon = line.IndexOf(':');
            if (colon <= 0)
            {
                continue;
            }

            if (line[..colon].Trim().Equals("Content-Length", StringComparison.OrdinalIgnoreCase))
            {
                int.TryParse(line[(colon + 1)..].Trim(), out contentLength);
            }
        }

        var body = string.Empty;
        if (contentLength > 0 && contentLength <= 8 * 1024 * 1024)
        {
            var bodyBuffer = new byte[contentLength];
            var offset = 0;
            while (offset < contentLength)
            {
                var read = await stream.ReadAsync(bodyBuffer.AsMemory(offset, contentLength - offset), ct);
                if (read == 0)
                {
                    break;
                }

                offset += read;
            }

            body = Encoding.UTF8.GetString(bodyBuffer, 0, offset);
        }

        return (method, path, query, body);
    }

    private static async Task WriteResponseAsync(NetworkStream stream, int status, string contentType, string body, CancellationToken ct)
    {
        var payload = Encoding.UTF8.GetBytes(body ?? string.Empty);
        var head = $"HTTP/1.1 {status} {(status == 200 ? "OK" : "Not Found")}\r\n"
                   + $"Content-Type: {contentType}; charset=utf-8\r\n"
                   + $"Content-Length: {payload.Length}\r\n"
                   + "Connection: close\r\n\r\n";
        var headBytes = Encoding.ASCII.GetBytes(head);
        await stream.WriteAsync(headBytes.AsMemory(), ct);
        if (payload.Length > 0)
        {
            await stream.WriteAsync(payload.AsMemory(), ct);
        }

        await stream.FlushAsync(ct);
    }

    private static Dictionary<string, string> ParseForm(string text)
    {
        var result = new Dictionary<string, string>(StringComparer.Ordinal);
        if (string.IsNullOrEmpty(text))
        {
            return result;
        }

        foreach (var pair in text.Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var eq = pair.IndexOf('=');
            if (eq < 0)
            {
                continue;
            }

            // 表单编码会把空格写成 '+'，WebUtility.UrlDecode 不处理它，先还原。
            var key = WebUtility.UrlDecode(pair[..eq].Replace('+', ' '));
            var value = WebUtility.UrlDecode(pair[(eq + 1)..].Replace('+', ' '));
            if (!string.IsNullOrEmpty(key))
            {
                result[key] = value;
            }
        }

        return result;
    }

    public void Dispose() => Stop();
}

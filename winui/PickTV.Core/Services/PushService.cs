using System;
using System.Collections.Generic;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 推送服务 - 接收外部推送的视频链接
/// </summary>
public class PushService : IDisposable
{
    private TcpListener? _listener;
    private CancellationTokenSource? _cts;
    private bool _isRunning;
    private readonly PushConfiguration _config;
    private readonly List<PushItem> _pushHistory = new();

    public event EventHandler<PushItem>? PushReceived;
    public event EventHandler<PushItem>? AutoPlayRequested;

    public PushConfiguration Configuration => _config;

    public PushService(PushConfiguration config)
    {
        _config = config;
    }

    /// <summary>
    /// 启动推送服务
    /// </summary>
    public async Task StartAsync()
    {
        if (_isRunning || !_config.IsEnabled)
            return;

        try
        {
            _listener = new TcpListener(IPAddress.Any, _config.Port);
            _listener.Start();
            _isRunning = true;
            _cts = new CancellationTokenSource();

            System.Diagnostics.Debug.WriteLine($"推送服务已启动，监听端口: {_config.Port}");

            // 开始接受连接
            await Task.Run(() => AcceptClientsAsync(_cts.Token));
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"启动推送服务失败: {ex.Message}");
            throw;
        }
    }

    /// <summary>
    /// 停止推送服务
    /// </summary>
    public void Stop()
    {
        if (!_isRunning)
            return;

        _cts?.Cancel();
        _listener?.Stop();
        _isRunning = false;

        System.Diagnostics.Debug.WriteLine("推送服务已停止");
    }

    private async Task AcceptClientsAsync(CancellationToken cancellationToken)
    {
        while (!cancellationToken.IsCancellationRequested && _isRunning)
        {
            try
            {
                var client = await _listener!.AcceptTcpClientAsync(cancellationToken);
                _ = Task.Run(() => HandleClientAsync(client, cancellationToken), cancellationToken);
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine($"接受客户端连接失败: {ex.Message}");
            }
        }
    }

    private async Task HandleClientAsync(TcpClient client, CancellationToken cancellationToken)
    {
        try
        {
            using (client)
            using (var stream = client.GetStream())
            {
                var buffer = new byte[8192];
                var bytesRead = await stream.ReadAsync(buffer, cancellationToken);

                if (bytesRead > 0)
                {
                    var request = Encoding.UTF8.GetString(buffer, 0, bytesRead);
                    var pushItem = ParsePushRequest(request);

                    if (pushItem != null)
                    {
                        // 保存到历史
                        _pushHistory.Add(pushItem);
                        CleanupOldHistory();

                        // 触发接收事件
                        PushReceived?.Invoke(this, pushItem);

                        // 如果启用自动播放，触发自动播放事件
                        if (_config.AutoPlay)
                        {
                            AutoPlayRequested?.Invoke(this, pushItem);
                        }

                        // 返回成功响应
                        var response = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\nOK";
                        var responseBytes = Encoding.UTF8.GetBytes(response);
                        await stream.WriteAsync(responseBytes, cancellationToken);

                        System.Diagnostics.Debug.WriteLine($"接收推送: {pushItem.Title} - {pushItem.Url}");
                    }
                }
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"处理推送请求失败: {ex.Message}");
        }
    }

    private PushItem? ParsePushRequest(string request)
    {
        try
        {
            // 解析 HTTP 请求
            var lines = request.Split(new[] { "\r\n", "\n" }, StringSplitOptions.RemoveEmptyEntries);
            if (lines.Length == 0)
                return null;

            // 获取请求行
            var requestLine = lines[0].Split(' ');
            if (requestLine.Length < 2)
                return null;

            var path = requestLine[1];
            var queryString = "";

            // 分离路径和查询参数
            var queryIndex = path.IndexOf('?');
            if (queryIndex >= 0)
            {
                queryString = path.Substring(queryIndex + 1);
                path = path.Substring(0, queryIndex);
            }

            // 解析查询参数
            var parameters = ParseQueryString(queryString);

            if (parameters.TryGetValue("url", out var url))
            {
                var pushItem = new PushItem
                {
                    Url = Uri.UnescapeDataString(url),
                    Title = parameters.TryGetValue("title", out var title) ? Uri.UnescapeDataString(title) : "推送内容",
                    Description = parameters.TryGetValue("desc", out var desc) ? Uri.UnescapeDataString(desc) : "",
                    Type = parameters.TryGetValue("type", out var type) ? type : "video",
                    Source = parameters.TryGetValue("source", out var source) ? source : "未知",
                    PushedAt = DateTime.Now
                };

                return pushItem;
            }

            // 尝试解析 JSON body（POST 请求）
            var bodyIndex = request.IndexOf("\r\n\r\n");
            if (bodyIndex >= 0)
            {
                var body = request.Substring(bodyIndex + 4);
                try
                {
                    var pushItem = JsonSerializer.Deserialize<PushItem>(body);
                    if (pushItem != null && !string.IsNullOrEmpty(pushItem.Url))
                    {
                        pushItem.PushedAt = DateTime.Now;
                        return pushItem;
                    }
                }
                catch
                {
                    // JSON 解析失败，忽略
                }
            }

            return null;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"解析推送请求失败: {ex.Message}");
            return null;
        }
    }

    private Dictionary<string, string> ParseQueryString(string queryString)
    {
        var parameters = new Dictionary<string, string>();

        if (string.IsNullOrEmpty(queryString))
            return parameters;

        var pairs = queryString.Split('&');
        foreach (var pair in pairs)
        {
            var keyValue = pair.Split('=', 2);
            if (keyValue.Length == 2)
            {
                parameters[keyValue[0]] = keyValue[1];
            }
        }

        return parameters;
    }

    private void CleanupOldHistory()
    {
        var cutoffDate = DateTime.Now.AddDays(-_config.HistoryRetentionDays);
        _pushHistory.RemoveAll(p => p.PushedAt < cutoffDate);
    }

    public List<PushItem> GetHistory()
    {
        return new List<PushItem>(_pushHistory);
    }

    public void ClearHistory()
    {
        _pushHistory.Clear();
    }

    public void Dispose()
    {
        Stop();
        _cts?.Dispose();
        _listener = null;
    }
}

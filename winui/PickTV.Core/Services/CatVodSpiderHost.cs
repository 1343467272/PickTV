using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Text;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// CatVod/TVBox 蜘蛛宿主（对齐 AinanPlayer 的 spiderHost.js）。
/// 用内置 Node 运行 Assets\spider\spiderHost.js：它在 127.0.0.1:9980 提供
/// /subscription/load（解析订阅并拉起 cat_spider_server.js / douer_spider_server.js）
/// 与 /play/redirect（保留但客户端已不再走 302，改为直连蜘蛛 /play 以拿到防盗链 header）；
/// 实际 csp_* 蜘蛛在 9988/2333 等端口提供 TVBox /spider/&lt;key&gt;/3/&lt;method&gt; 接口。
/// </summary>
public interface ICatVodSpiderHost
{
    bool IsRunning { get; }

    Task EnsureRunningAsync();

    /// <summary>通过 9980 网关解析订阅，返回带 apiBase 的站点。</summary>
    Task<List<Site>> LoadSubscriptionAsync(string url, bool force = false);

    /// <summary>调用某个 csp_* 蜘蛛的 /spider/&lt;key&gt;/3/&lt;method&gt;，返回原始响应体。</summary>
    Task<string> SpiderCallAsync(Site site, string method, string bodyJson);

    /// <summary>
    /// 取走 CatVod 引擎通过 messageToDart 回调排队的消息
    /// （openInternalWebview / toast / getPlayInfo / danmuPush …）。
    /// </summary>
    Task<List<SpiderHostMessage>> DrainMessagesAsync(CancellationToken ct = default);

    Task StopAsync();
}

/// <summary>CatVod 引擎 messageToDart 回调消息（action 以及可选的 opt.url）。</summary>
public sealed class SpiderHostMessage
{
    public string Action { get; init; } = string.Empty;

    public string? Url { get; init; }
}

public sealed class CatVodSpiderHost : ICatVodSpiderHost
{
    private const int GatewayPort = 9980;

    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(150) };

    private readonly INodeRuntimeService _nodeRuntime;
    private readonly SemaphoreSlim _startLock = new(1, 1);
    private Process? _process;
    private StreamWriter? _log;

    public CatVodSpiderHost(INodeRuntimeService nodeRuntime)
    {
        _nodeRuntime = nodeRuntime;
    }

    public bool IsRunning => _process is { HasExited: false };

    private static string SpiderDirectory => Path.Combine(AppContext.BaseDirectory, "Assets", "spider");

    private static string GatewayBase => $"http://127.0.0.1:{GatewayPort}";

    public async Task EnsureRunningAsync()
    {
        if (IsRunning && await IsGatewayUpAsync().ConfigureAwait(false))
        {
            return;
        }

        await _startLock.WaitAsync().ConfigureAwait(false);
        try
        {
            if (IsRunning && await IsGatewayUpAsync().ConfigureAwait(false))
            {
                return;
            }

            var script = Path.Combine(SpiderDirectory, "spiderHost.js");
            if (!File.Exists(script))
            {
                throw new FileNotFoundException(
                    "缺少 CatVod 蜘蛛宿主（Assets\\spider\\spiderHost.js）。请重新构建以复制 Assets\\spider。",
                    script);
            }

            var nodePath = await _nodeRuntime.GetNodePathAsync().ConfigureAwait(false);
            if (string.IsNullOrWhiteSpace(nodePath) || !File.Exists(nodePath))
            {
                throw new InvalidOperationException("未找到可用的 Node.js 运行时（Assets\\nodejs\\node.exe）");
            }

            OpenLog();

            var startInfo = new ProcessStartInfo
            {
                FileName = nodePath,
                WorkingDirectory = SpiderDirectory,
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                RedirectStandardInput = true
            };
            startInfo.ArgumentList.Add("spiderHost.js");
            startInfo.Environment["HOST"] = "127.0.0.1";

            _process = Process.Start(startInfo) ?? throw new Exception("启动 CatVod 蜘蛛宿主失败");
            var process = _process;
            try { ChildProcessTracker.Shared.TryAssign(process.Id); } catch { }
            _ = Task.Run(() => PumpAsync(process.StandardOutput));
            _ = Task.Run(() => PumpAsync(process.StandardError));

            WriteLog($"CatVod spider host started: {nodePath} spiderHost.js (pid {process.Id})");

            var deadline = DateTime.UtcNow.AddSeconds(60);
            while (DateTime.UtcNow < deadline)
            {
                if (process.HasExited)
                {
                    throw new Exception($"CatVod 蜘蛛宿主启动后立即退出（exit {process.ExitCode}），日志: {LogPath}");
                }

                if (await IsGatewayUpAsync().ConfigureAwait(false))
                {
                    WriteLog("CatVod gateway is up on 9980");
                    return;
                }

                await Task.Delay(300).ConfigureAwait(false);
            }

            throw new Exception("CatVod 蜘蛛宿主启动超时（9980 未就绪），日志: " + LogPath);
        }
        finally
        {
            _startLock.Release();
        }
    }

    public async Task<List<Site>> LoadSubscriptionAsync(string url, bool force = false)
    {
        await EnsureRunningAsync().ConfigureAwait(false);

        var payload = JsonSerializer.Serialize(new { url, force });
        using var content = new StringContent(payload, Encoding.UTF8, "application/json");
        using var response = await Http.PostAsync(GatewayBase + "/subscription/load", content).ConfigureAwait(false);
        var body = await response.Content.ReadAsStringAsync().ConfigureAwait(false);

        if (!response.IsSuccessStatusCode)
        {
            throw new Exception($"订阅解析失败（HTTP {(int)response.StatusCode}）: {Truncate(body)}");
        }

        using var doc = JsonDocument.Parse(body);
        var sites = new List<Site>();
        if (doc.RootElement.TryGetProperty("sites", out var array) && array.ValueKind == JsonValueKind.Array)
        {
            var options = new JsonSerializerOptions { PropertyNameCaseInsensitive = true };
            foreach (var element in array.EnumerateArray())
            {
                try
                {
                    var site = element.Deserialize<Site>(options);
                    if (site != null && !string.IsNullOrWhiteSpace(site.Key))
                    {
                        sites.Add(site);
                    }
                }
                catch
                {
                    // 个别站点的 ext/style 字段格式异常时跳过，不影响其余站点。
                }
            }
        }

        WriteLog($"subscription loaded: {url} -> {sites.Count} sites");
        return sites;
    }

    public async Task<string> SpiderCallAsync(Site site, string method, string bodyJson)
    {
        // 设置里开了「使用安卓蜘蛛代理」后，dex 类站点（csp_* / /spider/*）转发到手机端的
        // DexClassLoader 执行；其余站点仍走内置 JS 引擎。
        var viaAndroid = AndroidSpiderProxyRouting.ShouldRoute(site, AndroidSpiderProxySettings.IsConfigured);
        if (!viaAndroid)
        {
            await EnsureRunningAsync().ConfigureAwait(false);
        }

        var endpoint = viaAndroid
            ? AndroidSpiderProxyRouting.BuildEndpoint(AndroidSpiderProxySettings.BaseUrl, site, method)
            : BuildSpiderEndpoint(site, method);

        using var content = new StringContent(bodyJson ?? "{}", Encoding.UTF8, "application/json");
        using var response = await PostAsync(endpoint, content, viaAndroid).ConfigureAwait(false);
        var body = await response.Content.ReadAsStringAsync().ConfigureAwait(false);

        if (!response.IsSuccessStatusCode)
        {
            // 蜘蛛宿主（Fastify）/ 安卓代理对未注册的蜘蛛类返回
            // {"message":"Route POST:/spider/<key>/3/<method> not found",...}。
            // 这通常意味着该站点依赖 Android dex 蜘蛛包（jar），而 Windows/Node 版只内置
            // JS 引擎、无法执行该蜘蛛。翻译成可操作的中文提示，避免把原始 JSON 抛给用户。
            if ((int)response.StatusCode == 404 && IsMissingSpiderRoute(body))
            {
                throw new Exception(BuildMissingSpiderMessage(site, viaAndroid));
            }

            throw new Exception($"蜘蛛调用失败（HTTP {(int)response.StatusCode}）: {Truncate(body)}");
        }

        return body;
    }

    private static async Task<HttpResponseMessage> PostAsync(string endpoint, HttpContent content, bool viaAndroid)
    {
        try
        {
            return await Http.PostAsync(endpoint, content).ConfigureAwait(false);
        }
        catch (Exception ex) when (viaAndroid)
        {
            throw new Exception(
                $"无法连接安卓蜘蛛代理（{AndroidSpiderProxySettings.BaseUrl}）：{ex.Message}。" +
                "请确认手机与电脑在同一局域网、安卓端已打开「蜘蛛代理」，并在电脑端填对了地址。", ex);
        }
    }

    private static string BuildMissingSpiderMessage(Site site, bool viaAndroid)
    {
        var suffix = viaAndroid
            ? "请确认手机端已添加并激活同一份配置源（含该 dex 蜘蛛）。"
            : "请在「设置 → Spider 设置」开启「使用安卓蜘蛛代理」并填入手机地址，或改用 .js.md5 引擎源 / Android 版。";
        return $"该站点使用的蜘蛛（{site.Api}）未在当前引擎中注册；此配置源可能依赖 Android dex 蜘蛛包（jar）。{suffix}";
    }

    public async Task<List<SpiderHostMessage>> DrainMessagesAsync(CancellationToken ct = default)
    {
        var result = new List<SpiderHostMessage>();
        try
        {
            using var response = await Http.GetAsync(GatewayBase + "/messages/pending", ct).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode)
            {
                return result;
            }

            var body = await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
            using var doc = JsonDocument.Parse(body);
            if (doc.RootElement.ValueKind != JsonValueKind.Array)
            {
                return result;
            }

            foreach (var element in doc.RootElement.EnumerateArray())
            {
                var action = element.TryGetProperty("action", out var actionElement)
                             && actionElement.ValueKind == JsonValueKind.String
                    ? actionElement.GetString() ?? string.Empty
                    : string.Empty;

                string? url = null;
                if (element.TryGetProperty("opt", out var opt)
                    && opt.ValueKind == JsonValueKind.Object
                    && opt.TryGetProperty("url", out var urlElement)
                    && urlElement.ValueKind == JsonValueKind.String)
                {
                    url = urlElement.GetString();
                }

                if (!string.IsNullOrEmpty(action))
                {
                    result.Add(new SpiderHostMessage { Action = action, Url = url });
                }
            }
        }
        catch (Exception ex)
        {
            WriteLog("drain messages failed: " + ex.Message);
        }

        return result;
    }

    private static string BuildSpiderEndpoint(Site site, string method)
    {
        if (method == "player") method = "play";
        var baseUrl = string.IsNullOrWhiteSpace(site.ApiBase) ? "http://127.0.0.1:9988" : site.ApiBase!.TrimEnd('/');

        if (site.Api.StartsWith("/spider/", StringComparison.OrdinalIgnoreCase))
        {
            return baseUrl + site.Api.TrimEnd('/') + "/" + method;
        }

        if (site.Api.StartsWith("csp_", StringComparison.OrdinalIgnoreCase))
        {
            var name = site.Api.Substring(4).ToLowerInvariant();
            return $"{baseUrl}/spider/{name}/3/{method}";
        }

        var key = (site.Key ?? string.Empty).Replace("nodejs_", string.Empty).ToLowerInvariant();
        return $"{baseUrl}/spider/{key}/3/{method}";
    }

    private static async Task<bool> IsGatewayUpAsync()
    {
        try
        {
            using var response = await Http.GetAsync(GatewayBase + "/__probe", HttpCompletionOption.ResponseHeadersRead)
                .ConfigureAwait(false);
            return true;
        }
        catch
        {
            return false;
        }
    }

    public Task StopAsync()
    {
        try
        {
            if (_process is { HasExited: false })
            {
                try { _process.Kill(entireProcessTree: true); } catch { }
            }
        }
        catch
        {
            // 退出路径忽略。
        }
        finally
        {
            _process?.Dispose();
            _process = null;
            lock (this)
            {
                try { _log?.Flush(); _log?.Dispose(); } catch { }
                _log = null;
            }
        }

        return Task.CompletedTask;
    }

    private static string LogPath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "PickTV",
        "catvod-host.log");

    private void OpenLog()
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(LogPath)!);
            lock (this)
            {
                _log?.Dispose();
                _log = new StreamWriter(LogPath, append: false) { AutoFlush = true };
            }
        }
        catch
        {
            _log = null;
        }
    }

    private void WriteLog(string message)
    {
        lock (this)
        {
            try { _log?.WriteLine(DateTime.Now.ToString("HH:mm:ss.fff") + " " + message); } catch { }
        }
    }

    private async Task PumpAsync(StreamReader reader)
    {
        try
        {
            while (true)
            {
                var line = await reader.ReadLineAsync().ConfigureAwait(false);
                if (line == null) break;
                WriteLog(line);
            }
        }
        catch
        {
            // 进程退出时管道关闭。
        }
    }

    private static bool IsMissingSpiderRoute(string body)
    {
        return !string.IsNullOrEmpty(body)
               && body.Contains("/spider/", StringComparison.Ordinal)
               && body.Contains("not found", StringComparison.OrdinalIgnoreCase);
    }

    private static string Truncate(string value)
    {
        value ??= string.Empty;
        return value.Length <= 300 ? value : value.Substring(0, 300) + "...";
    }
}

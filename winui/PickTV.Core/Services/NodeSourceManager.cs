using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// CatVod Node 点播源（.js.md5）管理器。
/// 协议要点（与 Android/桌面实现一致）：
///   1) .js.md5 是清单，内容是脚本的 32 位 MD5；
///   2) 脚本地址 = 清单路径去掉结尾的 ".md5"（query 保留）；
///   3) 脚本本身就是一个 HTTP 服务，需要以 HOST/PORT/NODE_PATH/NODE_ENV 启动；
///      HOST 固定为 0.0.0.0，配置中心二维码才能被同一局域网的手机打开；
///   4) 通过 /health、/config 与 /spider/&lt;key&gt;/&lt;method&gt; 交互。
/// </summary>
public interface INodeSourceManager
{
    /// <summary>URL 是否为 Node 点播源（http(s) 且 path 以 .js.md5 结尾）。</summary>
    bool Supports(string url);

    bool IsRunning { get; }
    int Port { get; }
    NodeSourceStatus Status { get; }

    event EventHandler<NodeSourceStatus>? StatusChanged;

    /// <summary>导入（必要时下载/更新脚本、启动宿主、读取配置）。</summary>
    Task<VodConfig> ImportAsync(string rawUrl, bool trusted, CancellationToken ct = default);

    /// <summary>确保指定清单对应的宿主已就绪，并返回归一化配置。</summary>
    Task<VodConfig> EnsureRunningAsync(string cleanManifest, CancellationToken ct = default);

    /// <summary>强制检查更新（重新下载脚本并重启宿主），返回最新配置。</summary>
    Task<VodConfig> CheckForUpdateAsync(string cleanManifest, CancellationToken ct = default);

    /// <summary>调用 Node 宿主的 /spider/&lt;key&gt;/&lt;method&gt;。</summary>
    Task<string> SpiderCallAsync(string cleanManifest, string apiPath, string method, string bodyJson, string? extJson, CancellationToken ct = default);

    /// <summary>
    /// 确保宿主运行后返回配置中心网页地址（http://127.0.0.1:&lt;port&gt;/website）——
    /// 网盘授权、服务管理与热更新都在该页面完成。
    /// </summary>
    Task<string> GetConfigCenterUrlAsync(string cleanManifest, CancellationToken ct = default);

    Task StopAsync();

    /// <summary>脚本缓存根目录（%LOCALAPPDATA%\PickTV\node-source）。</summary>
    string GetCacheDirectory();

    /// <summary>指定清单的本地脚本路径。</summary>
    string GetScriptPath(string cleanManifest);
}

/// <summary>Node 点播源相关错误（带阶段与 HTTP 状态码，便于 UI 给出可读提示）。</summary>
public sealed class NodeSourceException : Exception
{
    public NodeSourceException(string stage, string message, int statusCode = 0, Exception? inner = null)
        : base(message, inner)
    {
        Stage = stage;
        StatusCode = statusCode;
    }

    public string Stage { get; }

    public int StatusCode { get; }
}

public sealed class NodeSourceManager : INodeSourceManager
{
    private const int MaxScriptBytes = 64 * 1024 * 1024;
    private const int MaxManifestBytes = 4096;
    private const int HealthTimeoutMs = 1500;
    private const int ConfigTimeoutMs = 15000;
    private const int InitTimeoutMs = 15000;
    private const int MethodTimeoutMs = 60000;
    private const int StartTimeoutSeconds = 30;
    private const long MaxLogBytes = 8 * 1024 * 1024;
    private const string LocalPrefix = "node://local";

    private readonly INodeRuntimeService _nodeRuntime;
    private readonly ICredentialService? _credentialService;
    private readonly HttpClient _httpClient;
    private readonly SemaphoreSlim _gate = new(1, 1);
    private readonly object _sync = new();
    private readonly object _logLock = new();
    private readonly string _cacheRoot;

    private Process? _process;
    private StreamWriter? _logWriter;
    private int _port;
    private string _activeManifest = string.Empty;
    private NodeSourceStatus _status = new();

    public NodeSourceManager(INodeRuntimeService nodeRuntime, ICredentialService? credentialService = null)
    {
        _nodeRuntime = nodeRuntime;
        _credentialService = credentialService;

        var localData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        _cacheRoot = Path.Combine(localData, "PickTV", "node-source");
        Directory.CreateDirectory(_cacheRoot);

        var handler = new HttpClientHandler
        {
            AllowAutoRedirect = false,
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate | DecompressionMethods.Brotli
        };
        _httpClient = new HttpClient(handler)
        {
            Timeout = Timeout.InfiniteTimeSpan
        };
        _httpClient.DefaultRequestHeaders.TryAddWithoutValidation(
            "User-Agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
    }

    public bool IsRunning
    {
        get
        {
            lock (_sync)
            {
                return _process != null && _port != 0;
            }
        }
    }

    public int Port
    {
        get
        {
            lock (_sync)
            {
                return _port;
            }
        }
    }

    public NodeSourceStatus Status => _status;

    public event EventHandler<NodeSourceStatus>? StatusChanged;

    public bool Supports(string url)
    {
        if (string.IsNullOrWhiteSpace(url))
        {
            return false;
        }

        if (!Uri.TryCreate(url.Trim(), UriKind.Absolute, out var uri))
        {
            return false;
        }

        var scheme = uri.Scheme.ToLowerInvariant();
        return (scheme == Uri.UriSchemeHttp || scheme == Uri.UriSchemeHttps)
               && uri.AbsolutePath.ToLowerInvariant().EndsWith(".js.md5", StringComparison.Ordinal);
    }

    public string GetCacheDirectory() => _cacheRoot;

    public string GetScriptPath(string cleanManifest)
    {
        return Path.Combine(SourceDir(NormalizeManifest(cleanManifest)), "index.js");
    }

    public async Task<VodConfig> ImportAsync(string rawUrl, bool trusted, CancellationToken ct = default)
    {
        if (!Supports(rawUrl))
        {
            throw new NodeSourceException("配置", "Node 点播源地址必须以 .js.md5 结尾");
        }

        var address = SourceAddress.Parse(rawUrl);
        var clean = address.CleanUrl;

        // 若 URL 内嵌了凭据而调用方尚未保存，这里补一次，保证 .js.md5 清单能通过 Basic 鉴权下载。
        if (address.HasCredentials)
        {
            try
            {
                _credentialService?.SaveCredential(clean, address.Username, address.Password, trusted);
            }
            catch
            {
                // 凭据落盘失败不阻断导入（本次调用仍会使用 URL 内嵌凭据）。
            }
        }

        if (!trusted && !IsTrusted(clean))
        {
            throw new NodeSourceException(
                "配置",
                "该 Node 点播源尚未获得运行许可，请删除后重新添加并勾选“信任此源（允许执行脚本）”");
        }

        if (trusted)
        {
            SaveTrust(clean, true);
        }

        await _gate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            await UpdateScriptLockedAsync(clean, force: false, ct).ConfigureAwait(false);
            await StartLockedAsync(clean, ct).ConfigureAwait(false);
            return await ReadConfigAsync(ct).ConfigureAwait(false);
        }
        finally
        {
            _gate.Release();
        }
    }

    public async Task<VodConfig> EnsureRunningAsync(string cleanManifest, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(cleanManifest))
        {
            throw new NodeSourceException("配置", "Node 点播源缺少清单地址（nodeManifest）");
        }

        var clean = NormalizeManifest(cleanManifest);

        await _gate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            await EnsureHostLockedAsync(clean, ct).ConfigureAwait(false);
            return await ReadConfigAsync(ct).ConfigureAwait(false);
        }
        finally
        {
            _gate.Release();
        }
    }

    /// <summary>确保指定清单的宿主已启动并健康（调用方需持有 _gate）。</summary>
    private async Task EnsureHostLockedAsync(string cleanManifest, CancellationToken ct)
    {
        bool sameManifest;
        lock (_sync)
        {
            sameManifest = _process != null
                           && _port != 0
                           && string.Equals(_activeManifest, cleanManifest, StringComparison.OrdinalIgnoreCase);
        }

        if (sameManifest && await IsHealthyAsync(ct).ConfigureAwait(false))
        {
            return;
        }

        await UpdateScriptLockedAsync(cleanManifest, force: false, ct).ConfigureAwait(false);
        await StartLockedAsync(cleanManifest, ct).ConfigureAwait(false);
    }

    public async Task<VodConfig> CheckForUpdateAsync(string cleanManifest, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(cleanManifest))
        {
            throw new NodeSourceException("配置", "Node 点播源缺少清单地址（nodeManifest）");
        }

        var clean = NormalizeManifest(cleanManifest);

        await _gate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            // force:false —— 清单 MD5 未变化时跳过 6MB 脚本重下，仅按需更新后重启宿主并重读配置。
            await UpdateScriptLockedAsync(clean, force: false, ct).ConfigureAwait(false);
            await StartLockedAsync(clean, ct).ConfigureAwait(false);
            return await ReadConfigAsync(ct).ConfigureAwait(false);
        }
        finally
        {
            _gate.Release();
        }
    }

    public async Task<string> SpiderCallAsync(
        string cleanManifest,
        string apiPath,
        string method,
        string bodyJson,
        string? extJson,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(method))
        {
            throw new NodeSourceException("Spider", "缺少 Node 调用方法名");
        }

        var clean = NormalizeManifest(cleanManifest);

        // 只保证宿主健康，不再顺带 GET /config（每次调用省一次往返）。
        await _gate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            await EnsureHostLockedAsync(clean, ct).ConfigureAwait(false);
        }
        finally
        {
            _gate.Release();
        }

        int port;
        lock (_sync)
        {
            port = _port;
        }

        if (port == 0)
        {
            throw new NodeSourceException("Spider", "Node 点播源未运行");
        }

        var path = NormalizeSpiderPath(apiPath);
        var initBody = string.IsNullOrWhiteSpace(extJson) || extJson == "null"
            ? "{\"ext\":null}"
            : "{\"ext\":" + extJson + "}";

        await PostAsync(port, path + "/init", initBody, InitTimeoutMs, ct).ConfigureAwait(false);

        try
        {
            return await PostAsync(
                port,
                path + "/" + method,
                string.IsNullOrWhiteSpace(bodyJson) ? "{}" : bodyJson,
                MethodTimeoutMs,
                ct).ConfigureAwait(false);
        }
        catch (NodeSourceException ex) when (
            string.Equals(method, "home", StringComparison.OrdinalIgnoreCase)
            && (ex.StatusCode == 404 || ex.StatusCode == 405))
        {
            // 部分源只实现了 homeVod。
            return await PostAsync(port, path + "/homeVod", "{}", MethodTimeoutMs, ct).ConfigureAwait(false);
        }
    }

    public async Task<string> GetConfigCenterUrlAsync(string cleanManifest, CancellationToken ct = default)
    {
        var clean = NormalizeManifest(cleanManifest);

        // 带 ext/list 参数直接复用 spider 的站点初始化不影响配置中心，这里只保证宿主就绪。
        await EnsureRunningAsync(clean, ct).ConfigureAwait(false);

        int port;
        lock (_sync)
        {
            port = _port;
        }

        if (port == 0)
        {
            throw new NodeSourceException("配置中心", "Node 点播源未运行");
        }

        return $"http://127.0.0.1:{port}/website";
    }

    public async Task StopAsync()
    {
        // 退出路径不能无限等待：下载/启动可能长时间持有 _gate。
        var acquired = await _gate.WaitAsync(TimeSpan.FromSeconds(3)).ConfigureAwait(false);
        try
        {
            await StopLockedAsync().ConfigureAwait(false);
        }
        finally
        {
            if (acquired)
            {
                _gate.Release();
            }
        }
    }

    #region 脚本下载与缓存

    private async Task UpdateScriptLockedAsync(string cleanManifest, bool force, CancellationToken ct)
    {
        var dir = SourceDir(cleanManifest);
        Directory.CreateDirectory(dir);
        var scriptPath = Path.Combine(dir, "index.js");

        Emit(new NodeSourceStatus
        {
            State = NodeSourceState.Downloading,
            Stage = File.Exists(scriptPath) ? "检查更新" : "下载",
            Manifest = cleanManifest,
            Port = Port
        });

        var manifestBytes = await DownloadAsync(cleanManifest, cleanManifest, MaxManifestBytes, ct).ConfigureAwait(false);
        var expected = Encoding.UTF8.GetString(manifestBytes).Trim().ToLowerInvariant();

        if (!Regex.IsMatch(expected, "^[a-f0-9]{32}$"))
        {
            throw new NodeSourceException("校验", "Node 点播源 MD5 文件无效（内容不是 32 位 MD5）");
        }

        if (!force && File.Exists(scriptPath))
        {
            var currentMd5 = Md5File(scriptPath);

            if (string.Equals(currentMd5, expected, StringComparison.OrdinalIgnoreCase))
            {
                WriteMeta(dir, cleanManifest, expected, expected, verified: true);
                return;
            }

            // 清单滞后（源站 MD5 未随脚本更新）时，只要本地脚本与上次成功下载的内容一致，
            // 就不必每次启动都重下 6MB。
            var meta = ReadMeta(dir);
            if (meta.HasValue
                && string.Equals(meta.Value.Manifest, cleanManifest, StringComparison.OrdinalIgnoreCase)
                && string.Equals(meta.Value.ActualMd5, currentMd5, StringComparison.OrdinalIgnoreCase))
            {
                return;
            }
        }

        Emit(new NodeSourceStatus
        {
            State = NodeSourceState.Verifying,
            Stage = "校验",
            Manifest = cleanManifest,
            Port = Port
        });

        var scriptUrl = BuildScriptUrl(cleanManifest);
        var bytes = await DownloadAsync(scriptUrl, cleanManifest, MaxScriptBytes, ct).ConfigureAwait(false);
        var actual = Md5(bytes);
        var verified = string.Equals(actual, expected, StringComparison.OrdinalIgnoreCase);

        if (bytes.Length == 0)
        {
            throw new NodeSourceException("校验", "Node 点播源脚本为空");
        }

        var staged = scriptPath + ".new";
        await File.WriteAllBytesAsync(staged, bytes, ct).ConfigureAwait(false);

        if (File.Exists(scriptPath))
        {
            try
            {
                File.Copy(scriptPath, scriptPath + ".previous", overwrite: true);
            }
            catch
            {
                // 备份失败不影响主流程。
            }
        }

        File.Move(staged, scriptPath, overwrite: true);
        WriteMeta(dir, cleanManifest, expected, actual, verified);

        if (!verified)
        {
            // 决策 D1：清单可能滞后于脚本，告警但不阻断（否则该源无法使用）。
            Emit(new NodeSourceStatus
            {
                State = NodeSourceState.Verifying,
                Stage = "校验",
                Manifest = cleanManifest,
                Port = Port,
                Error = "脚本 MD5 与清单不一致（清单可能滞后），已按最新脚本加载"
            });
        }
    }

    private async Task<byte[]> DownloadAsync(string rawUrl, string credentialManifest, int maxBytes, CancellationToken ct)
    {
        if (!Uri.TryCreate(rawUrl, UriKind.Absolute, out var original))
        {
            throw new NodeSourceException("下载", $"无效的 Node 点播源地址: {rawUrl}");
        }

        var current = original;

        for (var redirect = 0; redirect <= 5; redirect++)
        {
            using var request = new HttpRequestMessage(HttpMethod.Get, current);

            if (SameAuthority(original, current))
            {
                var credentials = ResolveCredentials(credentialManifest);
                if (!string.IsNullOrEmpty(credentials.username))
                {
                    request.Headers.Authorization = new AuthenticationHeaderValue(
                        "Basic",
                        Convert.ToBase64String(Encoding.UTF8.GetBytes($"{credentials.username}:{credentials.password}")));
                }
            }

            using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            cts.CancelAfter(TimeSpan.FromSeconds(120));

            using var response = await _httpClient.SendAsync(
                request,
                HttpCompletionOption.ResponseHeadersRead,
                cts.Token).ConfigureAwait(false);

            if (IsRedirect(response.StatusCode))
            {
                var location = response.Headers.Location;
                Uri? next = null;
                if (location != null)
                {
                    next = location.IsAbsoluteUri ? location : new Uri(current, location);
                }

                if (next == null
                    || (next.Scheme != Uri.UriSchemeHttp && next.Scheme != Uri.UriSchemeHttps))
                {
                    throw new NodeSourceException("下载", "Node 点播源重定向地址无效");
                }

                current = next;
                continue;
            }

            var bytes = await ReadLimitedAsync(response.Content, maxBytes, cts.Token).ConfigureAwait(false);

            if (!response.IsSuccessStatusCode)
            {
                throw new NodeSourceException(
                    "下载",
                    $"Node 点播源返回 HTTP {(int)response.StatusCode}{SafeBody(bytes)}",
                    (int)response.StatusCode);
            }

            return bytes;
        }

        throw new NodeSourceException("下载", "Node 点播源重定向次数过多");
    }

    private static async Task<byte[]> ReadLimitedAsync(HttpContent content, int limit, CancellationToken ct)
    {
        await using var stream = await content.ReadAsStreamAsync(ct).ConfigureAwait(false);
        using var buffer = new MemoryStream();
        var chunk = new byte[81920];
        int read;

        while ((read = await stream.ReadAsync(chunk.AsMemory(0, chunk.Length), ct).ConfigureAwait(false)) > 0)
        {
            buffer.Write(chunk, 0, read);
            if (buffer.Length > limit)
            {
                throw new NodeSourceException("下载", "Node 点播源响应超过大小限制");
            }
        }

        return buffer.ToArray();
    }

    private static bool IsRedirect(HttpStatusCode status)
    {
        return status == HttpStatusCode.MovedPermanently
               || status == HttpStatusCode.Found
               || status == HttpStatusCode.SeeOther
               || status == HttpStatusCode.TemporaryRedirect
               || status == HttpStatusCode.PermanentRedirect;
    }

    private static bool SameAuthority(Uri a, Uri b)
    {
        return string.Equals(a.Scheme, b.Scheme, StringComparison.OrdinalIgnoreCase)
               && string.Equals(a.Host, b.Host, StringComparison.OrdinalIgnoreCase)
               && a.Port == b.Port;
    }

    private (string username, string password) ResolveCredentials(string cleanManifest)
    {
        if (_credentialService != null)
        {
            var credential = _credentialService.GetCredential(cleanManifest);
            if (credential.HasValue)
            {
                return credential.Value;
            }
        }

        return (string.Empty, string.Empty);
    }

    #endregion

    #region 宿主进程

    private async Task StartLockedAsync(string cleanManifest, CancellationToken ct)
    {
        bool sameManifest;
        lock (_sync)
        {
            sameManifest = _process != null
                           && _port != 0
                           && string.Equals(_activeManifest, cleanManifest, StringComparison.OrdinalIgnoreCase);
        }

        if (sameManifest && await IsHealthyAsync(ct).ConfigureAwait(false))
        {
            Emit(new NodeSourceStatus
            {
                State = NodeSourceState.Running,
                Stage = "运行",
                Manifest = cleanManifest,
                Port = Port,
                Healthy = true
            });
            return;
        }

        await StopLockedAsync().ConfigureAwait(false);

        var dir = SourceDir(cleanManifest);
        var scriptPath = Path.Combine(dir, "index.js");

        if (!File.Exists(scriptPath))
        {
            throw new NodeSourceException("启动", "Node 点播脚本不存在，请先同步该配置源");
        }

        var nodePath = await _nodeRuntime.GetNodePathAsync().ConfigureAwait(false);
        if (string.IsNullOrEmpty(nodePath) || !File.Exists(nodePath))
        {
            throw new NodeSourceException("启动", "未找到 Node.js 运行时（请确认 Assets\\nodejs\\node.exe 存在）");
        }

        var dataDir = Path.Combine(dir, "data");
        Directory.CreateDirectory(dataDir);

        var port = AllocatePort();
        var logPath = Path.Combine(dir, "node.log");

        var startInfo = new ProcessStartInfo
        {
            FileName = nodePath,
            Arguments = "\"index.js\"",
            WorkingDirectory = dir,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };

        // 配置中心二维码给出的是局域网地址（手机扫码登录网盘/授权），
        // 所以宿主必须监听 0.0.0.0；只绑 127.0.0.1 时手机永远连不上
        // （脚本里是 listen({ port, host: process.env.HOST || "0.0.0.0" })）。
        startInfo.Environment["HOST"] = "0.0.0.0";
        startInfo.Environment["PORT"] = port.ToString();
        startInfo.Environment["NODE_PATH"] = dataDir;
        startInfo.Environment["NODE_ENV"] = "production";
        ApplyProxyEnvironment(startInfo);

        Emit(new NodeSourceStatus
        {
            State = NodeSourceState.Starting,
            Stage = "启动",
            Manifest = cleanManifest,
            Port = port
        });

        var process = new Process { StartInfo = startInfo };

        try
        {
            var writer = new StreamWriter(logPath, append: false) { AutoFlush = true };
            lock (_sync)
            {
                _logWriter = writer;
            }

            process.Start();

            // 加入共享 Job Object：即使应用被强杀/崩溃，作业句柄关闭时也会连带结束 node 子进程。
            try
            {
                ChildProcessTracker.Shared.TryAssign(process.Id);
            }
            catch
            {
                // 兜底回收不可用不影响宿主运行。
            }

            _ = Task.Run(() => PumpAsync(process.StandardOutput, writer, MaxLogBytes));
            _ = Task.Run(() => PumpAsync(process.StandardError, writer, MaxLogBytes));

            lock (_sync)
            {
                _process = process;
                _port = port;
                _activeManifest = cleanManifest;
            }
        }
        catch (Exception ex)
        {
            try
            {
                process.Dispose();
            }
            catch
            {
                // ignore
            }

            throw new NodeSourceException("启动", $"无法启动 Node 进程: {ex.Message}", 0, ex);
        }

        var deadline = DateTime.UtcNow.AddSeconds(StartTimeoutSeconds);
        while (DateTime.UtcNow < deadline)
        {
            ct.ThrowIfCancellationRequested();

            if (process.HasExited)
            {
                var exitCode = process.ExitCode;
                var tail = ReadLogTail(logPath);
                await StopLockedAsync().ConfigureAwait(false);
                throw new NodeSourceException(
                    "启动",
                    $"Node 进程已退出（代码 {exitCode}）。{(tail.Length > 0 ? "日志: " + tail : "详见 node.log")}");
            }

            if (await IsHealthyAsync(ct).ConfigureAwait(false))
            {
                Emit(new NodeSourceStatus
                {
                    State = NodeSourceState.Running,
                    Stage = "运行",
                    Manifest = cleanManifest,
                    Port = port,
                    Healthy = true
                });
                return;
            }

            await Task.Delay(250, ct).ConfigureAwait(false);
        }

        var timeoutTail = ReadLogTail(logPath);
        await StopLockedAsync().ConfigureAwait(false);
        Emit(new NodeSourceStatus
        {
            State = NodeSourceState.Failed,
            Stage = "启动",
            Manifest = cleanManifest,
            Error = "启动超时"
        });
        throw new NodeSourceException(
            "启动",
            $"Node 点播服务启动超时。{(timeoutTail.Length > 0 ? "日志: " + timeoutTail : "详见 node.log")}");
    }

    private async Task StopLockedAsync()
    {
        Process? process;
        lock (_sync)
        {
            process = _process;
            _process = null;
            _port = 0;
            _activeManifest = string.Empty;
        }

        if (process != null)
        {
            try
            {
                if (!process.HasExited)
                {
                    try
                    {
                        using var killer = Process.Start(new ProcessStartInfo("taskkill", $"/PID {process.Id} /T /F")
                        {
                            UseShellExecute = false,
                            CreateNoWindow = true,
                            RedirectStandardOutput = true,
                            RedirectStandardError = true
                        });
                        if (killer != null)
                        {
                            await killer.WaitForExitAsync(new CancellationTokenSource(5000).Token).ConfigureAwait(false);
                        }
                    }
                    catch
                    {
                        // taskkill 不可用时退回 Kill。
                    }

                    if (!process.HasExited)
                    {
                        process.Kill(entireProcessTree: true);
                    }

                    try
                    {
                        await process.WaitForExitAsync(new CancellationTokenSource(3000).Token).ConfigureAwait(false);
                    }
                    catch
                    {
                        // 进程可能刚好退出，忽略。
                    }
                }
            }
            catch
            {
                // 忽略停止过程中的异常。
            }

            try
            {
                process.Dispose();
            }
            catch
            {
                // ignore
            }
        }

        StreamWriter? writer;
        lock (_sync)
        {
            writer = _logWriter;
            _logWriter = null;
        }

        if (writer != null)
        {
            lock (_logLock)
            {
                try
                {
                    writer.Flush();
                    writer.Dispose();
                }
                catch
                {
                    // ignore
                }
            }
        }

        Emit(new NodeSourceStatus { State = NodeSourceState.Idle, Stage = "已停止" });
    }

    private static async Task PumpAsync(StreamReader reader, StreamWriter writer, long maxBytes)
    {
        long written = 0;

        try
        {
            while (true)
            {
                var line = await reader.ReadLineAsync().ConfigureAwait(false);
                if (line == null)
                {
                    break;
                }

                // 超过上限后继续排空管道，但不再写日志，避免 node.log 无限增长。
                if (written > maxBytes)
                {
                    continue;
                }

                // node 会记录访问日志，网盘代理 URL 的 pst（含夸克 Cookie）不能落盘。
                var redacted = SensitiveLogRedactor.Redact(line);

                lock (writer)
                {
                    try
                    {
                        writer.WriteLine(redacted);
                        written += redacted.Length + 1;
                    }
                    catch
                    {
                        break;
                    }
                }
            }
        }
        catch
        {
            // 宿主退出时管道会关闭，忽略。
        }
    }

    private static int AllocatePort()
    {
        for (var attempt = 0; attempt < 3; attempt++)
        {
            try
            {
                var listener = new TcpListener(IPAddress.Loopback, 0);
                listener.Start();
                var port = ((IPEndPoint)listener.LocalEndpoint).Port;
                listener.Stop();
                return port;
            }
            catch
            {
                // 换一个端口重试。
            }
        }

        throw new NodeSourceException("启动", "无法分配本地端口");
    }

    private static void ApplyProxyEnvironment(ProcessStartInfo startInfo)
    {
        var proxy = Environment.GetEnvironmentVariable("HTTPS_PROXY")
                    ?? Environment.GetEnvironmentVariable("https_proxy")
                    ?? Environment.GetEnvironmentVariable("HTTP_PROXY")
                    ?? Environment.GetEnvironmentVariable("http_proxy");

        if (string.IsNullOrWhiteSpace(proxy))
        {
            return;
        }

        startInfo.Environment["HTTP_PROXY"] = proxy;
        startInfo.Environment["HTTPS_PROXY"] = proxy;
        startInfo.Environment["http_proxy"] = proxy;
        startInfo.Environment["https_proxy"] = proxy;
    }

    private static string ReadLogTail(string logPath)
    {
        try
        {
            if (!File.Exists(logPath))
            {
                return string.Empty;
            }

            var lines = File.ReadAllLines(logPath);
            var tail = lines.Length <= 8 ? lines : lines.Skip(lines.Length - 8);
            var text = string.Join(" | ", tail).Trim();
            return text.Length > 400 ? text.Substring(text.Length - 400) : text;
        }
        catch
        {
            return string.Empty;
        }
    }

    #endregion

    #region HTTP 交互

    private async Task<bool> IsHealthyAsync(CancellationToken ct)
    {
        int port;
        lock (_sync)
        {
            port = _port;
        }

        if (port == 0)
        {
            return false;
        }

        try
        {
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            cts.CancelAfter(HealthTimeoutMs);
            using var request = new HttpRequestMessage(HttpMethod.Get, $"http://127.0.0.1:{port}/health");
            using var response = await _httpClient.SendAsync(request, cts.Token).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode)
            {
                return false;
            }

            var text = await response.Content.ReadAsStringAsync(cts.Token).ConfigureAwait(false);
            using var doc = JsonDocument.Parse(text);
            return doc.RootElement.ValueKind == JsonValueKind.Object
                   && doc.RootElement.TryGetProperty("ok", out var ok)
                   && ok.ValueKind == JsonValueKind.True;
        }
        catch
        {
            return false;
        }
    }

    private async Task<VodConfig> ReadConfigAsync(CancellationToken ct)
    {
        int port;
        string manifest;
        lock (_sync)
        {
            port = _port;
            manifest = _activeManifest;
        }

        if (port == 0)
        {
            throw new NodeSourceException("配置", "Node 点播源未运行");
        }

        var text = await GetStringAsync(port, "/config", ConfigTimeoutMs, ct).ConfigureAwait(false);

        JsonDocument doc;
        try
        {
            doc = JsonDocument.Parse(text);
        }
        catch (JsonException ex)
        {
            throw new NodeSourceException("配置", $"Node 点播配置不是合法 JSON: {ex.Message}", 0, ex);
        }

        using (doc)
        {
            return NormalizeConfig(doc.RootElement, manifest);
        }
    }

    private async Task<string> GetStringAsync(int port, string path, int timeoutMs, CancellationToken ct)
    {
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(timeoutMs);
        using var request = new HttpRequestMessage(HttpMethod.Get, $"http://127.0.0.1:{port}{path}");
        using var response = await _httpClient.SendAsync(request, cts.Token).ConfigureAwait(false);
        var text = await response.Content.ReadAsStringAsync(cts.Token).ConfigureAwait(false);

        if (!response.IsSuccessStatusCode)
        {
            throw new NodeSourceException(
                "Node API",
                $"Node 点播源返回 HTTP {(int)response.StatusCode}{SafeBody(Encoding.UTF8.GetBytes(text))}",
                (int)response.StatusCode);
        }

        return text;
    }

    private async Task<string> PostAsync(int port, string path, string bodyJson, int timeoutMs, CancellationToken ct)
    {
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(timeoutMs);
        using var request = new HttpRequestMessage(HttpMethod.Post, $"http://127.0.0.1:{port}{path}")
        {
            Content = new StringContent(bodyJson, Encoding.UTF8, "application/json")
        };

        using var response = await _httpClient.SendAsync(request, cts.Token).ConfigureAwait(false);
        var text = await response.Content.ReadAsStringAsync(cts.Token).ConfigureAwait(false);

        if (!response.IsSuccessStatusCode)
        {
            throw new NodeSourceException(
                "Spider",
                $"Node 点播源返回 HTTP {(int)response.StatusCode}{SafeBody(Encoding.UTF8.GetBytes(text))}",
                (int)response.StatusCode);
        }

        return text;
    }

    private static string NormalizeSpiderPath(string apiPath)
    {
        var value = (apiPath ?? string.Empty).Trim();

        if (value.StartsWith(LocalPrefix, StringComparison.OrdinalIgnoreCase))
        {
            value = value.Substring(LocalPrefix.Length);
        }

        if (value.StartsWith("/", StringComparison.Ordinal))
        {
            return value;
        }

        if (Uri.TryCreate(value, UriKind.Absolute, out var uri)
            && uri.AbsolutePath.StartsWith("/spider/", StringComparison.OrdinalIgnoreCase))
        {
            return uri.AbsolutePath;
        }

        if (string.IsNullOrEmpty(value))
        {
            throw new NodeSourceException("配置", "站点缺少 api 路径");
        }

        return "/" + value.TrimStart('/');
    }

    #endregion

    #region 配置归一化

    private static VodConfig NormalizeConfig(JsonElement root, string manifest)
    {
        if (root.ValueKind != JsonValueKind.Object)
        {
            throw new NodeSourceException("配置", "Node 点播配置格式无效");
        }

        if (!root.TryGetProperty("video", out var video) || video.ValueKind != JsonValueKind.Object)
        {
            throw new NodeSourceException("配置", "Node 点播配置缺少 video 节点");
        }

        var config = new VodConfig
        {
            Notice = $"Node 点播源: {SafeHost(manifest)}"
        };

        if (video.TryGetProperty("sites", out var sites) && sites.ValueKind == JsonValueKind.Array)
        {
            foreach (var element in sites.EnumerateArray())
            {
                if (element.ValueKind != JsonValueKind.Object)
                {
                    continue;
                }

                if (element.TryGetProperty("enable", out var enable) && enable.ValueKind == JsonValueKind.False)
                {
                    continue;
                }

                var key = ReadString(element, "key");
                if (string.IsNullOrWhiteSpace(key))
                {
                    continue;
                }

                var nodeKey = key.StartsWith("nodejs_", StringComparison.Ordinal) ? key : "nodejs_" + key;
                var api = ReadString(element, "api");
                var path = ResolveSpiderPath(api, key);

                config.Sites.Add(new Site
                {
                    Key = nodeKey,
                    Name = ReadString(element, "name"),
                    Type = 3,
                    Api = LocalPrefix + path,
                    Ext = element.TryGetProperty("ext", out var ext) && ext.ValueKind != JsonValueKind.Null
                        ? ext.GetRawText()
                        : null,
                    NodeManifest = manifest,
                    Searchable = ReadInt(element, "searchable", 1),
                    QuickSearch = ReadInt(element, "quickSearch", 0),
                    Filterable = ReadInt(element, "filterable", 0),
                    Indexs = ReadInt(element, "indexs", 0),
                    Enable = true
                });
            }
        }

        var liveArray = default(JsonElement);
        var hasLives = video.TryGetProperty("lives", out liveArray) && liveArray.ValueKind == JsonValueKind.Array;
        if (!hasLives && root.TryGetProperty("lives", out var rootLives) && rootLives.ValueKind == JsonValueKind.Array)
        {
            liveArray = rootLives;
            hasLives = true;
        }

        if (hasLives)
        {
            foreach (var element in liveArray.EnumerateArray())
            {
                if (element.ValueKind != JsonValueKind.Object)
                {
                    continue;
                }

                config.Lives.Add(new LiveConfig
                {
                    Name = ReadString(element, "name"),
                    Url = NullIfEmpty(ReadString(element, "url")),
                    Api = NullIfEmpty(ReadString(element, "api")),
                    Ext = NullIfEmpty(ReadString(element, "ext"))
                });
            }
        }

        var danmaku = ReadString(root, "danmuSearchUrl");
        if (string.IsNullOrWhiteSpace(danmaku))
        {
            danmaku = ReadString(video, "danmuSearchUrl");
        }

        if (!string.IsNullOrWhiteSpace(danmaku))
        {
            config.Danmaku = danmaku;
        }

        return config;
    }

    private static string ResolveSpiderPath(string api, string key)
    {
        var value = (api ?? string.Empty).Trim();

        if (value.StartsWith("/", StringComparison.Ordinal))
        {
            return value;
        }

        if (Uri.TryCreate(value, UriKind.Absolute, out var uri)
            && uri.AbsolutePath.StartsWith("/spider/", StringComparison.OrdinalIgnoreCase))
        {
            return uri.AbsolutePath;
        }

        return $"/spider/{Uri.EscapeDataString(key)}/3";
    }

    private static string ReadString(JsonElement element, string property)
    {
        if (element.ValueKind == JsonValueKind.Object
            && element.TryGetProperty(property, out var value)
            && value.ValueKind == JsonValueKind.String)
        {
            return (value.GetString() ?? string.Empty).Trim();
        }

        return string.Empty;
    }

    private static int ReadInt(JsonElement element, string property, int fallback)
    {
        if (element.ValueKind == JsonValueKind.Object && element.TryGetProperty(property, out var value))
        {
            if (value.ValueKind == JsonValueKind.Number && value.TryGetInt32(out var number))
            {
                return number;
            }

            if (value.ValueKind == JsonValueKind.String && int.TryParse(value.GetString(), out var parsed))
            {
                return parsed;
            }

            if (value.ValueKind == JsonValueKind.True)
            {
                return 1;
            }

            if (value.ValueKind == JsonValueKind.False)
            {
                return 0;
            }
        }

        return fallback;
    }

    private static string? NullIfEmpty(string value) => string.IsNullOrWhiteSpace(value) ? null : value;

    private static string SafeHost(string manifest)
    {
        try
        {
            return new Uri(manifest).Host;
        }
        catch
        {
            return manifest;
        }
    }

    #endregion

    #region 工具

    private string NormalizeManifest(string rawUrl)
    {
        return SourceAddress.Parse(rawUrl).CleanUrl;
    }

    private static string BuildScriptUrl(string cleanManifest)
    {
        if (!Uri.TryCreate(cleanManifest, UriKind.Absolute, out var uri))
        {
            throw new NodeSourceException("配置", $"无效的 Node 点播源地址: {cleanManifest}");
        }

        var path = uri.AbsolutePath;
        if (!path.ToLowerInvariant().EndsWith(".js.md5", StringComparison.Ordinal))
        {
            throw new NodeSourceException("配置", "Node 点播源地址必须以 .js.md5 结尾");
        }

        var builder = new UriBuilder(uri)
        {
            Path = Uri.UnescapeDataString(path.Substring(0, path.Length - 4))
        };

        return builder.Uri.AbsoluteUri;
    }

    private string SourceDir(string cleanManifest)
    {
        return Path.Combine(_cacheRoot, Sha256(cleanManifest));
    }

    private static void WriteMeta(string dir, string manifest, string expectedMd5, string actualMd5, bool verified)
    {
        try
        {
            var meta = new
            {
                manifest,
                expectedMd5,
                actualMd5,
                verified,
                updatedAt = DateTime.UtcNow.ToString("o")
            };
            File.WriteAllText(Path.Combine(dir, "meta.json"), JsonSerializer.Serialize(meta));
        }
        catch
        {
            // 元数据仅用于诊断，写失败可忽略。
        }
    }

    private static (string Manifest, string ActualMd5)? ReadMeta(string dir)
    {
        try
        {
            var path = Path.Combine(dir, "meta.json");
            if (!File.Exists(path))
            {
                return null;
            }

            using var doc = JsonDocument.Parse(File.ReadAllText(path));
            var root = doc.RootElement;

            var manifest = root.TryGetProperty("manifest", out var m) && m.ValueKind == JsonValueKind.String
                ? m.GetString() ?? string.Empty
                : string.Empty;

            var actualMd5 = root.TryGetProperty("actualMd5", out var a) && a.ValueKind == JsonValueKind.String
                ? a.GetString() ?? string.Empty
                : string.Empty;

            return (manifest, actualMd5);
        }
        catch
        {
            return null;
        }
    }

    private static string Sha256(string value)
    {
        using var sha = SHA256.Create();
        var bytes = sha.ComputeHash(Encoding.UTF8.GetBytes(value));
        return Convert.ToHexString(bytes).ToLowerInvariant();
    }

    private static string Md5(byte[] bytes)
    {
        using var md5 = MD5.Create();
        return Convert.ToHexString(md5.ComputeHash(bytes)).ToLowerInvariant();
    }

    private static string Md5File(string path)
    {
        using var md5 = MD5.Create();
        using var stream = File.OpenRead(path);
        return Convert.ToHexString(md5.ComputeHash(stream)).ToLowerInvariant();
    }

    private static string SafeBody(byte[] bytes)
    {
        var value = Encoding.UTF8.GetString(bytes).Trim();
        if (value.Length == 0)
        {
            return string.Empty;
        }

        value = Regex.Replace(value, @"https?://[^\s""<>]+", "[url]");
        value = Regex.Replace(value, @"(?i)(authorization|cookie|token|password|secret)\s*[:=]\s*[^,;\s}]+", "$1=[redacted]");
        value = Regex.Replace(value, @"\s+", " ");

        if (value.Length > 512)
        {
            value = value.Substring(0, 512);
        }

        return "：" + value;
    }

    private void Emit(NodeSourceStatus status)
    {
        _status = status;
        try
        {
            StatusChanged?.Invoke(this, status);
        }
        catch
        {
            // 订阅者异常不影响宿主。
        }
    }

    private bool IsTrusted(string cleanManifest)
    {
        return _credentialService != null && _credentialService.IsTrusted(cleanManifest);
    }

    private void SaveTrust(string cleanManifest, bool trusted)
    {
        try
        {
            _credentialService?.SaveTrust(cleanManifest, trusted);
        }
        catch
        {
            // 信任记录写入失败不应阻断导入（已通过本次勾选显式授权）。
        }
    }

    #endregion
}

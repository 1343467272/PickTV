using System;
using System.Collections.Generic;
using System.IO;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Web.WebView2.Core;
using PickTV.Network.WatchParty;

namespace PickTV.WinUI.Services;

/// <summary>
/// 用 WinUI 的 WebView2 承载 LiveKit 官方 JS SDK，实现一起看的实时数据通道与语音（麦克风/扬声器）。
/// 页面通过 SetVirtualHostNameToFolderMapping 挂到 https://picktv.local 下（安全上下文，getUserMedia 可用）。
/// C# ↔ JS 走 WebView2 的 postMessage 桥。
/// </summary>
public sealed class LiveKitWebViewRealtime : IWatchPartyRealtime
{
    private readonly WebView2 _webView;
    private readonly TaskCompletionSource<bool> _ready = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private CoreWebView2? _core;
    private Microsoft.UI.Dispatching.DispatcherQueue? _dispatcher;
    private TaskCompletionSource<bool>? _connectTcs;
    private TaskCompletionSource<bool>? _micTcs;
    private TaskCompletionSource<bool>? _volumeTcs;
    private string _lastMicError = string.Empty;
    private volatile bool _disposed;

    public LiveKitWebViewRealtime(WebView2 webView)
    {
        _webView = webView;
    }

    public event EventHandler<Envelope>? DataReceived;
    public event EventHandler<IReadOnlyList<string>>? ActiveSpeakersChanged;
    public event EventHandler<string>? Disconnected;

    /// <summary>语音/实时通道的错误（连接失败、麦克风失败等），供 UI 展示。</summary>
    public event EventHandler<string>? ErrorOccurred;

    public bool IsConnected { get; private set; }
    public bool MicrophoneEnabled { get; private set; }

    /// <summary>初始化 WebView2、挂虚拟主机并加载桥页面。必须在 UI 线程调用一次。</summary>
    public async Task InitializeAsync(CancellationToken ct = default)
    {
        // 记下创建 WebView2 的 UI 线程调度器：后续可能从后台线程调用 Post，必须切回 UI 线程，
        // 否则 WebView2/WinRT 会抛「只能从创建对象的线程调用该方法」。
        _dispatcher = Microsoft.UI.Dispatching.DispatcherQueue.GetForCurrentThread();

        var options = new CoreWebView2EnvironmentOptions
        {
            AdditionalBrowserArguments = "--autoplay-policy=no-user-gesture-required",
        };

        // 用独立的用户数据目录：配置中心的 WebView2 用默认目录 + 默认参数，而同一个用户数据目录
        // 不允许用不同的环境参数再建一次（会初始化失败，表现就是没有语音）。
        var userDataFolder = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "PickTV",
            "watchparty-webview");
        Directory.CreateDirectory(userDataFolder);
        WatchPartyDiagnostics.Log($"bridge init userData={userDataFolder}");

        var environment = await CoreWebView2Environment.CreateWithOptionsAsync(null, userDataFolder, options);
        await _webView.EnsureCoreWebView2Async(environment);

        _core = _webView.CoreWebView2;
        _core.Settings.IsWebMessageEnabled = true;
        _core.Settings.AreDefaultContextMenusEnabled = false;
        _core.Settings.IsStatusBarEnabled = false;
        _core.Settings.AreBrowserAcceleratorKeysEnabled = false;
        _core.PermissionRequested += OnPermissionRequested;
        _core.WebMessageReceived += OnWebMessageReceived;

        var assetsDir = Path.Combine(AppContext.BaseDirectory, "Assets");
        _core.SetVirtualHostNameToFolderMapping("picktv.local", assetsDir, CoreWebView2HostResourceAccessKind.Allow);
        _core.Navigate("https://picktv.local/WatchParty/bridge.html");

        await _ready.Task.WaitAsync(TimeSpan.FromSeconds(15), ct);
    }

    public async Task ConnectAsync(string livekitUrl, string livekitToken, string roomCode, CancellationToken ct)
    {
        if (_core == null)
        {
            throw new InvalidOperationException("LiveKit 桥尚未初始化");
        }

        _lastMicError = string.Empty;
        var tcs = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        _connectTcs = tcs;
        Post(new { cmd = "connect", url = livekitUrl, token = livekitToken, room = roomCode });

        var completed = await Task.WhenAny(tcs.Task, Task.Delay(TimeSpan.FromSeconds(20), ct));
        if (completed != tcs.Task)
        {
            _connectTcs = null;
            throw new TimeoutException("LiveKit 连接超时");
        }

        if (!await tcs.Task)
        {
            throw new InvalidOperationException(string.IsNullOrEmpty(_lastMicError) ? "LiveKit 连接失败" : _lastMicError);
        }
    }

    public Task DisconnectAsync()
    {
        IsConnected = false;
        MicrophoneEnabled = false;
        Post(new { cmd = "disconnect" });
        return Task.CompletedTask;
    }

    public async Task SetMicrophoneEnabledAsync(bool enabled)
    {
        if (_core == null)
        {
            throw new InvalidOperationException("LiveKit 桥尚未初始化");
        }

        var tcs = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        _micTcs = tcs;
        Post(new { cmd = "mic", enabled });
        var completed = await Task.WhenAny(tcs.Task, Task.Delay(TimeSpan.FromSeconds(15)));
        if (completed != tcs.Task)
        {
            _micTcs = null;
            throw new TimeoutException("切换麦克风超时");
        }
        if (!await tcs.Task)
        {
            throw new InvalidOperationException(string.IsNullOrEmpty(_lastMicError) ? "切换麦克风失败" : _lastMicError);
        }
    }

    public async Task SetParticipantVolumeAsync(string identity, double volume)
    {
        if (_core == null)
        {
            throw new InvalidOperationException("LiveKit 桥尚未初始化");
        }

        var clamped = Math.Max(0, Math.Min(2, volume));
        WatchPartyDiagnostics.Log($"set remote volume identity={identity} volume={clamped}");
        var tcs = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        _volumeTcs = tcs;
        Post(new { cmd = "volume", identity, volume = clamped });
        await Task.WhenAny(tcs.Task, Task.Delay(TimeSpan.FromSeconds(5)));
        _volumeTcs = null;
    }

    private void OnPermissionRequested(CoreWebView2 sender, CoreWebView2PermissionRequestedEventArgs args)
    {
        WatchPartyDiagnostics.Log($"permission requested kind={args.PermissionKind} uri={args.Uri}");
        if (args.PermissionKind == CoreWebView2PermissionKind.Microphone)
        {
            args.State = CoreWebView2PermissionState.Allow;
            args.Handled = true;
            WatchPartyDiagnostics.Log("microphone permission allowed");
        }
    }

    private void OnWebMessageReceived(CoreWebView2 sender, CoreWebView2WebMessageReceivedEventArgs args)
    {
        try
        {
            using var document = JsonDocument.Parse(args.WebMessageAsJson);
            var root = document.RootElement;
            var type = root.TryGetProperty("type", out var typeElement) ? typeElement.GetString() : null;
            switch (type)
            {
                case "ready":
                    WatchPartyDiagnostics.Log("bridge ready");
                    _ready.TrySetResult(true);
                    break;

                case "log":
                    WatchPartyDiagnostics.Log("[bridge] " + (root.TryGetProperty("message", out var logElement) ? logElement.GetString() : null));
                    break;

                case "connected":
                    IsConnected = true;
                    _connectTcs?.TrySetResult(true);
                    _connectTcs = null;
                    break;

                case "error":
                    var message = root.TryGetProperty("message", out var messageElement) ? messageElement.GetString() : null;
                    message ??= "LiveKit 错误";
                    _lastMicError = message;
                    _connectTcs?.TrySetResult(false);
                    _connectTcs = null;
                    _micTcs?.TrySetResult(false);
                    _micTcs = null;
                    ErrorOccurred?.Invoke(this, message);
                    break;

                case "data":
                    if (root.TryGetProperty("payload", out var payloadElement) && payloadElement.ValueKind == JsonValueKind.String)
                    {
                        var text = payloadElement.GetString();
                        if (!string.IsNullOrEmpty(text))
                        {
                            var envelope = Envelope.FromJson(JsonDocument.Parse(text).RootElement);
                            DataReceived?.Invoke(this, envelope);
                        }
                    }
                    break;

                case "speakers":
                    var identities = new List<string>();
                    if (root.TryGetProperty("identities", out var speakersElement) && speakersElement.ValueKind == JsonValueKind.Array)
                    {
                        foreach (var item in speakersElement.EnumerateArray())
                        {
                            var identity = item.GetString();
                            if (!string.IsNullOrEmpty(identity))
                            {
                                identities.Add(identity!);
                            }
                        }
                    }
                    ActiveSpeakersChanged?.Invoke(this, identities);
                    break;

                case "mic":
                    if (root.TryGetProperty("enabled", out var enabledElement))
                    {
                        MicrophoneEnabled = enabledElement.ValueKind == JsonValueKind.True;
                    }
                    _micTcs?.TrySetResult(true);
                    _micTcs = null;
                    break;

                case "volume":
                    WatchPartyDiagnostics.Log("[bridge] volume ack");
                    _volumeTcs?.TrySetResult(true);
                    _volumeTcs = null;
                    break;

                case "disconnected":
                    IsConnected = false;
                    MicrophoneEnabled = false;
                    Disconnected?.Invoke(this, "语音与实时事件连接已断开");
                    break;
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine("[WatchParty] 处理 WebView2 消息失败: " + ex.Message);
        }
    }

    private void Post(object message)
    {
        var core = _core;
        if (core == null)
        {
            return;
        }

        var json = JsonSerializer.Serialize(message);
        var dispatcher = _dispatcher;
        if (dispatcher != null && !dispatcher.HasThreadAccess)
        {
            // 从后台线程调用（如会话里的 ConfigureAwait(false) 续体）：切回 UI 线程再发消息。
            dispatcher.TryEnqueue(() =>
            {
                try
                {
                    core.PostWebMessageAsJson(json);
                }
                catch (Exception ex)
                {
                    System.Diagnostics.Debug.WriteLine("[WatchParty] Post 失败: " + ex.Message);
                }
            });
            return;
        }

        core.PostWebMessageAsJson(json);
    }

    public async ValueTask DisposeAsync()
    {
        if (_disposed)
        {
            return;
        }

        _disposed = true;
        try
        {
            if (_core != null)
            {
                _core.WebMessageReceived -= OnWebMessageReceived;
                _core.PermissionRequested -= OnPermissionRequested;
            }

            await DisconnectAsync();
            _webView.CoreWebView2?.Stop();
        }
        catch
        {
            // 释放失败忽略。
        }
    }
}

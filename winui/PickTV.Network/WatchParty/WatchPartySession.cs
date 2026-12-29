using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Network.WatchParty;

/// <summary>
/// 一起看会话：HTTP 控制 + LiveKit 实时事件/语音（可为空，退化为轮询）。
/// 行为对齐桌面端 desktop/lib/watchparty/session.dart。
/// </summary>
public sealed class WatchPartySession : IAsyncDisposable
{
    private readonly WatchPartyApiClient _api;
    private IWatchPartyRealtime? _realtime;
    private readonly PlaybackCoordinator _coordinator = new();
    private readonly List<ChatMessage> _messages = new();
    private readonly HashSet<string> _messageIds = new();
    private readonly object _sync = new();

    private Timer? _heartbeat;
    private Timer? _refresh;
    private bool _disposed;

    public WatchPartySession(WatchPartyApiClient api, IWatchPartyRealtime? realtime = null)
    {
        _api = api;
        _realtime = realtime;
        if (_realtime != null)
        {
            _realtime.DataReceived += OnDataReceived;
            _realtime.ActiveSpeakersChanged += OnActiveSpeakersChanged;
            _realtime.Disconnected += OnRealtimeDisconnected;
        }
    }

    public event EventHandler? StateChanged;

    /// <summary>只对「他人」的聊天消息触发，用于弹幕式浮层提示。</summary>
    public event EventHandler<ChatMessage>? ChatPopup;

    public event EventHandler<string>? ErrorChanged;

    public SessionResponse? Credentials { get; private set; }

    public RoomSnapshot? Snapshot { get; private set; }

    public string? Error { get; private set; }

    public bool Connecting { get; private set; }

    public long ServerOffsetMs { get; private set; }

    public IReadOnlyList<string> ActiveSpeakers { get; private set; } = Array.Empty<string>();

    public bool Joined => Credentials != null;

    public string ParticipantId => Credentials?.ParticipantId ?? string.Empty;

    public bool IsHost => Snapshot != null && Snapshot.Room.HostId == ParticipantId;

    public bool IsActiveController => Snapshot != null && Snapshot.Room.ControllerId == ParticipantId;

    public bool CanControl => IsHost || (Snapshot?.Participants.Any(item => item.Id == ParticipantId && item.CanControl) ?? false);

    public bool MicrophoneEnabled => _realtime?.MicrophoneEnabled ?? false;

    public long ServerNow => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + ServerOffsetMs;

    public IReadOnlyList<ChatMessage> Messages
    {
        get
        {
            lock (_sync)
            {
                return _messages.ToList();
            }
        }
    }

    public PlaybackCorrection Correct(PlaybackState state, long localPositionMs, bool correcting = false) =>
        _coordinator.Correction(state, localPositionMs, ServerNow, correcting);

    public async Task ConnectAsync(SessionResponse response, CancellationToken ct = default)
    {
        Connecting = true;
        Error = null;

        Credentials = response;
        ReplaceSnapshot(response.Snapshot);
        NotifyState();

        try
        {
            await CalibrateTimeAsync(ct).ConfigureAwait(false);
        }
        catch
        {
            ServerOffsetMs = 0;
        }

        // 关键：心跳与轮询必须先启动，且不能依赖实时通道。
        // 之前实时通道抛异常会让整个 ConnectAsync 失败，导致轮询定时器永远没建起来，
        // 表现为「加入了房间但进度一直停在加入那一刻、始终暂停」。
        // 轮询间隔取 5 秒：实时通道正常时它只是兜底，异常时也能在几秒内跟上房主进度。
        _heartbeat = new Timer(_ => _ = HeartbeatAsync(), null, TimeSpan.FromSeconds(15), TimeSpan.FromSeconds(15));
        _refresh = new Timer(_ => _ = RefreshSnapshotAsync(), null, TimeSpan.FromSeconds(5), TimeSpan.FromSeconds(5));

        Connecting = false;
        NotifyState();

        // LiveKit 在后台连接：失败只影响低延迟与语音，进度同步已由上面的轮询保证。
        if (_realtime != null && !string.IsNullOrEmpty(response.LivekitUrl) && !string.IsNullOrEmpty(response.LivekitToken))
        {
            _ = ConnectRealtimeAsync(response, ct);
        }
    }

    private async Task ConnectRealtimeAsync(SessionResponse response, CancellationToken ct)
    {
        var realtime = _realtime;
        if (realtime == null)
        {
            return;
        }

        try
        {
            await realtime.ConnectAsync(response.LivekitUrl, response.LivekitToken, response.RoomCode, ct).ConfigureAwait(false);
            NotifyState();
        }
        catch (Exception ex)
        {
            Error = "实时通道连接失败（仅影响低延迟与语音，进度仍会轮询同步）：" + ex.Message;
            ErrorChanged?.Invoke(this, Error);
        }
    }

    /// <summary>
    /// 热插拔实时通道：播放页切换会用新的 WebView2 桥，旧桥随页面销毁。
    /// 房间会话本身保留，换上新桥后自动重连，失败也有 HTTP 轮询兜底。
    /// </summary>
    public void SetRealtime(IWatchPartyRealtime? realtime)
    {
        if (ReferenceEquals(_realtime, realtime))
        {
            return;
        }

        if (_realtime != null)
        {
            _realtime.DataReceived -= OnDataReceived;
            _realtime.ActiveSpeakersChanged -= OnActiveSpeakersChanged;
            _realtime.Disconnected -= OnRealtimeDisconnected;
        }

        _realtime = realtime;

        if (_realtime != null)
        {
            _realtime.DataReceived += OnDataReceived;
            _realtime.ActiveSpeakersChanged += OnActiveSpeakersChanged;
            _realtime.Disconnected += OnRealtimeDisconnected;
        }

        var session = Credentials;
        if (session != null && _realtime != null && !string.IsNullOrEmpty(session.LivekitUrl))
        {
            _ = ConnectRealtimeAsync(session, CancellationToken.None);
        }
    }

    private async Task CalibrateTimeAsync(CancellationToken ct)
    {
        try
        {
            var started = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var remote = await _api.ServerTimeAsync(ct).ConfigureAwait(false);
            var ended = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            ServerOffsetMs = remote - ((started + ended) / 2);
        }
        catch
        {
            ServerOffsetMs = 0;
        }
    }

    private void OnDataReceived(object? sender, Envelope envelope)
    {
        if (Credentials == null || envelope.Version != 1 || envelope.RoomId != Credentials.RoomCode)
        {
            WatchPartyDiagnostics.Log($"envelope ignored type={envelope.Type} v={envelope.Version} room={envelope.RoomId} expected={Credentials?.RoomCode}");
            return;
        }

        if (envelope.Type is "PLAY" or "PAUSE" or "SEEK" or "SET_SPEED" or "LOAD" or "CHANGE_EPISODE" or "SNAPSHOT")
        {
            var media = JsonRead.Map(envelope.Payload, "media");
            WatchPartyDiagnostics.Log(
                $"envelope {envelope.Type} seq={envelope.Sequence} epoch={envelope.MediaEpoch} " +
                $"site={JsonRead.String(media, "siteKey")} vod={JsonRead.String(media, "vodId")} " +
                $"ep={JsonRead.String(media, "episodeName")} idx={JsonRead.Int(media, "episodeIndex")}");
        }

        switch (envelope.Type)
        {
            case "CHAT":
                var message = ChatMessage.FromJson(envelope.Payload);
                bool added;
                lock (_sync)
                {
                    added = _messageIds.Add(message.Id);
                    if (added)
                    {
                        _messages.Add(message);
                    }
                }

                if (added)
                {
                    if (message.ParticipantId != ParticipantId)
                    {
                        ChatPopup?.Invoke(this, message);
                    }

                    NotifyState();
                }

                break;

            case "PLAY":
            case "PAUSE":
            case "SEEK":
            case "SET_SPEED":
            case "LOAD":
            case "CHANGE_EPISODE":
            case "SNAPSHOT":
                ApplyPlayback(envelope);
                break;

            case "SOURCE_BUNDLE":
                // 房主换片时会先更新订阅源再发 LOAD；这里必须同步应用 payload，
                // 否则紧接着的 LOAD 会拿着旧 sourceBundle 去解析，找不到新片所在站点。
                ApplySourceBundle(envelope.Payload);
                break;

            case "PARTICIPANTS":
            case "AUTHORITY":
                _ = RefreshSnapshotAsync();
                break;

            case "ROOM_CLOSED":
                var reason = envelope.Payload.ValueKind == System.Text.Json.JsonValueKind.Object
                    ? JsonRead.String(envelope.Payload, "reason")
                    : string.Empty;
                Error = reason == "playback_idle" ? "房间已连续 30 分钟未播放，已自动关闭" : "房间已关闭";
                ErrorChanged?.Invoke(this, Error);
                _ = DisconnectAsync(sendLeave: false, preserveError: true);
                break;
        }
    }

    private void ApplySourceBundle(System.Text.Json.JsonElement payload)
    {
        var current = Snapshot;
        if (current == null)
        {
            return;
        }

        var bundle = SourceBundle.FromJson(payload);
        current.Room.SourceBundle = bundle.IsEmpty ? null : bundle;
        NotifyState();
    }

    private void ApplyPlayback(Envelope envelope)
    {
        var current = Snapshot;
        if (current == null || envelope.Sequence < current.Room.Sequence)
        {
            return;
        }

        var playback = PlaybackState.FromJson(envelope.Payload);
        current.Room.ControllerId = string.IsNullOrEmpty(envelope.SenderId) ? current.Room.ControllerId : envelope.SenderId;
        current.Room.Sequence = envelope.Sequence;
        current.Room.MediaEpoch = envelope.MediaEpoch;
        current.Room.Playback = playback;
        current.Messages = Messages.ToList();
        NotifyState();
    }

    private void OnActiveSpeakersChanged(object? sender, IReadOnlyList<string> identities)
    {
        // 语音活跃度事件可能很频繁；内容没变就不要触发一次整面板刷新（避免成员区闪烁）。
        if (ActiveSpeakers.SequenceEqual(identities))
        {
            return;
        }

        ActiveSpeakers = identities;
        NotifyState();
    }

    private void OnRealtimeDisconnected(object? sender, string message)
    {
        Error = message;
        ErrorChanged?.Invoke(this, message);
        _ = DisconnectAsync(sendLeave: false, preserveError: true);
    }

    private void ReplaceSnapshot(RoomSnapshot value)
    {
        Snapshot = value;
        lock (_sync)
        {
            foreach (var message in value.Messages)
            {
                if (_messageIds.Add(message.Id))
                {
                    _messages.Add(message);
                }
            }
        }
    }

    public async Task RefreshSnapshotAsync()
    {
        var session = Credentials;
        if (session == null)
        {
            return;
        }

        try
        {
            var snapshot = await _api.SnapshotAsync(session.RoomCode, session.SessionToken).ConfigureAwait(false);
            ReplaceSnapshot(snapshot);
            NotifyState();
        }
        catch (WatchPartyException ex)
        {
            if (ex.StatusCode == 401)
            {
                Error = "房间会话已过期，请重新加入";
                ErrorChanged?.Invoke(this, Error);
            }

            NotifyState();
        }
        catch
        {
            // 轮询失败静默，下一轮重试。
        }
    }

    private async Task HeartbeatAsync()
    {
        var session = Credentials;
        if (session == null)
        {
            return;
        }

        try
        {
            await _api.HeartbeatAsync(session.RoomCode, session.SessionToken).ConfigureAwait(false);
        }
        catch
        {
            // 心跳失败不影响本机播放。
        }
    }

    public async Task<Envelope> SendPlaybackAsync(string type, PlaybackState state, bool periodic = false)
    {
        var session = Credentials;
        if (session == null)
        {
            throw new InvalidOperationException("尚未加入房间");
        }

        if (periodic && !IsActiveController)
        {
            throw new InvalidOperationException("只有当前同步设备可以发送进度快照");
        }

        if (!periodic && !CanControl)
        {
            throw new InvalidOperationException("没有播放控制权限");
        }

        try
        {
            var result = await _api.PlaybackAsync(session.RoomCode, session.SessionToken, type, state, periodic).ConfigureAwait(false);
            if (!periodic)
            {
                await RefreshSnapshotAsync().ConfigureAwait(false);
            }

            return result;
        }
        catch (WatchPartyException ex)
        {
            if (ex.StatusCode == 403)
            {
                await RefreshSnapshotAsync().ConfigureAwait(false);
            }

            throw;
        }
    }

    public async Task SendChatAsync(string text)
    {
        var session = Credentials;
        var value = (text ?? string.Empty).Trim();
        if (session == null)
        {
            throw new InvalidOperationException("尚未加入房间");
        }

        if (value.Length == 0 || value.Length > 500)
        {
            throw new FormatException("消息须为 1 到 500 字");
        }

        var message = await _api.ChatAsync(session.RoomCode, session.SessionToken, value).ConfigureAwait(false);
        lock (_sync)
        {
            if (_messageIds.Add(message.Id))
            {
                _messages.Add(message);
            }
        }

        NotifyState();
    }

    public Task RequestPlaybackControlAsync()
    {
        var session = Credentials ?? throw new InvalidOperationException("尚未加入房间");
        return _api.RequestControlAsync(session.RoomCode, session.SessionToken);
    }

    public async Task GrantPlaybackControlAsync(string participantId, bool grant)
    {
        var session = Credentials ?? throw new InvalidOperationException("尚未加入房间");
        if (!IsHost)
        {
            throw new InvalidOperationException("只有房主可以修改控制权限");
        }

        await _api.GrantControlAsync(session.RoomCode, session.SessionToken, participantId, grant).ConfigureAwait(false);
        await RefreshSnapshotAsync().ConfigureAwait(false);
    }

    public async Task ReclaimActiveControllerAsync()
    {
        var session = Credentials ?? throw new InvalidOperationException("尚未加入房间");
        if (!IsHost)
        {
            throw new InvalidOperationException("只有房主可以收回同步");
        }

        await _api.ActivateControllerAsync(session.RoomCode, session.SessionToken, ParticipantId).ConfigureAwait(false);
        await RefreshSnapshotAsync().ConfigureAwait(false);
    }

    public async Task ModerateParticipantAsync(string action, string? participantId = null)
    {
        var session = Credentials ?? throw new InvalidOperationException("尚未加入房间");
        if (!IsHost)
        {
            throw new InvalidOperationException("只有房主可以管理成员");
        }

        await _api.ModerateAsync(session.RoomCode, session.SessionToken, action, participantId).ConfigureAwait(false);
        await RefreshSnapshotAsync().ConfigureAwait(false);
    }

    public async Task CloseRoomAsync()
    {
        var session = Credentials ?? throw new InvalidOperationException("尚未加入房间");
        if (!IsHost)
        {
            throw new InvalidOperationException("只有房主可以结束房间");
        }

        await _api.CloseRoomAsync(session.RoomCode, session.SessionToken).ConfigureAwait(false);
        await DisconnectAsync(sendLeave: false).ConfigureAwait(false);
    }

    public async Task SetMicrophoneEnabledAsync(bool enabled)
    {
        if (_realtime == null)
        {
            throw new InvalidOperationException("语音尚未连接");
        }

        await _realtime.SetMicrophoneEnabledAsync(enabled).ConfigureAwait(false);
        NotifyState();
    }

    /// <summary>调整某个远端成员在本机混音里的音量（0.0-2.0）。</summary>
    public async Task SetParticipantVolumeAsync(string identity, double volume)
    {
        if (_realtime == null)
        {
            return;
        }

        await _realtime.SetParticipantVolumeAsync(identity, Math.Max(0, Math.Min(2, volume))).ConfigureAwait(false);
    }

    public async Task DisconnectAsync(bool sendLeave = true, bool preserveError = false)
    {
        _heartbeat?.Dispose();
        _refresh?.Dispose();
        _heartbeat = null;
        _refresh = null;

        var session = Credentials;
        if (sendLeave && session != null)
        {
            try
            {
                await _api.LeaveAsync(session.RoomCode, session.SessionToken).ConfigureAwait(false);
            }
            catch
            {
                // 离开失败忽略。
            }
        }

        if (_realtime != null)
        {
            try
            {
                await _realtime.DisconnectAsync().ConfigureAwait(false);
            }
            catch
            {
                // 断开失败忽略。
            }
        }

        Credentials = null;
        Snapshot = null;
        ActiveSpeakers = Array.Empty<string>();
        lock (_sync)
        {
            _messages.Clear();
            _messageIds.Clear();
        }

        if (!preserveError)
        {
            Error = null;
        }

        NotifyState();
    }

    private void NotifyState() => StateChanged?.Invoke(this, EventArgs.Empty);

    public async ValueTask DisposeAsync()
    {
        if (_disposed)
        {
            return;
        }

        _disposed = true;
        if (_realtime != null)
        {
            _realtime.DataReceived -= OnDataReceived;
            _realtime.ActiveSpeakersChanged -= OnActiveSpeakersChanged;
            _realtime.Disconnected -= OnRealtimeDisconnected;
        }

        await DisconnectAsync(sendLeave: true).ConfigureAwait(false);
        if (_realtime != null)
        {
            await _realtime.DisposeAsync().ConfigureAwait(false);
        }
    }
}

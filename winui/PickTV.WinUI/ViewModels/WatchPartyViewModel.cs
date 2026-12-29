using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.Linq;
using System.Threading.Tasks;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Microsoft.UI.Dispatching;
using PickTV.Core.Services;
using PickTV.Network.WatchParty;
using PickTV.WinUI.Services;
using Windows.ApplicationModel.DataTransfer;

namespace PickTV.WinUI.ViewModels;

/// <summary>播放器需要暴露给一起看同步的状态读写。</summary>
public interface IWatchPartyPlayback
{
    long PositionMs { get; }

    long DurationMs { get; }

    bool Playing { get; }

    double Speed { get; }

    void SeekMs(long positionMs);

    void SetPaused(bool paused);

    void SetSpeed(double speed);
}

public partial class WatchPartyParticipantItem : ObservableObject
{
    public string Id { get; init; } = string.Empty;

    [ObservableProperty]
    private string _nickname = string.Empty;

    [ObservableProperty]
    private bool _isHost;

    [ObservableProperty]
    private bool _isController;

    [ObservableProperty]
    private bool _canControl;

    [ObservableProperty]
    private bool _isSelf;

    [ObservableProperty]
    private bool _isActiveSpeaker;

    /// <summary>本地用户是房主且该成员不是自己 → 可授予控制/移出。</summary>
    [ObservableProperty]
    private bool _canModerate;

    /// <summary>该成员在本机混音里的音量（0.0-2.0，1.0 为原声）。</summary>
    [ObservableProperty]
    private double _volume = 1;
}

public sealed class WatchPartyChatItem
{
    public string Nickname { get; init; } = string.Empty;

    public string Text { get; init; } = string.Empty;

    public bool IsSelf { get; init; }

    public string TimeText { get; init; } = string.Empty;
}

/// <summary>
/// 一起看面板的视图模型：创建/加入/离开房间、聊天、成员、控制权、语音开关，
/// 并驱动与播放器的播放同步（对齐桌面端 session.dart + playback_coordinator.dart）。
/// </summary>
public partial class WatchPartyViewModel : ObservableObject
{
    private readonly IConfigService _config;
    private readonly DispatcherQueue _dispatcher;
    private readonly WatchPartyApiClient _api = new();
    private readonly WatchPartyMediaResolver? _resolver;
    private readonly HashSet<string> _renderedMessageIds = new();

    private Func<MediaDescriptor>? _mediaProvider;
    private Func<MediaDescriptor, SourceBundle?, Task>? _mediaLoader;
    private bool _resolvingMedia;
    private string? _lastResolveKey;
    private DateTime _lastResolveAt;

    private LiveKitWebViewRealtime? _realtime;
    private WatchPartySession? _session;
    private IWatchPartyPlayback? _playback;
    private System.Timers.Timer? _syncTimer;
    private bool _realtimeReady;
    private bool _syncing;
    private long _lastSnapshotAt;
    private bool _lastSentPlaying;
    private double _lastSentSpeed = 1;
    private bool _lastObservedPlaying;
    private long _expectedPositionMs;
    private long _expectedAtMs;
    private bool _correctingDrift;
    private string _deviceId = string.Empty;
    private string? _lastSentMediaKey;

    /// <summary>
    /// 本机用户刚做过播放操作、已发出权威指令，等待服务器把控制权切给我们。
    /// 在此期间 SyncTick 不能用远端快照回滚本机播放（否则「授予控制权后拖进度/暂停仍被拉回」）。
    /// </summary>
    private DateTime _suppressRemoteApplyUntil;

    public WatchPartyViewModel(IConfigService config, WatchPartyMediaResolver? resolver = null)
    {
        _config = config;
        _dispatcher = DispatcherQueue.GetForCurrentThread();
        _resolver = resolver;
    }

    /// <summary>播放页挂载当前影片/播放器/片源解析器；离开时解绑但保留房间会话。</summary>
    public void AttachMedia(Func<MediaDescriptor>? provider) => _mediaProvider = provider;

    public void DetachMedia() => _mediaProvider = null;

    public void DetachPlayback() => _playback = null;

    public void DetachMediaLoader() => _mediaLoader = null;

    public void DetachRealtime()
    {
        _realtime = null;
        _realtimeReady = false;
        _session?.SetRealtime(null);
    }

    public ObservableCollection<WatchPartyParticipantItem> Participants { get; } = new();

    public ObservableCollection<WatchPartyChatItem> Messages { get; } = new();

    public string? InviteLink { get; private set; }

    [ObservableProperty]
    private string _server = string.Empty;

    [ObservableProperty]
    private string _nickname = string.Empty;

    /// <summary>建房密钥（服务端 CREATE_KEY）。加入房间不需要，创建房间必填。</summary>
    [ObservableProperty]
    private string _createKey = string.Empty;

    [ObservableProperty]
    private string _roomCodeInput = string.Empty;

    [ObservableProperty]
    private string _statusText = "未加入房间";

    [ObservableProperty]
    private string _errorText = string.Empty;

    [ObservableProperty]
    private bool _isJoined;

    [ObservableProperty]
    private bool _isBusy;

    [ObservableProperty]
    private bool _isHost;

    [ObservableProperty]
    private bool _isActiveController;

    [ObservableProperty]
    private bool _canControl;

    [ObservableProperty]
    private string _roleText = string.Empty;

    [ObservableProperty]
    private string _roomCode = string.Empty;

    [ObservableProperty]
    private string _chatInput = string.Empty;

    [ObservableProperty]
    private bool _microphoneEnabled;

    [ObservableProperty]
    private bool _canToggleMic;

    [ObservableProperty]
    private bool _isPanelOpen;

    /// <summary>创建房间时是否把自己的订阅源地址共享给同房间成员。</summary>
    [ObservableProperty]
    private bool _shareSources = true;

    public bool IsNotJoined => !IsJoined;

    partial void OnIsJoinedChanged(bool value) => OnPropertyChanged(nameof(IsNotJoined));

    public async Task InitializeAsync()
    {
        Server = await _config.GetAsync("WatchParty.Server", string.Empty) ?? string.Empty;
        Nickname = await _config.GetAsync("WatchParty.Nickname", string.Empty) ?? string.Empty;
        CreateKey = await _config.GetAsync("WatchParty.CreateKey", string.Empty) ?? string.Empty;
        if (string.IsNullOrWhiteSpace(Nickname))
        {
            Nickname = Environment.MachineName;
        }

        _deviceId = await _config.GetAsync("WatchParty.DeviceId", string.Empty) ?? string.Empty;
        if (_deviceId.Length < 8)
        {
            _deviceId = Guid.NewGuid().ToString();
            await _config.SetAsync("WatchParty.DeviceId", _deviceId);
        }
    }

    /// <summary>由播放页注入 LiveKit 桥（WebView2）。在 UI 线程调用。</summary>
    public void AttachRealtime(LiveKitWebViewRealtime realtime)
    {
        _realtime = realtime;
        _realtime.ErrorOccurred += (_, message) => _dispatcher.TryEnqueue(() => ErrorText = message);
        _realtimeReady = false;
        _ = InitializeRealtimeAsync(realtime);
    }

    /// <summary>初始化新桥；若房间会话仍在（换片重建播放页），热插拔给它并重连实时通道。</summary>
    private async Task InitializeRealtimeAsync(LiveKitWebViewRealtime realtime)
    {
        try
        {
            await realtime.InitializeAsync();
            _realtimeReady = true;
        }
        catch (Exception ex)
        {
            _dispatcher.TryEnqueue(() => ErrorText = "实时/语音通道初始化失败（仅影响低延迟与语音）：" + ex.Message);
            return;
        }

        var session = _session;
        if (session != null && session.Joined)
        {
            session.SetRealtime(realtime);
        }
    }

    public void AttachPlayback(IWatchPartyPlayback playback)
    {
        _playback = playback;
        StartSyncTimer();
    }

    /// <summary>播放页注入「解析房主片源并就地切换播放」的回调。</summary>
    public void AttachMediaLoader(Func<MediaDescriptor, SourceBundle?, Task> loader) => _mediaLoader = loader;

    private string DeviceId => _deviceId;

    private MediaDescriptor BuildMedia() => _mediaProvider?.Invoke() ?? new MediaDescriptor();

    /// <summary>
    /// 房间媒体的稳定标识，用于判断是否已经切换过。
    /// 集名非空时以集名为准、忽略 episodeIndex：安卓端的 episodeIndex 是列表适配器位置，
    /// 可能来回漂移（名字始终是第01集、index 却在变），把它算进 key 会导致每秒重复解析切集。
    /// </summary>
    private static string MediaKey(MediaDescriptor media)
    {
        var episode = string.IsNullOrWhiteSpace(media.EpisodeName)
            ? "#" + media.EpisodeIndex
            : media.EpisodeName.Trim();
        return $"{media.SiteKey}|{media.VodId}|{media.Flag}|{episode}";
    }

    private PlaybackState BuildPlayback()
    {
        var playback = new PlaybackState { Media = BuildMedia() };
        if (_playback != null)
        {
            playback.PositionMs = _playback.PositionMs;
            playback.DurationMs = _playback.DurationMs;
            playback.Playing = _playback.Playing;
            playback.Speed = _playback.Speed;
        }

        playback.UpdatedAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        return playback;
    }

    [RelayCommand]
    private async Task CreateRoomAsync()
    {
        await ExecuteAsync(async () =>
        {
            await EnsureServerAsync();
            if (string.IsNullOrWhiteSpace(CreateKey))
            {
                throw new InvalidOperationException("创建房间需要建房密钥（服务端 CREATE_KEY），请在 设置 → 一起看 或面板下方填写");
            }

            var media = BuildMedia();
            var bundle = ShareSources && _resolver != null ? await _resolver.BuildBundleAsync(media) : null;
            var response = await _api.CreateRoomAsync(Nickname.Trim(), DeviceId, CreateKey.Trim(), media, BuildPlayback(), sourceBundle: bundle);
            await ConnectAsync(response);
            StatusText = "已创建房间 " + response.RoomCode;
        });
    }

    [RelayCommand]
    private async Task JoinRoomAsync()
    {
        await ExecuteAsync(async () =>
        {
            await EnsureServerAsync();
            var response = await _api.JoinRoomAsync(RoomCodeInput, Nickname.Trim(), DeviceId);
            await ConnectAsync(response);
            StatusText = "已加入房间 " + response.RoomCode;
        });
    }

    /// <summary>从 picktv://party 邀请链接加入。</summary>
    public async Task JoinFromInviteAsync(PartyInvite invite)
    {
        await ExecuteAsync(async () =>
        {
            Server = invite.Server;
            RoomCodeInput = invite.RoomCode;
            await _config.SetAsync("WatchParty.Server", invite.Server);
            _api.SetServer(invite.Server);
            var response = await _api.JoinRoomAsync(invite.RoomCode, Nickname.Trim(), DeviceId);
            await ConnectAsync(response);
            StatusText = "已加入房间 " + response.RoomCode;
        });
    }

    private async Task EnsureServerAsync()
    {
        if (string.IsNullOrWhiteSpace(Server))
        {
            throw new InvalidOperationException("请先填写一起看服务器地址（设置 → 一起看）");
        }

        _api.SetServer(Server.Trim());
        // 依次 await，避免多个并发写用旧快照互相覆盖（曾导致服务器地址被昵称写入清掉）。
        await _config.SetAsync("WatchParty.Server", Server.Trim());
        await _config.SetAsync("WatchParty.Nickname", Nickname.Trim());
        await _config.SetAsync("WatchParty.CreateKey", CreateKey.Trim());
    }

    private async Task ConnectAsync(SessionResponse response)
    {
        if (_realtime != null && !_realtimeReady)
        {
            try
            {
                await _realtime.InitializeAsync();
                _realtimeReady = true;
            }
            catch (Exception ex)
            {
                // 语音/实时通道初始化失败不影响加入房间与进度同步（HTTP 轮询兜底）。
                ErrorText = "实时/语音通道初始化失败（仅影响低延迟与语音）：" + ex.Message;
                _realtime = null;
            }
        }

        _suppressRemoteApplyUntil = default;
        _correctingDrift = false;
        _session = new WatchPartySession(_api, _realtime);
        _session.StateChanged += (_, _) => _dispatcher.TryEnqueue(RefreshFromSession);
        _session.ChatPopup += (_, message) => _dispatcher.TryEnqueue(() => AddMessage(message, popup: true));
        _session.ErrorChanged += (_, message) => _dispatcher.TryEnqueue(() => ErrorText = message);
        await _session.ConnectAsync(response);
        RoomCode = response.RoomCode;
        RefreshFromSession();
    }

    [RelayCommand]
    private async Task LeaveRoomAsync()
    {
        await ExecuteAsync(async () =>
        {
            if (_session != null)
            {
                await _session.DisconnectAsync();
                await _session.DisposeAsync();
                _session = null;
            }

            _suppressRemoteApplyUntil = default;
            _correctingDrift = false;
            _lastSentMediaKey = null;
            Participants.Clear();
            Messages.Clear();
            _renderedMessageIds.Clear();
            RoomCode = string.Empty;
            InviteLink = null;
            StatusText = "未加入房间";
            RefreshFromSession();
        });
    }

    [RelayCommand]
    private async Task SendChatAsync()
    {
        var text = ChatInput;
        if (_session == null || string.IsNullOrWhiteSpace(text))
        {
            return;
        }

        ChatInput = string.Empty;
        await ExecuteAsync(async () => await _session.SendChatAsync(text));
    }

    [RelayCommand]
    private async Task ToggleMicAsync()
    {
        if (_session == null)
        {
            return;
        }

        await ExecuteAsync(async () => await _session.SetMicrophoneEnabledAsync(!_session.MicrophoneEnabled));
    }

    [RelayCommand]
    private async Task RequestControlAsync()
    {
        if (_session == null)
        {
            return;
        }

        await ExecuteAsync(async () => await _session.RequestPlaybackControlAsync());
    }

    [RelayCommand]
    private async Task ReclaimControlAsync()
    {
        if (_session == null)
        {
            return;
        }

        await ExecuteAsync(async () => await _session.ReclaimActiveControllerAsync());
    }

    [RelayCommand]
    private async Task CloseRoomAsync()
    {
        if (_session == null)
        {
            return;
        }

        await ExecuteAsync(async () => await _session.CloseRoomAsync());
        await LeaveRoomAsync();
    }

    /// <summary>调整某成员音量（对齐安卓：点击成员名字弹出滑杆，0-200%）。</summary>
    public async Task SetParticipantVolumeAsync(WatchPartyParticipantItem? item, double volume)
    {
        if (item == null || item.IsSelf)
        {
            return;
        }

        var clamped = Math.Max(0, Math.Min(2, volume));
        item.Volume = clamped;
        try
        {
            if (_session != null)
            {
                await _session.SetParticipantVolumeAsync(item.Id, clamped);
            }
        }
        catch (Exception ex)
        {
            ErrorText = "设置对方音量失败：" + ex.Message;
        }
    }

    [RelayCommand]
    private async Task ToggleParticipantControlAsync(WatchPartyParticipantItem? item)
    {
        if (_session == null || item == null || item.IsSelf)
        {
            return;
        }

        await ExecuteAsync(async () => await _session.GrantPlaybackControlAsync(item.Id, !item.CanControl));
    }

    [RelayCommand]
    private async Task KickParticipantAsync(WatchPartyParticipantItem? item)
    {
        if (_session == null || item == null || item.IsSelf)
        {
            return;
        }

        await ExecuteAsync(async () => await _session.ModerateParticipantAsync("kick", item.Id));
    }

    [RelayCommand]
    private void CopyInvite()
    {
        if (_session?.Credentials == null)
        {
            return;
        }

        InviteLink = $"picktv://party?server={Uri.EscapeDataString(Server.Trim())}&room={_session.Credentials.RoomCode}";
        var package = new DataPackage();
        package.SetText(InviteLink);
        Clipboard.SetContent(package);
        StatusText = "邀请链接已复制";
    }

    private async Task ExecuteAsync(Func<Task> action)
    {
        try
        {
            IsBusy = true;
            ErrorText = string.Empty;
            await action();
        }
        catch (Exception ex)
        {
            ErrorText = ex.Message;
        }
        finally
        {
            IsBusy = false;
            RefreshFromSession();
        }
    }

    private void RefreshFromSession()
    {
        var session = _session;
        if (session == null)
        {
            IsJoined = false;
            IsHost = false;
            IsActiveController = false;
            CanControl = false;
            CanToggleMic = false;
            RoleText = string.Empty;
            return;
        }

        IsJoined = session.Joined;
        IsHost = session.IsHost;
        IsActiveController = session.IsActiveController;
        CanControl = session.CanControl;
        CanToggleMic = session.Joined;
        MicrophoneEnabled = session.MicrophoneEnabled;
        RoomCode = session.Snapshot?.Room.Code ?? RoomCode;
        RoleText = session.IsHost ? "房主" : session.IsActiveController ? "同步设备" : session.CanControl ? "可控制" : "观众";

        var room = session.Snapshot?.Room;
        var speakers = session.ActiveSpeakers;
        var participants = session.Snapshot?.Participants ?? new List<Participant>();

        // 就地合并成员列表：Clear+Add 会让 ListView 整体 Reset，成员区会明显闪烁
        // （轮询/进度快照/语音活跃事件都会触发本方法）。这里按 id 增删改，只更新变化项。
        var existing = new Dictionary<string, WatchPartyParticipantItem>(Participants.Count);
        foreach (var current in Participants)
        {
            existing[current.Id] = current;
        }

        for (var i = Participants.Count - 1; i >= 0; i--)
        {
            var id = Participants[i].Id;
            if (!participants.Any(p => p.Id == id))
            {
                Participants.RemoveAt(i);
                existing.Remove(id);
            }
        }

        foreach (var participant in participants)
        {
            var isHost = room != null && participant.Id == room.HostId;
            var isController = room != null && participant.Id == room.ControllerId;
            var isSelf = participant.Id == session.ParticipantId;
            var isActiveSpeaker = speakers.Contains(participant.Id);
            var canModerate = session.IsHost && !isSelf;

            if (existing.TryGetValue(participant.Id, out var item))
            {
                item.Nickname = participant.Nickname;
                item.IsHost = isHost;
                item.IsController = isController;
                item.CanControl = participant.CanControl;
                item.IsSelf = isSelf;
                item.IsActiveSpeaker = isActiveSpeaker;
                item.CanModerate = canModerate;
            }
            else
            {
                Participants.Add(new WatchPartyParticipantItem
                {
                    Id = participant.Id,
                    Nickname = participant.Nickname,
                    IsHost = isHost,
                    IsController = isController,
                    CanControl = participant.CanControl,
                    IsSelf = isSelf,
                    IsActiveSpeaker = isActiveSpeaker,
                    CanModerate = canModerate,
                });
            }
        }

        foreach (var message in session.Messages)
        {
            if (_renderedMessageIds.Add(message.Id))
            {
                AddMessage(message, popup: false);
            }
        }

        if (string.IsNullOrEmpty(ErrorText))
        {
            StatusText = session.Joined
                ? $"{session.Snapshot?.Participants.Count ?? 0} 人在房间 · {RoleText}"
                : "未加入房间";
        }
    }

    private void AddMessage(ChatMessage message, bool popup)
    {
        if (!_renderedMessageIds.Add(message.Id))
        {
            return;
        }

        Messages.Add(new WatchPartyChatItem
        {
            Nickname = message.Nickname,
            Text = message.Text,
            IsSelf = message.ParticipantId == _session?.ParticipantId,
            TimeText = DateTimeOffset.FromUnixTimeMilliseconds(message.CreatedAt).ToLocalTime().ToString("HH:mm"),
        });

        while (Messages.Count > 200)
        {
            Messages.RemoveAt(0);
        }
    }

    private void StartSyncTimer()
    {
        _syncTimer?.Dispose();
        _syncTimer = new System.Timers.Timer(1000);
        _syncTimer.Elapsed += (_, _) => _dispatcher.TryEnqueue(SyncTick);
        _syncTimer.Start();
    }

    /// <summary>每秒一次：控制者上报进度；观众按远端状态纠正本地播放。</summary>
    private void SyncTick()
    {
        var session = _session;
        var playback = _playback;
        if (_syncing || session == null || playback == null || !session.Joined)
        {
            return;
        }

        _syncing = true;
        try
        {
            if (session.IsActiveController)
            {
                PushPlayback(session, playback);
            }
            else if (DateTime.UtcNow < _suppressRemoteApplyUntil)
            {
                // 本机用户刚操作过（已按可靠指令上报），等服务器把 controllerId 切到本机。
                // 这期间绝不能用旧快照回滚本地播放，否则用户看到的就是「操作被房主拉回」。
            }
            else if (session.Snapshot != null)
            {
                // 房主与本机不是同一集：先解析房主片源并就地切换，再谈进度纠正。
                // 例外：片名/集名完全一致（同内容不同源，常见于本地/网盘文件）时不再强切片源，
                // 直接用本机自己的源同步进度，避免「房间有该站点但本机没有」的无谓失败。
                var remote = session.Snapshot.Room.Playback;
                var local = BuildMedia();

                // 房间所在集才是权威：只要本机不是那一集（例如 mpv 播放列表自己跳到了下一集），
                // 就切回房主的集。SameEpisodeContent 按集号数字比较，忽略两端集名格式差异，
                // 不会因为「第05集/第5集」这种差异而反复切换。
                if (_mediaLoader != null &&
                    remote.Media.VodId.Length > 0 &&
                    !local.SameEpisode(remote.Media) &&
                    !local.SameEpisodeContent(remote.Media))
                {
                    ResolveRoomMediaAsync(remote.Media, session.Snapshot.Room.SourceBundle);
                    return;
                }

                ApplyRemote(session, playback);
            }
        }
        catch
        {
            // 同步失败静默，下一次 tick 重试。
        }
        finally
        {
            _syncing = false;
        }
    }

    /// <summary>
    /// 本机用户主动播放操作（播放/暂停/拖动进度/倍速）时立即按可靠指令上报。
    ///
    /// 对齐安卓 PlaybackActivity：只要 canControl（房主或被授予控制权）就立刻发可靠指令，
    /// 服务器据此把 controllerId 切到本人；只有当前同步设备才发周期 SNAPSHOT。
    /// 之前只认 isActiveController，导致「被授予控制权但还没成为同步设备」的人操作时
    /// 走了 ApplyRemote 分支，被旧快照拉回房主进度。
    /// 没有控制权时立刻把本地播放拉回房间状态（对齐 Android rejectLocalPlaybackControl）。
    /// </summary>
    public void NotifyLocalPlaybackAction(string type)
    {
        var session = _session;
        var playback = _playback;
        if (session == null || playback == null || !session.Joined || string.IsNullOrEmpty(type))
        {
            return;
        }

        if (!session.CanControl)
        {
            // 观众：拒绝本地操作，立即回滚到房间状态（下一次 SyncTick 也会继续纠正）。
            _dispatcher.TryEnqueue(() =>
            {
                var current = _session;
                var player = _playback;
                if (current?.Snapshot != null && player != null)
                {
                    ApplyRemote(current, player);
                }
            });
            return;
        }

        if (_syncing)
        {
            return;
        }

        _syncing = true;
        try
        {
            // 给服务器把 controllerId 切到本机留出时间；期间 SyncTick 绝不能用旧快照回滚。
            _suppressRemoteApplyUntil = DateTime.UtcNow.AddSeconds(3);

            var state = new PlaybackState
            {
                Media = BuildMedia(),
                PositionMs = playback.PositionMs,
                DurationMs = playback.DurationMs,
                Playing = playback.Playing,
                Speed = playback.Speed,
                UpdatedAt = session.ServerNow,
            };

            // 让紧接着的 PushPlayback 不会因为差分又把同一操作重发一遍。
            _lastSentMediaKey = MediaKey(state.Media);
            _lastObservedPlaying = playback.Playing;
            _expectedPositionMs = playback.PositionMs;
            _expectedAtMs = state.UpdatedAt;
            _lastSentPlaying = playback.Playing;
            _lastSentSpeed = playback.Speed;
            _lastSnapshotAt = state.UpdatedAt;

            WatchPartyDiagnostics.Log(
                $"local action {type} pos={playback.PositionMs} playing={playback.Playing} speed={playback.Speed}");
            _ = SendLocalActionAsync(session, type, state);
        }
        catch (Exception ex)
        {
            ErrorText = "同步操作失败：" + ex.Message;
        }
        finally
        {
            _syncing = false;
        }
    }

    private async Task SendLocalActionAsync(WatchPartySession session, string type, PlaybackState state)
    {
        try
        {
            await session.SendPlaybackAsync(type, state).ConfigureAwait(true);
        }
        catch (Exception ex)
        {
            _dispatcher.TryEnqueue(() => ErrorText = "同步操作失败：" + ex.Message);
        }
    }

    private void PushPlayback(WatchPartySession session, IWatchPartyPlayback playback)
    {
        var state = new PlaybackState
        {
            Media = BuildMedia(),
            PositionMs = playback.PositionMs,
            DurationMs = playback.DurationMs,
            Playing = playback.Playing,
            Speed = playback.Speed,
            UpdatedAt = session.ServerNow,
        };

        // 区分「自然播放推进」与「用户拖动进度」：用上次观察值外推期望位置。
        var now = state.UpdatedAt;

        // 房主更换影片/切集：媒体描述变化时立刻广播 LOAD，加入者据此解析并切换片源。
        var mediaKey = MediaKey(state.Media);
        if (_lastSentMediaKey != mediaKey)
        {
            _lastSentMediaKey = mediaKey;
            _lastObservedPlaying = playback.Playing;
            _expectedPositionMs = playback.PositionMs;
            _expectedAtMs = now;
            _lastSentPlaying = playback.Playing;
            _lastSentSpeed = playback.Speed;
            _lastSnapshotAt = now;
            _ = session.SendPlaybackAsync("LOAD", state);
            return;
        }

        var expected = _lastObservedPlaying
            ? _expectedPositionMs + (now - _expectedAtMs)
            : _expectedPositionMs;

        string? type = null;
        if (playback.Playing != _lastSentPlaying)
        {
            type = playback.Playing ? "PLAY" : "PAUSE";
        }
        else if (Math.Abs(playback.Speed - _lastSentSpeed) > 0.01)
        {
            type = "SET_SPEED";
        }
        else if (Math.Abs(playback.PositionMs - expected) > 1500)
        {
            type = "SEEK";
        }

        _lastObservedPlaying = playback.Playing;
        _expectedPositionMs = playback.PositionMs;
        _expectedAtMs = now;
        _lastSentPlaying = playback.Playing;
        _lastSentSpeed = playback.Speed;

        if (type != null)
        {
            _ = session.SendPlaybackAsync(type, state);
            _lastSnapshotAt = now;
            return;
        }

        // 播放中每 3 秒补一次进度快照，暂停时不发（避免不断唤醒）。
        if (playback.Playing && now - _lastSnapshotAt >= 3000)
        {
            _lastSnapshotAt = now;
            _ = session.SendPlaybackAsync("SNAPSHOT", state, periodic: true);
        }
    }

    /// <summary>解析房主片源并切换到对应剧集；同一片源失败后 15 秒内不重复尝试。</summary>
    private async void ResolveRoomMediaAsync(MediaDescriptor media, SourceBundle? bundle)
    {
        if (_mediaLoader == null || _resolvingMedia)
        {
            return;
        }

        var key = MediaKey(media);

        // 两次解析尝试之间至少间隔 3 秒：万一解析后的本地集仍对不上，也不会每秒猛切。
        if (_lastResolveAt != default && (DateTime.UtcNow - _lastResolveAt).TotalSeconds < 3)
        {
            return;
        }

        if (_lastResolveKey == key && (DateTime.UtcNow - _lastResolveAt).TotalSeconds < 15)
        {
            return;
        }

        _resolvingMedia = true;
        _lastResolveKey = key;
        _lastResolveAt = DateTime.UtcNow;
        try
        {
            StatusText = $"正在解析房主片源：{media.VodName} {media.EpisodeName}".Trim();
            WatchPartyDiagnostics.Log($"resolve start media={key} bundleVod={bundle?.VodConfigUrl}");

            Exception? failure = null;
            try
            {
                await _mediaLoader(media, bundle);
            }
            catch (Exception first)
            {
                failure = first;
            }

            // 换片时 sourceBundle 与 LOAD 存在先后差：失败就用最新快照重试一次。
            if (failure != null && _session != null)
            {
                try
                {
                    await _session.RefreshSnapshotAsync();
                    var freshBundle = _session.Snapshot?.Room.SourceBundle;
                    WatchPartyDiagnostics.Log($"resolve retry media={key} freshBundleVod={freshBundle?.VodConfigUrl}");
                    await _mediaLoader(media, freshBundle);
                    failure = null;
                }
                catch (Exception second)
                {
                    failure = second;
                }
            }

            if (failure != null)
            {
                WatchPartyDiagnostics.Log($"resolve failed media={key}: {failure.Message}");
                ErrorText = "本机缺少对应片源：" + failure.Message;
            }
            else
            {
                WatchPartyDiagnostics.Log($"resolve ok media={key}");
                ErrorText = string.Empty;
                StatusText = "已切换到房主片源";
            }
        }
        finally
        {
            _resolvingMedia = false;
        }
    }

    private void ApplyRemote(WatchPartySession session, IWatchPartyPlayback playback)
    {
        var state = session.Snapshot!.Room.Playback;
        var correction = session.Correct(state, playback.PositionMs, _correctingDrift);

        // 与安卓 DriftCorrector 一致：进入纠正后改用更小的退出阈值（滞回），避免停在阈值上来回抖。
        _correctingDrift = correction.Kind != CorrectionKind.None;

        switch (correction.Kind)
        {
            case CorrectionKind.Seek:
                WatchPartyDiagnostics.Log($"apply seek target={correction.PositionMs} local={playback.PositionMs} playing={state.Playing}");
                if (playback.Playing != state.Playing)
                {
                    playback.SetPaused(!state.Playing);
                }

                playback.SeekMs(correction.PositionMs);
                playback.SetSpeed(state.Speed);
                break;

            case CorrectionKind.Rate:
                playback.SetSpeed(correction.Rate);
                break;

            case CorrectionKind.None:
                if (playback.Playing != state.Playing)
                {
                    playback.SetPaused(!state.Playing);
                }

                break;
        }

        // 非倍速纠正时恢复宿主倍速（安卓端同样在纠正结束后恢复）。
        if (correction.Kind != CorrectionKind.Rate && Math.Abs(playback.Speed - state.Speed) > 0.001)
        {
            playback.SetSpeed(state.Speed);
        }
    }

    public async ValueTask DisposeAsync()
    {
        _syncTimer?.Dispose();
        _syncTimer = null;
        if (_session != null)
        {
            await _session.DisposeAsync();
            _session = null;
        }

        if (_realtime != null)
        {
            await _realtime.DisposeAsync();
            _realtime = null;
        }
    }
}

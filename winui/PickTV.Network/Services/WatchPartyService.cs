using System;
using System.Collections.Generic;
using System.Threading.Tasks;

namespace PickTV.Network.Services;

public interface IWatchPartyService
{
    Task<string> CreateRoomAsync(string roomName, string mediaUrl);
    Task JoinRoomAsync(string roomId);
    Task LeaveRoomAsync();
    Task SyncPlaybackAsync(double position);
    Task SendChatMessageAsync(string message);

    event EventHandler<PlaybackSyncEventArgs>? PlaybackSynced;
    event EventHandler<ChatMessageEventArgs>? ChatMessageReceived;
    event EventHandler<ParticipantEventArgs>? ParticipantJoined;
    event EventHandler<ParticipantEventArgs>? ParticipantLeft;

    bool IsConnected { get; }
    string? CurrentRoomId { get; }
    List<Participant> Participants { get; }
}

public class PlaybackSyncEventArgs : EventArgs
{
    public double Position { get; set; }
    public bool IsPlaying { get; set; }
    public string UserId { get; set; } = string.Empty;
}

public class ChatMessageEventArgs : EventArgs
{
    public string UserId { get; set; } = string.Empty;
    public string Username { get; set; } = string.Empty;
    public string Message { get; set; } = string.Empty;
    public DateTime Timestamp { get; set; }
}

public class ParticipantEventArgs : EventArgs
{
    public Participant Participant { get; set; } = new();
}

public class Participant
{
    public string Id { get; set; } = string.Empty;
    public string Username { get; set; } = string.Empty;
    public DateTime JoinedAt { get; set; }
    public bool IsHost { get; set; }
}

public class WatchPartyService : IWatchPartyService
{
    public event EventHandler<PlaybackSyncEventArgs>? PlaybackSynced;
    public event EventHandler<ChatMessageEventArgs>? ChatMessageReceived;
    public event EventHandler<ParticipantEventArgs>? ParticipantJoined;
    public event EventHandler<ParticipantEventArgs>? ParticipantLeft;

    public bool IsConnected { get; private set; }
    public string? CurrentRoomId { get; private set; }
    public List<Participant> Participants { get; } = new();

    public Task<string> CreateRoomAsync(string roomName, string mediaUrl)
    {
        // LiveKit 集成将在此实现
        var roomId = Guid.NewGuid().ToString("N")[..8];
        CurrentRoomId = roomId;
        IsConnected = true;

        return Task.FromResult(roomId);
    }

    public Task JoinRoomAsync(string roomId)
    {
        // LiveKit 连接逻辑
        CurrentRoomId = roomId;
        IsConnected = true;

        return Task.CompletedTask;
    }

    public Task LeaveRoomAsync()
    {
        CurrentRoomId = null;
        IsConnected = false;
        Participants.Clear();

        return Task.CompletedTask;
    }

    public Task SyncPlaybackAsync(double position)
    {
        // 广播播放位置到房间内所有参与者
        return Task.CompletedTask;
    }

    public Task SendChatMessageAsync(string message)
    {
        // 发送聊天消息
        return Task.CompletedTask;
    }

    protected virtual void OnPlaybackSynced(PlaybackSyncEventArgs e)
    {
        PlaybackSynced?.Invoke(this, e);
    }

    protected virtual void OnChatMessageReceived(ChatMessageEventArgs e)
    {
        ChatMessageReceived?.Invoke(this, e);
    }

    protected virtual void OnParticipantJoined(ParticipantEventArgs e)
    {
        ParticipantJoined?.Invoke(this, e);
    }

    protected virtual void OnParticipantLeft(ParticipantEventArgs e)
    {
        ParticipantLeft?.Invoke(this, e);
    }
}

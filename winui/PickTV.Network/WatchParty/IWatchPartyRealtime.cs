using System;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Network.WatchParty;

/// <summary>
/// 一起看的实时通道抽象（LiveKit）。UI 层用 WebView2 + LiveKit JS 实现；
/// 为空时 WatchPartySession 仅靠 HTTP 轮询工作。
/// </summary>
public interface IWatchPartyRealtime : IAsyncDisposable
{
    Task ConnectAsync(string livekitUrl, string livekitToken, string roomCode, CancellationToken ct);

    Task DisconnectAsync();

    Task SetMicrophoneEnabledAsync(bool enabled);

    /// <summary>调整某个远端成员在本机混音里的音量（0.0-2.0，1.0 为原声）。</summary>
    Task SetParticipantVolumeAsync(string identity, double volume);

    bool MicrophoneEnabled { get; }

    bool IsConnected { get; }

    event EventHandler<Envelope>? DataReceived;

    event EventHandler<IReadOnlyList<string>>? ActiveSpeakersChanged;

    event EventHandler<string>? Disconnected;
}

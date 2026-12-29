namespace PickTV.Network.WatchParty;

/// <summary>本机用户在播放器里的主动操作类型（对齐安卓 PlaybackActivity 的播放回调）。</summary>
public enum WatchPartyLocalAction
{
    None,
    Play,
    Pause,
    Seek,
    Speed,
}

/// <summary>
/// 从 mpv 的属性事件里识别「本机用户主动操作」。
///
/// 安卓端通过 ExoPlayer 的 onPlayWhenReadyChanged / onPositionDiscontinuity /
/// onPlaybackParametersChanged 直接拿到用户操作，并用 WatchPartyPlaybackCoordinator
/// 的 500ms 抑制窗口过滤掉「应用远端状态」产生的回响。
///
/// WinUI 的控件是 mpv 自带的 uosc，XAML 拿不到点击事件，只能观察 mpv 属性变化；
/// 因此这里用同样的抑制窗口策略：应用远端纠正时调用 <see cref="Suppress"/>，
/// 窗口期内的事件都视为回响而忽略，其余的变化才当作本机用户操作。</summary>
public sealed class WatchPartyLocalActionDetector
{
    /// <summary>位置跳变超过该阈值才认定为用户拖动进度（与 PlaybackCoordinator 的硬纠正阈值一致）。</summary>
    public const long SeekThresholdMs = 1500;

    /// <summary>应用远端状态后默认的抑制时长，覆盖属性事件到达的延迟。</summary>
    public const long DefaultSuppressMs = 800;

    private long _suppressUntilMs = long.MinValue;
    private bool _hasPosition;
    private long _lastPositionMs;
    private long _lastAtMs;
    private bool _lastPaused;
    private bool _lastPlaying;
    private double _lastSpeed = 1;

    /// <summary>当前是否处于抑制窗口内。</summary>
    public bool IsSuppressed(long nowMs) => nowMs < _suppressUntilMs;

    /// <summary>标记刚把远端状态写进播放器，随后到达的属性事件都当回响处理。</summary>
    public void Suppress(long nowMs, long durationMs = DefaultSuppressMs)
        => _suppressUntilMs = Math.Max(_suppressUntilMs, nowMs + Math.Max(0, durationMs));

    /// <summary>换片/起播后重置位置基线，避免把加载跳变误判成拖动。</summary>
    public void Reset()
    {
        _hasPosition = false;
        _lastPositionMs = 0;
        _lastAtMs = 0;
        _lastPaused = false;
        _lastPlaying = false;
        _lastSpeed = 1;
    }

    /// <summary>暂停状态变化（mpv pause 属性）。</summary>
    public WatchPartyLocalAction OnPauseChanged(bool paused, long nowMs)
    {
        if (paused == _lastPaused)
        {
            return WatchPartyLocalAction.None;
        }

        _lastPaused = paused;

        // 暂停/播放会改变进度推进速率，旧基线不再适用；下一帧重新建立，避免把跨暂停的
        // 时间差误判成拖动。
        _hasPosition = false;

        if (IsSuppressed(nowMs))
        {
            return WatchPartyLocalAction.None;
        }

        return paused ? WatchPartyLocalAction.Pause : WatchPartyLocalAction.Play;
    }

    /// <summary>倍速变化（mpv speed 属性）。</summary>
    public WatchPartyLocalAction OnSpeedChanged(double speed, long nowMs)
    {
        if (!(speed > 0))
        {
            return WatchPartyLocalAction.None;
        }

        var changed = Math.Abs(speed - _lastSpeed) > 0.01;
        _lastSpeed = speed;
        if (!changed)
        {
            return WatchPartyLocalAction.None;
        }

        // 倍速变化同样会改变进度推进速率，重建位置基线。
        _hasPosition = false;
        if (IsSuppressed(nowMs))
        {
            return WatchPartyLocalAction.None;
        }

        return WatchPartyLocalAction.Speed;
    }

    /// <summary>
    /// 位置采样（mpv time-pos）。用上一次采样外推期望位置，只有明显跳变才算拖动进度；
    /// 暂停/倍速本身已由各自事件发布，这里只处理 seek。</summary>
    public WatchPartyLocalAction OnPosition(long positionMs, bool playing, double speed, long nowMs)
    {
        if (!(speed > 0))
        {
            speed = 1;
        }

        if (!_hasPosition)
        {
            _hasPosition = true;
            _lastPositionMs = positionMs;
            _lastAtMs = nowMs;
            _lastPlaying = playing;
            _lastSpeed = speed;
            return WatchPartyLocalAction.None;
        }

        var previousPosition = _lastPositionMs;
        var previousAt = _lastAtMs;
        var previousPlaying = _lastPlaying;
        var previousSpeed = _lastSpeed;

        _lastPositionMs = positionMs;
        _lastAtMs = nowMs;
        _lastPlaying = playing;
        _lastSpeed = speed;

        if (IsSuppressed(nowMs) || Math.Abs(speed - previousSpeed) > 0.01)
        {
            return WatchPartyLocalAction.None;
        }

        var elapsed = nowMs - previousAt;
        if (elapsed <= 0)
        {
            return WatchPartyLocalAction.None;
        }

        // 暂停时进度不推进（暂停中拖动进度同样要能识别）。
        var expected = previousPlaying
            ? previousPosition + (long)(elapsed * previousSpeed)
            : previousPosition;
        return Math.Abs(positionMs - expected) > SeekThresholdMs
            ? WatchPartyLocalAction.Seek
            : WatchPartyLocalAction.None;
    }
}

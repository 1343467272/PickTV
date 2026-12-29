using System;

namespace PickTV.Network.WatchParty;

public enum CorrectionKind
{
    None,
    Rate,
    Seek,
}

public readonly record struct PlaybackCorrection(CorrectionKind Kind, long PositionMs, double Rate);

/// <summary>
/// 播放进度纠偏，精确对齐安卓端 app/.../watchparty/DriftCorrector.java：
/// 200ms 进入、80ms 退出（滞回，避免停在阈值上）、暂停 300ms 直接 seek、
/// 超过 1500ms 直接 seek，其余用 3%-8% 的临时倍速追赶。
/// </summary>
public sealed class PlaybackCoordinator
{
    /// <summary>漂移达到该值才开始纠正；低于它不动本地进度。</summary>
    public const long EnterThresholdMs = 200;

    /// <summary>已在纠正中时，降到该值才停止（滞回，避免收敛在起始阈值上）。</summary>
    public const long ExitThresholdMs = 80;

    /// <summary>超过该值临时倍速追不上，直接 seek。</summary>
    public const long HardSeekThresholdMs = 1500;

    /// <summary>暂停状态无法靠倍速追赶，超过该值直接 seek。</summary>
    public const long PausedSeekThresholdMs = 300;

    /// <summary>最小临时倍速修正（±3%）。</summary>
    public const double MinSpeedStep = 0.03;

    /// <summary>最大临时倍速修正（±8%）。</summary>
    public const double MaxSpeedStep = 0.08;

    public PlaybackCorrection Correction(PlaybackState state, long localPositionMs, long serverNowMs) =>
        Correction(state, localPositionMs, serverNowMs, correcting: false);

    public PlaybackCorrection Correction(PlaybackState state, long localPositionMs, long serverNowMs, bool correcting)
    {
        var target = state.PositionMs;
        if (state.Playing)
        {
            var elapsed = Math.Max(0, serverNowMs - state.UpdatedAt);
            target += (long)(elapsed * state.Speed);
        }

        var drift = target - localPositionMs;
        var absolute = Math.Abs(drift);
        var threshold = state.Playing
            ? (correcting ? ExitThresholdMs : EnterThresholdMs)
            : PausedSeekThresholdMs;
        if (absolute < threshold)
        {
            return new PlaybackCorrection(CorrectionKind.None, target, state.Speed);
        }

        // 暂停中、或差距大到倍速追不上：直接 seek。
        if (!state.Playing || absolute > HardSeekThresholdMs)
        {
            return new PlaybackCorrection(CorrectionKind.Seek, target, state.Speed);
        }

        var step = SpeedStep(absolute);
        var rate = drift > 0 ? state.Speed * (1 + step) : state.Speed * (1 - step);
        return new PlaybackCorrection(CorrectionKind.Rate, target, rate);
    }

    /// <summary>从进入阈值处的 3% 线性放大到 seek 阈值处的 8%。</summary>
    private static double SpeedStep(long absoluteDrift)
    {
        if (absoluteDrift <= EnterThresholdMs)
        {
            return MinSpeedStep;
        }

        var ratio = (double)(absoluteDrift - EnterThresholdMs) / (HardSeekThresholdMs - EnterThresholdMs);
        return MinSpeedStep + (MaxSpeedStep - MinSpeedStep) * Math.Min(1.0, ratio);
    }
}

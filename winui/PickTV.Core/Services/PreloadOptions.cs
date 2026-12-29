namespace PickTV.Core.Services;

/// <summary>
/// Policy knobs for <see cref="PreloadCache"/>. Mirrors the Android <c>PreloadSetting</c> defaults
/// (enabled by default, 2-hour / 120-minute expiry, 20 entries) so both clients behave the same way.
/// </summary>
public sealed class PreloadOptions
{
    public const int DefaultExpireMinutes = 120;
    public const int MinExpireMinutes = 10;
    public const int MaxExpireMinutes = 24 * 60;
    public const int DefaultMaxEntries = 20;
    public const int MinMaxEntries = 2;
    public const int MaxMaxEntries = 200;

    /// <summary>播放进度达到该百分比后，才开始真正缓存下一集的媒体内容。</summary>
    public const int DefaultProgressPercent = 80;
    public const int MinProgressPercent = 10;
    public const int MaxProgressPercent = 99;

    /// <summary>预缓存下一集内容的比例（按总时长/总字节算）。</summary>
    public const int DefaultCachePercent = 10;
    public const int MinCachePercent = 1;
    public const int MaxCachePercent = 100;

    public bool Enabled { get; set; } = true;

    public TimeSpan Expire { get; set; } = TimeSpan.FromMinutes(DefaultExpireMinutes);

    public int MaxEntries { get; set; } = DefaultMaxEntries;

    public void ApplyExpireMinutes(int minutes)
    {
        Expire = TimeSpan.FromMinutes(Math.Clamp(minutes, MinExpireMinutes, MaxExpireMinutes));
    }

    public void ApplyMaxEntries(int entries)
    {
        MaxEntries = Math.Clamp(entries, MinMaxEntries, MaxMaxEntries);
    }

    /// <summary>播放进度达到该百分比后才开始缓存下一集内容。</summary>
    public int ProgressPercent { get; set; } = DefaultProgressPercent;

    /// <summary>预缓存下一集内容的比例（1..100）。</summary>
    public int CachePercent { get; set; } = DefaultCachePercent;

    public void ApplyProgressPercent(int percent)
    {
        ProgressPercent = Math.Clamp(percent, MinProgressPercent, MaxProgressPercent);
    }

    public void ApplyCachePercent(int percent)
    {
        CachePercent = Math.Clamp(percent, MinCachePercent, MaxCachePercent);
    }
}

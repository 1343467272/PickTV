using System;
using System.Collections.Generic;
using System.Threading.Tasks;

namespace PickTV.Network.Services;

public interface IWebSnifferService
{
    Task<List<MediaInfo>> SniffMediaAsync(string url);
    event EventHandler<MediaInfo>? MediaDetected;
}

public class MediaInfo
{
    public string Url { get; set; } = string.Empty;
    public string Type { get; set; } = string.Empty;
    public long Size { get; set; }
    public string FileName { get; set; } = string.Empty;
    public DateTime DetectedAt { get; set; } = DateTime.UtcNow;
}

public class WebSnifferService : IWebSnifferService
{
    private readonly List<string> _mediaExtensions = new()
    {
        ".mp4", ".m3u8", ".flv", ".mkv", ".avi",
        ".ts", ".m4s", ".mpd", ".mp3", ".aac"
    };

    public event EventHandler<MediaInfo>? MediaDetected;

    public Task<List<MediaInfo>> SniffMediaAsync(string url)
    {
        // WebView2 嗅探逻辑将在后续实现
        // 这里提供基础框架
        var mediaList = new List<MediaInfo>();

        return Task.FromResult(mediaList);
    }

    public void OnMediaDetected(MediaInfo mediaInfo)
    {
        MediaDetected?.Invoke(this, mediaInfo);
    }

    public bool IsMediaUrl(string url)
    {
        var lowerUrl = url.ToLower();

        foreach (var ext in _mediaExtensions)
        {
            if (lowerUrl.Contains(ext))
                return true;
        }

        // 检查常见流媒体关键词
        if (lowerUrl.Contains("video") || lowerUrl.Contains("stream") ||
            lowerUrl.Contains("live") || lowerUrl.Contains("manifest"))
        {
            return true;
        }

        return false;
    }
}

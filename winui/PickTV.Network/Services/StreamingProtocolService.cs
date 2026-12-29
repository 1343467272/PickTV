using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Threading.Tasks;

namespace PickTV.Network.Services;

/// <summary>
/// 流媒体协议支持服务
/// </summary>
public class StreamingProtocolService
{
    private readonly HttpClient _httpClient;

    public StreamingProtocolService(HttpClient httpClient)
    {
        _httpClient = httpClient;
    }

    /// <summary>
    /// 检测 URL 的流媒体协议类型
    /// </summary>
    public StreamProtocolType DetectProtocol(string url)
    {
        var uri = new Uri(url);
        var path = uri.AbsolutePath.ToLowerInvariant();

        if (path.EndsWith(".m3u8") || path.Contains("/m3u8"))
            return StreamProtocolType.HLS;

        if (path.EndsWith(".mpd"))
            return StreamProtocolType.DASH;

        if (uri.Scheme == "rtmp" || uri.Scheme == "rtmps")
            return StreamProtocolType.RTMP;

        if (uri.Scheme == "rtsp")
            return StreamProtocolType.RTSP;

        return StreamProtocolType.HTTP;
    }

    /// <summary>
    /// 解析 M3U8 播放列表
    /// </summary>
    public async Task<M3U8Playlist?> ParseM3U8Async(string url)
    {
        try
        {
            var content = await _httpClient.GetStringAsync(url);
            var playlist = new M3U8Playlist { Url = url };
            var lines = content.Split('\n');

            foreach (var line in lines)
            {
                var trimmed = line.Trim();
                if (trimmed.StartsWith("#EXT-X-STREAM-INF:"))
                {
                    // 解析多码率流
                    var streamInfo = ParseStreamInfo(trimmed);
                    playlist.Variants.Add(streamInfo);
                }
                else if (!trimmed.StartsWith("#") && !string.IsNullOrWhiteSpace(trimmed))
                {
                    // 媒体片段或变体 URL
                    playlist.SegmentUrls.Add(ResolveUrl(url, trimmed));
                }
            }

            return playlist;
        }
        catch
        {
            return null;
        }
    }

    private StreamVariant ParseStreamInfo(string line)
    {
        var variant = new StreamVariant();
        var parts = line.Substring("#EXT-X-STREAM-INF:".Length).Split(',');

        foreach (var part in parts)
        {
            var kv = part.Split('=');
            if (kv.Length == 2)
            {
                var key = kv[0].Trim();
                var value = kv[1].Trim();

                if (key == "BANDWIDTH")
                    variant.Bandwidth = int.Parse(value);
                else if (key == "RESOLUTION")
                    variant.Resolution = value;
            }
        }

        return variant;
    }

    private string ResolveUrl(string baseUrl, string relativeUrl)
    {
        if (Uri.IsWellFormedUriString(relativeUrl, UriKind.Absolute))
            return relativeUrl;

        var baseUri = new Uri(baseUrl);
        return new Uri(baseUri, relativeUrl).ToString();
    }

    /// <summary>
    /// 配置 MPV 的流媒体选项
    /// </summary>
    public Dictionary<string, string> GetStreamOptions(StreamProtocolType protocol)
    {
        var options = new Dictionary<string, string>();

        switch (protocol)
        {
            case StreamProtocolType.HLS:
                options["hls-bitrate"] = "max";
                options["cache"] = "yes";
                options["demuxer-max-bytes"] = "500M";
                break;

            case StreamProtocolType.DASH:
                options["cache"] = "yes";
                options["demuxer-max-bytes"] = "500M";
                break;

            case StreamProtocolType.RTMP:
            case StreamProtocolType.RTSP:
                options["cache"] = "no";
                options["demuxer-lavf-o"] = "rtsp_transport=tcp";
                break;
        }

        return options;
    }
}

public enum StreamProtocolType
{
    HTTP,
    HLS,
    DASH,
    RTMP,
    RTSP
}

public class M3U8Playlist
{
    public string Url { get; set; } = string.Empty;
    public List<StreamVariant> Variants { get; set; } = new();
    public List<string> SegmentUrls { get; set; } = new();
}

public class StreamVariant
{
    public int Bandwidth { get; set; }
    public string? Resolution { get; set; }
    public string? Url { get; set; }
}

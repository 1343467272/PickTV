using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

public interface IVideoQualityService
{
    Task<VideoQualityInfo> ParseQualitiesAsync(string playUrl, string videoFormat);
    VideoQuality? SelectBestQuality(List<VideoQuality> qualities, int preferredResolution);
    VideoQuality? SelectQualityByName(List<VideoQuality> qualities, string qualityName);
}

public class VideoQualityService : IVideoQualityService
{
    private readonly IHttpService _httpService;

    public VideoQualityService(IHttpService httpService)
    {
        _httpService = httpService;
    }

    public async Task<VideoQualityInfo> ParseQualitiesAsync(string playUrl, string videoFormat)
    {
        var info = new VideoQualityInfo();

        try
        {
            // 根据格式类型解析
            if (videoFormat.Contains("m3u8", StringComparison.OrdinalIgnoreCase))
            {
                info = await ParseM3U8QualitiesAsync(playUrl);
            }
            else if (videoFormat.Contains("mpd", StringComparison.OrdinalIgnoreCase))
            {
                info = await ParseMpdQualitiesAsync(playUrl);
            }
            else
            {
                // 单一URL，无质量选择
                info.Qualities.Add(new VideoQuality
                {
                    Name = "默认",
                    Url = playUrl,
                    Resolution = 0,
                    Format = videoFormat,
                    IsDefault = true
                });
                info.SelectedQuality = info.Qualities[0];
                info.SupportsQualitySelection = false;
            }
        }
        catch
        {
            // 解析失败，返回默认质量
            info.Qualities.Add(new VideoQuality
            {
                Name = "默认",
                Url = playUrl,
                Resolution = 0,
                Format = videoFormat,
                IsDefault = true
            });
            info.SelectedQuality = info.Qualities[0];
            info.SupportsQualitySelection = false;
        }

        return info;
    }

    public VideoQuality? SelectBestQuality(List<VideoQuality> qualities, int preferredResolution)
    {
        if (qualities.Count == 0)
        {
            return null;
        }

        // 按分辨率排序
        var sorted = qualities.OrderByDescending(q => q.Resolution).ToList();

        // 查找最接近首选分辨率的质量
        var best = sorted.FirstOrDefault(q => q.Resolution <= preferredResolution);

        // 如果没有找到，返回最高质量
        return best ?? sorted.First();
    }

    public VideoQuality? SelectQualityByName(List<VideoQuality> qualities, string qualityName)
    {
        return qualities.FirstOrDefault(q =>
            q.Name.Equals(qualityName, StringComparison.OrdinalIgnoreCase));
    }

    private async Task<VideoQualityInfo> ParseM3U8QualitiesAsync(string playUrl)
    {
        var info = new VideoQualityInfo
        {
            SupportsQualitySelection = true
        };

        try
        {
            var content = await _httpService.GetAsync(playUrl);

            // 检查是否是主播放列表（包含多个质量）
            if (content.Contains("#EXT-X-STREAM-INF"))
            {
                var lines = content.Split('\n');
                var baseUrl = GetBaseUrl(playUrl);

                for (int i = 0; i < lines.Length; i++)
                {
                    var line = lines[i].Trim();
                    if (line.StartsWith("#EXT-X-STREAM-INF"))
                    {
                        var quality = ParseM3U8StreamInfo(line);

                        // 下一行是URL
                        if (i + 1 < lines.Length)
                        {
                            var url = lines[i + 1].Trim();
                            if (!url.StartsWith("http"))
                            {
                                url = CombineUrl(baseUrl, url);
                            }
                            quality.Url = url;
                            info.Qualities.Add(quality);
                        }
                    }
                }

                // 选择默认质量（最高）
                if (info.Qualities.Count > 0)
                {
                    var defaultQuality = info.Qualities.OrderByDescending(q => q.Resolution).First();
                    defaultQuality.IsDefault = true;
                    info.SelectedQuality = defaultQuality;
                }
            }
            else
            {
                // 单一质量
                info.Qualities.Add(new VideoQuality
                {
                    Name = "默认",
                    Url = playUrl,
                    Resolution = 0,
                    Format = "m3u8",
                    IsDefault = true
                });
                info.SelectedQuality = info.Qualities[0];
                info.SupportsQualitySelection = false;
            }
        }
        catch
        {
            // 解析失败，返回原始URL
            info.Qualities.Add(new VideoQuality
            {
                Name = "默认",
                Url = playUrl,
                Resolution = 0,
                Format = "m3u8",
                IsDefault = true
            });
            info.SelectedQuality = info.Qualities[0];
            info.SupportsQualitySelection = false;
        }

        return info;
    }

    private async Task<VideoQualityInfo> ParseMpdQualitiesAsync(string playUrl)
    {
        var info = new VideoQualityInfo
        {
            SupportsQualitySelection = true
        };

        // MPD解析较复杂，这里先返回默认质量
        // 实际应该解析XML格式的MPD文件
        info.Qualities.Add(new VideoQuality
        {
            Name = "默认",
            Url = playUrl,
            Resolution = 0,
            Format = "mpd",
            IsDefault = true
        });
        info.SelectedQuality = info.Qualities[0];
        info.SupportsQualitySelection = false;

        await Task.CompletedTask;
        return info;
    }

    private VideoQuality ParseM3U8StreamInfo(string streamInfoLine)
    {
        var quality = new VideoQuality
        {
            Format = "m3u8"
        };

        // 解析分辨率 RESOLUTION=1920x1080
        var resolutionMatch = Regex.Match(streamInfoLine, @"RESOLUTION=(\d+)x(\d+)");
        if (resolutionMatch.Success)
        {
            var height = int.Parse(resolutionMatch.Groups[2].Value);
            quality.Resolution = height;
            quality.Name = GetQualityName(height);
        }

        // 解析带宽 BANDWIDTH=5000000
        var bandwidthMatch = Regex.Match(streamInfoLine, @"BANDWIDTH=(\d+)");
        if (bandwidthMatch.Success)
        {
            quality.Bitrate = long.Parse(bandwidthMatch.Groups[1].Value);
        }

        // 解析名称 NAME="1080p"
        var nameMatch = Regex.Match(streamInfoLine, @"NAME=""([^""]+)""");
        if (nameMatch.Success)
        {
            quality.Name = nameMatch.Groups[1].Value;
        }

        return quality;
    }

    private string GetQualityName(int resolution)
    {
        return resolution switch
        {
            >= 2160 => "4K",
            >= 1440 => "2K",
            >= 1080 => "1080P",
            >= 720 => "720P",
            >= 480 => "480P",
            >= 360 => "360P",
            _ => $"{resolution}P"
        };
    }

    private string GetBaseUrl(string url)
    {
        var uri = new Uri(url);
        var segments = uri.Segments;
        return $"{uri.Scheme}://{uri.Host}{string.Join("", segments.Take(segments.Length - 1))}";
    }

    private string CombineUrl(string baseUrl, string relativeUrl)
    {
        if (relativeUrl.StartsWith("/"))
        {
            var uri = new Uri(baseUrl);
            return $"{uri.Scheme}://{uri.Host}{relativeUrl}";
        }
        return baseUrl.TrimEnd('/') + "/" + relativeUrl.TrimStart('/');
    }
}

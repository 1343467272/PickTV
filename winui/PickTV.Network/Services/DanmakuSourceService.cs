using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Text.Json;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Network.Services;

/// <summary>
/// 在线弹幕源服务
/// </summary>
public class DanmakuSourceService
{
    private readonly HttpClient _httpClient;

    public DanmakuSourceService(HttpClient httpClient)
    {
        _httpClient = httpClient;
    }

    /// <summary>
    /// 从 Bilibili 搜索弹幕
    /// </summary>
    public async Task<List<DanmakuSearchResult>> SearchBilibiliAsync(string keyword)
    {
        try
        {
            var url = $"https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword={Uri.EscapeDataString(keyword)}";
            var response = await _httpClient.GetStringAsync(url);

            // 简化的解析逻辑
            var results = new List<DanmakuSearchResult>();
            // TODO: 解析 JSON 响应

            return results;
        }
        catch
        {
            return new List<DanmakuSearchResult>();
        }
    }

    /// <summary>
    /// 从 Bilibili 下载弹幕
    /// </summary>
    public async Task<List<DanmakuEntry>?> DownloadBilibiliDanmakuAsync(long cid)
    {
        try
        {
            var url = $"https://api.bilibili.com/x/v1/dm/list.so?oid={cid}";
            var response = await _httpClient.GetStringAsync(url);

            // TODO: 解析 Bilibili 弹幕 XML/Protobuf
            return new List<DanmakuEntry>();
        }
        catch
        {
            return null;
        }
    }

    /// <summary>
    /// 从本地弹幕服务器获取
    /// </summary>
    public async Task<List<DanmakuEntry>?> FetchFromCustomServerAsync(string serverUrl, string videoId)
    {
        try
        {
            var url = $"{serverUrl}/api/danmaku/{videoId}";
            var response = await _httpClient.GetStringAsync(url);
            var danmakuList = JsonSerializer.Deserialize<List<DanmakuEntry>>(response);
            return danmakuList;
        }
        catch
        {
            return null;
        }
    }

    /// <summary>
    /// 匹配视频和弹幕
    /// </summary>
    public async Task<DanmakuMatchResult?> MatchDanmakuAsync(string videoTitle, int? episode = null)
    {
        // 搜索并匹配最佳弹幕源
        var searchResults = await SearchBilibiliAsync(videoTitle);

        if (searchResults.Count > 0)
        {
            return new DanmakuMatchResult
            {
                VideoId = searchResults[0].VideoId,
                Title = searchResults[0].Title,
                MatchScore = 0.85
            };
        }

        return null;
    }
}

public class DanmakuSearchResult
{
    public string VideoId { get; set; } = string.Empty;
    public string Title { get; set; } = string.Empty;
    public int Duration { get; set; }
    public string Author { get; set; } = string.Empty;
}

public class DanmakuMatchResult
{
    public string VideoId { get; set; } = string.Empty;
    public string Title { get; set; } = string.Empty;
    public double MatchScore { get; set; }
}

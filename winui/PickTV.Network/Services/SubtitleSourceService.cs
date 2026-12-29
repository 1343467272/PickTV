using System;
using System.Collections.Generic;
using System.IO;
using System.Net.Http;
using System.Threading.Tasks;

namespace PickTV.Network.Services;

/// <summary>
/// 字幕源服务
/// </summary>
public class SubtitleSourceService
{
    private readonly HttpClient _httpClient;

    public SubtitleSourceService(HttpClient httpClient)
    {
        _httpClient = httpClient;
    }

    /// <summary>
    /// 搜索字幕
    /// </summary>
    public async Task<List<SubtitleSearchResult>> SearchSubtitlesAsync(string videoHash, string fileName)
    {
        var results = new List<SubtitleSearchResult>();

        // 尝试多个字幕源
        try
        {
            // Shooter 字幕源
            var shooterResults = await SearchShooterAsync(videoHash, fileName);
            results.AddRange(shooterResults);
        }
        catch { }

        return results;
    }

    /// <summary>
    /// 从 Shooter 搜索字幕
    /// </summary>
    private async Task<List<SubtitleSearchResult>> SearchShooterAsync(string videoHash, string fileName)
    {
        try
        {
            var url = $"https://www.shooter.cn/api/subapi.php?filehash={videoHash}&pathinfo={Uri.EscapeDataString(fileName)}&format=json";
            var response = await _httpClient.GetStringAsync(url);

            // TODO: 解析响应
            return new List<SubtitleSearchResult>();
        }
        catch
        {
            return new List<SubtitleSearchResult>();
        }
    }

    /// <summary>
    /// 下载字幕
    /// </summary>
    public async Task<string?> DownloadSubtitleAsync(string url, string savePath)
    {
        try
        {
            var content = await _httpClient.GetByteArrayAsync(url);
            await File.WriteAllBytesAsync(savePath, content);
            return savePath;
        }
        catch
        {
            return null;
        }
    }

    /// <summary>
    /// 计算视频文件哈希（Shooter 格式）
    /// </summary>
    public async Task<string> CalculateVideoHashAsync(string filePath)
    {
        // Shooter 哈希算法实现
        await Task.CompletedTask;
        return string.Empty;
    }
}

public class SubtitleSearchResult
{
    public string Title { get; set; } = string.Empty;
    public string Language { get; set; } = string.Empty;
    public string DownloadUrl { get; set; } = string.Empty;
    public string Format { get; set; } = string.Empty;
    public double Score { get; set; }
}

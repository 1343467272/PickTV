using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Net.Http.Json;
using System.Text.Json;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

/// <summary>
/// 阿里云盘文件信息
/// </summary>
public class AliDriveFile
{
    public string FileId { get; set; } = string.Empty;
    public string Name { get; set; } = string.Empty;
    public string Type { get; set; } = string.Empty; // file or folder
    public long Size { get; set; }
    public string Category { get; set; } = string.Empty; // video, audio, image, etc.
    public DateTime UpdatedAt { get; set; }
    public string? ThumbnailUrl { get; set; }
    public string? DownloadUrl { get; set; }
}

/// <summary>
/// 阿里云盘服务
/// </summary>
public class AliDriveService
{
    private readonly HttpClient _httpClient;
    private string? _accessToken;
    private string? _refreshToken;
    private string? _driveId;

    private const string API_BASE_URL = "https://api.aliyundrive.com";
    private const string AUTH_BASE_URL = "https://auth.aliyundrive.com";

    public AliDriveService(HttpClient httpClient)
    {
        _httpClient = httpClient;
    }

    /// <summary>
    /// 通过刷新令牌登录
    /// </summary>
    public async Task<bool> LoginWithRefreshTokenAsync(string refreshToken)
    {
        try
        {
            _refreshToken = refreshToken;

            var response = await _httpClient.PostAsJsonAsync(
                $"{AUTH_BASE_URL}/v2/account/token",
                new
                {
                    grant_type = "refresh_token",
                    refresh_token = refreshToken
                });

            if (!response.IsSuccessStatusCode)
            {
                return false;
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            _accessToken = result.GetProperty("access_token").GetString();
            _refreshToken = result.GetProperty("refresh_token").GetString();
            _driveId = result.GetProperty("default_drive_id").GetString();

            // 设置认证头
            _httpClient.DefaultRequestHeaders.Authorization =
                new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", _accessToken);

            return true;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"阿里云盘登录失败: {ex.Message}");
            return false;
        }
    }

    /// <summary>
    /// 获取文件列表
    /// </summary>
    public async Task<List<AliDriveFile>> GetFileListAsync(string? parentFileId = null)
    {
        if (string.IsNullOrEmpty(_accessToken) || string.IsNullOrEmpty(_driveId))
        {
            throw new InvalidOperationException("未登录");
        }

        try
        {
            var response = await _httpClient.PostAsJsonAsync(
                $"{API_BASE_URL}/adrive/v3/file/list",
                new
                {
                    drive_id = _driveId,
                    parent_file_id = parentFileId ?? "root",
                    limit = 100,
                    all = false,
                    url_expire_sec = 1600,
                    fields = "*"
                });

            if (!response.IsSuccessStatusCode)
            {
                return new List<AliDriveFile>();
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            var items = result.GetProperty("items");

            var files = new List<AliDriveFile>();

            foreach (var item in items.EnumerateArray())
            {
                var file = new AliDriveFile
                {
                    FileId = item.GetProperty("file_id").GetString() ?? "",
                    Name = item.GetProperty("name").GetString() ?? "",
                    Type = item.GetProperty("type").GetString() ?? "",
                    Size = item.TryGetProperty("size", out var size) ? size.GetInt64() : 0,
                    Category = item.TryGetProperty("category", out var cat) ? cat.GetString() ?? "" : "",
                    UpdatedAt = item.TryGetProperty("updated_at", out var updated)
                        ? DateTime.Parse(updated.GetString() ?? DateTime.Now.ToString())
                        : DateTime.Now
                };

                // 获取缩略图
                if (item.TryGetProperty("thumbnail", out var thumb))
                {
                    file.ThumbnailUrl = thumb.GetString();
                }

                files.Add(file);
            }

            return files;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取文件列表失败: {ex.Message}");
            return new List<AliDriveFile>();
        }
    }

    /// <summary>
    /// 获取文件下载地址
    /// </summary>
    public async Task<string?> GetDownloadUrlAsync(string fileId)
    {
        if (string.IsNullOrEmpty(_accessToken) || string.IsNullOrEmpty(_driveId))
        {
            throw new InvalidOperationException("未登录");
        }

        try
        {
            var response = await _httpClient.PostAsJsonAsync(
                $"{API_BASE_URL}/v2/file/get_download_url",
                new
                {
                    drive_id = _driveId,
                    file_id = fileId,
                    expire_sec = 1600
                });

            if (!response.IsSuccessStatusCode)
            {
                return null;
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            return result.GetProperty("url").GetString();
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取下载地址失败: {ex.Message}");
            return null;
        }
    }

    /// <summary>
    /// 搜索文件
    /// </summary>
    public async Task<List<AliDriveFile>> SearchFilesAsync(string keyword, string? category = null)
    {
        if (string.IsNullOrEmpty(_accessToken) || string.IsNullOrEmpty(_driveId))
        {
            throw new InvalidOperationException("未登录");
        }

        try
        {
            var query = $"name match \"{keyword}\"";
            if (!string.IsNullOrEmpty(category))
            {
                query += $" and category = \"{category}\"";
            }

            var response = await _httpClient.PostAsJsonAsync(
                $"{API_BASE_URL}/adrive/v3/file/search",
                new
                {
                    drive_id = _driveId,
                    query = query,
                    limit = 100
                });

            if (!response.IsSuccessStatusCode)
            {
                return new List<AliDriveFile>();
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            var items = result.GetProperty("items");

            var files = new List<AliDriveFile>();

            foreach (var item in items.EnumerateArray())
            {
                var file = new AliDriveFile
                {
                    FileId = item.GetProperty("file_id").GetString() ?? "",
                    Name = item.GetProperty("name").GetString() ?? "",
                    Type = item.GetProperty("type").GetString() ?? "",
                    Size = item.TryGetProperty("size", out var size) ? size.GetInt64() : 0,
                    Category = item.TryGetProperty("category", out var cat) ? cat.GetString() ?? "" : "",
                    UpdatedAt = item.TryGetProperty("updated_at", out var updated)
                        ? DateTime.Parse(updated.GetString() ?? DateTime.Now.ToString())
                        : DateTime.Now
                };

                files.Add(file);
            }

            return files;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"搜索文件失败: {ex.Message}");
            return new List<AliDriveFile>();
        }
    }

    /// <summary>
    /// 刷新访问令牌
    /// </summary>
    public async Task<bool> RefreshAccessTokenAsync()
    {
        if (string.IsNullOrEmpty(_refreshToken))
        {
            return false;
        }

        return await LoginWithRefreshTokenAsync(_refreshToken);
    }

    /// <summary>
    /// 获取视频播放信息
    /// </summary>
    public async Task<string?> GetVideoPlayInfoAsync(string fileId)
    {
        if (string.IsNullOrEmpty(_accessToken) || string.IsNullOrEmpty(_driveId))
        {
            throw new InvalidOperationException("未登录");
        }

        try
        {
            var response = await _httpClient.PostAsJsonAsync(
                $"{API_BASE_URL}/v2/file/get_video_preview_play_info",
                new
                {
                    drive_id = _driveId,
                    file_id = fileId,
                    category = "live_transcoding",
                    template_id = "HD"
                });

            if (!response.IsSuccessStatusCode)
            {
                // 如果获取转码地址失败，尝试获取原始下载地址
                return await GetDownloadUrlAsync(fileId);
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            var videoPreviewPlayInfo = result.GetProperty("video_preview_play_info");
            var liveTranscodingTaskList = videoPreviewPlayInfo.GetProperty("live_transcoding_task_list");

            foreach (var task in liveTranscodingTaskList.EnumerateArray())
            {
                if (task.GetProperty("template_id").GetString() == "HD")
                {
                    return task.GetProperty("url").GetString();
                }
            }

            // 如果没有 HD 版本，返回第一个可用的
            if (liveTranscodingTaskList.GetArrayLength() > 0)
            {
                return liveTranscodingTaskList[0].GetProperty("url").GetString();
            }

            return null;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取视频播放信息失败: {ex.Message}");
            return await GetDownloadUrlAsync(fileId);
        }
    }

    /// <summary>
    /// 检查是否已登录
    /// </summary>
    public bool IsLoggedIn()
    {
        return !string.IsNullOrEmpty(_accessToken) && !string.IsNullOrEmpty(_driveId);
    }
}

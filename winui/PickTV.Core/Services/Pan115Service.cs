using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Threading.Tasks;
using System.Web;

namespace PickTV.Core.Services;

/// <summary>
/// 115网盘文件信息
/// </summary>
public class Pan115File
{
    public string FileId { get; set; } = string.Empty;
    public string Name { get; set; } = string.Empty;
    public bool IsDirectory { get; set; }
    public long Size { get; set; }
    public string? PickCode { get; set; }
    public DateTime UpdatedAt { get; set; }
    public string? Sha1 { get; set; }
    public string? ThumbUrl { get; set; }
}

/// <summary>
/// 115网盘服务
/// </summary>
public class Pan115Service
{
    private readonly HttpClient _httpClient;
    private string? _userId;
    private string? _cookie;

    private const string API_BASE_URL = "https://webapi.115.com/files";
    private const string DOWNLOAD_BASE_URL = "https://proapi.115.com/app/chrome/downurl";

    public Pan115Service(HttpClient httpClient)
    {
        _httpClient = httpClient;
        _httpClient.DefaultRequestHeaders.Add("User-Agent", "Mozilla/5.0 115Browser/27.0.3.6");
    }

    /// <summary>
    /// 通过Cookie登录
    /// </summary>
    public async Task<bool> LoginWithCookieAsync(string cookie)
    {
        try
        {
            _cookie = cookie;
            _httpClient.DefaultRequestHeaders.Clear();
            _httpClient.DefaultRequestHeaders.Add("Cookie", cookie);
            _httpClient.DefaultRequestHeaders.Add("User-Agent", "Mozilla/5.0 115Browser/27.0.3.6");

            // 验证登录状态
            var response = await _httpClient.GetAsync("https://my.115.com/?ct=ajax&ac=nav");
            if (!response.IsSuccessStatusCode)
            {
                return false;
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            if (result.TryGetProperty("data", out var data) &&
                data.TryGetProperty("user_id", out var userId))
            {
                _userId = userId.GetString();
                return true;
            }

            return false;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"115网盘登录失败: {ex.Message}");
            return false;
        }
    }

    /// <summary>
    /// 获取文件列表
    /// </summary>
    public async Task<List<Pan115File>> GetFileListAsync(string? categoryId = null)
    {
        if (string.IsNullOrEmpty(_cookie))
        {
            throw new InvalidOperationException("未登录");
        }

        try
        {
            var url = categoryId == null
                ? $"{API_BASE_URL}?aid=1&cid=0&o=user_ptime&asc=0&offset=0&show_dir=1&limit=100&code=&scid=&snap=0&natsort=1&record_open_time=1&source=&format=json&fc_mix=0"
                : $"{API_BASE_URL}?aid=1&cid={categoryId}&o=user_ptime&asc=0&offset=0&show_dir=1&limit=100&code=&scid=&snap=0&natsort=1&record_open_time=1&source=&format=json&fc_mix=0";

            var response = await _httpClient.GetAsync(url);
            if (!response.IsSuccessStatusCode)
            {
                return new List<Pan115File>();
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            if (!result.TryGetProperty("data", out var data))
            {
                return new List<Pan115File>();
            }

            var files = new List<Pan115File>();

            if (data.TryGetProperty("list", out var list))
            {
                foreach (var item in list.EnumerateArray())
                {
                    var file = new Pan115File
                    {
                        FileId = item.GetProperty("fid").GetString() ?? "",
                        Name = item.GetProperty("n").GetString() ?? "",
                        IsDirectory = item.TryGetProperty("fid", out var fid) &&
                                     item.TryGetProperty("cid", out var cid) &&
                                     fid.GetString() == cid.GetString(),
                        Size = item.TryGetProperty("s", out var size) ? size.GetInt64() : 0,
                        PickCode = item.TryGetProperty("pc", out var pc) ? pc.GetString() : null,
                        Sha1 = item.TryGetProperty("sha", out var sha) ? sha.GetString() : null,
                        UpdatedAt = item.TryGetProperty("t", out var timestamp)
                            ? DateTimeOffset.FromUnixTimeSeconds(timestamp.GetInt64()).DateTime
                            : DateTime.Now
                    };

                    if (item.TryGetProperty("ico", out var ico))
                    {
                        file.ThumbUrl = ico.GetString();
                    }

                    files.Add(file);
                }
            }

            return files;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取文件列表失败: {ex.Message}");
            return new List<Pan115File>();
        }
    }

    /// <summary>
    /// 获取文件下载地址
    /// </summary>
    public async Task<string?> GetDownloadUrlAsync(string pickCode)
    {
        if (string.IsNullOrEmpty(_cookie))
        {
            throw new InvalidOperationException("未登录");
        }

        try
        {
            var timestamp = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var data = new Dictionary<string, string>
            {
                { "pickcode", pickCode }
            };

            var jsonData = JsonSerializer.Serialize(data);
            var content = new StringContent(jsonData, Encoding.UTF8, "application/json");

            var response = await _httpClient.PostAsync(DOWNLOAD_BASE_URL, content);
            if (!response.IsSuccessStatusCode)
            {
                return null;
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            if (result.TryGetProperty("data", out var dataObj) &&
                dataObj.ValueKind == JsonValueKind.Object)
            {
                foreach (var prop in dataObj.EnumerateObject())
                {
                    if (prop.Value.TryGetProperty("url", out var urlObj))
                    {
                        var url = urlObj.GetProperty("url").GetString();
                        return url;
                    }
                }
            }

            return null;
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
    public async Task<List<Pan115File>> SearchFilesAsync(string keyword, int searchType = 0)
    {
        if (string.IsNullOrEmpty(_cookie))
        {
            throw new InvalidOperationException("未登录");
        }

        try
        {
            var encodedKeyword = HttpUtility.UrlEncode(keyword);
            var url = $"https://webapi.115.com/files/search?search_value={encodedKeyword}&offset=0&limit=100&date=&aid=1&cid=0&pick_code=&type={searchType}&source=&format=json&o=user_ptime&asc=0&star=&suffix=&is_share=&show_dir=1";

            var response = await _httpClient.GetAsync(url);
            if (!response.IsSuccessStatusCode)
            {
                return new List<Pan115File>();
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            if (!result.TryGetProperty("data", out var data))
            {
                return new List<Pan115File>();
            }

            var files = new List<Pan115File>();

            if (data.TryGetProperty("list", out var list))
            {
                foreach (var item in list.EnumerateArray())
                {
                    var file = new Pan115File
                    {
                        FileId = item.GetProperty("fid").GetString() ?? "",
                        Name = item.GetProperty("n").GetString() ?? "",
                        IsDirectory = false,
                        Size = item.TryGetProperty("s", out var size) ? size.GetInt64() : 0,
                        PickCode = item.TryGetProperty("pc", out var pc) ? pc.GetString() : null,
                        Sha1 = item.TryGetProperty("sha", out var sha) ? sha.GetString() : null,
                        UpdatedAt = item.TryGetProperty("t", out var timestamp)
                            ? DateTimeOffset.FromUnixTimeSeconds(timestamp.GetInt64()).DateTime
                            : DateTime.Now
                    };

                    files.Add(file);
                }
            }

            return files;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"搜索文件失败: {ex.Message}");
            return new List<Pan115File>();
        }
    }

    /// <summary>
    /// 检查是否已登录
    /// </summary>
    public bool IsLoggedIn()
    {
        return !string.IsNullOrEmpty(_cookie) && !string.IsNullOrEmpty(_userId);
    }

    /// <summary>
    /// 获取视频播放地址（包含清晰度选择）
    /// </summary>
    public async Task<Dictionary<string, string>> GetVideoPlayUrlsAsync(string pickCode)
    {
        var urls = new Dictionary<string, string>();

        var mainUrl = await GetDownloadUrlAsync(pickCode);
        if (!string.IsNullOrEmpty(mainUrl))
        {
            urls["原画"] = mainUrl;
        }

        return urls;
    }
}

using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Net.Http.Json;
using System.Text.Json;
using System.Threading.Tasks;
using System.Web;

namespace PickTV.Core.Services;

/// <summary>
/// 百度网盘文件信息
/// </summary>
public class BaiduNetdiskFile
{
    public long FsId { get; set; }
    public string Path { get; set; } = string.Empty;
    public string ServerFilename { get; set; } = string.Empty;
    public bool IsDir { get; set; }
    public long Size { get; set; }
    public DateTime ModifyTime { get; set; }
    public string? Md5 { get; set; }
    public string? Dlink { get; set; }
    public string? ThumbUrl { get; set; }
    public int Category { get; set; } // 1:视频 2:音频 3:图片 4:文档 5:应用 6:其他
}

/// <summary>
/// 百度网盘服务
/// </summary>
public class BaiduNetdiskService
{
    private readonly HttpClient _httpClient;
    private string? _accessToken;
    private string? _refreshToken;

    private const string API_BASE_URL = "https://pan.baidu.com/rest/2.0";
    private const string OAUTH_URL = "https://openapi.baidu.com/oauth/2.0";

    public BaiduNetdiskService(HttpClient httpClient)
    {
        _httpClient = httpClient;
    }

    /// <summary>
    /// 通过访问令牌登录
    /// </summary>
    public async Task<bool> LoginWithAccessTokenAsync(string accessToken, string? refreshToken = null)
    {
        try
        {
            _accessToken = accessToken;
            _refreshToken = refreshToken;

            // 验证令牌
            var response = await _httpClient.GetAsync(
                $"{API_BASE_URL}/xpan/nas?method=uinfo&access_token={accessToken}");

            return response.IsSuccessStatusCode;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"百度网盘登录失败: {ex.Message}");
            return false;
        }
    }

    /// <summary>
    /// 刷新访问令牌
    /// </summary>
    public async Task<bool> RefreshAccessTokenAsync(string appKey, string secretKey)
    {
        if (string.IsNullOrEmpty(_refreshToken))
        {
            return false;
        }

        try
        {
            var response = await _httpClient.GetAsync(
                $"{OAUTH_URL}/token?grant_type=refresh_token&refresh_token={_refreshToken}&client_id={appKey}&client_secret={secretKey}");

            if (!response.IsSuccessStatusCode)
            {
                return false;
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            _accessToken = result.GetProperty("access_token").GetString();
            _refreshToken = result.GetProperty("refresh_token").GetString();

            return true;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"刷新令牌失败: {ex.Message}");
            return false;
        }
    }

    /// <summary>
    /// 获取文件列表
    /// </summary>
    public async Task<List<BaiduNetdiskFile>> GetFileListAsync(string dir = "/", int start = 0, int limit = 100)
    {
        if (string.IsNullOrEmpty(_accessToken))
        {
            throw new InvalidOperationException("未登录");
        }

        try
        {
            var encodedDir = HttpUtility.UrlEncode(dir);
            var url = $"{API_BASE_URL}/xpan/file?method=list&access_token={_accessToken}&dir={encodedDir}&start={start}&limit={limit}&order=time&desc=1&web=1";

            var response = await _httpClient.GetAsync(url);
            if (!response.IsSuccessStatusCode)
            {
                return new List<BaiduNetdiskFile>();
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            if (!result.TryGetProperty("list", out var list))
            {
                return new List<BaiduNetdiskFile>();
            }

            var files = new List<BaiduNetdiskFile>();

            foreach (var item in list.EnumerateArray())
            {
                var file = new BaiduNetdiskFile
                {
                    FsId = item.GetProperty("fs_id").GetInt64(),
                    Path = item.GetProperty("path").GetString() ?? "",
                    ServerFilename = item.GetProperty("server_filename").GetString() ?? "",
                    IsDir = item.GetProperty("isdir").GetInt32() == 1,
                    Size = item.GetProperty("size").GetInt64(),
                    ModifyTime = DateTimeOffset.FromUnixTimeSeconds(item.GetProperty("server_mtime").GetInt64()).DateTime,
                    Category = item.TryGetProperty("category", out var cat) ? cat.GetInt32() : 0
                };

                if (item.TryGetProperty("md5", out var md5))
                {
                    file.Md5 = md5.GetString();
                }

                if (item.TryGetProperty("dlink", out var dlink))
                {
                    file.Dlink = dlink.GetString();
                }

                if (item.TryGetProperty("thumbs", out var thumbs) && thumbs.TryGetProperty("url1", out var thumb))
                {
                    file.ThumbUrl = thumb.GetString();
                }

                files.Add(file);
            }

            return files;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取文件列表失败: {ex.Message}");
            return new List<BaiduNetdiskFile>();
        }
    }

    /// <summary>
    /// 搜索文件
    /// </summary>
    public async Task<List<BaiduNetdiskFile>> SearchFilesAsync(string keyword, string dir = "/", bool recursion = true)
    {
        if (string.IsNullOrEmpty(_accessToken))
        {
            throw new InvalidOperationException("未登录");
        }

        try
        {
            var encodedKeyword = HttpUtility.UrlEncode(keyword);
            var encodedDir = HttpUtility.UrlEncode(dir);
            var rec = recursion ? 1 : 0;

            var url = $"{API_BASE_URL}/xpan/file?method=search&access_token={_accessToken}&key={encodedKeyword}&dir={encodedDir}&recursion={rec}&page=1&num=100&web=1";

            var response = await _httpClient.GetAsync(url);
            if (!response.IsSuccessStatusCode)
            {
                return new List<BaiduNetdiskFile>();
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            if (!result.TryGetProperty("list", out var list))
            {
                return new List<BaiduNetdiskFile>();
            }

            var files = new List<BaiduNetdiskFile>();

            foreach (var item in list.EnumerateArray())
            {
                var file = new BaiduNetdiskFile
                {
                    FsId = item.GetProperty("fs_id").GetInt64(),
                    Path = item.GetProperty("path").GetString() ?? "",
                    ServerFilename = item.GetProperty("server_filename").GetString() ?? "",
                    IsDir = item.GetProperty("isdir").GetInt32() == 1,
                    Size = item.GetProperty("size").GetInt64(),
                    ModifyTime = DateTimeOffset.FromUnixTimeSeconds(item.GetProperty("server_mtime").GetInt64()).DateTime,
                    Category = item.TryGetProperty("category", out var cat) ? cat.GetInt32() : 0
                };

                if (item.TryGetProperty("md5", out var md5))
                {
                    file.Md5 = md5.GetString();
                }

                files.Add(file);
            }

            return files;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"搜索文件失败: {ex.Message}");
            return new List<BaiduNetdiskFile>();
        }
    }

    /// <summary>
    /// 获取文件下载地址
    /// </summary>
    public async Task<string?> GetDownloadUrlAsync(long fsId, string path)
    {
        if (string.IsNullOrEmpty(_accessToken))
        {
            throw new InvalidOperationException("未登录");
        }

        try
        {
            var encodedPath = HttpUtility.UrlEncode(path);
            var url = $"{API_BASE_URL}/xpan/file?method=filemetas&access_token={_accessToken}&fsids=[{fsId}]&dlink=1";

            var response = await _httpClient.GetAsync(url);
            if (!response.IsSuccessStatusCode)
            {
                return null;
            }

            var result = await response.Content.ReadFromJsonAsync<JsonElement>();
            if (!result.TryGetProperty("list", out var list) || list.GetArrayLength() == 0)
            {
                return null;
            }

            var fileInfo = list[0];
            if (fileInfo.TryGetProperty("dlink", out var dlink))
            {
                var dlinkUrl = dlink.GetString();
                if (!string.IsNullOrEmpty(dlinkUrl))
                {
                    // 百度网盘下载链接需要添加access_token
                    return $"{dlinkUrl}&access_token={_accessToken}";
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
    /// 获取视频流播放地址
    /// </summary>
    public async Task<Dictionary<string, string>> GetVideoStreamUrlsAsync(long fsId, string path)
    {
        if (string.IsNullOrEmpty(_accessToken))
        {
            throw new InvalidOperationException("未登录");
        }

        var urls = new Dictionary<string, string>();

        try
        {
            var encodedPath = HttpUtility.UrlEncode(path);
            var url = $"{API_BASE_URL}/xpan/file?method=streaming&access_token={_accessToken}&type=M3U8_AUTO_480&path={encodedPath}";

            // 获取不同清晰度的播放地址
            var qualities = new Dictionary<string, string>
            {
                { "流畅", "M3U8_AUTO_480" },
                { "高清", "M3U8_AUTO_720" },
                { "超清", "M3U8_AUTO_1080" },
                { "原画", "M3U8_AUTO_ORIGIN" }
            };

            foreach (var quality in qualities)
            {
                try
                {
                    var qualityUrl = $"{API_BASE_URL}/xpan/file?method=streaming&access_token={_accessToken}&type={quality.Value}&path={encodedPath}";
                    var response = await _httpClient.GetAsync(qualityUrl);

                    if (response.IsSuccessStatusCode)
                    {
                        var result = await response.Content.ReadAsStringAsync();
                        if (!string.IsNullOrEmpty(result) && result.Contains("http"))
                        {
                            urls[quality.Key] = result.Trim('"');
                        }
                    }
                }
                catch
                {
                    // 跳过不支持的清晰度
                }
            }

            // 如果流媒体方式失败，尝试获取直接下载链接
            if (urls.Count == 0)
            {
                var downloadUrl = await GetDownloadUrlAsync(fsId, path);
                if (!string.IsNullOrEmpty(downloadUrl))
                {
                    urls["原画"] = downloadUrl;
                }
            }

            return urls;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取视频流地址失败: {ex.Message}");
            return urls;
        }
    }

    /// <summary>
    /// 检查是否已登录
    /// </summary>
    public bool IsLoggedIn()
    {
        return !string.IsNullOrEmpty(_accessToken);
    }

    /// <summary>
    /// 获取用户信息
    /// </summary>
    public async Task<JsonElement?> GetUserInfoAsync()
    {
        if (string.IsNullOrEmpty(_accessToken))
        {
            throw new InvalidOperationException("未登录");
        }

        try
        {
            var response = await _httpClient.GetAsync(
                $"{API_BASE_URL}/xpan/nas?method=uinfo&access_token={_accessToken}");

            if (!response.IsSuccessStatusCode)
            {
                return null;
            }

            return await response.Content.ReadFromJsonAsync<JsonElement>();
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取用户信息失败: {ex.Message}");
            return null;
        }
    }
}

using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

public interface IXunleiService
{
    Task<bool> LoginAsync(string username, string password);
    Task<bool> LoginWithCookieAsync(string cookie);
    Task<List<XunleiFile>> GetFilesAsync(string parentId = "0");
    Task<List<XunleiFile>> SearchFilesAsync(string keyword);
    Task<string> GetDownloadUrlAsync(string fileId);
    Task<XunleiUserInfo?> GetUserInfoAsync();
    bool IsLoggedIn { get; }
}

public class XunleiFile
{
    public string Id { get; set; } = string.Empty;
    public string Name { get; set; } = string.Empty;
    public string ParentId { get; set; } = string.Empty;
    public bool IsDirectory { get; set; }
    public long Size { get; set; }
    public DateTime CreatedAt { get; set; }
    public DateTime ModifiedAt { get; set; }
    public string? MimeType { get; set; }
    public string? Hash { get; set; }
}

public class XunleiUserInfo
{
    public string UserId { get; set; } = string.Empty;
    public string Username { get; set; } = string.Empty;
    public long TotalSpace { get; set; }
    public long UsedSpace { get; set; }
    public bool IsVip { get; set; }
}

public class XunleiService : IXunleiService
{
    private readonly HttpClient _httpClient;
    private string? _accessToken;
    private string? _cookie;
    private const string ApiBase = "https://api-pan.xunlei.com/drive/v1";

    public bool IsLoggedIn => !string.IsNullOrEmpty(_accessToken) || !string.IsNullOrEmpty(_cookie);

    public XunleiService(HttpClient httpClient)
    {
        _httpClient = httpClient;
        _httpClient.DefaultRequestHeaders.Add("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
    }

    public async Task<bool> LoginAsync(string username, string password)
    {
        try
        {
            // 迅雷网盘登录API
            var loginUrl = "https://xluser-ssl.xunlei.com/v1/shield/captcha/init";

            var loginData = new
            {
                username,
                password = ComputePasswordHash(password),
                captcha_token = "",
                client_id = "Xqp0kJBXWhwaTpB6",
                client_secret = "",
                device_id = Guid.NewGuid().ToString("N")
            };

            var content = new StringContent(
                JsonSerializer.Serialize(loginData),
                Encoding.UTF8,
                "application/json");

            var response = await _httpClient.PostAsync(loginUrl, content);
            var responseText = await response.Content.ReadAsStringAsync();

            if (response.IsSuccessStatusCode)
            {
                var result = JsonSerializer.Deserialize<JsonElement>(responseText);

                if (result.TryGetProperty("token_type", out var tokenType) &&
                    result.TryGetProperty("access_token", out var accessToken))
                {
                    _accessToken = accessToken.GetString();
                    _httpClient.DefaultRequestHeaders.Authorization =
                        new AuthenticationHeaderValue(tokenType.GetString() ?? "Bearer", _accessToken);

                    return true;
                }
            }

            return false;
        }
        catch
        {
            return false;
        }
    }

    public Task<bool> LoginWithCookieAsync(string cookie)
    {
        try
        {
            _cookie = cookie;
            _httpClient.DefaultRequestHeaders.Add("Cookie", cookie);
            return Task.FromResult(true);
        }
        catch
        {
            return Task.FromResult(false);
        }
    }

    public async Task<List<XunleiFile>> GetFilesAsync(string parentId = "0")
    {
        if (!IsLoggedIn)
        {
            throw new InvalidOperationException("Not logged in");
        }

        try
        {
            var url = $"{ApiBase}/files?parent_id={parentId}&limit=100";
            var response = await _httpClient.GetAsync(url);
            var responseText = await response.Content.ReadAsStringAsync();

            if (response.IsSuccessStatusCode)
            {
                var result = JsonSerializer.Deserialize<JsonElement>(responseText);
                var files = new List<XunleiFile>();

                if (result.TryGetProperty("files", out var filesArray))
                {
                    foreach (var file in filesArray.EnumerateArray())
                    {
                        files.Add(ParseFile(file));
                    }
                }

                return files;
            }

            return new List<XunleiFile>();
        }
        catch
        {
            return new List<XunleiFile>();
        }
    }

    public async Task<List<XunleiFile>> SearchFilesAsync(string keyword)
    {
        if (!IsLoggedIn)
        {
            throw new InvalidOperationException("Not logged in");
        }

        try
        {
            var url = $"{ApiBase}/files/search?keyword={Uri.EscapeDataString(keyword)}&limit=100";
            var response = await _httpClient.GetAsync(url);
            var responseText = await response.Content.ReadAsStringAsync();

            if (response.IsSuccessStatusCode)
            {
                var result = JsonSerializer.Deserialize<JsonElement>(responseText);
                var files = new List<XunleiFile>();

                if (result.TryGetProperty("files", out var filesArray))
                {
                    foreach (var file in filesArray.EnumerateArray())
                    {
                        files.Add(ParseFile(file));
                    }
                }

                return files;
            }

            return new List<XunleiFile>();
        }
        catch
        {
            return new List<XunleiFile>();
        }
    }

    public async Task<string> GetDownloadUrlAsync(string fileId)
    {
        if (!IsLoggedIn)
        {
            throw new InvalidOperationException("Not logged in");
        }

        try
        {
            var url = $"{ApiBase}/files/{fileId}/download";
            var response = await _httpClient.GetAsync(url);
            var responseText = await response.Content.ReadAsStringAsync();

            if (response.IsSuccessStatusCode)
            {
                var result = JsonSerializer.Deserialize<JsonElement>(responseText);

                if (result.TryGetProperty("web_link", out var webLink))
                {
                    return webLink.GetString() ?? string.Empty;
                }
            }

            return string.Empty;
        }
        catch
        {
            return string.Empty;
        }
    }

    public async Task<XunleiUserInfo?> GetUserInfoAsync()
    {
        if (!IsLoggedIn)
        {
            return null;
        }

        try
        {
            var url = $"{ApiBase}/user";
            var response = await _httpClient.GetAsync(url);
            var responseText = await response.Content.ReadAsStringAsync();

            if (response.IsSuccessStatusCode)
            {
                var result = JsonSerializer.Deserialize<JsonElement>(responseText);

                return new XunleiUserInfo
                {
                    UserId = GetStringProperty(result, "user_id"),
                    Username = GetStringProperty(result, "username"),
                    TotalSpace = GetLongProperty(result, "total_space"),
                    UsedSpace = GetLongProperty(result, "used_space"),
                    IsVip = GetBoolProperty(result, "is_vip")
                };
            }

            return null;
        }
        catch
        {
            return null;
        }
    }

    private XunleiFile ParseFile(JsonElement element)
    {
        var file = new XunleiFile
        {
            Id = GetStringProperty(element, "id"),
            Name = GetStringProperty(element, "name"),
            ParentId = GetStringProperty(element, "parent_id"),
            IsDirectory = GetStringProperty(element, "kind") == "folder",
            Size = GetLongProperty(element, "size"),
            MimeType = GetStringProperty(element, "mime_type"),
            Hash = GetStringProperty(element, "hash")
        };

        // 解析时间
        if (element.TryGetProperty("created_at", out var createdAt) &&
            DateTime.TryParse(createdAt.GetString(), out var created))
        {
            file.CreatedAt = created;
        }

        if (element.TryGetProperty("modified_at", out var modifiedAt) &&
            DateTime.TryParse(modifiedAt.GetString(), out var modified))
        {
            file.ModifiedAt = modified;
        }

        return file;
    }

    private string GetStringProperty(JsonElement element, string propertyName)
    {
        if (element.TryGetProperty(propertyName, out var property))
        {
            return property.GetString() ?? string.Empty;
        }
        return string.Empty;
    }

    private long GetLongProperty(JsonElement element, string propertyName)
    {
        if (element.TryGetProperty(propertyName, out var property))
        {
            if (property.TryGetInt64(out var value))
            {
                return value;
            }
        }
        return 0;
    }

    private bool GetBoolProperty(JsonElement element, string propertyName)
    {
        if (element.TryGetProperty(propertyName, out var property))
        {
            return property.GetBoolean();
        }
        return false;
    }

    private string ComputePasswordHash(string password)
    {
        // 迅雷密码加密算法
        // 实际实现需要根据迅雷API文档
        using var md5 = System.Security.Cryptography.MD5.Create();
        var hash = md5.ComputeHash(Encoding.UTF8.GetBytes(password));
        return Convert.ToHexString(hash).ToLowerInvariant();
    }
}

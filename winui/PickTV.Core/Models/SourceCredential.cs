namespace PickTV.Core.Models;

/// <summary>
/// 配置源凭据信息
/// </summary>
public class SourceCredential
{
    public string Url { get; set; } = string.Empty;
    public string Username { get; set; } = string.Empty;
    public string Password { get; set; } = string.Empty;
    public bool IsTrusted { get; set; }
    public DateTime CreatedAt { get; set; } = DateTime.UtcNow;
}

/// <summary>
/// 源地址解析结果
/// </summary>
public class SourceAddress
{
    public string Url { get; set; } = string.Empty;
    public string CleanUrl { get; set; } = string.Empty;
    public string Username { get; set; } = string.Empty;
    public string Password { get; set; } = string.Empty;
    public bool HasCredentials => !string.IsNullOrEmpty(Username) || !string.IsNullOrEmpty(Password);

    /// <summary>
    /// 解析包含认证信息的 URL
    /// </summary>
    public static SourceAddress Parse(string rawUrl)
    {
        if (string.IsNullOrWhiteSpace(rawUrl))
            throw new ArgumentException("URL cannot be empty", nameof(rawUrl));

        var url = rawUrl.Trim();
        var result = new SourceAddress
        {
            Url = url
        };

        try
        {
            var uri = new Uri(url);

            // 提取 UserInfo (username:password)
            if (!string.IsNullOrEmpty(uri.UserInfo))
            {
                var parts = uri.UserInfo.Split(':', 2);
                result.Username = Uri.UnescapeDataString(parts[0]);
                result.Password = parts.Length > 1 ? Uri.UnescapeDataString(parts[1]) : string.Empty;

                // 手动构建不含认证信息的 URL，避免 UriBuilder 的问题
                var scheme = uri.Scheme;
                var host = uri.Host;
                var port = uri.IsDefaultPort ? "" : $":{uri.Port}";
                var pathAndQuery = uri.PathAndQuery;
                var fragment = uri.Fragment;

                result.CleanUrl = $"{scheme}://{host}{port}{pathAndQuery}{fragment}";
            }
            else
            {
                result.CleanUrl = url;
            }
        }
        catch
        {
            // 如果 URI 解析失败，直接使用原始 URL
            result.CleanUrl = url;
        }

        return result;
    }

    /// <summary>
    /// 从 URL 中移除认证信息
    /// </summary>
    public static string RemoveCredentials(string url)
    {
        return Parse(url).CleanUrl;
    }
}

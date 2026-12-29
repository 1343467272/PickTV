using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Threading.Tasks;
using PickTV.Core.Services;

namespace PickTV.Network.Services;

public class HttpService : IHttpService
{
    private readonly HttpClient _httpClient;

    public HttpService(HttpClient httpClient)
    {
        _httpClient = httpClient;
        _httpClient.Timeout = TimeSpan.FromSeconds(30);

        // 添加必要的请求头，模拟标准浏览器行为以通过 Cloudflare 等 CDN 检查
        if (!_httpClient.DefaultRequestHeaders.Contains("User-Agent"))
        {
            _httpClient.DefaultRequestHeaders.TryAddWithoutValidation("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
        }
        if (!_httpClient.DefaultRequestHeaders.Contains("Accept"))
        {
            _httpClient.DefaultRequestHeaders.TryAddWithoutValidation("Accept", "*/*");
        }
    }

    public async Task<string> GetAsync(string url, Dictionary<string, string>? headers = null)
    {
        return await GetWithAuthAsync(url, null, null, headers);
    }

    public async Task<string> GetWithAuthAsync(string url, string? username, string? password, Dictionary<string, string>? headers = null)
    {
        using var request = CreateRequestWithAuth(HttpMethod.Get, url, username, password);

        if (headers != null)
        {
            foreach (var header in headers)
            {
                request.Headers.TryAddWithoutValidation(header.Key, header.Value);
            }
        }

        System.Diagnostics.Debug.WriteLine($"[HttpService] GET {request.RequestUri}");
        System.Diagnostics.Debug.WriteLine($"[HttpService] Authorization: {request.Headers.Authorization}");

        var response = await _httpClient.SendAsync(request);

        System.Diagnostics.Debug.WriteLine($"[HttpService] Response: {response.StatusCode}");

        response.EnsureSuccessStatusCode();

        return await response.Content.ReadAsStringAsync();
    }

    public async Task<byte[]> GetBytesAsync(string url)
    {
        return await GetBytesWithAuthAsync(url, null, null);
    }

    public async Task<byte[]> GetBytesWithAuthAsync(string url, string? username, string? password)
    {
        using var request = CreateRequestWithAuth(HttpMethod.Get, url, username, password);

        var response = await _httpClient.SendAsync(request);
        response.EnsureSuccessStatusCode();

        return await response.Content.ReadAsByteArrayAsync();
    }

    public async Task<string> PostAsync(string url, string content, Dictionary<string, string>? headers = null)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, url)
        {
            Content = new StringContent(content, Encoding.UTF8, "application/json")
        };

        if (headers != null)
        {
            foreach (var header in headers)
            {
                request.Headers.TryAddWithoutValidation(header.Key, header.Value);
            }
        }

        var response = await _httpClient.SendAsync(request);
        response.EnsureSuccessStatusCode();

        return await response.Content.ReadAsStringAsync();
    }

    private HttpRequestMessage CreateRequestWithAuth(HttpMethod method, string url, string? username, string? password)
    {
        // 解析 URL 以提取嵌入的认证信息
        var uri = new Uri(url);
        string cleanUrl = url;
        string? effectiveUsername = username;
        string? effectivePassword = password;

        // 如果 URL 包含 UserInfo，提取并使用它
        if (!string.IsNullOrEmpty(uri.UserInfo))
        {
            var parts = uri.UserInfo.Split(':', 2);
            effectiveUsername = Uri.UnescapeDataString(parts[0]);
            effectivePassword = parts.Length > 1 ? Uri.UnescapeDataString(parts[1]) : string.Empty;

            // 使用 UriBuilder 移除认证信息，确保 URL 格式正确
            var builder = new UriBuilder(uri)
            {
                UserName = string.Empty,
                Password = string.Empty
            };
            cleanUrl = builder.Uri.ToString();
        }

        var request = new HttpRequestMessage(method, cleanUrl);

        // 添加基本认证头
        if (!string.IsNullOrEmpty(effectiveUsername))
        {
            var authValue = Convert.ToBase64String(
                Encoding.UTF8.GetBytes($"{effectiveUsername}:{effectivePassword ?? string.Empty}"));
            request.Headers.Authorization = new AuthenticationHeaderValue("Basic", authValue);
        }

        return request;
    }
}

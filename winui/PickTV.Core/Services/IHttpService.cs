namespace PickTV.Core.Services;

/// <summary>
/// HTTP 服务接口
/// </summary>
public interface IHttpService
{
    Task<string> GetAsync(string url, Dictionary<string, string>? headers = null);
    Task<string> GetWithAuthAsync(string url, string? username, string? password, Dictionary<string, string>? headers = null);
    Task<byte[]> GetBytesAsync(string url);
    Task<byte[]> GetBytesWithAuthAsync(string url, string? username, string? password);
    Task<string> PostAsync(string url, string content, Dictionary<string, string>? headers = null);
}

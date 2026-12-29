using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace PickTV.Core.Services;

public interface ICredentialService
{
    void SaveCredential(string url, string username, string password, bool isTrusted = false);
    (string username, string password)? GetCredential(string url);
    bool IsTrusted(string url);
    void SetTrusted(string url, bool trusted);
    /// <summary>写入/更新信任标记（即使没有凭据也会落一条记录），供 Node 点播源执行许可使用。</summary>
    void SaveTrust(string url, bool trusted);
    void RemoveCredential(string url);
    List<string> ListCredentialUrls();
}

public class CredentialService : ICredentialService
{
    private readonly string _credentialsDirectory;

    public CredentialService()
    {
        var appData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        _credentialsDirectory = Path.Combine(appData, "PickTV", "credentials");
        Directory.CreateDirectory(_credentialsDirectory);
    }

    public void SaveCredential(string url, string username, string password, bool isTrusted = false)
    {
        var cleanUrl = NormalizeUrl(url);
        var key = ComputeHash(cleanUrl);
        var path = GetCredentialPath(key);

        var credential = new StoredCredential
        {
            Url = cleanUrl,
            Username = username,
            Password = password,
            IsTrusted = isTrusted,
            CreatedAt = DateTime.UtcNow
        };

        var json = JsonSerializer.Serialize(credential);
        var data = Encoding.UTF8.GetBytes(json);

        // 使用 Windows Data Protection API 加密
        var encrypted = ProtectedData.Protect(data, null, DataProtectionScope.CurrentUser);

        File.WriteAllBytes(path, encrypted);
    }

    public (string username, string password)? GetCredential(string url)
    {
        var cleanUrl = NormalizeUrl(url);
        var key = ComputeHash(cleanUrl);
        var path = GetCredentialPath(key);

        if (!File.Exists(path))
            return null;

        try
        {
            var encrypted = File.ReadAllBytes(path);
            var data = ProtectedData.Unprotect(encrypted, null, DataProtectionScope.CurrentUser);
            var json = Encoding.UTF8.GetString(data);
            var credential = JsonSerializer.Deserialize<StoredCredential>(json);

            if (credential != null)
                return (credential.Username, credential.Password);

            return null;
        }
        catch
        {
            // 解密失败，删除损坏的文件
            File.Delete(path);
            return null;
        }
    }

    public bool IsTrusted(string url)
    {
        var cleanUrl = NormalizeUrl(url);
        var key = ComputeHash(cleanUrl);
        var path = GetCredentialPath(key);

        if (!File.Exists(path))
            return false;

        try
        {
            var encrypted = File.ReadAllBytes(path);
            var data = ProtectedData.Unprotect(encrypted, null, DataProtectionScope.CurrentUser);
            var json = Encoding.UTF8.GetString(data);
            var credential = JsonSerializer.Deserialize<StoredCredential>(json);

            return credential?.IsTrusted ?? false;
        }
        catch
        {
            return false;
        }
    }

    public void SetTrusted(string url, bool trusted)
    {
        var credential = GetCredential(url);
        if (credential.HasValue)
        {
            SaveCredential(url, credential.Value.username, credential.Value.password, trusted);
        }
    }

    public void SaveTrust(string url, bool trusted)
    {
        var cleanUrl = NormalizeUrl(url);
        var key = ComputeHash(cleanUrl);
        var path = GetCredentialPath(key);

        var username = string.Empty;
        var password = string.Empty;

        if (File.Exists(path))
        {
            try
            {
                var encrypted = File.ReadAllBytes(path);
                var data = ProtectedData.Unprotect(encrypted, null, DataProtectionScope.CurrentUser);
                var existing = JsonSerializer.Deserialize<StoredCredential>(Encoding.UTF8.GetString(data));
                if (existing != null)
                {
                    username = existing.Username;
                    password = existing.Password;
                }
            }
            catch
            {
                // 记录损坏时按新建处理。
            }
        }

        SaveCredential(cleanUrl, username, password, trusted);
    }

    public void RemoveCredential(string url)
    {
        var cleanUrl = NormalizeUrl(url);
        var key = ComputeHash(cleanUrl);
        var path = GetCredentialPath(key);

        if (File.Exists(path))
            File.Delete(path);
    }

    public List<string> ListCredentialUrls()
    {
        var urls = new List<string>();

        foreach (var file in Directory.GetFiles(_credentialsDirectory, "*.cred"))
        {
            try
            {
                var encrypted = File.ReadAllBytes(file);
                var data = ProtectedData.Unprotect(encrypted, null, DataProtectionScope.CurrentUser);
                var json = Encoding.UTF8.GetString(data);
                var credential = JsonSerializer.Deserialize<StoredCredential>(json);

                if (credential != null)
                    urls.Add(credential.Url);
            }
            catch
            {
                // 忽略损坏的文件
            }
        }

        return urls;
    }

    private string NormalizeUrl(string url)
    {
        // 移除 URL 中的认证信息，只保留纯 URL
        var address = Models.SourceAddress.Parse(url);
        return address.CleanUrl;
    }

    private string ComputeHash(string input)
    {
        using var sha256 = SHA256.Create();
        var bytes = sha256.ComputeHash(Encoding.UTF8.GetBytes(input));
        return Convert.ToHexString(bytes).ToLowerInvariant();
    }

    private string GetCredentialPath(string key)
    {
        return Path.Combine(_credentialsDirectory, $"{key}.cred");
    }

    private class StoredCredential
    {
        public string Url { get; set; } = string.Empty;
        public string Username { get; set; } = string.Empty;
        public string Password { get; set; } = string.Empty;
        public bool IsTrusted { get; set; }
        public DateTime CreatedAt { get; set; }
    }
}

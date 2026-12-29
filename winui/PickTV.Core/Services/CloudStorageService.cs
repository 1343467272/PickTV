using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

/// <summary>
/// 网盘类型枚举
/// </summary>
public enum CloudStorageType
{
    AliDrive,       // 阿里云盘
    Pan115,         // 115网盘
    BaiduNetdisk,   // 百度网盘
    WebDav          // WebDAV
}

/// <summary>
/// 统一的网盘文件模型
/// </summary>
public class CloudFile
{
    public string Id { get; set; } = string.Empty;
    public string Name { get; set; } = string.Empty;
    public bool IsDirectory { get; set; }
    public long Size { get; set; }
    public DateTime UpdatedAt { get; set; }
    public string? ThumbnailUrl { get; set; }
    public CloudStorageType StorageType { get; set; }
    public object? OriginalData { get; set; } // 保存原始数据用于后续操作
}

/// <summary>
/// 网盘账户配置
/// </summary>
public class CloudStorageAccount
{
    public Guid Id { get; set; } = Guid.NewGuid();
    public CloudStorageType Type { get; set; }
    public string Name { get; set; } = string.Empty;
    public string Credential { get; set; } = string.Empty; // 存储token/cookie等凭证
    public bool IsActive { get; set; } = true;
    public DateTime CreatedAt { get; set; } = DateTime.Now;
    public DateTime? LastUsedAt { get; set; }
}

/// <summary>
/// 网盘集成统一服务
/// </summary>
public class CloudStorageService
{
    private readonly AliDriveService _aliDriveService;
    private readonly Pan115Service _pan115Service;
    private readonly BaiduNetdiskService _baiduNetdiskService;
    private readonly WebDavService _webDavService;
    private readonly List<CloudStorageAccount> _accounts = new();

    public event EventHandler<CloudStorageAccount>? AccountAdded;
    public event EventHandler<CloudStorageAccount>? AccountRemoved;

    public CloudStorageService(
        AliDriveService aliDriveService,
        Pan115Service pan115Service,
        BaiduNetdiskService baiduNetdiskService,
        WebDavService webDavService)
    {
        _aliDriveService = aliDriveService;
        _pan115Service = pan115Service;
        _baiduNetdiskService = baiduNetdiskService;
        _webDavService = webDavService;
    }

    /// <summary>
    /// 添加网盘账户
    /// </summary>
    public async Task<bool> AddAccountAsync(CloudStorageAccount account)
    {
        bool loginSuccess = false;

        switch (account.Type)
        {
            case CloudStorageType.AliDrive:
                loginSuccess = await _aliDriveService.LoginWithRefreshTokenAsync(account.Credential);
                break;

            case CloudStorageType.Pan115:
                loginSuccess = await _pan115Service.LoginWithCookieAsync(account.Credential);
                break;

            case CloudStorageType.BaiduNetdisk:
                loginSuccess = await _baiduNetdiskService.LoginWithAccessTokenAsync(account.Credential);
                break;

            case CloudStorageType.WebDav:
                // WebDAV凭证格式: url|username|password
                var parts = account.Credential.Split('|');
                if (parts.Length == 3)
                {
                    loginSuccess = await _webDavService.ConnectAsync(parts[0], parts[1], parts[2]);
                }
                break;
        }

        if (loginSuccess)
        {
            _accounts.Add(account);
            AccountAdded?.Invoke(this, account);
            return true;
        }

        return false;
    }

    /// <summary>
    /// 移除网盘账户
    /// </summary>
    public void RemoveAccount(Guid accountId)
    {
        var account = _accounts.FirstOrDefault(a => a.Id == accountId);
        if (account != null)
        {
            _accounts.Remove(account);
            AccountRemoved?.Invoke(this, account);
        }
    }

    /// <summary>
    /// 获取所有账户
    /// </summary>
    public List<CloudStorageAccount> GetAllAccounts()
    {
        return _accounts.ToList();
    }

    /// <summary>
    /// 获取指定类型的活跃账户
    /// </summary>
    public CloudStorageAccount? GetActiveAccount(CloudStorageType type)
    {
        return _accounts.FirstOrDefault(a => a.Type == type && a.IsActive);
    }

    /// <summary>
    /// 获取文件列表
    /// </summary>
    public async Task<List<CloudFile>> GetFilesAsync(CloudStorageType type, string? parentId = null)
    {
        var account = GetActiveAccount(type);
        if (account == null)
        {
            return new List<CloudFile>();
        }

        account.LastUsedAt = DateTime.Now;

        switch (type)
        {
            case CloudStorageType.AliDrive:
                var aliFiles = await _aliDriveService.GetFileListAsync(parentId);
                return aliFiles.Select(f => new CloudFile
                {
                    Id = f.FileId,
                    Name = f.Name,
                    IsDirectory = f.Type == "folder",
                    Size = f.Size,
                    UpdatedAt = f.UpdatedAt,
                    ThumbnailUrl = f.ThumbnailUrl,
                    StorageType = CloudStorageType.AliDrive,
                    OriginalData = f
                }).ToList();

            case CloudStorageType.Pan115:
                var pan115Files = await _pan115Service.GetFileListAsync(parentId);
                return pan115Files.Select(f => new CloudFile
                {
                    Id = f.FileId,
                    Name = f.Name,
                    IsDirectory = f.IsDirectory,
                    Size = f.Size,
                    UpdatedAt = f.UpdatedAt,
                    ThumbnailUrl = f.ThumbUrl,
                    StorageType = CloudStorageType.Pan115,
                    OriginalData = f
                }).ToList();

            case CloudStorageType.BaiduNetdisk:
                var baiduFiles = await _baiduNetdiskService.GetFileListAsync(parentId ?? "/");
                return baiduFiles.Select(f => new CloudFile
                {
                    Id = f.FsId.ToString(),
                    Name = f.ServerFilename,
                    IsDirectory = f.IsDir,
                    Size = f.Size,
                    UpdatedAt = f.ModifyTime,
                    ThumbnailUrl = f.ThumbUrl,
                    StorageType = CloudStorageType.BaiduNetdisk,
                    OriginalData = f
                }).ToList();

            case CloudStorageType.WebDav:
                var webdavFiles = await _webDavService.GetFilesAsync(parentId ?? "/");
                return webdavFiles.Select(f => new CloudFile
                {
                    Id = f.Href,
                    Name = f.DisplayName,
                    IsDirectory = f.IsDirectory,
                    Size = f.ContentLength,
                    UpdatedAt = f.LastModified,
                    ThumbnailUrl = null,
                    StorageType = CloudStorageType.WebDav,
                    OriginalData = f
                }).ToList();

            default:
                return new List<CloudFile>();
        }
    }

    /// <summary>
    /// 搜索文件
    /// </summary>
    public async Task<List<CloudFile>> SearchFilesAsync(CloudStorageType type, string keyword)
    {
        var account = GetActiveAccount(type);
        if (account == null)
        {
            return new List<CloudFile>();
        }

        account.LastUsedAt = DateTime.Now;

        switch (type)
        {
            case CloudStorageType.AliDrive:
                var aliFiles = await _aliDriveService.SearchFilesAsync(keyword, "video");
                return aliFiles.Select(f => new CloudFile
                {
                    Id = f.FileId,
                    Name = f.Name,
                    IsDirectory = f.Type == "folder",
                    Size = f.Size,
                    UpdatedAt = f.UpdatedAt,
                    ThumbnailUrl = f.ThumbnailUrl,
                    StorageType = CloudStorageType.AliDrive,
                    OriginalData = f
                }).ToList();

            case CloudStorageType.Pan115:
                var pan115Files = await _pan115Service.SearchFilesAsync(keyword, searchType: 1); // 1 for video
                return pan115Files.Select(f => new CloudFile
                {
                    Id = f.FileId,
                    Name = f.Name,
                    IsDirectory = f.IsDirectory,
                    Size = f.Size,
                    UpdatedAt = f.UpdatedAt,
                    ThumbnailUrl = f.ThumbUrl,
                    StorageType = CloudStorageType.Pan115,
                    OriginalData = f
                }).ToList();

            case CloudStorageType.BaiduNetdisk:
                var baiduFiles = await _baiduNetdiskService.SearchFilesAsync(keyword);
                return baiduFiles.Where(f => f.Category == 1) // 1 for video
                    .Select(f => new CloudFile
                    {
                        Id = f.FsId.ToString(),
                        Name = f.ServerFilename,
                        IsDirectory = f.IsDir,
                        Size = f.Size,
                        UpdatedAt = f.ModifyTime,
                        ThumbnailUrl = f.ThumbUrl,
                        StorageType = CloudStorageType.BaiduNetdisk,
                        OriginalData = f
                    }).ToList();

            case CloudStorageType.WebDav:
                var webdavFiles = await _webDavService.SearchFilesAsync(keyword);
                return webdavFiles.Where(f => !f.IsDirectory && IsVideoFile(f.DisplayName))
                    .Select(f => new CloudFile
                    {
                        Id = f.Href,
                        Name = f.DisplayName,
                        IsDirectory = f.IsDirectory,
                        Size = f.ContentLength,
                        UpdatedAt = f.LastModified,
                        ThumbnailUrl = null,
                        StorageType = CloudStorageType.WebDav,
                        OriginalData = f
                    }).ToList();

            default:
                return new List<CloudFile>();
        }
    }

    private bool IsVideoFile(string filename)
    {
        var videoExtensions = new[] { ".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".webm", ".m3u8", ".ts" };
        return videoExtensions.Any(ext => filename.EndsWith(ext, StringComparison.OrdinalIgnoreCase));
    }

    /// <summary>
    /// 获取视频播放地址
    /// </summary>
    public async Task<string?> GetVideoPlayUrlAsync(CloudFile file)
    {
        var account = GetActiveAccount(file.StorageType);
        if (account == null)
        {
            return null;
        }

        switch (file.StorageType)
        {
            case CloudStorageType.AliDrive:
                if (file.OriginalData is AliDriveFile aliFile)
                {
                    return await _aliDriveService.GetVideoPlayInfoAsync(aliFile.FileId);
                }
                break;

            case CloudStorageType.Pan115:
                if (file.OriginalData is Pan115File pan115File && !string.IsNullOrEmpty(pan115File.PickCode))
                {
                    return await _pan115Service.GetDownloadUrlAsync(pan115File.PickCode);
                }
                break;

            case CloudStorageType.BaiduNetdisk:
                if (file.OriginalData is BaiduNetdiskFile baiduFile)
                {
                    var urls = await _baiduNetdiskService.GetVideoStreamUrlsAsync(baiduFile.FsId, baiduFile.Path);
                    // 优先返回超清，其次高清，最后原画
                    if (urls.TryGetValue("超清", out var url1080))
                        return url1080;
                    if (urls.TryGetValue("高清", out var url720))
                        return url720;
                    if (urls.TryGetValue("原画", out var urlOrigin))
                        return urlOrigin;
                    return urls.Values.FirstOrDefault();
                }
                break;

            case CloudStorageType.WebDav:
                if (file.OriginalData is WebDavFile webdavFile)
                {
                    return _webDavService.GetFileUrl(webdavFile.Href);
                }
                break;
        }

        return null;
    }

    /// <summary>
    /// 获取视频所有清晰度播放地址
    /// </summary>
    public async Task<Dictionary<string, string>> GetVideoPlayUrlsAsync(CloudFile file)
    {
        var urls = new Dictionary<string, string>();
        var account = GetActiveAccount(file.StorageType);
        if (account == null)
        {
            return urls;
        }

        switch (file.StorageType)
        {
            case CloudStorageType.AliDrive:
                if (file.OriginalData is AliDriveFile aliFile)
                {
                    var url = await _aliDriveService.GetVideoPlayInfoAsync(aliFile.FileId);
                    if (!string.IsNullOrEmpty(url))
                    {
                        urls["原画"] = url;
                    }
                }
                break;

            case CloudStorageType.Pan115:
                if (file.OriginalData is Pan115File pan115File && !string.IsNullOrEmpty(pan115File.PickCode))
                {
                    urls = await _pan115Service.GetVideoPlayUrlsAsync(pan115File.PickCode);
                }
                break;

            case CloudStorageType.BaiduNetdisk:
                if (file.OriginalData is BaiduNetdiskFile baiduFile)
                {
                    urls = await _baiduNetdiskService.GetVideoStreamUrlsAsync(baiduFile.FsId, baiduFile.Path);
                }
                break;
        }

        return urls;
    }
}

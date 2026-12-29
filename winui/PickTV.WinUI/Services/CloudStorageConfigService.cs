using PickTV.Core.Services;
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.Json;
using System.Threading.Tasks;

namespace PickTV.WinUI.Services;

/// <summary>
/// 网盘账户配置持久化服务
/// </summary>
public class CloudStorageConfigService
{
    private readonly string _configFilePath;
    private readonly CloudStorageService _cloudStorageService;

    public CloudStorageConfigService(CloudStorageService cloudStorageService)
    {
        _cloudStorageService = cloudStorageService;

        var appDataPath = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var configDir = Path.Combine(appDataPath, "PickTV", "Config");
        Directory.CreateDirectory(configDir);
        _configFilePath = Path.Combine(configDir, "cloud_storage_accounts.json");
    }

    /// <summary>
    /// 保存所有账户配置
    /// </summary>
    public async Task SaveAccountsAsync()
    {
        try
        {
            var accounts = _cloudStorageService.GetAllAccounts();
            var json = JsonSerializer.Serialize(accounts, new JsonSerializerOptions
            {
                WriteIndented = true
            });

            await File.WriteAllTextAsync(_configFilePath, json);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"保存账户配置失败: {ex.Message}");
        }
    }

    /// <summary>
    /// 加载所有账户配置
    /// </summary>
    public async Task LoadAccountsAsync()
    {
        try
        {
            if (!File.Exists(_configFilePath))
            {
                return;
            }

            var json = await File.ReadAllTextAsync(_configFilePath);
            var accounts = JsonSerializer.Deserialize<List<CloudStorageAccount>>(json);

            if (accounts != null)
            {
                foreach (var account in accounts)
                {
                    await _cloudStorageService.AddAccountAsync(account);
                }
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"加载账户配置失败: {ex.Message}");
        }
    }

    /// <summary>
    /// 添加账户并保存
    /// </summary>
    public async Task<bool> AddAndSaveAccountAsync(CloudStorageAccount account)
    {
        var success = await _cloudStorageService.AddAccountAsync(account);
        if (success)
        {
            await SaveAccountsAsync();
        }
        return success;
    }

    /// <summary>
    /// 移除账户并保存
    /// </summary>
    public async Task RemoveAndSaveAccountAsync(Guid accountId)
    {
        _cloudStorageService.RemoveAccount(accountId);
        await SaveAccountsAsync();
    }
}

using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

public interface ISubscriptionShareService
{
    Task<string> ExportSubscriptionAsync(List<string> siteKeys, string exportFormat = "json");
    Task<SubscriptionShareInfo> CreateShareLinkAsync(List<string> siteKeys, TimeSpan? expiration = null);
    Task<List<Site>> ImportSubscriptionAsync(string content, string format = "json");
    Task<bool> ValidateShareLinkAsync(string shareCode);
    Task<List<Site>> LoadSharedSubscriptionAsync(string shareCode);
}

public class SubscriptionShareInfo
{
    public string ShareCode { get; set; } = string.Empty;
    public string ShareUrl { get; set; } = string.Empty;
    public DateTime CreatedAt { get; set; }
    public DateTime? ExpiresAt { get; set; }
    public int SiteCount { get; set; }
}

public class SubscriptionShareService : ISubscriptionShareService
{
    private readonly IDatabaseService _databaseService;
    private readonly string _shareDirectory;

    public SubscriptionShareService(IDatabaseService databaseService)
    {
        _databaseService = databaseService;

        var localData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        _shareDirectory = Path.Combine(localData, "PickTV", "shares");

        if (!Directory.Exists(_shareDirectory))
        {
            Directory.CreateDirectory(_shareDirectory);
        }
    }

    public async Task<string> ExportSubscriptionAsync(List<string> siteKeys, string exportFormat = "json")
    {
        var allSites = await _databaseService.GetSitesAsync();
        var selectedSites = allSites.Where(s => siteKeys.Contains(s.Key)).ToList();

        if (selectedSites.Count == 0)
        {
            throw new ArgumentException("No sites found for export");
        }

        return exportFormat.ToLower() switch
        {
            "json" => ExportAsJson(selectedSites),
            "xml" => ExportAsXml(selectedSites),
            "txt" => ExportAsTxt(selectedSites),
            _ => throw new ArgumentException($"Unsupported export format: {exportFormat}")
        };
    }

    public async Task<SubscriptionShareInfo> CreateShareLinkAsync(List<string> siteKeys, TimeSpan? expiration = null)
    {
        var content = await ExportSubscriptionAsync(siteKeys, "json");
        var shareCode = GenerateShareCode();

        var shareInfo = new SubscriptionShareInfo
        {
            ShareCode = shareCode,
            ShareUrl = $"picktv://share/{shareCode}",
            CreatedAt = DateTime.UtcNow,
            ExpiresAt = expiration.HasValue ? DateTime.UtcNow.Add(expiration.Value) : null,
            SiteCount = siteKeys.Count
        };

        // 保存分享数据
        var sharePath = Path.Combine(_shareDirectory, $"{shareCode}.json");
        var shareData = new
        {
            info = shareInfo,
            content = content
        };

        await File.WriteAllTextAsync(sharePath, JsonSerializer.Serialize(shareData));

        return shareInfo;
    }

    public async Task<List<Site>> ImportSubscriptionAsync(string content, string format = "json")
    {
        return format.ToLower() switch
        {
            "json" => await ImportFromJsonAsync(content),
            "xml" => await ImportFromXmlAsync(content),
            "txt" => await ImportFromTxtAsync(content),
            _ => throw new ArgumentException($"Unsupported import format: {format}")
        };
    }

    public async Task<bool> ValidateShareLinkAsync(string shareCode)
    {
        var sharePath = Path.Combine(_shareDirectory, $"{shareCode}.json");

        if (!File.Exists(sharePath))
        {
            return false;
        }

        try
        {
            var content = await File.ReadAllTextAsync(sharePath);
            var shareData = JsonSerializer.Deserialize<JsonElement>(content);

            // 检查是否过期
            if (shareData.TryGetProperty("info", out var info))
            {
                if (info.TryGetProperty("ExpiresAt", out var expiresAt))
                {
                    var expiryDate = expiresAt.GetDateTime();
                    if (expiryDate < DateTime.UtcNow)
                    {
                        return false;
                    }
                }
            }

            return true;
        }
        catch
        {
            return false;
        }
    }

    public async Task<List<Site>> LoadSharedSubscriptionAsync(string shareCode)
    {
        if (!await ValidateShareLinkAsync(shareCode))
        {
            throw new InvalidOperationException("Share link is invalid or expired");
        }

        var sharePath = Path.Combine(_shareDirectory, $"{shareCode}.json");
        var content = await File.ReadAllTextAsync(sharePath);
        var shareData = JsonSerializer.Deserialize<JsonElement>(content);

        if (shareData.TryGetProperty("content", out var contentElement))
        {
            var sitesJson = contentElement.GetString() ?? string.Empty;
            return await ImportFromJsonAsync(sitesJson);
        }

        throw new InvalidOperationException("Invalid share data");
    }

    private string ExportAsJson(List<Site> sites)
    {
        var exportData = sites.Select(s => new
        {
            s.Key,
            s.Name,
            s.Type,
            s.Api,
            s.Ext,
            s.Searchable,
            s.Categories
        });

        return JsonSerializer.Serialize(exportData, new JsonSerializerOptions
        {
            WriteIndented = true,
            Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping
        });
    }

    private string ExportAsXml(List<Site> sites)
    {
        var sb = new StringBuilder();
        sb.AppendLine("<?xml version=\"1.0\" encoding=\"utf-8\"?>");
        sb.AppendLine("<sites>");

        foreach (var site in sites)
        {
            sb.AppendLine("  <site>");
            sb.AppendLine($"    <key>{site.Key}</key>");
            sb.AppendLine($"    <name>{site.Name}</name>");
            sb.AppendLine($"    <type>{site.Type}</type>");
            sb.AppendLine($"    <api>{site.Api}</api>");
            if (!string.IsNullOrEmpty(site.Ext))
                sb.AppendLine($"    <ext>{site.Ext}</ext>");
            sb.AppendLine($"    <searchable>{site.Searchable}</searchable>");
            sb.AppendLine("  </site>");
        }

        sb.AppendLine("</sites>");
        return sb.ToString();
    }

    private string ExportAsTxt(List<Site> sites)
    {
        var sb = new StringBuilder();
        sb.AppendLine("# PickTV 订阅列表");
        sb.AppendLine($"# 导出时间: {DateTime.Now}");
        sb.AppendLine($"# 站点数量: {sites.Count}");
        sb.AppendLine();

        foreach (var site in sites)
        {
            sb.AppendLine($"名称: {site.Name}");
            sb.AppendLine($"类型: {site.Type}");
            sb.AppendLine($"接口: {site.Api}");
            if (!string.IsNullOrEmpty(site.Ext))
                sb.AppendLine($"扩展: {site.Ext}");
            sb.AppendLine();
        }

        return sb.ToString();
    }

    private async Task<List<Site>> ImportFromJsonAsync(string content)
    {
        try
        {
            var sites = JsonSerializer.Deserialize<List<Site>>(content);
            return sites ?? new List<Site>();
        }
        catch
        {
            throw new InvalidOperationException("Invalid JSON format");
        }
    }

    private Task<List<Site>> ImportFromXmlAsync(string content)
    {
        // XML解析实现
        throw new NotImplementedException("XML import not implemented yet");
    }

    private Task<List<Site>> ImportFromTxtAsync(string content)
    {
        // TXT解析实现
        throw new NotImplementedException("TXT import not implemented yet");
    }

    private string GenerateShareCode()
    {
        var bytes = new byte[8];
        using (var rng = RandomNumberGenerator.Create())
        {
            rng.GetBytes(bytes);
        }
        return Convert.ToBase64String(bytes)
            .Replace("+", "")
            .Replace("/", "")
            .Replace("=", "")
            .Substring(0, 10);
    }
}

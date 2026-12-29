using System;
using System.Collections.Generic;
using System.Linq;
using System.Net.Http;
using System.Text.Json;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

/// <summary>
/// 弹幕信息
/// </summary>
public class Danmaku
{
    public string Id { get; set; } = string.Empty;
    public string Text { get; set; } = string.Empty;
    public double Time { get; set; } // 出现时间（秒）
    public int Type { get; set; } // 类型：1-滚动，4-底部，5-顶部
    public int FontSize { get; set; } = 25;
    public string Color { get; set; } = "#FFFFFF";
    public DateTime Timestamp { get; set; }
    public string UserId { get; set; } = string.Empty;
}

/// <summary>
/// 弹幕配置
/// </summary>
public class DanmakuConfig
{
    public bool Enabled { get; set; } = true;
    public double Opacity { get; set; } = 0.8;
    public double Speed { get; set; } = 1.0;
    public int FontSize { get; set; } = 25;
    public int MaxOnScreen { get; set; } = 50;
    public bool ShowTopDanmaku { get; set; } = true;
    public bool ShowBottomDanmaku { get; set; } = true;
    public bool ShowScrollDanmaku { get; set; } = true;
    public List<string> BlockedWords { get; set; } = new();
    public List<string> BlockedUsers { get; set; } = new();
}

/// <summary>
/// 弹幕服务
/// </summary>
public class DanmakuService
{
    private readonly HttpClient _httpClient;
    private readonly List<Danmaku> _danmakuCache = new();
    private DanmakuConfig _config = new();

    public DanmakuConfig Config => _config;

    public event EventHandler<Danmaku>? DanmakuReceived;
    public event EventHandler<DanmakuConfig>? ConfigChanged;

    public DanmakuService(HttpClient httpClient)
    {
        _httpClient = httpClient;
    }

    /// <summary>
    /// 从URL加载弹幕
    /// </summary>
    public async Task<List<Danmaku>> LoadDanmakuAsync(string url)
    {
        try
        {
            // 尝试从不同的弹幕源加载
            if (url.Contains("bilibili.com"))
            {
                return await LoadBiliBiliDanmakuAsync(url);
            }
            else if (url.Contains("acfun.cn"))
            {
                return await LoadAcFunDanmakuAsync(url);
            }
            else
            {
                // 通用弹幕格式
                return await LoadGenericDanmakuAsync(url);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"加载弹幕失败: {ex.Message}");
            return new List<Danmaku>();
        }
    }

    /// <summary>
    /// 获取指定时间范围的弹幕
    /// </summary>
    public List<Danmaku> GetDanmakuByTimeRange(double startTime, double endTime)
    {
        return FilterDanmaku(_danmakuCache
            .Where(d => d.Time >= startTime && d.Time <= endTime)
            .ToList());
    }

    /// <summary>
    /// 发送弹幕
    /// </summary>
    public async Task<bool> SendDanmakuAsync(string text, double time, int type = 1, string color = "#FFFFFF")
    {
        try
        {
            var danmaku = new Danmaku
            {
                Id = Guid.NewGuid().ToString(),
                Text = text,
                Time = time,
                Type = type,
                Color = color,
                Timestamp = DateTime.Now,
                UserId = "local"
            };

            _danmakuCache.Add(danmaku);
            DanmakuReceived?.Invoke(this, danmaku);

            return true;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"发送弹幕失败: {ex.Message}");
            return false;
        }
    }

    /// <summary>
    /// 更新配置
    /// </summary>
    public void UpdateConfig(DanmakuConfig config)
    {
        _config = config;
        ConfigChanged?.Invoke(this, config);
    }

    /// <summary>
    /// 过滤弹幕
    /// </summary>
    private List<Danmaku> FilterDanmaku(List<Danmaku> danmakuList)
    {
        return danmakuList
            .Where(d => !_config.BlockedUsers.Contains(d.UserId))
            .Where(d => !_config.BlockedWords.Any(word => d.Text.Contains(word, StringComparison.OrdinalIgnoreCase)))
            .Where(d => _config.Enabled)
            .Where(d => (d.Type == 1 && _config.ShowScrollDanmaku) ||
                       (d.Type == 4 && _config.ShowBottomDanmaku) ||
                       (d.Type == 5 && _config.ShowTopDanmaku))
            .ToList();
    }

    /// <summary>
    /// 加载B站弹幕
    /// </summary>
    private async Task<List<Danmaku>> LoadBiliBiliDanmakuAsync(string url)
    {
        // B站弹幕API格式
        // 这里需要根据实际B站API实现
        // 示例实现
        return new List<Danmaku>();
    }

    /// <summary>
    /// 加载A站弹幕
    /// </summary>
    private async Task<List<Danmaku>> LoadAcFunDanmakuAsync(string url)
    {
        // A站弹幕API格式
        return new List<Danmaku>();
    }

    /// <summary>
    /// 加载通用格式弹幕
    /// </summary>
    private async Task<List<Danmaku>> LoadGenericDanmakuAsync(string url)
    {
        try
        {
            var response = await _httpClient.GetStringAsync(url);
            var danmakuList = new List<Danmaku>();

            // 尝试解析JSON格式
            try
            {
                var json = JsonDocument.Parse(response);
                if (json.RootElement.TryGetProperty("danmaku", out var danmakuArray))
                {
                    foreach (var item in danmakuArray.EnumerateArray())
                    {
                        try
                        {
                            var danmaku = new Danmaku
                            {
                                Id = Guid.NewGuid().ToString(),
                                Text = GetJsonString(item, "text"),
                                Time = GetJsonDouble(item, "time"),
                                Type = GetJsonInt(item, "type"),
                                Color = GetJsonString(item, "color") ?? "#FFFFFF",
                                Timestamp = DateTime.Now
                            };

                            danmakuList.Add(danmaku);
                        }
                        catch
                        {
                            // 忽略单个弹幕解析错误
                        }
                    }
                }
            }
            catch
            {
                // JSON解析失败，可能是XML或其他格式
            }

            _danmakuCache.Clear();
            _danmakuCache.AddRange(danmakuList);

            return danmakuList;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"加载通用弹幕失败: {ex.Message}");
            return new List<Danmaku>();
        }
    }

    private string? GetJsonString(JsonElement element, string propertyName)
    {
        if (element.TryGetProperty(propertyName, out var property))
        {
            return property.ValueKind == JsonValueKind.String ? property.GetString() : property.ToString();
        }
        return null;
    }

    private double GetJsonDouble(JsonElement element, string propertyName)
    {
        if (element.TryGetProperty(propertyName, out var property))
        {
            if (property.ValueKind == JsonValueKind.Number)
                return property.GetDouble();
            if (property.ValueKind == JsonValueKind.String && double.TryParse(property.GetString(), out var value))
                return value;
        }
        return 0;
    }

    private int GetJsonInt(JsonElement element, string propertyName)
    {
        if (element.TryGetProperty(propertyName, out var property))
        {
            if (property.ValueKind == JsonValueKind.Number)
                return property.GetInt32();
            if (property.ValueKind == JsonValueKind.String && int.TryParse(property.GetString(), out var value))
                return value;
        }
        return 1; // 默认滚动弹幕
    }

    /// <summary>
    /// 清空弹幕缓存
    /// </summary>
    public void Clear()
    {
        _danmakuCache.Clear();
    }

    /// <summary>
    /// 添加屏蔽词
    /// </summary>
    public void AddBlockedWord(string word)
    {
        if (!_config.BlockedWords.Contains(word))
        {
            _config.BlockedWords.Add(word);
            ConfigChanged?.Invoke(this, _config);
        }
    }

    /// <summary>
    /// 移除屏蔽词
    /// </summary>
    public void RemoveBlockedWord(string word)
    {
        if (_config.BlockedWords.Remove(word))
        {
            ConfigChanged?.Invoke(this, _config);
        }
    }

    /// <summary>
    /// 屏蔽用户
    /// </summary>
    public void BlockUser(string userId)
    {
        if (!_config.BlockedUsers.Contains(userId))
        {
            _config.BlockedUsers.Add(userId);
            ConfigChanged?.Invoke(this, _config);
        }
    }
}

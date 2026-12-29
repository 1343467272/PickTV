using PickTV.Core.Models;

namespace PickTV.Player.Services;

public interface IDanmakuService
{
    Task<List<DanmakuEntry>> LoadDanmakuAsync(string url);
    Task<List<DanmakuEntry>> ParseDanmakuXmlAsync(string xml);
}

public class DanmakuService : IDanmakuService
{
    public async Task<List<DanmakuEntry>> LoadDanmakuAsync(string url)
    {
        using var httpClient = new HttpClient();
        var xml = await httpClient.GetStringAsync(url);
        return await ParseDanmakuXmlAsync(xml);
    }

    public async Task<List<DanmakuEntry>> ParseDanmakuXmlAsync(string xml)
    {
        var entries = new List<DanmakuEntry>();

        // 简化的弹幕解析（实际需要完整的XML解析）
        // TODO: 实现完整的bilibili弹幕XML解析

        await Task.CompletedTask;
        return entries;
    }
}

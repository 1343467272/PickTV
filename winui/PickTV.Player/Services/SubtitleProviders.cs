using System;
using System.Collections.Generic;
using System.Linq;
using System.Net.Http;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Player.Services;

/// <summary>一个在线字幕来源的静态描述（用于来源选择、key 引导与申请地址）。</summary>
public sealed record SubtitleSourceInfo(string Id, string Label, bool RequiresKey, string SignUpUrl, string KeyHint)
{
    /// <summary>key 输入框标题。</summary>
    public string KeyLabel => RequiresKey ? Label + " API Key" : Label + "（无需 Key）";

    /// <summary>未配置 key 时的引导文案（含申请地址）。</summary>
    public string KeyGuide => RequiresKey
        ? $"未配置 {Label} Key：请在下方填写{KeyHint}，申请地址 {SignUpUrl}"
        : $"{Label} 无需 Key，可直接搜索";
}

/// <summary>一页搜索结果：<paramref name="NextPos"/> 传给下一次搜索，<paramref name="HasMore"/> 决定是否显示“加载更多”。</summary>
public sealed record SubtitleSearchPage(IReadOnlyList<SubtitleSearchItem> Items, int NextPos, bool HasMore)
{
    public static SubtitleSearchPage Empty(int nextPos) => new(Array.Empty<SubtitleSearchItem>(), nextPos, false);
}

/// <summary>展开一条搜索结果后的结果；<paramref name="Notice"/> 用于额度等一次性提示。</summary>
public sealed record SubtitleOpenResult(IReadOnlyList<SubtitleSearchItem> Items, string? Notice = null);

/// <summary>
/// 在线字幕来源（与安卓端 provider 语义一致：只负责“搜索 / 展开条目”，
/// 下载与解压统一交给 <see cref="SubtitleSearchService"/>，保证 zip 解压等行为只有一份实现）。
/// </summary>
public interface ISubtitleProvider
{
    SubtitleSourceInfo Info { get; }

    /// <param name="pos">分页游标：assrt 为结果偏移量，OpenSubtitles/SubDL 为页码（从 0 开始）。</param>
    Task<SubtitleSearchPage> SearchAsync(string keyword, int pos, string? key, CancellationToken ct = default);

    /// <summary>点击一条搜索结果：返回可选文件（assrt 详情），或补全下载地址后的条目。</summary>
    Task<SubtitleOpenResult> OpenAsync(SubtitleSearchItem item, string? key, CancellationToken ct = default);

    /// <summary>
    /// 下载该来源文件时需要携带的请求头（默认不带）。
    /// Jimaku 的文件链接与 API 共用 bearer token，必须覆盖此方法。
    /// </summary>
    IReadOnlyDictionary<string, string> BuildDownloadHeaders(string? key) => EmptyDownloadHeaders;

    private static readonly IReadOnlyDictionary<string, string> EmptyDownloadHeaders = new Dictionary<string, string>(0);
}

/// <summary>所有可用来源的注册表（列表顺序即 UI 顺序，assrt 保持默认）。</summary>
public sealed class SubtitleProviderRegistry
{
    private readonly List<ISubtitleProvider> _providers;

    public SubtitleProviderRegistry(IEnumerable<ISubtitleProvider> providers)
    {
        _providers = providers.ToList();
        if (_providers.Count == 0)
        {
            throw new ArgumentException("至少需要一个字幕来源", nameof(providers));
        }
    }

    /// <summary>内置来源：assrt + OpenSubtitles REST v1 + SubDL + Jimaku + OpenSubtitles XML-RPC（无 Key）。</summary>
    public static SubtitleProviderRegistry CreateDefault(HttpClient http, SubtitleSearchService? downloader = null)
    {
        var service = downloader ?? new SubtitleSearchService(http);
        return new SubtitleProviderRegistry(new ISubtitleProvider[]
        {
            new AssrtProvider(service),
            new OpenSubtitlesProvider(http),
            new SubdlProvider(http),
            new JimakuProvider(http),
            new OpenSubtitlesXmlRpcProvider(http),
        });
    }

    public IReadOnlyList<ISubtitleProvider> Providers => _providers;

    public ISubtitleProvider Default => _providers[0];

    public ISubtitleProvider? Find(string? id) =>
        string.IsNullOrWhiteSpace(id)
            ? null
            : _providers.FirstOrDefault(provider => string.Equals(provider.Info.Id, id.Trim(), StringComparison.OrdinalIgnoreCase));

    /// <summary>按 id 取来源，找不到时回退默认来源（保证旧配置不会因为来源被移除而失效）。</summary>
    public ISubtitleProvider Get(string? id) => Find(id) ?? Default;
}

/// <summary>assrt.net 来源：完全沿用原有 <see cref="SubtitleSearchService"/> 实现。</summary>
public sealed class AssrtProvider : ISubtitleProvider
{
    public static readonly SubtitleSourceInfo Source = new(
        "assrt",
        "assrt",
        RequiresKey: true,
        SignUpUrl: "https://assrt.net/user/register",
        KeyHint: "Token 可在 assrt.net 登录后于用户中心获取");

    private readonly SubtitleSearchService _service;

    public AssrtProvider(SubtitleSearchService service) => _service = service;

    public SubtitleSourceInfo Info => Source;

    public async Task<SubtitleSearchPage> SearchAsync(string keyword, int pos, string? key, CancellationToken ct = default)
    {
        var page = await _service.SearchAsync(keyword, pos, key ?? string.Empty, ct).ConfigureAwait(false);
        return new SubtitleSearchPage(
            page.Items,
            pos + page.ResultCount,
            page.ResultCount >= SubtitleSearchService.SearchCount);
    }

    public async Task<SubtitleOpenResult> OpenAsync(SubtitleSearchItem item, string? key, CancellationToken ct = default)
    {
        var details = await _service.DetailAsync(item.Id, key ?? string.Empty, ct).ConfigureAwait(false);
        return new SubtitleOpenResult(details);
    }
}

using System;
using System.Collections.Generic;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

public interface ISpiderService
{
    bool IsServerRunning { get; }

    Task InitializeAsync();
    Task StartServerAsync();
    Task StopServerAsync();
    Task RestartServerAsync();

    Task<string> LoadSiteSpiderAsync(Site site);
    Task<VodCatalogPage> GetHomeContentAsync(Site site);
    Task<VodCatalogPage> GetCategoryContentAsync(Site site, string categoryId, int page, IReadOnlyDictionary<string, string>? extend = null);
    Task<VodDetail> GetDetailAsync(Site site, string vodId);
    Task<VodSearchResult> SearchAsync(Site site, string keyword, int page);
    Task<PlayUrlResult> GetPlayUrlAsync(Site site, string flag, string playUrl);

    /// <summary>
    /// 取走 Spider 引擎排队的内置 WebView 打开请求（引擎 messageToDart(openInternalWebview)），
    /// 没有则返回 null。UI 拿到后应打开内置 WebView（例如“配置|中心”站点的 /website 页面）。
    /// </summary>
    Task<string?> TakePendingWebViewUrlAsync();

    event EventHandler<SpiderServiceEventArgs>? ServiceStarted;
    event EventHandler<SpiderServiceEventArgs>? ServiceStopped;
    event EventHandler<SpiderServiceErrorEventArgs>? ServiceError;
}

public class SpiderServiceEventArgs : EventArgs
{
    public string Message { get; init; } = string.Empty;
}

public class SpiderServiceErrorEventArgs : EventArgs
{
    public string ErrorMessage { get; init; } = string.Empty;
    public Exception? Exception { get; init; }
}

public class PlayUrlResult
{
    public string Url { get; set; } = string.Empty;
    public string ParsedUrl { get; set; } = string.Empty;
    public string Type { get; set; } = string.Empty;
    public object? Extra { get; set; }

    /// <summary>
    /// 蜘蛛返回的防盗链请求头（Referer / User-Agent / Cookie）。非网盘直链站点通常必须带上，
    /// 否则 CDN 会返回 403（对齐 AinanPlayer 的 PlayResult.Header 透传给 mpv）。
    /// </summary>
    public Dictionary<string, string>? Headers { get; set; }
}

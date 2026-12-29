using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Player.Services;

/// <summary>
/// 无需 Key 的在线字幕来源：OpenSubtitles 旧版 XML-RPC 端点（对标安卓端 OpenSubtitlesXmlRpcProvider）。
/// 空凭据 LogIn 即可拿到 token，搜索结果自带公开下载直链（常为 http 且内容是 gzip），
/// 因此应用字幕不会消耗 REST Api-Key 的每日额度。
/// 注意：这个老接口经常返回 503/506（维护中），错误状态要原样展示给用户。
/// </summary>
public sealed class OpenSubtitlesXmlRpcProvider : ISubtitleProvider
{
    public const string Endpoint = "https://api.opensubtitles.org/xml-rpc";
    public const int PageSize = 30;
    private const string Language = "en";

    public static readonly SubtitleSourceInfo Source = new(
        "opensubtitles-xmlrpc",
        "OpenSubtitles (XML-RPC)",
        RequiresKey: false,
        SignUpUrl: "",
        KeyHint: "该来源无需 Key（旧接口，维护中时可能返回 503/506）");

    private readonly HttpClient _http;
    private readonly object _tokenLock = new();
    private string _token = string.Empty;

    public OpenSubtitlesXmlRpcProvider(HttpClient http) => _http = http;

    public SubtitleSourceInfo Info => Source;

    /// <summary>与 REST 来源保持同一个 User-Agent 约定（PickTV v版本）。</summary>
    public static string BuildUserAgent() => OpenSubtitlesProvider.BuildUserAgent();

    public static string BuildLogInBody() => XmlRpc.Body(
        "LogIn",
        XmlRpc.StringParam(string.Empty) + XmlRpc.StringParam(string.Empty) +
        XmlRpc.StringParam(Language) + XmlRpc.StringParam(BuildUserAgent()));

    public static string BuildSearchBody(string token, string keyword)
    {
        var criteria = "<param><value><array><data><value><struct>" +
                       "<member><name>query</name><value><string>" + XmlRpc.Escape(keyword) + "</string></value></member>" +
                       "</struct></value></data></array></value></param>";
        var options = "<param><value><struct>" +
                      "<member><name>limit</name><value><int>" + PageSize + "</int></value></member>" +
                      "</struct></value></param>";
        return XmlRpc.Body("SearchSubtitles", XmlRpc.StringParam(token) + criteria + options);
    }

    public static void ApplyHeaders(HttpRequestMessage request)
    {
        request.Headers.TryAddWithoutValidation("User-Agent", BuildUserAgent());
        if (request.Content != null)
        {
            request.Content.Headers.TryAddWithoutValidation("Content-Type", "text/xml; charset=utf-8");
        }
    }

    public async Task<SubtitleSearchPage> SearchAsync(string keyword, int pos, string? key, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(keyword))
        {
            throw new SubtitleSearchException("请输入搜索关键字");
        }

        if (pos > 0)
        {
            // 旧接口一次返回整份结果，没有分页。
            return SubtitleSearchPage.Empty(pos);
        }

        var token = await EnsureTokenAsync(ct).ConfigureAwait(false);
        var text = await PostAsync(BuildSearchBody(token, keyword), ct).ConfigureAwait(false);
        try
        {
            return ParseSearch(text);
        }
        catch (SubtitleSearchException)
        {
            // 状态异常可能只是 token 过期/服务维护：清掉缓存，下次重新登录。
            ResetToken();
            throw;
        }
    }

    public Task<SubtitleOpenResult> OpenAsync(SubtitleSearchItem item, string? key, CancellationToken ct = default)
    {
        // 搜索结果已经带公开下载直链，无需二次请求。
        if (!item.HasUrl)
        {
            throw new SubtitleSearchException("该字幕没有可用的文件");
        }

        return Task.FromResult(new SubtitleOpenResult(new[] { item }));
    }

    /// <summary>登录并缓存 token（空凭据 + 语言 + User-Agent）。</summary>
    public async Task<string> EnsureTokenAsync(CancellationToken ct = default)
    {
        var cached = _token;
        if (!string.IsNullOrWhiteSpace(cached))
        {
            return cached;
        }

        var text = await PostAsync(BuildLogInBody(), ct).ConfigureAwait(false);
        var token = ParseToken(text);
        lock (_tokenLock)
        {
            _token = token;
        }

        return token;
    }

    /// <summary>解析登录响应：token 为空时用 status 作为可见错误。</summary>
    public static string ParseToken(string xml)
    {
        var token = XmlRpc.Member(xml, "token");
        if (!string.IsNullOrWhiteSpace(token))
        {
            return token;
        }

        var status = XmlRpc.Member(xml, "status");
        throw new SubtitleSearchException(string.IsNullOrWhiteSpace(status)
            ? "OpenSubtitles 登录失败"
            : Source.Label + "：" + status);
    }

    /// <summary>解析搜索结果：status 非 200 开头视为错误（例如 506 维护中）。</summary>
    public static SubtitleSearchPage ParseSearch(string xml)
    {
        var status = XmlRpc.Member(xml, "status");
        if (!string.IsNullOrWhiteSpace(status) && !status.StartsWith("200", StringComparison.Ordinal))
        {
            throw new SubtitleSearchException(Source.Label + "：" + status);
        }

        var items = new List<SubtitleSearchItem>();
        foreach (var record in XmlRpc.DataStructs(xml))
        {
            var link = Normalize(Get(record, "SubDownloadLink"));
            if (string.IsNullOrWhiteSpace(link))
            {
                continue;
            }

            var name = SubtitleJson.FirstNonEmpty(
                Get(record, "SubFileName"),
                Get(record, "MovieReleaseName"),
                Get(record, "MovieName"),
                Get(record, "IDSubtitle"));
            items.Add(new SubtitleSearchItem(0, string.IsNullOrWhiteSpace(name) ? "subtitle" : name, link, Get(record, "SubLanguageID")));
        }

        return new SubtitleSearchPage(items, items.Count, false);
    }

    /// <summary>旧接口的下载链接常是明文 http，统一升级为 https。</summary>
    public static string Normalize(string? link)
    {
        var value = link?.Trim() ?? string.Empty;
        return value.StartsWith("http://", StringComparison.OrdinalIgnoreCase)
            ? "https://" + value["http://".Length..]
            : value;
    }

    private void ResetToken()
    {
        lock (_tokenLock)
        {
            _token = string.Empty;
        }
    }

    private async Task<string> PostAsync(string body, CancellationToken ct)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, Endpoint)
        {
            Content = new StringContent(body, Encoding.UTF8, "text/xml")
        };
        ApplyHeaders(request);
        return await SubtitleHttp.SendAsync(_http, request, Source.Label, ct).ConfigureAwait(false);
    }

    private static string Get(Dictionary<string, string> record, string name) =>
        record.TryGetValue(name, out var value) ? value : string.Empty;
}

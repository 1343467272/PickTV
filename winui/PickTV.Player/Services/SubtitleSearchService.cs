using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net.Http;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Player.Services;

/// <summary>字幕搜索/下载失败（消息可直接展示给用户）。</summary>
public sealed class SubtitleSearchException : Exception
{
    public SubtitleSearchException(string message, Exception? inner = null) : base(message, inner)
    {
    }
}

/// <summary>assrt.net 的一条字幕（搜索结果可能只有 Id/Name/Lang，详情结果才有 Url）。</summary>
public sealed record SubtitleSearchItem(int Id, string Name, string Url, string Lang)
{
    public bool HasUrl => !string.IsNullOrWhiteSpace(Url);

    public bool IsRemote => SubtitleArchiveRules.IsRemote(Url);

    public bool IsZip => SubtitleArchiveRules.IsZip(Name, Url);

    public string DisplayText => string.IsNullOrWhiteSpace(Lang) ? Name : $"{Name} - {Lang}";

    public override string ToString() => DisplayText;
}

/// <summary>一页搜索结果（ResultCount 为接口返回的原始条数，用于判断是否还有下一页）。</summary>
public sealed record AssrtSearchPage(IReadOnlyList<SubtitleSearchItem> Items, int ResultCount);

/// <summary>下载结果：本地文件路径；若为压缩包则附带解压出的字幕文件列表。</summary>
public sealed record SubtitleDownloadResult(string LocalPath, IReadOnlyList<string> ExtractedFiles)
{
    /// <summary>可供用户选择的字幕文件（压缩包为解压结果，否则就是下载文件本身）。</summary>
    public IReadOnlyList<string> SubtitleFiles =>
        ExtractedFiles.Count > 0 ? ExtractedFiles : new[] { LocalPath };
}

/// <summary>字幕文件名的纯规则判断（无 IO，便于单测）。</summary>
public static class SubtitleArchiveRules
{
    private static readonly string[] Extensions =
    {
        ".srt", ".ass", ".ssa", ".vtt", ".ttml", ".xml", ".dfxp"
    };

    public static bool IsSupported(string? name, string? url) =>
        IsSupportedName(name) || IsSupportedName(url);

    /// <summary>可直接下载的条目：字幕文件或 zip 压缩包（下载后由调用方解压）。</summary>
    public static bool IsDownloadable(string? name, string? url) =>
        IsSupported(name, url) || IsZip(name, url);

    public static bool IsZip(string? name, string? url) =>
        HasExtension(name, ".zip") || HasExtension(url, ".zip");

    /// <summary>gzip 魔数 1f 8b（OpenSubtitles 老接口的下载内容常是 gzip，URL 未必以 .gz 结尾）。</summary>
    public static bool IsGzipHeader(ReadOnlySpan<byte> head) => head.Length >= 2 && head[0] == 0x1F && head[1] == 0x8B;

    /// <summary>zip 魔数 PK（有些来源不带 .zip 扩展名）。</summary>
    public static bool IsZipHeader(ReadOnlySpan<byte> head) => head.Length >= 2 && head[0] == 0x50 && head[1] == 0x4B;

    public static bool IsRemote(string? url) =>
        !string.IsNullOrWhiteSpace(url) &&
        (url.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
         url.StartsWith("https://", StringComparison.OrdinalIgnoreCase));

    private static bool IsSupportedName(string? text)
    {
        foreach (var extension in Extensions)
        {
            if (HasExtension(text, extension))
            {
                return true;
            }
        }

        return false;
    }

    private static bool HasExtension(string? text, string extension)
    {
        if (string.IsNullOrWhiteSpace(text))
        {
            return false;
        }

        return StripUrlSuffix(text.Trim()).EndsWith(extension, StringComparison.OrdinalIgnoreCase);
    }

    private static string StripUrlSuffix(string text)
    {
        var query = text.IndexOf('?');
        var fragment = text.IndexOf('#');
        var end = query < 0 ? text.Length : query;
        if (fragment >= 0)
        {
            end = Math.Min(end, fragment);
        }

        return end >= text.Length ? text : text[..end];
    }
}

/// <summary>
/// assrt.net v1 在线字幕搜索/详情/下载（对标安卓端 SubtitleApi）。
/// 只依赖 BCL（HttpClient + System.Text.Json + System.IO.Compression）。
/// </summary>
public sealed class SubtitleSearchService
{
    public const int SearchCount = 15;

    private const string SearchUrl = "https://api.assrt.net/v1/sub/search";
    private const string DetailUrl = "https://api.assrt.net/v1/sub/detail";
    private const long MaxDownloadBytes = 32L * 1024 * 1024;
    private const long MaxExtractedBytes = 128L * 1024 * 1024;
    private const int MaxZipEntries = 256;

    private readonly HttpClient _http;

    public SubtitleSearchService(HttpClient? httpClient = null)
    {
        _http = httpClient ?? new HttpClient { Timeout = TimeSpan.FromSeconds(30) };
    }

    /// <summary>搜索字幕；keyword 为空或 token 为空时抛 <see cref="SubtitleSearchException"/>。</summary>
    public async Task<AssrtSearchPage> SearchAsync(string keyword, int pos, string token, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(keyword))
        {
            throw new SubtitleSearchException("请输入搜索关键字");
        }

        if (string.IsNullOrWhiteSpace(token))
        {
            throw new SubtitleSearchException("未配置字幕搜索 Token");
        }

        var url = SearchUrl +
                  "?token=" + Uri.EscapeDataString(token) +
                  "&q=" + Uri.EscapeDataString(keyword.Trim()) +
                  "&cnt=" + SearchCount +
                  "&pos=" + Math.Max(0, pos) +
                  "&filelist=1";
        var text = await GetTextAsync(url, ct).ConfigureAwait(false);
        return ParseSearchResponse(text);
    }

    /// <summary>解析搜索响应（无网络依赖，便于自检/单测）。</summary>
    public static AssrtSearchPage ParseSearchResponse(string json)
    {
        var root = ParseRoot(json);
        var subtitles = ParseSubtitleArray(root);
        var items = new List<SubtitleSearchItem>();
        foreach (var subtitle in subtitles)
        {
            var id = subtitle.GetPropertyOrDefault("id").GetInt32OrDefault();
            if (id <= 0 || !HasSearchFiles(subtitle))
            {
                continue;
            }

            items.Add(new SubtitleSearchItem(
                id,
                FirstNonEmpty(
                    GetString(subtitle, "native_name"),
                    GetString(subtitle, "title"),
                    GetString(subtitle, "filename"),
                    GetString(subtitle, "videoname")),
                string.Empty,
                GetLanguage(subtitle)));
        }

        return new AssrtSearchPage(items, subtitles.Count);
    }

    /// <summary>查询某条字幕的详情文件列表（含下载 URL）。</summary>
    public async Task<IReadOnlyList<SubtitleSearchItem>> DetailAsync(int id, string token, CancellationToken ct = default)
    {
        if (id <= 0)
        {
            throw new SubtitleSearchException("字幕条目无效");
        }

        if (string.IsNullOrWhiteSpace(token))
        {
            throw new SubtitleSearchException("未配置字幕搜索 Token");
        }

        var url = DetailUrl + "?token=" + Uri.EscapeDataString(token) + "&id=" + id;
        var text = await GetTextAsync(url, ct).ConfigureAwait(false);
        return ParseDetailResponse(text);
    }

    /// <summary>解析详情响应（无网络依赖，便于自检/单测）。</summary>
    public static IReadOnlyList<SubtitleSearchItem> ParseDetailResponse(string json)
    {
        var items = new List<SubtitleSearchItem>();
        foreach (var subtitle in ParseSubtitleArray(ParseRoot(json)))
        {
            var subtitleId = subtitle.GetPropertyOrDefault("id").GetInt32OrDefault();
            var fallbackName = FirstNonEmpty(
                GetString(subtitle, "filename"),
                GetString(subtitle, "native_name"),
                GetString(subtitle, "title"),
                GetString(subtitle, "videoname"));
            var language = GetLanguage(subtitle);

            foreach (var file in GetFileList(subtitle))
            {
                var name = FirstNonEmpty(GetFileString(file, "f"), GetFileString(file, "filename"), GetFileString(file, "name"), fallbackName);
                var fileUrl = GetFileString(file, "url");
                AddDetailItem(items, subtitleId, name, fileUrl, language);
            }

            if (items.Count == 0)
            {
                AddDetailItem(items, subtitleId, fallbackName, GetString(subtitle, "url"), language);
            }
        }

        if (items.Count == 0)
        {
            throw new SubtitleSearchException("该字幕没有可用的文件");
        }

        return items;
    }

    /// <summary>
    /// 下载字幕（压缩包会自动解压）。返回本地文件路径；解压时只保留受支持的字幕文件。
    /// </summary>
    public Task<SubtitleDownloadResult> DownloadAsync(SubtitleSearchItem item, string destinationDirectory, CancellationToken ct = default) =>
        DownloadAsync(item, destinationDirectory, null, ct);

    /// <param name="headers">下载请求头；Jimaku 的文件链接需要 Authorization。</param>
    public async Task<SubtitleDownloadResult> DownloadAsync(
        SubtitleSearchItem item,
        string destinationDirectory,
        IReadOnlyDictionary<string, string>? headers,
        CancellationToken ct = default)
    {
        if (!item.HasUrl)
        {
            throw new SubtitleSearchException("字幕下载地址为空");
        }

        Directory.CreateDirectory(destinationDirectory);
        var fileName = BuildFileName(item);
        var localPath = EnsureUniquePath(Path.Combine(destinationDirectory, fileName));

        await DownloadToFileAsync(item.Url, localPath, headers, ct).ConfigureAwait(false);

        // 内容类型按魔数判断：老接口常直接返回 gzip，zip 也可能没有 .zip 扩展名。
        var header = ReadHeader(localPath);
        if (SubtitleArchiveRules.IsGzipHeader(header))
        {
            var unpacked = GunzipSubtitle(localPath, item);
            return new SubtitleDownloadResult(localPath, new[] { unpacked });
        }

        if (!SubtitleArchiveRules.IsZip(item.Name, item.Url) && !SubtitleArchiveRules.IsZipHeader(header))
        {
            return new SubtitleDownloadResult(localPath, Array.Empty<string>());
        }

        var extractDir = Path.Combine(
            destinationDirectory,
            Path.GetFileNameWithoutExtension(fileName) + "_" + Guid.NewGuid().ToString("N")[..8]);
        var extracted = ExtractSubtitleArchive(localPath, extractDir);

        if (extracted.Count == 0)
        {
            throw new SubtitleSearchException("压缩包内没有找到字幕文件");
        }

        return new SubtitleDownloadResult(localPath, extracted);
    }

    /// <summary>读取文件头若干字节（用于魔数判断）。</summary>
    private static byte[] ReadHeader(string path)
    {
        try
        {
            using var stream = File.OpenRead(path);
            var head = new byte[4];
            var read = stream.Read(head, 0, head.Length);
            return read == head.Length ? head : head[..read];
        }
        catch (IOException)
        {
            return Array.Empty<byte>();
        }
    }

    /// <summary>
    /// 展开 gzip 字幕（老接口的下载内容）。名称去掉 .gz 后缀；
    /// 目标名与下载文件同名时先写临时文件再替换，避免边读边截断。
    /// </summary>
    private static string GunzipSubtitle(string localPath, SubtitleSearchItem item)
    {
        var name = item.Name.EndsWith(".gz", StringComparison.OrdinalIgnoreCase)
            ? item.Name[..^3]
            : Path.GetFileName(localPath);
        var target = Path.Combine(Path.GetDirectoryName(localPath) ?? string.Empty, SanitizeFileName(name));
        var temporary = target + ".unpacking";
        try
        {
            SubtitleGzip.Unpack(localPath, temporary);
            if (File.Exists(target))
            {
                File.Delete(target);
            }

            File.Move(temporary, target);
        }
        catch (Exception)
        {
            TryDelete(temporary);
            throw;
        }

        return target;
    }

    /// <summary>
    /// 安全解压：限制条目数与解压总量、拒绝越界路径（zip-slip）、只保留字幕扩展名。
    /// 失败或越界时清空目录并返回空列表。
    /// </summary>
    public static IReadOnlyList<string> ExtractSubtitleArchive(string archivePath, string destinationDirectory)
    {
        var results = new List<string>();
        var root = Path.GetFullPath(destinationDirectory);
        Directory.CreateDirectory(root);
        var rootWithSeparator = root.EndsWith(Path.DirectorySeparatorChar)
            ? root
            : root + Path.DirectorySeparatorChar;

        try
        {
            using var archive = ZipFile.OpenRead(archivePath);
            var entryCount = 0;
            long totalBytes = 0;

            foreach (var entry in archive.Entries)
            {
                if (++entryCount > MaxZipEntries)
                {
                    ClearDirectory(root);
                    return Array.Empty<string>();
                }

                if (string.IsNullOrEmpty(entry.Name))
                {
                    continue; // 目录项
                }

                var target = Path.GetFullPath(Path.Combine(root, entry.FullName));
                if (!target.StartsWith(rootWithSeparator, StringComparison.OrdinalIgnoreCase))
                {
                    ClearDirectory(root);
                    return Array.Empty<string>();
                }

                if (!SubtitleArchiveRules.IsSupported(entry.Name, null))
                {
                    continue;
                }

                totalBytes += entry.Length;
                if (totalBytes > MaxExtractedBytes)
                {
                    ClearDirectory(root);
                    return Array.Empty<string>();
                }

                var parent = Path.GetDirectoryName(target);
                if (!string.IsNullOrEmpty(parent))
                {
                    Directory.CreateDirectory(parent);
                }

                entry.ExtractToFile(target, overwrite: true);
                results.Add(target);
            }
        }
        catch (Exception ex) when (ex is InvalidDataException or IOException or UnauthorizedAccessException)
        {
            ClearDirectory(root);
            return Array.Empty<string>();
        }

        return results;
    }

    private async Task<string> GetTextAsync(string url, CancellationToken ct)
    {
        try
        {
            using var response = await _http.GetAsync(url, HttpCompletionOption.ResponseContentRead, ct).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode)
            {
                throw new SubtitleSearchException("字幕接口请求失败（HTTP " + (int)response.StatusCode + "）");
            }

            var text = await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
            if (string.IsNullOrWhiteSpace(text))
            {
                throw new SubtitleSearchException("字幕接口返回为空");
            }

            return text;
        }
        catch (SubtitleSearchException)
        {
            throw;
        }
        catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException)
        {
            throw new SubtitleSearchException("字幕接口网络连接失败", ex);
        }
    }

    /// <summary>校验 status 并返回根元素（无网络依赖，便于自检/单测）。</summary>
    public static JsonElement ParseRoot(string json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            throw new SubtitleSearchException("字幕接口返回为空");
        }

        JsonDocument document;
        try
        {
            document = JsonDocument.Parse(json);
        }
        catch (JsonException ex)
        {
            throw new SubtitleSearchException("字幕接口返回格式无效", ex);
        }

        using (document)
        {
            var root = document.RootElement;
            var status = root.TryGetProperty("status", out var statusElement) && statusElement.ValueKind == JsonValueKind.Number
                ? statusElement.GetInt32()
                : 0;
            if (status != 0)
            {
                var message = FirstNonEmpty(GetString(root, "errmsg"), GetString(root, "message"));
                throw new SubtitleSearchException(string.IsNullOrWhiteSpace(message)
                    ? "字幕接口返回错误（" + status + "）"
                    : message);
            }

            // 克隆一份，避免依赖 JsonDocument 的生命周期。
            return root.Clone();
        }
    }

    private async Task DownloadToFileAsync(
        string url,
        string path,
        IReadOnlyDictionary<string, string>? headers,
        CancellationToken ct)
    {
        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Get, url);
            if (headers != null)
            {
                foreach (var header in headers)
                {
                    request.Headers.TryAddWithoutValidation(header.Key, header.Value);
                }
            }

            using var response = await _http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode)
            {
                throw new SubtitleSearchException("字幕下载失败（HTTP " + (int)response.StatusCode + "）");
            }

            await using var input = await response.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
            await using var output = File.Create(path);
            var buffer = new byte[64 * 1024];
            long total = 0;
            int read;
            while ((read = await input.ReadAsync(buffer, ct).ConfigureAwait(false)) > 0)
            {
                total += read;
                if (total > MaxDownloadBytes)
                {
                    await output.DisposeAsync().ConfigureAwait(false);
                    TryDelete(path);
                    throw new SubtitleSearchException("字幕文件超过 32 MB，已取消下载");
                }

                await output.WriteAsync(buffer.AsMemory(0, read), ct).ConfigureAwait(false);
            }
        }
        catch (SubtitleSearchException)
        {
            throw;
        }
        catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException or IOException)
        {
            TryDelete(path);
            throw new SubtitleSearchException("字幕下载失败", ex);
        }
    }

    private static List<JsonElement> ParseSubtitleArray(JsonElement root)
    {
        var results = new List<JsonElement>();
        if (!root.TryGetProperty("sub", out var sub) || sub.ValueKind != JsonValueKind.Object)
        {
            return results;
        }

        if (!sub.TryGetProperty("subs", out var subs))
        {
            return results;
        }

        if (subs.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in subs.EnumerateArray())
            {
                if (item.ValueKind == JsonValueKind.Object)
                {
                    results.Add(item.Clone());
                }
            }
        }
        else if (subs.ValueKind == JsonValueKind.Object && subs.EnumerateObject().Any())
        {
            results.Add(subs.Clone());
        }

        return results;
    }

    private static IEnumerable<JsonElement> GetFileList(JsonElement subtitle)
    {
        if (!subtitle.TryGetProperty("filelist", out var list))
        {
            yield break;
        }

        if (list.ValueKind == JsonValueKind.Array)
        {
            foreach (var file in list.EnumerateArray())
            {
                if (file.ValueKind == JsonValueKind.Object)
                {
                    yield return file;
                }
            }
        }
        else if (list.ValueKind == JsonValueKind.Object)
        {
            yield return list;
        }
    }

    private static bool HasSearchFiles(JsonElement subtitle)
    {
        if (!subtitle.TryGetProperty("filelist", out var list) || list.ValueKind != JsonValueKind.Array)
        {
            return true;
        }

        foreach (var file in list.EnumerateArray())
        {
            if (SubtitleArchiveRules.IsSupported(GetFileString(file, "f"), null) ||
                SubtitleArchiveRules.IsSupported(GetFileString(file, "filename"), null) ||
                SubtitleArchiveRules.IsSupported(GetFileString(file, "name"), null))
            {
                return true;
            }
        }

        return false;
    }

    private static void AddDetailItem(List<SubtitleSearchItem> items, int id, string name, string url, string language)
    {
        if (string.IsNullOrWhiteSpace(url) || !SubtitleArchiveRules.IsSupported(name, url))
        {
            return;
        }

        items.Add(new SubtitleSearchItem(id, string.IsNullOrWhiteSpace(name) ? "subtitle" : name, url, language));
    }

    private static string GetLanguage(JsonElement subtitle)
    {
        if (!subtitle.TryGetProperty("lang", out var language) || language.ValueKind == JsonValueKind.Null)
        {
            return string.Empty;
        }

        if (language.ValueKind == JsonValueKind.String)
        {
            return language.GetString()?.Trim() ?? string.Empty;
        }

        if (language.ValueKind == JsonValueKind.Object &&
            language.TryGetProperty("desc", out var desc) &&
            desc.ValueKind == JsonValueKind.String)
        {
            return desc.GetString()?.Trim() ?? string.Empty;
        }

        return string.Empty;
    }

    private static string GetString(JsonElement element, string property)
    {
        if (!element.TryGetProperty(property, out var value))
        {
            return string.Empty;
        }

        return value.ValueKind switch
        {
            JsonValueKind.String => value.GetString()?.Trim() ?? string.Empty,
            JsonValueKind.Number => value.ToString(),
            _ => string.Empty
        };
    }

    private static string GetFileString(JsonElement file, string property)
    {
        if (file.ValueKind != JsonValueKind.Object)
        {
            return string.Empty;
        }

        return GetString(file, property);
    }

    private static string FirstNonEmpty(params string[] values)
    {
        foreach (var value in values)
        {
            if (!string.IsNullOrWhiteSpace(value))
            {
                return value.Trim();
            }
        }

        return string.Empty;
    }

    private static string BuildFileName(SubtitleSearchItem item)
    {
        var candidate = FirstNonEmpty(item.Name, GetUrlFileName(item.Url));
        candidate = SanitizeFileName(candidate);
        if (string.IsNullOrWhiteSpace(candidate))
        {
            candidate = "subtitle.srt";
        }

        if (!Path.HasExtension(candidate))
        {
            var urlExtension = Path.GetExtension(GetUrlFileName(item.Url));
            candidate += string.IsNullOrWhiteSpace(urlExtension) ? ".srt" : urlExtension;
        }

        return candidate;
    }

    private static string GetUrlFileName(string url)
    {
        if (string.IsNullOrWhiteSpace(url))
        {
            return string.Empty;
        }

        try
        {
            var path = new Uri(url).AbsolutePath;
            return Uri.UnescapeDataString(Path.GetFileName(path));
        }
        catch (UriFormatException)
        {
            return string.Empty;
        }
    }

    private static string SanitizeFileName(string name)
    {
        var invalid = Path.GetInvalidFileNameChars();
        var builder = new System.Text.StringBuilder(name.Length);
        foreach (var ch in name)
        {
            builder.Append(Array.IndexOf(invalid, ch) >= 0 ? '_' : ch);
        }

        return builder.ToString().Trim();
    }

    private static string EnsureUniquePath(string path)
    {
        if (!File.Exists(path))
        {
            return path;
        }

        var directory = Path.GetDirectoryName(path) ?? string.Empty;
        var name = Path.GetFileNameWithoutExtension(path);
        var extension = Path.GetExtension(path);
        for (var i = 2; ; i++)
        {
            var candidate = Path.Combine(directory, name + " (" + i + ")" + extension);
            if (!File.Exists(candidate))
            {
                return candidate;
            }
        }
    }

    private static void ClearDirectory(string directory)
    {
        try
        {
            if (Directory.Exists(directory))
            {
                Directory.Delete(directory, recursive: true);
            }
        }
        catch
        {
            // 清理失败不影响调用方（结果已丢弃）。
        }
    }

    private static void TryDelete(string path)
    {
        try
        {
            if (File.Exists(path))
            {
                File.Delete(path);
            }
        }
        catch
        {
            // 忽略。
        }
    }
}

internal static class JsonElementExtensions
{
    public static JsonElement GetPropertyOrDefault(this JsonElement element, string property) =>
        element.ValueKind == JsonValueKind.Object && element.TryGetProperty(property, out var value)
            ? value
            : default;

    public static int GetInt32OrDefault(this JsonElement element) =>
        element.ValueKind == JsonValueKind.Number && element.TryGetInt32(out var value) ? value : 0;
}

using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using PickTV.Core.Services;
using SharpCompress.Archives;
using SharpCompress.Common;
using SharpCompress.Readers;

namespace PickTV.Player.Services;

/// <summary>
/// mpv-Yaozhi 版本管理器：列出内置 / 已安装 / GitHub Releases 上的版本，
/// 下载并解压指定版本到 %LOCALAPPDATA%\PickTV\mpv\versions\&lt;版本&gt;，
/// 并通过切换 <c>Player.MpvPath</c> 在任意版本之间升级 / 降级。
///
/// 版本文件独立于应用目录，避免升级需要写 Program Files 权限，也不会被应用更新覆盖。
/// 切换后下一次创建播放器（下一次播放）生效。
/// </summary>
public sealed class MpvVersionManager
{
    /// <summary>上游仓库（GitHub Releases 来源）。</summary>
    public const string RepositorySlug = "Yaozhil/mpv-Yaozhi";

    private const string ReleasesApi = "https://api.github.com/repos/Yaozhil/mpv-Yaozhi/releases?per_page=30";
    private const string MetadataFileName = ".picktv-version.json";
    private const string BundledChangelogFileName = "mpv-Yaozhi 更新日志.txt";

    private static readonly TimeSpan RemoteCacheDuration = TimeSpan.FromMinutes(10);

    private readonly IConfigService? _configService;
    private IReadOnlyList<MpvVersionInfo>? _cachedReleases;
    private DateTimeOffset _cachedReleasesAt;
    private ProxyCandidate? _workingCandidate;

    public MpvVersionManager()
    {
    }

    public MpvVersionManager(IConfigService configService)
    {
        _configService = configService;
    }

    /// <summary>最近一次成功访问 GitHub 所用的通道描述（直连 / 系统代理 / 本地代理）。</summary>
    public string? LastRouteDescription { get; private set; }

    // ---------------------------------------------------------------- 版本发现

    /// <summary>随应用分发的内置版本（应用目录里的 mpv.exe）。不存在时返回 null。</summary>
    public MpvVersionInfo? GetBundledVersion()
    {
        var directory = MpvPaths.BundledDirectory;
        var exe = MpvPaths.BundledExecutablePath;
        if (!File.Exists(exe))
        {
            return null;
        }

        var version = ReadBundledVersion(directory, exe);
        return new MpvVersionInfo
        {
            Id = "bundled",
            Version = string.IsNullOrWhiteSpace(version) ? "内置" : version!,
            DisplayName = string.IsNullOrWhiteSpace(version)
                ? "内置版本（随应用分发）"
                : $"内置版本 {version}",
            IsBundled = true,
            IsInstalled = true,
            InstallPath = directory,
        };
    }

    /// <summary>扫描 %LOCALAPPDATA%\PickTV\mpv\versions 下已安装的版本。</summary>
    public IReadOnlyList<MpvVersionInfo> GetInstalledVersions()
    {
        var result = new List<MpvVersionInfo>();
        var root = MpvPaths.VersionsRoot;
        if (!Directory.Exists(root))
        {
            return result;
        }

        foreach (var directory in Directory.GetDirectories(root))
        {
            var id = Path.GetFileName(directory);
            if (string.IsNullOrWhiteSpace(id) || id!.StartsWith(".", StringComparison.Ordinal))
            {
                continue;
            }

            if (!File.Exists(Path.Combine(directory, "mpv.exe")))
            {
                continue;
            }

            var metadata = ReadMetadata(directory);
            result.Add(new MpvVersionInfo
            {
                Id = id!,
                Version = string.IsNullOrWhiteSpace(metadata?.Version) ? id! : metadata!.Version!,
                DisplayName = string.IsNullOrWhiteSpace(metadata?.DisplayName)
                    ? $"mpv-Yaozhi {id}"
                    : metadata!.DisplayName!,
                IsPrerelease = metadata?.IsPrerelease ?? false,
                PublishedAt = metadata?.PublishedAt,
                AssetName = metadata?.AssetName,
                DownloadUrl = metadata?.DownloadUrl,
                SizeBytes = metadata?.SizeBytes ?? 0,
                IsInstalled = true,
                InstallPath = directory,
            });
        }

        return result;
    }

    /// <summary>当前生效的版本：配置的 mpv.exe 落在某个版本目录里则返回该版本；未配置则为内置版本。</summary>
    public MpvVersionInfo? GetActiveVersion()
    {
        var configured = MpvPlayerFactory.ConfiguredPath;
        var bundled = GetBundledVersion();

        if (string.IsNullOrWhiteSpace(configured) || !File.Exists(configured))
        {
            // 未配置，或配置的版本目录已被删除 → 视为使用内置版本。
            return bundled;
        }

        string configuredFull;
        try
        {
            configuredFull = Path.GetFullPath(configured!.Trim());
        }
        catch
        {
            return bundled;
        }

        foreach (var version in GetInstalledVersions())
        {
            if (IsSameExecutable(version.InstallPath, configuredFull))
            {
                return version;
            }
        }

        if (bundled != null && IsSameExecutable(bundled.InstallPath, configuredFull))
        {
            return bundled;
        }

        // 用户在设置里手动指定了其它 mpv.exe：不属于版本管理范围。
        return null;
    }

    /// <summary>
    /// 拉取 GitHub Releases 上可下载的版本（只保留带 .7z 主发行包的 Release）。
    ///
    /// 会依次尝试「设置里的代理 → 系统代理 → 探测到的本地代理 → 直连」，
    /// 用第一个真正返回成功的通道。这样系统代理被 GitHub 限流（403）时会自动改走直连，
    /// 而受限网络里直连不通时又会自动用上本地代理。
    /// </summary>
    public async Task<IReadOnlyList<MpvVersionInfo>> GetRemoteVersionsAsync(
        bool forceRefresh = false,
        CancellationToken cancellationToken = default)
    {
        if (!forceRefresh && _cachedReleases != null &&
            DateTimeOffset.UtcNow - _cachedReleasesAt < RemoteCacheDuration)
        {
            return _cachedReleases;
        }

        if (forceRefresh)
        {
            _cachedReleases = null;
        }

        var candidates = await BuildCandidatesAsync(cancellationToken).ConfigureAwait(false);
        var failures = new List<Exception>();

        foreach (var candidate in candidates)
        {
            cancellationToken.ThrowIfCancellationRequested();
            try
            {
                var json = await FetchReleasesAsync(candidate, cancellationToken).ConfigureAwait(false);
                var result = ParseReleases(json)
                    .OrderByDescending(v => v.PublishedAt ?? DateTimeOffset.MinValue)
                    .ToList();

                _workingCandidate = candidate;
                LastRouteDescription = candidate.Description;
                _cachedReleases = result;
                _cachedReleasesAt = DateTimeOffset.UtcNow;
                return result;
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                throw;
            }
            catch (Exception ex)
            {
                failures.Add(new InvalidOperationException($"{candidate.Description}：{ex.Message}", ex));
            }
        }

        LastRouteDescription = null;
        var detail = failures.Count == 0
            ? "没有可用的网络通道"
            : "所有网络通道均失败 —— " + string.Join("；", failures.Select(f => f.Message));
        throw new InvalidOperationException(detail);
    }

    /// <summary>用指定通道访问 GitHub API，非 2xx 时抛出可读异常。</summary>
    private async Task<string> FetchReleasesAsync(ProxyCandidate candidate, CancellationToken cancellationToken)
    {
        using var client = CreateHttpClient(candidate);

        // API 请求 30s 超时；下载（禁用整体超时）走 DownloadAsync 自己的客户端。
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(TimeSpan.FromSeconds(30));

        using var response = await client.GetAsync(ReleasesApi, timeout.Token).ConfigureAwait(false);
        if (!response.IsSuccessStatusCode)
        {
            throw CreateFetchException(response);
        }

        return await response.Content.ReadAsStringAsync(cancellationToken).ConfigureAwait(false);
    }

    /// <summary>把 GitHub 响应错误转成用户可读的信息（限流时给出恢复时间）。</summary>
    private static Exception CreateFetchException(HttpResponseMessage response)
    {
        var status = (int)response.StatusCode;
        var reason = response.ReasonPhrase ?? string.Empty;

        var remaining = response.Headers.TryGetValues("x-ratelimit-remaining", out var remainingValues)
            ? remainingValues.FirstOrDefault()
            : null;
        var reset = response.Headers.TryGetValues("x-ratelimit-reset", out var resetValues)
            ? resetValues.FirstOrDefault()
            : null;

        var rateLimited = (status == 403 || status == 429) &&
                          (string.Equals(remaining?.Trim(), "0", StringComparison.Ordinal) ||
                           reason.Contains("rate limit", StringComparison.OrdinalIgnoreCase));

        if (rateLimited)
        {
            var resetText = string.Empty;
            if (long.TryParse(reset, out var unix))
            {
                try
                {
                    resetText = $"，约 {DateTimeOffset.FromUnixTimeSeconds(unix).ToLocalTime():HH:mm} 后恢复";
                }
                catch
                {
                    // 时间戳异常时忽略。
                }
            }

            return new InvalidOperationException($"GitHub API 限流（HTTP 403{resetText}）");
        }

        return new InvalidOperationException($"GitHub 返回 HTTP {status} {reason}");
    }

    /// <summary>按优先级构造网络通道候选，末尾一定带直连兜底。</summary>
    private async Task<List<ProxyCandidate>> BuildCandidatesAsync(CancellationToken cancellationToken)
    {
        var candidates = new List<ProxyCandidate>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        void Add(ProxyCandidate candidate)
        {
            var key = candidate.Proxy == null
                ? "direct"
                : (candidate.Proxy.GetProxy(new Uri("https://api.github.com"))?.ToString() ?? "proxy");
            if (seen.Add(key))
            {
                candidates.Add(candidate);
            }
        }

        if (_configService != null)
        {
            try
            {
                var useProxy = await _configService.GetAsync("Network.UseProxy", false).ConfigureAwait(false);
                var address = await _configService.GetAsync("Network.ProxyAddress", string.Empty).ConfigureAwait(false);
                if (useProxy && MpvProxyResolver.TryCreate(address) is { } configured)
                {
                    Add(new ProxyCandidate(
                        $"设置中的代理 {MpvProxyResolver.Describe(configured)}", configured, false));
                }
            }
            catch
            {
                // 读取代理配置失败时继续用其它通道。
            }
        }

        if (MpvProxyResolver.GetSystemProxy() is { } system)
        {
            Add(new ProxyCandidate($"系统代理 {MpvProxyResolver.Describe(system)}", system, false));
        }

        var local = await MpvProxyResolver
            .DetectLocalProxyAsync(TimeSpan.FromMilliseconds(200), cancellationToken)
            .ConfigureAwait(false);
        if (local is { } info)
        {
            var scheme = string.Equals(info.Scheme, "socks5", StringComparison.OrdinalIgnoreCase) ? "socks5" : "http";
            var localProxy = MpvProxyResolver.TryCreate($"{scheme}://127.0.0.1:{info.Port}");
            if (localProxy != null)
            {
                Add(new ProxyCandidate(
                    $"本地代理 {scheme}://127.0.0.1:{info.Port}（{info.Name}）", localProxy, false));
            }
        }

        Add(new ProxyCandidate("直连", null, true));
        return candidates;
    }

    // ---------------------------------------------------------------- 安装 / 激活 / 删除

    /// <summary>下载并解压一个在线版本；成功后返回指向本地目录的版本信息（未自动激活）。</summary>
    public async Task<MpvVersionInfo> InstallAsync(
        MpvVersionInfo remote,
        IProgress<MpvVersionProgress>? progress = null,
        CancellationToken cancellationToken = default)
    {
        if (string.IsNullOrWhiteSpace(remote.DownloadUrl))
        {
            throw new InvalidOperationException("该版本没有可用的下载地址");
        }

        MpvPaths.EnsureState();
        Directory.CreateDirectory(MpvPaths.VersionsRoot);
        Directory.CreateDirectory(MpvPaths.DownloadsDir);

        var id = string.IsNullOrWhiteSpace(remote.Id) ? SanitizeId(remote.Version, remote.AssetName, 0) : remote.Id;
        var archivePath = Path.Combine(MpvPaths.DownloadsDir, id + ".7z");
        var extractDir = Path.Combine(MpvPaths.VersionsRoot, id + ".tmp");
        var targetDir = Path.Combine(MpvPaths.VersionsRoot, id);

        if (Directory.Exists(targetDir))
        {
            throw new InvalidOperationException($"版本 {remote.Version} 已经安装");
        }

        try
        {
            progress?.Report(new MpvVersionProgress
            {
                Stage = "下载中",
                Percentage = 0,
                Detail = remote.AssetName ?? remote.Version,
            });

            await DownloadAsync(remote.DownloadUrl!, archivePath, remote.SizeBytes, progress, cancellationToken)
                .ConfigureAwait(false);

            if (Directory.Exists(extractDir))
            {
                Directory.Delete(extractDir, true);
            }
            Directory.CreateDirectory(extractDir);

            progress?.Report(new MpvVersionProgress { Stage = "解压中", Percentage = 0, Detail = remote.AssetName });
            await Task.Run(() => ExtractArchive(archivePath, extractDir, progress, cancellationToken), cancellationToken)
                .ConfigureAwait(false);

            var exe = FindMpvExecutable(extractDir);
            if (exe == null)
            {
                throw new InvalidOperationException("发行包内未找到 mpv.exe，可能下载不完整或不是完整发行包");
            }

            var exeRoot = Path.GetDirectoryName(exe)!;

            // 发行包可能自带一层顶层目录；运行态目录要相对 mpv.exe 所在目录清理。
            CleanupRuntimeState(exeRoot);

            progress?.Report(new MpvVersionProgress { Stage = "安装中", Percentage = 100, Detail = id });
            if (!PathsEqual(exeRoot, extractDir))
            {
                // 压缩包自带顶层目录：把该目录搬成版本目录，丢弃同级杂项。
                if (Directory.Exists(targetDir))
                {
                    Directory.Delete(targetDir, true);
                }
                Directory.Move(exeRoot, targetDir);
                TryDeleteDirectory(extractDir);
            }
            else
            {
                if (Directory.Exists(targetDir))
                {
                    Directory.Delete(targetDir, true);
                }
                Directory.Move(extractDir, targetDir);
            }

            WriteMetadata(targetDir, remote, id);

            return new MpvVersionInfo
            {
                Id = id,
                Version = remote.Version,
                DisplayName = remote.DisplayName,
                IsPrerelease = remote.IsPrerelease,
                PublishedAt = remote.PublishedAt,
                AssetName = remote.AssetName,
                DownloadUrl = remote.DownloadUrl,
                SizeBytes = remote.SizeBytes,
                IsInstalled = true,
                InstallPath = targetDir,
            };
        }
        catch
        {
            TryDeleteDirectory(extractDir);
            throw;
        }
        finally
        {
            TryDeleteFile(archivePath);
        }
    }

    /// <summary>切换当前使用的版本（写入 Player.MpvPath 并立即刷新播放器工厂）。</summary>
    public async Task ActivateAsync(MpvVersionInfo version)
    {
        if (version.IsBundled)
        {
            MpvPlayerFactory.ConfiguredPath = null;
            if (_configService != null)
            {
                await _configService.SetAsync("Player.MpvPath", string.Empty).ConfigureAwait(false);
            }
            return;
        }

        if (string.IsNullOrWhiteSpace(version.InstallPath))
        {
            throw new InvalidOperationException("该版本尚未安装，请先下载");
        }

        var exe = Path.Combine(version.InstallPath!, "mpv.exe");
        if (!File.Exists(exe))
        {
            throw new FileNotFoundException("版本目录里找不到 mpv.exe", exe);
        }

        MpvPlayerFactory.ConfiguredPath = exe;
        if (_configService != null)
        {
            await _configService.SetAsync("Player.MpvPath", exe).ConfigureAwait(false);
        }
    }

    /// <summary>删除一个已安装（且非当前使用、非内置）的版本目录。</summary>
    public void Remove(MpvVersionInfo version)
    {
        if (version.IsBundled)
        {
            throw new InvalidOperationException("内置版本随应用分发，不能删除");
        }

        if (version.IsActive)
        {
            throw new InvalidOperationException("正在使用的版本不能删除，请先切换到其它版本");
        }

        if (string.IsNullOrWhiteSpace(version.InstallPath) || !Directory.Exists(version.InstallPath))
        {
            return;
        }

        var root = Path.GetFullPath(MpvPaths.VersionsRoot).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)
                   + Path.DirectorySeparatorChar;
        var full = Path.GetFullPath(version.InstallPath!);
        if (!full.StartsWith(root, StringComparison.OrdinalIgnoreCase))
        {
            throw new InvalidOperationException("目标不在版本目录内，拒绝删除");
        }

        Directory.Delete(full, true);
    }

    // ---------------------------------------------------------------- 解析（可测试）

    /// <summary>解析 GitHub Releases JSON，提取带 .7z 主发行包的版本。</summary>
    public static IReadOnlyList<MpvVersionInfo> ParseReleases(string json)
    {
        var result = new List<MpvVersionInfo>();
        if (string.IsNullOrWhiteSpace(json))
        {
            return result;
        }

        using var document = JsonDocument.Parse(json);
        if (document.RootElement.ValueKind != JsonValueKind.Array)
        {
            return result;
        }

        var index = 0;
        foreach (var release in document.RootElement.EnumerateArray())
        {
            index++;
            var tag = GetString(release, "tag_name");
            var name = GetString(release, "name");
            var prerelease = release.TryGetProperty("prerelease", out var pre) && pre.ValueKind == JsonValueKind.True;

            DateTimeOffset? published = null;
            var publishedText = GetString(release, "published_at");
            if (!string.IsNullOrWhiteSpace(publishedText) &&
                DateTimeOffset.TryParse(publishedText, CultureInfo.InvariantCulture, DateTimeStyles.AdjustToUniversal, out var parsed))
            {
                published = parsed;
            }

            JsonElement? asset = null;
            if (release.TryGetProperty("assets", out var assets) && assets.ValueKind == JsonValueKind.Array)
            {
                foreach (var candidate in assets.EnumerateArray())
                {
                    var assetName = GetString(candidate, "name");
                    if (string.IsNullOrWhiteSpace(assetName) ||
                        !assetName!.EndsWith(".7z", StringComparison.OrdinalIgnoreCase))
                    {
                        continue;
                    }

                    // 「超分补帧完整依赖包（VisionPack）」不是播放器主包，排除。
                    if (assetName.IndexOf("VisionPack", StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        continue;
                    }

                    asset = candidate;
                    break;
                }
            }

            if (asset == null)
            {
                continue;
            }

            var chosenName = GetString(asset.Value, "name") ?? string.Empty;
            var downloadUrl = GetString(asset.Value, "browser_download_url");
            long size = 0;
            if (asset.Value.TryGetProperty("size", out var sizeElement) && sizeElement.ValueKind == JsonValueKind.Number)
            {
                size = sizeElement.GetInt64();
            }

            var version = ParseVersionFromAssetName(chosenName)
                          ?? ParseVersionFromText(tag)
                          ?? ParseVersionFromText(chosenName)
                          ?? (tag ?? "unknown");

            result.Add(new MpvVersionInfo
            {
                Id = SanitizeId(version, tag, index),
                Version = version,
                DisplayName = string.IsNullOrWhiteSpace(name) ? $"mpv-Yaozhi {version}" : name!,
                IsPrerelease = prerelease,
                PublishedAt = published,
                ReleaseNotes = GetString(release, "body"),
                AssetName = chosenName,
                DownloadUrl = downloadUrl,
                SizeBytes = size,
            });
        }

        return result;
    }

    /// <summary>从发行包文件名解析版本号，如 "mpv-Yaozhi-1.0.2.7z" → "1.0.2"。</summary>
    public static string? ParseVersionFromAssetName(string? assetName)
    {
        if (string.IsNullOrWhiteSpace(assetName))
        {
            return null;
        }

        var stem = assetName!;
        var extension = Path.GetExtension(stem);
        if (!string.IsNullOrEmpty(extension))
        {
            stem = stem.Substring(0, stem.Length - extension.Length);
        }

        var match = Regex.Match(stem, @"(\d+(?:\.\d+)+)$");
        return match.Success ? match.Groups[1].Value : null;
    }

    /// <summary>从任意文本（tag / 更新日志首行）解析第一个版本号，如 "mpv-Yaozhi V1.0.1 ..." → "1.0.1"。</summary>
    public static string? ParseVersionFromText(string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
        {
            return null;
        }

        var match = Regex.Match(text!, @"[vV]?\s*(\d+(?:\.\d+){1,3})");
        return match.Success ? match.Groups[1].Value : null;
    }

    // ---------------------------------------------------------------- 内部实现

    private static bool IsSameExecutable(string? installPath, string configuredFull)
    {
        if (string.IsNullOrWhiteSpace(installPath))
        {
            return false;
        }

        try
        {
            return PathsEqual(Path.Combine(installPath!, "mpv.exe"), configuredFull);
        }
        catch
        {
            return false;
        }
    }

    private static bool PathsEqual(string a, string b)
    {
        return string.Equals(
            Path.GetFullPath(a).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar),
            Path.GetFullPath(b).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar),
            StringComparison.OrdinalIgnoreCase);
    }

    private static string? ReadBundledVersion(string directory, string exe)
    {
        try
        {
            var changelog = Path.Combine(directory, BundledChangelogFileName);
            if (File.Exists(changelog))
            {
                var firstLine = File.ReadLines(changelog).FirstOrDefault(line => !string.IsNullOrWhiteSpace(line));
                var version = ParseVersionFromText(firstLine);
                if (!string.IsNullOrWhiteSpace(version))
                {
                    return version;
                }
            }
        }
        catch
        {
            // 更新日志缺失/不可读时退回探测 mpv.exe。
        }

        var probe = MpvPlayerFactory.ProbeExecutableVersion(exe);
        return ParseVersionFromText(probe) ?? probe;
    }

    /// <summary>按指定通道创建 HttpClient。</summary>
    private static HttpClient CreateHttpClient(ProxyCandidate candidate)
    {
        var handler = new HttpClientHandler
        {
            AllowAutoRedirect = true,
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate | DecompressionMethods.Brotli,
        };

        if (candidate.Proxy != null)
        {
            handler.Proxy = candidate.Proxy;
            handler.UseProxy = true;
        }
        else if (candidate.DisableSystemProxy)
        {
            // 直连时必须显式关掉系统代理，否则又会落到被限流的系统代理上。
            handler.UseProxy = false;
        }

        var client = new HttpClient(handler)
        {
            // 发行包约 300MB，禁用整体超时。
            Timeout = Timeout.InfiniteTimeSpan,
        };
        client.DefaultRequestHeaders.UserAgent.ParseAdd("PickTV-WinUI");
        client.DefaultRequestHeaders.Accept.ParseAdd("application/vnd.github+json");
        return client;
    }

    private async Task DownloadAsync(
        string url,
        string destinationPath,
        long expectedSize,
        IProgress<MpvVersionProgress>? progress,
        CancellationToken cancellationToken)
    {
        // 沿用获取版本列表时验证可用的通道；未获取过则直连。
        var candidate = _workingCandidate ?? new ProxyCandidate("直连", null, true);
        using var client = CreateHttpClient(candidate);
        // 发行包下载不是 GitHub API，去掉 JSON Accept 头。
        client.DefaultRequestHeaders.Accept.Clear();

        using var response = await client
            .GetAsync(url, HttpCompletionOption.ResponseHeadersRead, cancellationToken)
            .ConfigureAwait(false);
        response.EnsureSuccessStatusCode();

        var total = response.Content.Headers.ContentLength ?? expectedSize;
        await using var source = await response.Content.ReadAsStreamAsync(cancellationToken).ConfigureAwait(false);
        await using var destination = new FileStream(
            destinationPath, FileMode.Create, FileAccess.Write, FileShare.None, 1024 * 1024, useAsync: true);

        var buffer = new byte[1024 * 1024];
        long read = 0;
        long lastReported = 0;
        int count;
        while ((count = await source.ReadAsync(buffer.AsMemory(0, buffer.Length), cancellationToken).ConfigureAwait(false)) > 0)
        {
            await destination.WriteAsync(buffer.AsMemory(0, count), cancellationToken).ConfigureAwait(false);
            read += count;

            if (total > 0 && (read - lastReported >= Math.Max(1, total / 200) || read >= total))
            {
                lastReported = read;
                progress?.Report(new MpvVersionProgress
                {
                    Stage = "下载中",
                    Percentage = read * 100.0 / total,
                    Detail = $"{read / 1048576.0:F1}/{total / 1048576.0:F1} MB",
                });
            }
            else if (total <= 0 && read - lastReported >= 8 * 1024 * 1024)
            {
                lastReported = read;
                progress?.Report(new MpvVersionProgress
                {
                    Stage = "下载中",
                    Percentage = -1,
                    Detail = $"{read / 1048576.0:F1} MB",
                });
            }
        }
    }

    private static void ExtractArchive(
        string archivePath,
        string extractDirectory,
        IProgress<MpvVersionProgress>? progress,
        CancellationToken cancellationToken)
    {
        using var archive = ArchiveFactory.OpenArchive(archivePath);

        // 7z 是 solid 压缩：必须用顺序 reader，逐条 OpenEntryStream 会反复解压整块。
        int total;
        try
        {
            total = archive.Entries.Count(entry => !entry.IsDirectory);
        }
        catch
        {
            total = 0;
        }

        var root = Path.GetFullPath(extractDirectory).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)
                   + Path.DirectorySeparatorChar;

        using var reader = archive.ExtractAllEntries();
        var done = 0;
        while (reader.MoveToNextEntry())
        {
            cancellationToken.ThrowIfCancellationRequested();

            if (reader.Entry.IsDirectory)
            {
                continue;
            }

            var key = reader.Entry.Key;
            if (!string.IsNullOrWhiteSpace(key))
            {
                // 防目录穿越：跳过解压到目标目录之外的表项。
                string destinationFull;
                try
                {
                    destinationFull = Path.GetFullPath(Path.Combine(extractDirectory, key!));
                }
                catch
                {
                    continue;
                }

                if (!destinationFull.StartsWith(root, StringComparison.OrdinalIgnoreCase))
                {
                    continue;
                }
            }

            reader.WriteEntryToDirectory(extractDirectory, new ExtractionOptions
            {
                ExtractFullPath = true,
                Overwrite = true,
                PreserveFileTime = true,
            });

            done++;
            if (done % 25 == 0 || (total > 0 && done >= total))
            {
                progress?.Report(new MpvVersionProgress
                {
                    Stage = "解压中",
                    Percentage = total == 0 ? -1 : done * 100.0 / total,
                    Detail = total == 0 ? $"{done}" : $"{done}/{total}",
                });
            }
        }
    }

    private static void CleanupRuntimeState(string directory)
    {
        var configDir = Path.Combine(directory, "portable_config");
        foreach (var name in new[] { "files", "cache", "screenshots" })
        {
            TryDeleteDirectory(Path.Combine(configDir, name));
        }

        try
        {
            foreach (var log in Directory.GetFiles(directory, "*.log", SearchOption.TopDirectoryOnly))
            {
                TryDeleteFile(log);
            }
        }
        catch
        {
            // 清理失败不影响安装。
        }
    }

    private static string? FindMpvExecutable(string directory)
    {
        try
        {
            var root = Path.Combine(directory, "mpv.exe");
            if (File.Exists(root))
            {
                return root;
            }

            return Directory
                .GetFiles(directory, "mpv.exe", SearchOption.AllDirectories)
                .OrderBy(path => path.Count(ch => ch == Path.DirectorySeparatorChar || ch == Path.AltDirectorySeparatorChar))
                .FirstOrDefault();
        }
        catch
        {
            return null;
        }
    }

    private static void WriteMetadata(string directory, MpvVersionInfo remote, string id)
    {
        try
        {
            var metadata = new VersionMetadata
            {
                Id = id,
                Version = remote.Version,
                DisplayName = remote.DisplayName,
                IsPrerelease = remote.IsPrerelease,
                PublishedAt = remote.PublishedAt,
                AssetName = remote.AssetName,
                DownloadUrl = remote.DownloadUrl,
                SizeBytes = remote.SizeBytes,
                InstalledAt = DateTimeOffset.Now,
            };

            File.WriteAllText(
                Path.Combine(directory, MetadataFileName),
                JsonSerializer.Serialize(metadata, new JsonSerializerOptions { WriteIndented = true }),
                Encoding.UTF8);
        }
        catch
        {
            // 元数据写入失败不影响使用（目录名仍可作为版本标识）。
        }
    }

    private static VersionMetadata? ReadMetadata(string directory)
    {
        try
        {
            var path = Path.Combine(directory, MetadataFileName);
            if (!File.Exists(path))
            {
                return null;
            }

            return JsonSerializer.Deserialize<VersionMetadata>(File.ReadAllText(path));
        }
        catch
        {
            return null;
        }
    }

    private static string SanitizeId(string version, string? fallback, int index)
    {
        var raw = !string.IsNullOrWhiteSpace(version) && version != "内置"
            ? version
            : (fallback ?? "v" + index);
        var builder = new StringBuilder(raw.Length);
        foreach (var ch in raw)
        {
            builder.Append(char.IsLetterOrDigit(ch) || ch == '.' || ch == '-' || ch == '_' ? ch : '_');
        }

        var id = builder.ToString().Trim('_', '.', '-');
        return string.IsNullOrEmpty(id) ? "v" + index : id;
    }

    private static string? GetString(JsonElement element, string propertyName)
    {
        if (element.TryGetProperty(propertyName, out var value) && value.ValueKind == JsonValueKind.String)
        {
            return value.GetString();
        }

        return null;
    }

    private static void TryDeleteDirectory(string? path)
    {
        if (string.IsNullOrWhiteSpace(path))
        {
            return;
        }

        try
        {
            if (Directory.Exists(path))
            {
                Directory.Delete(path!, true);
            }
        }
        catch
        {
            // 清理失败忽略。
        }
    }

    private static void TryDeleteFile(string? path)
    {
        if (string.IsNullOrWhiteSpace(path))
        {
            return;
        }

        try
        {
            if (File.Exists(path))
            {
                File.Delete(path!);
            }
        }
        catch
        {
            // 清理失败忽略。
        }
    }

    /// <summary>一条网络通道候选；Proxy 为 null 表示直连。</summary>
    private sealed record ProxyCandidate(string Description, IWebProxy? Proxy, bool DisableSystemProxy);

    private sealed class VersionMetadata
    {
        public string? Id { get; set; }
        public string? Version { get; set; }
        public string? DisplayName { get; set; }
        public bool IsPrerelease { get; set; }
        public DateTimeOffset? PublishedAt { get; set; }
        public string? AssetName { get; set; }
        public string? DownloadUrl { get; set; }
        public long SizeBytes { get; set; }
        public DateTimeOffset InstalledAt { get; set; }
    }
}

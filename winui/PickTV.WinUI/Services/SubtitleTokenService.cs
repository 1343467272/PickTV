using System;
using System.Text.Json;
using System.Threading.Tasks;
using PickTV.Core.Models;
using PickTV.Core.Services;

namespace PickTV.WinUI.Services;

/// <summary>
/// 在线字幕来源的 Key 存取：每个来源一份 Key，并记住上次选择的来源。
/// assrt 兼容旧键 <see cref="KeySearchToken"/>：新键为空时回退旧键，
/// 保存时同时写两份，保证已配置的用户升级后 Token 不失效。
/// </summary>
public sealed class SubtitleTokenService
{
    /// <summary>assrt 旧键（兼容保留）。</summary>
    public const string KeySearchToken = "Subtitle.SearchToken";

    /// <summary>assrt 新键。</summary>
    public const string KeyAssrt = "subtitle_key_assrt";
    public const string KeyOpenSubtitles = "subtitle_key_opensubtitles";
    public const string KeySubdl = "subtitle_key_subdl";
    public const string KeyJimaku = "subtitle_key_jimaku";

    /// <summary>上次选择的来源 id。</summary>
    public const string KeySource = "subtitle_source";

    /// <summary>默认来源（保持原有 assrt 行为）。</summary>
    public const string DefaultSource = "assrt";

    private readonly IConfigService _config;
    private readonly ISourceSelectionService _sourceSelection;

    public SubtitleTokenService(IConfigService config, ISourceSelectionService sourceSelection)
    {
        _config = config;
        _sourceSelection = sourceSelection;
    }

    /// <summary>来源 id → 存储键。</summary>
    public static string KeyForSource(string? sourceId) =>
        (sourceId ?? string.Empty).Trim().ToLowerInvariant() switch
        {
            "opensubtitles" => KeyOpenSubtitles,
            "subdl" => KeySubdl,
            "jimaku" => KeyJimaku,
            _ => KeyAssrt,
        };

    public static bool IsAssrt(string? sourceId) =>
        string.IsNullOrWhiteSpace(sourceId) ||
        string.Equals(sourceId.Trim(), DefaultSource, StringComparison.OrdinalIgnoreCase);

    /// <summary>该来源已配置的 Key（assrt 会回退旧键）。</summary>
    public async Task<string> GetKeyAsync(string? sourceId)
    {
        var key = await _config.GetAsync<string?>(KeyForSource(sourceId), null).ConfigureAwait(false);
        if (!string.IsNullOrWhiteSpace(key))
        {
            return key.Trim();
        }

        if (!IsAssrt(sourceId))
        {
            return string.Empty;
        }

        return await GetUserTokenAsync().ConfigureAwait(false);
    }

    public async Task SetKeyAsync(string? sourceId, string? key)
    {
        var value = key?.Trim() ?? string.Empty;
        await _config.SetAsync(KeyForSource(sourceId), value).ConfigureAwait(false);
        if (IsAssrt(sourceId))
        {
            // 旧键保持同步，避免用户回退到旧版本后 Token 失效。
            await _config.SetAsync(KeySearchToken, value).ConfigureAwait(false);
        }
    }

    /// <summary>实际生效的 Key：面板自定义优先；assrt 还支持配置 JSON 顶层的 assrt 字段。</summary>
    public async Task<string> GetEffectiveKeyAsync(string? sourceId)
    {
        var user = await GetKeyAsync(sourceId).ConfigureAwait(false);
        if (!string.IsNullOrWhiteSpace(user))
        {
            return user;
        }

        return IsAssrt(sourceId) ? await GetConfigTokenAsync().ConfigureAwait(false) : string.Empty;
    }

    /// <summary>Key 来源说明，用于 UI 提示。</summary>
    public async Task<string> DescribeKeyAsync(string? sourceId)
    {
        if (!string.IsNullOrWhiteSpace(await GetKeyAsync(sourceId).ConfigureAwait(false)))
        {
            return "使用面板自定义 Key";
        }

        if (IsAssrt(sourceId))
        {
            var configKey = await GetConfigTokenAsync().ConfigureAwait(false);
            return string.IsNullOrWhiteSpace(configKey) ? "未配置 Key" : "使用配置 assrt Token";
        }

        return "未配置 Key";
    }

    public async Task<string> GetSourceAsync()
    {
        var id = await _config.GetAsync<string?>(KeySource, null).ConfigureAwait(false);
        return string.IsNullOrWhiteSpace(id) ? DefaultSource : id.Trim();
    }

    public Task SetSourceAsync(string? sourceId) =>
        _config.SetAsync(KeySource, string.IsNullOrWhiteSpace(sourceId) ? DefaultSource : sourceId.Trim());

    /// <summary>用户在面板里填写的 assrt Token（旧键，兼容保留）。</summary>
    public async Task<string> GetUserTokenAsync()
    {
        var token = await _config.GetAsync<string?>(KeySearchToken, null).ConfigureAwait(false);
        return token?.Trim() ?? string.Empty;
    }

    public Task SetUserTokenAsync(string? token) => SetKeyAsync(DefaultSource, token);

    /// <summary>配置 JSON 里的 assrt 字段（当前启用源）。</summary>
    public async Task<string> GetConfigTokenAsync()
    {
        try
        {
            var source = await _sourceSelection.GetCurrentSourceAsync().ConfigureAwait(false);
            if (source == null || string.IsNullOrWhiteSpace(source.ConfigJson))
            {
                return string.Empty;
            }

            var options = new JsonSerializerOptions { PropertyNameCaseInsensitive = true };
            var config = JsonSerializer.Deserialize<VodConfig>(source.ConfigJson, options);
            return config?.Assrt?.Trim() ?? string.Empty;
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"读取配置字幕 Token 失败: {ex.Message}");
            return string.Empty;
        }
    }

    /// <summary>旧 API：等同 assrt 源的生效 Token。</summary>
    public Task<string> GetEffectiveTokenAsync() => GetEffectiveKeyAsync(DefaultSource);

    /// <summary>旧 API：等同 assrt 源的来源说明。</summary>
    public Task<string> DescribeEffectiveTokenAsync() => DescribeKeyAsync(DefaultSource);
}

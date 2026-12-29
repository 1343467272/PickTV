using System;
using System.Collections.Generic;
using System.IO;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

public interface IConfigService
{
    Task<T?> GetAsync<T>(string key, T? defaultValue = default);
    Task SetAsync<T>(string key, T value);
    Task<bool> ContainsKeyAsync(string key);
    Task RemoveAsync(string key);
    Task ClearAsync();
}

public class ConfigService : IConfigService
{
    private readonly string _configPath;
    private readonly JsonSerializerOptions _jsonOptions;

    // 配置文件的「读-改-写」必须串行化：应用里有多处 fire-and-forget 的 SetAsync，
    // 并发时会互相覆盖（典型症状：设置里保存了「一起看服务器地址」，随后并发的昵称写入
    // 用旧快照把它覆盖掉，表现为「保存无效」）。
    private readonly SemaphoreSlim _gate = new(1, 1);

    public ConfigService()
    {
        // 非打包应用不能用 ApplicationData.Current，统一走 %LOCALAPPDATA%\PickTV
        AppPaths.EnsureCreated();
        _configPath = AppPaths.ConfigPath;

        _jsonOptions = new JsonSerializerOptions
        {
            WriteIndented = true,
            PropertyNameCaseInsensitive = true
        };

        EnsureConfigFileExists();
    }

    private void EnsureConfigFileExists()
    {
        var directory = Path.GetDirectoryName(_configPath);
        if (!string.IsNullOrEmpty(directory) && !Directory.Exists(directory))
        {
            Directory.CreateDirectory(directory);
        }

        if (!File.Exists(_configPath))
        {
            File.WriteAllText(_configPath, "{}");
        }
    }

    public async Task<T?> GetAsync<T>(string key, T? defaultValue = default)
    {
        await _gate.WaitAsync().ConfigureAwait(false);
        try
        {
            var json = await File.ReadAllTextAsync(_configPath).ConfigureAwait(false);
            var config = JsonSerializer.Deserialize<JsonDocument>(json, _jsonOptions);

            if (config?.RootElement.TryGetProperty(key, out var element) == true)
            {
                return element.Deserialize<T>(_jsonOptions);
            }

            return defaultValue;
        }
        catch
        {
            return defaultValue;
        }
        finally
        {
            _gate.Release();
        }
    }

    public async Task SetAsync<T>(string key, T value)
    {
        await _gate.WaitAsync().ConfigureAwait(false);
        try
        {
            var json = await File.ReadAllTextAsync(_configPath).ConfigureAwait(false);
            var config = JsonSerializer.Deserialize<Dictionary<string, JsonElement>>(json, _jsonOptions)
                ?? new Dictionary<string, JsonElement>();

            var valueJson = JsonSerializer.SerializeToElement(value, _jsonOptions);
            config[key] = valueJson;

            var updatedJson = JsonSerializer.Serialize(config, _jsonOptions);
            await WriteAtomicAsync(updatedJson).ConfigureAwait(false);
        }
        catch (Exception ex)
        {
            throw new Exception($"Failed to save config: {ex.Message}", ex);
        }
        finally
        {
            _gate.Release();
        }
    }

    public async Task<bool> ContainsKeyAsync(string key)
    {
        await _gate.WaitAsync().ConfigureAwait(false);
        try
        {
            var json = await File.ReadAllTextAsync(_configPath).ConfigureAwait(false);
            var config = JsonSerializer.Deserialize<JsonDocument>(json, _jsonOptions);

            return config?.RootElement.TryGetProperty(key, out _) == true;
        }
        catch
        {
            return false;
        }
        finally
        {
            _gate.Release();
        }
    }

    public async Task RemoveAsync(string key)
    {
        await _gate.WaitAsync().ConfigureAwait(false);
        try
        {
            var json = await File.ReadAllTextAsync(_configPath).ConfigureAwait(false);
            var config = JsonSerializer.Deserialize<Dictionary<string, JsonElement>>(json, _jsonOptions)
                ?? new Dictionary<string, JsonElement>();

            config.Remove(key);

            var updatedJson = JsonSerializer.Serialize(config, _jsonOptions);
            await WriteAtomicAsync(updatedJson).ConfigureAwait(false);
        }
        catch (Exception ex)
        {
            throw new Exception($"Failed to remove config key: {ex.Message}", ex);
        }
        finally
        {
            _gate.Release();
        }
    }

    public async Task ClearAsync()
    {
        await _gate.WaitAsync().ConfigureAwait(false);
        try
        {
            await WriteAtomicAsync("{}").ConfigureAwait(false);
        }
        finally
        {
            _gate.Release();
        }
    }

    /// <summary>先写临时文件再原子替换，避免其他读者看到写了一半的内容。</summary>
    private async Task WriteAtomicAsync(string content)
    {
        var tempPath = _configPath + ".tmp";
        await File.WriteAllTextAsync(tempPath, content).ConfigureAwait(false);
        File.Move(tempPath, _configPath, overwrite: true);
    }
}

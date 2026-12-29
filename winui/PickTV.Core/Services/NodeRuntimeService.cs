using System;
using System.Diagnostics;
using System.IO;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

public class NodeRuntimeService : INodeRuntimeService
{
    private readonly string _runtimeDirectory;
    private string? _cachedNodePath;
    private string? _cachedVersion;

    public NodeRuntimeService()
    {
        var baseDir = AppContext.BaseDirectory;
        _runtimeDirectory = Path.Combine(baseDir, "Assets", "nodejs");
    }

    public string GetRuntimeDirectory() => _runtimeDirectory;

    public async Task<bool> EnsureRuntimeAsync()
    {
        try
        {
            if (!Directory.Exists(_runtimeDirectory))
            {
                return false;
            }

            var nodePath = await GetNodePathAsync();
            if (string.IsNullOrEmpty(nodePath) || !File.Exists(nodePath))
            {
                return false;
            }

            var version = await GetNodeVersionAsync();
            return !string.IsNullOrEmpty(version);
        }
        catch
        {
            return false;
        }
    }

    public async Task<string> GetNodePathAsync()
    {
        if (!string.IsNullOrEmpty(_cachedNodePath) && File.Exists(_cachedNodePath))
        {
            return _cachedNodePath;
        }

        var nodePath = Path.Combine(_runtimeDirectory, "node.exe");
        if (File.Exists(nodePath))
        {
            _cachedNodePath = nodePath;
            return nodePath;
        }

        var systemNode = await FindSystemNodeAsync();
        if (!string.IsNullOrEmpty(systemNode))
        {
            _cachedNodePath = systemNode;
            return systemNode;
        }

        return string.Empty;
    }

    public async Task<string> GetNodeVersionAsync()
    {
        if (!string.IsNullOrEmpty(_cachedVersion))
        {
            return _cachedVersion;
        }

        try
        {
            var nodePath = await GetNodePathAsync();
            if (string.IsNullOrEmpty(nodePath))
            {
                return string.Empty;
            }

            var process = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = nodePath,
                    Arguments = "--version",
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    UseShellExecute = false,
                    CreateNoWindow = true
                }
            };

            process.Start();
            var output = await process.StandardOutput.ReadToEndAsync();
            await process.WaitForExitAsync();

            if (process.ExitCode == 0)
            {
                _cachedVersion = output.Trim();
                return _cachedVersion;
            }

            return string.Empty;
        }
        catch
        {
            return string.Empty;
        }
    }

    public async Task<bool> IsNodeAvailableAsync()
    {
        var nodePath = await GetNodePathAsync();
        return !string.IsNullOrEmpty(nodePath) && File.Exists(nodePath);
    }

    public Task<string> GetNodeExecutablePathAsync()
    {
        return GetNodePathAsync();
    }

    private async Task<string> FindSystemNodeAsync()
    {
        try
        {
            var process = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = "where",
                    Arguments = "node",
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    UseShellExecute = false,
                    CreateNoWindow = true
                }
            };

            process.Start();
            var output = await process.StandardOutput.ReadToEndAsync();
            await process.WaitForExitAsync();

            if (process.ExitCode == 0 && !string.IsNullOrWhiteSpace(output))
            {
                var lines = output.Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries);
                if (lines.Length > 0)
                {
                    var nodePath = lines[0].Trim();
                    if (File.Exists(nodePath))
                    {
                        return nodePath;
                    }
                }
            }

            return string.Empty;
        }
        catch
        {
            return string.Empty;
        }
    }
}

using System;
using System.IO;
using System.Collections.Generic;
using System.Linq;
using PickTV.Player.Services;

namespace PickTV.Player.Scripting;

/// <summary>
/// MPV Lua 脚本管理器 - 管理脚本加载和通信
/// </summary>
public class MpvScriptManager
{
    private readonly IMpvPlayer _player;
    private readonly string _scriptsDir;
    private readonly Dictionary<string, bool> _loadedScripts = new();
    private FileSystemWatcher? _scriptWatcher;

    public event EventHandler<ScriptLoadedEventArgs>? ScriptLoaded;
    public event EventHandler<ScriptErrorEventArgs>? ScriptError;

    public MpvScriptManager(IMpvPlayer player, string configDir)
    {
        _player = player;
        _scriptsDir = Path.Combine(configDir, "scripts");

        EnsureScriptsDirectory();
    }

    /// <summary>
    /// 确保脚本目录存在
    /// </summary>
    private void EnsureScriptsDirectory()
    {
        if (!Directory.Exists(_scriptsDir))
        {
            Directory.CreateDirectory(_scriptsDir);
        }
    }

    /// <summary>
    /// 初始化脚本管理器
    /// </summary>
    public void Initialize()
    {
        // mpv 会通过 --config-dir 自动加载 <config-dir>/scripts 下的脚本；
        // 这里不再调用 SetOptionString("scripts", …)——scripts 是只读属性，运行期设置无效。
        ScanScripts();
    }

    /// <summary>
    /// 扫描脚本目录
    /// </summary>
    private void ScanScripts()
    {
        if (!Directory.Exists(_scriptsDir))
            return;

        var luaFiles = Directory.GetFiles(_scriptsDir, "*.lua", SearchOption.TopDirectoryOnly);

        foreach (var file in luaFiles)
        {
            var scriptName = Path.GetFileNameWithoutExtension(file);
            _loadedScripts[scriptName] = true;
            ScriptLoaded?.Invoke(this, new ScriptLoadedEventArgs(scriptName, file));
        }

        // 扫描脚本子目录
        var scriptDirs = Directory.GetDirectories(_scriptsDir);
        foreach (var dir in scriptDirs)
        {
            var dirName = Path.GetFileName(dir);
            var mainScript = Path.Combine(dir, "main.lua");

            if (File.Exists(mainScript))
            {
                _loadedScripts[dirName] = true;
                ScriptLoaded?.Invoke(this, new ScriptLoadedEventArgs(dirName, mainScript));
            }
        }

        System.Diagnostics.Debug.WriteLine($"已加载 {_loadedScripts.Count} 个脚本");
    }

    /// <summary>
    /// 启动脚本目录监控
    /// </summary>
    private void StartScriptWatcher()
    {
        _scriptWatcher = new FileSystemWatcher(_scriptsDir)
        {
            NotifyFilter = NotifyFilters.FileName | NotifyFilters.LastWrite,
            Filter = "*.lua",
            EnableRaisingEvents = true
        };

        _scriptWatcher.Created += OnScriptFileChanged;
        _scriptWatcher.Changed += OnScriptFileChanged;
        _scriptWatcher.Deleted += OnScriptFileDeleted;
    }

    private void OnScriptFileChanged(object sender, FileSystemEventArgs e)
    {
        var scriptName = Path.GetFileNameWithoutExtension(e.Name);
        System.Diagnostics.Debug.WriteLine($"脚本变化: {scriptName}");

        // MPV 需要重新加载脚本（通常需要重启播放器）
        // 这里只记录变化
        _loadedScripts[scriptName] = true;
    }

    private void OnScriptFileDeleted(object sender, FileSystemEventArgs e)
    {
        var scriptName = Path.GetFileNameWithoutExtension(e.Name);
        _loadedScripts.Remove(scriptName);
        System.Diagnostics.Debug.WriteLine($"脚本已删除: {scriptName}");
    }

    /// <summary>
    /// 发送脚本消息
    /// </summary>
    public void SendScriptMessage(string scriptName, params string[] args)
    {
        var command = new List<string> { "script-message-to", scriptName };
        command.AddRange(args);

        try
        {
            _player.Command(command.ToArray());
        }
        catch (Exception ex)
        {
            ScriptError?.Invoke(this, new ScriptErrorEventArgs(scriptName, ex.Message));
        }
    }

    /// <summary>
    /// 广播脚本消息（所有脚本）
    /// </summary>
    public void BroadcastScriptMessage(params string[] args)
    {
        var command = new List<string> { "script-message" };
        command.AddRange(args);

        try
        {
            _player.Command(command.ToArray());
        }
        catch (Exception ex)
        {
            ScriptError?.Invoke(this, new ScriptErrorEventArgs("broadcast", ex.Message));
        }
    }

    /// <summary>
    /// 获取已加载的脚本列表
    /// </summary>
    public IEnumerable<string> GetLoadedScripts()
    {
        return _loadedScripts.Keys.ToList();
    }

    /// <summary>
    /// 检查脚本是否已加载
    /// </summary>
    public bool IsScriptLoaded(string scriptName)
    {
        return _loadedScripts.ContainsKey(scriptName);
    }

    /// <summary>
    /// 获取脚本文件路径
    /// </summary>
    public string GetScriptPath(string scriptName)
    {
        var luaFile = Path.Combine(_scriptsDir, $"{scriptName}.lua");
        if (File.Exists(luaFile))
            return luaFile;

        var dirPath = Path.Combine(_scriptsDir, scriptName);
        if (Directory.Exists(dirPath))
        {
            var mainScript = Path.Combine(dirPath, "main.lua");
            if (File.Exists(mainScript))
                return mainScript;
        }

        return string.Empty;
    }

    /// <summary>
    /// 复制脚本文件到脚本目录
    /// </summary>
    public bool InstallScript(string sourcePath, string? targetName = null)
    {
        try
        {
            if (!File.Exists(sourcePath))
                return false;

            var fileName = targetName ?? Path.GetFileName(sourcePath);
            var targetPath = Path.Combine(_scriptsDir, fileName);

            File.Copy(sourcePath, targetPath, overwrite: true);

            var scriptName = Path.GetFileNameWithoutExtension(fileName);
            _loadedScripts[scriptName] = true;

            return true;
        }
        catch (Exception ex)
        {
            ScriptError?.Invoke(this, new ScriptErrorEventArgs("install", ex.Message));
            return false;
        }
    }

    /// <summary>
    /// 复制脚本目录
    /// </summary>
    public bool InstallScriptDirectory(string sourceDir, string? targetName = null)
    {
        try
        {
            if (!Directory.Exists(sourceDir))
                return false;

            var dirName = targetName ?? Path.GetFileName(sourceDir);
            var targetDir = Path.Combine(_scriptsDir, dirName);

            // 复制整个目录
            CopyDirectory(sourceDir, targetDir);

            _loadedScripts[dirName] = true;
            return true;
        }
        catch (Exception ex)
        {
            ScriptError?.Invoke(this, new ScriptErrorEventArgs("install-dir", ex.Message));
            return false;
        }
    }

    /// <summary>
    /// 递归复制目录
    /// </summary>
    private void CopyDirectory(string sourceDir, string targetDir)
    {
        Directory.CreateDirectory(targetDir);

        foreach (var file in Directory.GetFiles(sourceDir))
        {
            var fileName = Path.GetFileName(file);
            var targetFile = Path.Combine(targetDir, fileName);
            File.Copy(file, targetFile, overwrite: true);
        }

        foreach (var dir in Directory.GetDirectories(sourceDir))
        {
            var dirName = Path.GetFileName(dir);
            var targetSubDir = Path.Combine(targetDir, dirName);
            CopyDirectory(dir, targetSubDir);
        }
    }

    public void Dispose()
    {
        _scriptWatcher?.Dispose();
    }
}

/// <summary>
/// 脚本加载事件参数
/// </summary>
public class ScriptLoadedEventArgs : EventArgs
{
    public string ScriptName { get; }
    public string ScriptPath { get; }

    public ScriptLoadedEventArgs(string name, string path)
    {
        ScriptName = name;
        ScriptPath = path;
    }
}

/// <summary>
/// 脚本错误事件参数
/// </summary>
public class ScriptErrorEventArgs : EventArgs
{
    public string ScriptName { get; }
    public string ErrorMessage { get; }

    public ScriptErrorEventArgs(string name, string message)
    {
        ScriptName = name;
        ErrorMessage = message;
    }
}

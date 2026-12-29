using System;
using System.IO;
using System.Threading.Tasks;

namespace PickTV.Player.Services;

/// <summary>
/// MPV 配置管理器 —— 现在只做「路径解析 + Profile 切换」。
///
/// 历史实现会在 %LOCALAPPDATA%\PickTV\portable_config 生成一份最小 mpv.conf/input.conf，
/// 结果把 mpv-Yaozhi 自带的 uosc / uosc_danmaku / adaptive-quality / dynamic-crop 等脚本全部挡掉。
/// 现在统一走 <see cref="MpvPaths"/>：
///   - 配置目录 = 只读 bundle（&lt;mpv.exe 目录&gt;\portable_config）；
///   - 运行态     = %LOCALAPPDATA%\PickTV\mpv（由 <see cref="MpvLaunchOptions"/> 下发）。
/// </summary>
public class MpvConfigManager
{
    private readonly IMpvPlayer _player;

    public MpvConfigManager(IMpvPlayer player)
    {
        _player = player;
    }

    /// <summary>只读的 mpv-Yaozhi 配置目录（bundle）。</summary>
    public string GetConfigDirectory() => MpvPaths.BundleConfigDir;

    /// <summary>可写的运行态目录。</summary>
    public string GetStateDirectory() => MpvPaths.StateRoot;

    /// <summary>脚本目录（bundle/scripts，由 mpv 自动加载）。</summary>
    public string GetScriptsDirectory() => Path.Combine(MpvPaths.BundleConfigDir, "scripts");

    public bool ConfigExists() => File.Exists(Path.Combine(MpvPaths.BundleConfigDir, "mpv.conf"));

    /// <summary>
    /// 兼容旧调用：不再生成配置，只确保运行态目录存在，并返回 bundle 是否可用。
    /// 实际的 config-dir / 状态目录由 <see cref="MpvLaunchOptions.ApplyTo"/> 在 Initialize() 之前统一下发。
    /// </summary>
    public Task<bool> LoadConfigAsync()
    {
        MpvPaths.EnsureState();
        return Task.FromResult(MpvPaths.BundleExists);
    }

    /// <summary>兼容旧调用：不再写 input.conf（bundle 自带 input.conf）。</summary>
    public Task CreateDefaultInputConfigAsync() => Task.CompletedTask;

    /// <summary>把启动参数下发给播放器（Initialize() 之前调用）。</summary>
    public void ConfigureLaunch(MpvLaunchOptions options) => options.ApplyTo(_player);

    /// <summary>应用配置 Profile。</summary>
    public void ApplyProfile(string profileName)
    {
        try
        {
            _player.Command(new[] { "apply-profile", profileName });
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"应用 Profile 失败: {ex.Message}");
        }
    }

    /// <summary>重载 bundle 的 mpv.conf。</summary>
    public void ReloadConfig()
    {
        try
        {
            _player.Command(new[] { "load-config-file", Path.Combine(MpvPaths.BundleConfigDir, "mpv.conf") });
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"重载配置失败: {ex.Message}");
        }
    }
}

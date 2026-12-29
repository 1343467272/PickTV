using System.Threading.Tasks;

namespace PickTV.Core.Services;

/// <summary>
/// 从 <see cref="IConfigService"/> 加载并持有 <see cref="StartupOptions"/>。
/// 键名与安卓设置一一对应，默认全部开启；读取失败保持内置默认值。
/// </summary>
public sealed class StartupSettingsService
{
    public const string KeyRaceEnabled = "Startup.RaceEnabled";
    public const string KeyMaxLines = "Startup.MaxLines";
    public const string KeyProbeTimeoutMs = "Startup.ProbeTimeoutMs";
    public const string KeySwitchAfterMs = "Startup.SwitchAfterMs";
    public const string KeyPreconnect = "Startup.Preconnect";
    public const string KeyStartBufferMs = "Player.StartBufferMs";
    public const string KeyDetailPreload = "Startup.DetailPreload";
    public const string KeyHistoryPreload = "Startup.HistoryPreload";
    public const string KeyHistoryPreloadCount = "Startup.HistoryPreloadCount";

    public StartupOptions Options { get; } = new();

    public async Task LoadOptionsAsync(IConfigService configService)
    {
        if (configService == null)
        {
            return;
        }

        try
        {
            Options.RaceEnabled = await configService.GetAsync(KeyRaceEnabled, true);
            Options.ApplyMaxLines(await configService.GetAsync(KeyMaxLines, StartupOptions.DefaultMaxLines));
            Options.ApplyProbeTimeoutMs(await configService.GetAsync(KeyProbeTimeoutMs, StartupOptions.DefaultProbeTimeoutMs));
            Options.ApplySwitchAfterMs(await configService.GetAsync(KeySwitchAfterMs, StartupOptions.DefaultSwitchAfterMs));
            Options.PreconnectEnabled = await configService.GetAsync(KeyPreconnect, true);
            Options.ApplyStartBufferMs(await configService.GetAsync(KeyStartBufferMs, StartupOptions.DefaultStartBufferMs));
            Options.DetailPreloadEnabled = await configService.GetAsync(KeyDetailPreload, true);
            Options.HistoryPreloadEnabled = await configService.GetAsync(KeyHistoryPreload, true);
            Options.ApplyHistoryPreloadCount(
                await configService.GetAsync(KeyHistoryPreloadCount, StartupOptions.DefaultHistoryPreloadCount));
        }
        catch
        {
            // 设置是可选优化；读取失败保持默认值。
        }
    }
}

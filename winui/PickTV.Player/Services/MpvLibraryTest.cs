using System;
using System.Runtime.InteropServices;
using System.Text;

namespace PickTV.Player.Services;

/// <summary>
/// MPV 可用性检测（调试页展示用）。
///
/// 注意：应用实际选择的模式以 <see cref="MpvPlayerFactory.Detect"/> 为准。
/// mpv-Yaozhi 发行版只提供 mpv.exe（没有 libmpv/mpv-2.dll），
/// 因此“没有 mpv-2.dll”并不等于“没有 mpv”。
/// </summary>
public static class MpvLibraryTest
{
    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr mpv_client_api_version();

    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr mpv_create();

    [DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern void mpv_terminate_destroy(IntPtr ctx);

    /// <summary>尝试加载 libmpv 并读取 API 版本。</summary>
    public static bool TryGetLibMpvApiVersion(out string version, out string? error)
    {
        version = string.Empty;
        error = null;

        try
        {
            MpvNativeLibrary.EnsureResolver();
            var raw = mpv_client_api_version();
            var value = raw.ToInt64();
            version = $"{((value >> 16) & 0xFFFF)}.{value & 0xFFFF}";
            return true;
        }
        catch (DllNotFoundException ex)
        {
            error = ex.Message;
            return false;
        }
        catch (BadImageFormatException ex)
        {
            error = ex.Message;
            return false;
        }
        catch (Exception ex)
        {
            error = ex.Message;
            return false;
        }
    }

    /// <summary>测试 MPV 是否可用（任意模式），返回可读摘要。</summary>
    public static string TestLibrary()
    {
        return FormatStatus(MpvPlayerFactory.Detect(AppContext.BaseDirectory));
    }

    /// <summary>MPV 是否可用（libmpv 或 mpv.exe 任一）。</summary>
    public static bool IsLibraryAvailable()
    {
        return MpvPlayerFactory.Detect(AppContext.BaseDirectory).IsAvailable;
    }

    public static string FormatStatus(MpvAvailability availability)
    {
        var sb = new StringBuilder();

        switch (availability.Mode)
        {
            case MpvPlayerMode.LibMpv:
                sb.AppendLine("✓ MPV 可用：libmpv（mpv-2.dll）");
                sb.AppendLine($"  DLL: {availability.LibraryPath}");
                sb.AppendLine($"  API 版本: {availability.Version}");
                sb.AppendLine("  模式: 进程内播放");
                break;

            case MpvPlayerMode.Process:
                sb.AppendLine("✓ MPV 可用：进程模式（mpv.exe）");
                sb.AppendLine($"  程序: {availability.ExecutablePath}");
                sb.AppendLine($"  版本: {availability.Version ?? "未知"}");
                sb.AppendLine("  说明: 未使用 libmpv（mpv-2.dll 不存在），mpv-Yaozhi 发行版即此模式");
                if (!string.IsNullOrEmpty(availability.Error))
                {
                    sb.AppendLine($"  提示: {availability.Error}");
                }
                break;

            default:
                sb.AppendLine("✗ 未找到 MPV");
                sb.AppendLine($"  错误: {availability.Error ?? "未找到 mpv-2.dll 或 mpv.exe"}");
                sb.AppendLine($"  应用程序目录: {AppContext.BaseDirectory}");
                sb.AppendLine("  处理: 把 mpv-Yaozhi 解压后的 mpv.exe、lua51.dll、portable_config 放到应用程序目录，");
                sb.AppendLine("        或设置环境变量 PICKTV_MPV_SOURCE 指向解压目录后重新构建（详见 MPV_YAOZHI_SETUP.md）");
                if (!string.IsNullOrEmpty(availability.SearchDescription))
                {
                    sb.AppendLine($"  已搜索: {availability.SearchDescription}");
                }
                break;
        }

        return sb.ToString();
    }
}

using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace PickTV.TranscodeTray;

/// <summary>Well-known locations and the small amount of host discovery the tray needs.</summary>
internal static class AppPaths
{
    private static string? _lanAddress;

    public static string DataDir => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "PickTV");

    /// <summary>Extracted fMP4 segments; matches the directory the tray passes to the service.</summary>
    public static string WorkDir => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PickTV", "work");

    private static string LogDir => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PickTV", "logs");

    public static string LogFile(AppSettings settings) => Path.Combine(LogDir, $"transcode-server-{settings.Port}.log");

    /// <summary>The IPv4 address a phone on the same LAN should dial, without the port.</summary>
    public static string LanAddress()
    {
        if (_lanAddress is not null) return _lanAddress;

        List<(string Address, bool HasGateway)> candidates = [];
        foreach (NetworkInterface nic in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (nic.OperationalStatus != OperationalStatus.Up) continue;
            if (nic.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;

            IPInterfaceProperties properties = nic.GetIPProperties();
            bool gateway = properties.GatewayAddresses.Any(g =>
                g.Address.AddressFamily == AddressFamily.InterNetwork && !g.Address.Equals(IPAddress.Any));

            foreach (UnicastIPAddressInformation unicast in properties.UnicastAddresses)
            {
                if (unicast.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                if (IPAddress.IsLoopback(unicast.Address)) continue;
                candidates.Add((unicast.Address.ToString(), gateway));
            }
        }

        // Prefer the adapter that actually has a default gateway (the Wi-Fi/Ethernet used for LAN);
        // Hyper-V and WSL adapters usually have none, so they sort last.
        _lanAddress = candidates.OrderByDescending(c => c.HasGateway).Select(c => c.Address).FirstOrDefault() ?? "127.0.0.1";
        return _lanAddress;
    }

    /// <summary>
    /// Finds transcode-server.exe: an explicit setting wins, then the tray's own directory, then
    /// the usual build outputs so a developer checkout works without configuration.
    /// </summary>
    public static string? ResolveServerExe(AppSettings settings)
    {
        List<string> candidates = [];
        if (!string.IsNullOrWhiteSpace(settings.ServerPath)) candidates.Add(settings.ServerPath);

        string baseDir = AppContext.BaseDirectory;
        candidates.Add(Path.Combine(baseDir, "transcode-server.exe"));
        candidates.Add(Path.Combine(baseDir, "..", "transcode-server", "transcode-server.exe"));
        candidates.Add(Path.Combine(baseDir, "..", "..", "..", "..", ".transcode", "transcode-server.exe"));
        candidates.Add(Path.Combine(baseDir, "..", "dist", "transcode-server.exe"));

        foreach (string candidate in candidates)
        {
            string full;
            try { full = Path.GetFullPath(candidate); }
            catch { continue; }
            if (File.Exists(full)) return full;
        }
        return null;
    }

    /// <summary>Finds ffmpeg, preferring an explicit setting and the scoop shim this project uses.</summary>
    public static string ResolveFFmpeg(AppSettings settings)
    {
        if (!string.IsNullOrWhiteSpace(settings.FFmpegPath) && File.Exists(settings.FFmpegPath)) return settings.FFmpegPath;

        string scoop = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "scoop", "shims", "ffmpeg.exe");
        if (File.Exists(scoop)) return scoop;

        string? server = ResolveServerExe(settings);
        if (server is not null)
        {
            string sibling = Path.Combine(Path.GetDirectoryName(server)!, "ffmpeg.exe");
            if (File.Exists(sibling)) return sibling;
        }
        return "";
    }

    /// <summary>Anime4K glsl root bundled with the Windows client, used as the default shader path.</summary>
    public static string ResolveShaderRoot(AppSettings settings)
    {
        if (!string.IsNullOrWhiteSpace(settings.ShaderRoot) && Directory.Exists(settings.ShaderRoot)) return settings.ShaderRoot;

        string baseDir = AppContext.BaseDirectory;
        string[] candidates =
        [
            Path.Combine(baseDir, "shaders", "Anime4K", "glsl"),
            Path.Combine(baseDir, "..", "winui", "third_party", "mpv-Yaozhi", "portable_config", "shaders", "Anime4K", "glsl"),
            Path.Combine(baseDir, "..", "..", "winui", "third_party", "mpv-Yaozhi", "portable_config", "shaders", "Anime4K", "glsl"),
            Path.Combine(baseDir, "..", "..", "..", "..", "winui", "third_party", "mpv-Yaozhi", "portable_config", "shaders", "Anime4K", "glsl"),
        ];
        foreach (string candidate in candidates)
        {
            string full;
            try { full = Path.GetFullPath(candidate); }
            catch { continue; }
            if (Directory.Exists(full)) return full;
        }
        return "";
    }
}

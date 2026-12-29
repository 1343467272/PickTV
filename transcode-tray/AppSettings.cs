using System.Text.Json;
using System.Text.Json.Serialization;

namespace PickTV.TranscodeTray;

/// <summary>
/// Tray configuration, stored at <c>%APPDATA%\PickTV\transcode-tray.json</c>.
///
/// <para>Only values the user actually changed need to be present: a missing file, or missing
/// properties inside it, fall back to the defaults below.</para>
/// </summary>
public sealed class AppSettings
{
    /// <summary>HTTP port the Android client and the tray both use.</summary>
    public int Port { get; set; } = 8099;

    /// <summary>Explicit path to transcode-server.exe; empty means "look next to the tray".</summary>
    public string ServerPath { get; set; } = "";

    /// <summary>ffmpeg executable; empty means "look in scoop, next to the server, then PATH".</summary>
    public string FFmpegPath { get; set; } = "";

    /// <summary>Anime4K glsl root; empty lets the service auto-detect the bundled shaders.</summary>
    public string ShaderRoot { get; set; } = "";

    public int MaxSessions { get; set; } = 2;

    /// <summary>auto | hevc_nvenc | hevc_qsv | libx265</summary>
    public string VideoCodec { get; set; } = "auto";

    /// <summary>Encoder quality (CQ/CRF).</summary>
    public int Crf { get; set; } = 23;

    /// <summary>HEVC Main10 output. Rejected by the service for the shader profiles.</summary>
    public bool TenBit { get; set; }

    /// <summary>
    /// How much segment data one session may hold in memory, in megabytes; 0 keeps everything. The
    /// service streams segments straight out of RAM, so this is the whole working set and nothing is
    /// written to the disk.
    /// </summary>
    public int MemLimitMb { get; set; } = 2048;

    /// <summary>Start the service as soon as the tray starts.</summary>
    public bool AutoStart { get; set; } = true;

    /// <summary>Register the tray in HKCU\...\Run.</summary>
    public bool StartWithWindows { get; set; }

    /// <summary>How long to wait for the first successful /healthz after starting the service.</summary>
    [JsonIgnore]
    public TimeSpan StartTimeout { get; set; } = TimeSpan.FromSeconds(45);

    /// <summary>Command line handed to transcode-server.exe.</summary>
    public List<string> BuildArguments()
    {
        List<string> args =
        [
            "-addr", $":{Port}",
            "-work", AppPaths.WorkDir,
            "-max-sessions", MaxSessions.ToString(),
            "-vcodec", string.IsNullOrWhiteSpace(VideoCodec) ? "auto" : VideoCodec,
            "-vcrf", Crf.ToString(),
            "-mem-limit", Math.Max(0, MemLimitMb).ToString(),
        ];
        if (TenBit) args.Add("-tenbit");
        if (!string.IsNullOrWhiteSpace(FFmpegPath)) { args.Add("-ffmpeg"); args.Add(FFmpegPath); }
        if (!string.IsNullOrWhiteSpace(ShaderRoot)) { args.Add("-shaders"); args.Add(ShaderRoot); }
        return args;
    }

    /// <summary>Host:port string the Android app's "Windows 端地址" field expects.</summary>
    public string ClientAddress() => $"{AppPaths.LanAddress()}:{Port}";

    /// <summary>
    /// Fills in paths the user never configured, so a fresh copy works without any setup: the
    /// service binary next to the tray, the scoop ffmpeg shim, and the bundled Anime4K shaders.
    /// </summary>
    public AppSettings ApplyPathDefaults()
    {
        bool changed = false;
        if (string.IsNullOrWhiteSpace(ServerPath) && AppPaths.ResolveServerExe(this) is string exe)
        {
            ServerPath = exe;
            changed = true;
        }
        if (string.IsNullOrWhiteSpace(FFmpegPath))
        {
            FFmpegPath = AppPaths.ResolveFFmpeg(this);
            changed |= FFmpegPath.Length > 0;
        }
        if (string.IsNullOrWhiteSpace(ShaderRoot))
        {
            ShaderRoot = AppPaths.ResolveShaderRoot(this);
            changed |= ShaderRoot.Length > 0;
        }
        if (changed)
        {
            try { Save(); } catch { /* a read-only profile is not fatal */ }
        }
        return this;
    }

    public static string ConfigPath => Path.Combine(AppPaths.DataDir, "transcode-tray.json");

    public static AppSettings Load()
    {
        try
        {
            if (File.Exists(ConfigPath))
                return JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(ConfigPath)) ?? new AppSettings();
        }
        catch
        {
            // A corrupt config must not stop the tray from starting; defaults are always usable.
        }
        return new AppSettings();
    }

    public void Save()
    {
        Directory.CreateDirectory(AppPaths.DataDir);
        File.WriteAllText(ConfigPath, JsonSerializer.Serialize(this, new JsonSerializerOptions { WriteIndented = true }));
    }
}

using System;

namespace PickTV.Player.Services;

/// <summary>
/// mpv-Yaozhi 的一个版本。来源有三类：随应用分发的内置版本（<see cref="IsBundled"/>）、
/// 已下载到 %LOCALAPPDATA%\PickTV\mpv\versions 的版本（<see cref="IsInstalled"/>）、
/// 以及 GitHub Releases 上可下载的版本（<see cref="DownloadUrl"/> 非空）。
/// </summary>
public sealed class MpvVersionInfo
{
    /// <summary>稳定标识：用于版本目录名与去重（通常是解析出的版本号，如 "1.0.2"）。</summary>
    public string Id { get; set; } = string.Empty;

    /// <summary>版本号，如 "1.0.2"；无法解析时为 Release tag。</summary>
    public string Version { get; set; } = string.Empty;

    /// <summary>展示名，如 "mpv-Yaozhi 1.0.2"。</summary>
    public string DisplayName { get; set; } = string.Empty;

    /// <summary>是否为 GitHub 预发布（internal）版本。</summary>
    public bool IsPrerelease { get; set; }

    /// <summary>发布时间（用于排序与升级/降级判断）。</summary>
    public DateTimeOffset? PublishedAt { get; set; }

    /// <summary>Release 更新说明（可为空）。</summary>
    public string? ReleaseNotes { get; set; }

    /// <summary>发行包文件名，如 "mpv-Yaozhi-1.0.2.7z"。</summary>
    public string? AssetName { get; set; }

    /// <summary>发行包下载地址。</summary>
    public string? DownloadUrl { get; set; }

    /// <summary>发行包大小（字节）。</summary>
    public long SizeBytes { get; set; }

    /// <summary>是否为随应用分发的内置版本。</summary>
    public bool IsBundled { get; set; }

    /// <summary>是否已下载到本机。</summary>
    public bool IsInstalled { get; set; }

    /// <summary>是否为当前正在使用的版本。</summary>
    public bool IsActive { get; set; }

    /// <summary>已安装版本的目录（内置版本为应用目录）。</summary>
    public string? InstallPath { get; set; }
}

/// <summary>一次版本下载/解压的进度。</summary>
public sealed class MpvVersionProgress
{
    /// <summary>阶段，如 "下载中" / "解压中" / "安装中"。</summary>
    public string Stage { get; init; } = string.Empty;

    /// <summary>百分比 0-100；小于 0 表示不确定进度。</summary>
    public double Percentage { get; init; } = -1;

    /// <summary>补充信息，如 "12.3/334.8 MB"。</summary>
    public string? Detail { get; init; }
}

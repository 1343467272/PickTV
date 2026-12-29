using System;

namespace PickTV.Core.Models;

/// <summary>
/// 推送项目
/// </summary>
public class PushItem
{
    public string Id { get; set; } = Guid.NewGuid().ToString();

    /// <summary>
    /// 推送URL
    /// </summary>
    public string Url { get; set; } = string.Empty;

    /// <summary>
    /// 推送标题
    /// </summary>
    public string Title { get; set; } = string.Empty;

    /// <summary>
    /// 推送描述
    /// </summary>
    public string Description { get; set; } = string.Empty;

    /// <summary>
    /// 推送类型（video, playlist, etc.）
    /// </summary>
    public string Type { get; set; } = "video";

    /// <summary>
    /// 推送来源
    /// </summary>
    public string Source { get; set; } = string.Empty;

    /// <summary>
    /// 是否已播放
    /// </summary>
    public bool IsPlayed { get; set; }

    /// <summary>
    /// 推送时间
    /// </summary>
    public DateTime PushedAt { get; set; } = DateTime.Now;

    /// <summary>
    /// 额外数据（JSON）
    /// </summary>
    public string? ExtraData { get; set; }
}

/// <summary>
/// 推送配置
/// </summary>
public class PushConfiguration
{
    /// <summary>
    /// 是否启用推送功能
    /// </summary>
    public bool IsEnabled { get; set; } = true;

    /// <summary>
    /// 推送端口
    /// </summary>
    public int Port { get; set; } = 9978;

    /// <summary>
    /// 是否自动播放推送内容
    /// </summary>
    public bool AutoPlay { get; set; } = false;

    /// <summary>
    /// 推送历史保存天数
    /// </summary>
    public int HistoryRetentionDays { get; set; } = 30;
}

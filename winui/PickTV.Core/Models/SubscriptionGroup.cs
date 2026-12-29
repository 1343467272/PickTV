using System;

namespace PickTV.Core.Models;

/// <summary>
/// 订阅分组
/// </summary>
public class SubscriptionGroup
{
    public string Id { get; set; } = Guid.NewGuid().ToString();

    /// <summary>
    /// 分组名称
    /// </summary>
    public string Name { get; set; } = string.Empty;

    /// <summary>
    /// 分组描述
    /// </summary>
    public string? Description { get; set; }

    /// <summary>
    /// 分组图标（Emoji 或字符）
    /// </summary>
    public string? Icon { get; set; }

    /// <summary>
    /// 分组颜色（HEX 格式）
    /// </summary>
    public string? Color { get; set; }

    /// <summary>
    /// 排序顺序
    /// </summary>
    public int SortOrder { get; set; }

    /// <summary>
    /// 创建时间
    /// </summary>
    public DateTime CreatedAt { get; set; } = DateTime.Now;

    /// <summary>
    /// 是否为默认分组
    /// </summary>
    public bool IsDefault { get; set; }
}

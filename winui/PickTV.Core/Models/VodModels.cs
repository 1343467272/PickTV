using System;
using System.Collections.Generic;

namespace PickTV.Core.Models;

/// <summary>
/// 影片详情
/// </summary>
public class VodItem
{
    /// <summary>
    /// 影片ID
    /// </summary>
    public string Id { get; set; } = string.Empty;

    /// <summary>
    /// 影片名称
    /// </summary>
    public string Name { get; set; } = string.Empty;

    /// <summary>
    /// 海报URL
    /// </summary>
    public string Picture { get; set; } = string.Empty;

    /// <summary>
    /// 备注（更新状态/集数等）
    /// </summary>
    public string Remarks { get; set; } = string.Empty;

    /// <summary>
    /// 简介
    /// </summary>
    public string Content { get; set; } = string.Empty;

    /// <summary>
    /// 年份
    /// </summary>
    public string Year { get; set; } = string.Empty;

    /// <summary>
    /// 地区
    /// </summary>
    public string Area { get; set; } = string.Empty;

    /// <summary>
    /// 演员
    /// </summary>
    public string Actor { get; set; } = string.Empty;

    /// <summary>
    /// 导演
    /// </summary>
    public string Director { get; set; } = string.Empty;

    /// <summary>
    /// 分类
    /// </summary>
    public string Type { get; set; } = string.Empty;

    /// <summary>
    /// 语言
    /// </summary>
    public string Lang { get; set; } = string.Empty;

    /// <summary>
    /// CatVod vod_tag（"folder"/"action" 表示目录项）。
    /// </summary>
    public string? Tag { get; set; }

    /// <summary>是否目录项：点击应下钻分类而不是进详情。</summary>
    public bool IsFolder =>
        string.Equals(Tag, "folder", StringComparison.OrdinalIgnoreCase) ||
        string.Equals(Tag, "action", StringComparison.OrdinalIgnoreCase);

    /// <summary>
    /// 播放线路列表
    /// </summary>
    public List<PlayLine> PlayLines { get; set; } = new();
}

/// <summary>CatVod 分类筛选项（来自 /home 或 /category 响应里的 filters）。</summary>
public class VodFilter
{
    public string Key { get; set; } = string.Empty;

    public string Name { get; set; } = string.Empty;

    /// <summary>默认值（客户端应作为 extend 的初始值）。</summary>
    public string Init { get; set; } = string.Empty;

    public List<VodFilterValue> Values { get; set; } = new();
}

/// <summary>筛选项的一个可选值（n=显示名，v=传回服务端的值）。</summary>
public class VodFilterValue
{
    public string Name { get; set; } = string.Empty;

    public string Value { get; set; } = string.Empty;

    public override string ToString() => Name;
}

/// <summary>
/// 播放线路
/// </summary>
public class PlayLine
{
    /// <summary>
    /// 线路名称（如"线路1"、"高清"等）
    /// </summary>
    public string Name { get; set; } = string.Empty;

    /// <summary>
    /// 剧集列表
    /// </summary>
    public List<Episode> Episodes { get; set; } = new();
}

/// <summary>
/// 剧集
/// </summary>
public class Episode
{
    /// <summary>
    /// 剧集名称（如"第1集"）
    /// </summary>
    public string Name { get; set; } = string.Empty;

    /// <summary>
    /// 播放URL
    /// </summary>
    public string Url { get; set; } = string.Empty;

    /// <summary>
    /// 索引（从0开始）
    /// </summary>
    public int Index { get; set; }
}

/// <summary>
/// 视频分类
/// </summary>
public class VodCategory
{
    /// <summary>
    /// 分类ID
    /// </summary>
    public string Id { get; set; } = string.Empty;

    /// <summary>
    /// 分类名称
    /// </summary>
    public string Name { get; set; } = string.Empty;

    /// <summary>
    /// 分类类型
    /// </summary>
    public string Type { get; set; } = string.Empty;

    /// <summary>
    /// 父分类ID
    /// </summary>
    public string? ParentId { get; set; }
}

/// <summary>
/// 分类页结果
/// </summary>
public partial class VodCatalogPage
{
    /// <summary>
    /// 影片列表
    /// </summary>
    public List<VodItem> Items { get; set; } = new();

    /// <summary>
    /// 分类列表
    /// </summary>
    public List<VodCategory> Categories { get; set; } = new();

    /// <summary>
    /// 当前页码
    /// </summary>
    public int Page { get; set; }

    /// <summary>
    /// 总页数
    /// </summary>
    public int PageCount { get; set; }

    /// <summary>
    /// 总数量
    /// </summary>
    public int TotalCount { get; set; }

    /// <summary>
    /// 每页数量
    /// </summary>
    public int Limit { get; set; }

    /// <summary>
    /// 总数量（别名）
    /// </summary>
    public int Total { get; set; }

    /// <summary>
    /// 分类筛选项：type_id → 该分类的筛选定义。
    /// </summary>
    public Dictionary<string, List<VodFilter>> Filters { get; set; } = new();
}

/// <summary>
/// 播放源解析结果
/// </summary>
public class PlaybackSource
{
    /// <summary>
    /// 直接播放URL
    /// </summary>
    public string? Url { get; set; }

    /// <summary>
    /// 需要嗅探的URL（通过WebView2）
    /// </summary>
    public string? WebSniffUrl { get; set; }

    /// <summary>
    /// HTTP请求头
    /// </summary>
    public Dictionary<string, string> Headers { get; set; } = new();

    /// <summary>
    /// 解析器名称
    /// </summary>
    public string? ParserName { get; set; }

    /// <summary>
    /// 弹幕源列表
    /// </summary>
    public List<DanmakuSource> Danmakus { get; set; } = new();

    /// <summary>
    /// 流媒体格式（HLS/DASH等）
    /// </summary>
    public string? ManifestKind { get; set; }

    /// <summary>
    /// 额外元数据
    /// </summary>
    public Dictionary<string, object> Extra { get; set; } = new();
}

/// <summary>
/// 弹幕源
/// </summary>
public class DanmakuSource
{
    /// <summary>
    /// 弹幕URL
    /// </summary>
    public string Url { get; set; } = string.Empty;

    /// <summary>
    /// 弹幕格式（如bilibili、dandan等）
    /// </summary>
    public string Format { get; set; } = string.Empty;
}

/// <summary>
/// 播放请求
/// </summary>
public class PlaybackRequest
{
    /// <summary>
    /// 站点信息
    /// </summary>
    public Site Site { get; set; } = null!;

    /// <summary>
    /// 影片信息
    /// </summary>
    public VodItem MediaItem { get; set; } = null!;

    /// <summary>
    /// 选中的播放线路
    /// </summary>
    public PlayLine PlayLine { get; set; } = null!;

    /// <summary>
    /// 当前剧集
    /// </summary>
    public Episode Episode { get; set; } = null!;

    /// <summary>
    /// 配置ID（用于历史记录关联）
    /// </summary>
    public string ConfigId { get; set; } = string.Empty;

    /// <summary>
    /// 续播位置（毫秒）
    /// </summary>
    public long ResumePositionMs { get; set; }

    /// <summary>
    /// 播放速度
    /// </summary>
    public double ResumeSpeed { get; set; } = 1.0;
}

/// <summary>
/// VOD 详情（用于 Spider 服务）
/// </summary>
public class VodDetail
{
    public string Id { get; set; } = string.Empty;
    public string Name { get; set; } = string.Empty;
    public string Picture { get; set; } = string.Empty;
    public string Type { get; set; } = string.Empty;
    public string Year { get; set; } = string.Empty;
    public string Area { get; set; } = string.Empty;
    public string Director { get; set; } = string.Empty;
    public string Actor { get; set; } = string.Empty;
    public string Description { get; set; } = string.Empty;
    public string Remarks { get; set; } = string.Empty;
    public string PlayFrom { get; set; } = string.Empty;
    public string PlayUrl { get; set; } = string.Empty;
}

/// <summary>
/// VOD 搜索结果（用于 Spider 服务）
/// </summary>
public class VodSearchResult
{
    public List<VodItem> Items { get; set; } = new();
    public int Page { get; set; }
    public int PageCount { get; set; }
    public int Limit { get; set; }
    public int Total { get; set; }
}

namespace PickTV.WinUI.Services;

/// <summary>
/// 全局 UI 偏好（卡片副标题/角标等），启动时从 AppSetting 载入。
///
/// 说明：这些偏好只在页面（重新）构建卡片或创建播放器时求值，修改后回到首页/分类页、
/// 或下一集播放即可看到效果。
/// </summary>
public static class UiPreferences
{
    /// <summary>是否显示卡片副标题（备注/评分行）。</summary>
    public static bool ShowCardSubtitle { get; set; } = true;

    /// <summary>是否在卡片右上角显示角标（备注/评分）。</summary>
    public static bool ShowCardBadge { get; set; } = false;
}

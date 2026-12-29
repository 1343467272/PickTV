using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Animation;

namespace PickTV.WinUI.Helpers;

/// <summary>
/// 页面导航动画助手
/// </summary>
public static class NavigationAnimationHelper
{
    /// <summary>
    /// 获取页面进入动画
    /// </summary>
    public static NavigationTransitionInfo GetEnterAnimation()
    {
        return new EntranceNavigationTransitionInfo();
    }

    /// <summary>
    /// 获取页面退出动画
    /// </summary>
    public static NavigationTransitionInfo GetExitAnimation()
    {
        return new DrillInNavigationTransitionInfo();
    }

    /// <summary>
    /// 获取滑动动画
    /// </summary>
    public static NavigationTransitionInfo GetSlideAnimation()
    {
        return new SlideNavigationTransitionInfo();
    }

    /// <summary>
    /// 获取淡入淡出动画
    /// </summary>
    public static NavigationTransitionInfo GetFadeAnimation()
    {
        return new SuppressNavigationTransitionInfo();
    }

    /// <summary>
    /// 为元素添加进入动画
    /// </summary>
    public static void AddEntranceAnimation(UIElement element, int delayMs = 0)
    {
        var storyboard = new Storyboard();

        // 透明度动画
        var fadeInAnimation = new DoubleAnimation
        {
            From = 0,
            To = 1,
            Duration = new Duration(TimeSpan.FromMilliseconds(400)),
            BeginTime = TimeSpan.FromMilliseconds(delayMs),
            EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
        };

        Storyboard.SetTarget(fadeInAnimation, element);
        Storyboard.SetTargetProperty(fadeInAnimation, "Opacity");
        storyboard.Children.Add(fadeInAnimation);

        // 平移动画
        var translateAnimation = new DoubleAnimation
        {
            From = 30,
            To = 0,
            Duration = new Duration(TimeSpan.FromMilliseconds(400)),
            BeginTime = TimeSpan.FromMilliseconds(delayMs),
            EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
        };

        // 需要为元素创建 TranslateTransform
        var transform = new Microsoft.UI.Xaml.Media.TranslateTransform();
        element.RenderTransform = transform;

        Storyboard.SetTarget(translateAnimation, transform);
        Storyboard.SetTargetProperty(translateAnimation, "Y");
        storyboard.Children.Add(translateAnimation);

        element.Opacity = 0;
        storyboard.Begin();
    }

    /// <summary>
    /// 为列表项添加交错动画
    /// </summary>
    public static void AddStaggeredAnimation(ItemsControl itemsControl, int baseDelayMs = 0, int incrementMs = 50)
    {
        if (itemsControl.ItemsPanelRoot == null)
            return;

        int index = 0;
        foreach (var child in itemsControl.ItemsPanelRoot.Children)
        {
            if (child is UIElement element)
            {
                AddEntranceAnimation(element, baseDelayMs + (index * incrementMs));
                index++;
            }
        }
    }
}

/// <summary>
/// 响应式布局助手
/// </summary>
public static class ResponsiveLayoutHelper
{
    /// <summary>
    /// 根据窗口宽度获取列数
    /// </summary>
    public static int GetColumnCount(double windowWidth)
    {
        return windowWidth switch
        {
            < 600 => 2,      // 手机
            < 900 => 3,      // 平板竖屏
            < 1200 => 4,     // 平板横屏/小窗口
            < 1600 => 5,     // 标准桌面
            _ => 6           // 大屏幕
        };
    }

    /// <summary>
    /// 根据窗口宽度获取网格大小
    /// </summary>
    public static double GetGridItemSize(double windowWidth)
    {
        var columnCount = GetColumnCount(windowWidth);
        var padding = 40; // 左右边距
        var spacing = 16; // 间距
        var totalSpacing = spacing * (columnCount - 1);
        return (windowWidth - padding - totalSpacing) / columnCount;
    }

    /// <summary>
    /// 判断是否为紧凑模式（窄屏）
    /// </summary>
    public static bool IsCompactMode(double windowWidth)
    {
        return windowWidth < 900;
    }

    /// <summary>
    /// 获取自适应间距
    /// </summary>
    public static double GetAdaptiveSpacing(double windowWidth)
    {
        return windowWidth switch
        {
            < 600 => 8,
            < 900 => 12,
            _ => 16
        };
    }
}

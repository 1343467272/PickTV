using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using System;
using System.Threading.Tasks;
using Windows.Foundation;

namespace PickTV.WinUI.Controls;

/// <summary>
/// 骨架屏控件 - 显示加载占位符
/// </summary>
public sealed partial class SkeletonView : UserControl
{
    public static readonly DependencyProperty IsLoadingProperty =
        DependencyProperty.Register(
            nameof(IsLoading),
            typeof(bool),
            typeof(SkeletonView),
            new PropertyMetadata(true, OnIsLoadingChanged));

    public static readonly DependencyProperty SkeletonTypeProperty =
        DependencyProperty.Register(
            nameof(SkeletonType),
            typeof(SkeletonType),
            typeof(SkeletonView),
            new PropertyMetadata(SkeletonType.Card));

    public bool IsLoading
    {
        get => (bool)GetValue(IsLoadingProperty);
        set => SetValue(IsLoadingProperty, value);
    }

    public SkeletonType SkeletonType
    {
        get => (SkeletonType)GetValue(SkeletonTypeProperty);
        set => SetValue(SkeletonTypeProperty, value);
    }

    private Storyboard? _shimmerAnimation;

    public SkeletonView()
    {
        this.InitializeComponent();
        InitializeShimmerAnimation();
    }

    private void InitializeShimmerAnimation()
    {
        _shimmerAnimation = new Storyboard
        {
            RepeatBehavior = RepeatBehavior.Forever
        };

        var animation = new DoubleAnimation
        {
            From = -200,
            To = 400,
            Duration = new Duration(TimeSpan.FromSeconds(1.5)),
            EasingFunction = new CubicEase { EasingMode = EasingMode.EaseInOut }
        };

        Storyboard.SetTargetProperty(animation, "X");
        _shimmerAnimation.Children.Add(animation);
    }

    private static void OnIsLoadingChanged(DependencyObject d, DependencyPropertyChangedEventArgs e)
    {
        if (d is SkeletonView skeleton)
        {
            if ((bool)e.NewValue)
            {
                skeleton._shimmerAnimation?.Begin();
            }
            else
            {
                skeleton._shimmerAnimation?.Stop();
            }
        }
    }

    private void OnLoaded(object sender, RoutedEventArgs e)
    {
        if (IsLoading)
        {
            _shimmerAnimation?.Begin();
        }
    }

    private void OnUnloaded(object sender, RoutedEventArgs e)
    {
        _shimmerAnimation?.Stop();
    }
}

public enum SkeletonType
{
    Card,       // 卡片骨架
    List,       // 列表项骨架
    Text,       // 文本骨架
    Image       // 图片骨架
}

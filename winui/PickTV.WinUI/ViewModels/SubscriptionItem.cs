using CommunityToolkit.Mvvm.ComponentModel;
using PickTV.Core.Models;

namespace PickTV.WinUI.ViewModels;

/// <summary>
/// AinanPlayer 风格的订阅项：包装 <see cref="MediaSource"/>，为订阅管理页提供
/// 字符串/布尔形式的可绑定属性（避免 x:Bind 直接绑定 int 的转换问题）。
/// </summary>
public partial class SubscriptionItem : ObservableObject
{
    public SubscriptionItem(MediaSource source)
    {
        Source = source;
    }

    public MediaSource Source { get; private set; }

    /// <summary>用最新实体替换内部实体并通知绑定（LoadAsync 原地刷新用）。</summary>
    public void Apply(MediaSource source)
    {
        Source = source;
        NotifyDerived();
    }

    public int Id => Source.Id;

    public string Url => Source.Url;

    public string Type => Source.Type;

    public string Name
    {
        get => Source.Name;
        set
        {
            if (Source.Name != value)
            {
                Source.Name = value;
                OnPropertyChanged();
            }
        }
    }

    public int SiteCount { get; set; }

    public string SiteCountText => SiteCount > 0 ? $"{SiteCount} 个站点" : "站点数未知";

    public string LastSyncedText => Source.LastSyncedAt.HasValue
        ? $"最后同步: {Source.LastSyncedAt.Value.ToLocalTime():yyyy-MM-dd HH:mm}"
        : "未同步";

    public bool IsCurrent
    {
        get => Source.IsCurrent;
        set
        {
            if (Source.IsCurrent != value)
            {
                Source.IsCurrent = value;
                OnPropertyChanged();
            }
        }
    }

    public void NotifyDerived()
    {
        OnPropertyChanged(nameof(SiteCountText));
        OnPropertyChanged(nameof(LastSyncedText));
        OnPropertyChanged(nameof(Name));
        OnPropertyChanged(nameof(IsCurrent));
    }
}

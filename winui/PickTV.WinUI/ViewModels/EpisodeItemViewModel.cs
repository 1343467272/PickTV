using CommunityToolkit.Mvvm.ComponentModel;
using PickTV.Core.Models;

namespace PickTV.WinUI.ViewModels;

/// <summary>
/// 选集列表项。给 <see cref="Episode"/> 包一层，只为携带「是否当前播放集」这一 UI 状态：
/// Episode 是 Android / WinUI 共用的模型，不往里面塞界面状态。
/// </summary>
public partial class EpisodeItemViewModel : ObservableObject
{
    public Episode Episode { get; }

    /// <summary>当前播放集高亮标记。由 VodPlayerViewModel 在 CurrentEpisode 变化时统一同步。</summary>
    [ObservableProperty]
    private bool _isCurrent;

    /// <summary>剧集显示名。</summary>
    public string Name => Episode.Name;

    public EpisodeItemViewModel(Episode episode)
    {
        Episode = episode;
    }
}

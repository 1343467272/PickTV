using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using PickTV.Core.Models;
using PickTV.Core.Services;
using System.Collections.ObjectModel;
using System.Threading.Tasks;

namespace PickTV.WinUI.ViewModels;

public partial class HomeViewModel : ObservableObject
{
    private readonly IDatabaseService _databaseService;
    private readonly IMediaService _mediaService;

    [ObservableProperty]
    private ObservableCollection<MediaSource> _mediaSources = new();

    [ObservableProperty]
    private ObservableCollection<MediaItem> _recentMedia = new();

    [ObservableProperty]
    private ObservableCollection<PlaybackHistory> _continueWatching = new();

    [ObservableProperty]
    private bool _isLoading;

    public HomeViewModel(IDatabaseService databaseService, IMediaService mediaService)
    {
        _databaseService = databaseService;
        _mediaService = mediaService;
    }

    [RelayCommand]
    private async Task LoadDataAsync()
    {
        IsLoading = true;

        try
        {
            // 加载媒体源
            var sources = await _databaseService.GetMediaSourcesAsync();
            MediaSources.Clear();
            foreach (var source in sources)
            {
                MediaSources.Add(source);
            }

            // 加载继续观看
            var history = await _mediaService.GetHistoryAsync(10);
            ContinueWatching.Clear();
            foreach (var item in history)
            {
                if (item.Progress > 0 && item.Progress < item.Duration * 0.95)
                {
                    ContinueWatching.Add(item);
                }
            }
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private async Task RefreshAsync()
    {
        await LoadDataAsync();
    }

    [RelayCommand]
    private void NavigateToSource(MediaSource source)
    {
        // 导航到媒体源详情页
        // 需要通过导航服务实现
    }

    [RelayCommand]
    private void PlayMedia(PlaybackHistory history)
    {
        // 导航到播放器页面
        // 需要通过导航服务实现
    }
}

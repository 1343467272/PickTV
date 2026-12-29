using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using PickTV.Core.Models;
using PickTV.Core.Services;
using System.Collections.ObjectModel;
using System.Threading.Tasks;

namespace PickTV.WinUI.ViewModels;

/// <summary>
/// 收藏列表。与观看历史同源：读 IDatabaseService 的 Favorites 表（VOD 写入的那张），
/// 旧实现读 IMediaService 且依赖已移除的 MediaItem 导航，VOD 收藏永远显示为空。
/// </summary>
public partial class FavoritesViewModel : ObservableObject
{
    private readonly IDatabaseService _databaseService;

    [ObservableProperty]
    private ObservableCollection<Favorite> _favoriteItems = new();

    [ObservableProperty]
    private bool _isLoading;

    [ObservableProperty]
    private bool _isEmpty;

    public FavoritesViewModel(IDatabaseService databaseService)
    {
        _databaseService = databaseService;
    }

    [RelayCommand]
    private async Task LoadFavoritesAsync()
    {
        IsLoading = true;

        try
        {
            var favorites = await _databaseService.GetFavoritesAsync();

            FavoriteItems.Clear();
            foreach (var item in favorites)
            {
                FavoriteItems.Add(item);
            }

            IsEmpty = FavoriteItems.Count == 0;
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private async Task RemoveFavoriteAsync(Favorite? favorite)
    {
        if (favorite == null)
        {
            return;
        }

        // Favorites 的主键是 Favorite.Id（GUID），不是 MediaItemId。
        await _databaseService.DeleteFavoriteAsync(favorite.Id);
        FavoriteItems.Remove(favorite);
        IsEmpty = FavoriteItems.Count == 0;
    }
}

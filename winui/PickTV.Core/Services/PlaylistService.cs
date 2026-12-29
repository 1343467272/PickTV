using PickTV.Core.Models;
using System.Collections.Generic;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

public interface IPlaylistService
{
    Task<List<Playlist>> GetAllPlaylistsAsync();
    Task<Playlist?> GetPlaylistAsync(int id);
    Task<int> CreatePlaylistAsync(string name, string? description = null);
    Task UpdatePlaylistAsync(Playlist playlist);
    Task DeletePlaylistAsync(int id);
    Task<List<PlaylistItem>> GetPlaylistItemsAsync(int playlistId);
    Task AddItemToPlaylistAsync(int playlistId, string title, string url);
    Task RemoveItemFromPlaylistAsync(int itemId);
    Task ReorderPlaylistAsync(int playlistId, List<int> itemIds);
}

public class PlaylistService : IPlaylistService
{
    private readonly IDatabaseService _db;

    public PlaylistService(IDatabaseService db)
    {
        _db = db;
    }

    public async Task<List<Playlist>> GetAllPlaylistsAsync()
    {
        await Task.CompletedTask;
        return new List<Playlist>();
    }

    public async Task<Playlist?> GetPlaylistAsync(int id)
    {
        await Task.CompletedTask;
        return null;
    }

    public async Task<int> CreatePlaylistAsync(string name, string? description = null)
    {
        await Task.CompletedTask;
        return 0;
    }

    public async Task UpdatePlaylistAsync(Playlist playlist)
    {
        await Task.CompletedTask;
    }

    public async Task DeletePlaylistAsync(int id)
    {
        await Task.CompletedTask;
    }

    public async Task<List<PlaylistItem>> GetPlaylistItemsAsync(int playlistId)
    {
        await Task.CompletedTask;
        return new List<PlaylistItem>();
    }

    public async Task AddItemToPlaylistAsync(int playlistId, string title, string url)
    {
        await Task.CompletedTask;
    }

    public async Task RemoveItemFromPlaylistAsync(int itemId)
    {
        await Task.CompletedTask;
    }

    public async Task ReorderPlaylistAsync(int playlistId, List<int> itemIds)
    {
        await Task.CompletedTask;
    }
}

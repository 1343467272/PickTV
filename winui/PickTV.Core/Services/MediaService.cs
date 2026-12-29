using Microsoft.EntityFrameworkCore;
using PickTV.Core.Database;
using PickTV.Core.Models;
using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

public interface IMediaService
{
    Task<List<MediaItem>> GetMediaItemsAsync(int sourceId);
    Task<MediaItem?> GetMediaItemByIdAsync(int id);
    Task<List<MediaItem>> SearchMediaAsync(string keyword);
    Task AddToHistoryAsync(int mediaItemId);
    Task<List<PlaybackHistory>> GetHistoryAsync(int limit = 50);
    Task AddToFavoritesAsync(int mediaItemId);
    Task RemoveFromFavoritesAsync(int mediaItemId);
    Task<bool> IsFavoritedAsync(int mediaItemId);
    Task<List<Favorite>> GetFavoritesAsync();
    Task UpdatePlaybackProgressAsync(int mediaItemId, double progress, double duration);
}

public class MediaService : IMediaService
{
    private readonly AppDbContext _dbContext;
    private readonly SourceRepository _repository;
    private readonly ISiteSearcher _siteSearcher;

    public MediaService(AppDbContext dbContext, ISiteSearcher siteSearcher)
    {
        _dbContext = dbContext;
        _repository = new SourceRepository(dbContext);
        _siteSearcher = siteSearcher;
    }

    public async Task<List<MediaItem>> GetMediaItemsAsync(int sourceId)
    {
        return await _repository.GetMediaItemsAsync(sourceId);
    }

    public async Task<MediaItem?> GetMediaItemByIdAsync(int id)
    {
        return await _repository.GetMediaByIdAsync(id);
    }

    public async Task<List<MediaItem>> SearchMediaAsync(string keyword)
    {
        // 使用 SiteSearcher 搜索活动源（实时搜索）
        return await _siteSearcher.SearchAllActiveSitesAsync(keyword);
    }

    public async Task AddToHistoryAsync(int mediaItemId)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            var existing = _dbContext.PlaybackHistories
                .FirstOrDefault(h => h.MediaItemId == mediaItemId);

            if (existing != null)
            {
                existing.LastPlayedAt = DateTime.UtcNow;
                existing.PlayCount++;
            }
            else
            {
                _dbContext.PlaybackHistories.Add(new PlaybackHistory
                {
                    // Id 是主键且 ValueGeneratedNever，必须显式生成，否则所有记录都是 "" 会撞主键。
                    Id = Guid.NewGuid().ToString(),
                    MediaItemId = mediaItemId,
                    LastPlayedAt = DateTime.UtcNow,
                    PlayCount = 1,
                    Progress = 0,
                    Duration = 0
                });
            }

            await _dbContext.SaveChangesAsync().ConfigureAwait(false);
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task<List<PlaybackHistory>> GetHistoryAsync(int limit = 50)
    {
        return await _repository.GetRecentHistoryAsync(limit);
    }

    public async Task AddToFavoritesAsync(int mediaItemId)
    {
        var existing = _dbContext.Favorites
            .FirstOrDefault(f => f.MediaItemId == mediaItemId);

        if (existing == null)
        {
            _dbContext.Favorites.Add(new Favorite
            {
                MediaItemId = mediaItemId,
                CreatedAt = DateTime.UtcNow
            });

            await _dbContext.SaveChangesAsync();
        }
    }

    public async Task RemoveFromFavoritesAsync(int mediaItemId)
    {
        var favorite = _dbContext.Favorites
            .FirstOrDefault(f => f.MediaItemId == mediaItemId);

        if (favorite != null)
        {
            _dbContext.Favorites.Remove(favorite);
            await _dbContext.SaveChangesAsync();
        }
    }

    public Task<bool> IsFavoritedAsync(int mediaItemId)
    {
        var exists = _dbContext.Favorites
            .Any(f => f.MediaItemId == mediaItemId);

        return Task.FromResult(exists);
    }

    public async Task<List<Favorite>> GetFavoritesAsync()
    {
        // Favorite.MediaItem 已从 EF 模型移除（理由同播放历史），收藏条目自身就带标题/海报。
        return await _dbContext.Favorites
            .OrderByDescending(f => f.CreatedAt)
            .ToListAsync();
    }

    public async Task UpdatePlaybackProgressAsync(int mediaItemId, double progress, double duration)
    {
        var history = _dbContext.PlaybackHistories
            .FirstOrDefault(h => h.MediaItemId == mediaItemId);

        if (history != null)
        {
            history.Progress = progress;
            history.Duration = duration;
            history.LastPlayedAt = DateTime.UtcNow;

            await _dbContext.SaveChangesAsync();
        }
    }
}

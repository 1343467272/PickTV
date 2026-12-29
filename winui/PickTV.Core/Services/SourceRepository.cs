using Dapper;
using Microsoft.EntityFrameworkCore;
using PickTV.Core.Database;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

public interface ISourceRepository
{
    Task<List<MediaItem>> GetMediaItemsAsync(int sourceId, int limit = 50, int offset = 0);
    Task<List<MediaItem>> SearchMediaAsync(string query);
    Task<MediaItem?> GetMediaByIdAsync(int id);
    Task<int> AddMediaItemAsync(MediaItem item);
    Task<List<PlaybackHistory>> GetRecentHistoryAsync(int limit = 20);
    Task SavePlaybackPositionAsync(int mediaItemId, long positionMs, long durationMs);
    Task<PlaybackHistory?> GetPlaybackHistoryAsync(int mediaItemId);
}

public class SourceRepository : ISourceRepository
{
    private readonly AppDbContext _context;

    public SourceRepository(AppDbContext context)
    {
        _context = context;
    }

    public async Task<List<MediaItem>> GetMediaItemsAsync(int sourceId, int limit = 50, int offset = 0)
    {
        return await _context.MediaItems
            .Where(m => m.SourceId == sourceId)
            .Include(m => m.Source)
            .OrderBy(m => m.Title)
            .Skip(offset)
            .Take(limit)
            .ToListAsync();
    }

    public async Task<List<MediaItem>> SearchMediaAsync(string query)
    {
        return await _context.MediaItems
            .Where(m => m.Title.Contains(query))
            .Include(m => m.Source)
            .OrderBy(m => m.Title)
            .Take(50)
            .ToListAsync();
    }

    public async Task<MediaItem?> GetMediaByIdAsync(int id)
    {
        return await _context.MediaItems
            .Include(m => m.Source)
            .FirstOrDefaultAsync(m => m.Id == id);
    }

    public async Task<int> AddMediaItemAsync(MediaItem item)
    {
        _context.MediaItems.Add(item);
        await _context.SaveChangesAsync();
        return item.Id;
    }

    public async Task<List<PlaybackHistory>> GetRecentHistoryAsync(int limit = 20)
    {
        // PlaybackHistory.MediaItem 已从 EF 模型移除（旧 IPTV 外键会导致 VOD 历史写入全部失败），
        // VOD 历史是自包含的，直接按时间倒序读取即可。
        return await _context.PlaybackHistory
            .OrderByDescending(h => h.LastPlayedAt)
            .Take(limit)
            .ToListAsync();
    }

    public async Task SavePlaybackPositionAsync(int mediaItemId, long positionMs, long durationMs)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            var history = await _context.PlaybackHistory
                .FirstOrDefaultAsync(h => h.MediaItemId == mediaItemId)
                .ConfigureAwait(false);

            if (history == null)
            {
                history = new PlaybackHistory
                {
                    // Id 是主键且 ValueGeneratedNever，必须显式生成。
                    Id = Guid.NewGuid().ToString(),
                    MediaItemId = mediaItemId,
                    PositionMs = positionMs,
                    DurationMs = durationMs,
                    LastPlayedAt = DateTime.Now
                };
                _context.PlaybackHistory.Add(history);
            }
            else
            {
                history.PositionMs = positionMs;
                history.DurationMs = durationMs;
                history.LastPlayedAt = DateTime.Now;
                _context.PlaybackHistory.Update(history);
            }

            await _context.SaveChangesAsync().ConfigureAwait(false);
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task<PlaybackHistory?> GetPlaybackHistoryAsync(int mediaItemId)
    {
        return await _context.PlaybackHistory
            .FirstOrDefaultAsync(h => h.MediaItemId == mediaItemId);
    }
}

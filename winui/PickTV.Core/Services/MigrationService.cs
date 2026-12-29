using Microsoft.Data.Sqlite;
using PickTV.Core.Database;
using PickTV.Core.Models;
using System;
using System.Collections.Generic;
using System.IO;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

public interface IMigrationService
{
    Task<bool> HasFlutterDataAsync();
    Task<MigrationResult> MigrateFromFlutterAsync(string flutterDbPath);
    Task<MigrationProgress> GetMigrationProgressAsync();
}

public class MigrationResult
{
    public bool Success { get; set; }
    public int MediaSourcesMigrated { get; set; }
    public int MediaItemsMigrated { get; set; }
    public int HistoryItemsMigrated { get; set; }
    public int FavoritesMigrated { get; set; }
    public string? ErrorMessage { get; set; }
}

public class MigrationProgress
{
    public int TotalItems { get; set; }
    public int CompletedItems { get; set; }
    public string CurrentStep { get; set; } = string.Empty;
    public double PercentComplete => TotalItems > 0 ? (double)CompletedItems / TotalItems * 100 : 0;
}

public class MigrationService : IMigrationService
{
    private readonly AppDbContext _dbContext;
    private MigrationProgress _progress = new();

    public MigrationService(AppDbContext dbContext)
    {
        _dbContext = dbContext;
    }

    public Task<bool> HasFlutterDataAsync()
    {
        // 检查常见的 Flutter 数据库位置
        var possiblePaths = new[]
        {
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "PickTV", "app.db"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PickTV", "app.db")
        };

        foreach (var path in possiblePaths)
        {
            if (File.Exists(path))
                return Task.FromResult(true);
        }

        return Task.FromResult(false);
    }

    public async Task<MigrationResult> MigrateFromFlutterAsync(string flutterDbPath)
    {
        var result = new MigrationResult { Success = true };

        try
        {
            if (!File.Exists(flutterDbPath))
            {
                result.Success = false;
                result.ErrorMessage = "Flutter 数据库文件不存在";
                return result;
            }

            using var connection = new SqliteConnection($"Data Source={flutterDbPath}");
            await connection.OpenAsync();

            // 迁移媒体源
            _progress.CurrentStep = "迁移媒体源";
            result.MediaSourcesMigrated = await MigrateMediaSourcesAsync(connection);

            // 迁移媒体项目
            _progress.CurrentStep = "迁移媒体项目";
            result.MediaItemsMigrated = await MigrateMediaItemsAsync(connection);

            // 迁移播放历史
            _progress.CurrentStep = "迁移播放历史";
            result.HistoryItemsMigrated = await MigratePlaybackHistoryAsync(connection);

            // 迁移收藏
            _progress.CurrentStep = "迁移收藏";
            result.FavoritesMigrated = await MigrateFavoritesAsync(connection);

            await _dbContext.SaveChangesAsync();

            _progress.CurrentStep = "完成";
            _progress.CompletedItems = _progress.TotalItems;
        }
        catch (Exception ex)
        {
            result.Success = false;
            result.ErrorMessage = ex.Message;
        }

        return result;
    }

    public Task<MigrationProgress> GetMigrationProgressAsync()
    {
        return Task.FromResult(_progress);
    }

    private async Task<int> MigrateMediaSourcesAsync(SqliteConnection connection)
    {
        var count = 0;

        try
        {
            var command = connection.CreateCommand();
            command.CommandText = "SELECT id, name, type, url, config FROM media_sources";

            using var reader = await command.ExecuteReaderAsync();
            while (await reader.ReadAsync())
            {
                var source = new MediaSource
                {
                    Name = reader.GetString(1),
                    Type = reader.GetString(2),
                    Url = reader.GetString(3),
                    ConfigJson = reader.IsDBNull(4) ? null : reader.GetString(4),
                    IsActive = true,
                    CreatedAt = DateTime.UtcNow
                };

                _dbContext.MediaSources.Add(source);
                count++;
            }
        }
        catch
        {
            // 表可能不存在或结构不同，跳过
        }

        return count;
    }

    private async Task<int> MigrateMediaItemsAsync(SqliteConnection connection)
    {
        var count = 0;

        try
        {
            var command = connection.CreateCommand();
            command.CommandText = @"
                SELECT id, source_id, title, stream_url, danmaku_url,
                       thumbnail_url, description, duration
                FROM media_items";

            using var reader = await command.ExecuteReaderAsync();
            while (await reader.ReadAsync())
            {
                var item = new MediaItem
                {
                    SourceId = reader.GetInt32(1),
                    Title = reader.GetString(2),
                    StreamUrl = reader.GetString(3),
                    DanmakuUrl = reader.IsDBNull(4) ? null : reader.GetString(4),
                    PosterUrl = reader.IsDBNull(5) ? null : reader.GetString(5),
                    Description = reader.IsDBNull(6) ? null : reader.GetString(6),
                    Duration = reader.IsDBNull(7) ? 0 : (long)reader.GetDouble(7)
                };

                _dbContext.MediaItems.Add(item);
                count++;
            }
        }
        catch
        {
            // 跳过
        }

        return count;
    }

    private async Task<int> MigratePlaybackHistoryAsync(SqliteConnection connection)
    {
        var count = 0;

        try
        {
            var command = connection.CreateCommand();
            command.CommandText = @"
                SELECT media_item_id, last_played_at, play_count,
                       progress, duration
                FROM playback_history";

            using var reader = await command.ExecuteReaderAsync();
            while (await reader.ReadAsync())
            {
                var history = new PlaybackHistory
                {
                    // 主键必须显式生成（ValueGeneratedNever），否则迁移出来全是空串主键。
                    Id = Guid.NewGuid().ToString(),
                    MediaItemId = reader.GetInt32(0),
                    LastPlayedAt = DateTime.Parse(reader.GetString(1)),
                    PlayCount = reader.GetInt32(2),
                    Progress = reader.GetDouble(3),
                    Duration = reader.GetDouble(4)
                };

                _dbContext.PlaybackHistories.Add(history);
                count++;
            }
        }
        catch
        {
            // 跳过
        }

        return count;
    }

    private async Task<int> MigrateFavoritesAsync(SqliteConnection connection)
    {
        var count = 0;

        try
        {
            var command = connection.CreateCommand();
            command.CommandText = "SELECT media_item_id, added_at FROM favorites";

            using var reader = await command.ExecuteReaderAsync();
            while (await reader.ReadAsync())
            {
                var favorite = new Favorite
                {
                    MediaItemId = reader.GetInt32(0),
                    CreatedAt = DateTime.Parse(reader.GetString(1))
                };

                _dbContext.Favorites.Add(favorite);
                count++;
            }
        }
        catch
        {
            // 跳过
        }

        return count;
    }
}

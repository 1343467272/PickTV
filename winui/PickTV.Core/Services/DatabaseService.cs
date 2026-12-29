using Microsoft.EntityFrameworkCore;
using PickTV.Core.Database;
using PickTV.Core.Models;
using System.Data;
using System.Data.Common;
using System.Text.Json;

namespace PickTV.Core.Services;

public interface IDatabaseService
{
    Task InitializeDatabaseAsync();
    Task InitializeAsync();
    Task<List<MediaSource>> GetSourcesAsync();
    Task<List<MediaSource>> GetMediaSourcesAsync();
    Task<MediaSource?> GetSourceByIdAsync(int id);
    Task<int> AddSourceAsync(MediaSource source);
    Task UpdateSourceAsync(MediaSource source);
    Task DeleteSourceAsync(int id);

    // PlaybackHistory operations
    /// <summary>按订阅源（配置）URL 过滤历史；不传则返回全部。</summary>
    Task<List<PlaybackHistory>> GetPlaybackHistoriesAsync(string? configUrl = null);
    Task<PlaybackHistory?> GetPlaybackHistoryAsync(string id);
    Task SavePlaybackHistoryAsync(PlaybackHistory history);
    Task DeletePlaybackHistoryAsync(string id);
    /// <summary>清空历史；传 configUrl 时只清空该订阅源的历史。</summary>
    Task ClearPlaybackHistoriesAsync(string? configUrl = null);
    /// <summary>把升级前 ConfigUrl 为空的旧记录归入指定订阅源（一次性迁移）。</summary>
    Task BackfillPlaybackHistoryConfigUrlAsync(string configUrl);

    // Favorite operations
    Task<List<Favorite>> GetFavoritesAsync();
    Task<Favorite?> GetFavoriteAsync(string id);
    Task SaveFavoriteAsync(Favorite favorite);
    Task DeleteFavoriteAsync(string id);

    // SearchHistory operations
    Task<List<string>> GetSearchHistoryAsync(int limit = 20);
    Task AddSearchHistoryAsync(string keyword);
    Task ClearSearchHistoryAsync();

    // Settings operations
    Task<string?> GetSettingAsync(string key);
    Task SaveSettingAsync(string key, string value);

    // Site operations
    Task<List<Site>> GetSitesAsync();
}

public class DatabaseService : IDatabaseService
{
    private readonly AppDbContext _context;

    public DatabaseService()
    {
        _context = new AppDbContext();
    }

    public async Task InitializeDatabaseAsync()
    {
        await InitializeAsync();
    }

    public async Task<List<MediaSource>> GetMediaSourcesAsync()
    {
        return await GetSourcesAsync();
    }

    public async Task InitializeAsync()
    {
        try
        {
            // 确保数据库目录存在
            var appDataPath = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            var dbPath = Path.Combine(appDataPath, "PickTV", "app.db");
            Directory.CreateDirectory(Path.GetDirectoryName(dbPath)!);

            // 检查数据库是否可以连接
            var canConnect = await _context.Database.CanConnectAsync();

            if (!canConnect)
            {
                // 数据库不存在，创建新数据库
                await _context.Database.EnsureCreatedAsync();
            }
            else
            {
                // 数据库存在，应用挂起的迁移或验证表结构
                var pendingMigrations = await _context.Database.GetPendingMigrationsAsync();

                if (pendingMigrations.Any())
                {
                    await _context.Database.MigrateAsync();
                }
                else
                {
                    // 验证关键表是否存在
                    try
                    {
                        await _context.MediaSources.AnyAsync();
                    }
                    catch (Microsoft.Data.Sqlite.SqliteException)
                    {
                        // 表不存在，重新创建数据库
                        await _context.Database.EnsureDeletedAsync();
                        await _context.Database.EnsureCreatedAsync();
                    }
                }
            }

            // 模型新增属性后，EnsureCreated 不会给已存在的库补列，
            // 运行期会抛 "no such column: p.EpisodeIndex" 之类错误。
            // 这里按 EF 模型比对实际表结构并补齐缺失列（保留用户数据）。
            await EnsureSchemaAsync();
        }
        catch (Exception ex)
        {
            // 如果任何操作失败，删除并重新创建数据库
            try
            {
                await _context.Database.EnsureDeletedAsync();
            }
            catch { }

            await _context.Database.EnsureCreatedAsync();

            // 记录错误但不抛出
            System.Diagnostics.Debug.WriteLine($"Database initialization error: {ex.Message}");
        }
    }

    /// <summary>
    /// 按 EF 模型补齐已存在数据库缺失的表/列（SQLite 的 ALTER TABLE ADD COLUMN 只能加可空列）。
    /// 失败只记录日志，绝不触发删库重建。
    /// </summary>
    private async Task EnsureSchemaAsync()
    {
        var actions = new List<string>();

        try
        {
            await _context.Database.EnsureCreatedAsync();

            var connection = _context.Database.GetDbConnection();
            if (connection.State != ConnectionState.Open)
            {
                await connection.OpenAsync();
            }

            foreach (var entityType in _context.Model.GetEntityTypes())
            {
                var tableName = entityType.GetTableName();
                if (string.IsNullOrEmpty(tableName))
                {
                    continue;
                }

                var existingColumns = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

                using (var command = connection.CreateCommand())
                {
                    command.CommandText = $"PRAGMA table_info(\"{tableName}\")";
                    using var reader = await command.ExecuteReaderAsync();
                    while (await reader.ReadAsync())
                    {
                        if (!reader.IsDBNull(1))
                        {
                            existingColumns.Add(reader.GetString(1));
                        }
                    }
                }

                if (existingColumns.Count == 0)
                {
                    // 表不存在：EnsureCreated 应已处理，跳过。
                    continue;
                }

                foreach (var property in entityType.GetProperties())
                {
                    var columnName = property.GetColumnName();
                    if (string.IsNullOrEmpty(columnName) || existingColumns.Contains(columnName))
                    {
                        continue;
                    }

                    var columnType = property.GetColumnType();
                    if (string.IsNullOrWhiteSpace(columnType))
                    {
                        columnType = "TEXT";
                    }

                    try
                    {
                        using var alter = connection.CreateCommand();
                        alter.CommandText = $"ALTER TABLE \"{tableName}\" ADD COLUMN \"{columnName}\" {columnType}";
                        await alter.ExecuteNonQueryAsync();
                        actions.Add($"ALTER TABLE {tableName} ADD COLUMN {columnName} {columnType}");
                    }
                    catch (Exception ex)
                    {
                        actions.Add($"FAILED {tableName}.{columnName}: {ex.Message}");
                    }
                }
            }

            // 早期模型把 PlaybackHistory/Favorites 的 MediaItemId 建成指向 MediaItems 的外键，
            // 必须重建表才能去掉（SQLite 不支持 DROP CONSTRAINT）。
            await RebuildLegacyMediaItemForeignKeyAsync(connection, actions);
        }
        catch (Exception ex)
        {
            actions.Add($"schema check failed: {ex.Message}");
        }

        if (actions.Count == 0)
        {
            return;
        }

        try
        {
            AppPaths.EnsureCreated();
            File.AppendAllLines(
                AppPaths.SchemaLogPath,
                actions.Select(action => $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss}] {action}"));
        }
        catch
        {
            // 日志写入失败不影响启动。
        }
    }

    /// <summary>用双引号包住 SQL 标识符（用 (char)34 避免在源码里写转义引号）。</summary>
    private static string Quote(string identifier) => (char)34 + identifier + (char)34;

    /// <summary>
    /// 把仍然带着 MediaItemId → MediaItems 外键的旧表重建成当前模型（无外键）。
    /// SQLite 不支持 DROP CONSTRAINT，只能按「改旧表名 → 建新表 → 拷贝共有列 → 删旧表 → 重建索引」重建。
    /// 这是「播放历史/收藏写入永远是空」的根因：旧外键要求 MediaItemId 必须指向真实 MediaItems 行，
    /// 而 VOD 历史/收藏写入时 MediaItemId=0。
    /// </summary>
    private async Task RebuildLegacyMediaItemForeignKeyAsync(DbConnection connection, List<string> actions)
    {
        var targets = new (string Table, Type ClrType)[]
        {
            ("PlaybackHistory", typeof(PlaybackHistory)),
            ("Favorites", typeof(Favorite)),
        };

        foreach (var (table, clrType) in targets)
        {
            if (!await HasForeignKeyToAsync(connection, table, "MediaItems").ConfigureAwait(false))
            {
                continue;
            }

            var script = _context.Database.GenerateCreateScript();
            var createTable = ExtractCreateStatement(script, "CREATE TABLE", table);
            if (createTable == null)
            {
                actions.Add($"SKIP rebuild {table}: 未找到建表语句");
                continue;
            }

            var createIndexes = ExtractCreateStatements(script, "CREATE INDEX", table)
                .Concat(ExtractCreateStatements(script, "CREATE UNIQUE INDEX", table))
                .ToList();

            var newColumns = _context.Model.FindEntityType(clrType)!
                .GetProperties()
                .Select(p => p.GetColumnName())
                .Where(c => !string.IsNullOrEmpty(c))
                .ToHashSet(StringComparer.OrdinalIgnoreCase);

            var oldColumns = await GetColumnNamesAsync(connection, table).ConfigureAwait(false);
            var sharedColumns = oldColumns.Where(c => newColumns.Contains(c)).ToList();

            var legacyTable = table + "__legacy_fk";

            await ExecuteNonQueryAsync(connection, "PRAGMA foreign_keys=OFF").ConfigureAwait(false);
            try
            {
                using var transaction = connection.BeginTransaction();

                await ExecuteNonQueryAsync(connection, $"DROP TABLE IF EXISTS {Quote(legacyTable)}", transaction).ConfigureAwait(false);
                await ExecuteNonQueryAsync(connection, $"ALTER TABLE {Quote(table)} RENAME TO {Quote(legacyTable)}", transaction).ConfigureAwait(false);
                await ExecuteNonQueryAsync(connection, createTable, transaction).ConfigureAwait(false);

                if (sharedColumns.Count > 0)
                {
                    var columnList = string.Join(", ", sharedColumns.Select(c => Quote(c)));
                    await ExecuteNonQueryAsync(
                        connection,
                        $"INSERT INTO {Quote(table)} ({columnList}) SELECT {columnList} FROM {Quote(legacyTable)}",
                        transaction).ConfigureAwait(false);
                }

                await ExecuteNonQueryAsync(connection, $"DROP TABLE {Quote(legacyTable)}", transaction).ConfigureAwait(false);

                foreach (var index in createIndexes)
                {
                    await ExecuteNonQueryAsync(connection, index, transaction).ConfigureAwait(false);
                }

                transaction.Commit();
                actions.Add($"REBUILD {table}（移除 MediaItemId 外键，保留 {sharedColumns.Count} 列数据）");
            }
            catch (Exception ex)
            {
                actions.Add($"FAILED rebuild {table}: {ex.Message}");
            }
            finally
            {
                await ExecuteNonQueryAsync(connection, "PRAGMA foreign_keys=ON").ConfigureAwait(false);
            }
        }
    }

    private static async Task<bool> HasForeignKeyToAsync(DbConnection connection, string table, string referencedTable)
    {
        try
        {
            using var command = connection.CreateCommand();
            command.CommandText = $"PRAGMA foreign_key_list({Quote(table)})";
            using var reader = await command.ExecuteReaderAsync().ConfigureAwait(false);
            while (await reader.ReadAsync().ConfigureAwait(false))
            {
                // 列序：id, seq, table, from, to, on_update, on_delete, match
                if (!reader.IsDBNull(2) &&
                    string.Equals(reader.GetString(2), referencedTable, StringComparison.OrdinalIgnoreCase))
                {
                    return true;
                }
            }
        }
        catch
        {
            // 表不存在时 PRAGMA 返回空结果集；其他读取异常一律按「无需重建」处理。
        }

        return false;
    }

    private static async Task<List<string>> GetColumnNamesAsync(DbConnection connection, string table)
    {
        var columns = new List<string>();
        using var command = connection.CreateCommand();
        command.CommandText = $"PRAGMA table_info({Quote(table)})";
        using var reader = await command.ExecuteReaderAsync().ConfigureAwait(false);
        while (await reader.ReadAsync().ConfigureAwait(false))
        {
            if (!reader.IsDBNull(1))
            {
                columns.Add(reader.GetString(1));
            }
        }

        return columns;
    }

    private static async Task ExecuteNonQueryAsync(DbConnection connection, string sql, DbTransaction? transaction = null)
    {
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.Transaction = transaction;
        await command.ExecuteNonQueryAsync().ConfigureAwait(false);
    }

    private static IEnumerable<string> SplitScriptStatements(string script)
    {
        return script
            .Split(';', StringSplitOptions.RemoveEmptyEntries)
            .Select(statement => statement.Trim())
            .Where(statement => statement.Length > 0);
    }

    private static string? ExtractCreateStatement(string script, string prefix, string table)
    {
        return ExtractCreateStatements(script, prefix, table).FirstOrDefault();
    }

    private static IEnumerable<string> ExtractCreateStatements(string script, string prefix, string table)
    {
        foreach (var statement in SplitScriptStatements(script))
        {
            if (!statement.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }

            // 语句里必须直接出现带引号的目标表名，避免把其它表的索引一起搬过来。
            if (statement.Contains(Quote(table), StringComparison.OrdinalIgnoreCase))
            {
                yield return statement + ";";
            }
        }
    }

    public async Task<List<MediaSource>> GetSourcesAsync()
    {
        return await _context.MediaSources
            .OrderBy(s => s.Id)
            .ToListAsync();
    }

    public async Task<MediaSource?> GetSourceByIdAsync(int id)
    {
        return await _context.MediaSources.FindAsync(id);
    }

    public async Task<int> AddSourceAsync(MediaSource source)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            source.CreatedAt = DateTime.Now;
            System.Diagnostics.Debug.WriteLine($"[AddSourceAsync] 保存前 IsActive={source.IsActive}");

            _context.MediaSources.Add(source);
            await _context.SaveChangesAsync();

            System.Diagnostics.Debug.WriteLine($"[AddSourceAsync] 第一次保存后 IsActive={source.IsActive}");

            // EF有bug：IsActive在SaveChanges后变成false，需要强制更新
            if (!source.IsActive)
            {
                System.Diagnostics.Debug.WriteLine($"[AddSourceAsync] 检测到IsActive=false，强制设为true");
                source.IsActive = true;
                _context.Entry(source).Property(x => x.IsActive).IsModified = true;
                await _context.SaveChangesAsync();
                System.Diagnostics.Debug.WriteLine($"[AddSourceAsync] 第二次保存后 IsActive={source.IsActive}");
            }

            return source.Id;
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task UpdateSourceAsync(MediaSource source)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            _context.MediaSources.Update(source);
            await _context.SaveChangesAsync();
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task DeleteSourceAsync(int id)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            var source = await _context.MediaSources.FindAsync(id);
            if (source != null)
            {
                _context.MediaSources.Remove(source);
                await _context.SaveChangesAsync();
            }
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task<List<PlaybackHistory>> GetPlaybackHistoriesAsync(string? configUrl = null)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            var query = _context.PlaybackHistories.AsQueryable();
            if (!string.IsNullOrWhiteSpace(configUrl))
            {
                // 旧记录 ConfigUrl 为空：仍归入当前订阅源，避免升级后历史“消失”。
                query = query.Where(h => h.ConfigUrl == configUrl || h.ConfigUrl == null || h.ConfigUrl == "");
            }

            return await query
                .OrderByDescending(h => h.LastPlayedAt)
                .ToListAsync()
                .ConfigureAwait(false);
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    /// <summary>
    /// 把变更跟踪器里匹配的 PlaybackHistory 标记为 Detached。
    /// ExecuteDelete/ExecuteUpdate 这类批量操作不会同步跟踪器，需要手动清理，
    /// 否则后续写入同 Id 会命中陈旧实例。
    /// </summary>
    private void DetachTrackedPlaybackHistories(Func<PlaybackHistory, bool> match)
    {
        var tracked = _context.ChangeTracker
            .Entries<PlaybackHistory>()
            .Where(entry => match(entry.Entity))
            .ToList();

        foreach (var entry in tracked)
        {
            entry.State = EntityState.Detached;
        }
    }

    public async Task BackfillPlaybackHistoryConfigUrlAsync(string configUrl)
    {
        if (string.IsNullOrWhiteSpace(configUrl))
        {
            return;
        }

        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            var legacy = await _context.PlaybackHistories
                .Where(h => h.ConfigUrl == null || h.ConfigUrl == "")
                .ToListAsync()
                .ConfigureAwait(false);
            if (legacy.Count == 0)
            {
                return;
            }

            foreach (var history in legacy)
            {
                history.ConfigUrl = configUrl;
            }

            await _context.SaveChangesAsync().ConfigureAwait(false);
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task<PlaybackHistory?> GetPlaybackHistoryAsync(string id)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            return await _context.PlaybackHistories
                .FirstOrDefaultAsync(h => h.Id == id)
                .ConfigureAwait(false);
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task SavePlaybackHistoryAsync(PlaybackHistory history)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            // 先看变更跟踪器：同一主键若已被跟踪（例如上一次 Add 还没保存，或并发写入），
            // 必须更新那一个实例；直接 Add 会抛
            // "The instance of entity type 'PlaybackHistory' cannot be tracked because
            //  another instance with the same key value for {'Id'} is already being tracked"。
            var tracked = _context.ChangeTracker.Entries<PlaybackHistory>()
                .FirstOrDefault(e => e.Entity.Id == history.Id)
                ?.Entity;

            var existing = tracked
                ?? await _context.PlaybackHistories
                    .FirstOrDefaultAsync(h => h.Id == history.Id)
                    .ConfigureAwait(false);

            if (existing != null)
            {
                _context.Entry(existing).CurrentValues.SetValues(history);
            }
            else
            {
                _context.PlaybackHistories.Add(history);
            }

            await _context.SaveChangesAsync().ConfigureAwait(false);
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task DeletePlaybackHistoryAsync(string id)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            // 直接执行 DELETE，完全绕过变更跟踪器：并发 SaveChanges 下 EF 可能把
            // 待处理条目重置为 Unchanged，导致 CommandBatchPreparer 抛
            // "Unexpected entry.EntityState: Unchanged"，历史就删不掉。
            await _context.PlaybackHistories
                .Where(h => h.Id == id)
                .ExecuteDeleteAsync()
                .ConfigureAwait(false);

            // ExecuteDelete 不更新跟踪器：把已跟踪的同一行标记为 Detached，
            // 否则之后再写入同 Id 会命中陈旧实例、更新 0 行。
            DetachTrackedPlaybackHistories(h => h.Id == id);
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task ClearPlaybackHistoriesAsync(string? configUrl = null)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            var query = _context.PlaybackHistories.AsQueryable();
            if (!string.IsNullOrWhiteSpace(configUrl))
            {
                query = query.Where(h => h.ConfigUrl == configUrl || h.ConfigUrl == null || h.ConfigUrl == "");
            }

            await query.ExecuteDeleteAsync().ConfigureAwait(false);

            DetachTrackedPlaybackHistories(h =>
                string.IsNullOrWhiteSpace(configUrl)
                || h.ConfigUrl == configUrl
                || h.ConfigUrl == null
                || h.ConfigUrl == "");
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task<List<Favorite>> GetFavoritesAsync()
    {
        return await _context.Favorites
            .OrderByDescending(f => f.AddedAt)
            .ToListAsync();
    }

    public async Task<Favorite?> GetFavoriteAsync(string id)
    {
        return await _context.Favorites
            .FirstOrDefaultAsync(f => f.Id == id);
    }

    public async Task SaveFavoriteAsync(Favorite favorite)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            var existing = await _context.Favorites
                .FirstOrDefaultAsync(f => f.Id == favorite.Id);

            if (existing != null)
            {
                _context.Entry(existing).CurrentValues.SetValues(favorite);
            }
            else
            {
                _context.Favorites.Add(favorite);
            }

            await _context.SaveChangesAsync();
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task DeleteFavoriteAsync(string id)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            var favorite = await _context.Favorites
                .FirstOrDefaultAsync(f => f.Id == id);
            if (favorite != null)
            {
                _context.Favorites.Remove(favorite);
                await _context.SaveChangesAsync();
            }
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task<List<string>> GetSearchHistoryAsync(int limit = 20)
    {
        return await _context.SearchHistories
            .OrderByDescending(h => h.SearchedAt)
            .Take(limit)
            .Select(h => h.Keyword)
            .ToListAsync();
    }

    public async Task AddSearchHistoryAsync(string keyword)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            var existing = await _context.SearchHistories
                .FirstOrDefaultAsync(h => h.Keyword == keyword);

            if (existing != null)
            {
                existing.SearchedAt = DateTime.Now;
                _context.SearchHistories.Update(existing);
            }
            else
            {
                _context.SearchHistories.Add(new SearchHistory
                {
                    Keyword = keyword,
                    SearchedAt = DateTime.Now
                });
            }

            await _context.SaveChangesAsync();
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task ClearSearchHistoryAsync()
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            var allHistory = await _context.SearchHistories.ToListAsync();
            _context.SearchHistories.RemoveRange(allHistory);
            await _context.SaveChangesAsync();
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task<string?> GetSettingAsync(string key)
    {
        var setting = await _context.Settings
            .FirstOrDefaultAsync(s => s.Key == key);
        return setting?.Value;
    }

    public async Task SaveSettingAsync(string key, string value)
    {
        await DatabaseGate.Instance.WaitAsync().ConfigureAwait(false);
        try
        {
            var existing = await _context.Settings
                .FirstOrDefaultAsync(s => s.Key == key);

            if (existing != null)
            {
                existing.Value = value;
                existing.UpdatedAt = DateTime.Now;
                _context.Settings.Update(existing);
            }
            else
            {
                _context.Settings.Add(new AppSetting
                {
                    Key = key,
                    Value = value,
                    CreatedAt = DateTime.Now,
                    UpdatedAt = DateTime.Now
                });
            }

            await _context.SaveChangesAsync();
        }
        finally
        {
            DatabaseGate.Instance.Release();
        }
    }

    public async Task<List<Site>> GetSitesAsync()
    {
        var sources = await GetSourcesAsync();
        var activeSources = sources.Where(s => s.IsActive).ToList();

        var sites = new List<Site>();
        foreach (var source in activeSources)
        {
            if (!string.IsNullOrEmpty(source.ConfigJson))
            {
                try
                {
                    var config = JsonSerializer.Deserialize<VodConfig>(source.ConfigJson);
                    if (config?.Sites != null)
                    {
                        sites.AddRange(config.Sites);
                    }
                }
                catch
                {
                    // 忽略解析错误的配置
                }
            }
        }

        return sites;
    }
}

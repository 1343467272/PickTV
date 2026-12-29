using Microsoft.EntityFrameworkCore;
using PickTV.Core.Models;

namespace PickTV.Core.Database;

public class AppDbContext : DbContext
{
    public DbSet<MediaSource> MediaSources { get; set; }
    public DbSet<MediaItem> MediaItems { get; set; }
    public DbSet<PlaybackHistory> PlaybackHistory { get; set; }
    public DbSet<Favorite> Favorites { get; set; }
    public DbSet<SearchHistory> SearchHistories { get; set; }
    public DbSet<AppSetting> Settings { get; set; }

    // Compatibility alias for migration service
    public DbSet<PlaybackHistory> PlaybackHistories => PlaybackHistory;

    protected override void OnConfiguring(DbContextOptionsBuilder options)
    {
        var appDataPath = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        var dbPath = Path.Combine(appDataPath, "PickTV", "app.db");

        // 确保目录存在
        Directory.CreateDirectory(Path.GetDirectoryName(dbPath)!);

        options.UseSqlite($"Data Source={dbPath}");
    }

    protected override void OnModelCreating(ModelBuilder modelBuilder)
    {
        // MediaSource 配置
        modelBuilder.Entity<MediaSource>()
            .Property(m => m.IsActive)
            .HasDefaultValue(true);

        // 忽略别名属性，它们只是IsActive和ConfigJson的getter/setter
        modelBuilder.Entity<MediaSource>()
            .Ignore(m => m.IsEnabled);

        modelBuilder.Entity<MediaSource>()
            .Ignore(m => m.Config);

        modelBuilder.Entity<MediaSource>()
            .Ignore(m => m.IsCurrent);

        // MediaItem -> MediaSource 关系
        modelBuilder.Entity<MediaItem>()
            .HasOne(m => m.Source)
            .WithMany()
            .HasForeignKey(m => m.SourceId)
            .OnDelete(DeleteBehavior.Cascade);

        // PlaybackHistory 配置
        modelBuilder.Entity<PlaybackHistory>()
            .HasKey(h => h.Id);

        modelBuilder.Entity<PlaybackHistory>()
            .Property(h => h.Id)
            .ValueGeneratedNever();

        // Favorite 配置
        modelBuilder.Entity<Favorite>()
            .HasKey(f => f.Id);

        modelBuilder.Entity<Favorite>()
            .Property(f => f.Id)
            .ValueGeneratedNever();

        // 索引
        modelBuilder.Entity<MediaItem>()
            .HasIndex(m => m.SourceId);

        modelBuilder.Entity<MediaItem>()
            .HasIndex(m => m.Title);

        modelBuilder.Entity<PlaybackHistory>()
            .HasIndex(h => h.LastPlayedAt);

        modelBuilder.Entity<PlaybackHistory>()
            .HasIndex(h => new { h.MediaId, h.SourceId });

        // 旧 IPTV 结构把历史/收藏通过 MediaItemId 外键挂到 MediaItems(Id) 上（NOT NULL），
        // 而 VOD 历史/收藏是完全自包含的（Title/Poster/SourceName 冗余存储），写入时
        // MediaItemId=0 且 MediaItems 里没有对应行，SQLite 直接抛
        // "FOREIGN KEY constraint failed" —— 表现为「播放历史/收藏永远为空」。
        // 这里忽略导航属性，把 MediaItemId 退化为普通标量列（兼容旧代码），不再生成外键。
        modelBuilder.Entity<PlaybackHistory>()
            .Ignore(h => h.MediaItem);

        modelBuilder.Entity<Favorite>()
            .Ignore(f => f.MediaItem);

        modelBuilder.Entity<Favorite>()
            .HasIndex(f => f.AddedAt);

        modelBuilder.Entity<Favorite>()
            .HasIndex(f => new { f.MediaId, f.SourceId });

        // SearchHistory 配置
        modelBuilder.Entity<SearchHistory>()
            .HasKey(h => h.Id);

        modelBuilder.Entity<SearchHistory>()
            .HasIndex(h => h.Keyword);

        modelBuilder.Entity<SearchHistory>()
            .HasIndex(h => h.SearchedAt);

        // AppSetting 配置
        modelBuilder.Entity<AppSetting>()
            .HasKey(s => s.Key);

        modelBuilder.Entity<AppSetting>()
            .HasIndex(s => s.UpdatedAt);
    }
}

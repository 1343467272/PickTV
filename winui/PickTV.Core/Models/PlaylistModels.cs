namespace PickTV.Core.Models;

public class Playlist
{
    public int Id { get; set; }
    public string Name { get; set; } = string.Empty;
    public string? Description { get; set; }
    public DateTime CreatedAt { get; set; } = DateTime.Now;
    public DateTime UpdatedAt { get; set; } = DateTime.Now;
    public int ItemCount { get; set; }
}

public class PlaylistItem
{
    public int Id { get; set; }
    public int PlaylistId { get; set; }
    public string Title { get; set; } = string.Empty;
    public string Url { get; set; } = string.Empty;
    public int Position { get; set; }
    public double Duration { get; set; }
    public DateTime AddedAt { get; set; } = DateTime.Now;
}

public class PlayHistory
{
    public int Id { get; set; }
    public string FilePath { get; set; } = string.Empty;
    public string? Title { get; set; }
    public double Duration { get; set; }
    public double Position { get; set; }
    public DateTime LastPlayed { get; set; } = DateTime.Now;
    public int PlayCount { get; set; }
}

using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.Json;
using System.Text.Json.Serialization;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// Persistent cache of resolved "next episode" playback sources.
///
/// <p>While an episode plays, <see cref="NextEpisodePreloadService"/> resolves the following episode
/// through the ordinary resolver and stores the result here. Advancing to that episode then starts
/// from the snapshot instead of doing another spider round trip.</p>
///
/// <p>The cache is bounded by age and entry count (see <see cref="Options"/>) and pruned on every
/// write plus periodically, so it cannot grow without bound.</p>
/// </summary>
public sealed class PreloadCache
{
    private const int FormatVersion = 1;
    private const string RelativeDirectory = "preload";
    private const string RelativeFile = "next_episode.json";

    private readonly object _gate = new();
    private readonly string _filePath;
    private readonly JsonSerializerOptions _json;

    private Dictionary<string, Entry>? _entries;

    public PreloadCache()
        : this(Path.Combine(AppPaths.CacheDirectory, RelativeDirectory, RelativeFile))
    {
    }

    /// <summary>Test seam: point the cache at an arbitrary file.</summary>
    public PreloadCache(string filePath)
    {
        _filePath = filePath;
        _json = new JsonSerializerOptions
        {
            DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
            WriteIndented = false,
        };
    }

    public PreloadOptions Options { get; } = new();

    /// <summary>Stable cache key for one episode of one line of one site.</summary>
    public static string BuildKey(string? siteKey, string? flag, string? episodeUrl)
        => $"{siteKey}|{flag}|{episodeUrl}";

    /// <summary>
    /// Returns the cached source for <paramref name="key"/>, or false when missing/expired. A hit
    /// refreshes the entry's last-access time so least-recently-used entries are evicted first.
    /// </summary>
    public bool TryGet(string key, out PlaybackSource? source)
    {
        source = null;
        if (string.IsNullOrEmpty(key)) return false;
        lock (_gate)
        {
            var entries = EnsureLoaded();
            if (!entries.TryGetValue(key, out var entry)) return false;
            if (IsExpired(entry, DateTimeOffset.UtcNow))
            {
                entries.Remove(key);
                SaveLocked();
                return false;
            }

            entry.LastAccessAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            entry.HitCount++;
            source = ToSource(entry);
            return true;
        }
    }

    /// <summary>Whether a fresh entry exists without refreshing its access time.</summary>
    public bool Contains(string key)
    {
        if (string.IsNullOrEmpty(key)) return false;
        lock (_gate)
        {
            var entries = EnsureLoaded();
            if (!entries.TryGetValue(key, out var entry)) return false;
            if (!IsExpired(entry, DateTimeOffset.UtcNow)) return true;
            entries.Remove(key);
            SaveLocked();
            return false;
        }
    }

    public void Put(string key, PlaybackSource source)
    {
        if (string.IsNullOrEmpty(key) || source == null) return;
        if (string.IsNullOrWhiteSpace(source.Url) && string.IsNullOrWhiteSpace(source.WebSniffUrl)) return;
        lock (_gate)
        {
            var entries = EnsureLoaded();
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            PruneLocked(entries, DateTimeOffset.UtcNow);
            entries[key] = new Entry
            {
                Key = key,
                Url = source.Url,
                WebSniffUrl = source.WebSniffUrl,
                Headers = new Dictionary<string, string>(source.Headers),
                ParserName = source.ParserName,
                ManifestKind = source.ManifestKind,
                Danmakus = source.Danmakus.Select(d => new DanmakuSource { Url = d.Url, Format = d.Format }).ToList(),
                CreatedAt = now,
                LastAccessAt = now,
                HitCount = 0,
            };
            PruneLocked(entries, DateTimeOffset.UtcNow);
            SaveLocked();
        }
    }

    public void Remove(string key)
    {
        if (string.IsNullOrEmpty(key)) return;
        lock (_gate)
        {
            var entries = EnsureLoaded();
            if (entries.Remove(key)) SaveLocked();
        }
    }

    /// <summary>Removes every cached entry; returns how many were dropped.</summary>
    public int Clear()
    {
        lock (_gate)
        {
            var entries = EnsureLoaded();
            var removed = entries.Count;
            entries.Clear();
            _entries = entries;
            try
            {
                if (File.Exists(_filePath)) File.Delete(_filePath);
            }
            catch
            {
                // Deleting the file is best-effort; the in-memory cache is already empty.
            }
            return removed;
        }
    }

    /// <summary>Drops expired and overflow entries; returns how many were dropped.</summary>
    public int Prune()
    {
        lock (_gate)
        {
            var entries = EnsureLoaded();
            var removed = PruneLocked(entries, DateTimeOffset.UtcNow);
            if (removed > 0) SaveLocked();
            return removed;
        }
    }

    public int Count
    {
        get { lock (_gate) return EnsureLoaded().Count; }
    }

    public long SizeBytes
    {
        get
        {
            lock (_gate)
            {
                try
                {
                    return File.Exists(_filePath) ? new FileInfo(_filePath).Length : 0L;
                }
                catch
                {
                    return 0L;
                }
            }
        }
    }

    public PreloadCacheStats GetStats()
    {
        lock (_gate)
        {
            var entries = EnsureLoaded();
            long hits = entries.Values.Sum(e => (long)e.HitCount);
            long bytes = 0;
            try
            {
                if (File.Exists(_filePath)) bytes = new FileInfo(_filePath).Length;
            }
            catch
            {
                // Size is informational only.
            }
            return new PreloadCacheStats(entries.Count, bytes, hits);
        }
    }

    private Dictionary<string, Entry> EnsureLoaded()
    {
        if (_entries != null) return _entries;
        var entries = new Dictionary<string, Entry>(StringComparer.Ordinal);
        try
        {
            if (File.Exists(_filePath))
            {
                var json = File.ReadAllText(_filePath);
                var store = JsonSerializer.Deserialize<Store>(json, _json);
                if (store?.Entries != null)
                {
                    foreach (var entry in store.Entries)
                    {
                        if (entry == null || string.IsNullOrEmpty(entry.Key)) continue;
                        entries[entry.Key] = entry;
                    }
                }
            }
        }
        catch
        {
            // A corrupt cache must never break playback; start from an empty cache.
            entries.Clear();
        }
        _entries = entries;
        return _entries;
    }

    private void SaveLocked()
    {
        try
        {
            if (_entries == null) return;
            var directory = Path.GetDirectoryName(_filePath);
            if (!string.IsNullOrEmpty(directory)) Directory.CreateDirectory(directory);

            var store = new Store { Version = FormatVersion, Entries = _entries.Values.ToList() };
            var json = JsonSerializer.Serialize(store, _json);
            var temp = _filePath + ".tmp";
            File.WriteAllText(temp, json);
            File.Move(temp, _filePath, overwrite: true);
        }
        catch
        {
            // Persistence is best-effort; the in-memory cache still works for this session.
        }
    }

    private bool IsExpired(Entry entry, DateTimeOffset now)
    {
        var createdAt = DateTimeOffset.FromUnixTimeMilliseconds(entry.CreatedAt);
        return now - createdAt > Options.Expire;
    }

    private int PruneLocked(Dictionary<string, Entry> entries, DateTimeOffset now)
    {
        var removed = 0;
        foreach (var key in entries.Where(kv => IsExpired(kv.Value, now)).Select(kv => kv.Key).ToList())
        {
            entries.Remove(key);
            removed++;
        }

        if (entries.Count > Options.MaxEntries)
        {
            var overflow = entries.Count - Options.MaxEntries;
            foreach (var key in entries.Values
                         .OrderBy(e => e.LastAccessAt)
                         .Take(overflow)
                         .Select(e => e.Key)
                         .ToList())
            {
                entries.Remove(key);
                removed++;
            }
        }
        return removed;
    }

    private static PlaybackSource ToSource(Entry entry) => new()
    {
        Url = entry.Url,
        WebSniffUrl = entry.WebSniffUrl,
        Headers = new Dictionary<string, string>(entry.Headers),
        ParserName = entry.ParserName,
        ManifestKind = entry.ManifestKind,
        Danmakus = entry.Danmakus.Select(d => new DanmakuSource { Url = d.Url, Format = d.Format }).ToList(),
    };

    private sealed class Store
    {
        public int Version { get; set; } = FormatVersion;
        public List<Entry> Entries { get; set; } = new();
    }

    private sealed class Entry
    {
        public string Key { get; set; } = string.Empty;
        public string? Url { get; set; }
        public string? WebSniffUrl { get; set; }
        public Dictionary<string, string> Headers { get; set; } = new();
        public string? ParserName { get; set; }
        public string? ManifestKind { get; set; }
        public List<DanmakuSource> Danmakus { get; set; } = new();
        public long CreatedAt { get; set; }
        public long LastAccessAt { get; set; }
        public int HitCount { get; set; }
    }
}

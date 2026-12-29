namespace PickTV.Core.Services;

/// <summary>Snapshot of the preload cache used by the settings UI.</summary>
public readonly record struct PreloadCacheStats(int Count, long SizeBytes, long TotalHits);

using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// Resolves the next episode in the background and keeps <see cref="PreloadCache"/> warm, and owns
/// the cache's options + periodic cleanup.
/// </summary>
public interface INextEpisodePreloadService
{
    PreloadCache Cache { get; }

    /// <summary>Loads enable/expiry/max-entry settings from <see cref="IConfigService"/>.</summary>
    Task LoadOptionsAsync();

    /// <summary>Schedules a background resolve of <paramref name="nextUrl"/> when it is not cached.</summary>
    void Preload(Site site, string flag, string? nextUrl);

    /// <summary>Cancels any in-flight preload.</summary>
    void Cancel();

    /// <summary>Starts the low-frequency background cleanup (idempotent).</summary>
    void StartPeriodicCleanup();
}

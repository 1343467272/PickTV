using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// 播放源解析器接口
/// </summary>
public interface IPlaybackResolver
{
    /// <summary>
    /// 解析播放源
    /// </summary>
    /// <param name="site">站点</param>
    /// <param name="flag">线路标识</param>
    /// <param name="url">播放URL</param>
    /// <returns>播放源</returns>
    Task<PlaybackSource> ResolveAsync(Site site, string flag, string url);
}

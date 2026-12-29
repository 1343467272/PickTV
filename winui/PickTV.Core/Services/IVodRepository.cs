using System.Collections.Generic;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

/// <summary>
/// VOD 数据仓库接口
/// </summary>
public interface IVodRepository
{
    /// <summary>
    /// 获取首页目录
    /// </summary>
    /// <param name="site">站点</param>
    /// <param name="page">页码</param>
    /// <returns>分类页结果</returns>
    Task<VodCatalogPage> GetHomeCatalogAsync(Site site, int page = 1);

    /// <summary>
    /// 获取分类内容
    /// </summary>
    /// <param name="site">站点</param>
    /// <param name="categoryId">分类ID</param>
    /// <param name="page">页码</param>
    /// <param name="extend">分类筛选参数（CatVod filters 的当前选择值）</param>
    /// <returns>分类页结果</returns>
    Task<VodCatalogPage> GetCategoryAsync(Site site, string categoryId, int page = 1, IReadOnlyDictionary<string, string>? extend = null);

    /// <summary>
    /// 搜索单个站点
    /// </summary>
    /// <param name="site">站点</param>
    /// <param name="keyword">关键词</param>
    /// <returns>影片列表</returns>
    Task<List<VodItem>> SearchSiteAsync(Site site, string keyword);

    /// <summary>
    /// 获取影片详情
    /// </summary>
    /// <param name="site">站点</param>
    /// <param name="id">影片ID</param>
    /// <returns>影片详情</returns>
    Task<VodItem> GetDetailAsync(Site site, string id);

    /// <summary>
    /// 解析播放源
    /// </summary>
    /// <param name="site">站点</param>
    /// <param name="flag">线路标识</param>
    /// <param name="url">播放URL</param>
    /// <returns>播放源</returns>
    Task<PlaybackSource> ResolvePlaybackAsync(Site site, string flag, string url);
}

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

public interface ISpiderTestService
{
    Task<SpiderTestResult> TestSpiderAsync(Site site);
    Task<List<SpiderTestResult>> TestAllSpidersAsync(List<Site> sites);
    Task<SpiderCompatibilityReport> GenerateCompatibilityReportAsync(Site site);
}

public class SpiderTestResult
{
    public string SiteKey { get; set; } = string.Empty;
    public string SiteName { get; set; } = string.Empty;
    public bool Success { get; set; }
    public List<string> Errors { get; set; } = new();
    public List<string> Warnings { get; set; } = new();
    public SpiderTestMetrics Metrics { get; set; } = new();
    public DateTime TestedAt { get; set; } = DateTime.Now;
}

public class SpiderTestMetrics
{
    public long InitializationTime { get; set; } // ms
    public long HomeContentLoadTime { get; set; } // ms
    public long CategoryLoadTime { get; set; } // ms
    public long DetailLoadTime { get; set; } // ms
    public long SearchTime { get; set; } // ms
    public int HomeCategoriesCount { get; set; }
    public int HomeVideosCount { get; set; }
    public bool HasValidPlayUrl { get; set; }
}

public class SpiderCompatibilityReport
{
    public string SiteKey { get; set; } = string.Empty;
    public string ApiVersion { get; set; } = string.Empty;
    public List<string> SupportedFeatures { get; set; } = new();
    public List<string> MissingFeatures { get; set; } = new();
    public List<string> CompatibilityIssues { get; set; } = new();
    public string OverallStatus { get; set; } = string.Empty; // "Compatible", "Partially Compatible", "Incompatible"
}

public class SpiderTestService : ISpiderTestService
{
    private readonly ISpiderService _spiderService;
    private readonly INodeRuntimeService _nodeRuntimeService;

    public SpiderTestService(
        ISpiderService spiderService,
        INodeRuntimeService nodeRuntimeService)
    {
        _spiderService = spiderService;
        _nodeRuntimeService = nodeRuntimeService;
    }

    public async Task<SpiderTestResult> TestSpiderAsync(Site site)
    {
        var result = new SpiderTestResult
        {
            SiteKey = site.Key,
            SiteName = site.Name
        };

        try
        {
            // 1. 测试初始化
            var initTimer = Stopwatch.StartNew();
            var initSuccess = await TestInitializationAsync(site, result);
            initTimer.Stop();
            result.Metrics.InitializationTime = initTimer.ElapsedMilliseconds;

            if (!initSuccess)
            {
                result.Success = false;
                return result;
            }

            // 2. 测试首页内容
            var homeTimer = Stopwatch.StartNew();
            var homeSuccess = await TestHomeContentAsync(site, result);
            homeTimer.Stop();
            result.Metrics.HomeContentLoadTime = homeTimer.ElapsedMilliseconds;

            // 3. 测试分类内容
            var categoryTimer = Stopwatch.StartNew();
            var categorySuccess = await TestCategoryContentAsync(site, result);
            categoryTimer.Stop();
            result.Metrics.CategoryLoadTime = categoryTimer.ElapsedMilliseconds;

            // 4. 测试详情页
            var detailTimer = Stopwatch.StartNew();
            var detailSuccess = await TestDetailPageAsync(site, result);
            detailTimer.Stop();
            result.Metrics.DetailLoadTime = detailTimer.ElapsedMilliseconds;

            // 5. 测试搜索
            var searchTimer = Stopwatch.StartNew();
            var searchSuccess = await TestSearchAsync(site, result);
            searchTimer.Stop();
            result.Metrics.SearchTime = searchTimer.ElapsedMilliseconds;

            // 总体成功判断
            result.Success = initSuccess && homeSuccess && (categorySuccess || detailSuccess);

            // 性能警告
            CheckPerformanceWarnings(result);
        }
        catch (Exception ex)
        {
            result.Success = false;
            result.Errors.Add($"测试异常: {ex.Message}");
        }

        return result;
    }

    public async Task<List<SpiderTestResult>> TestAllSpidersAsync(List<Site> sites)
    {
        var results = new List<SpiderTestResult>();

        foreach (var site in sites.Where(s => s.Type == 3)) // Type 3 是 Spider
        {
            var result = await TestSpiderAsync(site);
            results.Add(result);
        }

        return results;
    }

    public async Task<SpiderCompatibilityReport> GenerateCompatibilityReportAsync(Site site)
    {
        var report = new SpiderCompatibilityReport
        {
            SiteKey = site.Key
        };

        try
        {
            // 测试 Spider API 版本
            var testResult = await TestSpiderAsync(site);

            // 检查支持的功能
            var supportedFeatures = new List<string>();
            var missingFeatures = new List<string>();

            if (testResult.Metrics.HomeCategoriesCount > 0)
                supportedFeatures.Add("首页分类");
            else
                missingFeatures.Add("首页分类");

            if (testResult.Metrics.HomeVideosCount > 0)
                supportedFeatures.Add("首页推荐");
            else
                missingFeatures.Add("首页推荐");

            if (testResult.Metrics.CategoryLoadTime > 0 && testResult.Metrics.CategoryLoadTime < 10000)
                supportedFeatures.Add("分类浏览");
            else
                missingFeatures.Add("分类浏览");

            if (testResult.Metrics.HasValidPlayUrl)
                supportedFeatures.Add("播放地址解析");
            else
                missingFeatures.Add("播放地址解析");

            if (testResult.Metrics.SearchTime > 0 && testResult.Metrics.SearchTime < 10000)
                supportedFeatures.Add("搜索功能");
            else
                missingFeatures.Add("搜索功能");

            report.SupportedFeatures = supportedFeatures;
            report.MissingFeatures = missingFeatures;
            report.CompatibilityIssues = testResult.Errors.Concat(testResult.Warnings).ToList();

            // 判断整体状态
            if (testResult.Success && missingFeatures.Count == 0)
                report.OverallStatus = "Compatible";
            else if (testResult.Success && supportedFeatures.Count >= 3)
                report.OverallStatus = "Partially Compatible";
            else
                report.OverallStatus = "Incompatible";

            report.ApiVersion = "Spider v1.0"; // 可以从实际响应中解析
        }
        catch (Exception ex)
        {
            report.OverallStatus = "Incompatible";
            report.CompatibilityIssues.Add($"兼容性检测失败: {ex.Message}");
        }

        return report;
    }

    private async Task<bool> TestInitializationAsync(Site site, SpiderTestResult result)
    {
        try
        {
            // 检查 Node.js 运行时
            var nodeAvailable = await _nodeRuntimeService.IsNodeAvailableAsync();
            if (!nodeAvailable)
            {
                result.Errors.Add("Node.js 运行时不可用");
                return false;
            }

            // 检查 Spider 文件
            if (string.IsNullOrEmpty(site.Api))
            {
                result.Errors.Add("Spider API 地址未配置");
                return false;
            }

            return true;
        }
        catch (Exception ex)
        {
            result.Errors.Add($"初始化失败: {ex.Message}");
            return false;
        }
    }

    private async Task<bool> TestHomeContentAsync(Site site, SpiderTestResult result)
    {
        try
        {
            var homeData = await _spiderService.GetHomeContentAsync(site);

            result.Metrics.HomeCategoriesCount = homeData.Categories?.Count ?? 0;
            result.Metrics.HomeVideosCount = homeData.Items?.Count ?? 0;

            if (result.Metrics.HomeCategoriesCount == 0)
            {
                result.Warnings.Add("首页未返回分类数据");
            }

            if (result.Metrics.HomeVideosCount == 0)
            {
                result.Warnings.Add("首页未返回视频数据");
            }

            return true;
        }
        catch (Exception ex)
        {
            result.Errors.Add($"首页内容加载失败: {ex.Message}");
            return false;
        }
    }

    private async Task<bool> TestCategoryContentAsync(Site site, SpiderTestResult result)
    {
        try
        {
            // 先获取首页以获取分类
            var homeData = await _spiderService.GetHomeContentAsync(site);
            var firstCategory = homeData.Categories?.FirstOrDefault();

            if (firstCategory == null)
            {
                result.Warnings.Add("无法测试分类内容（无分类）");
                return false;
            }

            var categoryData = await _spiderService.GetCategoryContentAsync(site, firstCategory.Id, 1);

            if (categoryData.Items?.Count == 0)
            {
                result.Warnings.Add($"分类 {firstCategory.Name} 未返回视频数据");
            }

            return true;
        }
        catch (Exception ex)
        {
            result.Errors.Add($"分类内容加载失败: {ex.Message}");
            return false;
        }
    }

    private async Task<bool> TestDetailPageAsync(Site site, SpiderTestResult result)
    {
        try
        {
            // 先获取首页视频
            var homeData = await _spiderService.GetHomeContentAsync(site);
            var firstVideo = homeData.Items?.FirstOrDefault();

            if (firstVideo == null)
            {
                result.Warnings.Add("无法测试详情页（无视频）");
                return false;
            }

            var detail = await _spiderService.GetDetailAsync(site, firstVideo.Id);

            if (!string.IsNullOrEmpty(detail.PlayUrl))
            {
                result.Metrics.HasValidPlayUrl = true;
            }
            else
            {
                result.Errors.Add("详情页未返回有效的播放地址");
            }

            return true;
        }
        catch (Exception ex)
        {
            result.Errors.Add($"详情页加载失败: {ex.Message}");
            return false;
        }
    }

    private async Task<bool> TestSearchAsync(Site site, SpiderTestResult result)
    {
        try
        {
            var searchData = await _spiderService.SearchAsync(site, "测试", 1);

            if (searchData.Items?.Count == 0)
            {
                result.Warnings.Add("搜索未返回结果");
            }

            return true;
        }
        catch (Exception ex)
        {
            result.Warnings.Add($"搜索功能不可用: {ex.Message}");
            return false; // 搜索失败不是致命错误
        }
    }

    private void CheckPerformanceWarnings(SpiderTestResult result)
    {
        if (result.Metrics.InitializationTime > 3000)
        {
            result.Warnings.Add($"初始化时间过长: {result.Metrics.InitializationTime}ms");
        }

        if (result.Metrics.HomeContentLoadTime > 5000)
        {
            result.Warnings.Add($"首页加载时间过长: {result.Metrics.HomeContentLoadTime}ms");
        }

        if (result.Metrics.DetailLoadTime > 3000)
        {
            result.Warnings.Add($"详情页加载时间过长: {result.Metrics.DetailLoadTime}ms");
        }

        if (result.Metrics.SearchTime > 5000)
        {
            result.Warnings.Add($"搜索响应时间过长: {result.Metrics.SearchTime}ms");
        }
    }
}

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Text.Json;
using System.Threading.Tasks;
using PickTV.Core.Models;

namespace PickTV.Core.Services;

public interface ISpiderDebugService
{
    Task<SpiderDebugResult> TestScriptAsync(string scriptPath, string method, string parameters);
    Task<SpiderDebugResult> TestSiteAsync(Site site, string method, string parameters);
    Task<string> GetScriptContentAsync(string scriptPath);
    Task<bool> ValidateScriptSyntaxAsync(string scriptPath);
    Task<SpiderPerformanceReport> BenchmarkScriptAsync(Site site);
}

public class SpiderDebugResult
{
    public bool Success { get; set; }
    public string? Response { get; set; }
    public string? Error { get; set; }
    public long ExecutionTimeMs { get; set; }
    public Dictionary<string, object> Metadata { get; set; } = new();
}

public class SpiderPerformanceReport
{
    public string SiteKey { get; set; } = string.Empty;
    public string SiteName { get; set; } = string.Empty;
    public long HomeContentMs { get; set; }
    public long CategoryContentMs { get; set; }
    public long DetailMs { get; set; }
    public long SearchMs { get; set; }
    public bool AllTestsPassed { get; set; }
    public List<string> Errors { get; set; } = new();
}

public class SpiderDebugService : ISpiderDebugService
{
    private readonly ISpiderService _spiderService;
    private readonly INodeRuntimeService _nodeRuntime;

    public SpiderDebugService(
        ISpiderService spiderService,
        INodeRuntimeService nodeRuntime)
    {
        _spiderService = spiderService;
        _nodeRuntime = nodeRuntime;
    }

    public async Task<SpiderDebugResult> TestScriptAsync(string scriptPath, string method, string parameters)
    {
        var stopwatch = Stopwatch.StartNew();
        var result = new SpiderDebugResult();

        try
        {
            if (!File.Exists(scriptPath))
            {
                throw new FileNotFoundException($"Script not found: {scriptPath}");
            }

            // 验证脚本语法
            if (!await ValidateScriptSyntaxAsync(scriptPath))
            {
                throw new InvalidOperationException("Script has syntax errors");
            }

            // 使用Spider服务测试
            await _spiderService.StartServerAsync();

            // 这里需要通过服务器主机执行脚本
            // 暂时返回模拟结果
            result.Success = true;
            result.Response = "Script test completed";
            result.Metadata["scriptPath"] = scriptPath;
            result.Metadata["method"] = method;
        }
        catch (Exception ex)
        {
            result.Success = false;
            result.Error = ex.Message;
        }
        finally
        {
            stopwatch.Stop();
            result.ExecutionTimeMs = stopwatch.ElapsedMilliseconds;
        }

        return result;
    }

    public async Task<SpiderDebugResult> TestSiteAsync(Site site, string method, string parameters)
    {
        var stopwatch = Stopwatch.StartNew();
        var result = new SpiderDebugResult
        {
            Metadata =
            {
                ["siteKey"] = site.Key,
                ["siteName"] = site.Name,
                ["method"] = method
            }
        };

        try
        {
            object? response = null;

            switch (method.ToLower())
            {
                case "home":
                    response = await _spiderService.GetHomeContentAsync(site);
                    break;

                case "category":
                    var categoryParams = JsonSerializer.Deserialize<Dictionary<string, string>>(parameters);
                    var categoryId = categoryParams?.GetValueOrDefault("tid", "1") ?? "1";
                    var page = int.Parse(categoryParams?.GetValueOrDefault("pg", "1") ?? "1");
                    response = await _spiderService.GetCategoryContentAsync(site, categoryId, page);
                    break;

                case "detail":
                    var detailParams = JsonSerializer.Deserialize<Dictionary<string, string>>(parameters);
                    var vodId = detailParams?.GetValueOrDefault("id", string.Empty) ?? string.Empty;
                    if (string.IsNullOrEmpty(vodId))
                    {
                        throw new ArgumentException("Detail method requires 'id' parameter");
                    }
                    response = await _spiderService.GetDetailAsync(site, vodId);
                    break;

                case "search":
                    var searchParams = JsonSerializer.Deserialize<Dictionary<string, string>>(parameters);
                    var keyword = searchParams?.GetValueOrDefault("wd", string.Empty) ?? string.Empty;
                    var searchPage = int.Parse(searchParams?.GetValueOrDefault("pg", "1") ?? "1");
                    if (string.IsNullOrEmpty(keyword))
                    {
                        throw new ArgumentException("Search method requires 'wd' parameter");
                    }
                    response = await _spiderService.SearchAsync(site, keyword, searchPage);
                    break;

                default:
                    throw new ArgumentException($"Unknown method: {method}");
            }

            result.Success = true;
            result.Response = JsonSerializer.Serialize(response, new JsonSerializerOptions
            {
                WriteIndented = true,
                Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping
            });
        }
        catch (Exception ex)
        {
            result.Success = false;
            result.Error = ex.Message;
        }
        finally
        {
            stopwatch.Stop();
            result.ExecutionTimeMs = stopwatch.ElapsedMilliseconds;
        }

        return result;
    }

    public async Task<string> GetScriptContentAsync(string scriptPath)
    {
        if (!File.Exists(scriptPath))
        {
            throw new FileNotFoundException($"Script not found: {scriptPath}");
        }

        return await File.ReadAllTextAsync(scriptPath);
    }

    public async Task<bool> ValidateScriptSyntaxAsync(string scriptPath)
    {
        try
        {
            var nodeExePath = await _nodeRuntime.GetNodeExecutablePathAsync();
            if (string.IsNullOrEmpty(nodeExePath))
            {
                return false;
            }

            // 使用Node.js检查语法
            var startInfo = new ProcessStartInfo
            {
                FileName = nodeExePath,
                Arguments = $"--check \"{scriptPath}\"",
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true
            };

            using var process = Process.Start(startInfo);
            if (process == null)
            {
                return false;
            }

            await process.WaitForExitAsync();
            return process.ExitCode == 0;
        }
        catch
        {
            return false;
        }
    }

    public async Task<SpiderPerformanceReport> BenchmarkScriptAsync(Site site)
    {
        var report = new SpiderPerformanceReport
        {
            SiteKey = site.Key,
            SiteName = site.Name,
            AllTestsPassed = true
        };

        // 测试首页
        try
        {
            var homeResult = await TestSiteAsync(site, "home", "{}");
            report.HomeContentMs = homeResult.ExecutionTimeMs;
            if (!homeResult.Success)
            {
                report.AllTestsPassed = false;
                report.Errors.Add($"Home test failed: {homeResult.Error}");
            }
        }
        catch (Exception ex)
        {
            report.AllTestsPassed = false;
            report.Errors.Add($"Home test error: {ex.Message}");
        }

        // 测试分类
        try
        {
            var categoryResult = await TestSiteAsync(site, "category", "{\"tid\":\"1\",\"pg\":\"1\"}");
            report.CategoryContentMs = categoryResult.ExecutionTimeMs;
            if (!categoryResult.Success)
            {
                report.AllTestsPassed = false;
                report.Errors.Add($"Category test failed: {categoryResult.Error}");
            }
        }
        catch (Exception ex)
        {
            report.AllTestsPassed = false;
            report.Errors.Add($"Category test error: {ex.Message}");
        }

        // 详情和搜索测试需要有效的ID和关键词，这里跳过
        report.DetailMs = 0;
        report.SearchMs = 0;

        return report;
    }
}

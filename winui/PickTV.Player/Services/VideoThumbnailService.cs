using System;
using System.IO;
using System.Threading.Tasks;
using System.Collections.Generic;
using System.Diagnostics;

namespace PickTV.Player.Services;

/// <summary>
/// 视频缩略图生成服务
/// </summary>
public class VideoThumbnailService
{
    private readonly string _cacheDirectory;
    private readonly Dictionary<string, List<string>> _thumbnailCache = new();

    public VideoThumbnailService()
    {
        _cacheDirectory = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "PickTV",
            "Thumbnails"
        );

        Directory.CreateDirectory(_cacheDirectory);
    }

    /// <summary>
    /// 为视频生成预览缩略图
    /// </summary>
    /// <param name="videoPath">视频路径或URL</param>
    /// <param name="duration">视频总时长（秒）</param>
    /// <param name="count">生成缩略图数量</param>
    public async Task<List<string>> GenerateThumbnailsAsync(string videoPath, double duration, int count = 10)
    {
        var cacheKey = GetCacheKey(videoPath);

        // 检查缓存
        if (_thumbnailCache.ContainsKey(cacheKey))
        {
            return _thumbnailCache[cacheKey];
        }

        var thumbnails = new List<string>();

        try
        {
            // 计算每个缩略图的时间点
            var interval = duration / (count + 1);

            for (int i = 1; i <= count; i++)
            {
                var timestamp = interval * i;
                var thumbnailPath = await GenerateThumbnailAtPositionAsync(videoPath, timestamp, i);

                if (!string.IsNullOrEmpty(thumbnailPath))
                {
                    thumbnails.Add(thumbnailPath);
                }
            }

            // 缓存结果
            _thumbnailCache[cacheKey] = thumbnails;
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"生成缩略图失败: {ex.Message}");
        }

        return thumbnails;
    }

    /// <summary>
    /// 在指定时间点生成缩略图
    /// </summary>
    private async Task<string> GenerateThumbnailAtPositionAsync(string videoPath, double timestamp, int index)
    {
        try
        {
            var outputPath = Path.Combine(_cacheDirectory, $"{GetCacheKey(videoPath)}_{index}.jpg");

            // 如果已存在，直接返回
            if (File.Exists(outputPath))
            {
                return outputPath;
            }

            // 使用 ffmpeg 生成缩略图
            var ffmpegPath = GetFfmpegPath();
            if (string.IsNullOrEmpty(ffmpegPath))
            {
                Debug.WriteLine("FFmpeg not found");
                return string.Empty;
            }

            var args = $"-ss {timestamp:F2} -i \"{videoPath}\" -vframes 1 -vf scale=160:-1 -y \"{outputPath}\"";

            var process = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = ffmpegPath,
                    Arguments = args,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    UseShellExecute = false,
                    CreateNoWindow = true
                }
            };

            process.Start();
            await process.WaitForExitAsync();

            if (process.ExitCode == 0 && File.Exists(outputPath))
            {
                return outputPath;
            }
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"生成缩略图失败 (位置 {timestamp}): {ex.Message}");
        }

        return string.Empty;
    }

    /// <summary>
    /// 获取 FFmpeg 路径
    /// </summary>
    private string GetFfmpegPath()
    {
        // 检查常见位置
        var possiblePaths = new[]
        {
            Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "ffmpeg.exe"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "ffmpeg", "bin", "ffmpeg.exe"),
            "ffmpeg.exe" // 系统 PATH 中
        };

        foreach (var path in possiblePaths)
        {
            if (File.Exists(path))
            {
                return path;
            }
        }

        // 尝试从 PATH 中查找
        try
        {
            var process = Process.Start(new ProcessStartInfo
            {
                FileName = "where",
                Arguments = "ffmpeg",
                RedirectStandardOutput = true,
                UseShellExecute = false,
                CreateNoWindow = true
            });

            if (process != null)
            {
                var output = process.StandardOutput.ReadToEnd();
                process.WaitForExit();

                if (!string.IsNullOrWhiteSpace(output))
                {
                    return output.Split('\n')[0].Trim();
                }
            }
        }
        catch { }

        return string.Empty;
    }

    /// <summary>
    /// 生成缓存键
    /// </summary>
    private string GetCacheKey(string videoPath)
    {
        // 使用 URL 或路径的哈希值作为缓存键
        var hash = videoPath.GetHashCode().ToString("X8");
        return hash;
    }

    /// <summary>
    /// 清除缓存
    /// </summary>
    public void ClearCache()
    {
        try
        {
            if (Directory.Exists(_cacheDirectory))
            {
                Directory.Delete(_cacheDirectory, true);
                Directory.CreateDirectory(_cacheDirectory);
            }

            _thumbnailCache.Clear();
        }
        catch (Exception ex)
        {
            Debug.WriteLine($"清除缩略图缓存失败: {ex.Message}");
        }
    }

    /// <summary>
    /// 获取指定时间点的缩略图
    /// </summary>
    public string? GetThumbnailAtPosition(string videoPath, double position, double duration, int totalCount = 10)
    {
        var cacheKey = GetCacheKey(videoPath);

        if (!_thumbnailCache.ContainsKey(cacheKey))
        {
            return null;
        }

        var thumbnails = _thumbnailCache[cacheKey];
        if (thumbnails.Count == 0)
        {
            return null;
        }

        // 根据位置计算应该使用哪个缩略图
        var index = (int)Math.Floor(position / duration * thumbnails.Count);
        index = Math.Clamp(index, 0, thumbnails.Count - 1);

        return thumbnails[index];
    }
}

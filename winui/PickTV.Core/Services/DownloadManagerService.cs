using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.Core.Services;

public interface IDownloadManagerService
{
    Task<string> StartDownloadAsync(DownloadTask task);
    Task PauseDownloadAsync(string taskId);
    Task ResumeDownloadAsync(string taskId);
    Task CancelDownloadAsync(string taskId);
    Task<List<DownloadTask>> GetAllDownloadsAsync();
    Task<DownloadTask?> GetDownloadAsync(string taskId);
    event EventHandler<DownloadProgressEventArgs>? DownloadProgress;
    event EventHandler<DownloadCompletedEventArgs>? DownloadCompleted;
}

public class DownloadTask
{
    public string Id { get; set; } = Guid.NewGuid().ToString();
    public string Name { get; set; } = string.Empty;
    public string Url { get; set; } = string.Empty;
    public string SavePath { get; set; } = string.Empty;
    public long TotalBytes { get; set; }
    public long DownloadedBytes { get; set; }
    public DownloadStatus Status { get; set; } = DownloadStatus.Pending;
    public DateTime CreatedAt { get; set; } = DateTime.Now;
    public DateTime? CompletedAt { get; set; }
    public string? ErrorMessage { get; set; }
    public double Progress => TotalBytes > 0 ? (double)DownloadedBytes / TotalBytes * 100 : 0;
    public string? CloudProvider { get; set; } // "115", "aliyun", "baidu", "webdav"
}

public enum DownloadStatus
{
    Pending,
    Downloading,
    Paused,
    Completed,
    Failed,
    Cancelled
}

public class DownloadProgressEventArgs : EventArgs
{
    public string TaskId { get; set; } = string.Empty;
    public long DownloadedBytes { get; set; }
    public long TotalBytes { get; set; }
    public double Speed { get; set; } // bytes per second
}

public class DownloadCompletedEventArgs : EventArgs
{
    public string TaskId { get; set; } = string.Empty;
    public bool Success { get; set; }
    public string? ErrorMessage { get; set; }
}

public class DownloadManagerService : IDownloadManagerService
{
    private readonly HttpClient _httpClient;
    private readonly IDatabaseService _databaseService;
    private readonly ConcurrentDictionary<string, DownloadTask> _activeTasks = new();
    private readonly ConcurrentDictionary<string, CancellationTokenSource> _cancellationTokens = new();
    private readonly string _downloadDirectory;

    public event EventHandler<DownloadProgressEventArgs>? DownloadProgress;
    public event EventHandler<DownloadCompletedEventArgs>? DownloadCompleted;

    public DownloadManagerService(HttpClient httpClient, IDatabaseService databaseService)
    {
        _httpClient = httpClient;
        _databaseService = databaseService;

        // 设置默认下载目录
        var downloads = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        _downloadDirectory = Path.Combine(downloads, "Downloads", "PickTV");
        Directory.CreateDirectory(_downloadDirectory);
    }

    public async Task<string> StartDownloadAsync(DownloadTask task)
    {
        if (string.IsNullOrEmpty(task.SavePath))
        {
            task.SavePath = Path.Combine(_downloadDirectory, task.Name);
        }

        // 确保保存目录存在
        var directory = Path.GetDirectoryName(task.SavePath);
        if (!string.IsNullOrEmpty(directory))
        {
            Directory.CreateDirectory(directory);
        }

        task.Status = DownloadStatus.Downloading;
        _activeTasks[task.Id] = task;

        var cts = new CancellationTokenSource();
        _cancellationTokens[task.Id] = cts;

        // 在后台开始下载
        _ = Task.Run(async () => await DownloadFileAsync(task, cts.Token));

        // 保存到数据库
        await SaveTaskToDatabase(task);

        return task.Id;
    }

    public async Task PauseDownloadAsync(string taskId)
    {
        if (_activeTasks.TryGetValue(taskId, out var task))
        {
            if (_cancellationTokens.TryGetValue(taskId, out var cts))
            {
                cts.Cancel();
            }

            task.Status = DownloadStatus.Paused;
            await SaveTaskToDatabase(task);
        }
    }

    public async Task ResumeDownloadAsync(string taskId)
    {
        if (_activeTasks.TryGetValue(taskId, out var task))
        {
            if (task.Status == DownloadStatus.Paused)
            {
                task.Status = DownloadStatus.Downloading;

                var cts = new CancellationTokenSource();
                _cancellationTokens[taskId] = cts;

                _ = Task.Run(async () => await DownloadFileAsync(task, cts.Token));

                await SaveTaskToDatabase(task);
            }
        }
    }

    public async Task CancelDownloadAsync(string taskId)
    {
        if (_activeTasks.TryGetValue(taskId, out var task))
        {
            if (_cancellationTokens.TryGetValue(taskId, out var cts))
            {
                cts.Cancel();
            }

            task.Status = DownloadStatus.Cancelled;
            _activeTasks.TryRemove(taskId, out _);
            _cancellationTokens.TryRemove(taskId, out _);

            // 删除未完成的文件
            if (File.Exists(task.SavePath))
            {
                try
                {
                    File.Delete(task.SavePath);
                }
                catch { }
            }

            await SaveTaskToDatabase(task);
        }
    }

    public async Task<List<DownloadTask>> GetAllDownloadsAsync()
    {
        // 从数据库加载历史任务
        var tasks = await LoadTasksFromDatabase();

        // 合并活动任务
        foreach (var activeTask in _activeTasks.Values)
        {
            var existing = tasks.FirstOrDefault(t => t.Id == activeTask.Id);
            if (existing != null)
            {
                tasks.Remove(existing);
            }
            tasks.Add(activeTask);
        }

        return tasks.OrderByDescending(t => t.CreatedAt).ToList();
    }

    public Task<DownloadTask?> GetDownloadAsync(string taskId)
    {
        if (_activeTasks.TryGetValue(taskId, out var task))
        {
            return Task.FromResult<DownloadTask?>(task);
        }

        return Task.FromResult<DownloadTask?>(null);
    }

    private async Task DownloadFileAsync(DownloadTask task, CancellationToken cancellationToken)
    {
        try
        {
            using var response = await _httpClient.GetAsync(task.Url, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
            response.EnsureSuccessStatusCode();

            task.TotalBytes = response.Content.Headers.ContentLength ?? 0;

            using var contentStream = await response.Content.ReadAsStreamAsync(cancellationToken);
            using var fileStream = new FileStream(task.SavePath, FileMode.Create, FileAccess.Write, FileShare.None, 8192, true);

            var buffer = new byte[8192];
            var lastProgressUpdate = DateTime.Now;
            var bytesReadSinceLastUpdate = 0L;

            while (true)
            {
                var bytesRead = await contentStream.ReadAsync(buffer, 0, buffer.Length, cancellationToken);
                if (bytesRead == 0) break;

                await fileStream.WriteAsync(buffer, 0, bytesRead, cancellationToken);
                task.DownloadedBytes += bytesRead;
                bytesReadSinceLastUpdate += bytesRead;

                // 每500ms更新一次进度
                var now = DateTime.Now;
                if ((now - lastProgressUpdate).TotalMilliseconds >= 500)
                {
                    var speed = bytesReadSinceLastUpdate / (now - lastProgressUpdate).TotalSeconds;

                    DownloadProgress?.Invoke(this, new DownloadProgressEventArgs
                    {
                        TaskId = task.Id,
                        DownloadedBytes = task.DownloadedBytes,
                        TotalBytes = task.TotalBytes,
                        Speed = speed
                    });

                    lastProgressUpdate = now;
                    bytesReadSinceLastUpdate = 0;
                    await SaveTaskToDatabase(task);
                }
            }

            task.Status = DownloadStatus.Completed;
            task.CompletedAt = DateTime.Now;
            await SaveTaskToDatabase(task);

            DownloadCompleted?.Invoke(this, new DownloadCompletedEventArgs
            {
                TaskId = task.Id,
                Success = true
            });

            _activeTasks.TryRemove(task.Id, out _);
            _cancellationTokens.TryRemove(task.Id, out _);
        }
        catch (OperationCanceledException)
        {
            // 下载被取消或暂停
        }
        catch (Exception ex)
        {
            task.Status = DownloadStatus.Failed;
            task.ErrorMessage = ex.Message;
            await SaveTaskToDatabase(task);

            DownloadCompleted?.Invoke(this, new DownloadCompletedEventArgs
            {
                TaskId = task.Id,
                Success = false,
                ErrorMessage = ex.Message
            });

            _activeTasks.TryRemove(task.Id, out _);
            _cancellationTokens.TryRemove(task.Id, out _);
        }
    }

    private async Task SaveTaskToDatabase(DownloadTask task)
    {
        // 使用DatabaseService保存下载任务状态
        var key = $"download_task_{task.Id}";
        var json = System.Text.Json.JsonSerializer.Serialize(task);
        await _databaseService.SaveSettingAsync(key, json);
    }

    private async Task<List<DownloadTask>> LoadTasksFromDatabase()
    {
        var tasks = new List<DownloadTask>();

        // 这是一个简化的实现
        // 实际应该有专门的下载任务表
        // 这里作为示例使用Settings表

        return tasks;
    }
}

using CommunityToolkit.Mvvm.ComponentModel;
using PickTV.Player.Services;
using PickTV.WinUI.Services;
using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;

namespace PickTV.WinUI.ViewModels;

/// <summary>
/// 在线字幕搜索面板的 ViewModel：选择来源 → 关键字搜索 → 结果列表 → 下载/解压 → 交给播放器应用。
/// 来源之间只共享“搜索结果 → 下载”的流程，搜索/展开细节由各自的 <see cref="ISubtitleProvider"/> 决定。
/// </summary>
public partial class SubtitleSearchViewModel : ObservableObject
{
    private readonly SubtitleSearchService _downloader;
    private readonly SubtitleProviderRegistry _providers;
    private readonly SubtitleTokenService _token;
    private readonly string _downloadDirectory;
    private CancellationTokenSource? _cts;
    private int _nextPos;
    private bool _detailMode;

    [ObservableProperty]
    private string _keyword = string.Empty;

    [ObservableProperty]
    private string _statusMessage = string.Empty;

    [ObservableProperty]
    private bool _isBusy;

    [ObservableProperty]
    private bool _canLoadMore;

    [ObservableProperty]
    private string _tokenInput = string.Empty;

    [ObservableProperty]
    private string _tokenStatus = string.Empty;

    [ObservableProperty]
    private SubtitleSourceInfo _selectedSource;

    [ObservableProperty]
    private string _keyLabel = string.Empty;

    [ObservableProperty]
    private string _keyGuide = string.Empty;

    public SubtitleSearchViewModel(
        SubtitleSearchService downloader,
        SubtitleProviderRegistry providers,
        SubtitleTokenService token,
        string? downloadDirectory = null)
    {
        _downloader = downloader;
        _providers = providers;
        _token = token;
        _downloadDirectory = downloadDirectory ?? Path.Combine(MpvPaths.StateRoot, "subtitles");
        Sources = providers.Providers.Select(provider => provider.Info).ToList();
        _selectedSource = providers.Default.Info;
    }

    /// <summary>可选来源（顺序与注册表一致）。</summary>
    public IReadOnlyList<SubtitleSourceInfo> Sources { get; }

    public ObservableCollection<SubtitleSearchItem> Results { get; } = new();

    /// <summary>下载/解压完成（可能包含多个字幕文件）。</summary>
    public event EventHandler<SubtitleDownloadResult>? SubtitleReady;

    public string DownloadDirectory => _downloadDirectory;

    public ISubtitleProvider CurrentProvider => _providers.Get(SelectedSource?.Id);

    public async Task InitializeAsync()
    {
        var restored = _providers.Get(await _token.GetSourceAsync().ConfigureAwait(true));
        SelectedSource = restored.Info;
        await LoadSourceAsync(restored).ConfigureAwait(true);
    }

    /// <summary>切换来源：记住选择并载入该来源的 Key。</summary>
    public async Task SelectSourceAsync(SubtitleSourceInfo? source)
    {
        if (source == null)
        {
            return;
        }

        SelectedSource = source;
        await _token.SetSourceAsync(source.Id).ConfigureAwait(true);
        await LoadSourceAsync(_providers.Get(source.Id)).ConfigureAwait(true);
    }

    private async Task LoadSourceAsync(ISubtitleProvider provider)
    {
        KeyLabel = provider.Info.KeyLabel;
        KeyGuide = provider.Info.KeyGuide;
        TokenInput = await _token.GetKeyAsync(provider.Info.Id).ConfigureAwait(true);
        var effective = await _token.GetEffectiveKeyAsync(provider.Info.Id).ConfigureAwait(true);
        TokenStatus = await _token.DescribeKeyAsync(provider.Info.Id).ConfigureAwait(true);
        if (provider.Info.RequiresKey && string.IsNullOrWhiteSpace(effective))
        {
            StatusMessage = provider.Info.KeyGuide;
        }
    }

    public Task SaveTokenAsync() => ApplyTokenAsync(TokenInput);

    private async Task ApplyTokenAsync(string key)
    {
        var provider = CurrentProvider;
        try
        {
            await _token.SetKeyAsync(provider.Info.Id, key).ConfigureAwait(true);
            TokenStatus = await _token.DescribeKeyAsync(provider.Info.Id).ConfigureAwait(true);
            StatusMessage = string.IsNullOrWhiteSpace(await _token.GetEffectiveKeyAsync(provider.Info.Id).ConfigureAwait(true))
                ? provider.Info.KeyGuide
                : "Key 已保存";
        }
        catch (Exception ex)
        {
            StatusMessage = "保存 Key 失败：" + ex.Message;
        }
    }

    public async Task SearchAsync()
    {
        if (IsBusy)
        {
            return;
        }

        var keyword = Keyword?.Trim() ?? string.Empty;
        if (string.IsNullOrWhiteSpace(keyword))
        {
            StatusMessage = "请输入搜索关键字";
            return;
        }

        _detailMode = false;
        _nextPos = 0;
        Results.Clear();
        CanLoadMore = false;
        await RunAsync(async key =>
        {
            var provider = CurrentProvider;
            var page = await provider.SearchAsync(keyword, 0, key, _cts!.Token).ConfigureAwait(true);
            foreach (var item in page.Items)
            {
                Results.Add(item);
            }

            _nextPos = page.NextPos;
            CanLoadMore = page.HasMore;
            StatusMessage = Results.Count == 0 ? "没有搜索到字幕" : "共 " + Results.Count + " 条结果";
        }).ConfigureAwait(true);
    }

    public async Task LoadMoreAsync()
    {
        if (IsBusy || !CanLoadMore || _detailMode)
        {
            return;
        }

        var keyword = Keyword?.Trim() ?? string.Empty;
        await RunAsync(async key =>
        {
            var provider = CurrentProvider;
            var page = await provider.SearchAsync(keyword, _nextPos, key, _cts!.Token).ConfigureAwait(true);
            foreach (var item in page.Items)
            {
                Results.Add(item);
            }

            _nextPos = page.NextPos;
            CanLoadMore = page.HasMore;
            StatusMessage = "已加载 " + Results.Count + " 条结果";
        }).ConfigureAwait(true);
    }

    /// <summary>点击结果：搜索来源展开 → 选择文件 → 下载 → 触发 SubtitleReady。</summary>
    public async Task OpenAsync(SubtitleSearchItem item)
    {
        if (IsBusy || item == null)
        {
            return;
        }

        if (!string.IsNullOrWhiteSpace(item.Url) && !item.IsRemote)
        {
            // 解压出来的本地文件：直接应用。
            SubtitleReady?.Invoke(this, new SubtitleDownloadResult(item.Url, Array.Empty<string>()));
            return;
        }

        if (item.IsRemote)
        {
            // 远端直链（SubDL / 或 Jimaku 文件列表里的条目）：需要当前来源的 Key 才能带上下载请求头。
            await RunAsync(async key => await DownloadItemAsync(item, key).ConfigureAwait(true)).ConfigureAwait(true);
            return;
        }

        await RunAsync(async key =>
        {
            var provider = CurrentProvider;
            var opened = await provider.OpenAsync(item, key, _cts!.Token).ConfigureAwait(true);
            if (opened.Items.Count == 0)
            {
                // Jimaku 的空文件列表按“没有找到字幕”处理，不当作错误。
                StatusMessage = "没有找到字幕文件";
                return;
            }

            if (opened.Items.Count == 1 && opened.Items[0].IsRemote)
            {
                await DownloadItemAsync(opened.Items[0], key, opened.Notice).ConfigureAwait(true);
                return;
            }

            _detailMode = true;
            Results.Clear();
            foreach (var detail in opened.Items)
            {
                Results.Add(detail);
            }

            CanLoadMore = false;
            StatusMessage = "请选择要使用的字幕文件（" + opened.Items.Count + " 个）";
        }).ConfigureAwait(true);
    }

    private async Task DownloadItemAsync(SubtitleSearchItem item, string? key, string? notice = null)
    {
        StatusMessage = "正在下载 " + item.Name + " ...";
        // Jimaku 的文件链接需要 Authorization（来源自己提供下载请求头）。
        var headers = CurrentProvider.BuildDownloadHeaders(key);
        var result = await _downloader.DownloadAsync(item, _downloadDirectory, headers, _cts!.Token).ConfigureAwait(true);
        // 额度提示（OpenSubtitles remaining<=1）必须留在最终状态里，不能被“正在下载”覆盖。
        StatusMessage = "已下载：" + Path.GetFileName(result.LocalPath) + (string.IsNullOrWhiteSpace(notice) ? string.Empty : " · " + notice);
        SubtitleReady?.Invoke(this, result);
    }

    private async Task RunAsync(Func<string, Task> action)
    {
        // 先取消在途请求，再替换 CTS（旧的在这里释放，避免取消时正被读取而抛 ObjectDisposedException）。
        var previous = _cts;
        _cts = new CancellationTokenSource();
        try
        {
            previous?.Cancel();
            previous?.Dispose();
        }
        catch
        {
            // 取消失败不影响新请求。
        }

        IsBusy = true;
        StatusMessage = "正在请求字幕接口...";
        try
        {
            var provider = CurrentProvider;
            var key = await _token.GetEffectiveKeyAsync(provider.Info.Id).ConfigureAwait(true);
            if (provider.Info.RequiresKey && string.IsNullOrWhiteSpace(key))
            {
                StatusMessage = provider.Info.KeyGuide;
                return;
            }

            await action(key).ConfigureAwait(true);
        }
        catch (OperationCanceledException)
        {
            StatusMessage = "已取消";
        }
        catch (SubtitleSearchException ex)
        {
            StatusMessage = ex.Message;
        }
        catch (Exception ex)
        {
            StatusMessage = "字幕操作失败：" + ex.Message;
        }
        finally
        {
            IsBusy = false;
        }
    }

    /// <summary>仅请求取消，不释放 CTS（运行中的请求仍会读取 Key）。</summary>
    public void Cancel()
    {
        try
        {
            _cts?.Cancel();
        }
        catch
        {
            // 忽略取消异常。
        }
    }
}

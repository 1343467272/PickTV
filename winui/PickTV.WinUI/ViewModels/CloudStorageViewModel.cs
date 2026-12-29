using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using PickTV.Core.Services;
using System;
using System.Collections.ObjectModel;
using System.Linq;
using System.Threading.Tasks;

namespace PickTV.WinUI.ViewModels;

public partial class CloudStorageViewModel : ObservableObject
{
    private readonly CloudStorageService _cloudStorageService;

    [ObservableProperty]
    private ObservableCollection<CloudStorageAccount> _accounts = new();

    [ObservableProperty]
    private CloudStorageAccount? _selectedAccount;

    [ObservableProperty]
    private ObservableCollection<CloudFile> _files = new();

    [ObservableProperty]
    private CloudFile? _selectedFile;

    [ObservableProperty]
    private bool _isLoading;

    [ObservableProperty]
    private string _searchKeyword = string.Empty;

    [ObservableProperty]
    private string _currentPath = string.Empty;

    [ObservableProperty]
    private ObservableCollection<string> _pathHistory = new();

    public CloudStorageViewModel(CloudStorageService cloudStorageService)
    {
        _cloudStorageService = cloudStorageService;
        _cloudStorageService.AccountAdded += OnAccountAdded;
        _cloudStorageService.AccountRemoved += OnAccountRemoved;

        LoadAccounts();
    }

    private void LoadAccounts()
    {
        var accounts = _cloudStorageService.GetAllAccounts();
        Accounts.Clear();
        foreach (var account in accounts)
        {
            Accounts.Add(account);
        }

        if (Accounts.Count > 0 && SelectedAccount == null)
        {
            SelectedAccount = Accounts[0];
        }
    }

    partial void OnSelectedAccountChanged(CloudStorageAccount? value)
    {
        if (value != null)
        {
            _ = LoadFilesAsync();
        }
    }

    [RelayCommand]
    private async Task LoadFilesAsync(string? parentId = null)
    {
        if (SelectedAccount == null)
        {
            return;
        }

        IsLoading = true;
        try
        {
            var files = await _cloudStorageService.GetFilesAsync(SelectedAccount.Type, parentId);
            Files.Clear();
            foreach (var file in files)
            {
                Files.Add(file);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"加载文件列表失败: {ex.Message}");
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private async Task SearchAsync()
    {
        if (SelectedAccount == null || string.IsNullOrWhiteSpace(SearchKeyword))
        {
            await LoadFilesAsync();
            return;
        }

        IsLoading = true;
        try
        {
            var files = await _cloudStorageService.SearchFilesAsync(SelectedAccount.Type, SearchKeyword);
            Files.Clear();
            foreach (var file in files)
            {
                Files.Add(file);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"搜索失败: {ex.Message}");
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private async Task OpenFileAsync(CloudFile file)
    {
        if (file.IsDirectory)
        {
            PathHistory.Add(CurrentPath);
            CurrentPath = file.Name;
            await LoadFilesAsync(file.Id);
        }
        else
        {
            await PlayFileAsync(file);
        }
    }

    [RelayCommand]
    private async Task PlayFileAsync(CloudFile file)
    {
        if (file.IsDirectory)
        {
            return;
        }

        IsLoading = true;
        try
        {
            var playUrl = await _cloudStorageService.GetVideoPlayUrlAsync(file);
            if (!string.IsNullOrEmpty(playUrl))
            {
                // 触发播放事件，由主页面处理
                VideoPlayRequested?.Invoke(this, new VideoPlayRequestedEventArgs
                {
                    Url = playUrl,
                    Title = file.Name
                });
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"播放失败: {ex.Message}");
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private async Task GoBackAsync()
    {
        if (PathHistory.Count > 0)
        {
            var lastPath = PathHistory.Last();
            PathHistory.RemoveAt(PathHistory.Count - 1);
            CurrentPath = lastPath;
            await LoadFilesAsync();
        }
    }

    [RelayCommand]
    private async Task RefreshAsync()
    {
        await LoadFilesAsync();
    }

    [RelayCommand]
    private async Task AddAliDriveAccountAsync(string refreshToken)
    {
        var account = new CloudStorageAccount
        {
            Type = CloudStorageType.AliDrive,
            Name = "阿里云盘",
            Credential = refreshToken
        };

        var success = await _cloudStorageService.AddAccountAsync(account);
        if (success)
        {
            Accounts.Add(account);
            if (SelectedAccount == null)
            {
                SelectedAccount = account;
            }
        }
    }

    [RelayCommand]
    private async Task AddPan115AccountAsync(string cookie)
    {
        var account = new CloudStorageAccount
        {
            Type = CloudStorageType.Pan115,
            Name = "115网盘",
            Credential = cookie
        };

        var success = await _cloudStorageService.AddAccountAsync(account);
        if (success)
        {
            Accounts.Add(account);
            if (SelectedAccount == null)
            {
                SelectedAccount = account;
            }
        }
    }

    [RelayCommand]
    private async Task AddBaiduNetdiskAccountAsync(string accessToken)
    {
        var account = new CloudStorageAccount
        {
            Type = CloudStorageType.BaiduNetdisk,
            Name = "百度网盘",
            Credential = accessToken
        };

        var success = await _cloudStorageService.AddAccountAsync(account);
        if (success)
        {
            Accounts.Add(account);
            if (SelectedAccount == null)
            {
                SelectedAccount = account;
            }
        }
    }

    [RelayCommand]
    private void RemoveAccount(CloudStorageAccount account)
    {
        _cloudStorageService.RemoveAccount(account.Id);
        Accounts.Remove(account);
        if (SelectedAccount == account)
        {
            SelectedAccount = Accounts.FirstOrDefault();
        }
    }

    [RelayCommand]
    private async Task ShowQualitySelectionAsync(CloudFile file)
    {
        if (file.IsDirectory)
        {
            return;
        }

        IsLoading = true;
        try
        {
            var urls = await _cloudStorageService.GetVideoPlayUrlsAsync(file);
            if (urls.Count > 0)
            {
                QualitySelectionRequested?.Invoke(this, new QualitySelectionEventArgs
                {
                    File = file,
                    QualityUrls = urls
                });
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine($"获取清晰度列表失败: {ex.Message}");
        }
        finally
        {
            IsLoading = false;
        }
    }

    private void OnAccountAdded(object? sender, CloudStorageAccount account)
    {
        if (!Accounts.Contains(account))
        {
            Accounts.Add(account);
        }
    }

    private void OnAccountRemoved(object? sender, CloudStorageAccount account)
    {
        Accounts.Remove(account);
    }

    public event EventHandler<VideoPlayRequestedEventArgs>? VideoPlayRequested;
    public event EventHandler<QualitySelectionEventArgs>? QualitySelectionRequested;
}

public class VideoPlayRequestedEventArgs : EventArgs
{
    public string Url { get; set; } = string.Empty;
    public string Title { get; set; } = string.Empty;
}

public class QualitySelectionEventArgs : EventArgs
{
    public CloudFile File { get; set; } = null!;
    public Dictionary<string, string> QualityUrls { get; set; } = new();
}

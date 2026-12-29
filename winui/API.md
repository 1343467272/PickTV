# PickTV API 文档

## 核心服务 API

### IDatabaseService

数据库初始化和基础操作服务。

```csharp
public interface IDatabaseService
{
    Task InitializeDatabaseAsync();
    Task<List<MediaSource>> GetMediaSourcesAsync();
    Task<MediaSource?> GetMediaSourceByIdAsync(int id);
    Task<int> AddMediaSourceAsync(MediaSource source);
    Task UpdateMediaSourceAsync(MediaSource source);
    Task DeleteMediaSourceAsync(int id);
}
```

**使用示例**：
```csharp
// 初始化数据库
await _databaseService.InitializeDatabaseAsync();

// 获取所有媒体源
var sources = await _databaseService.GetMediaSourcesAsync();

// 添加新媒体源
var newSource = new MediaSource
{
    Name = "我的媒体源",
    Type = "IPTV",
    Url = "http://example.com/playlist.m3u8",
    IsEnabled = true
};
await _databaseService.AddMediaSourceAsync(newSource);
```

---

### IMediaService

媒体内容管理服务。

```csharp
public interface IMediaService
{
    Task<List<MediaItem>> GetMediaItemsAsync(int sourceId);
    Task<MediaItem?> GetMediaItemByIdAsync(int id);
    Task<List<MediaItem>> SearchMediaAsync(string keyword);
    Task AddToHistoryAsync(int mediaItemId);
    Task<List<PlaybackHistory>> GetHistoryAsync(int limit = 50);
    Task AddToFavoritesAsync(int mediaItemId);
    Task RemoveFromFavoritesAsync(int mediaItemId);
    Task<bool> IsFavoritedAsync(int mediaItemId);
    Task<List<Favorite>> GetFavoritesAsync();
    Task UpdatePlaybackProgressAsync(int mediaItemId, double progress, double duration);
}
```

**使用示例**：
```csharp
// 搜索媒体
var results = await _mediaService.SearchMediaAsync("电影");

// 添加到收藏
await _mediaService.AddToFavoritesAsync(mediaItemId);

// 记录播放历史
await _mediaService.AddToHistoryAsync(mediaItemId);

// 更新播放进度
await _mediaService.UpdatePlaybackProgressAsync(mediaItemId, 120.5, 3600.0);
```

---

### IDanmakuService

弹幕加载和解析服务。

```csharp
public interface IDanmakuService
{
    Task<List<DanmakuEntry>> LoadDanmakuAsync(string url);
    Task<List<DanmakuEntry>> ParseBilibiliXmlAsync(string xmlContent);
    Task<List<DanmakuEntry>> ParseJsonAsync(string jsonContent);
}
```

**使用示例**：
```csharp
// 从 URL 加载弹幕
var danmakuList = await _danmakuService.LoadDanmakuAsync(
    "https://comment.bilibili.com/12345.xml"
);

// 解析 Bilibili XML 格式
var xmlContent = File.ReadAllText("danmaku.xml");
var danmakuList = await _danmakuService.ParseBilibiliXmlAsync(xmlContent);
```

**弹幕格式**：
```csharp
public class DanmakuEntry
{
    public string Content { get; set; }      // 弹幕内容
    public double Time { get; set; }         // 出现时间（秒）
    public DanmakuType Type { get; set; }    // 类型：滚动/顶部/底部
    public uint Color { get; set; }          // ARGB 颜色
    public int FontSize { get; set; }        // 字号
}

public enum DanmakuType
{
    Scroll = 1,   // 滚动弹幕
    Bottom = 4,   // 底部弹幕
    Top = 5       // 顶部弹幕
}
```

---

### IConfigService

应用配置持久化服务。

```csharp
public interface IConfigService
{
    Task<T?> GetAsync<T>(string key, T? defaultValue = default);
    Task SetAsync<T>(string key, T value);
    Task<bool> ContainsKeyAsync(string key);
    Task RemoveAsync(string key);
    Task ClearAsync();
}
```

**使用示例**：
```csharp
// 保存配置
await _configService.SetAsync("danmaku.opacity", 0.8);
await _configService.SetAsync("danmaku.speed", 1.5);

// 读取配置
var opacity = await _configService.GetAsync("danmaku.opacity", 1.0);
var speed = await _configService.GetAsync("danmaku.speed", 1.0);

// 检查键是否存在
if (await _configService.ContainsKeyAsync("first_run"))
{
    // 配置存在
}
```

---

### IMigrationService

Flutter 数据迁移服务。

```csharp
public interface IMigrationService
{
    Task<bool> HasFlutterDataAsync();
    Task<MigrationResult> MigrateFromFlutterAsync(string flutterDbPath);
    Task<MigrationProgress> GetMigrationProgressAsync();
}
```

**使用示例**：
```csharp
// 检查是否有 Flutter 数据
if (await _migrationService.HasFlutterDataAsync())
{
    // 执行迁移
    var result = await _migrationService.MigrateFromFlutterAsync(
        @"C:\Users\Username\AppData\Roaming\PickTV\app.db"
    );

    if (result.Success)
    {
        Console.WriteLine($"迁移成功：");
        Console.WriteLine($"  媒体源: {result.MediaSourcesMigrated}");
        Console.WriteLine($"  媒体项: {result.MediaItemsMigrated}");
        Console.WriteLine($"  历史记录: {result.HistoryItemsMigrated}");
        Console.WriteLine($"  收藏: {result.FavoritesMigrated}");
    }
}
```

---

## 播放器 API

### MediaPlayerControl

核心播放器控件，集成 LibVLC 和 Win2D 弹幕渲染。

**方法**：
```csharp
public void Play();
public void Pause();
public void Stop();
public void Seek(TimeSpan position);
public void LoadMedia(string url, List<DanmakuEntry>? danmakuList = null);
```

**使用示例**：
```csharp
// XAML
<controls:MediaPlayerControl x:Name="Player"/>

// C#
// 加载媒体
Player.LoadMedia("http://example.com/video.mp4");

// 加载媒体和弹幕
Player.LoadMedia("http://example.com/video.mp4", danmakuList);

// 控制播放
Player.Play();
Player.Pause();
Player.Seek(TimeSpan.FromSeconds(120));
```

---

### DanmakuRenderer

Win2D 弹幕渲染引擎。

```csharp
public class DanmakuRenderer : IDisposable
{
    public void LoadDanmaku(List<DanmakuEntry> danmakuList);
    public void Update(TimeSpan position);
    public void Draw(CanvasDrawingSession session);
    public void Clear();
    
    public bool IsEnabled { get; set; }
    public DanmakuPreferences Preferences { get; set; }
}
```

**使用示例**：
```csharp
// 创建渲染器
var renderer = new DanmakuRenderer(canvasControl);

// 加载弹幕
renderer.LoadDanmaku(danmakuList);

// 更新位置（60 FPS）
renderer.Update(currentPosition);

// 在 Draw 事件中绘制
private void OnCanvasDraw(CanvasControl sender, CanvasDrawEventArgs args)
{
    renderer.Draw(args.DrawingSession);
}

// 配置弹幕偏好
renderer.Preferences = new DanmakuPreferences
{
    Opacity = 0.8f,
    FontSize = 25,
    Speed = 1.0f,
    ShowScrollDanmaku = true,
    ShowTopDanmaku = true,
    ShowBottomDanmaku = true
};
```

---

## 网络服务 API

### IHttpService

HTTP 请求服务。

```csharp
public interface IHttpService
{
    Task<string> GetAsync(string url, Dictionary<string, string>? headers = null);
    Task<byte[]> GetBytesAsync(string url);
    Task<string> PostAsync(string url, string content, Dictionary<string, string>? headers = null);
}
```

**使用示例**：
```csharp
// GET 请求
var html = await _httpService.GetAsync("https://example.com");

// 带自定义头部
var headers = new Dictionary<string, string>
{
    ["User-Agent"] = "PickTV/1.0",
    ["Authorization"] = "Bearer token"
};
var response = await _httpService.GetAsync("https://api.example.com", headers);

// POST 请求
var json = "{\"key\":\"value\"}";
var result = await _httpService.PostAsync("https://api.example.com", json);
```

---

### IWatchPartyService

多人同步观看服务。

```csharp
public interface IWatchPartyService
{
    Task<string> CreateRoomAsync(string roomName, string mediaUrl);
    Task JoinRoomAsync(string roomId);
    Task LeaveRoomAsync();
    Task SyncPlaybackAsync(double position);
    Task SendChatMessageAsync(string message);

    event EventHandler<PlaybackSyncEventArgs>? PlaybackSynced;
    event EventHandler<ChatMessageEventArgs>? ChatMessageReceived;
    event EventHandler<ParticipantEventArgs>? ParticipantJoined;
    event EventHandler<ParticipantEventArgs>? ParticipantLeft;
}
```

**使用示例**：
```csharp
// 创建房间
var roomId = await _watchPartyService.CreateRoomAsync("电影之夜", videoUrl);

// 加入房间
await _watchPartyService.JoinRoomAsync(roomId);

// 订阅事件
_watchPartyService.PlaybackSynced += (sender, e) =>
{
    // 同步播放位置
    Player.Seek(TimeSpan.FromSeconds(e.Position));
};

_watchPartyService.ChatMessageReceived += (sender, e) =>
{
    // 显示聊天消息
    Console.WriteLine($"{e.Username}: {e.Message}");
};

// 同步播放状态
await _watchPartyService.SyncPlaybackAsync(currentPosition);

// 发送消息
await _watchPartyService.SendChatMessageAsync("这个场景太棒了！");
```

---

## MVVM 模式

### 创建 ViewModel

使用 CommunityToolkit.Mvvm：

```csharp
public partial class MyViewModel : ObservableObject
{
    // 属性 - 自动生成 INotifyPropertyChanged
    [ObservableProperty]
    private string _title = "标题";

    [ObservableProperty]
    private bool _isLoading;

    // 命令 - 自动生成 RelayCommand
    [RelayCommand]
    private async Task LoadDataAsync()
    {
        IsLoading = true;
        try
        {
            // 加载数据
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private void OnItemSelected(MediaItem item)
    {
        // 处理项目选择
    }
}
```

### 在页面中使用

```csharp
// XAML
<Page>
    <StackPanel>
        <TextBlock Text="{x:Bind ViewModel.Title, Mode=OneWay}"/>
        <Button Command="{x:Bind ViewModel.LoadDataCommand}" Content="加载"/>
        <ProgressRing IsActive="{x:Bind ViewModel.IsLoading, Mode=OneWay}"/>
    </StackPanel>
</Page>

// C#
public sealed partial class MyPage : Page
{
    public MyViewModel ViewModel { get; }

    public MyPage()
    {
        InitializeComponent();
        ViewModel = App.Current.Services.GetService<MyViewModel>();
        DataContext = ViewModel;
    }
}
```

---

## 依赖注入

### 注册服务

在 `App.xaml.cs` 中：

```csharp
private void ConfigureServices(IServiceCollection services)
{
    // Singleton - 单例，整个应用共享
    services.AddSingleton<IDatabaseService, DatabaseService>();
    
    // Transient - 每次请求创建新实例
    services.AddTransient<HomeViewModel>();
    
    // Scoped - 在作用域内共享（不常用于桌面应用）
}
```

### 使用服务

```csharp
// 从 App 获取服务
var service = App.Current.Services.GetService<IMediaService>();

// 构造函数注入（推荐）
public class MyViewModel
{
    private readonly IMediaService _mediaService;

    public MyViewModel(IMediaService mediaService)
    {
        _mediaService = mediaService;
    }
}
```

---

## 错误处理

### 推荐模式

```csharp
try
{
    await _mediaService.LoadDataAsync();
}
catch (HttpRequestException ex)
{
    // 网络错误
    await ShowErrorDialogAsync($"网络错误：{ex.Message}");
}
catch (Exception ex)
{
    // 其他错误
    System.Diagnostics.Debug.WriteLine($"Error: {ex}");
    await ShowErrorDialogAsync("操作失败，请重试");
}
```

---

## 性能优化建议

### 1. 使用异步操作
```csharp
// ✅ 正确
await Task.Run(() => HeavyComputation());

// ❌ 错误
HeavyComputation(); // 阻塞 UI 线程
```

### 2. 缓存数据
```csharp
private List<MediaItem>? _cachedItems;

public async Task<List<MediaItem>> GetItemsAsync()
{
    if (_cachedItems == null)
    {
        _cachedItems = await LoadFromDatabaseAsync();
    }
    return _cachedItems;
}
```

### 3. 使用虚拟化列表
```xml
<ListView ItemsSource="{x:Bind Items}"
         VirtualizingStackPanel.VirtualizationMode="Recycling"/>
```

---

更新时间：2026-09-10

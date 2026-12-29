# PickTV WinUI 3 开发指南

## 开发环境设置

### 必需软件
1. **Windows 10/11** (版本 1809 或更高)
2. **Visual Studio 2022** (17.8+) 或 **JetBrains Rider** (2023.3+)
   - 工作负载：
     - .NET 桌面开发
     - 通用 Windows 平台开发
3. **.NET 8.0 SDK**
4. **Windows App SDK 1.5**

### 可选工具
- **Git** - 版本控制
- **Windows Terminal** - 现代化终端
- **PowerShell 7+** - 脚本执行

## 项目设置

### 克隆仓库
```bash
git clone https://github.com/yourusername/PickTV.git
cd PickTV/winui
```

### 还原依赖
```bash
dotnet restore PickTV.sln
```

### 构建项目
```bash
# 调试版本
dotnet build PickTV.sln

# 发布版本
dotnet build PickTV.sln -c Release
```

### 运行应用
```bash
cd PickTV.WinUI
dotnet run
```

## 项目架构详解

### 分层架构

```
┌─────────────────────────────────────┐
│        PickTV.WinUI (UI Layer)      │
│  - Views (XAML)                     │
│  - ViewModels (MVVM)                │
│  - Controls (自定义控件)             │
└─────────────────────────────────────┘
            ↓ 依赖
┌─────────────────────────────────────┐
│    PickTV.Player (播放器层)         │
│  - DanmakuRenderer (弹幕渲染)       │
│  - LibVLC 集成                      │
└─────────────────────────────────────┘
            ↓ 依赖
┌─────────────────────────────────────┐
│     PickTV.Core (业务逻辑层)        │
│  - Models (数据模型)                │
│  - Services (业务服务)              │
│  - Database (EF Core)               │
└─────────────────────────────────────┘
            ↓ 依赖
┌─────────────────────────────────────┐
│   PickTV.Network (网络层)           │
│  - HttpService                      │
│  - WebSnifferService                │
│  - WatchPartyService                │
└─────────────────────────────────────┘
```

### 设计模式

#### MVVM (Model-View-ViewModel)
- **Model**: `PickTV.Core/Models/` - 数据模型
- **View**: `PickTV.WinUI/Views/` - XAML 页面
- **ViewModel**: `PickTV.WinUI/ViewModels/` - 视图逻辑

#### 依赖注入
使用 `Microsoft.Extensions.DependencyInjection`：

```csharp
// App.xaml.cs
services.AddSingleton<IMediaService, MediaService>();
services.AddTransient<HomeViewModel>();
```

#### Repository 模式
```csharp
// SourceRepository.cs
public class SourceRepository : ISourceRepository
{
    private readonly AppDbContext _context;
    // Dapper 连接用于性能关键查询
}
```

## 核心组件开发

### 1. 添加新页面

#### Step 1: 创建 ViewModel
```csharp
// ViewModels/MyPageViewModel.cs
public partial class MyPageViewModel : ObservableObject
{
    [ObservableProperty]
    private string _title = "My Page";

    [RelayCommand]
    private async Task LoadDataAsync()
    {
        // 加载数据逻辑
    }
}
```

#### Step 2: 创建 XAML 页面
```xml
<!-- Views/MyPage.xaml -->
<Page x:Class="PickTV.WinUI.Views.MyPage"
      xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
      xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml">
    <TextBlock Text="{x:Bind ViewModel.Title, Mode=OneWay}"/>
</Page>
```

#### Step 3: 代码后台
```csharp
// Views/MyPage.xaml.cs
public sealed partial class MyPage : Page
{
    public MyPageViewModel ViewModel { get; }

    public MyPage()
    {
        InitializeComponent();
        ViewModel = App.Current.Services.GetService<MyPageViewModel>();
        DataContext = ViewModel;
    }
}
```

#### Step 4: 注册服务
```csharp
// App.xaml.cs
services.AddTransient<ViewModels.MyPageViewModel>();
```

#### Step 5: 添加导航
```csharp
// MainWindow.xaml.cs
case "mypage":
    ContentFrame.Navigate(typeof(MyPage));
    break;
```

### 2. 添加新服务

#### 定义接口
```csharp
// PickTV.Core/Services/IMyService.cs
public interface IMyService
{
    Task<string> DoSomethingAsync();
}
```

#### 实现服务
```csharp
// PickTV.Core/Services/MyService.cs
public class MyService : IMyService
{
    private readonly HttpClient _httpClient;

    public MyService(HttpClient httpClient)
    {
        _httpClient = httpClient;
    }

    public async Task<string> DoSomethingAsync()
    {
        // 实现逻辑
        return "Done";
    }
}
```

#### 注册服务
```csharp
// App.xaml.cs
services.AddSingleton<IMyService, MyService>();
```

### 3. 使用 Win2D 绘制自定义图形

```csharp
// 在 CanvasControl 的 Draw 事件中
private void OnCanvasDraw(CanvasControl sender, CanvasDrawEventArgs args)
{
    var session = args.DrawingSession;

    // 绘制矩形
    session.FillRectangle(10, 10, 100, 50, Colors.Blue);

    // 绘制文本
    session.DrawText("Hello Win2D", 10, 70, Colors.White);

    // 绘制图片（需要先加载 CanvasBitmap）
    // session.DrawImage(myBitmap, 10, 100);
}
```

## 数据库操作

### EF Core 添加迁移
```bash
# 添加新迁移
dotnet ef migrations add MigrationName --project PickTV.Core

# 应用迁移
dotnet ef database update --project PickTV.Core
```

### 使用 Dapper 查询
```csharp
using var connection = new SqliteConnection(connectionString);

var results = await connection.QueryAsync<MediaItem>(
    "SELECT * FROM MediaItems WHERE Title LIKE @search",
    new { search = $"%{keyword}%" }
);
```

## 调试技巧

### 1. 使用断点
在 Visual Studio 或 Rider 中设置断点，按 F5 调试运行。

### 2. 输出日志
```csharp
System.Diagnostics.Debug.WriteLine($"Current position: {position}");
```

### 3. Live Visual Tree
在 Visual Studio 中使用 Live Visual Tree 查看运行时 UI 结构。

### 4. XAML Hot Reload
编辑 XAML 文件时自动刷新 UI，无需重启应用。

## 性能优化

### 1. 虚拟化列表
使用 `ItemsRepeater` 或 `ListView` 的虚拟化：
```xml
<ListView ItemsSource="{x:Bind Items}"
         VirtualizingStackPanel.VirtualizationMode="Recycling"/>
```

### 2. 异步操作
所有 I/O 操作使用 async/await：
```csharp
[RelayCommand]
private async Task LoadDataAsync()
{
    await Task.Run(() => /* 耗时操作 */);
}
```

### 3. 缓存文本布局
弹幕渲染中缓存 `CanvasTextLayout`：
```csharp
private readonly Dictionary<string, CanvasTextLayout> _layoutCache = new();
```

### 4. 减少不必要的重绘
只在数据变化时调用 `Invalidate()`：
```csharp
if (_needsRedraw)
{
    _canvasControl.Invalidate();
    _needsRedraw = false;
}
```

## 测试

### 单元测试
```bash
dotnet test
```

### 手动测试清单
- [ ] 视频播放流畅
- [ ] 弹幕渲染无卡顿
- [ ] 页面导航正常
- [ ] 数据保存和加载
- [ ] 搜索功能准确
- [ ] UI 响应迅速

## 常见问题

### Q: Win2D 渲染黑屏
A: 检查 `TargetFramework` 是否设置为 `net8.0-windows10.0.19041.0`

### Q: LibVLC 找不到
A: 确保安装了 `LibVLCSharp.WinUI` 包，并调用 `Core.Initialize()`

### Q: 依赖注入失败
A: 检查服务是否在 `App.xaml.cs` 的 `ConfigureServices` 中注册

### Q: XAML 编译错误
A: 清理解决方案并重新构建：
```bash
dotnet clean
dotnet build
```

## 代码规范

### 命名约定
- **类名**: PascalCase (`MediaService`)
- **方法名**: PascalCase (`LoadDataAsync`)
- **私有字段**: _camelCase (`_httpClient`)
- **属性**: PascalCase (`IsEnabled`)

### 异步方法
所有异步方法以 `Async` 结尾：
```csharp
public async Task LoadDataAsync() { }
```

### 可空引用类型
启用可空引用类型检查：
```csharp
public string? OptionalValue { get; set; }
public string RequiredValue { get; set; } = string.Empty;
```

## 发布打包

### 创建 MSIX 包
```bash
# 在 Visual Studio 中
右键 PickTV.WinUI 项目 -> 发布 -> 创建应用程序包
```

### 侧加载安装
```powershell
Add-AppxPackage -Path PickTV_1.0.0.0_x64.msix
```

## 贡献指南

1. Fork 项目
2. 创建功能分支 (`git checkout -b feature/amazing-feature`)
3. 遵循代码规范
4. 编写清晰的提交信息
5. 推送到分支 (`git push origin feature/amazing-feature`)
6. 创建 Pull Request

## 资源链接

- [WinUI 3 官方文档](https://learn.microsoft.com/windows/apps/winui/)
- [Win2D 文档](https://microsoft.github.io/Win2D/)
- [LibVLCSharp 文档](https://code.videolan.org/videolan/LibVLCSharp)
- [.NET MAUI Community Toolkit](https://learn.microsoft.com/dotnet/communitytoolkit/)

---

更新时间：2026-09-10

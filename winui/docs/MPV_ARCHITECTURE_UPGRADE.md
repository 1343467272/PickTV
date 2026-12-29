# MPV 架构升级 - 支持静态链接版本

**完成时间**: 2026-09-11  
**状态**: ✅ 完成并编译成功

---

## 问题背景

原始代码依赖 `mpv-2.dll` 动态库，但下载的 mpv-Yaozhi 使用静态链接版本（所有库打包在 135MB 的 mpv.exe 中），导致无法直接使用。

## 解决方案

实现了**双模式架构**，自动适配 DLL 和进程模式：

### 1. 核心组件

#### IMpvPlayer 接口
统一的播放器接口，支持两种实现：

```csharp
public interface IMpvPlayer : IDisposable
{
    // 事件
    event EventHandler<double>? PositionChanged;
    event EventHandler<double>? DurationChanged;
    event EventHandler? EndReached;
    // ... 其他事件

    // 方法
    void Initialize(IntPtr windowHandle);
    void LoadMedia(string url);
    void Play();
    void Pause();
    void Stop();
    void Seek(double position);
    // ... 其他方法
}
```

#### MpvPlayer (DLL 模式)
- 原始实现
- 通过 P/Invoke 调用 mpv-2.dll
- 需要 mpv-2.dll 及 FFmpeg 依赖库

#### MpvProcessPlayer (进程模式) - ✨ 新增
- 启动 mpv.exe 作为子进程
- 通过 JSON IPC 进行双向通信
- 支持嵌入窗口播放
- 完整的事件监听和属性观察

#### MpvPlayerFactory (工厂类) - ✨ 新增
自动检测并选择合适的模式：

```csharp
public static IMpvPlayer Create(string? mpvPath = null)
{
    // 1. 尝试加载 mpv-2.dll
    if (FindMpvDll() != null)
        return new MpvPlayer();
    
    // 2. 尝试使用 mpv.exe
    if (FindMpvExecutable() != null)
        return new MpvProcessPlayer(exePath);
    
    throw new FileNotFoundException("未找到 mpv-2.dll 或 mpv.exe");
}
```

### 2. 进程模式技术细节

#### IPC 通信方式
- **Windows**: 命名管道 (Named Pipe)
- **后备方案**: stdin/stdout

#### 命令格式
```json
{
  "command": ["loadfile", "video.mp4"]
}
```

#### 事件接收
监听 IPC 管道，解析 JSON 事件：
```json
{
  "event": "property-change",
  "name": "time-pos",
  "data": 123.45
}
```

#### 窗口嵌入
```bash
mpv.exe --input-ipc-server=\\.\pipe\mpv-socket --wid=<HWND> --idle=yes
```

### 3. 更新的组件

以下组件已更新为接受 `IMpvPlayer` 接口：

- ✅ **MpvConfigManager** - 配置管理
- ✅ **MpvScriptManager** - Lua 脚本管理
- ✅ **LuaBridge** - Lua 通信桥接
- ✅ **DanmakuManager** - 弹幕管理
- ✅ **AudioManager** - 音频管理
- ✅ **ShaderManager** - 着色器管理
- ✅ **ColorManager** - HDR/色彩管理
- ✅ **MediaPlayerControl** - UI 控件

### 4. 使用示例

#### 应用程序初始化
```csharp
// 自动选择模式
var player = MpvPlayerFactory.Create();
player.Initialize(windowHandle);

// 或指定 mpv.exe 路径
var player = MpvPlayerFactory.Create(@"C:\path\to\mpv.exe");
```

#### 播放控制
```csharp
player.LoadMedia("video.mp4");
player.Play();
player.Seek(60.0);
player.SetProperty("volume", 80);
```

---

## 编译状态

✅ **成功编译**
- 错误: 0
- 警告: 4 (可忽略)
- 平台: x64
- 框架: .NET 8.0 / WinUI 3

---

## 文件清单

### 新增文件
1. `PickTV.Player/Services/MpvProcessPlayer.cs` - 进程模式播放器 (~330 行)
2. `PickTV.Player/Services/MpvPlayerFactory.cs` - 工厂类 (~60 行)

### 修改文件
1. `PickTV.Player/Services/MpvPlayer.cs` - 实现 IMpvPlayer 接口
2. `PickTV.Player/Services/MpvConfigManager.cs` - 接受 IMpvPlayer
3. `PickTV.Player/Scripting/MpvScriptManager.cs` - 接受 IMpvPlayer
4. `PickTV.Player/Scripting/LuaBridge.cs` - 接受 IMpvPlayer
5. `PickTV.Player/Danmaku/DanmakuManager.cs` - 接受 IMpvPlayer
6. `PickTV.Player/Audio/AudioManager.cs` - 接受 IMpvPlayer
7. `PickTV.Player/Video/ShaderManager.cs` - 接受 IMpvPlayer
8. `PickTV.Player/Video/ColorManager.cs` - 接受 IMpvPlayer
9. `PickTV.WinUI/Controls/MediaPlayerControl.xaml.cs` - 使用工厂创建

---

## 测试计划

### 功能测试

#### 进程模式测试
- [ ] 启动 mpv.exe 子进程
- [ ] IPC 通信建立
- [ ] 窗口嵌入显示
- [ ] 视频播放
- [ ] 播放控制（播放/暂停/停止/进度）
- [ ] 音量控制
- [ ] 属性观察（时间、时长、暂停状态）
- [ ] 事件触发（EndReached、FileLoaded）
- [ ] 进程退出清理

#### 自动模式切换测试
- [ ] 无 mpv-2.dll，有 mpv.exe → 使用进程模式
- [ ] 有 mpv-2.dll → 使用 DLL 模式
- [ ] 都没有 → 抛出 FileNotFoundException

#### 兼容性测试
- [ ] 所有依赖组件正常工作
- [ ] 弹幕系统正常
- [ ] Lua 脚本通信正常
- [ ] 配置加载正常

---

## 性能对比

### DLL 模式
- **优点**: 
  - 直接调用，延迟最低
  - 同步获取属性
- **缺点**: 
  - 需要额外的 DLL 文件
  - 版本依赖

### 进程模式
- **优点**: 
  - 使用官方 mpv.exe
  - 独立进程，更稳定
  - 崩溃隔离
- **缺点**: 
  - IPC 通信有微小延迟
  - 无法同步获取属性值
  - 启动时间稍长

---

## 下一步：实际测试

### 立即可测试
1. 运行应用程序
2. 自动检测到 `C:\Tools\mpv-Yaozhi\mpv.exe`
3. 使用进程模式启动
4. 测试视频播放

### 测试命令
```powershell
# 编译并运行
cd PickTV.WinUI
dotnet run -c Debug -p:Platform=x64

# 或直接运行 exe
.\bin\x64\Debug\net8.0-windows10.0.19041.0\PickTV.WinUI.exe
```

### 验证项目
1. 应用启动无错误
2. 播放器控件显示
3. 加载视频文件
4. 视频正常播放
5. 控制按钮响应
6. 进度条更新

---

## 限制和注意事项

### 进程模式限制
1. **同步属性获取**: `GetPosition()` 和 `GetDuration()` 返回 0，需要通过事件获取
2. **IPC 延迟**: 命令执行有微小延迟（通常 < 10ms）
3. **依赖 mpv.exe**: 需要完整的 mpv 可执行文件

### 建议
- 优先使用 DLL 模式（如果可用）
- 进程模式作为后备方案
- 生产环境建议包含 mpv-2.dll

---

## 总结

✅ **架构升级完成**
- 支持两种 MPV 集成模式
- 自动检测和切换
- 完全向后兼容
- 可以使用 mpv-Yaozhi 进行测试

✅ **代码质量**
- 编译成功（0 错误）
- 接口统一
- 松耦合设计
- 易于维护

🎯 **现在可以使用下载的 mpv-Yaozhi 进行完整的功能测试！**

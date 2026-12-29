# PickTV 架构文档

## 概览

PickTV 是一个基于 WinUI 3 和 mpv-Yaozhi 的现代化视频播放器，采用模块化架构设计。

## 项目结构

```
PickTV/
├── PickTV.Core/          # 核心数据层
│   ├── Models/           # 数据模型
│   ├── Services/         # 核心服务
│   └── Database/         # 数据库上下文
├── PickTV.Player/        # 播放器模块
│   ├── Services/         # 播放器服务
│   ├── Scripting/        # Lua 脚本系统
│   ├── Danmaku/          # 弹幕系统
│   ├── Audio/            # 音频管理
│   └── Video/            # 视频管理
├── PickTV.Network/       # 网络模块
│   └── Services/         # 网络服务
└── PickTV.WinUI/         # UI 层
    ├── Views/            # 页面视图
    ├── ViewModels/       # 视图模型
    ├── Controls/         # 自定义控件
    └── Services/         # UI 服务
```

## 核心组件

### 1. MPV 播放器封装 (MpvPlayer)

**职责**: 封装 libmpv 的 P/Invoke 接口

**关键特性**:
- 事件驱动架构（非阻塞事件循环）
- 属性观察系统
- 命令执行（同步和异步）
- 资源自动管理

**API 示例**:
```csharp
var player = new MpvPlayer();
player.Initialize(windowHandle);
player.LoadMedia("video.mp4");
player.Play();
player.PositionChanged += (s, pos) => Console.WriteLine($"Position: {pos}");
```

### 2. 配置管理器 (MpvConfigManager)

**职责**: 管理 mpv 配置文件和选项

**功能**:
- 自动创建配置目录结构
- 生成默认配置文件
- Profile 管理（fast/quality/compat）
- 配置重载

**配置目录结构**:
```
%LOCALAPPDATA%/PickTV/portable_config/
├── mpv.conf          # 主配置
├── input.conf        # 快捷键
├── scripts/          # Lua 脚本
├── script-opts/      # 脚本配置
├── shaders/          # GLSL 着色器
├── fonts/            # 字体
└── cache/            # 缓存
```

### 3. Lua 脚本系统

#### MpvScriptManager
**职责**: 管理 Lua 脚本生命周期

**功能**:
- 自动扫描和加载脚本
- 脚本热重载（FileSystemWatcher）
- 脚本状态跟踪
- 错误处理

#### LuaBridge
**职责**: WinUI 与 Lua 脚本双向通信

**通信方式**:
- C# → Lua: 通过 `mpv_command` 发送 `script-message`
- Lua → C#: 通过属性观察接收脚本消息

**API 示例**:
```csharp
// 加载弹幕
luaBridge.LoadDanmaku("danmaku.xml");

// 显示 uosc 菜单
luaBridge.ShowMenu();

// 切换音轨
luaBridge.CycleAudioTrack();
```

### 4. 弹幕系统

#### DanmakuParser
**职责**: 解析多种弹幕格式

**支持格式**:
- Bilibili XML
- Bilibili JSON (新版 API)
- ASS/SSA 字幕

**功能**:
- 格式自动检测
- 弹幕过滤（类型、关键词、用户）
- 弹幕合并

#### AssRenderer
**职责**: 将弹幕转换为 ASS 字幕格式

**特性**:
- 完整的 ASS 样式支持
- 弹幕运动轨迹计算
- 颜色和透明度转换
- 防重叠算法

**支持的 ASS 标签**:
- `\move(x1,y1,x2,y2)` - 移动
- `\pos(x,y)` - 位置
- `\fad(t1,t2)` - 淡入淡出
- `\c&H<color>&` - 颜色
- `\alpha&H<alpha>&` - 透明度

#### DanmakuManager
**职责**: 统一管理弹幕

**功能**:
- 从文件/URL 加载
- 多源合并
- 实时弹幕（WebSocket）
- 弹幕发送
- 导出（XML/JSON/ASS）

### 5. 音视频高级功能

#### AudioManager
**职责**: 音频处理和配置

**功能**:
- 音频直通（Dolby Atmos、DTS:X）
- 音频设备管理
- 音量和延迟控制
- 音轨切换

#### ColorManager
**职责**: HDR 和色彩管理

**功能**:
- HDR10 支持
- Dolby Vision 支持
- 色调映射配置
- 色彩空间转换

**色调映射算法**:
- bt.2390
- hable
- reinhard
- mobius

#### ShaderManager
**职责**: GLSL 着色器管理

**功能**:
- 着色器加载和卸载
- 着色器链管理
- 预设管理（Anime4K）

### 6. 网络功能

#### StreamingProtocolService
**职责**: 流媒体协议支持

**支持协议**:
- HTTP/HTTPS
- HLS (m3u8)
- DASH (mpd)
- RTMP/RTMPS
- RTSP

**功能**:
- 协议自动检测
- M3U8 播放列表解析
- 多码率流选择
- 流选项配置

#### DanmakuSourceService
**职责**: 在线弹幕源

**支持平台**:
- Bilibili
- AcFun
- 自定义服务器

**功能**:
- 弹幕搜索
- 弹幕下载
- 弹幕匹配

#### SubtitleSourceService
**职责**: 在线字幕源

**支持平台**:
- Shooter
- OpenSubtitles
- 字幕库

**功能**:
- 字幕搜索
- 字幕下载
- 视频哈希计算

## 数据流

### 播放流程

```
用户输入 → MediaPlayerControl
    ↓
MpvPlayer.LoadMedia()
    ↓
MPV 事件循环 → 事件触发
    ↓
UI 更新 (DispatcherQueue)
```

### 弹幕流程

```
弹幕文件/URL → DanmakuManager
    ↓
DanmakuParser.Parse()
    ↓
过滤和处理
    ↓
AssRenderer.Render() → ASS 文件
    ↓
MpvPlayer.AddSubtitle()
```

### 脚本通信流程

```
C# → LuaBridge.SendMessage()
    ↓
MpvPlayer.Command("script-message", ...)
    ↓
Lua 脚本处理
    ↓
设置属性 "user-data/..."
    ↓
MpvPlayer 属性观察 → LuaBridge.OnPropertyChanged()
    ↓
处理响应
```

## 设计模式

### 1. 事件驱动
MPV 使用事件循环处理所有状态变化，避免轮询。

### 2. 依赖注入
使用 `Microsoft.Extensions.DependencyInjection` 管理服务生命周期。

### 3. MVVM
UI 层使用 CommunityToolkit.Mvvm 实现 MVVM 模式。

### 4. 策略模式
DanmakuParser 使用策略模式支持多种格式。

### 5. 观察者模式
事件系统实现观察者模式。

## 性能考虑

### 1. 异步操作
所有 I/O 操作使用 async/await。

### 2. 内存管理
- IDisposable 实现资源清理
- 弱引用避免内存泄漏
- 及时释放非托管资源

### 3. 缓存策略
- 配置文件缓存
- 弹幕数据缓存
- 播放列表缓存

### 4. 并发控制
- 使用 SemaphoreSlim 控制并发
- CancellationToken 支持取消

## 安全考虑

### 1. 输入验证
- URL 验证
- 文件路径验证
- 配置值验证

### 2. 异常处理
- 分层异常处理
- 错误日志记录
- 用户友好的错误消息

### 3. 资源限制
- 弹幕数量限制
- 播放列表大小限制
- 缓存大小限制

## 扩展点

### 1. 自定义 Lua 脚本
将脚本放到 `scripts/` 目录即可自动加载。

### 2. 自定义着色器
将 GLSL 文件放到 `shaders/` 目录。

### 3. 自定义弹幕源
实现 `IDanmakuSource` 接口。

### 4. 自定义字幕源
实现 `ISubtitleSource` 接口。

## 测试策略

### 单元测试
- 核心逻辑单元测试
- Mock 外部依赖

### 集成测试
- 播放器集成测试
- 数据库集成测试

### UI 测试
- WinUI 自动化测试
- 手动功能测试

## 未来改进

1. **插件系统**: 支持第三方插件
2. **云同步**: 播放历史和收藏云同步
3. **AI 功能**: 字幕翻译、内容推荐
4. **多平台**: Linux、macOS 支持
5. **性能优化**: GPU 加速弹幕渲染

## 参考资料

- [mpv 手册](https://mpv.io/manual/)
- [mpv-Yaozhi](https://github.com/Yaozhil/mpv-Yaozhi)
- [WinUI 3 文档](https://learn.microsoft.com/windows/apps/winui/)
- [ASS 字幕格式](http://www.tcax.org/docs/ass-specs.htm)

# PickTV - WinUI 3 视频播放器

基于 WinUI 3 和 MPV 播放器的现代化视频播放应用。

## 🚀 快速开始

### 1. 系统要求

- Windows 10 版本 1809 (Build 17763) 或更高版本
- Windows 11 推荐
- .NET 8.0 SDK
- Visual Studio 2022 或 Visual Studio Code

### 2. 克隆项目

```bash
git clone https://github.com/your-repo/PickTV.git
cd PickTV/winui
```

### 3. 安装 MPV 播放器库

**重要：** 应用程序需要 MPV 库文件才能播放视频。请按照以下步骤操作：

#### 方式 A: 自动安装（推荐）

1. 打开 PowerShell
2. 导航到项目目录
3. 运行下载脚本：

```powershell
cd PickTV.WinUI
.\download-mpv.ps1
```

#### 方式 B: 手动安装

1. 访问 [mpv-Yaozhi Releases](https://github.com/Yaozhil/mpv-Yaozhi/releases/latest)
2. 下载最新的完整包（约 150-200 MB）
3. 解压下载的文件
4. 复制以下 DLL 文件到项目输出目录：
   ```
   PickTV.WinUI\bin\x64\Debug\net8.0-windows10.0.19041.0\
   ```

   必需文件：
   - `mpv-2.dll`
   - `avcodec-*.dll`
   - `avformat-*.dll`
   - `avutil-*.dll`
   - `swscale-*.dll`
   - `swresample-*.dll`

详细说明请参考：[MPV_YAOZHI_SETUP.md](MPV_YAOZHI_SETUP.md)（mpv-Yaozhi 已内置，无需手动安装）

### 4. 编译和运行

```bash
cd PickTV.WinUI
dotnet build -c Debug -p:Platform=x64
dotnet run -c Debug -p:Platform=x64
```

或者在 Visual Studio 中打开 `PickTV.sln` 并按 F5 运行。

### 5. 验证安装

启动应用程序后：
1. 点击左侧导航栏底部的"调试"按钮
2. 检查 MPV 库状态
3. 如果显示"✓ MPV 库加载成功"，则安装正确

## 📋 功能特性

### 已实现
- ✅ 现代化的 WinUI 3 界面
- ✅ MPV 播放器集成
- ✅ 播放控制（播放/暂停、进度条、音量）
- ✅ 数据库支持（SQLite + EF Core）
- ✅ 系统诊断工具

### 开发中
- 🚧 弹幕支持
- 🚧 在线视频播放
- 🚧 媒体源管理
- 🚧 播放历史和收藏

### 计划中
- 📅 字幕支持
- 📅 下载管理
- 📅 多音轨切换
- 📅 播放列表

## 🏗️ 项目结构

```
PickTV.WinUI/          # WinUI 3 应用程序
├── Views/             # 页面视图
├── ViewModels/        # 视图模型
├── Controls/          # 自定义控件
└── Services/          # 服务层

PickTV.Core/           # 核心功能
├── Models/            # 数据模型
├── Services/          # 业务逻辑
└── Database/          # 数据库上下文

PickTV.Player/         # 播放器模块
└── Services/          # MPV 播放器封装

PickTV.Network/        # 网络模块
└── Services/          # HTTP 服务
```

## 🔧 技术栈

- **UI 框架**: WinUI 3 (Windows App SDK 1.8)
- **架构模式**: MVVM
- **MVVM 框架**: CommunityToolkit.Mvvm
- **数据库**: SQLite + Entity Framework Core 8.0
- **播放器**: mpv（进程模式，内置 mpv-Yaozhi 运行库）
- **语言**: C# 12 / .NET 8

## 📖 文档

- [Windows 构建指南](BUILD_GUIDE_WINDOWS.md) - 完整构建、发布与打包步骤
- [MPV 内置说明](MPV_YAOZHI_SETUP.md) - mpv-Yaozhi 已随项目内置；只需升级内置版本时才需要动手
- [MPV 集成方案](MPV_INTEGRATION.md) - MPV 播放器集成技术细节
- [Node 源协议](NODE_SOURCE_PROTOCOL.md) - CatVod Node 点播源启动与验证
- [架构说明](docs/ARCHITECTURE.md) - 分层与模块职责
- [安装说明](docs/INSTALL.md) - 面向使用者的安装与首次启动

## 🐛 故障排除

### MPV 库未找到

**症状**: 启动时提示 "找不到 mpv-2.dll"

**解决方案**:
1. 确认 MPV 库文件已复制到输出目录
2. 检查文件是否为 64-bit (x64) 版本
3. 使用应用程序内的"调试"页面进行诊断

### 应用程序无法启动

**解决方案**:
1. 检查日志文件：`%LOCALAPPDATA%\PickTV\crash.log`
2. 确认已安装 .NET 8.0 运行时
3. 确认 Windows 版本符合要求

### 视频无法播放

**解决方案**:
1. 检查播放器日志：`%LOCALAPPDATA%\PickTV\player.log`
2. 确认视频文件格式受支持
3. 尝试使用测试视频文件

## 🤝 贡献

欢迎提交 Issue 和 Pull Request！

## 📄 许可证

本项目采用 MIT 许可证。详见 [LICENSE](LICENSE) 文件。

## 🙏 致谢

- [mpv-player/mpv](https://github.com/mpv-player/mpv) - 强大的媒体播放器
- [Yaozhil/mpv-Yaozhi](https://github.com/Yaozhil/mpv-Yaozhi) - MPV Windows 整合包
- [Microsoft/WinUI](https://github.com/microsoft/microsoft-ui-xaml) - WinUI 3 框架

## 📞 支持

如有问题或建议，请：
1. 查看[文档](#文档)
2. 搜索现有的 [Issues](https://github.com/your-repo/PickTV/issues)
3. 创建新的 Issue

---

**注意**: 本项目仍在积极开发中，部分功能可能尚未完全实现。

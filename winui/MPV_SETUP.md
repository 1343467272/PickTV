# MPV 播放器集成说明

> ⚠️ **历史文档**（libmpv / `mpv-2.dll` 方案，已废弃）。当前实现是 **mpv-Yaozhi 内置 + `mpv.exe` 进程模式**，
> 请看 [MPV_YAOZHI_SETUP.md](MPV_YAOZHI_SETUP.md)。本文提到的 `download-mpv-yaozhi.ps1` 与 `MPV_INSTALL.md` 已删除。

## 概述

PickTV 已从 LibVLCSharp 迁移到 MPV 播放器。MPV 是一个功能强大的开源媒体播放器，支持多种视频格式和流媒体协议。

## 所需文件

需要从 [mpv.io](https://mpv.io/installation/) 或 [shinchiro builds](https://sourceforge.net/projects/mpv-player-windows/files/) 下载 MPV Windows 构建版本。

### 必需的 DLL 文件：

1. **mpv-2.dll** - MPV 播放器核心库
2. **libmpv.dll** (可选，取决于构建版本)

### 可选但推荐的文件：

- **d3dcompiler_*.dll** - Direct3D 着色器编译器
- **avcodec-*.dll** - FFmpeg 视频解码器
- **avformat-*.dll** - FFmpeg 容器格式支持
- **avutil-*.dll** - FFmpeg 工具库
- **swscale-*.dll** - FFmpeg 图像缩放库
- **swresample-*.dll** - FFmpeg 音频重采样库

## 安装步骤

### 方法 1: 手动下载

1. 访问 https://sourceforge.net/projects/mpv-player-windows/files/
2. 下载最新的 64-bit 构建版本（例如：mpv-x86_64-*.7z）
3. 解压下载的文件
4. 复制以下文件到项目输出目录：
   ```
   PickTV.WinUI/bin/x64/Debug/net8.0-windows10.0.19041.0/
   ```

### 方法 2: 使用 PowerShell 脚本（推荐）

创建一个 PowerShell 脚本自动下载和配置 MPV：

```powershell
# download-mpv.ps1
$mpvVersion = "20240929"  # 更新为最新版本
$mpvUrl = "https://sourceforge.net/projects/mpv-player-windows/files/64bit/mpv-x86_64-$mpvVersion.7z"
$outputDir = ".\bin\x64\Debug\net8.0-windows10.0.19041.0"

# 下载并解压 MPV
# ... (脚本内容)
```

## 项目配置

已在 `PickTV.Player/Services/MpvPlayer.cs` 中实现了 MPV 的 P/Invoke 接口。

### 关键接口：

```csharp
[DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
private static extern IntPtr mpv_create();

[DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
private static extern int mpv_initialize(IntPtr ctx);
```

## 验证安装

运行应用程序并检查：

1. 应用程序启动时不应出现 DLL 加载错误
2. 在崩溃日志中检查 MPV 初始化错误：
   ```
   %LOCALAPPDATA%\PickTV\crash.log
   ```

## 故障排除

### 问题：找不到 mpv-2.dll

**解决方案：**
- 确保 `mpv-2.dll` 在应用程序的输出目录中
- 检查 DLL 架构是否为 64-bit（x64）
- 验证所有依赖的 DLL 也已复制

### 问题：MPV 初始化失败

**解决方案：**
- 检查是否缺少 FFmpeg 相关的 DLL
- 确认 Visual C++ Redistributable 已安装
- 查看详细错误信息在崩溃日志中

## 替代方案：mpv-Yaozhi

如果标准 MPV 集成遇到问题，可以考虑使用 mpv-Yaozhi 项目：
- GitHub: https://github.com/Yaozhil/mpv-Yaozhi
- 这是一个针对 WinUI 3 优化的 MPV 封装

## 下一步

1. 下载并配置 MPV 库文件
2. 测试视频播放功能
3. 实现 SwapChainPanel 与 MPV 的渲染集成
4. 添加弹幕系统支持

## 参考资料

- MPV 官方文档: https://mpv.io/manual/master/
- MPV C API: https://github.com/mpv-player/mpv/blob/master/libmpv/client.h
- WinUI 3 与原生库集成: https://learn.microsoft.com/en-us/windows/apps/develop/

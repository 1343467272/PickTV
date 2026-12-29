# PickTV 安装指南

## 系统要求

- **操作系统**: Windows 10 (64-bit, 版本 1903 或更高) 或 Windows 11
- **.NET Runtime**: .NET 8.0 Desktop Runtime
- **硬件要求**:
  - CPU: Intel Core i5 或 AMD Ryzen 5 或更高
  - 内存: 4 GB RAM（8 GB 推荐）
  - GPU: 支持 DirectX 11 的显卡
  - 硬盘: 500 MB 可用空间
- **显示**: 1280x720 或更高分辨率

## 安装步骤

### 1. 安装 .NET 8.0 Runtime

PickTV 需要 .NET 8.0 Desktop Runtime。

**检查是否已安装**:
```powershell
dotnet --list-runtimes
```

如果看到 `Microsoft.WindowsDesktop.App 8.0.x`，则已安装。

**下载安装**:
1. 访问 https://dotnet.microsoft.com/download/dotnet/8.0
2. 下载 ".NET Desktop Runtime 8.0.x" (x64)
3. 运行安装程序

### 2. 下载 PickTV

**方法 1 - 从 GitHub Releases 下载**:
1. 访问 https://github.com/your-repo/PickTV/releases
2. 下载最新版本的 `PickTV-Windows-x64.zip`
3. 解压到任意目录（如 `C:\Program Files\PickTV`）

**方法 2 - 从源码编译**:
```bash
git clone https://github.com/your-repo/PickTV.git
cd PickTV/winui
dotnet build PickTV.WinUI/PickTV.WinUI.csproj -c Release -p:Platform=x64
```

### 3. 下载 MPV 库文件

mpv-Yaozhi 已随项目内置（`winui/third_party/mpv-Yaozhi`），安装包/发布目录里自带 mpv.exe 与 portable_config，
  不需要单独安装 mpv 或 mpv-2.dll。

只有在升级内置版本（或从 git 克隆后缺少内置目录）时才需要重新生成:
```powershell
cd winui
.\vendor-mpv-yaozhi.ps1
```

如果脚本执行失败，可能需要允许 PowerShell 脚本执行：
```powershell
Set-ExecutionPolicy -Scope CurrentUser -ExecutionPolicy RemoteSigned
```

**方法 2 - 手动下载**:
1. 访问 https://github.com/Yaozhil/mpv-Yaozhi/releases
2. 下载最新版本的完整包（如 `mpv-yaozhi-0.41.0-win64.7z`）
3. 解压后，复制以下文件到 PickTV 安装目录：
   ```
   mpv-2.dll
   avcodec-*.dll
   avformat-*.dll
   avutil-*.dll
   swscale-*.dll
   swresample-*.dll
   ```

### 4. 首次运行

1. 双击 `PickTV.WinUI.exe`
2. 首次运行会自动创建配置文件夹：
   ```
   %LOCALAPPDATA%\PickTV\
   ```
3. 应用将打开主界面

## 可选：安装 Lua 脚本

mpv-Yaozhi 包含强大的 Lua 脚本，可增强功能。

**安装 uosc（推荐）**:
1. 从 mpv-Yaozhi 包中复制 `portable_config/scripts/uosc/` 文件夹
2. 粘贴到 `%LOCALAPPDATA%\PickTV\portable_config\scripts\`
3. 重启 PickTV

**其他推荐脚本**:
- `autoload.lua` - 自动加载同目录视频
- `stats.lua` - 显示播放统计信息
- `skip-intro.lua` - 自动跳过片头片尾

## 可选：安装着色器

**Anime4K（动画优化）**:
1. 下载 Anime4K 着色器：https://github.com/bloc97/Anime4K/releases
2. 解压并复制 `.glsl` 文件到：
   ```
   %LOCALAPPDATA%\PickTV\portable_config\shaders\
   ```
3. 在设置中启用 Anime4K

## 验证安装

### 测试视频播放
1. 打开 PickTV
2. 点击"测试"标签
3. 点击"测试在线流媒体"
4. 如果能正常播放，说明安装成功

### 检查 MPV 库状态
1. 打开 PickTV
2. 导航到"调试"页面
3. 查看"MPV 库状态"
4. 应显示为"已加载"

## 故障排除

### 问题：应用无法启动
**可能原因**:
1. .NET Runtime 未安装或版本不对
2. mpv-2.dll 缺失

**解决方法**:
1. 运行 `dotnet --list-runtimes` 确认 .NET 8.0 已安装
2. 检查应用目录下是否有 `mpv-2.dll`
3. 查看 `%LOCALAPPDATA%\PickTV\crash.log`

### 问题：提示"无法加载 DLL 'mpv-2.dll'"
**原因**: mpv-2.dll 或其依赖缺失

**解决方法**:
1. 确认 mpv-2.dll 在应用目录
2. 检查是否缺少 FFmpeg DLL（avcodec、avformat 等）
3. 安装 Visual C++ Redistributable 2015-2022

### 问题：视频播放黑屏
**可能原因**:
1. 硬件解码问题
2. 视频格式不支持
3. GPU 驱动过旧

**解决方法**:
1. 在设置中禁用硬件解码
2. 更新显卡驱动
3. 尝试不同的视频文件

### 问题：弹幕不显示
**可能原因**:
1. 弹幕功能未启用
2. 弹幕文件格式错误
3. 弹幕时间不匹配

**解决方法**:
1. 按 `D` 键确保弹幕已开启
2. 检查弹幕文件格式（支持 XML、JSON、ASS）
3. 调整弹幕时间偏移

## 卸载

### 完全卸载
1. 删除安装目录
2. 删除配置文件夹：
   ```
   %LOCALAPPDATA%\PickTV\
   ```
3. （可选）卸载 .NET 8.0 Runtime

### 保留配置卸载
仅删除安装目录，保留 `%LOCALAPPDATA%\PickTV\` 用于将来重新安装。

## 更新

### 自动更新
目前不支持自动更新。

### 手动更新
1. 下载新版本
2. 解压到新目录或覆盖旧版本
3. 重新下载 mpv-2.dll（如果 mpv 版本有更新）
4. 配置文件会自动迁移

## 高级配置

### 便携模式
将 `portable_config` 文件夹放在应用目录下，即启用便携模式。配置将保存在应用目录而非 `%LOCALAPPDATA%`。

### 自定义配置位置
通过命令行参数指定：
```
PickTV.WinUI.exe --config-dir="D:\MyConfig"
```

## 获取帮助

- **文档**: [在线文档](https://github.com/your-repo/PickTV/wiki)
- **问题反馈**: [GitHub Issues](https://github.com/your-repo/PickTV/issues)
- **讨论**: [GitHub Discussions](https://github.com/your-repo/PickTV/discussions)

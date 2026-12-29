# PickTV Windows 环境完整构建指南

本指南提供在 Windows 环境下编译、集成和测试 PickTV 的完整步骤。

---

## 🚀 快速开始

### 方法 1: 使用批处理脚本（推荐）

1. 打开命令提示符（CMD）
2. 导航到项目目录
3. 运行脚本：

```cmd
cd C:\path\to\PickTV\winui
build-and-integrate.bat
```

脚本将自动完成：
- ✓ 环境检查
- ✓ 清理旧文件
- ✓ 恢复 NuGet 包
- ✓ 编译项目
- ✓ 下载 MPV 库
- ✓ 验证安装

### 方法 2: 使用 PowerShell 脚本

```powershell
cd C:\path\to\PickTV\winui
.\test-integration.ps1
```

**可选参数**:
- `-SkipBuild` - 跳过编译
- `-SkipDownload` - 跳过下载
- `-SkipTests` - 跳过测试
- `-NoProxy` - 不使用代理

示例：
```powershell
.\test-integration.ps1 -ProxyUrl "http://192.168.0.3:7890"
```

---

## 📋 手动构建步骤

### 前置要求

1. **安装 .NET 8.0 SDK**
   - 下载: https://dotnet.microsoft.com/download/dotnet/8.0
   - 验证: `dotnet --version`

2. **安装 Windows App SDK 1.8**
   - 通过 Visual Studio Installer 安装
   - 或下载独立安装包

3. **可选: Visual Studio 2022**
   - 社区版免费
   - 包含 MSBuild 和完整工具链

### 步骤 1: 清理项目

```cmd
cd C:\path\to\PickTV\winui

rd /s /q PickTV.WinUI\bin
rd /s /q PickTV.WinUI\obj
rd /s /q PickTV.Core\bin
rd /s /q PickTV.Core\obj
rd /s /q PickTV.Player\bin
rd /s /q PickTV.Player\obj
rd /s /q PickTV.Network\bin
rd /s /q PickTV.Network\obj
```

### 步骤 2: 恢复 NuGet 包

```cmd
dotnet restore PickTV.sln
```

### 步骤 3: 编译项目

**使用 dotnet CLI**:
```cmd
dotnet build PickTV.sln -c Debug
```

**使用 MSBuild**:
```cmd
msbuild PickTV.sln /p:Configuration=Debug /p:Platform=x64 /m
```

### 步骤 4: MPV（已内置，通常跳过）

mpv-Yaozhi 已内置在 `winui\third_party\mpv-Yaozhi`，构建时自动复制，无需下载。

**仅升级内置版本时**:
```powershell
.\vendor-mpv-yaozhi.ps1
```

**手动下载**:
1. 访问: https://github.com/Yaozhil/mpv-Yaozhi/releases/latest
2. 下载: `mpv-Yaozhi-x86_64.7z`
3. 解压文件
4. 复制 DLL 到: `PickTV.WinUI\bin\Debug\net8.0-windows10.0.19041.0\x64\`

**需要的 DLL 文件**:
- mpv-2.dll
- avcodec-61.dll
- avdevice-61.dll
- avfilter-10.dll
- avformat-61.dll
- avutil-59.dll
- swresample-5.dll
- swscale-8.dll

### 步骤 5: 运行应用

```cmd
cd PickTV.WinUI\bin\Debug\net8.0-windows10.0.19041.0\x64
PickTV.WinUI.exe
```

---

## 🔍 故障排除

### 编译错误

#### 错误: "找不到 SDK"
```
解决方案:
1. 安装 Windows 11 SDK (10.0.22621.0+)
2. 在 Visual Studio Installer 中安装
```

#### 错误: "NuGet 包恢复失败"
```
解决方案:
1. 清理 NuGet 缓存: dotnet nuget locals all --clear
2. 重新恢复: dotnet restore
3. 检查网络连接
```

#### 错误: "无法加载 Windows App SDK"
```
解决方案:
1. 安装 Windows App SDK 1.8 运行时
2. 下载: https://aka.ms/windowsappsdk/1.8/latest/windowsappruntimeinstall-x64.exe
3. 运行安装程序
```

### 运行时错误

#### 错误: "找不到 mpv-2.dll"
```
解决方案:
1. 确认输出目录里有 mpv.exe 与 portable_config（构建时会自动复制）
2. 若内置目录缺失，运行: .\vendor-mpv-yaozhi.ps1 然后重新构建
3. 详见 MPV_YAOZHI_SETUP.md
```

#### 错误: "无法初始化 MPV"
```
解决方案:
1. 检查 FFmpeg DLL 是否齐全
2. 查看调试页面的 MPV 库状态
3. 查看日志: %LOCALAPPDATA%\PickTV\crash.log
```

#### 错误: "窗口渲染失败"
```
解决方案:
1. 确保显卡支持 Direct3D 11
2. 更新显卡驱动
3. 检查 Windows 更新
```

---

## 📊 验证清单

编译完成后，验证以下文件存在：

### 关键文件
- [ ] `PickTV.WinUI.exe`
- [ ] `PickTV.Core.dll`
- [ ] `PickTV.Player.dll`
- [ ] `PickTV.Network.dll`

### MPV 库文件
- [ ] `mpv-2.dll`
- [ ] `avcodec-61.dll`
- [ ] `avformat-61.dll`
- [ ] `avutil-59.dll`
- [ ] `swscale-8.dll`

### 配置文件（首次运行后生成）
- [ ] `%LOCALAPPDATA%\PickTV\portable_config\mpv.conf`
- [ ] `%LOCALAPPDATA%\PickTV\portable_config\input.conf`

---

## 🧪 测试步骤

### 1. 基础功能测试

1. 启动应用
2. 导航到"调试"页面
3. 检查 MPV 库状态
4. 查看系统信息

### 2. 视频播放测试

1. 导航到"测试播放器"页面
2. 加载测试视频
3. 验证播放控制
4. 测试进度拖动

### 3. 弹幕功能测试

1. 准备弹幕文件（XML/JSON）
2. 加载弹幕
3. 验证弹幕显示
4. 测试弹幕控制

### 4. 配置测试

1. 修改 `mpv.conf`
2. 重启应用
3. 验证配置生效

---

## 📝 开发环境设置

### Visual Studio 2022 配置

1. 安装组件：
   - .NET 桌面开发
   - 通用 Windows 平台开发
   - Windows 11 SDK

2. 扩展（可选）：
   - ReSharper
   - CodeMaid
   - XAML Styler

### VS Code 配置

1. 安装扩展：
   - C# Dev Kit
   - XAML
   - PowerShell

2. 配置 tasks.json：
```json
{
    "version": "2.0.0",
    "tasks": [
        {
            "label": "build",
            "command": "dotnet",
            "type": "process",
            "args": [
                "build",
                "${workspaceFolder}/PickTV.sln",
                "-c",
                "Debug"
            ]
        }
    ]
}
```

---

## 🚀 持续集成

### GitHub Actions 配置（待添加）

```yaml
name: Build PickTV

on: [push, pull_request]

jobs:
  build:
    runs-on: windows-latest
    
    steps:
    - uses: actions/checkout@v3
    
    - name: Setup .NET
      uses: actions/setup-dotnet@v3
      with:
        dotnet-version: 8.0.x
    
    - name: Restore dependencies
      run: dotnet restore
    
    - name: Build
      run: dotnet build --no-restore -c Release
    
    - name: Test
      run: dotnet test --no-build --verbosity normal
```

---

## 📦 打包发布

### 创建发布版本

```cmd
dotnet publish PickTV.WinUI\PickTV.WinUI.csproj ^
  -c Release ^
  -r win-x64 ^
  --self-contained true ^
  -p:PublishSingleFile=true ^
  -p:IncludeNativeLibrariesForSelfExtract=true
```

### 创建安装包（使用 Inno Setup）

先发布到自包含目录，再用 Inno Setup 6 生成安装包：

```powershell
dotnet publish PickTV.WinUI\PickTV.WinUI.csproj -c Release -p:Platform=x64 ^
  -r win-x64 --self-contained true -o publish\winui
iscc winui\packaging\PickTV-WinUI.iss /DMyAppVersion=5.5.27
```

安装包输出到 `Release/winui/PickTV-5.5.27-winui-x64-setup.exe`。

---

## 📞 获取帮助

### 文档
- [README.md](README.md) - 项目说明
- [MPV_YAOZHI_SETUP.md](MPV_YAOZHI_SETUP.md) - MPV 内置与升级
- [MPV_INTEGRATION.md](MPV_INTEGRATION.md) - MPV 集成技术细节
- [NODE_SOURCE_PROTOCOL.md](NODE_SOURCE_PROTOCOL.md) - CatVod Node 源协议
- [docs/INSTALL.md](docs/INSTALL.md) - 安装说明

### 日志位置
- 应用崩溃: `%LOCALAPPDATA%\PickTV\crash.log`
- 播放器日志: `%LOCALAPPDATA%\PickTV\player.log`
- MPV 日志: `%LOCALAPPDATA%\PickTV\portable_config\files\mpv.log`

### 问题反馈
- GitHub Issues: (项目地址)
- 调试信息: 运行应用 → 调试页面 → 复制系统信息

---

**适用版本**: PickTV WinUI 5.5.27

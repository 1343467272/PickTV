# PickTV MPV 播放器集成方案

> ⚠️ **历史文档**（libmpv / `mpv-2.dll` 方案，已废弃）。当前实现是 **mpv-Yaozhi 内置 + `mpv.exe` 进程模式**，
> 请看 [MPV_YAOZHI_SETUP.md](MPV_YAOZHI_SETUP.md)。本文提到的 `download-mpv-yaozhi.ps1` 与 `MPV_INSTALL.md` 已删除。

## 基于 mpv-Yaozhi 的集成策略

根据 mpv-Yaozhi 项目分析，我们需要以下组件：

### 1. 所需文件

从 mpv-Yaozhi Release 包中提取：
- `mpv-2.dll` 或 `libmpv-2.dll` - MPV 核心库
- FFmpeg 相关 DLL（avcodec, avformat, avutil 等）
- 其他依赖库

### 2. 集成步骤

#### 步骤 1: 下载 mpv-Yaozhi
```bash
# 访问 https://github.com/Yaozhil/mpv-Yaozhi/releases/latest
# 下载最新的完整包（约 150-200 MB）
```

#### 步骤 2: 提取必需的 DLL 文件
从解压后的 mpv-Yaozhi 目录复制以下文件到 PickTV 输出目录：

```
PickTV.WinUI/bin/x64/Debug/net8.0-windows10.0.19041.0/
├── mpv-2.dll          # MPV 主库
├── avcodec-*.dll      # FFmpeg 解码器
├── avformat-*.dll     # 格式支持
├── avutil-*.dll       # 工具库
├── swscale-*.dll      # 图像缩放
├── swresample-*.dll   # 音频重采样
└── 其他依赖 DLL
```

#### 步骤 3: 更新 MpvPlayer.cs 的 DLL 导入

当前代码中使用的是 `mpv-2.dll`，这与 mpv-Yaozhi 的命名一致。

### 3. 实现 MPV 渲染到 WinUI SwapChainPanel

需要实现以下功能：

1. **获取 SwapChainPanel 的 HWND**
2. **设置 MPV 的渲染目标**
3. **处理 MPV 的渲染回调**

#### 更新 MpvPlayer.cs 添加渲染支持

```csharp
// 添加渲染相关的 P/Invoke
[DllImport("mpv-2.dll", CallingConvention = CallingConvention.Cdecl)]
private static extern int mpv_set_option_string(IntPtr ctx, string name, string data);

// 设置渲染窗口
public void SetRenderWindow(IntPtr hwnd)
{
    // 使用 D3D11 渲染
    mpv_set_option_string(_mpvHandle, "vo", "gpu-next");
    mpv_set_option_string(_mpvHandle, "gpu-api", "d3d11");
    mpv_set_option_string(_mpvHandle, "hwdec", "auto");
    
    // 设置窗口句柄
    var hwndStr = hwnd.ToString();
    mpv_set_option_string(_mpvHandle, "wid", hwndStr);
}
```

#### 更新 MediaPlayerControl.xaml.cs

```csharp
private void InitializePlayer()
{
    try
    {
        _mpvPlayer = new MpvPlayer();

        // 获取 SwapChainPanel 的窗口句柄
        var panelNative = WinRT.Interop.WindowNative.GetWindowHandle(SwapChainPanel);
        _mpvPlayer.SetRenderWindow(panelNative);

        // ... 其余初始化代码
    }
    catch (Exception ex)
    {
        ShowError($"播放器初始化失败: {ex.Message}");
    }
}
```

### 4. 配置文件（可选）

mpv-Yaozhi 使用配置文件来优化播放体验。可以创建一个简化版本：

```ini
# mpv.conf
# 硬件解码
hwdec=auto-safe
# GPU 渲染
vo=gpu-next
gpu-api=d3d11
# 音频输出
ao=wasapi
# 缓存
cache=yes
demuxer-max-bytes=500M
```

### 5. 下载脚本

创建一个 PowerShell 脚本自动下载和配置：

```powershell
# setup-mpv.ps1
$releaseUrl = "https://api.github.com/repos/Yaozhil/mpv-Yaozhi/releases/latest"
$outputDir = ".\bin\x64\Debug\net8.0-windows10.0.19041.0"

# 设置代理
$proxy = "http://192.168.0.3:7890"
[System.Net.WebRequest]::DefaultWebProxy = New-Object System.Net.WebProxy($proxy)

# 获取最新版本信息
$release = Invoke-RestMethod -Uri $releaseUrl -Proxy $proxy

# 下载完整包
$asset = $release.assets | Where-Object { $_.name -like "*完整包*.7z" } | Select-Object -First 1
$downloadUrl = $asset.browser_download_url

Write-Host "下载 mpv-Yaozhi..."
Invoke-WebRequest -Uri $downloadUrl -OutFile "mpv-yaozhi.7z" -Proxy $proxy

# 解压并复制必需文件
# ...
```

## 下一步行动

1. **手动下载 mpv-Yaozhi**（推荐）
   - 访问 https://github.com/Yaozhil/mpv-Yaozhi/releases/latest
   - 下载完整包
   - 手动提取 DLL 文件到输出目录

2. **更新代码以支持窗口渲染**
   - 修改 MpvPlayer.cs 添加 SetRenderWindow 方法
   - 修改 MediaPlayerControl.xaml.cs 初始化渲染窗口

3. **测试播放功能**
   - 使用本地视频文件测试
   - 验证视频渲染是否正常

## 注意事项

- mpv-Yaozhi 完整包较大（150-200 MB），只需提取核心 DLL 文件
- 确保所有 DLL 都是 x64 架构
- 如果缺少 Visual C++ Runtime，需要安装对应版本
- SwapChainPanel 在 WinUI 3 中可能需要特殊处理才能获取 HWND

## 参考链接

- mpv-Yaozhi: https://github.com/Yaozhil/mpv-Yaozhi
- mpv 文档: https://mpv.io/manual/master/
- libmpv 客户端 API: https://github.com/mpv-player/mpv/blob/master/libmpv/client.h

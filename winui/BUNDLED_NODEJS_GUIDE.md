# 内置 Node.js 集成指南

> ⚠️ **已过时（2026-09 起）**：本文档描述的 `Assets/nodejs/runtime-server.js` 方案已被移除。
> CatVod Node 点播源现在由 `NodeSourceManager` 直接以 `HOST/PORT/NODE_PATH/NODE_ENV` 启动商店脚本本身，
> 协议与验证方式见 [NODE_SOURCE_PROTOCOL.md](./NODE_SOURCE_PROTOCOL.md)。内置 `node.exe` 的部分仍然有效。

## 方案：内置 Node.js 可执行文件

### 1. 下载 Node.js 便携版

从官网下载 Node.js Windows Binary (node.exe):
https://nodejs.org/dist/v20.11.0/win-x64/node.exe

或使用 LTS 版本：
https://nodejs.org/dist/latest-v20.x/win-x64/node.exe

### 2. 文件结构

```
PickTV.WinUI/
  Assets/
    nodejs/
      node.exe          (约 30MB)
      runtime-server.js (运行时服务器脚本)
```

### 3. 配置项目文件

在 `PickTV.WinUI.csproj` 中添加：

```xml
<ItemGroup>
  <Content Include="Assets\nodejs\node.exe">
    <CopyToOutputDirectory>PreserveNewest</CopyToOutputDirectory>
  </Content>
  <Content Include="Assets\nodejs\runtime-server.js">
    <CopyToOutputDirectory>PreserveNewest</CopyToOutputDirectory>
  </Content>
</ItemGroup>
```

### 4. 更新 NodeRuntimeService

修改 `FindNodeExecutable()` 方法，优先使用内置版本：

```csharp
private string? FindNodeExecutable()
{
    // 1. 优先使用内置的 Node.js
    var bundledNode = Path.Combine(AppContext.BaseDirectory, "Assets", "nodejs", "node.exe");
    if (File.Exists(bundledNode))
    {
        return bundledNode;
    }

    // 2. 降级到系统安装的 Node.js
    var candidates = new[]
    {
        "node",
        "node.exe",
        @"C:\Program Files\nodejs\node.exe",
        @"C:\Program Files (x86)\nodejs\node.exe"
    };

    foreach (var candidate in candidates)
    {
        try
        {
            var process = Process.Start(new ProcessStartInfo
            {
                FileName = candidate,
                Arguments = "--version",
                CreateNoWindow = true,
                UseShellExecute = false,
                RedirectStandardOutput = true
            });

            if (process != null)
            {
                process.WaitForExit(1000);
                if (process.ExitCode == 0)
                    return candidate;
            }
        }
        catch
        {
            continue;
        }
    }

    return null;
}
```

### 5. 更新脚本路径

修改 `CreateRuntimeScriptAsync()` 方法：

```csharp
private async Task<string> CreateRuntimeScriptAsync()
{
    // 优先使用内置脚本
    var bundledScript = Path.Combine(AppContext.BaseDirectory, "Assets", "nodejs", "runtime-server.js");
    if (File.Exists(bundledScript))
    {
        return bundledScript;
    }

    // 降级到临时目录
    var tempDir = Path.Combine(Path.GetTempPath(), "PickTV", "nodejs");
    Directory.CreateDirectory(tempDir);

    var scriptPath = Path.Combine(tempDir, "runtime-server.js");
    await File.WriteAllTextAsync(scriptPath, scriptContent);

    return scriptPath;
}
```

## 优势

1. **即开即用** - 无需用户安装 Node.js
2. **版本一致** - 确保所有用户使用相同的 Node.js 版本
3. **体积可控** - node.exe 约 30MB
4. **降级支持** - 如果内置版本损坏，自动使用系统版本

## 部署大小

- 应用程序基础: ~50MB
- Node.js (node.exe): ~30MB
- MPV 播放器: ~130MB
- **总计**: ~210MB

## 下载脚本

创建 `download-nodejs.ps1`:

```powershell
$NodeVersion = "v20.11.0"
$Url = "https://nodejs.org/dist/$NodeVersion/win-x64/node.exe"
$OutputPath = "PickTV.WinUI/Assets/nodejs/node.exe"

Write-Host "Downloading Node.js $NodeVersion..."
New-Item -ItemType Directory -Force -Path (Split-Path $OutputPath)
Invoke-WebRequest -Uri $Url -OutFile $OutputPath
Write-Host "Downloaded to $OutputPath"
```

运行：
```bash
powershell -ExecutionPolicy Bypass -File download-nodejs.ps1
```

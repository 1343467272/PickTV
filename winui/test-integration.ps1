#!/usr/bin/env pwsh
# PickTV MPV-Yaozhi 完整测试脚本
# 编译、下载、测试一站式完成

param(
    [string]$ProxyUrl = "http://192.168.0.3:7890",
    [switch]$SkipBuild,
    [switch]$SkipDownload,
    [switch]$SkipTests,
    [switch]$NoProxy
)

$ErrorActionPreference = "Stop"

# 颜色输出
function Write-ColorOutput {
    param(
        [string]$Message,
        [string]$Color = "White"
    )
    Write-Host $Message -ForegroundColor $Color
}

function Write-Step {
    param([string]$Message)
    Write-Host ""
    Write-ColorOutput "=== $Message ===" "Cyan"
    Write-Host ""
}

function Write-Success {
    param([string]$Message)
    Write-ColorOutput "✓ $Message" "Green"
}

function Write-Warning {
    param([string]$Message)
    Write-ColorOutput "⚠ $Message" "Yellow"
}

function Write-Error {
    param([string]$Message)
    Write-ColorOutput "✗ $Message" "Red"
}

# 设置路径
$projectRoot = $PSScriptRoot
$solutionFile = Join-Path $projectRoot "PickTV.sln"
$outputDir = Join-Path $projectRoot "PickTV.WinUI\bin\Debug\net8.0-windows10.0.19041.0\x64"
$configDir = Join-Path $env:LOCALAPPDATA "PickTV\portable_config"

Write-ColorOutput @"

========================================
  PickTV MPV-Yaozhi 完整测试脚本
========================================

"@ "Cyan"

# 检查环境
Write-Step "检查环境"

# 检查 .NET SDK
if (-not (Get-Command dotnet -ErrorAction SilentlyContinue)) {
    Write-Error ".NET SDK 未安装"
    Write-Host "请从以下地址下载: https://dotnet.microsoft.com/download"
    exit 1
}

$dotnetVersion = dotnet --version
Write-Success ".NET SDK 已安装: $dotnetVersion"

# 检查 Windows SDK
try {
    $windowsSdkPath = Get-ItemProperty "HKLM:\SOFTWARE\WOW6432Node\Microsoft\Microsoft SDKs\Windows\v10.0" -ErrorAction Stop
    Write-Success "Windows SDK 已安装"
} catch {
    Write-Warning "未检测到 Windows SDK，可能影响编译"
}

# 设置代理
if (-not $NoProxy) {
    Write-Host "设置代理: $ProxyUrl"
    $env:HTTP_PROXY = $ProxyUrl
    $env:HTTPS_PROXY = $ProxyUrl
}

# 步骤 1: 清理
Write-Step "清理旧文件"

$dirsToClean = @(
    "PickTV.WinUI\bin",
    "PickTV.WinUI\obj",
    "PickTV.Core\bin",
    "PickTV.Core\obj",
    "PickTV.Player\bin",
    "PickTV.Player\obj",
    "PickTV.Network\bin",
    "PickTV.Network\obj"
)

foreach ($dir in $dirsToClean) {
    $fullPath = Join-Path $projectRoot $dir
    if (Test-Path $fullPath) {
        Write-Host "清理: $dir"
        Remove-Item $fullPath -Recurse -Force -ErrorAction SilentlyContinue
    }
}

Write-Success "清理完成"

# 步骤 2: 恢复 NuGet 包
if (-not $SkipBuild) {
    Write-Step "恢复 NuGet 包"

    try {
        dotnet restore $solutionFile --verbosity minimal
        Write-Success "NuGet 包恢复完成"
    } catch {
        Write-Error "NuGet 包恢复失败: $_"
        exit 1
    }
}

# 步骤 3: 编译项目
if (-not $SkipBuild) {
    Write-Step "编译项目"

    Write-Host "编译配置: Debug"
    Write-Host "目标平台: x64"
    Write-Host ""

    try {
        # 尝试使用 msbuild
        $msbuild = Get-Command msbuild -ErrorAction SilentlyContinue

        if ($msbuild) {
            Write-Host "使用 MSBuild 编译..."
            msbuild $solutionFile /p:Configuration=Debug /p:Platform=x64 /m /v:minimal /nologo
        } else {
            Write-Host "使用 dotnet build 编译..."
            dotnet build $solutionFile -c Debug --no-restore -v minimal
        }

        if ($LASTEXITCODE -ne 0) {
            throw "编译返回错误代码: $LASTEXITCODE"
        }

        Write-Host ""
        Write-Success "编译成功"

    } catch {
        Write-Host ""
        Write-Error "编译失败: $_"
        Write-Host ""
        Write-Host "可能的原因:"
        Write-Host "  1. 代码存在语法错误"
        Write-Host "  2. 缺少必要的 SDK 或工具"
        Write-Host "  3. NuGet 包不完整"
        Write-Host ""
        exit 1
    }
}

# 步骤 4: 内置（vendor）MPV-Yaozhi
# 构建时由 PickTV.WinUI.csproj 的 CopyMpvFiles 目标从 winui	hird_partympv-Yaozhi 复制到输出目录，
# 正常情况这一步只会做校验；只有内置目录缺失时才需要先跑 vendor-mpv-yaozhi.ps1。
if (-not $SkipDownload) {
    Write-Step "检查内置 mpv-Yaozhi"

    $mpvExe = Join-Path $outputDir "mpv.exe"

    if (Test-Path $mpvExe) {
        Write-Success "mpv.exe 已在输出目录"
    } else {
        $vendorScript = Join-Path $projectRoot "vendor-mpv-yaozhi.ps1"
        if (Test-Path $vendorScript) {
            try {
                & $vendorScript
                Write-Warning "已内置 mpv-Yaozhi，请重新构建后再次运行本脚本以校验输出目录"
            } catch {
                Write-Warning "内置失败: $_"
                Write-Host ""
                Write-Host "请手动处理:"
                Write-Host "  1. 下载 mpv-Yaozhi 完整包: https://github.com/Yaozhil/mpv-Yaozhi/releases/latest"
                Write-Host "  2. 解压到 %USERPROFILE%\Downloads\Compressed\mpv-Yaozhi"
                Write-Host "  3. 运行: .\vendor-mpv-yaozhi.ps1 后重新构建"
                Write-Host ""
            }
        } else {
            Write-Warning "内置脚本不存在: $vendorScript"
        }
    }
}

# 步骤 5: 验证文件
Write-Step "验证安装"

$requiredFiles = @{
    "PickTV.WinUI.exe" = $true
    "PickTV.Core.dll" = $true
    "PickTV.Player.dll" = $true
    "PickTV.Network.dll" = $true
    "mpv-2.dll" = $false
}

$allCriticalFilesExist = $true

foreach ($file in $requiredFiles.Keys) {
    $filePath = Join-Path $outputDir $file
    $isCritical = $requiredFiles[$file]

    if (Test-Path $filePath) {
        $fileInfo = Get-Item $filePath
        $sizeKB = [math]::Round($fileInfo.Length / 1KB, 2)
        Write-Success "$file ($sizeKB KB)"
    } else {
        if ($isCritical) {
            Write-Error "$file 缺失（关键文件）"
            $allCriticalFilesExist = $false
        } else {
            Write-Warning "$file 缺失（可选）"
        }
    }
}

# 检查配置目录
if (Test-Path $configDir) {
    Write-Success "配置目录已创建: $configDir"
} else {
    Write-Host "○ 配置目录将在首次运行时创建"
}

Write-Host ""

# 步骤 6: 运行测试
if (-not $SkipTests -and $allCriticalFilesExist) {
    Write-Step "运行基础测试"

    # 测试 1: 检查 MPV 库
    $mpvTest = Join-Path $outputDir "mpv-2.dll"
    if (Test-Path $mpvTest) {
        Write-Host "测试 MPV 库加载..."
        try {
            $assembly = [System.Reflection.Assembly]::LoadFile($mpvTest)
            Write-Success "MPV 库可以加载"
        } catch {
            Write-Warning "MPV 库加载测试失败: $_"
        }
    }

    # 测试 2: 检查依赖
    Write-Host ""
    Write-Host "检查程序集依赖..."
    $exePath = Join-Path $outputDir "PickTV.WinUI.exe"

    try {
        $assembly = [System.Reflection.Assembly]::LoadFrom($exePath)
        Write-Success "主程序集加载成功"

        $deps = $assembly.GetReferencedAssemblies()
        Write-Host "  引用的程序集: $($deps.Count) 个"
    } catch {
        Write-Warning "程序集加载测试失败: $_"
    }
}

# 最终报告
Write-Host ""
Write-ColorOutput "========================================" "Cyan"

if ($allCriticalFilesExist) {
    Write-ColorOutput "  集成完成！" "Green"
    Write-ColorOutput "========================================" "Cyan"
    Write-Host ""

    Write-Host "文件位置:"
    Write-Host "  应用程序: $outputDir"
    Write-Host "  配置文件: $configDir"
    Write-Host ""

    Write-Host "下一步:"
    Write-Host "  1. 运行应用: $outputDir\PickTV.WinUI.exe"
    Write-Host "  2. 导航到调试页面验证 MPV 库状态"
    Write-Host "  3. 测试视频播放功能"
    Write-Host ""

    # 询问是否启动
    $start = Read-Host "是否现在启动应用？ (Y/N)"
    if ($start -eq "Y" -or $start -eq "y") {
        Write-Host ""
        Write-Host "启动应用..."
        Start-Process (Join-Path $outputDir "PickTV.WinUI.exe")
    }

} else {
    Write-ColorOutput "  集成未完成" "Red"
    Write-ColorOutput "========================================" "Cyan"
    Write-Host ""
    Write-Host "请检查上述错误信息"
}

Write-Host ""
Write-Host "文档参考:"
Write-Host "  - MPV_YAOZHI_SETUP.md (安装指南)"
Write-Host "  - MPV_REFACTOR_SUMMARY.md (功能文档)"
Write-Host "  - ACCEPTANCE_CHECKLIST.md (验收清单)"
Write-Host ""

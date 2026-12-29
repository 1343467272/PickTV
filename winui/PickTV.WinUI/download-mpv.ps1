# Download MPV libraries from mpv.io
# 使用代理: http://192.168.0.3:7890

param(
    [string]$ProxyUrl = "http://192.168.0.3:7890",
    [string]$OutputDir = ".\bin\x64\Debug\net8.0-windows10.0.19041.0"
)

Write-Host "MPV 库文件下载脚本" -ForegroundColor Green
Write-Host "===================" -ForegroundColor Green
Write-Host ""

# 设置代理
$proxyObj = New-Object System.Net.WebProxy($ProxyUrl)
[System.Net.WebRequest]::DefaultWebProxy = $proxyObj
$env:HTTP_PROXY = $ProxyUrl
$env:HTTPS_PROXY = $ProxyUrl

Write-Host "使用代理: $ProxyUrl" -ForegroundColor Yellow

# MPV 下载链接（shinchiro builds）
$mpvUrl = "https://sourceforge.net/projects/mpv-player-windows/files/64bit/mpv-x86_64-20240929.7z/download"
$tempFile = Join-Path $env:TEMP "mpv-temp.7z"
$extractDir = Join-Path $env:TEMP "mpv-extract"

try {
    Write-Host ""
    Write-Host "步骤 1/4: 下载 MPV 库文件..." -ForegroundColor Cyan
    Write-Host "下载地址: $mpvUrl"
    Write-Host "临时文件: $tempFile"

    # 使用 curl 下载（Windows 10+ 自带）
    $curlArgs = @(
        "-L",
        "-x", $ProxyUrl,
        "-o", $tempFile,
        "--progress-bar",
        $mpvUrl
    )

    & curl.exe @curlArgs

    if (-not (Test-Path $tempFile)) {
        throw "下载失败，文件不存在: $tempFile"
    }

    Write-Host "✓ 下载完成" -ForegroundColor Green
    Write-Host ""

    Write-Host "步骤 2/4: 解压文件..." -ForegroundColor Cyan

    # 检查是否有 7z.exe
    $7zipPath = "C:\Program Files\7-Zip\7z.exe"
    if (-not (Test-Path $7zipPath)) {
        Write-Host "警告: 未找到 7-Zip，尝试使用 PowerShell 解压..." -ForegroundColor Yellow

        # 尝试使用 Expand-Archive（可能不支持 .7z）
        Write-Host "请手动解压 $tempFile 到 $extractDir" -ForegroundColor Red
        Write-Host "然后将 mpv-2.dll 和相关 DLL 复制到: $OutputDir" -ForegroundColor Red
        exit 1
    }

    # 创建解压目录
    if (Test-Path $extractDir) {
        Remove-Item -Path $extractDir -Recurse -Force
    }
    New-Item -ItemType Directory -Path $extractDir | Out-Null

    # 使用 7-Zip 解压
    & $7zipPath x $tempFile "-o$extractDir" -y | Out-Null

    Write-Host "✓ 解压完成" -ForegroundColor Green
    Write-Host ""

    Write-Host "步骤 3/4: 复制必需的 DLL 文件..." -ForegroundColor Cyan

    # 查找 mpv-2.dll
    $mpvDlls = Get-ChildItem -Path $extractDir -Filter "*.dll" -Recurse

    if ($mpvDlls.Count -eq 0) {
        throw "未找到 DLL 文件"
    }

    # 确保输出目录存在
    if (-not (Test-Path $OutputDir)) {
        New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
    }

    # 复制所有 DLL
    $copiedCount = 0
    foreach ($dll in $mpvDlls) {
        $destPath = Join-Path $OutputDir $dll.Name
        Copy-Item -Path $dll.FullName -Destination $destPath -Force
        Write-Host "  复制: $($dll.Name)" -ForegroundColor Gray
        $copiedCount++
    }

    Write-Host "✓ 已复制 $copiedCount 个 DLL 文件" -ForegroundColor Green
    Write-Host ""

    Write-Host "步骤 4/4: 清理临时文件..." -ForegroundColor Cyan

    # 清理临时文件
    if (Test-Path $tempFile) {
        Remove-Item -Path $tempFile -Force
    }
    if (Test-Path $extractDir) {
        Remove-Item -Path $extractDir -Recurse -Force
    }

    Write-Host "✓ 清理完成" -ForegroundColor Green
    Write-Host ""
    Write-Host "========================================" -ForegroundColor Green
    Write-Host "MPV 库文件安装成功！" -ForegroundColor Green
    Write-Host "输出目录: $OutputDir" -ForegroundColor Green
    Write-Host "========================================" -ForegroundColor Green

} catch {
    Write-Host ""
    Write-Host "错误: $_" -ForegroundColor Red
    Write-Host ""
    Write-Host "请尝试以下替代方案：" -ForegroundColor Yellow
    Write-Host "1. 手动访问: https://github.com/Yaozhil/mpv-Yaozhi/releases/latest"
    Write-Host "2. 下载完整包并解压"
    Write-Host "3. 将 mpv-2.dll 和相关 DLL 复制到: $OutputDir"
    Write-Host ""
    exit 1
}

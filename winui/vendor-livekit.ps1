# 下载 LiveKit 官方 JS SDK（UMD 构建）到 WinUI 资源目录，供一起看的 WebView2 桥使用。
# 用法（在 winui 目录）：powershell -NoProfile -ExecutionPolicy Bypass -File .\vendor-livekit.ps1
# 需要网络；如需代理可先设置 $env:HTTPS_PROXY。
param(
    [string]$Version = "2",
    [string]$OutputPath = "$PSScriptRoot\PickTV.WinUI\Assets\WatchParty\livekit-client.umd.min.js"
)

$ErrorActionPreference = "Stop"
$url = "https://cdn.jsdelivr.net/npm/livekit-client@$Version/dist/livekit-client.umd.min.js"
$dir = Split-Path -Parent $OutputPath
New-Item -ItemType Directory -Force -Path $dir | Out-Null

Write-Host "下载 $url"
Invoke-WebRequest -Uri $url -OutFile $OutputPath -UseBasicParsing
$size = (Get-Item $OutputPath).Length
Write-Host "✅ 已写入 $OutputPath ($size 字节)"

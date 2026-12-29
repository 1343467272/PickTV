<#
.SYNOPSIS
    构建 PickTV 局域网转码服务（Go）与 Windows 托盘程序（C#），并把两者放到同一个目录。

.DESCRIPTION
    默认输出到 transcode-tray\bin\Release\net10.0-windows\win-x64\publish\：
      PickTV.TranscodeTray.exe   托盘程序（启动/停止服务）
      transcode-server.exe       转码服务本体
      shaders\Anime4K\glsl\...   若仓库内存在 mpv-Yaozhi 的 Anime4K 着色器，则一并复制

    -SelfContained 会额外打包 .NET 运行时（约 70MB），目标机器无需安装 .NET 桌面运行时。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File transcode-tray\build.ps1
    powershell -ExecutionPolicy Bypass -File transcode-tray\build.ps1 -SelfContained
#>
[CmdletBinding()]
param(
    [switch]$SelfContained,
    [string]$OutputDir
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot          # 仓库根目录
$trayDir = $PSScriptRoot
$outDir = if ($OutputDir) { $OutputDir } else { Join-Path $trayDir 'bin\Release\net10.0-windows\win-x64\publish' }
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

Write-Host "== 构建 transcode-server.exe ==" -ForegroundColor Cyan
$go = Get-Command go -ErrorAction SilentlyContinue
if ($go) {
    Push-Location (Join-Path $root 'transcode-server')
    try {
        $env:GOOS = 'windows'; $env:GOARCH = 'amd64'; $env:CGO_ENABLED = '0'
        go build -trimpath -ldflags '-s -w' -o (Join-Path $outDir 'transcode-server.exe') .
        if ($LASTEXITCODE -ne 0) { throw "go build 失败（退出码 $LASTEXITCODE）" }
    } finally {
        Remove-Item Env:GOOS, Env:GOARCH, Env:CGO_ENABLED -ErrorAction SilentlyContinue
        Pop-Location
    }
} else {
    Write-Warning '未找到 go 命令，跳过服务端构建；请自行把 transcode-server.exe 放到输出目录。'
}

Write-Host "== 发布托盘程序 ==" -ForegroundColor Cyan
Push-Location $trayDir
try {
    $publishArgs = @('publish', 'PickTV.TranscodeTray.csproj', '-c', 'Release', '-r', 'win-x64',
                     '--self-contained', ($SelfContained.IsPresent.ToString().ToLower()),
                     '-p:PublishSingleFile=true', '-o', $outDir)
    dotnet @publishArgs
    if ($LASTEXITCODE -ne 0) { throw "dotnet publish 失败（退出码 $LASTEXITCODE）" }
} finally {
    Pop-Location
}

# Anime4K 着色器是 anime4k 档位的运行依赖，仓库里存在就顺手复制过去。
$shaderSource = Join-Path $root 'winui\third_party\mpv-Yaozhi\portable_config\shaders\Anime4K\glsl'
if (Test-Path $shaderSource) {
    $shaderTarget = Join-Path $outDir 'shaders\Anime4K\glsl'
    Write-Host "== 复制 Anime4K 着色器 ==" -ForegroundColor Cyan
    New-Item -ItemType Directory -Force -Path $shaderTarget | Out-Null
    Copy-Item (Join-Path $shaderSource '*') $shaderTarget -Recurse -Force
} else {
    Write-Warning "未找到 Anime4K 着色器（$shaderSource）；anime4k 档位需要在托盘设置里手动指定目录。"
}

Write-Host ''
Write-Host "输出目录：$outDir" -ForegroundColor Green
Get-ChildItem $outDir -Filter *.exe | Select-Object Name, Length | Format-Table -AutoSize
Write-Host '双击 PickTV.TranscodeTray.exe 即可，服务地址见托盘菜单“复制服务地址”。' -ForegroundColor Green

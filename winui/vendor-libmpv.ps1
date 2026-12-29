# libmpv（可选播放内核）下载脚本
#
# 从 zhongfly/mpv-winbuild 的 GitHub Releases 下载带 Lua 的 libmpv dev 构建，
# 解压出 libmpv-2.dll 放到 winui\third_party\libmpv（该 DLL 不进 git）。
# 构建/发布时 winui\integrate-mpv.ps1 会把它复制到应用目录。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File .\winui\vendor-libmpv.ps1
#   powershell -ExecutionPolicy Bypass -File .\winui\vendor-libmpv.ps1 -Proxy http://192.168.0.4:7890
#   powershell -ExecutionPolicy Bypass -File .\winui\vendor-libmpv.ps1 -Tag 2026-10-04-c152964208
#
# 说明：
#   - 默认选 *带 Lua* 的 libmpv；LGPL 变体（mpv-dev-lgpl-x86_64-*.7z）优先，其次普通 dev 构建。
#   - 优选非 v3 资产（兼容不支持 AVX2 的旧 CPU）。
#   - 需要 7z.exe（7-Zip）在 PATH 中。

param(
    [string]$Proxy = 'http://192.168.0.4:7890',
    [string]$Tag = '',
    [string]$Destination = (Join-Path $PSScriptRoot 'third_party\libmpv'),
    [switch]$NoProxy
)

$ErrorActionPreference = 'Stop'

function Invoke-Download([string]$Url, [string]$OutFile) {
    $curlArgs = @('-sL', '--max-time', '1800', '-o', $OutFile, $Url)
    if (-not $NoProxy -and -not [string]::IsNullOrWhiteSpace($Proxy)) {
        $curlArgs = @('-sL', '--proxy', $Proxy, '--max-time', '1800', '-o', $OutFile, $Url)
    }
    Write-Host ("  下载: " + $Url) -ForegroundColor DarkGray
    & curl.exe @curlArgs
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $OutFile)) {
        throw "下载失败: $Url"
    }
}

$repo = 'zhongfly/mpv-winbuild'
if ([string]::IsNullOrWhiteSpace($Tag)) {
    Write-Host '查询最新 release…' -ForegroundColor Green
    $apiArgs = @('-s', '--max-time', '60')
    if (-not $NoProxy -and -not [string]::IsNullOrWhiteSpace($Proxy)) { $apiArgs += @('--proxy', $Proxy) }
    $apiArgs += "https://api.github.com/repos/$repo/releases/latest"
    $json = & curl.exe @apiArgs | ConvertFrom-Json
    $Tag = $json.tag_name
}
if ([string]::IsNullOrWhiteSpace($Tag)) { throw '无法获取 release tag，请用 -Tag 指定。' }
Write-Host ("release: " + $Tag) -ForegroundColor Green

# 用 API 列出 release 资产并选带 Lua 的 libmpv dev 包。
$apiArgs = @('-s', '--max-time', '60')
if (-not $NoProxy -and -not [string]::IsNullOrWhiteSpace($Proxy)) { $apiArgs += @('--proxy', $Proxy) }
$apiArgs += "https://api.github.com/repos/$repo/releases/tags/$Tag"
$release = & curl.exe @apiArgs | ConvertFrom-Json
$candidate = $release.assets |
    Where-Object { $_.name -like 'mpv-dev-*x86_64*.7z' -and $_.name -notlike '*-v3-*' -and $_.name -notlike '*debug*' } |
    Sort-Object @{ Expression = { if ($_.name -like '*lgpl*') { 0 } else { 1 } } }, name |
    Select-Object -First 1
if ($null -eq $candidate) { throw "release $Tag 里没有找到 x86_64 的 mpv-dev .7z。" }

Write-Host ("资产: " + $candidate.name) -ForegroundColor Green
New-Item -ItemType Directory -Path $Destination -Force | Out-Null

$archive = Join-Path $Destination $candidate.name
Invoke-Download $candidate.browser_download_url $archive

if (-not (Get-Command 7z -ErrorAction SilentlyContinue) -and -not (Get-Command 7za -ErrorAction SilentlyContinue)) {
    throw '未找到 7z.exe，请先安装 7-Zip 并把其目录加入 PATH。'
}

Write-Host '解压 libmpv-2.dll…' -ForegroundColor Green
& 7z x -y $archive 'libmpv-2.dll' "-o$Destination" | Out-Null
Remove-Item $archive -Force -ErrorAction SilentlyContinue

$dll = Join-Path $Destination 'libmpv-2.dll'
if (-not (Test-Path $dll)) { throw '解压后未找到 libmpv-2.dll。' }

$sizeMb = [math]::Round((Get-Item $dll).Length / 1MB, 1)
Write-Host '' 
Write-Host ("✅ libmpv 就绪: " + $dll + " (" + $sizeMb + " MB)") -ForegroundColor Green
Write-Host '   构建时 integrate-mpv.ps1 会把它复制到应用目录；设置里关闭「优先使用 mpv.exe 进程模式」即切到 libmpv。' -ForegroundColor Yellow

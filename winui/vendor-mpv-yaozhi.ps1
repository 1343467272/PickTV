# 把本机下载的 mpv-Yaozhi 完整包“内置（vendor）”到项目里。
#
# 用法（只在一台有源包的机器上跑一次）：
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\vendor-mpv-yaozhi.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\vendor-mpv-yaozhi.ps1 -Source "D:\mpv-Yaozhi" -Dest "C:\src\PickTV\winui\third_party\mpv-Yaozhi"
#
# 说明：
#   - 镜像（robocopy /MIR）源目录 -> winui/third_party/mpv-Yaozhi，之后构建/发布默认就从内置目录取用，
#     安装本项目不再需要另行下载 mpv-Yaozhi。
#   - 排除运行态目录（任何层级的 cache / screenshots / files）与运行态文件（*.log / *.jsonl）。
#     其中 portable_config\cache\atmos-components 约 110MB，是 mpv 下载缓存，没有任何脚本引用。
#   - 保留：mpv.exe / mpv-Atmos.exe / mpv.com / jre / portable_config(含 experimental/online-media/
#     script-assets/fonts/shaders) / lua / mime / socket / mpv\fonts.conf / libbluray-*.jar 等。
#   - 内置目录默认不入 git（见仓库根 .gitignore），但会随构建产物和发布包分发。

param(
    [string]$Source = '',
    [string]$Dest = ''
)

$ErrorActionPreference = 'Stop'

function Find-DefaultSource {
    $candidates = @(
        (Join-Path $env:USERPROFILE 'Downloads\Compressed\mpv-Yaozhi'),
        (Join-Path $env:USERPROFILE 'Downloads\mpv-Yaozhi')
    )
    foreach ($candidate in $candidates) {
        if (Test-Path (Join-Path $candidate 'mpv.exe')) { return $candidate }
    }
    return ''
}

if ([string]::IsNullOrWhiteSpace($Source)) { $Source = Find-DefaultSource }
if ([string]::IsNullOrWhiteSpace($Source)) {
    Write-Host '错误: 找不到 mpv-Yaozhi 源目录（需要 -Source 或默认的 %USERPROFILE%\Downloads\Compressed\mpv-Yaozhi）。' -ForegroundColor Red
    exit 1
}
if (-not (Test-Path (Join-Path $Source 'mpv.exe'))) {
    Write-Host ('错误: 源目录缺少 mpv.exe: ' + $Source) -ForegroundColor Red
    exit 1
}
if ([string]::IsNullOrWhiteSpace($Dest)) { $Dest = Join-Path $PSScriptRoot 'third_party\mpv-Yaozhi' }

$Source = (Resolve-Path $Source).Path
if (-not (Test-Path $Dest)) { New-Item -ItemType Directory -Path $Dest -Force | Out-Null }
$Dest = (Resolve-Path $Dest).Path

Write-Host '开始内置 mpv-Yaozhi...' -ForegroundColor Green
Write-Host ('  源目录  : ' + $Source) -ForegroundColor DarkGray
Write-Host ('  内置目录: ' + $Dest) -ForegroundColor DarkGray

# /MIR 镜像；/XD 排除运行态目录；/XF 排除运行态文件；退出码 0-7 均表示成功
robocopy $Source $Dest /MIR /NFL /NDL /NJH /NJS /NP /R:1 /W:1 /XD cache screenshots files /XF *.log *.jsonl
$rc = $LASTEXITCODE
if ($rc -ge 8) {
    Write-Host ('错误: robocopy 镜像失败 (exit ' + $rc + ')') -ForegroundColor Red
    exit 1
}

# 源目录里残留的空 files 目录（某些版本会带）也清掉
foreach ($junk in @('portable_config\files', 'portable_config\cache', 'portable_config\screenshots')) {
    $p = Join-Path $Dest $junk
    if (Test-Path $p) { Remove-Item $p -Recurse -Force -ErrorAction SilentlyContinue }
}

if (-not (Test-Path (Join-Path $Dest 'mpv.exe'))) {
    Write-Host '错误: 内置目录里没有 mpv.exe，内置失败。' -ForegroundColor Red
    exit 1
}

$sizeMb = [math]::Round(((Get-ChildItem $Dest -Recurse -File | Measure-Object -Property Length -Sum).Sum / 1MB), 0)
Write-Host ''
Write-Host ('✅ mpv-Yaozhi 已内置到 ' + $Dest) -ForegroundColor Green
Write-Host ('   大小: ' + $sizeMb + ' MB') -ForegroundColor Yellow
Write-Host '   构建/发布时会自动从这里复制，无需另行安装 mpv-Yaozhi。' -ForegroundColor DarkGray
exit 0

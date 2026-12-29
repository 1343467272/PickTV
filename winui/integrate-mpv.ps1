# MPV-Yaozhi 集成脚本
#
# 由 PickTV.WinUI.csproj 的 CopyMpvFiles / CopyMpvFilesOnPublish 目标在构建/发布后调用。
#
# 重要（历史 bug）：不要把 -OutputPath 默认成相对路径。MSBuild 的 Exec 以“项目目录”
# 为工作目录，因此相对路径会被解析成 PickTV.WinUI/PickTV.WinUI/bin/... 这样的嵌套目录，
# 导致 mpv.exe 永远不在应用目录里。
# 所以 -OutputPath 现在是必填项，并由 csproj 传入 "$(TargetDir)" / "$(PublishDir)"。
#
# mpv-Yaozhi 已内置在 winui\third_party\mpv-Yaozhi（由 winui\vendor-mpv-yaozhi.ps1 一次性生成），
# 安装本项目不再需要另行下载 mpv-Yaozhi。脚本按以下顺序找源：
#   -SourcePath > $env:PICKTV_MPV_SOURCE > 内置目录 > %USERPROFILE%\Downloads（开发机兜底）
#
# 选定的 mpv 发行版（mpv-Yaozhi）只有 mpv.exe，没有 libmpv(mpv-2.dll)，
# 因此应用会走“进程模式”（MpvProcessPlayer + IPC）。如果解压目录里附带
# mpv-2.dll / av*.dll，本脚本也会一并复制，应用会自动优先使用 libmpv。

param(
    [Parameter(Mandatory = $true)][string]$OutputPath,
    [string]$SourcePath = '',
    [switch]$SkipBluray,
    [switch]$SkipAtmos
)

$ErrorActionPreference = 'Continue'

# 统一去掉结尾的斜杠（"$(TargetDir)" 以反斜杠结尾）
$OutputPath = $OutputPath.TrimEnd([char]92, [char]47)

# ---- 定位 mpv-Yaozhi 源目录（内置优先）----
# 本脚本位于 winui\，内置副本就在 winui\third_party\mpv-Yaozhi
$bundledSource = Join-Path $PSScriptRoot 'third_party\mpv-Yaozhi'
$candidates = @()
if (-not [string]::IsNullOrWhiteSpace($SourcePath)) { $candidates += $SourcePath }
if (-not [string]::IsNullOrWhiteSpace($env:PICKTV_MPV_SOURCE)) { $candidates += $env:PICKTV_MPV_SOURCE }
$candidates += @(
    $bundledSource,
    (Join-Path $env:USERPROFILE 'Downloads\mpv-Yaozhi'),
    (Join-Path $env:USERPROFILE 'Downloads\Compressed\mpv-Yaozhi')
)

$resolvedSource = ''
$isBundled = $false
foreach ($candidate in $candidates) {
    if ([string]::IsNullOrWhiteSpace($candidate)) { continue }
    if (Test-Path (Join-Path $candidate 'mpv.exe')) {
        $resolvedSource = $candidate
        break
    }
}

if ([string]::IsNullOrWhiteSpace($resolvedSource)) {
    Write-Host '错误: 未找到 mpv-Yaozhi（缺少 mpv.exe），停止构建以避免产出没有播放器的半成品。' -ForegroundColor Red
    Write-Host '  mpv-Yaozhi 应已内置在: ' -ForegroundColor Yellow
    Write-Host ('    ' + $bundledSource) -ForegroundColor Yellow
    Write-Host '  若该目录不存在，请先在有安装包的机器上执行一次:' -ForegroundColor Yellow
    Write-Host '    powershell -ExecutionPolicy Bypass -File .\winui\vendor-mpv-yaozhi.ps1' -ForegroundColor Yellow
    Write-Host ('  已尝试: ' + ($candidates -join ' | ')) -ForegroundColor DarkGray
    exit 1
}

if (-not (Test-Path (Join-Path $resolvedSource 'portable_config\mpv.conf'))) {
    Write-Host ('错误: 源目录缺少 portable_config\mpv.conf，mpv-Yaozhi 包不完整: ' + $resolvedSource) -ForegroundColor Red
    exit 1
}

if ([string]::IsNullOrWhiteSpace($OutputPath) -or $OutputPath -eq '-OutputPath' -or $OutputPath -eq '-SourcePath') {
    Write-Host ('错误: -OutputPath 参数无效: "' + $OutputPath + '"（构建命令行的引号被吃掉了）') -ForegroundColor Red
    exit 1
}

# -OutputPath 必须是绝对路径，且不能含引号。
# 反例（真实踩过）：MSBuild 传 "$(PublishDir)" 时若值以反斜杠结尾，命令行里的 \" 会被 PowerShell
# 当成转义引号，参数被吞掉/混入引号字符，此时若继续执行就会把 mpv 文件复制到当前目录（项目源码目录）。
# 所以这里必须硬失败。
$outputValid = -not [string]::IsNullOrWhiteSpace($OutputPath)
if ($outputValid -and $OutputPath.Contains('"')) { $outputValid = $false }
if ($outputValid) {
    try { $outputValid = [System.IO.Path]::IsPathRooted($OutputPath) } catch { $outputValid = $false }
}
if (-not $outputValid) {
    Write-Host ('错误: -OutputPath 无效（必须是绝对路径、不含引号），当前为: "' + $OutputPath + '"') -ForegroundColor Red
    Write-Host '  提示: csproj 里 $(TargetDir)/$(PublishDir) 以反斜杠结尾，必须用 [MSBuild]::NormalizePath 并追加 "." 后传参。' -ForegroundColor Yellow
    exit 1
}

if (-not (Test-Path $OutputPath)) {
    New-Item -ItemType Directory -Path $OutputPath -Force | Out-Null
}

$resolvedSource = (Resolve-Path $resolvedSource).Path
$OutputPath = (Resolve-Path $OutputPath).Path

# 内置判定必须在路径正规化之后：csproj 传进来的源路径带 ".."，直接字符串比较会判错
$bundledFull = ''
if (Test-Path $bundledSource) { $bundledFull = (Resolve-Path $bundledSource).Path }
$isBundled = ($bundledFull -ne '') -and ($resolvedSource -ieq $bundledFull)

if ($OutputPath -ieq $resolvedSource) {
    Write-Host '错误: -OutputPath 不能等于源目录（robocopy /MIR 会清空源）。' -ForegroundColor Red
    exit 1
}

Write-Host '开始集成 mpv-Yaozhi...' -ForegroundColor Green
Write-Host ('  源目录  : ' + $resolvedSource + $(if ($isBundled) { '  [内置]' } else { '  [外部]' })) -ForegroundColor DarkGray
Write-Host ('  输出目录: ' + $OutputPath) -ForegroundColor DarkGray

# ---- 必需文件：mpv.exe（进程模式）----
Copy-Item (Join-Path $resolvedSource 'mpv.exe') -Destination $OutputPath -Force
$copied = @()
$copied += ('mpv.exe ({0:F2} MB)' -f ((Get-Item (Join-Path $OutputPath 'mpv.exe')).Length / 1MB))

# ---- Lua 运行时与附带工具（Yaozhi 的脚本依赖）----
foreach ($extra in @('lua51.dll', 'luajit.exe', 'mpv.com', 'alass.exe', 'umpv.exe', 'umpv.conf')) {
    $from = Join-Path $resolvedSource $extra
    if (Test-Path $from) {
        Copy-Item $from -Destination $OutputPath -Force
        $copied += $extra
    }
}

# ---- 版本标识：复制更新日志，供应用内「版本管理」识别内置版本号 ----
Get-ChildItem -Path $resolvedSource -Filter '*更新日志*.txt' -File -ErrorAction SilentlyContinue | ForEach-Object {
    Copy-Item $_.FullName -Destination $OutputPath -Force
    $copied += $_.Name
}

# ---- mpv-Atmos.exe（Yaozhi 的空间音频入口，可选）----
if (-not $SkipAtmos) {
    $atmos = Join-Path $resolvedSource 'mpv-Atmos.exe'
    if (Test-Path $atmos) {
        Copy-Item $atmos -Destination $OutputPath -Force
        $copied += 'mpv-Atmos.exe'
    }
}

# ---- 可选：若发行版附带 libmpv，则一并复制，应用会优先走 DLL 模式 ----
foreach ($pattern in @('mpv-2.dll', 'libmpv*.dll', 'avcodec-*.dll', 'avdevice-*.dll', 'avfilter-*.dll', 'avformat-*.dll', 'avutil-*.dll', 'swresample-*.dll', 'swscale-*.dll')) {
    Get-ChildItem -Path $resolvedSource -Filter $pattern -File -ErrorAction SilentlyContinue | ForEach-Object {
        Copy-Item $_.FullName -Destination $OutputPath -Force
        $copied += $_.Name
    }
}

# ---- 可选：仓库内置 winui\third_party\libmpv 里的 libmpv（官方 dev 构建本地预置）----
# 与 mpv-Yaozhi 解压目录本身是否带 mpv-2.dll 相互独立；两者都存在时后者优先（上面已复制）。
# 官方 dev 构建命名为 libmpv-2.dll，应用通过 MpvNativeLibrary 解析器兼容 mpv-2.dll / libmpv-2.dll。
$libmpvDir = Join-Path $PSScriptRoot 'third_party\libmpv'
if (Test-Path $libmpvDir) {
    Get-ChildItem -Path $libmpvDir -Filter '*.dll' -File -ErrorAction SilentlyContinue | ForEach-Object {
        Copy-Item $_.FullName -Destination $OutputPath -Force
        $copied += $_.Name
    }
}

# ---- 辅助目录（小体积 Lua 模块）+ mpv 子目录（fonts.conf 等）----
foreach ($dir in @('lua', 'mime', 'socket', 'mpv')) {
    $from = Join-Path $resolvedSource $dir
    if (Test-Path $from) {
        Copy-Item $from -Destination $OutputPath -Recurse -Force
        $copied += ($dir + ' 目录')
    }
}

# ---- Blu-ray 支持：libbluray JAR + 内嵌 JRE（disc-menu.lua 需要，144MB）----
if (-not $SkipBluray) {
    Get-ChildItem -Path $resolvedSource -Filter 'libbluray*.jar' -File -ErrorAction SilentlyContinue | ForEach-Object {
        Copy-Item $_.FullName -Destination $OutputPath -Force
        $copied += $_.Name
    }

    $jreSource = Join-Path $resolvedSource 'jre'
    $jreTarget = Join-Path $OutputPath 'jre'
    if (Test-Path $jreSource) {
        robocopy $jreSource $jreTarget /MIR /NFL /NDL /NJH /NJS /NP /R:1 /W:1 | Out-Null
        if ($LASTEXITCODE -ge 8) {
            Write-Host ('警告: jre 镜像失败 (robocopy exit ' + $LASTEXITCODE + ')') -ForegroundColor Yellow
        } else {
            $copied += 'jre 目录 (Blu-ray 菜单运行时)'
        }
    }
}

# ---- portable_config：用 robocopy 做增量镜像（约 625MB，避免每次全量复制）----
# 重要：files/、cache/、screenshots/ 是 mpv 运行态目录（断点续播 watch_later、弹幕/最近播放历史、
# 着色器缓存、截图、日志），必须从镜像中排除，否则每次构建都会把用户状态整目录删掉或覆盖。
$configSource = Join-Path $resolvedSource 'portable_config'
$configTarget = Join-Path $OutputPath 'portable_config'
if (Test-Path $configSource) {
    robocopy $configSource $configTarget /MIR /NFL /NDL /NJH /NJS /NP /R:1 /W:1 /XD "files" "cache" "screenshots" | Out-Null
    # robocopy 退出码 0-7 表示成功，>=8 表示失败
    if ($LASTEXITCODE -ge 8) {
        Write-Host ('警告: portable_config 镜像失败 (robocopy exit ' + $LASTEXITCODE + ')') -ForegroundColor Yellow
    } else {
        $copied += 'portable_config 目录 (robocopy /MIR，排除 files/cache/screenshots 运行态)'
    }
}

# ---- 收尾校验：关键文件必须真的落到了输出目录，否则视为集成失败 ----
$missing = @()
foreach ($required in @('mpv.exe', 'portable_config\mpv.conf')) {
    if (-not (Test-Path (Join-Path $OutputPath $required))) { $missing += $required }
}
if ($missing.Count -gt 0) {
    Write-Host ('错误: 输出目录缺少 ' + ($missing -join ', ') + '，mpv 集成失败。') -ForegroundColor Red
    exit 1
}

Write-Host ''
Write-Host '✅ mpv-Yaozhi 集成完成!' -ForegroundColor Green
foreach ($item in $copied) { Write-Host ('  - ' + $item) -ForegroundColor Yellow }
exit 0

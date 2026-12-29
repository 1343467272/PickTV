param(
  [string]$Root = $PSScriptRoot
)

$ErrorActionPreference = 'Stop'
$required = @(
  (Join-Path $Root 'libass\meson.build'),
  (Join-Path $Root 'libass\RELEASEVERSION'),
  (Join-Path $Root 'freetype\CMakeLists.txt'),
  (Join-Path $Root 'fribidi\configure.ac'),
  (Join-Path $Root 'harfbuzz\CMakeLists.txt')
)
foreach ($path in $required) {
  if (!(Test-Path -LiteralPath $path)) { throw "Missing native source file: $path" }
}

$expectedHashes = @{
  'libass\RELEASEVERSION' = 'C023A1FCB3128CEEC3C14EA262C66AABD075B94B2424A5C14BEF8BC90C69E8F3'
  'freetype\CMakeLists.txt' = '8F810E2558C7A29FD44053FAC9F87785DAD775619CC57B6C4B983EA9C25C6C37'
  'fribidi\configure.ac' = '7B748E75E8D2830230E060F675D6198750C017DE70E14EFBCFADFF10C2CBF252'
  'harfbuzz\CMakeLists.txt' = '8478BE5F7231E4CEF739E020D45C35D2AB057249B0D88A781DB278C7571CF86A'
}
foreach ($entry in $expectedHashes.GetEnumerator()) {
  $path = Join-Path $Root $entry.Key
  if (!(Test-Path -LiteralPath $path)) { throw "Missing native hash input: $path" }
  $actual = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash
  if ($actual -ne $entry.Value) {
    throw "Native source hash mismatch: $($entry.Key) expected $($entry.Value), got $actual"
  }
}

function Get-TreeHash([string]$Path) {
  $resolved = (Resolve-Path -LiteralPath $Path).Path
  $paths = [System.Collections.Generic.List[string]]::new()
  Get-ChildItem -LiteralPath $resolved -Recurse -File -Force | ForEach-Object {
    $paths.Add($_.FullName.Substring($resolved.Length + 1).Replace('\', '/'))
  }
  $items = $paths.ToArray()
  [Array]::Sort($items, [StringComparer]::Ordinal)
  $manifest = [System.Text.StringBuilder]::new()
  foreach ($relative in $items) {
    $nativePath = $relative.Replace('/', [IO.Path]::DirectorySeparatorChar)
    $hash = (Get-FileHash -LiteralPath (Join-Path $resolved $nativePath) -Algorithm SHA256).Hash.ToLowerInvariant()
    [void]$manifest.Append($relative).Append(':').Append($hash).Append("`n")
  }
  $bytes = [Text.UTF8Encoding]::new($false).GetBytes($manifest.ToString())
  $sha = [Security.Cryptography.SHA256]::Create()
  try {
    return ([BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-', '').ToLowerInvariant()
  } finally {
    $sha.Dispose()
  }
}

$expectedTreeHashes = @{
  'libass' = 'a2422e479045e462b0a9ae64a147ef8afee3feb1a1515b46f4101f096966a6ad'
  'freetype' = 'd3cb0b2ace22b866321acd92db2bdb34f39ab69a9f2c786bfdd2d2c802226767'
  'fribidi' = 'cdf40db0eda5d69dad8e4c44c33a7fd85bfad72836efb3e5411a36d57171bbd1'
  'harfbuzz' = 'b2e46aa2b72629d9f331c0fbb94e8c344858a4cddf859f40df9aeb6b487e83a5'
}
foreach ($entry in $expectedTreeHashes.GetEnumerator()) {
  $actual = Get-TreeHash (Join-Path $Root $entry.Key)
  if ($actual -ne $entry.Value) {
    throw "Native source tree hash mismatch: $($entry.Key) expected $($entry.Value), got $actual"
  }
}

$libassVersion = (Get-Content (Join-Path $Root 'libass\RELEASEVERSION') -Raw).Trim()
if ($libassVersion -ne '0.17.5') { throw "Unexpected libass version: $libassVersion" }

$freetypeHeader = Join-Path $Root 'freetype\include\freetype\freetype.h'
if (!(Test-Path -LiteralPath $freetypeHeader)) { throw "Missing FreeType version header: $freetypeHeader" }
$freetypeText = Get-Content $freetypeHeader -Raw
if ($freetypeText -notmatch '(?m)^#define\s+FREETYPE_MAJOR\s+2\s*$' -or
    $freetypeText -notmatch '(?m)^#define\s+FREETYPE_MINOR\s+13\s*$' -or
    $freetypeText -notmatch '(?m)^#define\s+FREETYPE_PATCH\s+3\s*$') {
  throw 'Unexpected FreeType version; expected 2.13.3'
}

$fribidiConfigure = Join-Path $Root 'fribidi\configure.ac'
$fribidiText = Get-Content $fribidiConfigure -Raw
if ($fribidiText -notmatch '(?m)^m4_define\(fribidi_major_version,\s*1\)' -or
    $fribidiText -notmatch '(?m)^m4_define\(fribidi_minor_version,\s*0\)' -or
    $fribidiText -notmatch '(?m)^m4_define\(fribidi_micro_version,\s*13\)') {
  throw 'Unexpected FriBidi version; expected 1.0.13'
}

$cmakeTargetsReady = (Test-Path -LiteralPath (Join-Path $Root 'libass\CMakeLists.txt')) -and
  (Test-Path -LiteralPath (Join-Path $Root 'freetype\CMakeLists.txt')) -and
  (Test-Path -LiteralPath (Join-Path $Root 'fribidi\CMakeLists.txt')) -and
  (Test-Path -LiteralPath (Join-Path $Root 'harfbuzz\CMakeLists.txt'))
if ($cmakeTargetsReady) {
  Write-Output "Native source layout and complete tree hashes verified; CMake targets present: libass $libassVersion, freetype 2.13.3, fribidi 1.0.13, harfbuzz"
} else {
  Write-Output "Native source sentinels verified; CMake targets incomplete (including HarfBuzz), JNI fallback required: libass $libassVersion, freetype 2.13.3, fribidi 1.0.13"
}

$NodeVersion = "v20.11.0"
$Url = "https://nodejs.org/dist/$NodeVersion/win-x64/node.exe"
$OutputPath = "PickTV.WinUI/Assets/nodejs/node.exe"

Write-Host "Downloading Node.js $NodeVersion..." -ForegroundColor Green
New-Item -ItemType Directory -Force -Path (Split-Path $OutputPath) | Out-Null

try {
    Invoke-WebRequest -Uri $Url -OutFile $OutputPath -UseBasicParsing
    Write-Host "✓ Downloaded successfully to $OutputPath" -ForegroundColor Green
    Write-Host "File size: $((Get-Item $OutputPath).Length / 1MB) MB" -ForegroundColor Cyan
} catch {
    Write-Host "✗ Failed to download: $_" -ForegroundColor Red
    exit 1
}

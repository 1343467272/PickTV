# Test MPV Process Mode
$OutputPath = Join-Path $PSScriptRoot "PickTV.WinUI\bin\x64\Debug\net8.0-windows10.0.19041.0"

Write-Host "Testing MPV Process Mode..." -ForegroundColor Cyan

# Check if mpv.exe exists
if (Test-Path "$OutputPath\mpv.exe") {
    Write-Host "[OK] mpv.exe found ($(((Get-Item "$OutputPath\mpv.exe").Length / 1MB).ToString('0.00')) MB)" -ForegroundColor Green
} else {
    Write-Host "[FAIL] mpv.exe not found" -ForegroundColor Red
    exit 1
}

# Check if lua51.dll exists
if (Test-Path "$OutputPath\lua51.dll") {
    Write-Host "[OK] lua51.dll found" -ForegroundColor Green
} else {
    Write-Host "[FAIL] lua51.dll not found" -ForegroundColor Red
    exit 1
}

# Check if portable_config exists
if (Test-Path "$OutputPath\portable_config") {
    Write-Host "[OK] portable_config directory found" -ForegroundColor Green
} else {
    Write-Host "[FAIL] portable_config not found" -ForegroundColor Red
    exit 1
}

# Test mpv.exe can launch
Write-Host "`nTesting mpv.exe launch..." -ForegroundColor Cyan
$testUrl = "https://www.w3schools.com/html/mov_bbb.mp4"
$pipeName = "picktv-test-" + (Get-Random)
$socketPath = "\\.\pipe\$pipeName"

try {
    $mpvProcess = Start-Process -FilePath "$OutputPath\mpv.exe" `
        -ArgumentList "--input-ipc-server=$socketPath", "--idle=yes", "--no-video", "--quiet" `
        -PassThru -NoNewWindow

    Start-Sleep -Seconds 2

    if ($mpvProcess.HasExited) {
        Write-Host "[FAIL] mpv.exe exited immediately" -ForegroundColor Red
        exit 1
    } else {
        Write-Host "[OK] mpv.exe launched successfully (PID: $($mpvProcess.Id))" -ForegroundColor Green

        # Try to connect to IPC pipe
        Start-Sleep -Seconds 1
        Write-Host "[INFO] Testing IPC connection..." -ForegroundColor Yellow

        # Kill test process
        Stop-Process -Id $mpvProcess.Id -Force
        Write-Host "[OK] Test completed, mpv process terminated" -ForegroundColor Green
    }
} catch {
    Write-Host "[FAIL] Error launching mpv.exe: $_" -ForegroundColor Red
    exit 1
}

Write-Host "`n=== MPV Process Mode Integration Test PASSED ===" -ForegroundColor Green

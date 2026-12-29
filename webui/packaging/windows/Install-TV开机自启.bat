@echo off
chcp 65001 >nul
setlocal EnableExtensions
cd /d "%~dp0"

rem 安装「SteamOS 风格」开机自启：
rem   开机 -> 隐藏启动后端 -> Kiosk 全屏打开 TV 界面
rem   关闭全屏窗口（Alt+F4）约 2 秒后后端自动退出
rem 卸载：运行同目录下的 Uninstall-TV开机自启.bat

if not exist "%~dp0PickTV-TV.vbs" (
  echo [错误] 找不到 PickTV-TV.vbs，请在 Windows 版解压目录内运行本脚本。
  pause
  exit /b 1
)

set "NODE_EXE=%~dp0runtime\node\bin\node.exe"
if not exist "%NODE_EXE%" set "NODE_EXE=node"

rem 1. 预置 TV 设置（TV 默认界面 + mpv 起播自动全屏；也可随时在设置页里改）
if "%PICKTV_WEBUI_DATA%"=="" set "PICKTV_WEBUI_DATA=%~dp0data"
"%NODE_EXE%" "%~dp0set-tv-settings.js"

rem 2. 在「启动」文件夹创建快捷方式（当前用户，无需管理员权限）
set "STARTUP_DIR=%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$ws = New-Object -ComObject WScript.Shell; $lnk = $ws.CreateShortcut($env:STARTUP_DIR + '\PickTV WebUI TV.lnk'); $lnk.TargetPath = '%~dp0PickTV-TV.vbs'; $lnk.WorkingDirectory = '%~dp0'; $lnk.Description = 'PickTV WebUI TV mode autostart (SteamOS style)'; $lnk.Save(); if (-not (Test-Path ($env:STARTUP_DIR + '\PickTV WebUI TV.lnk'))) { exit 1 }"
if errorlevel 1 (
  echo [错误] 创建开机快捷方式失败。
  pause
  exit /b 1
)

echo.
echo 安装完成！下次开机将自动进入 TV 全屏界面。
echo 立即体验：双击 %~dp0PickTV-TV.vbs
echo 卸载自启：运行 Uninstall-TV开机自启.bat
echo.
echo 提示（可选）：想做到「开机直达、全程无登录界面」，可在运行框执行 netplwiz，
echo 取消「必须输入用户名和密码」并保存凭据。公共/多人电脑不建议这样做。
pause
endlocal

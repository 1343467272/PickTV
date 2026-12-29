@echo off
chcp 65001 >nul
setlocal EnableExtensions

rem 卸载「SteamOS 风格」开机自启：仅删除「启动」文件夹里的快捷方式，
rem 不删除软件本体、数据与 TV 设置。

set "LNK=%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup\PickTV WebUI TV.lnk"
if exist "%LNK%" (
  del /f /q "%LNK%"
  echo 已删除开机自启快捷方式。
) else (
  echo 未找到开机自启快捷方式（可能已经卸载）。
)
echo 软件本体与数据目录保持不变。
pause
endlocal

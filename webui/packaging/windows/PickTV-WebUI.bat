@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

rem PickTV WebUI Windows 启动器
rem 额外参数会原样传给 server.js，例如：PickTV-WebUI.bat --port 8096 --playback browser

if exist "%~dp0runtime\node\bin\node.exe" (
  set "NODE_EXE=%~dp0runtime\node\bin\node.exe"
) else (
  echo [PickTV WebUI] 未找到内置 Node.js（runtime\node\bin\node.exe），回退到系统 node
  set "NODE_EXE=node"
)

rem 便携模式：数据目录放在程序目录下的 data\（删除目录即彻底卸载）
if "%PICKTV_WEBUI_DATA%"=="" set "PICKTV_WEBUI_DATA=%~dp0data"

"%NODE_EXE%" "%~dp0server.js" --open %*
if errorlevel 1 (
  echo.
  echo [PickTV WebUI] 启动失败，按任意键关闭窗口...
  pause >nul
)
endlocal

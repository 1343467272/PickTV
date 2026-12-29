@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion

:: PickTV MPV-Yaozhi 集成自动化脚本
:: 在 Windows 环境下完成编译、下载、测试

echo.
echo ========================================
echo   PickTV MPV-Yaozhi 自动化集成工具
echo ========================================
echo.

:: 设置颜色
set "GREEN=[92m"
set "YELLOW=[93m"
set "RED=[91m"
set "RESET=[0m"

:: 设置路径
set "PROJECT_ROOT=%~dp0"
set "WINUI_PROJECT=%PROJECT_ROOT%PickTV.WinUI"
set "OUTPUT_DIR=%WINUI_PROJECT%\bin\Debug\net8.0-windows10.0.19041.0\x64"
set "CONFIG_DIR=%LOCALAPPDATA%\PickTV\portable_config"
set "PROXY=http://192.168.0.3:7890"

cd /d "%PROJECT_ROOT%"

echo %YELLOW%[1/6] 检查环境...%RESET%
echo.

:: 检查 .NET SDK
where dotnet >nul 2>&1
if %ERRORLEVEL% NEQ 0 (
    echo %RED%错误: 未找到 dotnet 命令%RESET%
    echo 请安装 .NET 8.0 SDK: https://dotnet.microsoft.com/download
    pause
    exit /b 1
)

:: 显示 .NET 版本
for /f "tokens=2" %%i in ('dotnet --version') do set "DOTNET_VERSION=%%i"
echo %GREEN%✓%RESET% .NET SDK 已安装
echo.

:: 检查 MSBuild
where msbuild >nul 2>&1
if %ERRORLEVEL% NEQ 0 (
    echo %YELLOW%警告: 未找到 MSBuild，将使用 dotnet build%RESET%
    set "USE_DOTNET_BUILD=1"
) else (
    echo %GREEN%✓%RESET% MSBuild 已安装
    set "USE_DOTNET_BUILD=0"
)
echo.

:: 检查 PowerShell
where powershell >nul 2>&1
if %ERRORLEVEL% NEQ 0 (
    echo %RED%错误: 未找到 PowerShell%RESET%
    pause
    exit /b 1
)
echo %GREEN%✓%RESET% PowerShell 已安装
echo.

echo %YELLOW%[2/6] 清理旧文件...%RESET%
echo.

if exist "%WINUI_PROJECT%\bin" (
    echo 清理 bin 目录...
    rd /s /q "%WINUI_PROJECT%\bin" 2>nul
)

if exist "%WINUI_PROJECT%\obj" (
    echo 清理 obj 目录...
    rd /s /q "%WINUI_PROJECT%\obj" 2>nul
)

echo %GREEN%✓%RESET% 清理完成
echo.

echo %YELLOW%[3/6] 恢复 NuGet 包...%RESET%
echo.

dotnet restore "%PROJECT_ROOT%PickTV.sln" --verbosity minimal
if %ERRORLEVEL% NEQ 0 (
    echo %RED%错误: NuGet 包恢复失败%RESET%
    pause
    exit /b 1
)

echo %GREEN%✓%RESET% NuGet 包恢复完成
echo.

echo %YELLOW%[4/6] 编译项目...%RESET%
echo.

if "%USE_DOTNET_BUILD%"=="1" (
    dotnet build "%PROJECT_ROOT%PickTV.sln" -c Debug --no-restore
) else (
    msbuild "%PROJECT_ROOT%PickTV.sln" /p:Configuration=Debug /p:Platform=x64 /m /v:minimal
)

if %ERRORLEVEL% NEQ 0 (
    echo.
    echo %RED%错误: 编译失败%RESET%
    echo.
    echo 查看错误信息并修复后重试
    pause
    exit /b 1
)

echo.
echo %GREEN%✓%RESET% 编译成功
echo.

echo %YELLOW%[5/6] 准备 mpv-Yaozhi（已内置，按需镜像）...%RESET%
echo.

:: 检查输出目录里是否已有 mpv.exe（构建时由 integrate-mpv.ps1 从内置目录复制）
if exist "%OUTPUT_DIR%\mpv.exe" (
    echo mpv 已就绪，跳过
    set "SKIP_DOWNLOAD=1"
) else (
    set "SKIP_DOWNLOAD=0"
)

if "%SKIP_DOWNLOAD%"=="0" (
    echo 从本机安装包内置 mpv-Yaozhi 到 winui\third_party...
    echo.

    powershell -ExecutionPolicy Bypass -File "%PROJECT_ROOT%vendor-mpv-yaozhi.ps1"

    if !ERRORLEVEL! NEQ 0 (
        echo.
        echo %YELLOW%警告: 内置失败%RESET%
        echo.
        echo 请先下载 mpv-Yaozhi 完整包并解压到 %%USERPROFILE%%\Downloads\Compressed\mpv-Yaozhi:
        echo   1. 访问: https://github.com/Yaozhil/mpv-Yaozhi/releases/latest
        echo   2. 解压后重新运行: powershell -File winui\vendor-mpv-yaozhi.ps1
        echo   3. 参考 MPV_YAOZHI_SETUP.md
        echo.
        pause
    ) else (
        echo %GREEN%✓%RESET% mpv-Yaozhi 内置完成
    )
) else (
    echo %GREEN%✓%RESET% mpv 已就绪
)
echo.

echo %YELLOW%[6/6] 验证安装...%RESET%
echo.

:: 检查关键文件
set "ALL_OK=1"

if exist "%OUTPUT_DIR%\PickTV.WinUI.exe" (
    echo %GREEN%✓%RESET% PickTV.WinUI.exe
) else (
    echo %RED%✗%RESET% PickTV.WinUI.exe 缺失
    set "ALL_OK=0"
)

if exist "%OUTPUT_DIR%\mpv-2.dll" (
    echo %GREEN%✓%RESET% mpv-2.dll
) else (
    echo %YELLOW%○%RESET% mpv-2.dll 缺失（需要手动下载）
)

if exist "%CONFIG_DIR%\mpv.conf" (
    echo %GREEN%✓%RESET% mpv.conf
) else (
    echo %YELLOW%○%RESET% mpv.conf（将在首次运行时生成）
)

echo.

if "%ALL_OK%"=="1" (
    echo %GREEN%========================================%RESET%
    echo %GREEN%  集成完成！%RESET%
    echo %GREEN%========================================%RESET%
    echo.
    echo 文件位置:
    echo   应用程序: %OUTPUT_DIR%\PickTV.WinUI.exe
    echo   MPV 库: %OUTPUT_DIR%\mpv-2.dll
    echo   配置文件: %CONFIG_DIR%
    echo.
    echo 下一步:
    echo   1. 运行应用: %OUTPUT_DIR%\PickTV.WinUI.exe
    echo   2. 导航到调试页面验证 MPV 库状态
    echo   3. 测试视频播放功能
    echo.

    choice /C YN /M "是否现在启动应用"
    if !ERRORLEVEL! EQU 1 (
        echo.
        echo 启动应用...
        start "" "%OUTPUT_DIR%\PickTV.WinUI.exe"
    )
) else (
    echo %RED%========================================%RESET%
    echo %RED%  集成未完成%RESET%
    echo %RED%========================================%RESET%
    echo.
    echo 请检查错误信息并重试
)

echo.
echo 日志文件:
echo   编译日志: 已输出到控制台
echo   运行日志: %LOCALAPPDATA%\PickTV\
echo.
echo 文档参考:
echo   安装指南: MPV_YAOZHI_SETUP.md
echo   功能文档: MPV_REFACTOR_SUMMARY.md
echo   验收清单: ACCEPTANCE_CHECKLIST.md
echo.

pause
endlocal

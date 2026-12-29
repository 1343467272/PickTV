@echo off
echo Building PickTV Windows Application...
echo.

REM Build with x64 platform (required for WinUI 3)
dotnet build PickTV.WinUI\PickTV.WinUI.csproj -p:Platform=x64 -c Debug

if %ERRORLEVEL% EQU 0 (
    echo.
    echo ========================================
    echo Build completed successfully!
    echo ========================================
    echo.
    echo Executable location:
    echo PickTV.WinUI\bin\x64\Debug\net8.0-windows10.0.19041.0\PickTV.WinUI.exe
    echo.
) else (
    echo.
    echo ========================================
    echo Build failed! Check errors above.
    echo ========================================
    echo.
)

pause

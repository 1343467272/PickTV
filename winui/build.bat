@echo off
echo ===================================
echo PickTV WinUI 3 - 继续构建
echo ===================================

echo.
echo [1/5] 检查 Player 项目包还原...
dotnet restore PickTV.Player/PickTV.Player.csproj

echo.
echo [2/5] 构建 Core 项目...
dotnet build PickTV.Core/PickTV.Core.csproj

echo.
echo [3/5] 构建 Network 项目...
dotnet build PickTV.Network/PickTV.Network.csproj

echo.
echo [4/5] 构建 Player 项目...
dotnet build PickTV.Player/PickTV.Player.csproj

echo.
echo [5/5] 构建 WinUI 应用...
dotnet build PickTV.WinUI/PickTV.WinUI.csproj

echo.
echo ===================================
echo 构建完成！
echo ===================================
pause

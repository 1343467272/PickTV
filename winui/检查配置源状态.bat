@echo off
echo ========================================
echo 配置源状态检查工具
echo ========================================
echo.

echo [1] 检查数据库中的配置源...
sqlite3 "%LOCALAPPDATA%\PickTV\app.db" "SELECT Id, Name, Type, IsActive, length(ConfigJson) as JsonSize FROM MediaSources;"
echo.

echo [2] 检查配置源中的站点数量...
sqlite3 "%LOCALAPPDATA%\PickTV\app.db" "SELECT Id, Name, json_array_length(ConfigJson, '$.sites') as SiteCount FROM MediaSources WHERE IsActive = 1;"
echo.

echo [3] 检查站点详情...
sqlite3 "%LOCALAPPDATA%\PickTV\app.db" "SELECT json_extract(ConfigJson, '$.sites') FROM MediaSources WHERE Id=1;" > temp_sites.json
type temp_sites.json
del temp_sites.json
echo.

echo [4] 检查应用程序进程...
powershell -Command "Get-Process | Where-Object {$_.ProcessName -eq 'PickTV.WinUI'} | Select-Object Id, ProcessName, MainWindowTitle"
echo.

echo ========================================
echo 检查完成
echo ========================================
echo.
echo 说明:
echo - 如果站点数量为0，需要添加真实的配置源
echo - 如果站点数量大于0，应该能在点播页面看到站点列表
echo - 当前测试站点使用示例API，无法加载实际内容
echo.
pause

@echo off
chcp 65001 >nul
echo ========================================
echo PickTV 配置源验证工具
echo ========================================
echo.

set DB_PATH=%LOCALAPPDATA%\PickTV\app.db

if not exist "%DB_PATH%" (
    echo [错误] 数据库文件不存在: %DB_PATH%
    pause
    exit /b 1
)

echo [检查配置源状态]
sqlite3 "%DB_PATH%" "SELECT '配置源ID: ' || Id || ', 名称: ' || Name || ', 类型: ' || Type || ', 状态: ' || CASE WHEN IsActive=1 THEN '✓激活' ELSE '✗未激活' END || ', URL: ' || Url FROM MediaSources;"

echo.
echo [检查站点数量]
sqlite3 "%DB_PATH%" "SELECT '配置源 ' || Name || ' 包含 ' || json_array_length(ConfigJson, '$.sites') || ' 个站点' FROM MediaSources WHERE IsActive=1;"

echo.
echo [查看站点详情]
sqlite3 "%DB_PATH%" "SELECT '  - 站点: ' || json_extract(value, '$.name') || ' (类型: ' || json_extract(value, '$.type') || ', API: ' || json_extract(value, '$.api') || ')' FROM MediaSources, json_each(MediaSources.ConfigJson, '$.sites') WHERE MediaSources.IsActive=1;"

echo.
echo ========================================
echo 如果看到站点信息，说明配置源已正确加载
echo 请重启PickTV应用查看效果
echo ========================================
pause

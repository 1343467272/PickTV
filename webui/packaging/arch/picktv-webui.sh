#!/bin/sh
# PickTV WebUI 启动器：固定使用包内置的 Node.js 18 运行时
# 默认行为：启动后自动打开 WebUI 窗口（Linux 图形桌面优先用 Qt 独立窗口 picktv-app，
# 任务栏显示 PickTV 自己的图标；找不到独立窗口程序或无图形会话时回退默认浏览器）；
# 关闭最后一个 WebUI 窗口（不是最小化）后自动退出后端。
# 若设置里开启了「默认进入 TV 模式」，则自动打开电视界面并监听局域网 0.0.0.0 供手机遥控。
# 可用 --browser 强制用默认浏览器打开，--window 强制用独立桌面窗口打开。
APP_DIR="/opt/picktv-webui"
NODE="$APP_DIR/runtime/node/bin/node"
[ -x "$NODE" ] || NODE="$(command -v node)" || { echo "未找到 Node.js 运行时" >&2; exit 1; }

add_open=1
add_close=1
for arg in "$@"; do
  case "$arg" in
    -h|--help|-v|--version)
      add_open=0
      add_close=0
      ;;
    -o|--open)
      add_open=0
      ;;
    --exit-on-window-close|--auto-close)
      add_close=0
      ;;
  esac
done
if [ "$add_open" = 1 ] && [ "$add_close" = 1 ]; then
  set -- --open --exit-on-window-close "$@"
elif [ "$add_open" = 1 ]; then
  set -- --open "$@"
elif [ "$add_close" = 1 ]; then
  set -- --exit-on-window-close "$@"
fi

exec "$NODE" "$APP_DIR/server.js" "$@"

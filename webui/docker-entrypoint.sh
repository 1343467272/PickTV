#!/bin/sh
# PickTV WebUI Docker 入口：使用镜像内置 Node.js 18，默认以浏览器本地解码模式启动。
set -eu
APP_DIR=/opt/picktv-webui
NODE="$APP_DIR/runtime/node/bin/node"
if [ ! -x "$NODE" ]; then
  echo "PickTV WebUI 镜像缺少内置 Node.js 18：$NODE" >&2
  exit 1
fi
cd "$APP_DIR"
exec "$NODE" "$APP_DIR/server.js" "$@"

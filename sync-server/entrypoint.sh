#!/bin/sh
# 容器入口：root 启动时先修正 /data 属主再降权到 node 运行；
# 非 root 启动（如 docker run --user）直接运行。
set -e

if [ "$(id -u)" = "0" ]; then
  chown -R node:node /data 2>/dev/null || true
  exec su-exec node:node node /app/server.js
fi

exec node /app/server.js

#!/usr/bin/env bash
# PickTV WebUI 启动脚本（Linux 原生）
# 优先使用内置的 Node.js 18 运行时（runtime/node/bin/node），缺失时回退到系统 Node.js 18+。
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUNDLED_NODE="$DIR/runtime/node/bin/node"

NODE_BIN=""
if [ -n "${PICKTV_WEBUI_NODE:-}" ]; then
  if [ ! -x "${PICKTV_WEBUI_NODE}" ]; then
    echo "PICKTV_WEBUI_NODE 指向的 Node.js 不存在或不可执行: ${PICKTV_WEBUI_NODE}" >&2
    exit 1
  fi
  NODE_BIN="${PICKTV_WEBUI_NODE}"
elif [ -x "$BUNDLED_NODE" ]; then
  NODE_BIN="$BUNDLED_NODE"
elif command -v node >/dev/null 2>&1; then
  NODE_BIN="$(command -v node)"
fi

if [ -z "$NODE_BIN" ]; then
  echo "未找到 Node.js 运行时：内置版本缺失，且系统未安装 Node.js。" >&2
  echo "请在 webui 目录运行 ./scripts/install-node.sh 安装内置 Node.js 18，或安装系统 Node.js 18+。" >&2
  exit 1
fi

NODE_MAJOR="$("$NODE_BIN" -p "process.versions.node.split('.')[0]" 2>/dev/null || echo 0)"
if [ "${NODE_MAJOR:-0}" -lt 18 ]; then
  echo "Node.js 版本过低：$("$NODE_BIN" -v 2>/dev/null || echo "$NODE_BIN")，需要 18 或更高版本" >&2
  exit 1
fi

# 浏览器本地解码（远程/Docker）模式不需要 mpv；仅在默认 mpv 模式下提示缺失。
PLAYBACK="${PICKTV_WEBUI_PLAYBACK:-mpv}"
PREV=""
for arg in "$@"; do
  if [ "$PREV" = "--playback" ]; then PLAYBACK="$arg"; fi
  case "$arg" in
    --playback=*) PLAYBACK="${arg#*=}" ;;
  esac
  PREV="$arg"
done
case "$PLAYBACK" in
  browser|remote|headless|docker) ;;
  *)
    if ! command -v mpv >/dev/null 2>&1; then
      echo "提示：未在 PATH 中找到 mpv，播放将不可用。请先安装 mpv（如 sudo pacman -S mpv / sudo apt install mpv），或以 --playback browser（远程/Docker，浏览器本地解码）启动。" >&2
    fi
    ;;
esac

exec "$NODE_BIN" "$DIR/server.js" "$@"

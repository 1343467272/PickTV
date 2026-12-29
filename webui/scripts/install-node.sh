#!/usr/bin/env bash
# 下载并安装内置的 Node.js 18 运行时到 webui/runtime/node（仅保留 node 可执行文件与 LICENSE）。
# 用法: ./scripts/install-node.sh [--version v18.20.8] [--arch x64|arm64] [--force]
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERSION="${NODE_VERSION:-v18.20.8}"
ARCH=""
FORCE=0
MIRROR="${NODE_MIRROR:-https://nodejs.org/dist}"

while [ $# -gt 0 ]; do
  case "$1" in
    --version) VERSION="${2:?缺少版本号}"; shift 2 ;;
    --version=*) VERSION="${1#*=}"; shift ;;
    --arch) ARCH="${2:?缺少架构}"; shift 2 ;;
    --arch=*) ARCH="${1#*=}"; shift ;;
    --force) FORCE=1; shift ;;
    -h|--help)
      echo "用法: $0 [--version v18.20.8] [--arch x64|arm64] [--force]"
      echo "环境变量: NODE_VERSION / NODE_MIRROR"
      exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

case "$VERSION" in
  v18.*) ;;
  *) echo "本脚本只用于集成 Node.js 18，收到版本: $VERSION" >&2; exit 2 ;;
esac

if [ "$(uname -s)" != "Linux" ]; then
  echo "当前系统不是 Linux，WebUI 内置 Node 安装脚本只支持 Linux" >&2
  exit 1
fi

if [ -z "$ARCH" ]; then
  case "$(uname -m)" in
    x86_64|amd64) ARCH="x64" ;;
    aarch64|arm64) ARCH="arm64" ;;
    *) echo "不支持的 CPU 架构: $(uname -m)（可选 --arch x64|arm64）" >&2; exit 1 ;;
  esac
fi

TARGET_DIR="$DIR/runtime/node"
TARGET_BIN="$TARGET_DIR/bin/node"
if [ "$FORCE" -ne 1 ] && [ -x "$TARGET_BIN" ] && [ "$("$TARGET_BIN" -v 2>/dev/null || true)" = "$VERSION" ]; then
  echo "内置 Node.js 已是 $VERSION：$TARGET_BIN"
  exit 0
fi

NAME="node-$VERSION-linux-$ARCH"
URL="$MIRROR/$VERSION/$NAME.tar.xz"
SHASUMS_URL="$MIRROR/$VERSION/SHASUMS256.txt"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

fetch() {
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL --retry 3 --connect-timeout 15 -o "$2" "$1"
  elif command -v wget >/dev/null 2>&1; then
    wget -q -O "$2" "$1"
  else
    echo "需要 curl 或 wget 下载 Node.js 运行时" >&2
    exit 1
  fi
}

echo "下载 Node.js $VERSION（linux-$ARCH）…"
fetch "$URL" "$TMP/$NAME.tar.xz"
fetch "$SHASUMS_URL" "$TMP/SHASUMS256.txt"

EXPECTED="$(awk -v f="$NAME.tar.xz" '$2 == f { print $1 }' "$TMP/SHASUMS256.txt" | head -n 1)"
if [ -z "$EXPECTED" ]; then
  echo "SHASUMS256.txt 中未找到 $NAME.tar.xz 的校验值" >&2
  exit 1
fi
ACTUAL="$(sha256sum "$TMP/$NAME.tar.xz" | awk '{ print $1 }')"
if [ "$ACTUAL" != "$EXPECTED" ]; then
  echo "SHA-256 校验失败：期望 $EXPECTED，实际 $ACTUAL" >&2
  exit 1
fi
echo "SHA-256 校验通过"

tar --no-same-owner --no-same-permissions --touch -xJf "$TMP/$NAME.tar.xz" -C "$TMP" "$NAME/bin/node" "$NAME/LICENSE"
mkdir -p "$TARGET_DIR/bin"
install -m 755 "$TMP/$NAME/bin/node" "$TARGET_BIN.new"
install -m 644 "$TMP/$NAME/LICENSE" "$TARGET_DIR/LICENSE"
mv -f "$TARGET_BIN.new" "$TARGET_BIN"
printf '%s\n' "$VERSION" > "$TARGET_DIR/VERSION"

echo "已安装内置 Node.js 18：$TARGET_BIN（$("$TARGET_BIN" -v)，$(( $(stat -c %s "$TARGET_BIN") / 1024 / 1024 )) MB）"

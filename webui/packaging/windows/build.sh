#!/usr/bin/env bash
# 构建 PickTV WebUI Windows 便携版 zip。
# 在 Linux 上交叉打包：下载 Windows 版 Node.js 18 / mpv / ffmpeg 到 cache/，
# 与 webui 源码（server.js、src/、public/）组装后用 7z 压成 zip。
#
# 用法: ./packaging/windows/build.sh [--skip-download]
#   --skip-download   复用 cache/ 中已下载的运行时（校验失败时仍会重新下载）
#
# 产物: packaging/windows/picktv-webui-<版本>-windows-x64.zip
set -euo pipefail

WEBUI_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PKG_DIR="$WEBUI_DIR/packaging/windows"
CACHE_DIR="$PKG_DIR/cache"
SKIP_DOWNLOAD=0
[ "${1:-}" = "--skip-download" ] && SKIP_DOWNLOAD=1

APP_VERSION="$(node -p "require('$WEBUI_DIR/package.json').version")"
APP_NAME="picktv-webui-$APP_VERSION-windows-x64"
STAGE_ROOT="$(mktemp -d)"
trap 'rm -rf "$STAGE_ROOT"' EXIT

NODE_VERSION="v18.20.8"
NODE_FILE="node-$NODE_VERSION-win-x64.zip"
NODE_URL="https://nodejs.org/dist/$NODE_VERSION/$NODE_FILE"
NODE_SHA_URL="https://nodejs.org/dist/$NODE_VERSION/SHASUMS256.txt"
FFMPEG_URL="https://github.com/BtbN/FFmpeg-Builds/releases/latest/download/ffmpeg-master-latest-win64-gpl.zip"
FFMPEG_FILE="ffmpeg-master-latest-win64-gpl.zip"

mkdir -p "$CACHE_DIR"

fetch() {
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL --retry 3 --connect-timeout 15 -L -o "$2" "$1"
  elif command -v wget >/dev/null 2>&1; then
    wget -q -O "$2" "$1"
  else
    echo "需要 curl 或 wget" >&2
    exit 1
  fi
}

echo "== 1/5 准备 Windows 运行时 =="
if [ "$SKIP_DOWNLOAD" -ne 1 ] || [ ! -f "$CACHE_DIR/$NODE_FILE" ]; then
  echo "下载 Node.js $NODE_VERSION（win-x64）…"
  fetch "$NODE_URL" "$CACHE_DIR/$NODE_FILE"
  fetch "$NODE_SHA_URL" "$CACHE_DIR/SHASUMS256.txt"
fi
( cd "$CACHE_DIR" && grep " $NODE_FILE\$" SHASUMS256.txt | sha256sum -c - >/dev/null ) \
  || { echo "Node.js zip 校验失败，请删除 cache/ 后重试" >&2; exit 1; }

if [ "$SKIP_DOWNLOAD" -ne 1 ] || [ ! -f "$CACHE_DIR/mpv-x86_64.7z" ]; then
  MPV_URL="$(fetch "https://sourceforge.net/projects/mpv-player-windows/rss?path=/64bit" /dev/stdout \
    | grep -o 'https://[^"<]*/64bit/mpv-x86_64-[0-9][^"<]*\.7z/download' | head -n 1 || true)"
  [ -n "$MPV_URL" ] || { echo "无法从 SourceForge 获取 mpv 下载地址" >&2; exit 1; }
  echo "下载 mpv：$MPV_URL"
  fetch "$MPV_URL" "$CACHE_DIR/mpv-x86_64.7z"
fi

if [ "$SKIP_DOWNLOAD" -ne 1 ] || [ ! -f "$CACHE_DIR/$FFMPEG_FILE" ]; then
  echo "下载 ffmpeg（BtbN win64 GPL）…"
  fetch "$FFMPEG_URL" "$CACHE_DIR/$FFMPEG_FILE"
fi

echo "== 2/5 解包运行时 =="
APP_DIR="$STAGE_ROOT/$APP_NAME"
mkdir -p "$APP_DIR/runtime/node/bin" "$APP_DIR/runtime/mpv" "$APP_DIR/runtime/ffmpeg" "$APP_DIR/data"

# Node.js：zip 内为 node-v18.20.8-win-x64/node.exe
NODE_TMP="$STAGE_ROOT/node-unzip"
mkdir -p "$NODE_TMP"
unzip -q -o "$CACHE_DIR/$NODE_FILE" -d "$NODE_TMP"
install -m 755 "$NODE_TMP/${NODE_FILE%.zip}/node.exe" "$APP_DIR/runtime/node/bin/node.exe"
install -m 644 "$NODE_TMP/${NODE_FILE%.zip}/LICENSE" "$APP_DIR/runtime/node/LICENSE" 2>/dev/null \
  || install -m 644 "$(find "$NODE_TMP" -maxdepth 2 -name LICENSE | head -n 1)" "$APP_DIR/runtime/node/LICENSE"
printf '%s\n' "$NODE_VERSION" > "$APP_DIR/runtime/node/VERSION"

# mpv：7z 内含 mpv.exe（shinchiro 64bit 构建）
MPV_TMP="$STAGE_ROOT/mpv-unzip"
mkdir -p "$MPV_TMP"
7z x -y -o"$MPV_TMP" "$CACHE_DIR/mpv-x86_64.7z" >/dev/null
MPV_EXE="$(find "$MPV_TMP" -name 'mpv.exe' | head -n 1)"
[ -n "$MPV_EXE" ] || { echo "mpv 7z 中未找到 mpv.exe" >&2; exit 1; }
install -m 755 "$MPV_EXE" "$APP_DIR/runtime/mpv/mpv.exe"

# ffmpeg：zip 内 bin/ffmpeg.exe bin/ffprobe.exe
FFMPEG_TMP="$STAGE_ROOT/ffmpeg-unzip"
mkdir -p "$FFMPEG_TMP"
unzip -q -o "$CACHE_DIR/$FFMPEG_FILE" -d "$FFMPEG_TMP"
install -m 755 "$(find "$FFMPEG_TMP" -name ffmpeg.exe | head -n 1)" "$APP_DIR/runtime/ffmpeg/ffmpeg.exe"
install -m 755 "$(find "$FFMPEG_TMP" -name ffprobe.exe | head -n 1)" "$APP_DIR/runtime/ffmpeg/ffprobe.exe"

echo "== 3/5 复制源码与启动器 =="
cp "$WEBUI_DIR/server.js" "$WEBUI_DIR/package.json" "$APP_DIR/"
cp -r "$WEBUI_DIR/src" "$APP_DIR/src"
cp -r "$WEBUI_DIR/public" "$APP_DIR/public"
# 启动器统一转成 CRLF（Windows 记事本/cmd 友好）；.vbs 保持 ASCII + LF 即可
sed 's/\r$//; s/$/\r/' "$PKG_DIR/PickTV-WebUI.bat" > "$APP_DIR/PickTV-WebUI.bat"
sed 's/\r$//; s/$/\r/' "$PKG_DIR/Install-TV开机自启.bat" > "$APP_DIR/Install-TV开机自启.bat"
sed 's/\r$//; s/$/\r/' "$PKG_DIR/Uninstall-TV开机自启.bat" > "$APP_DIR/Uninstall-TV开机自启.bat"
sed 's/\r$//' "$PKG_DIR/PickTV-TV.vbs" > "$APP_DIR/PickTV-TV.vbs"
cp "$PKG_DIR/set-tv-settings.js" "$APP_DIR/"
cp "$PKG_DIR/README-Windows.md" "$APP_DIR/"
cp "$WEBUI_DIR/LICENSE.md" "$APP_DIR/" 2>/dev/null || true

echo "== 4/5 冒烟验证（本机 node 模拟 Windows 路径检查）=="
node -e "
const path = require('path');
const fs = require('fs');
const root = process.argv[1];
const need = [
  'server.js', 'package.json', 'PickTV-WebUI.bat', 'PickTV-TV.vbs',
  'set-tv-settings.js', 'Install-TV开机自启.bat', 'Uninstall-TV开机自启.bat',
  'README-Windows.md',
  'runtime/node/bin/node.exe', 'runtime/mpv/mpv.exe',
  'runtime/ffmpeg/ffmpeg.exe', 'runtime/ffmpeg/ffprobe.exe',
];
for (const f of need) {
  if (!fs.existsSync(path.join(root, f))) { console.error('缺少 ' + f); process.exit(1); }
}
for (const dir of ['src', 'public']) {
  if (!fs.existsSync(path.join(root, dir))) { console.error('缺少 ' + dir + '/'); process.exit(1); }
}
console.log('打包内容完整');
" "$APP_DIR"

echo "== 5/5 压缩 zip =="
OUT="$PKG_DIR/$APP_NAME.zip"
rm -f "$OUT"
( cd "$STAGE_ROOT" && 7z a -tzip -mx=9 "$OUT" "$APP_NAME" >/dev/null )
echo "产物：$OUT（$(du -h "$OUT" | awk '{print $1}')）"

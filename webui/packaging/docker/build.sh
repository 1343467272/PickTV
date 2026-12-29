#!/usr/bin/env bash
# 构建 PickTV WebUI 浏览器本地解码镜像，并导出可 docker load 的压缩归档。
# 用法:
#   DOCKER=docker ./build.sh
#   NODE_MIRROR=https://npmmirror.com/mirrors/node ./build.sh
#   PLATFORM=linux/arm64 ./build.sh
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WEBUI_DIR="$(cd "$HERE/../.." && pwd)"
DOCKER="${DOCKER:-docker}"
IMAGE="${IMAGE:-picktv-webui:1.0.0}"
PLATFORM="${PLATFORM:-linux/amd64}"
ARCHIVE="${ARCHIVE:-$HERE/picktv-webui-1.0.0-docker.tar.gz}"

ARGS=(build --platform "$PLATFORM" -t "$IMAGE")
# Docker 默认就是 docker 格式；Podman 默认输出 OCI 会忽略 HEALTHCHECK，显式指定 docker 格式。
case "$(basename "$DOCKER")" in
  podman) ARGS+=(--format docker) ;;
esac
if [ -n "${NODE_MIRROR:-}" ]; then
  ARGS+=(--build-arg "NODE_MIRROR=${NODE_MIRROR}")
fi
if [ -n "${HTTP_PROXY:-}${http_proxy:-}" ] || [ -n "${HTTPS_PROXY:-}${https_proxy:-}" ]; then
  echo "提示：Docker 构建会自动传递宿主机的代理环境变量。" >&2
fi

echo "构建 $IMAGE（$PLATFORM）…"
(cd "$WEBUI_DIR" && "$DOCKER" "${ARGS[@]}" .)

echo "导出 $ARCHIVE …"
"$DOCKER" save "$IMAGE" | gzip -9 > "$ARCHIVE"
( cd "$(dirname "$ARCHIVE")" && sha256sum "$(basename "$ARCHIVE")" > "$(basename "$ARCHIVE").sha256" )
ls -lh "$ARCHIVE"
cat "$(basename "$ARCHIVE").sha256" 2>/dev/null || true

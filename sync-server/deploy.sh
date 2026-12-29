#!/usr/bin/env bash
# PickTV 自建历史同步服务器 —— Docker 一键部署脚本
#
# 用法:
#   ./deploy.sh                 # 构建镜像并启动（数据目录 ./data，不设令牌）
#   SYNC_TOKEN=mysecret ./deploy.sh   # 启用访问令牌
#   PORT=8080 ./deploy.sh       # 改宿主机端口
#
# 重复执行安全：镜像已存在会重建并重启容器，数据在 ./data 不会丢。

set -euo pipefail

cd "$(dirname "$0")"

PORT="${PORT:-9979}"
TOKEN="${SYNC_TOKEN:-}"
CONTAINER="picktv-sync"

if ! command -v docker >/dev/null 2>&1; then
  echo "[错误] 未检测到 docker，请先安装 Docker Engine" >&2
  exit 1
fi

# docker 命令需要 daemon socket 权限；没权限时提示用 sudo 或加组，而不是继续跑到一半失败
if ! docker info >/dev/null 2>&1; then
  echo "[错误] 当前用户无权访问 Docker daemon（docker.sock permission denied）" >&2
  echo "  临时方案: sudo ./deploy.sh" >&2
  echo "  永久方案: sudo usermod -aG docker \$USER 后重新登录" >&2
  exit 1
fi

mkdir -p data

# 停掉旧容器（存在才删，忽略报错）
docker rm -f "$CONTAINER" >/dev/null 2>&1 || true

echo "[1/3] 构建镜像 picktv-sync-server:latest ..."
docker build -t picktv-sync-server:latest .

echo "[2/3] 启动容器 ${CONTAINER}（宿主机端口 ${PORT}）..."
docker run -d \
  --name "$CONTAINER" \
  --restart unless-stopped \
  -p "${PORT}:9979" \
  -e PORT=9979 \
  -e TOKEN="${TOKEN}" \
  -e DATA_FILE=/data/history.json \
  -v "$(pwd)/data:/data" \
  picktv-sync-server:latest

echo "[3/3] 等待服务就绪 ..."
for i in $(seq 1 15); do
  if node -e "fetch('http://127.0.0.1:${PORT}/').then(r=>process.exit(r.ok?0:1)).catch(()=>process.exit(1))" 2>/dev/null; then
    echo
    echo "✅ 部署完成: http://$(hostname -I 2>/dev/null | awk '{print $1}' || echo '<服务器IP>'):${PORT}"
    [ -n "$TOKEN" ] && echo "   已启用令牌，App 内地址填: http://<服务器IP>:${PORT}?token=${TOKEN}"
    echo "   日志: docker logs -f ${CONTAINER}"
    echo "   数据: $(pwd)/data/history.json"
    exit 0
  fi
  sleep 1
done

echo "[警告] 服务未在 15 秒内就绪，请检查日志: docker logs ${CONTAINER}" >&2
exit 1

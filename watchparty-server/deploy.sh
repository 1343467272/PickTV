#!/usr/bin/env bash
# 一键部署 PickTV 一起看服务端
#
#   bash deploy.sh lan [LAN_IP]   # 局域网（默认，最省事）
#   bash deploy.sh public         # 公网域名 + Caddy 自动 HTTPS
#   bash deploy.sh sakurafrp      # SakuraFrp 三隧道
#
# 脚本会：加载预构建镜像、生成/补全 env（随机密钥）、拉取运行时镜像、启动 compose 并健康检查。
set -euo pipefail
cd "$(dirname "$0")"

MODE="${1:-lan}"
TAR="picktv-watchparty-server-linux-amd64-release.tar"
IMAGE="picktv-watchparty-server:release-amd64"
IMAGE_REGISTRY="${IMAGE_REGISTRY:-docker.m.daocloud.io}"

case "$MODE" in
  lan)       ENV_FILE=".env.lan";       COMPOSE="docker-compose.lan.yml";       RUNTIME="livekit" ;;
  public)    ENV_FILE=".env";           COMPOSE="docker-compose.yml";           RUNTIME="livekit caddy" ;;
  sakurafrp) ENV_FILE=".env.sakurafrp"; COMPOSE="docker-compose.sakurafrp.yml"; RUNTIME="livekit caddy" ;;
  *) echo "用法: bash deploy.sh [lan|public|sakurafrp]"; exit 2 ;;
esac

command -v docker >/dev/null || { echo "未找到 docker，请先安装 Docker 与 compose 插件"; exit 1; }
[ -f "$TAR" ] || { echo "缺少镜像包 $TAR"; exit 1; }

rnd() { openssl rand -hex "$1"; }
set_env() {
  local key="$1" value="$2"
  if grep -q "^${key}=" "$ENV_FILE" 2>/dev/null; then
    sed -i "s|^${key}=.*|${key}=${value}|" "$ENV_FILE"
  else
    printf '%s=%s\n' "$key" "$value" >> "$ENV_FILE"
  fi
}
get_env() { grep -m1 "^$1=" "$ENV_FILE" 2>/dev/null | cut -d= -f2- || true; }

detect_lan_ip() {
  local ip=""
  ip=$(ip -4 route get 1.1.1.1 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i=="src"){print $(i+1); exit}}') || true
  [ -n "$ip" ] || ip=$(hostname -I 2>/dev/null | awk '{print $1}')
  printf '%s' "$ip"
}

echo "==> 加载一起看服务镜像"
docker load -i "$TAR"

case "$MODE" in
  lan)
    [ -f "$ENV_FILE" ] || cp .env.lan.example "$ENV_FILE"
    LAN_IP="${2:-$(get_env LAN_IP)}"
    [ -n "$LAN_IP" ] || LAN_IP=$(detect_lan_ip)
    [ -n "$LAN_IP" ] || { echo "无法探测 LAN_IP，请执行: bash deploy.sh lan <服务器局域网IP>"; exit 1; }
    set_env LAN_IP "$LAN_IP"
    set_env IMAGE_REGISTRY "$IMAGE_REGISTRY"
    ;;
  public)
    [ -f "$ENV_FILE" ] || cp .env.example "$ENV_FILE"
    ;;
  sakurafrp)
    [ -f "$ENV_FILE" ] || cp .env.sakurafrp.example "$ENV_FILE"
    ;;
esac

if grep -q 'replace-with' "$ENV_FILE"; then
  echo "==> 生成随机密钥"
  set_env LIVEKIT_API_KEY "$(rnd 8)"
  set_env LIVEKIT_API_SECRET "$(rnd 32)"
  set_env CREATE_KEY "$(rnd 16)"
  set_env SESSION_SECRET "$(rnd 32)"
fi
set_env WATCHPARTY_IMAGE "$IMAGE"

check_placeholder() {
  if get_env "$1" | grep -q 'example\.com\|203\.0\.113'; then
    echo "请先在 $ENV_FILE 填写 $1（当前仍是示例值），然后重新运行。"; exit 1
  fi
}
case "$MODE" in
  public)
    for k in PARTY_DOMAIN LIVEKIT_DOMAIN ACME_EMAIL; do check_placeholder "$k"; done ;;
  sakurafrp)
    for k in SAKURA_PUBLIC_HOST SAKURA_NODE_IP SAKURA_WEB_PORT SAKURA_RTC_UDP_PORT SAKURA_RTC_TCP_PORT; do check_placeholder "$k"; done ;;
esac

echo "==> 校验 compose 配置"
docker compose --env-file "$ENV_FILE" -f "$COMPOSE" config >/dev/null

echo "==> 拉取运行时镜像: $RUNTIME"
docker compose --env-file "$ENV_FILE" -f "$COMPOSE" pull $RUNTIME

echo "==> 启动服务"
docker compose --env-file "$ENV_FILE" -f "$COMPOSE" up -d --no-build

case "$MODE" in
  lan)       HEALTH="http://$LAN_IP:8080/healthz" ;;
  public)    HEALTH="https://$(get_env PARTY_DOMAIN)/healthz" ;;
  sakurafrp) HEALTH="http://127.0.0.1:18080/healthz" ;;
esac
echo "==> 健康检查 $HEALTH"
for _ in $(seq 1 30); do
  if curl -fsS --max-time 3 "$HEALTH" >/dev/null 2>&1; then
    echo "一起看服务已就绪。"
    echo "CREATE_KEY（房主建房用）= $(get_env CREATE_KEY)"
    [ "$MODE" = "lan" ] && echo "服务器地址 = http://$LAN_IP:8080"
    exit 0
  fi
  sleep 2
done

echo "健康检查未通过，最近日志："
docker compose --env-file "$ENV_FILE" -f "$COMPOSE" logs --tail 50 $RUNTIME
exit 1

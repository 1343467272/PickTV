# SakuraFrp 部署共同观影服务

该模式用于没有公网 IPv4 的 Linux 服务器。SakuraFrp 只转发房间控制、聊天和 LiveKit 语音，影片流仍由每台 Android 设备从各自配置的站点直接获取。

## 1. 网络拓扑

三条隧道必须创建在同一个 SakuraFrp 节点，并使用固定远程端口：

| 隧道 | 类型 | SakuraFrp 远程端口 | 本地地址 | 用途 |
| --- | --- | --- | --- | --- |
| Web | TCP + 自动 HTTPS | `SAKURA_WEB_PORT` | `127.0.0.1:18080` | REST、聊天、LiveKit WebSocket 信令 |
| RTC UDP | UDP | `SAKURA_RTC_UDP_PORT` | `SAKURA_LOCAL_IP:SAKURA_RTC_UDP_PORT` | 首选语音媒体 |
| RTC TCP | TCP | `SAKURA_RTC_TCP_PORT` | `SAKURA_LOCAL_IP:SAKURA_RTC_TCP_PORT` | UDP 被封锁时的媒体回退 |

Web 隧道的远程端口可以与本地 `18080` 不同。两条 RTC 隧道的远程端口必须分别与 LiveKit 本地监听端口完全相同，否则 LiveKit 广播给客户端的 ICE 地址不可达。三个远程端口必须互不冲突，不要为 RTC 隧道启用访问认证或自动 HTTPS。

房间 API、LiveKit 信令和本地网关只监听回环地址。LiveKit RTC 会监听服务器网络接口，因此 RTC 隧道必须填写服务器实际的固定局域网 IPv4，即 `SAKURA_LOCAL_IP`，不能填写 `127.0.0.1`。frpc 主动连接 SakuraFrp 节点，无需在路由器或云安全组配置端口转发；防火墙可以继续拒绝来自其他局域网设备的 RTC 入站连接。

## 2. 创建隧道和域名

1. 在 SakuraFrp 面板选择一个允许 TCP、UDP 和固定远程端口的节点。
2. 创建 Web TCP 隧道，本地 IP 为 `127.0.0.1`，本地端口为 `18080`，记录远程端口。
3. 创建 RTC UDP 和 RTC TCP 隧道。本地 IP 填服务器固定局域网 IPv4，分别选定两个不同的远程端口，并把各自本地端口设置为相同数字。
4. 将 `party.example.com` CNAME 到面板显示的节点域名，确认其 IPv4 是该节点公网 IPv4。
5. 为 Web 隧道启用 frpc 自动 HTTPS。使用自有域名时，将可信证书保存为 `party.example.com.crt`，私钥保存为 `party.example.com.key`；文件名必须与域名一致。也可以使用 SakuraFrp 子域绑定提供的 `nyat.app` 域名和证书。

公开地址将包含 Web 远程端口，例如 `https://party.example.com:23450`。Android 不接受公网明文 HTTP 或自签名证书。

SakuraFrp 节点迁移可能改变公网 IP 或端口。迁移后必须同步修改 Compose 和 systemd 环境文件，再重启 LiveKit 与 frpc；只修改 DNS 不足以更新 LiveKit ICE 地址。

## 3. 启动 Docker 服务

加载预构建的 Watch Party 镜像，然后创建配置：

```bash
cd watchparty-server
docker load -i picktv-watchparty-server-linux-amd64-release.tar
cp .env.sakurafrp.example .env.sakurafrp
chmod 600 .env.sakurafrp
openssl rand -hex 8
openssl rand -hex 32
```

编辑 `.env.sakurafrp`：

- `SAKURA_PUBLIC_HOST` 只填写域名，不包含协议、端口或路径。
- `SAKURA_NODE_IP` 填写三条隧道所在节点的公网 IPv4，不能填写域名。
- `SAKURA_LOCAL_IP` 填写 Linux 服务器的固定局域网 IPv4，可用 `ip -4 route get 1.1.1.1` 查看 `src` 后的地址。
- 三个端口填写面板中保留的固定远程端口。
- `WATCHPARTY_IMAGE` 必须与 `docker load` 输出的标签一致。
- `LIVEKIT_API_SECRET` 和 `SESSION_SECRET` 至少 32 个字符，所有密钥必须独立生成。

渲染配置并启动：

```bash
docker compose --env-file .env.sakurafrp -f docker-compose.sakurafrp.yml config
docker compose --env-file .env.sakurafrp -f docker-compose.sakurafrp.yml pull livekit gateway
docker compose --env-file .env.sakurafrp -f docker-compose.sakurafrp.yml up -d --no-build
docker compose --env-file .env.sakurafrp -f docker-compose.sakurafrp.yml ps
curl --fail http://127.0.0.1:18080/healthz
```

本地 Caddy 将 `/rtc` 路由到 LiveKit，其余路径路由到房间服务。不要在 SakuraFrp 中只穿透 `8080/tcp`：这样虽然可能创建房间和发送聊天，但 LiveKit 信令和 WebRTC 语音不会完整工作。

## 4. 安装 frpc systemd 服务

从 SakuraFrp 面板下载当前 Linux 架构对应的官方 frpc，按面板给出的 MD5 校验后安装：

```bash
sudo install -m 0755 frpc /usr/local/bin/frpc
/usr/local/bin/frpc -v
sudo useradd --system --home-dir /nonexistent --shell /usr/sbin/nologin picktv-frpc
sudo install -d -o root -g picktv-frpc -m 0750 /etc/picktv-watchparty/frpc
sudo install -d -o root -g root -m 0755 /usr/local/libexec/picktv-watchparty
sudo install -m 0755 deploy/check-sakurafrp.sh /usr/local/libexec/picktv-watchparty/check-sakurafrp.sh
sudo install -m 0644 deploy/picktv-sakurafrp.service /etc/systemd/system/picktv-sakurafrp.service
sudo install -m 0600 deploy/sakurafrp.env.example /etc/picktv-watchparty/sakurafrp.env
```

如果 `picktv-frpc` 用户已存在，`useradd` 会提示错误，可以继续后续步骤。将证书和私钥放入 frpc 工作目录，并只允许服务账户读取私钥：

```bash
sudo install -o root -g picktv-frpc -m 0644 party.example.com.crt /etc/picktv-watchparty/frpc/
sudo install -o root -g picktv-frpc -m 0640 party.example.com.key /etc/picktv-watchparty/frpc/
```

编辑 `/etc/picktv-watchparty/sakurafrp.env`。`SAKURA_FRPC_STARTUP` 的格式为 `访问密钥:Web隧道ID,UDP隧道ID,TCP隧道ID`，其余值必须与 `.env.sakurafrp` 相同。SakuraFrp 面板中两条 RTC 隧道的本地 IP 必须填写 `SAKURA_LOCAL_IP`。访问密钥不要写入仓库、截图或 Docker 环境。

启动 frpc：

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now picktv-sakurafrp
sudo systemctl status picktv-sakurafrp --no-pager
sudo journalctl -u picktv-sakurafrp -n 100 --no-pager
```

systemd 会在启动 frpc 前检查本地 API、LiveKit 监听端口、DNS 和节点 IPv4。证书续期后执行 `sudo systemctl restart picktv-sakurafrp` 让 frpc 重新加载证书。

## 5. 外网验收

frpc 显示三条隧道启动成功后，从服务器执行完整检查：

```bash
sudo sh -c 'set -a; . /etc/picktv-watchparty/sakurafrp.env; set +a; exec /usr/local/libexec/picktv-watchparty/check-sakurafrp.sh --external'
curl --fail https://party.example.com:23450/healthz
```

在 PickTV“一起看”中填写完整地址 `https://party.example.com:23450`，再用两台位于不同网络的设备验证：

1. 创建和加入房间，发送文字聊天并执行播放、暂停和跳转。
2. 两端主动开麦，确认 LiveKit 使用 UDP 候选且声音双向可达。
3. 在一端网络中阻断 UDP，重新加入后确认语音通过 ICE/TCP 恢复。
4. 重启 frpc，确认客户端自动重连且聊天与播放状态恢复。

本地检查只能证明 LiveKit 正在监听，无法证明 SakuraFrp UDP 数据面可达。最终必须使用跨网络真机或 LiveKit connection test 检查 `udp` 和 `tcp` ICE candidate。

## 6. 日志和故障排查

```bash
docker compose --env-file .env.sakurafrp -f docker-compose.sakurafrp.yml logs --tail=200 gateway livekit watchparty
sudo journalctl -u picktv-sakurafrp -f
sudo ss -lntup | grep -E ':(18080|7880|23451|23452)'
```

- HTTPS 证书错误：检查 frpc 工作目录中的证书文件名、有效期、完整链和域名 SAN，然后重启 frpc。
- `/healthz` 正常但无法加入语音：检查 `/rtc` 是否到达 LiveKit，以及 `LIVEKIT_URL` 是否为同一个公开 `wss://域名:Web端口`。
- 可以加入但没有声音：检查 `SAKURA_NODE_IP`、RTC 远程/本地端口是否一致，并确认 UDP/TCP 隧道在线。
- 只有部分网络没有声音：确认 RTC TCP 隧道存在；若 TCP 也被封锁，需要额外部署 TURN/TLS，本模板不包含该模式。
- systemd 启动前检查失败：先启动 Docker Compose，再核对两个环境文件中的域名、节点 IP 和端口是否一致。

## 7. 两隧道免费模式

免费账户只有两条隧道时，可以只启用 Web TCP 和 RTC UDP。房间同步、文字聊天和允许 UDP 的网络中的语音仍可使用，但封锁 UDP 的蜂窝、校园或公司网络将无法语音通话。

此降级方式不提供 TCP 媒体回退，不能作为可靠语音部署。保留 Compose 中的本地 TCP 监听不会产生额外 SakuraFrp 隧道流量，但 frpc 启动参数中只能填写 Web 和 UDP 两个隧道 ID，外网验收时应明确记录 TCP candidate 不可达。

停止服务：

```bash
sudo systemctl disable --now picktv-sakurafrp
docker compose --env-file .env.sakurafrp -f docker-compose.sakurafrp.yml down
```

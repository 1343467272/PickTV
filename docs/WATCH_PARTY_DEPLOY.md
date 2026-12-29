# Ubuntu 部署共同观影服务

## 一键部署（推荐）

把 `picktv-watchparty-server-linux-amd64-release.tar` 与 `deploy.sh` 放在 `watchparty-server` 目录，脚本会自动加载镜像、生成随机密钥、探测局域网 IP、拉取运行时镜像、启动 compose 并做健康检查：

```bash
cd watchparty-server
bash deploy.sh lan                 # 自动探测局域网 IP
bash deploy.sh lan 192.168.1.20    # 手动指定局域网 IP
# 公网：先在 .env 填好域名，再执行 bash deploy.sh public
# SakuraFrp：先在 .env.sakurafrp 填好地址，再执行 bash deploy.sh sakurafrp
```

下面的手动步骤保留用于排查问题。

## 局域网快速测试

局域网模式仅用于可信内网。它不启动 Caddy，房间 API 使用 HTTP，LiveKit 信令使用 WebSocket；语音媒体仍使用加密的 WebRTC。不要把这些端口直接映射到公网。

Linux 服务器应使用固定 DHCP 租约，并与手机、电视位于同一网段。先确认服务器局域网 IPv4：

```bash
ip -4 route get 1.1.1.1
```

将 `picktv-watchparty-server-linux-amd64-release.tar`、`docker-compose.lan.yml` 和 `.env.lan.example` 放到 `watchparty-server` 目录。正式版 Watch Party 镜像同时用于公网、SakuraFrp 和局域网部署；LiveKit 配置已内嵌在 LAN Compose 中，不依赖额外 YAML 文件。先加载预构建镜像，再复制配置并把 `LAN_IP` 改为上一步显示的源地址：

```bash
cd watchparty-server
docker load -i picktv-watchparty-server-linux-amd64-release.tar
cp .env.lan.example .env.lan
openssl rand -hex 8
openssl rand -hex 32
```

将第一个随机值用作 `LIVEKIT_API_KEY`，分别生成并填写 `LIVEKIT_API_SECRET`、`CREATE_KEY` 和 `SESSION_SECRET`。其中 `LIVEKIT_API_SECRET` 与 `SESSION_SECRET` 至少 32 个字符。然后启动局域网服务：

```bash
docker compose --env-file .env.lan -f docker-compose.lan.yml config
docker compose --env-file .env.lan -f docker-compose.lan.yml pull livekit
docker compose --env-file .env.lan -f docker-compose.lan.yml up -d --no-build
docker compose --env-file .env.lan -f docker-compose.lan.yml ps
curl --fail http://192.168.1.10:8080/healthz
```

Linux 服务器不会下载 Go 依赖或构建源码。LAN 模板默认使用 `picktv-watchparty-server:release-amd64`，并只通过 `docker.m.daocloud.io` 拉取 LiveKit；该地址可在 `.env.lan` 中用 `IMAGE_REGISTRY` 替换。显式镜像前缀会绕过 Docker daemon 中失效的 `registry-mirrors`；例如 `registry.linkease.net` 返回 403 时，不需要修改 Docker daemon 配置。`WATCHPARTY_IMAGE` 必须与 `docker load` 输出的镜像标签一致。

旧版局域网部署若仍配置 `picktv-watchparty-server:lan-amd64`，升级时将 `.env.lan` 中的 `WATCHPARTY_IMAGE` 改为 `picktv-watchparty-server:release-amd64` 后重新执行 `docker compose up -d --no-build`。SQLite 数据卷和房间数据无需迁移；旧镜像归档可以保留，但不再发布新的 `lan-amd64` 标签。

LAN Compose 使用 Linux host 网络，使 LiveKit 能直接公布 `LAN_IP` 并接收 WebRTC UDP。服务器防火墙需开放：

```bash
sudo ufw allow 8080/tcp
sudo ufw allow 7880/tcp
sudo ufw allow 7881/tcp
sudo ufw allow 3478/udp
sudo ufw allow 50000:50100/udp
```

先在同一 Wi-Fi 的手机浏览器访问 `http://LAN_IP:8080/healthz`。成功后，在 PickTV“一起看”中填写 `http://LAN_IP:8080`；房主还需填写 `.env.lan` 中的 `CREATE_KEY`。各端应使用相同站点配置，并依次验证建房/加入、房主授权两名成员、成员交替播放暂停/跳转/换集、文字聊天、默认静音、主动开麦和断线重连。最后操作的授权成员应显示为“同步中”，其他授权成员仍显示“可控制”。

服务端会删除连续暂停 30 分钟的房间；暂停期间聊天、语音、跳转或换集不会续期。无人在线仍按 10 分钟回收，两个期限以先到者为准。自动关闭事件的原因为 `playback_idle`，删除包含 SQLite 中的成员、授权和聊天记录。

查看日志或停止服务：

```bash
docker compose --env-file .env.lan -f docker-compose.lan.yml logs -f livekit watchparty
docker compose --env-file .env.lan -f docker-compose.lan.yml down
```

Android 仅允许回环、链路本地、私网 IP 以及局域网主机名（如 `nas`、`nas.local`）使用 HTTP；公网 IP 与域名仍必须使用 HTTPS。客户端输入服务器地址时可省略协议头，局域网地址会自动补 `http://`，其余补 `https://`。跨公网或跨网络验收请使用下面的生产部署方式。

服务器没有公网 IPv4 时，可以使用 SakuraFrp 三隧道模式。该模式将 API、WebSocket 信令和 WebRTC 媒体分别穿透，部署步骤见 [WATCH_PARTY_SAKURAFRP.md](WATCH_PARTY_SAKURAFRP.md)。只穿透 `8080/tcp` 无法提供语音通话。

## 1. 准备域名和主机

建议 Ubuntu 24.04 LTS、Docker Engine 27+ 和 Compose v2。在包含 `docker-compose.yml`、`deploy/` 和 `.env.example` 的服务端源码目录或发布包中执行下列命令。为同一公网 IPv4 创建两个直接解析的 A 记录：`party.example.com` 用于房间 API，`livekit.example.com` 用于 LiveKit HTTPS/WSS。两个记录都生效后再启动 Caddy，以便自动签发证书。

50 人默认静音、少量成员同时说话的起步配置为 4 vCPU、8 GB 内存、100 Mbps 对称带宽。音频带宽随同时开麦人数和订阅人数增长；若 10 人以约 40 Kbps 发布音频，SFU 出站约为 `10 x 49 x 40 Kbps`，即约 20 Mbps，另需预留协议和重传余量。大量成员同时开麦时应提高带宽并实测。

此服务不能放在仅代理 HTTP/TCP 的 CDN 后面。Caddy 只代理 API 和信令；WebRTC 媒体必须让客户端直接访问 UDP 3478、UDP 50000-50100 或 TCP 7881。

## 2. 防火墙

```bash
sudo ufw allow 22/tcp
sudo ufw allow 80/tcp
sudo ufw allow 443/tcp
sudo ufw allow 443/udp
sudo ufw allow 7881/tcp
sudo ufw allow 3478/udp
sudo ufw allow 50000:50100/udp
sudo ufw enable
```

云厂商安全组也必须开放相同端口。主机位于 NAT 后时还需配置端口映射；多层 NAT 或严格企业网络建议另行配置 LiveKit TURN/TLS 5349。

## 3. 配置并启动

```bash
cd watchparty-server
cp .env.example .env
# 依次生成 LIVEKIT_API_KEY、LIVEKIT_API_SECRET、CREATE_KEY、SESSION_SECRET
openssl rand -hex 8
openssl rand -hex 32
openssl rand -hex 16
openssl rand -hex 32
# 将域名、ACME 邮箱及四个随机值填入 .env 对应字段
docker compose config
docker compose up -d --build
```

`LIVEKIT_API_SECRET` 和 `SESSION_SECRET` 必须使用独立的至少 32 个随机字符；`CREATE_KEY` 只发给允许创建房间的人。不要把 `.env` 提交到 Git，也不要在客户端保存 LiveKit API Secret 或会话密钥。上面的 `--build` 适用于从源码构建；若已通过 `docker load` 导入与 `WATCHPARTY_IMAGE` 一致的预构建镜像，使用 `docker compose up -d --no-build`。

检查状态：

```bash
docker compose ps
curl --fail https://party.example.com/healthz
docker compose logs --tail=100 watchparty livekit caddy
```

Compose 已为每个容器设置 `20 MB x 5` 的日志轮转。SQLite 位于命名卷 `watchparty-data`，使用 WAL 模式。

## 4. Android 配置

打开 PickTV 首页的“一起看”，服务器地址填写 `https://party.example.com`，设置昵称。需要建房的设备再填写 `CREATE_KEY`；它由 Android Keystore 加密保存。创建时可选填六位自定义房间码，留空则随机生成；若已被占用会提示更换。加入成员只需服务器地址、昵称和六位房间码，也可扫描或打开 `picktv://party?server=...&room=...` 邀请。房间码允许 `ABCDEFGHJKLMNPQRSTUVWXYZ0123456789`，不使用字母 `I` 和 `O`。

建房页“向房间成员共享片源配置”默认开启。开启后，当前 HTTP/HTTPS 点播和直播配置 URL（包括查询参数）会对所有成功加入的成员可见，并以明文保存在 SQLite；不会共享 Cookie、请求头、插件凭据、Keystore 密文或解析后视频地址。本机 `file://`、`assets://`、`content://`、localhost 和回环地址不会上传。公网使用时必须配置可信 HTTPS，且应把六位房间码仅发给可信成员。

多人播放控制必须先升级服务端，再安装新版 APK。升级会自动创建 `playback_controllers` 关联表，并把活动房间原有的 `controller_id` 加入授权集合，不需要手工迁移 SQLite。新版客户端连接旧服务端时仍可按原单控制者模式播放，但房主管理菜单中的多人授权接口不可用。

片源共享同样要求服务端先升级：启动迁移会为 `rooms` 自动增加 `source_bundle_json`，旧活动房间保持未共享状态，不需要手工修改数据库。

首次加入语音默认静音。只有用户主动开麦时应用才请求录音权限。

## 5. 备份、升级与回滚

升级前先备份 SQLite 卷：

```bash
docker compose stop watchparty
docker run --rm -v picktv-watchparty_watchparty-data:/data -v "$PWD":/backup alpine:3.22.1 tar czf /backup/watchparty-data.tgz -C /data .
docker compose start watchparty
```

升级时固定并审核 `Dockerfile` 与 `docker-compose.yml` 中的新版本，然后执行：

```bash
docker compose pull
docker compose build --pull watchparty
docker compose up -d
curl --fail https://party.example.com/healthz
```

回滚时恢复原 Git 提交并重新 `docker compose up -d --build`。若数据库迁移不向后兼容，先停止 `watchparty`，清空目标卷内容后从 `watchparty-data.tgz` 恢复；不要在服务运行时直接复制 WAL 文件。

## 6. 网络与负载验收

使用 LiveKit 官方 `lk load-test` 从不同网络运行加入和发布场景，验证 50 个订阅者、默认静音以及预期的同时开麦人数。测试时同时观察：

```bash
docker stats
docker compose logs -f livekit watchparty
```

至少覆盖家庭 Wi-Fi、蜂窝网络、Wi-Fi/蜂窝切换、后台/PiP、蓝牙耳机和拒绝麦克风权限。稳定网络下目标为播放偏差 P95 不超过 500 ms、重连后 3 秒内恢复同步、聊天通常 1 秒内到达。

## 7. TURN/TLS 说明

模板启用了 LiveKit 内置 TURN/UDP 3478，并保留 ICE/TCP 7881 作为 UDP 受限时的回退。若目标网络封锁除 443 外的所有出口，需为 LiveKit 配置独立的 `turn.example.com:5349` 证书和 `turn.tls_port`，或使用受支持的 TURN 服务。TURN 域名必须直连主机，不能经过普通 CDN；部署后用 LiveKit connection test 验证 relay candidate。

API 定义见 [WATCH_PARTY_OPENAPI.yaml](WATCH_PARTY_OPENAPI.yaml)，实时消息见 [WATCH_PARTY_PROTOCOL.md](WATCH_PARTY_PROTOCOL.md)。

## 8. 创建房间提示 connection closed

该提示**不是房间 API 失败**：房间已在服务端创建成功，失败发生在随后客户端连接 LiveKit 信令/媒体时。Android 端 LiveKit/WebRTC 在连接被关闭时返回 `connection closed`。

公网 HTTPS 部署先运行自检脚本，它会依次检查 DNS、房间 API、LiveKit 的 WSS 反代、端口发布和日志：

```bash
./deploy/check-public.sh .env
```

若自检出现 `communications error to 127.0.0.53#53: timed out`，说明**服务器本机 DNS（systemd-resolved stub）本身不可用**，而不是域名没建。先验证上游解析器：`dig @223.5.5.5 <域名> +short`；若上游可用，修复 `/etc/systemd/resolved.conf`（配置 `DNS=223.5.5.5 119.29.29.29`）或改用可用的 `/etc/resolv.conf` 后 `systemctl restart systemd-resolved`。DNS 不通时 Caddy 无法向 ACME 申请证书，客户端连 LiveKit 就会报 `connection closed`；同时 LiveKit 的 `use_external_ip` 也依赖 DNS/STUN。

排查顺序：

1. 服务端返回的 `livekitUrl` 必须能被手机直接访问，且局域网用 `ws://`、公网用 `wss://`。可在服务器执行 `docker compose --env-file .env.lan -f docker-compose.lan.yml exec watchparty env | grep LIVEKIT` 查看；局域网应形如 `ws://<固定私网IPv4>:7880`。
2. 放行 LiveKit 端口：`7880/tcp`（信令）、`7881/tcp` 与 `50000:50100/udp`（媒体）、`3478/udp`（TURN）。只放行 `8080` 会出现“建房成功但立即报错”。
3. 公网模式确认 Caddy 已按域名转发 LiveKit 的 WebSocket，且 `livekit.example.com` DNS/TLS 正常。
4. SakuraFrp 必须同时建立 Web 隧道与 RTC UDP/TCP 隧道；只穿透 `8080/tcp` 无法连接 LiveKit。
5. 修改 `.env` 后同时重启 `livekit` 与 `watchparty`，避免 watchparty 复用已失效的连接。

新版客户端会在提示中带上实际使用的 `livekitUrl` 与底层错误，便于确认是地址还是端口问题。

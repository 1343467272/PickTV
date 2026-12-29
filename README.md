# PickTV

PickTV 是基于 [FongMi/TV](https://github.com/FongMi/TV) 继续开发的播放器，提供 Android 手机（mobile）、Android TV（leanback）、Windows x64（WinUI）和 Linux 原生网页界面（WebUI）客户端，并支持在 Docker / 远程环境中使用 WebUI（浏览器本地解码）。本仓库包含当前维护版本的客户端、共同观影服务端、部署配置、协议文档和测试代码。

> 本项目不提供影视内容、账号或公共片源。请只添加自己有权访问的配置和媒体，并遵守所在地法律及内容服务条款。

## 主要功能

- 点播、直播、搜索、收藏、播放记录、字幕、弹幕和投屏。
- Android 内置 Node.js 运行时，可管理并运行本地 Node 服务（启动/停止/端口/日志/内置浏览器），支持从网络或本机文件导入项目，并可为项目开启“启动应用时自动启动”。
- Android 手机与 Android TV 独立界面，支持 `arm64-v8a` 和 `armeabi-v7a`。
- Windows 10/11 x64 客户端：`winui/`（WinUI 3 + mpv，与安卓版同版本号）。
- Linux 原生网页界面 / Docker 远程 WebUI 客户端：`webui/`（集成 Node.js 18 运行时，仅支持 `.js.md5` Node 点播源；默认使用本机 mpv 独立窗口原生播放 10bit/HDR；也可用 `--playback browser` 或附带的 Docker 镜像运行：点播源解析、弹幕匹配、历史与签名流代理都在服务端/容器；浏览器播放时服务端按需转码为 H.264/AAC HLS（优先 VAAPI 硬解硬编，失败回退 CPU，分片请求时生成、预取缓存，播放列表始终使用原片完整时长，因此进度条/续播/历史都是原片进度）；手机浏览器还可把播放交给外置 mpv 类 App——Android 16 用 mpv-android、iOS 18+ 用 Outplayer 直接拉取原始流，带入签名流地址、弹幕 ASS 字幕与续播位置）。
- 一起看：异地点播同步、多人播放控制、文字聊天、聊天消息小弹窗和 LiveKit 实时语音。
- 房主可授权多名成员控制；最后发出有效命令的授权成员成为当前同步设备。
- 房主可选择共享 HTTP/HTTPS 点播及直播配置 URL。加入端缺少对应站点时可自动导入配置，但不会共享 Cookie、请求头、凭据或最终视频地址。
- 加密设备迁移：可选择迁移片源、收藏、播放记录、偏好、Cookie、凭据及一起看配置。
- 一起看支持公网 HTTPS、可信局域网和 SakuraFrp 穿透部署。

一起看仅同步播放状态，视频仍由每台设备从各自配置的站点获取。服务端不转发、缓存或记录视频流。

## 环境要求

### Android 客户端

- JDK 21
- Android SDK 37
- Android `minSdk 24`
- Gradle Wrapper 9.4.1（首次构建会自动下载）

### 一起看服务端

- Linux `amd64`（预构建正式镜像）
- Docker Engine 27 或更新版本
- Docker Compose v2
- Go 1.25.1（仅在主机上直接运行服务端测试时需要；Docker 构建不要求主机安装 Go）
- 局域网部署需要固定私网 IPv4
- 公网部署需要域名、可信 TLS 证书和可用的 WebRTC UDP/TCP 端口

### Windows WinUI 客户端

- Windows 10 版本 1809（Build 17763）或更高版本，Windows 11 推荐
- .NET 8.0 SDK
- Windows App SDK 1.8
- Inno Setup 6（仅安装程序打包需要）

构建、发布与打包见 [Windows 构建指南](winui/BUILD_GUIDE_WINDOWS.md)。

### Linux WebUI 客户端 / Docker 远程模式

- 本机 mpv 模式：Linux 桌面会话、内置或系统 Node.js 18、`mpv`（建议 0.35+）、现代浏览器。
- Docker / 浏览器本地解码模式：Docker Engine（建议 27+）与 Compose v2 仅用于构建/运行镜像；容器镜像内置 Node.js 18、ffmpeg/ffprobe 与 Intel VAAPI 驱动，不需要 mpv 或桌面环境；浏览器播放默认为服务端按需转码（H.264/AAC，优先 VAAPI，需映射 `/dev/dri` 并加入 render 组，否则自动 CPU）。客户端浏览器需支持 HTML5 视频与 MSE（现代 Chrome / Edge / Firefox / Safari）。
- 外置 mpv 播放（Docker 模式可选）：服务端无需额外依赖，编码仍在客户端完成——Android 16 手机装 mpv-android（Chrome 通过 intent 唤起），iOS 18+ 装 Outplayer（通过 x-callback-url 唤起）；桌面浏览器只能复制流地址。

## 构建 Android APK

仓库默认不会保存本机 SDK 路径和签名文件。先在根目录创建 `local.properties`：

```properties
sdk.dir=/path/to/Android/Sdk
```

构建 arm64 调试版：

```bash
./gradlew :app:assembleMobileArm64_v8aDebug
./gradlew :app:assembleLeanbackArm64_v8aDebug
```

Release 构建默认开启 R8 和资源压缩。需要签名时，在 `local.properties` 增加以下本机配置；keystore 和该文件不得提交到仓库：

```properties
storeFile=/absolute/path/to/release.jks
keyAlias=your-key-alias
storePassword=your-store-password
```

然后构建：

```bash
./gradlew :app:assembleMobileArm64_v8aRelease
./gradlew :app:assembleLeanbackArm64_v8aRelease
```

Release APK 输出在 `app/build/outputs/apk/<mode><abi>/release/`，文件名分别为 `mobile-arm64_v8a.apk` 和 `leanback-arm64_v8a.apk`。应用不自动检查更新，安装和升级由使用者自行完成。

## 构建 Windows WinUI 客户端

`winui/` 是 WinUI 3 + mpv 的 Windows x64 客户端，版本号与安卓版保持一致（当前 5.5.20）。

```powershell
cd winui
# 首次构建前准备内置 mpv（约 790 MB，不随仓库分发）
powershell -ExecutionPolicy Bypass -File vendor-mpv-yaozhi.ps1
# 可选：下载内置 Node 运行时（缺失时回退到系统 Node）
powershell -ExecutionPolicy Bypass -File download-nodejs.ps1
# 自包含发布
dotnet publish PickTV.WinUI\PickTV.WinUI.csproj -c Release -p:Platform=x64 -r win-x64 --self-contained true -o publish\winui
```

发布目录已包含 mpv 运行库，可直接运行 `PickTV.WinUI.exe`；安装包使用 Inno Setup 6 生成，脚本为 `winui/packaging/PickTV-WinUI.iss`。

## 启动 Linux WebUI 客户端

`webui/` 是独立客户端，仅支持 `.js.md5` 形式的 Node 点播源，支持两种播放模式：

- **本机 mpv 模式（默认）**：只运行本机 WebUI 服务和 mpv，视频由 `mpv` 独立窗口原生解码，可正常播放 Linux 浏览器 / Waydroid 难以处理的 10bit HEVC 视频。
- **浏览器本地解码模式（Docker / 远程）**：WebUI 服务运行在 Docker 容器（或任意主机）中，点播源下载/解析、弹幕匹配、历史、收藏、一起看与签名流代理都在服务端；浏览器播放时服务端按需转码为 H.264/AAC 虚拟 HLS（VAAPI/CPU + 预取缓存，完整原片时长进度条），浏览器 `<video>/hls.js` 本地解码；关闭转码、直播或转码失败时回退原始 `/api/stream` 签名流。手机外置 mpv 始终直接拉原始流、不经过转码。容器镜像不需要 mpv 或桌面环境。

### 方式一：本机 mpv 模式

环境要求：内置 Node.js 18 运行时（已随 `webui/runtime/node/` 集成，缺失时可用 `webui/scripts/install-node.sh` 安装；或使用系统 Node.js 18+）、`mpv`（建议 0.35+）、现代浏览器。

```bash
cd webui
./start.sh                 # 默认 http://127.0.0.1:8095
# 或：node server.js --port 8095 --host 127.0.0.1 --open
# 打开窗口并在窗口关闭后自动退出后端：./start.sh --open --exit-on-window-close
```

Arch 安装包（`picktv-webui`）的桌面入口和 `/usr/bin/picktv-webui` 启动器默认以 `--open --exit-on-window-close` 运行：启动后自动打开 WebUI 窗口，关闭最后一个 WebUI 窗口（不是最小化）后自动关闭后端。

### 方式二：Docker / 远程模式（浏览器本地解码）

```bash
cd webui
docker compose up -d --build
# 宿主机端口可用环境变量覆盖：PICKTV_WEBUI_HOST_PORT=8096 docker compose up -d --build
```

启动后浏览器访问 `http://<Docker 宿主机 IP>:8095/`，添加 `.js.md5` 源即可。镜像默认环境变量为 `PICKTV_WEBUI_PLAYBACK=browser`、`PICKTV_WEBUI_HOST=0.0.0.0`、`PICKTV_WEBUI_PORT=8095`、`PICKTV_WEBUI_DATA=/data`。不使用 Compose 时：

```bash
cd webui
docker build -t picktv-webui:1.0.0 .
docker run -d --name picktv-webui --restart unless-stopped \
  -p 8095:8095 --device /dev/dri --group-add 105 \
  -v picktv-webui-data:/data picktv-webui:1.0.0
```
（`--group-add 105` 为宿主机 render 组 GID，用 `getent group render` 查询；没有 GPU 时去掉 `--device /dev/dri --group-add 105` 即自动 CPU 转码。）

- 仓库另提供 linux/amd64 预构建归档 `webui/packaging/docker/picktv-webui-1.0.0-docker.tar.gz`（大小与 SHA-256 见 `webui/packaging/docker/README.md`）：`docker load -i` 后在 `webui/` 执行 `docker compose up -d --no-build` 即可；其他架构用 Dockerfile 按目标平台构建。
- 镜像安装 **ffmpeg/ffprobe + Intel VAAPI 驱动**（不安装 mpv）：浏览器播放默认由服务端按需转码为 H.264 High 8bit + AAC HLS（按需生成、默认 3 并发槽位 + 预取后续 4 个虚拟分片 + 内存 LRU 缓存；VAAPI 硬解硬编，失败回退 CPU）；**播放列表按 `ffprobe` 原片总时长一次性列出全部分片**（普通文件按 4 秒固定分片；HLS 源把连续上游短分片合并为至少 4 秒的虚拟分片（不跨断点、尾片并入前组），`EXTINF` 按组内上游分片实际时长累计，组内上游分片并行拉取后本地拼接转码），所以进度条/续播/历史始终是原片时间轴（修复只显示已转码部分的问题），同时解决 1–2 秒碎片导致生成速度低于实时、连续播放反复缓冲的问题。HLS 源支持把 MPEG-TS 伪装成 `.png` 等扩展名（探测自动放宽 `allowed_segment_extensions`）、master 选流、AES-128 分片解密，并用 16 连接 keep-alive 连接池 + 8 路 256KB 并发 Range 拉取分片以缓解慢速 CDN 单连接限速；探测同时预解析播放列表并预取起播分片。浏览器侧 `hls.js` 缓冲为 60 秒（上限 120 秒/80MB）。设置页「启用服务端按需转码」可关闭（`playback.serverTranscode`）。直播/无法探测时长/转码失败或 HLS 列表含 fMP4 等暂不支持特性时自动回退原始 `/api/stream` 由 hls.js / mpegts.js / 浏览器原生视频解码。DASH 暂不支持。Compose 已映射 `/dev/dri` 与 render 组（`PICKTV_WEBUI_RENDER_GID` 默认 105）；没有 GPU 时删除 `devices`/`group_add` 即用 CPU。
- 要在浏览器模式播放宿主机本地文件，挂载目录并设置 `PICKTV_WEBUI_MEDIA_DIRS`（如 `-v /srv/media:/media:ro -e PICKTV_WEBUI_MEDIA_DIRS=/media`）；否则只能通过 http/https 链接或点播源播放。
- **WebUI 无内置登录/TLS**：仅用于可信局域网；远程/公网访问请使用 VPN（WireGuard/Tailscale）或带 HTTPS 与认证的反向代理，不要把 8095 直接暴露到公网。局域网/远程下应用不支持子路径部署，反向代理需关闭 SSE 缓冲。
- 国内构建可用 `--build-arg NODE_MIRROR=https://npmmirror.com/mirrors/node` 加速 Node.js 下载。镜像以 UID/GID 1000 的 `picktv` 用户运行，数据持久化在 `/data` 卷（`picktv-webui-data`）。
- 不用 Docker 也可以直接启用浏览器模式：`PICKTV_WEBUI_PLAYBACK=browser ./start.sh --host 0.0.0.0`（或 `node server.js --playback browser --host 0.0.0.0`）。
- 手机端：手机浏览器访问同一地址会自动切换为参考安卓手机版的布局（底部导航、顶栏返回、3 列海报网格、全宽播放器与原生视频控件、底部导航上方的迷你播放条），桌面宽屏保持原布局；详见 [webui/README.md](webui/README.md)。
- **外置 mpv 播放**：Docker / 浏览器模式的播放页新增「外置 mpv 播放」（控制条外置图标按钮与快捷操作按钮）。Android 16 的 Chrome 通过 `intent://` 唤起 **mpv-android**（`is.xyz.mpv`），iOS 18+ 的 Safari 通过 `outplayer://x-callback-url/play?url=...&position=...&subtitle=...` 唤起 **Outplayer**；交给外置 App 的是带签名的 `/api/stream` 绝对地址、当前弹幕的 ASS 字幕地址（`/api/danmaku/asset/.../danmaku.ass`）与起播位置（Outplayer 以秒传 `position`，Android mpv-android 以 intent `i.position` 毫秒传，并带 `S.title` 标题），Referer/Cookie 仍由服务端代理注入。外置播放期间网页停止解码并显示覆盖层（重新打开 / 复制流地址 / 切回网页播放），网页/遥控器控制返回 409，「停止播放」保留；服务端按真实墙钟持续推进并持续写入历史（无 5 秒上限）；流代理同时跟踪外置 App 的媒体请求（HLS 分片时间线 / 单文件 Range 字节偏移比例，MP4/MKV 时长未知时自动探测元数据），用户在外置 App 内拖动进度条后返回会同步到跟踪到的真实进度并回填总时长，返回时优先采用 Outplayer 回传进度（晚到回址会补正）。外置 App 只拿当前单集，不能在 App 内自动/远程切集，回网页后可立即上一集/下一集或继续播放。从外置 App 返回（Outplayer `x-success` 回址或页面重新可见）会自动停在外置进度并恢复网页播控；外置播放不自动切下一集。桌面浏览器点击时只弹出可复制的流/字幕地址弹窗。设置页「播放器（浏览器本地解码）」提供「启用外置 mpv 播放模式」开关（`playback.externalMpv`，默认开启）：开启时手机/平板浏览器起播、续播、切集直接自动交给外置 App，不挂载浏览器视频、不先用浏览器播放，返回后停在待机覆盖层可继续外置/切集/临时浏览器播放本集；桌面浏览器自动回退浏览器播放。关闭后播放页隐藏外置入口、`/api/player/external` 返回 409，恢复浏览器本地解码（服务端按需转码）。外置 App 始终直接拉取原始签名流，不经过服务端转码。详见 [webui/README.md](webui/README.md) 的「外置 mpv 播放（Android 16 / iOS 18+）」与「服务端按需转码（VAAPI + 预取缓存 + 原片完整时长进度条）」。

### TV 模式（电视大屏 + 手机遥控）

WebUI 支持 TV 模式：大屏浏览器打开 `.../tv.html`（与普通模式共用同一套页面与接口，只换成大屏样式和方向键焦点导航），手机在同一局域网打开 `.../remote.html` 即可用触控板（滑动导航、轻点选择、进度条跳转）、方向键、返回/主页、播放/暂停、全屏、音量、快进快退、搜索等按钮遥控电视，像 Apple TV 遥控器一样操作。TV 模式下普通模式的功能全部可用（多站点/分类筛选/分页、流式搜索、详情选集、收藏、历史与同步、弹幕、字幕音轨、一起看、设置、直链、配置中心）。在设置页勾选「打开软件后默认进入 TV 模式」后，启动软件会自动打开电视界面并监听 `0.0.0.0`，终端会打印手机遥控地址。仅应在可信局域网使用（WebUI 无登录鉴权）。详见 [webui/README.md](webui/README.md) 的「TV 模式」一节。

支持点播、直播、搜索、详情选集、播控（进度/倍速/音轨/字幕/全屏；浏览器模式为进度/倍速/音量/全屏）、弹幕（安卓默认匹配机制与默认源：站点直链解析/extcomment/兜底节点/目录搜索/360kan 关联，自动与手动搜索；mpv 模式转 ASS 由 mpv 渲染，浏览器模式由 Canvas 叠加）、历史续播、局域网同步服务器（双向/上传/拉取与自动同步，兼容 `sync-server/`）、收藏、配置中心与一起看（房间/成员/聊天/权限/播放同步，不含语音）。详见 [webui/README.md](webui/README.md)。

## 一起看工作方式

一起看由三个部分组成：

| 组件 | 作用 | 是否承载视频 |
| --- | --- | --- |
| PickTV Android 客户端 | 本地解析片源、播放、同步和聊天界面 | 是，仅本机拉流 |
| `watchparty-server` | 房间、权限、顺序、聊天和短期令牌 | 否 |
| LiveKit | 房间事件广播和 WebRTC 语音 | 否，仅语音 |

服务端使用 SQLite 保存活动房间、最新播放状态和最近 100 条聊天。单房间最多 50 人；无人在线 10 分钟会回收，权威播放状态连续暂停 30 分钟也会自动关闭房间，两个条件以先满足者为准。

## 选择部署方式

| 场景 | API 地址示例 | Compose 文件 | TLS |
| --- | --- | --- | --- |
| 同一可信局域网 | `http://192.168.1.10:8080` | `docker-compose.lan.yml` | 不使用 |
| 有公网 IPv4 和域名 | `https://party.example.com` | `docker-compose.yml` | Caddy 自动申请 |
| 无公网 IPv4、使用 SakuraFrp | `https://party.example.com:23450` | `docker-compose.sakurafrp.yml` | SakuraFrp 入口 |

三种模式使用同一个正式房间服务镜像 `picktv-watchparty-server:release-amd64`，LiveKit 作为独立容器运行。局域网 HTTP 只能用于可信私网，不得直接暴露到公网。

## 局域网快速部署

将以下文件放入 Linux 设备上的同一个 `watchparty-server` 目录：

- `picktv-watchparty-server-linux-amd64-release.tar`
- `docker-compose.lan.yml`
- `.env.lan.example`

镜像归档从项目发布附件获取；如果当前发布没有提供归档，可按“从源码构建服务端镜像”一节在开发机生成，再传到 Linux 设备。局域网设备本身不需要下载 Go 依赖或编译源码。

确认服务器固定局域网地址：

```bash
ip -4 route get 1.1.1.1
```

加载正式镜像并创建配置：

```bash
cd watchparty-server
docker load -i picktv-watchparty-server-linux-amd64-release.tar
cp .env.lan.example .env.lan

# 分别生成 API Key、API Secret、建房密钥和会话密钥
openssl rand -hex 8
openssl rand -hex 32
openssl rand -hex 16
openssl rand -hex 32
```

编辑 `.env.lan`：

- `LAN_IP` 填 Linux 服务器的固定私网 IPv4，不能填 `127.0.0.1` 或 `0.0.0.0`。
- `WATCHPARTY_IMAGE` 保持为 `picktv-watchparty-server:release-amd64`，并与 `docker load` 的标签一致。
- 将四个随机值分别填入 `LIVEKIT_API_KEY`、`LIVEKIT_API_SECRET`、`CREATE_KEY` 和 `SESSION_SECRET`。
- `LIVEKIT_API_SECRET` 与 `SESSION_SECRET` 至少 32 个字符；所有密钥应互不相同。
- 国内网络可保留默认 `IMAGE_REGISTRY=docker.m.daocloud.io`，也可以替换为可用的镜像源。

检查配置并启动，不在 Linux 设备上构建源码：

```bash
docker compose --env-file .env.lan -f docker-compose.lan.yml config
docker compose --env-file .env.lan -f docker-compose.lan.yml pull livekit
docker compose --env-file .env.lan -f docker-compose.lan.yml up -d --no-build
docker compose --env-file .env.lan -f docker-compose.lan.yml ps
curl --fail http://LAN_IP:8080/healthz
```

防火墙需要允许同一局域网访问：

```bash
sudo ufw allow 8080/tcp
sudo ufw allow 7880/tcp
sudo ufw allow 7881/tcp
sudo ufw allow 3478/udp
sudo ufw allow 50000:50100/udp
```

查看日志和停止服务：

```bash
docker compose --env-file .env.lan -f docker-compose.lan.yml logs -f livekit watchparty
docker compose --env-file .env.lan -f docker-compose.lan.yml down
```

若 LiveKit 镜像仍被错误的 Docker Hub 镜像站拦截，请确认 `.env.lan` 中使用了显式 `IMAGE_REGISTRY`，再执行 `docker compose config` 检查展开后的镜像地址。完整说明见 [Ubuntu Docker 部署](docs/WATCH_PARTY_DEPLOY.md)。

## 公网 HTTPS 部署

在包含 `docker-compose.yml`、`deploy/` 和 `.env.example` 的服务端源码目录或发布包中部署。准备两个直接解析到同一服务器公网 IPv4 的域名，并在启动前确认 DNS 已生效：

- `party.example.com`：房间 REST API。
- `livekit.example.com`：LiveKit HTTPS/WSS 信令。

开放 `80/tcp`、`443/tcp`、`443/udp`、`7881/tcp`、`3478/udp` 和 `50000-50100/udp`，然后配置并启动：

```bash
cd watchparty-server
cp .env.example .env
# 依次生成 API Key、API Secret、建房密钥和会话密钥，填入 .env 对应字段
openssl rand -hex 8
openssl rand -hex 32
openssl rand -hex 16
openssl rand -hex 32
# 编辑 PARTY_DOMAIN、LIVEKIT_DOMAIN、ACME_EMAIL 及上述四个值
docker compose config
docker compose up -d --build
docker compose ps
curl --fail https://party.example.com/healthz
docker compose logs --tail=100 watchparty livekit caddy
```

Caddy 会为已正确解析的域名申请证书。`LIVEKIT_API_SECRET` 与 `SESSION_SECRET` 必须分别使用独立的至少 32 个随机字符；不要把 `.env` 提交到 Git，也不要把这两个值填入 Android 客户端。仅允许创建房间的设备需要 `CREATE_KEY`。若已通过 `docker load` 导入预构建的 `WATCHPARTY_IMAGE`，可将启动命令改为 `docker compose up -d --no-build`。

WebRTC 媒体不能放在只代理 HTTP/TCP 的 CDN 后面。若服务器位于 NAT 后，还需要将上述媒体端口映射到服务器。完整的防火墙、TURN、备份、升级和负载测试说明见 [Ubuntu Docker 部署](docs/WATCH_PARTY_DEPLOY.md)。

## SakuraFrp 部署

没有公网 IPv4 时，可在同一个 SakuraFrp 节点建立三条隧道：

1. Web TCP + 自动 HTTPS：转发到 `127.0.0.1:18080`，承载 API、聊天和 LiveKit WebSocket。
2. RTC UDP：远程端口与 LiveKit 本地 UDP 端口完全一致。
3. RTC TCP：远程端口与 LiveKit 本地 TCP 端口完全一致，作为 UDP 受限网络的回退。

只穿透 `8080/tcp` 不能提供完整语音功能。面板配置、frpc systemd 服务、证书和诊断步骤见 [SakuraFrp 部署](docs/WATCH_PARTY_SAKURAFRP.md)。

## 从源码构建服务端镜像

公网 Compose 可以直接构建源码。也可以单独运行测试并生成可交付的 `linux/amd64` 镜像归档：

```bash
cd watchparty-server
go test ./...
docker build --platform linux/amd64 -t picktv-watchparty-server:release-amd64 .
docker save -o picktv-watchparty-server-linux-amd64-release.tar \
  picktv-watchparty-server:release-amd64
sha256sum picktv-watchparty-server-linux-amd64-release.tar
```

Docker Hub 或 Go 官方代理不可达时，可以显式指定可用镜像源：

```bash
docker build --platform linux/amd64 \
  --build-arg IMAGE_REGISTRY=docker.m.daocloud.io \
  --build-arg GOPROXY=https://goproxy.cn,direct \
  -t picktv-watchparty-server:release-amd64 .
```

该归档可直接用于局域网、公网和 SakuraFrp Compose。正式数据保存在 Docker 命名卷 `watchparty-data` 中，升级前应按部署文档停止房间服务并备份 SQLite 卷。

## Android 端使用

1. 在首页打开“一起看”，填写服务器地址和昵称。
2. 房主额外填写服务端 `.env*` 中的 `CREATE_KEY`；加入者不需要创建密钥。
3. 创建房间时可留空自动生成房间码，也可填写六位自定义码。
4. 加入者输入房间码、扫描二维码或打开 `picktv://party` 邀请链接。
5. 语音默认静音，首次主动开麦时才会请求麦克风权限。

房间码允许字符为 `ABCDEFGHJKLMNPQRSTUVWXYZ0123456789`，不使用容易混淆的字母 `I` 和 `O`。Android 只允许私网 IP、链路本地/回环地址以及局域网主机名（如 `nas`、`nas.local`）使用 HTTP；公网 IP 和域名必须使用可信 HTTPS。服务器地址可省略协议头，应用会自动补全：局域网地址补 `http://`，其余补 `https://`；粘贴产生的隐藏字符与末尾斜杠会被清理。

“共享片源配置”默认开启。该功能只共享当前点播及直播配置 URL，不共享最终播放地址、Cookie、请求头或插件凭据。共享 URL 会对房间成员可见并以明文保存在服务端 SQLite 中，因此只应向可信成员分享房间码，公网服务必须使用 HTTPS。

## Windows 的 Android 局域网解析

Windows 使用已配对的真实 Android 设备作为内容网关。配置、type 0/1/4 API、所有 type 3 Spider（Dex/Java、JS、Python）、直播、EPG、海报、弹幕、字幕和远程媒体请求均由 Android 发起；Windows 不直接连接内容站点。Android 设置中需显式开启 Resolver 前台服务；Windows 会自动发现同一局域网内的设备，点击“配对”后只需在 Android 确认一次。mDNS 不可用时可输入 Android 的局域网 IPv4 和端口 `19978` 手动配对。

可配对多台 Android。Windows 优先连接用户选择的首选设备；首选不可达时，下一次新的解析会使用其他已配对且在线的设备。首选恢复不会中断当前播放，下一次新的 Spider 初始化或应用重启时再切回。

完成配对后，Android 按已批准的稳定 Windows `clientId` 放行请求，无需逐次确认 JAR。Resolver 不保存长期共享密钥，也不使用 HMAC；`clientId` 可被同一网络中的其他设备冒充，因此只能在可信局域网使用，不得通过端口转发暴露。认证 schema v2 会清空旧配对，升级两端后需重新确认一次。JAR 及其校验文件也由 Android 下载，Windows 校验 MD5，Android 校验 SHA-256、大小和上传顺序。播放时媒体使用 Android 内存中的短期随机 token，Cookie、Token 和真实媒体请求不离开 Android。Resolver 不可用时远程内容功能会明确失败，本地文件与 Watch Party/LiveKit 仍可使用。

所有站点海报都会改写为 Android LAN 图片代理地址。图片代理支持站点请求头、内联 `@Headers`/`@Cookie`/`@Referer`/`@User-Agent`、data URI、`proxy://` 和 Spider 返回的 Android 本机代理地址；会话 token 仅保存在内存中，15 分钟后失效。单站点 Spider 调用串行执行，Android 在 75 秒超时，Windows 在 90 秒停止等待，并分别显示超时、空详情、Spider 执行失败或图片代理失败。

桌面端不包含或依赖 AOSP、QEMU、WHPX、ADB、Android Emulator 或 Dex Bridge，也不需要硬件虚拟化。JianPian、ForceTech、Thunder、TVBus、ZLive 等 ARM-only Spider 通过真实 Android 设备运行。Android Resolver 可能受电池优化和厂商后台策略影响，请允许 PickTV 后台运行。

## 设备配置迁移

设置页中的“导出到其他设备”会生成密码保护的 `.ptvbackup` 文件。导出时可分别选择片源、收藏、播放记录、偏好、插件凭据、WebView Cookie、一起看设置和设备记录；默认不选择凭据、Cookie、记录等敏感分类。

迁移包使用 scrypt 和 AES-256-GCM 加密，密码不会保存，也无法找回。导入默认采用合并模式，旧 `.bk.gz` 仍可读取但不加密。详细格式和合并规则见 [设备配置迁移](docs/DEVICE_MIGRATION.md)。

## Android 4.2 Legacy TV

`legacy-tv/` 是可与主版本并装的独立 TV 应用，包名为
`com.fongmi.android.tv.legacy`，支持 Android 4.2-6.0（API 17-23）及
`armeabi-v7a`。它保留点播、直播、搜索、收藏、历史、字幕、弹幕、DLNA 和
Java/Python/JS 片源，但完全不包含“一起看”或 LiveKit。

Legacy 以 ExoPlayer 2.18.7 和设备 MediaCodec 硬解为主，不包含 AV1 或 1080p
软件视频解码。H.264/AAC 最高 1080p 是实机验收目标，最终能力取决于盒子 VPU 和
固件。构建、签名、安装、迁移与安全限制见 [Legacy TV 说明](legacy-tv/README.md)。

在 1GB RAM / 四核 Cortex-A7 盒子上会自动进入低配档位：Glide 内存缓存收缩、
弹幕默认关闭且同屏行数上限 6、ExoPlayer 缓冲降到 10s/20s 且上限 16MB。该版本
不打包 IJK/P2P/迅雷 `.so`，因此不支持磁力/迅雷/ed2k 链接。支持与手机版一致的局域网被动
历史同步（`GET /device` 发现 + `POST /action?do=sync`，配置源一致时合并历史条目）。安装包见
`Release/legacy-tv-5.5.11-legacy.6/`。

## 文档

- [点播配置](docs/CONFIG.md)
- [直播配置](docs/LIVE.md)
- [本地接口](docs/LOCAL.md)
- [本地 Node 服务](docs/LOCAL_NODE.md)
- [Spider 开发](docs/SPIDER.md)
- [一起看 Ubuntu/Docker 部署](docs/WATCH_PARTY_DEPLOY.md)
- [一起看 SakuraFrp 部署](docs/WATCH_PARTY_SAKURAFRP.md)
- [一起看实时协议](docs/WATCH_PARTY_PROTOCOL.md)
- [一起看 OpenAPI](docs/WATCH_PARTY_OPENAPI.yaml)
- [设备配置迁移](docs/DEVICE_MIGRATION.md)
- [Windows WinUI 客户端](winui/README.md)
- [Windows 构建指南](winui/BUILD_GUIDE_WINDOWS.md)
- [Android 4.2 Legacy TV](legacy-tv/README.md)

## 项目结构

```text
app/                Android 主应用（mobile、leanback）
winui/              WinUI 3 + mpv 的 Windows x64 客户端
legacy-tv/           Android 4.2-6.0 独立 TV 客户端（armeabi-v7a）
catvod/             Spider 接口与网络基础模块
chaquo/             Python Spider 运行模块
quickjs/            JavaScript Spider 运行模块
node-mobile/        内置 Node.js 运行时的 JNI 包装模块
hook/               Chromium/WebView 适配模块
watchparty-server/  Go 房间服务、Docker Compose 和部署配置
webui/              WebUI 客户端（本机 mpv / Docker 浏览器本地解码）、零 npm 依赖、内置 Node 18
sync-server/        局域网观看历史同步服务器
docs/               配置、协议和部署文档
```

## 安全与隐私

- 不要提交 `local.properties`、`.env*`、keystore、Cookie、Token 或真实片源凭据。
- `CREATE_KEY` 只授予可信房主；`LIVEKIT_API_SECRET` 和 `SESSION_SECRET` 只能保存在服务器。
- 局域网 HTTP 模式不提供 TLS，只适用于可信内网。
- WebUI（包括 Docker / 远程浏览器模式）没有内置登录鉴权或 TLS；远程访问请使用 VPN 或带身份认证的反向代理，不要将 8095 端口直接暴露到公网。
- 一起看聊天只保留最近 100 条，房间关闭或回收后删除。
- 服务器不会代理视频，但共享配置 URL 可能包含查询参数；启用共享前应确认 URL 不含不应披露的长期凭据。

## 来源、许可与声明

- 上游项目：[FongMi/TV](https://github.com/FongMi/TV)
- 开源协议：[GNU GPL v3](LICENSE.md)

感谢 FongMi/TV 原作者及所有贡献者。本仓库是基于上游的修改版本，与上游项目的官方发布渠道相互独立。

任何第三方自行编译、修改、封装、预装或分发所产生的问题，由相应提供者负责。本项目未授权任何公众号、自媒体、社群、网站或店铺以“官方合作”“官方授权”等名义进行宣传；相关信息请自行核实。

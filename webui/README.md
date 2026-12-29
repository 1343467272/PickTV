# PickTV WebUI（Linux 原生 / Windows 便携版 / Docker 远程）

PickTV WebUI 是 PickTV 的独立网页客户端，支持两种互斥的播放后端：

| 模式 | 启动方式 | 解码 / 渲染位置 | 运行端要求 |
| --- | --- | --- | --- |
| **本机 `mpv`（默认）** | `./start.sh` / `--playback mpv` | 本机 `mpv` 独立窗口，原生 10bit/HDR | Node.js 18 + `mpv` + 本机桌面会话 |
| **浏览器解码 / 外置 mpv（Docker/远程）** | `--playback browser`、`PICKTV_WEBUI_PLAYBACK=browser` 或本目录 Docker 镜像 | 浏览器播放：服务端**按需转码**为 H.264/AAC HLS（优先 VAAPI，失败回退 CPU），浏览器 `<video>` / hls.js 本地解码；手机也可交给外置 mpv 类 App（Android `mpv-android` / iOS 18+ `Outplayer`）直接播放原始流 | Node.js 18（Docker 镜像已内置）；浏览器按需转码需 `ffmpeg/ffprobe`（镜像已内置），VAAPI 需映射 `/dev/dri`；无需 mpv/桌面 |

两种模式共用同一套点播、直播、搜索、弹幕匹配、历史、收藏、一起看、历史同步和配置中心逻辑。远程/浏览器模式下，点播源下载与运行、Spider 解析、弹幕匹配、历史与登录态全部留在服务端（Docker 容器/主机），视频流通过同源签名代理 `/api/stream` 转发；解码可在浏览器本地完成，也可由开关切到手机上的外置 mpv 类 App（Android 16 用 mpv-android，iOS 18 用 Outplayer）原生解码，详见下文「外置 mpv 播放」。

- 只支持 `.js.md5` 形式的 Node 点播源，与安卓版 Node 点播源协议一致：下载校验文件、核对 MD5 后在内置 Node.js 18 中运行。
- 不修改原 Android 客户端；本目录是独立、零 npm 依赖的 Node.js 应用。
- 已集成 Node.js 18 运行时（`runtime/node/bin/node`，v18.20.8，linux-x64），无需系统安装 Node.js。只有本机 `mpv` 模式需要 `mpv`（建议 0.35+，开发验证使用 0.42）；Docker 镜像已集成 Node 18 与 `ffmpeg/ffprobe`（浏览器播放按需转码，**不安装 mpv**）。
- **Windows 便携版**：`packaging/windows/build.sh` 在 Linux 上交叉打包，产出 `picktv-webui-<版本>-windows-x64.zip`，内置 Windows 版 Node 18（`runtime/node/bin/node.exe`）、mpv（`runtime/mpv/mpv.exe`）与 `ffmpeg/ffprobe`（`runtime/ffmpeg/`），解压后双击 `PickTV-WebUI.bat` 即用（数据目录在包内 `data\`），详见包内 `README-Windows.md`。Windows 版 mpv IPC 走命名管道（`\\.\pipe\picktv-webui-*`），默认数据目录为 `%APPDATA%\picktv-webui`（启动器已改为便携 `data\` 目录）。
- 浏览器端需要现代浏览器（Chrome / Edge / Firefox / Safari）；HLS、HTTP-FLV/MPEG-TS 所需的前端库已随 `public/vendor/` 分发，不依赖 CDN。

---

## 本机 mpv 模式为什么能修复 Linux 上 10bit 视频问题

Linux 桌面浏览器普遍不支持 HEVC 10bit 硬解/软解，而在 Waydroid 等 Android 容器里 10bit 多平面 YUV 帧可能触发 SurfaceFlinger / HWUI 崩溃。默认的 mpv 模式做法：

| 层 | 负责内容 |
| --- | --- |
| 浏览器（WebUI） | 首页/分类/搜索/详情/弹幕面板/一起看/设置等界面 |
| Node WebUI 服务 | 管理 `.js.md5` 源运行时、调用 Spider API、弹幕转 ASS、mpv IPC、历史/收藏 |
| 本机 `mpv` 独立窗口 | 解码、HDR tone-mapping、音频输出、10bit 渲染、弹幕字幕叠加 |

视频完全不经过浏览器解码。播放页的「视频解码信息」会实时显示 mpv 报告的分辨率、编码、像素格式（10bit 通常为 `p010` / `yuv420p10`）、硬件解码器（如 `nvdec-copy`）与色彩空间，便于确认 10bit 链路生效。

> 浏览器本地解码模式不使用 mpv，也不具备 mpv 的 10bit/HDR 能力保证：它可播放的编码取决于浏览器和操作系统（常见 H.264/AAC、VP9/AV1；HEVC/10bit 取决于浏览器/系统），DASH（`.mpd`）暂不支持。它的价值是无需本机桌面环境和 mpv，可在 Docker、远程或局域网用任意浏览器使用；需要 mpv 原生 10bit/HDR 时请使用默认的 mpv 模式。

---

## 快速开始（本机 mpv 模式）

```bash
cd webui
./start.sh                 # 优先使用内置 Node.js 18，默认监听 http://127.0.0.1:8095
./start.sh --open          # 启动后自动打开 WebUI 窗口（Linux 桌面优先独立窗口，否则默认浏览器）
./start.sh --open --exit-on-window-close  # 打开窗口，窗口关闭后自动退出后端
./start.sh --open --browser               # 强制用默认浏览器打开
```

Arch 安装包里的 `/usr/bin/picktv-webui` 启动器默认就等价于 `--open --exit-on-window-close`：启动时自动打开 WebUI 窗口，关闭最后一个 WebUI 窗口/标签页后约 2 秒自动退出后端；**最小化窗口不会退出**（后端通过页面保持的 `/api/window` SSE 连接判断窗口是否仍在）。需要无窗口常驻运行（如远程访问）时直接运行 `node server.js` 或 `./start.sh`（它们不会自动打开窗口或随窗口退出）。

Arch 安装包自带 **Qt 独立桌面窗口**（`/opt/picktv-webui/picktv-app`，Qt 6 Widgets + Qt WebEngine，依赖 `qt6-base`、`qt6-webengine`、`qt6-wayland`）：从桌面图标或 `picktv-webui` 启动时，若处于 Linux 图形会话就优先打开独立窗口——Wayland `app_id` / X11 `WM_CLASS` 为 `picktv-webui`，与 `picktv-webui.desktop` 对应，任务栏显示 PickTV 自己的图标，不再和 Zen 等浏览器合并；窗口支持记忆尺寸/最大化、F5/Ctrl+R 刷新、F11 全屏、站外链接交给默认浏览器、站内「打开电视界面 / 手机遥控器 / 新窗口打开」另开独立窗口，关掉全部窗口后后端随之退出（视频解码仍由 mpv 独立窗口或浏览器解码模式负责）。可用 `--browser` 强制用默认浏览器打开，`--window` 强制用独立窗口，或设环境变量 `PICKTV_WEBUI_OPEN_MODE=auto|window|browser`；找不到独立窗口程序或没有图形会话时会自动回退默认浏览器。若 PickTV 已在运行，再次点击桌面图标会直接前置已有窗口（单实例）而不会报端口占用。独立窗口还内置了输入法兼容处理：KDE Wayland 下系统全局 `QT_IM_MODULE=wayland` 时，Qt WebEngine 页面无法输入中文，程序会只对本进程改用 fcitx/ibus 的 Qt 输入法模块（日志可见 `[ime] QT_IM_MODULE: wayland -> fcitx（Qt WebEngine 中文输入兼容）`），不改系统配置。纯 `./start.sh`（不带 `--open`）、Windows 便携版与 Docker 的行为保持不变。

`start.sh` 会优先执行 `runtime/node/bin/node`（内置 Node.js 18），缺失时回退到系统 `node`（要求 18+）；即使直接运行 `node server.js`，服务也会在检测到内置运行时时自动切换到内置 Node.js 18。**Node 点播源（`.js.md5`）子进程固定使用内置 Node.js 18 启动**，不受 `PICKTV_WEBUI_NODE` 或系统 Node 版本影响；若内置运行时缺失则拒绝启动点播源并提示运行安装脚本。WebUI 主服务的运行时选择优先级为：`PICKTV_WEBUI_NODE` 环境变量 > 内置 Node.js 18 > 系统 Node.js 18+。

---

## TV 模式（电视大屏 + 手机遥控）

TV 模式把 Linux 设备变成一台「Apple TV 风格」的电视盒子：大屏浏览器显示大屏电视界面，手机在同一局域网打开遥控器地址即可像 Apple TV 遥控器一样操作电视。**TV 模式只是换一套 UI 皮肤与焦点/遥控交互**：`tv.html` 与普通模式加载同一份 `app.js`，使用完全相同的后端接口与页面，普通模式有的功能在 TV 模式全部可用（多站点/分类筛选/分页、流式搜索、详情选集与续播、收藏、历史与同步、弹幕开启/自动匹配/手动搜索、音轨字幕、一起看、设置与点源管理、打开直链/本地文件、配置中心等）；两种播放后端（mpv / 浏览器本地解码）都支持。

**使用步骤：**

1. 打开普通 WebUI（`http://<本机IP>:8095/`）→ 设置 → **TV 模式**卡片，勾选「打开软件后默认进入 TV 模式」并保存；也可以先点「打开电视界面」「打开手机遥控器」两个按钮体验。
2. 下次启动软件时会自动打开电视界面（`.../tv.html`；Linux 桌面优先独立窗口，否则默认浏览器），并自动监听 `0.0.0.0`（除非显式指定 `--host`），启动时终端会打印手机遥控器地址，例如：
   ```
   TV 模式已开启：监听 0.0.0.0，手机可在同一局域网访问遥控器（仅可信网络使用）
     TV 界面  : http://127.0.0.1:8095/tv.html
     手机遥控 : http://192.168.0.5:8095/remote.html
   ```
3. 手机浏览器打开终端打印的遥控器地址，即可用触控板（滑动导航、轻点选择、进度条跳转）、方向键、返回/主页、播放/暂停、全屏、音量/静音、快进快退、搜索等按钮控制电视。电视大屏会实时同步焦点与播放状态；手机顶部「正在浏览」卡片显示电视当前选中的影片。全屏按钮与普通模式播放页的全屏键一致（mpv 窗口全屏 / 浏览器解码全屏），并同步显示当前全屏状态。

**临时体验（不写设置、不改监听地址）：** 用 `--host 0.0.0.0` 启动后，大屏访问 `http://<本机IP>:8095/tv.html`，手机访问 `http://<本机IP>:8095/remote.html`。

**电视界面操作：** 方向键/遥控器在页面可交互元素间移动焦点（导航栏、站点/分类标签、海报卡片、筛选器、选集、播放控制、设置项、弹窗控件），Enter/OK/触控板轻点选择，Esc/返回键回退或关闭弹窗，Home/主页回到点播页，空格播放/暂停；聚焦输入框时保留键盘输入（Esc 退出编辑）。界面即普通模式页面的大屏样式（`tv.css` 仅覆盖外观与焦点环），顶栏可按「📱 遥控」查看/复制手机遥控地址。

**遥控器与电视的通信：** 手机按键经 `POST /api/tv/key` 上行，服务端通过 SSE `/api/events` 的 `tv` 事件广播给电视；电视浏览位置经 `POST /api/tv/report` 回传，手机据此更新「正在浏览」。所有按键带单调递增 `seq`，避免 SSE 重连后重复执行。播放类按键（播放/暂停/音量/静音/切集/快进快退/全屏）由服务端直接调用与普通模式相同的 `App.control()` 驱动播放器，导航类按键由电视界面处理焦点；TV 自己的播放器控件、弹幕、设置、一起看等全部直接调用普通模式的标准接口。浏览器本地解码模式下，遥控全屏若因缺少电视页面的用户手势被浏览器拒绝，会自动降级为铺满视口的页面内伪全屏。

> 安全：WebUI 无登录鉴权。TV 模式监听 `0.0.0.0` 后，**同一局域网任何设备都能控制播放和改设置**。请只在可信局域网使用，必要时用防火墙限制来源；不要把端口直接暴露到公网。

## Docker / 远程模式（浏览器本地解码）

本目录提供可直接构建的 Docker 镜像：容器内运行 Node WebUI（点播源、Spider 解析、弹幕匹配、历史、签名流代理）与 `ffmpeg/ffprobe`（浏览器播放时按需转码为 H.264/AAC HLS，优先 VAAPI，失败自动回退 CPU），**不安装 mpv**；手机外置 mpv 类 App 仍直接拉取原始流。也可不用 Docker，直接以浏览器模式启动：`PICKTV_WEBUI_PLAYBACK=browser ./start.sh --host 0.0.0.0`。

### 使用 Docker Compose（推荐）

```bash
cd webui
docker compose up -d --build
# 宿主机端口被占用时：PICKTV_WEBUI_HOST_PORT=8096 docker compose up -d --build
```

启动后浏览器访问 `http://<Docker 宿主机 IP>:8095/`（本机为 `http://127.0.0.1:8095/`），按引导添加 `.js.md5` 点播源即可。数据持久化在命名卷 `picktv-webui-data` 的 `/data`。

不使用 Compose 时（有核显时加 `--device /dev/dri --group-add 105` 使用 VAAPI，`105` 换成宿主机 render 组 GID；不加则自动用 CPU 转码）：

```bash
cd webui
docker build -t picktv-webui:1.0.0 .
docker run -d --name picktv-webui --restart unless-stopped \
  -p 8095:8095 \
  --device /dev/dri --group-add 105 \
  -v picktv-webui-data:/data \
  picktv-webui:1.0.0
```

- 也可直接使用 `packaging/docker/picktv-webui-1.0.0-docker.tar.gz`（linux/amd64 预构建归档，大小与 SHA-256 见该目录 README）：`docker load -i packaging/docker/picktv-webui-1.0.0-docker.tar.gz` 后在 `webui/` 执行 `docker compose up -d --no-build`。其他架构请用 Dockerfile 自行构建。
- 镜像以 `debian:bookworm-slim` 为基础，构建阶段按目标架构下载并 SHA-256 校验内置 Node.js 18（支持 linux/amd64、linux/arm64 的目标平台构建；仓库内 `runtime/node/` 只带 linux-x64）。运行镜像安装 `ffmpeg`（含 `ffprobe`）、Intel VAAPI 驱动（`intel-media-va-driver` iHD + `i965-va-driver`）与 `ca-certificates`，不安装 mpv 或桌面环境。容器以 UID/GID 1000 的 `picktv` 用户运行。
- **GPU / VAAPI**：`docker-compose.yml` 已映射 `/dev/dri` 并默认加入 render 组 GID `105`（`PICKTV_WEBUI_RENDER_GID` 可覆盖，用 `getent group render` 查询宿主机 GID）；没有 `/dev/dri` 的机器请删除 `devices` 与 `group_add`，服务端会自动回退 CPU。ffmpeg 子进程会清空系统代理环境变量（与 Node 侧一致）。
- **镜像数据目录** `/data` 只保存设置/历史/点播源/弹幕缓存；转码分片只在内存 LRU 缓存中，不写磁盘；停止/切集立即杀死 ffmpeg 并释放缓存。
- 国内网络可在构建时指定 Node 下载镜像：`docker build --build-arg NODE_MIRROR=https://npmmirror.com/mirrors/node -t picktv-webui:1.0.0 .`。
- 镜像默认环境变量：`PICKTV_WEBUI_PLAYBACK=browser`、`PICKTV_WEBUI_HOST=0.0.0.0`、`PICKTV_WEBUI_PORT=8095`、`PICKTV_WEBUI_DATA=/data`。
- 默认禁止打开容器内任意本地文件。要播放宿主机媒体，挂载目录并设置 `PICKTV_WEBUI_MEDIA_DIRS`（路径分隔符分隔，多个目录用 `:`）：`-v /srv/media:/media:ro -e PICKTV_WEBUI_MEDIA_DIRS=/media`，然后在「打开链接 / 本地文件」中填写 `/media/movie.mp4`。支持该目录内的直接媒体文件和本地 HLS（m3u8 列表内的分片/密钥同样会校验目录）。
- 健康检查为 `GET /api/health`；Docker 镜像内自带该 `HEALTHCHECK`。

### 服务端按需转码（VAAPI + 预取缓存 + 原片完整时长进度条）

Docker / 远程模式默认开启（`playback.serverTranscode=true`，设置页「启用服务端按需转码」可关闭，下次起播生效）。浏览器播放不再受片源编码限制：4K / HEVC 10bit / HDR 等统一转为 **H.264 High 8bit (yuv420p) + AAC 立体声**，由浏览器 `hls.js` 解码；手机外置 mpv 模式始终直接拉原始流，不经过转码。

- **完整原片进度条（修复只显示已转码片段的问题）**：播放前 `ffprobe` 读取原片总时长，服务端生成**一次性列出全片所有分片的虚拟 VOD HLS 列表**（`#EXT-X-ENDLIST` 立即闭合，`EXTINF` 之和等于原片时长），而不是边转码边增长的滑动列表。因此 `hls.js` / `<video>` 从起播就知道完整时长，页面自定义进度条、浏览器原生控件、续播与历史全部使用**原片时间轴**；拖动到任意位置时按目标分片请求转码，不需要先转完前面内容。普通文件按 4 秒固定分片；HLS 片源解析上游播放列表后，把连续的上游分片**合并为至少 `segmentSec`（默认 4 秒）的虚拟分片**（不跨 `#EXT-X-DISCONTINUITY`，末尾过短的尾片并入前一组），`EXTINF` 为组内上游分片实际时长之和，总和仍为原片时长。这类源的上游分片长短极不均匀（实测 1–5 秒、1–2 秒碎片很多），若按上游分片 1:1 输出，1 秒视频片也要拉取+编码 2–4 秒，生成速度低于实时导致连续播放时反复缓冲；合并后虚拟分片约 4–9 秒（实测 901 个上游分片合并为 494 个虚拟分片、平均 5.58 秒），一个虚拟分片内部并行拉取组内上游分片后本地拼接转码，吞吐稳定高于实时。
- **按需生成**：只有浏览器真正请求某个分片时才启动一次独立 `ffmpeg` 进程（普通文件 `-ss <原片秒> -t 4`；HLS 源把该虚拟分片覆盖的上游分片（1–3 个）并行拉取并拼成临时 TS 后 `-i <本地TS> -ss <窗口内偏移> -t <时长>` 帧精确裁剪，避免 ffmpeg HLS demuxer 输入侧 seek 跳到下一个分片边界），可任意向前/向后跳转；每个分片首帧为 IDR，TS 时间戳按原片偏移保持连续。
- **HLS 片源与伪装扩展名（.png / .jpg 等）**：不少点播源的 HLS 把 MPEG-TS 分片伪装成 `.png` 等图片扩展名，并在 query 中带 `.m3u8`。这类源会用 `-extension_picky 0 -allowed_segment_extensions <常见扩展名+png/jpg/jpeg/webp/gif>` 放宽探测与直连；`.m3u8` 的源直接用放宽选项探测，其它地址在报 `allowed_segment_extensions/mismatches allowed extensions` 时自动重试。服务端自行读取上游播放列表（支持 master 选流：优先不超过 1920×1080 的最高码率，否则最低码率；解析相对地址；支持 `#EXT-X-KEY` AES-128-CBC 分片解密），用会话的上游请求头（`Referer/User-Agent/Cookie` 等）拉取分片，**不解密/不转发的敏感头不会下发给浏览器**。探测 `ffprobe` 的同时并行解析播放列表并预取起播位置所在分片，隐藏首段等待。上游分片下载先 Range 探测总长度，再由 **256KB×8 路并发 Range + keep-alive 连接池（最多 16 个连接）**拉取拼接（实测部分 CDN 单连接限速约 130–400KB/s 且整段 GET 很慢，Range 并发可把 2MB 分片从 6–15 秒降到约 1–2 秒）；CDN 不支持 Range（返回 200）时自动退回整段下载。`#EXT-X-MAP`（fMP4）、`#EXT-X-BYTERANGE`、非 AES-128 加密等暂不支持的列表会返回明确 502，浏览器播放器按“回退”改用原始签名流（通常需浏览器本身支持该编码，手机建议用外置 mpv）。
- **VAAPI 硬解硬编**：默认 `auto`，探测到可用渲染节点（`/dev/dri/renderD128` 可读写）即走 `-hwaccel vaapi -hwaccel_output_format vaapi` → `scale_vaapi`（最大 1920×1080、偶数尺寸不放大）→ `h264_vaapi`；硬件解码或编码失败时该会话自动降级 `libx264`（`veryfast`/CRF 23）+ `aac`，不会每片重复失败。`PICKTV_TRANSCODE_HWACCEL=cpu` 可强制 CPU。
- **预取与 LRU 缓存**：请求/播放某分片后，后台仅预取播放头之后的 `PICKTV_TRANSCODE_PREFETCH`（默认 4）个虚拟分片（HLS 合并分片约 20–30 秒内容），不会无限向后转码整部片；默认 `PICKTV_TRANSCODE_CONCURRENCY=3`（最多 6）个并发槽位，其中最多 2 个用于预取、1 个预留给按需请求（跳转不排在队列末尾）。转出的分片进入内存 LRU 缓存（默认上限 192 MB），回看/重看命中缓存不再调用 ffmpeg（实测缓存命中请求仅 27–42ms）；跳转后旧窗口的排队预取会被取消。浏览器侧 `hls.js` 缓冲上调为 `maxBufferLength=60s` / `maxMaxBufferLength=120s` / `maxBufferSize=80MB`，配合服务端预取形成抗 CDN 抖动的余量。
- **快速续播/切回**：`hls.js` 使用 `startPosition` 直接从续播/历史位置对应分片开始请求并预热该分片（以及该虚拟分片覆盖的全部上游分片），不会从 0 秒开始转码；HLS 模式下按原片时间位置二分定位所在的虚拟分片（续播/拖动均如此）；`/api/player/report` 上报的 `positionMs/durationMs` 仍是原片时间。
- **回退**：直播（无固定时长）、`ffprobe` 无法读取时长、`ffmpeg/ffprobe` 不可用或转码分片失败时，浏览器播放器自动回退原始 `/api/stream` 签名流并按原方式解码（不会黑屏卡死）；需要原始 10bit/HDR/MKV 完整能力仍请用外置 mpv 或 Linux 本机 mpv 模式。
- **会话与安全**：转码会话与 `playToken` 绑定，播放列表/分片地址使用独立 HMAC 签名（`/api/transcode/<id>/<sig>/playlist.m3u8`、`seg-00000.ts`），停止/切集立即返回 410 并杀死运行中的 ffmpeg、清空缓存；上游请求头（`Referer/User-Agent/Cookie` 等）由服务端通过 `ffprobe/ffmpeg` 的 `-headers/-user_agent` 注入，不下发给浏览器；上游地址只来自已解析并校验的播放会话。
- **可调环境变量**（Compose 已注释示例）：`PICKTV_TRANSCODE_FFMPEG`/`PICKTV_TRANSCODE_FFPROBE`（默认 `ffmpeg`/`ffprobe`）、`PICKTV_TRANSCODE_HWACCEL=auto|cpu`、`PICKTV_TRANSCODE_VAAPI_DEVICE=/dev/dri/renderD128`、`PICKTV_TRANSCODE_SEGMENT_SEC=4`（1–10；HLS 源用作虚拟分片的最小合并时长）、`PICKTV_TRANSCODE_PREFETCH=4`（0–12）、`PICKTV_TRANSCODE_CACHE_MB=192`（16–4096）、`PICKTV_TRANSCODE_CONCURRENCY=3`（1–6）、`PICKTV_TRANSCODE_MAX_WIDTH=1920`、`PICKTV_TRANSCODE_MAX_HEIGHT=1080`、`PICKTV_TRANSCODE_VIDEO_KBPS`（默认按输出高度 1800/2800/4500 kbps）、`PICKTV_TRANSCODE_PROBE_TIMEOUT_MS=15000`、`PICKTV_TRANSCODE_SEGMENT_TIMEOUT_MS=60000`、`PICKTV_TRANSCODE_IDLE_MIN=360`。
- **说明**：转码不做 HDR→SDR 色调映射（10bit/HDR 片源转成 8bit 后颜色可能偏灰）；MPEG-TS 分片比源文件大约 1.3 倍码率；CPU 模式 1080p 可在 N100 级别 CPU 上以约 2x 实时速度按需生成，4K/60fps 或多人同时看建议使用 VAAPI。N100 VAAPI 实测 4K HEVC 8bit（3840×1608）转 1920×804 的 4–8 秒虚拟分片约 0.9–2.4 秒/片（组内 1–3 个上游分片并行下载约 1.6–4.5 秒）。真实 4K 慢速 CDN 源（901 个 1–5 秒上游碎片合并为 494 个虚拟分片）在 NAS 上实测：手机浏览器起播约 5–8 秒（含探测/列表/首片按需生成），之后持续预取把 `hls.js` 缓冲填至 60 秒以上；60 秒与 80 秒连续观察均无播放中缓冲（仅跳转/起播等待首片），缓存命中的分片请求仅 27–42ms；此前 1:1 对齐版本在同样环境下因 1–2 秒碎片生成慢于实时而多次缓冲。

### 外置 mpv 播放（Android 16 / iOS 18+）

Docker / 远程模式支持浏览器播放与**外置 mpv 播放**两种方式：容器不安装 mpv，手机/平板上的外置 mpv 类 App 直接拉取签名原始流与同一份弹幕 ASS 字幕解码（不经过服务端转码，思路对齐 Linux 本机 mpv 模式：外置 App 负责解码与渲染，WebUI 负责解析、弹幕和历史）。设置页「启用外置 mpv 播放模式」开关开启时，手机/平板浏览器直接走外置模式——起播、续播、上一集/下一集都直接唤起外置 App，**不再挂载浏览器 `<video>` 解码，也不先用浏览器播放**；关闭开关即恢复浏览器播放（服务端按需转码，桌面浏览器无法唤起外置 App 时同样使用浏览器播放）。

- **开关（外置 mpv 播放模式）**：设置页「播放器（浏览器本地解码）」卡片中的「启用外置 mpv 播放模式」（`playback.externalMpv`，默认开启）；同一卡片还有「启用服务端按需转码」（`playback.serverTranscode`，默认开启）。外置 App 始终直接播放原始流，不受转码开关影响。
  - 开启 + Android/iOS 浏览器：播放页不挂载浏览器 `<video>`，起播/历史续播/自动下一集/点「下一集」都先自动交接给外置 App（首次若浏览器拦截自动跳转，覆盖层会提示点「重新打开」）；外置返回后停在外置待机覆盖层，不使用浏览器播放，可「继续外置播放」「复制流地址」「临时改用浏览器播放本集」，也可直接上一集/下一集（自动再次外置）。
  - 开启 + 桌面浏览器：无法唤起外置 App，回退浏览器本地解码；播放页仍显示「外置 mpv 播放」按钮用于复制流地址/字幕地址。
  - 关闭：`POST /api/player/external` 返回 409「外置 mpv 播放已在设置中关闭」，播放页隐藏外置入口（控制条按钮与快捷操作按钮），起播与返回都使用浏览器播放；正在外置播放的会话不受影响、仍可返回网页结束。
- **入口**：关闭开关的普通浏览器模式下，播放页控制条显示「外置 mpv」图标按钮，右侧「快捷操作」显示「外置 mpv 播放」按钮；外置模式开启时由播放舞台覆盖层提供「打开/继续外置播放」「复制流地址」「临时改用浏览器播放」按钮。
- **Android 16（Chrome）→ mpv-android**：通过 `intent://<宿主机地址>/api/stream/...#Intent;scheme=http;type=video/mp4;package=is.xyz.mpv;S.browser_fallback_url=...;i.position=<毫秒>;S.title=<标题>;end` 直接唤起（HLS 流的 `type` 为 `application/vnd.apple.mpegurl`）；`i.position` 带入当前续播位置（毫秒），`S.title` 显示片名·集数。mpv-android 的 applicationId 为 `is.xyz.mpv`（Google Play / GitHub 版本）；未安装时 Chrome 会打开 `/?external=fallback#/player` 提示页，自动结束外置状态并弹出可复制的签名流地址 / 弹幕字幕地址。Android Firefox 等不支持 `intent://` 的浏览器请使用「复制流地址」。
- **iOS 18+（Safari）→ Outplayer**：通过 `outplayer://x-callback-url/play?url=<签名流地址>&position=<秒>&subtitle=<弹幕 ASS 地址>&x-success=<返回地址>&x-cancel=...&x-error=...` 唤起（Outplayer 为 mpv/ffmpeg 内核，支持 MKV/HEVC 10bit/HDR/ASS 字幕，需 iOS 18 与已安装 Outplayer）。关闭 Outplayer 后经 `x-success` 回到 `/?external=return#/player`，页面自动结束外置播放并停在外置 App 的进度（若回调带 `position`/`duration` 秒数则采用回传值；否则由流代理跟踪的播放位置同步，未发生拖动时按外置期间时钟外推）；`x-cancel`/`x-error` 同样回到该地址。
- **交给外置 App 的内容**：带 HMAC 签名的绝对流地址（当前 WebUI 访问源，如 `http://<host>:8095/api/stream/...`，点播源所需 Referer/UA/Cookie 由服务端代理注入，外置 App 无需填写请求头）、当前弹幕的 ASS 字幕地址（`/api/danmaku/asset/<playToken>/<sig>/danmaku.ass`，与 Linux mpv 模式同一份 `xmlToAss` 结果，无弹幕或弹幕未加载时不带）、以及起播位置（秒）。外置 App 原生支持续播位置与字幕选择；字幕以外挂 ASS 轨加载即可。
- **外置播放期间**：网页端立即停止本地解码（避免双重播放/声音叠加），播放页舞台替换为「正在使用 Outplayer / mpv-android 播放」覆盖层，提供「重新打开」「复制流地址」「切回网页播放」；其他播控按钮禁用（播放/暂停/跳转/音量/倍速/全屏由外置 App 自己处理，网页/遥控器/一起看无法控制外置 App，尝试 `/api/player/pause` 等会返回 409），「停止播放」仍可用；服务端状态保持 `playing` 并按真实墙钟持续推进（不再有 5 秒上限），后台每 5 秒把外推进度写入历史；浏览器残留上报会被忽略。外置 App 只接收当前单集地址，不会在外置 App 内自动/远程切集（外置 App 播完当前集即停）；返回网页后停在外置进度，可直接点上一集/下一集、继续播放浏览器或再次交给外置 App。服务端流代理同时跟踪外置 App 的媒体请求：HLS 记录分片时间线（起播毫秒/片段时长/总时长），单文件按 Range 起始字节比例 × 总时长估算（总时长未知时自动探测 MP4 `moov/mvhd` 或 MKV/WebM `Info/Duration`），并检测相邻分片请求是否出现与墙钟不符的跳变（拖动进度条/暂停后恢复），用于返回时同步真实进度。
- **返回网页后**：切回浏览器（页面 `visibilitychange` 变可见 / `pageshow` / `x-success` 回址）会自动调用 `POST /api/player/external/end`，外置标记清除、状态回到暂停并停在返回进度。**外置模式开启时**：页面停留于待机覆盖层，不挂载浏览器播放器，可点「继续用 X 播放」按该进度重新外置、点「临时改用浏览器播放」只对本集挂载浏览器播放器（暂停态）、或上一集/下一集自动再次外置；**开关关闭时**：浏览器播放器按该位置重新加载（暂停态），播控全部恢复。返回位置的优先级：`x-success` 回传的 `position` > 流代理跟踪到的位置（检测到拖动/暂停偏移时采用，HLS 还会回填列表总时长）> 墙钟外推。回到页面会先等约 1.8 秒再按时钟外推结束，避免 `x-success` 整页跳转先被结束竞态打断；若回址参数（`position` / `duration`，也兼容追加在 `#` 后）晚于页面可见到达，服务端在 60 秒内、未开始新播放且同一 `playToken` 时按回传值补正刚结束的外置进度并保存历史。接口返回完整播放状态（含 `hasNext/hasPrev`），返回后立即可切集。
- **桌面浏览器**：不是 Android / iOS 时即使开关开启也继续用浏览器解码；点击「外置 mpv 播放」只弹出「外置 mpv 播放」弹窗，给出可复制的签名流地址与弹幕 ASS 地址（不会进入外置状态）。
- **安全与边界**：弹幕 ASS 资源与播放会话（`playToken`）绑定并单独签名，停止/切换播放后失效（410）；`/api/player/external` 仅浏览器模式可用，mpv 模式返回 409；一起看跟随者（无控制权）不能交接；外置 App 始终直接拉取原始流、不经过服务端按需转码，编码/字幕/音轨能力由外置 App 决定；外置 App 内拖动进度条后返回，HLS（带 `ENDLIST` 的 VOD 列表）按分片时间线、单文件按 Range 字节偏移比例反推同步（总时长未知时自动探测 MP4/MKV 元数据，其他封装回退回调或时钟外推）；直播/无 `ENDLIST` 的列表仍回退回调或时钟外推。暂停等实时状态无法精确同步。

### 手机端浏览器布局

Docker / 远程模式不需要额外的手机 App：手机浏览器直接打开同一个 `http://<宿主机 IP>:8095/` 即可。页面在窄屏（≤ 820px）自动切换为参考安卓手机版优化的布局，桌面宽屏保持原样：

- **底部导航**：侧边栏改为底部 7 个入口（点播 / 直播 / 搜索 / 收藏 / 历史 / 一起看 / 设置），图标 + 文字，适配 iOS 底部安全区；顶部保留品牌标记、当前页面标题和快捷操作。
- **顶栏与返回**：详情页、播放页在顶栏显示返回键，手机端不再重复显示页面大标题，把首屏空间留给内容。
- **点播 / 直播 / 收藏**：手机竖屏默认 3 列海报网格（安卓手机版默认列数）、横滑站点与分类 Tab、分类筛选条横滑；平板/横屏自动增加列数。直播为 2 列宽卡片。
- **详情与选集**：海报 + 信息纵向排布，选集按钮 4 列网格，线路 Tab 横向滚动。
- **播放页（Docker 浏览器本地解码）**：视频舞台全宽贴顶显示（16:9），触控尺寸的播放/上下集/倍速/全屏按钮，进度条与选集更大；浏览器模式下手机 <video> 自动启用原生控件，内联与全屏都可直接暂停、拖动进度和退出全屏，页面下方的自定义控制条继续提供倍速、上下集等能力。
- **底部迷你播放条**：离开播放页后停在底部导航上方，显示封面、片名、播放/暂停、进入播放页与停止；点击信息区域可回到播放页。
- **其他**：搜索、历史、一起看、设置、弹窗/配置中心均按手机宽度重排；输入框使用 16px 字号避免 iOS 聚焦缩放。

竖屏建议直接刷点播/直播；播放时点击全屏按钮横屏观看效果更好。

### 远程访问与安全

WebUI **没有内置登录、鉴权或 TLS**，任何能访问端口的人都可以操作点播源、播放、配置中心与一起看：

- 局域网使用：限制在可信网段，防火墙只放行需要的来源；不要把 8095 直接暴露到公网。
- 跨网络/公网使用：优先用 WireGuard / Tailscale 等 VPN 接入；或放在带 HTTPS 与身份认证的反向代理后（如 Caddy Basic Auth、Nginx + Authelia）。
- 反向代理需要挂在站点根路径（应用不支持子路径前缀），并关闭对 `/api/events` 的响应缓冲（Nginx 设置 `proxy_buffering off;` 或使用 `X-Accel-Buffering: no`）；视频流使用普通 HTTP Range，不需要 WebSocket。
- 本地文件默认只在 `PICKTV_WEBUI_MEDIA_DIRS` 内可读；不要把这个变量设成 `/` 或数据目录，避免通过播放接口读取到设置/登录态文件。

### 浏览器模式的实现与边界

- 点播地址解析完成后，服务端为每次播放生成一次性 `playToken` 与 HMAC 签名 URL；HLS 播放列表会重写为签名代理地址，分片、AES 密钥与嵌套播放列表都经 `/api/stream` 转发，点播源要求的 `Referer / User-Agent / Cookie` 只保留在服务端，不会下发给浏览器。直链播放同样走该代理，因此不依赖点播源/浏览器 CORS。
- 浏览器播放默认走服务端按需转码的虚拟 HLS（见「服务端按需转码」）：H.264/AAC 由 hls.js 加载；关闭转码或回退原始流时，HLS 使用 hls.js，HTTP-FLV / MPEG-TS 使用 mpegts.js，MP4/WebM 等使用浏览器原生支持，`/api/stream` 只读取并转发字节。
- 播放状态由浏览器通过 `POST /api/player/report` 上报（进度、时长、暂停、分辨率）；暂停/继续/跳转/倍速/音量等控制由服务端写入递增的命令 `seq`，浏览器通过 SSE 应用，因此一起看等远端控制仍然生效；播放结束由服务端决定自动下一集并继续写入历史。
- 弹幕仍在服务端匹配，服务端按与 ASS 轨相同的车道布局生成 `/api/danmaku/comments` 数据，浏览器用 Canvas 叠加渲染；浏览器模式不写 `danmaku/*.ass`。
- 浏览器自动播放策略可能拦截带声音的自动播放：此时页面会显示「点击继续播放」，点一下即可；这不是错误。
- 编码支持由浏览器决定：H.264/AAC 最普遍，VP9/AV1 取决于浏览器；HEVC/10bit/HDR 在 Windows/macOS 的某些浏览器可用，Linux 桌面浏览器通常不可用。DASH（`.mpd`）暂不支持，请换线路。
- 远程模式暂不支持切换内嵌音轨/字幕轨，也暂不支持加载外挂字幕；自动/手动弹幕不受影响。
- 外置 mpv 播放（`POST /api/player/external`）：把同一份签名流地址、弹幕 ASS 资源（`/api/danmaku/asset/<token>/<sig>/danmaku.ass`）与起播位置交给手机上的外置 App——Android 16 用 mpv-android（intent URL），iOS 18+ 用 Outplayer（x-callback-url）；外置期间网页停止本地解码、状态由服务端按时钟外推，流代理按 HLS 分片/Range 请求跟踪真实播放位置（含用户在外置 App 内拖动进度后的位置与 HLS 总时长），返回网页时通过 `POST /api/player/external/end` 停在同步后的进度并恢复浏览器播放器；桌面浏览器只能复制地址；外置 App 本身不可被网页控制，详见上文「外置 mpv 播放」。
- 同一个 WebUI 实例只有一个共享播放器状态（所有标签页看到同一进度），适合个人自用（家庭服务器/远程自己的电脑），不是多租户服务。

### 内置 Node.js 18 运行时

`webui/runtime/node/` 已随应用集成 Node.js 18（当前为 linux-x64 v18.20.8，只保留 `bin/node`、`LICENSE` 与 `VERSION`）。在其它架构（如 linux-arm64）或需要重新安装时执行：

```bash
./scripts/install-node.sh                # 按当前 CPU 架构下载并校验（SHA-256）安装最新声明的 v18.20.8
./scripts/install-node.sh --arch arm64   # 指定架构
./scripts/install-node.sh --force        # 强制重新下载
```

脚本只会安装 Node.js 18.x 到 `runtime/node/`，下载后会用官方 `SHASUMS256.txt` 校验完整性，不依赖 npm，也不影响系统 Node。

常用选项：

```bash
node server.js --port 8095 --host 127.0.0.1 --data-dir ~/.local/share/picktv-webui
```

| 选项 | 环境变量 | 默认值 |
| --- | --- | --- |
| `--host` | `PICKTV_WEBUI_HOST` | `127.0.0.1`（局域网/平板访问可设为 `0.0.0.0`，注意 WebUI 无登录鉴权，只应在可信局域网使用） |
| `--port` | `PICKTV_WEBUI_PORT` | `8095` |
| `--data-dir` | `PICKTV_WEBUI_DATA` | `~/.local/share/picktv-webui`（遵循 `XDG_DATA_HOME`） |
| `--playback <mpv\|browser>` | `PICKTV_WEBUI_PLAYBACK` | `mpv`（可选 `browser` 启用远程/Docker 的浏览器本地解码，别名 `remote`/`headless`/`docker`） |
| `--open` | - | 启动后自动打开浏览器 |
| `--exit-on-window-close` | - | 关闭最后一个 WebUI 窗口（或标签页）后自动退出后端；最小化窗口不会退出。Arch 启动器默认启用 |
| - | `PICKTV_WEBUI_NODE` | 覆盖 WebUI 主服务使用的 Node.js 可执行文件（Node 点播源始终使用内置 Node 18） |
| - | `PICKTV_WEBUI_MEDIA_DIRS` | 仅浏览器模式：允许打开的服务端本地媒体目录（路径分隔符分隔）；留空则禁止本地文件 |

局域网同步服务器可直接使用仓库内的 `sync-server/`：`cd sync-server && node server.js`（默认 `http://0.0.0.0:9979`，`TOKEN=mysecret` 可启用访问令牌，详见 `sync-server/README.md`）。WebUI 设置页输入 `http://<局域网IP>:9979`（或带 `?token=mysecret`）即可双向同步观看历史。

首次打开会看到引导页：填入 `.js.md5` 地址，勾选信任确认后点击「添加并启动」。WebUI 会下载 `.md5`、校验脚本 MD5、以子进程启动源运行时并读取 `/config` 站点列表。

### 数据目录

```
~/.local/share/picktv-webui/
  settings.json            设置（mpv/弹幕/一起看等）
  sources.json             已保存的 .js.md5 源与当前源
  sources/<id>/index.js    校验后的源脚本（index.js.previous 为上一版）
  sources/<id>/data/       源运行时数据目录（配置中心登录态等）
  sources/<id>/runtime.log 源进程日志
  history.json             观看历史（含进度、集数、线路）
  keeps.json               收藏
  danmaku-memory.json      手动弹幕选择记忆（按剧集复用）
  danmaku-history.json     弹幕来源记忆（已命中的 extcomment/兜底节点，按剧与播放域名复用）
  danmaku/*.ass            生成的弹幕字幕文件
```

---

## 功能

- **点播**：站点切换、首页推荐、分类浏览、筛选、分页/加载更多、详情、线路切换、选集。聚合推荐站点（如豆瓣首页）的 `msearch:` 条目没有独立详情，点击后会按片名自动搜索全部站点并筛选匹配的播放源（与安卓端行为一致）。
- **搜索（流式渐进返回）**：全站聚合搜索通过 `POST /api/search/stream`（NDJSON）逐站点返回结果，前端边搜边显示（通常不到 1 秒出现首批结果），不再等待全部站点；后端并发上限 32，单站点 10 秒、整体 15 秒超时保护，旧的 `POST /api/search` 仍保留完整汇总结果。切换关键词时自动取消上一轮仍在进行的搜索。
- **直播**：名称含「直播」或斗鱼/虎牙等站点归入「直播」，支持分类/频道/线路清晰度（同一套 Spider 接口）。
- **搜索**：聚合搜索全部可搜索点播站点（并发 + 超时保护），或指定单站点搜索；支持快速搜索与搜索历史（本地存储）。
- **详情与续播**：简介、演职员、海报、历史进度提示、继续播放/从头播放、收藏。详情为空线路或播放报错（无播放源/线路缺失）时弹窗询问是否按片名搜索其他站点换源，确认后跳转聚合搜索；详情页空线路占位也提供「搜索其他播放源」按钮。
- **局域网同步服务器（观看历史）**：对齐安卓端 `ServerSync` 与仓库内 `sync-server/`（默认端口 9979）：
  - 设置页「局域网同步服务器」或历史页「同步服务器」弹窗填写地址（支持 `http://192.168.1.10:9979`、可省略 `http://`，启用 `TOKEN` 时写 `?token=xxx`），可执行**双向同步 / 仅上传 / 仅拉取**；
  - 自动同步默认开启：启动/片源就绪及打开历史页时静默拉取合并，停止播放/退出等节点防抖上传，删除/清空历史同步删除墓碑（避免下次拉取复活）；
  - 协议与安卓/WinUI 的 `History` JSON 兼容（`site@@@vodId@@@cid` key、`createTime/position/duration/vodFlag/vodRemarks/sourceKey` 等字段）；合并时按站点+影片或规范化片名匹配，只写回进度与集数，保留本机线路/封面；对端站点 key 不同（如 `nodejs_jutou` vs `AiNewJuTou`）时自动宽松解析到本机站点；直链/本地文件记录不会上传。
- **mpv 播放（原生窗口）**：
  - 播放/暂停、上一集/下一集、停止、进度拖动、音量 0-150、静音、倍速 0.25-4x、全屏切换；
  - 音轨 / 字幕 / 视频轨切换；
  - 解析结果中的外挂字幕可一键加载到 mpv；
  - 外挂字幕与弹幕同时显示（一个作主字幕、一个作副字幕）时，副字幕同样按 ASS 原始样式渲染（关闭 mpv 副字幕默认的 `strip` 样式剥离），弹幕颜色、字号与滚动位置不会被压成默认字幕样式；
  - 自动播放下一集、历史续播（默认 >5s 且距结尾 >10s 时续播）、打开视频/切集自动全屏（默认关闭，可在设置页「播放与搜索」开启）；
  - 「打开链接 / 本地文件」：直接播放 http/https 直链或本机绝对路径文件（10bit 本地文件同样可用；本地文件不能共享到房间）。
- **浏览器本地解码（Docker/远程模式）**：
  - 播放/暂停、上一集/下一集、停止、进度拖动、音量 0-100、静音、倍速 0.25-4x、全屏；
  - 浏览器播放默认由服务端按需转码为 H.264/AAC HLS（VAAPI/CPU + 预取 LRU 缓存 + 原片完整时长虚拟列表，可任意跳转与续播）；关闭转码/不可用/直播时回退原始流，由 hls.js（HLS）、mpegts.js（HTTP-FLV / MPEG-TS）或浏览器原生（MP4/WebM 等）解码；
  - 「打开链接 / 本地文件」：http/https 直链经签名代理；本地文件仅限 `PICKTV_WEBUI_MEDIA_DIRS` 指定目录；
  - 自动播放下一集、历史续播、打开视频/切集自动全屏（默认关闭）、SSE 播放状态、一起看远端控制与历史同步；
  - 播放页实时显示浏览器上报的分辨率、流类型与解码方式；
  - **外置 mpv 播放模式**（开关默认开启）：手机/平板起播、续播、切集自动交给 mpv-android / Outplayer，不挂载浏览器 `<video>`、不先用浏览器播放；带入签名流地址、弹幕 ASS 字幕与起播位置；外置期间显示覆盖层、页面进度按时钟持续推进；返回后停在待机覆盖层（可继续外置、切集、临时浏览器播放本集）；桌面浏览器回退浏览器播放并给出可复制的流/字幕地址弹窗。
- **弹幕**：
  - 滚动弹幕按显示刷新率（最高 60fps）渲染：加载弹幕时通过 mpv `lavfi` fps 滤镜做帧复制（不改变画面内容），解决 24/25fps 视频上字幕只在视频帧更新导致的弹幕跳动/掉帧；
  - **默认弹幕匹配机制（对齐安卓端 uosc_danmaku 管线）**：自动加载依次尝试
    1. 站点直链解析：B站 / 巴哈姆特 / 芒果TV / 爱奇艺 / 腾讯 / 优酷（按播放直链识别并解析分段弹幕）；
    2. 已记住的社区节点（按剧名 + 播放域名缓存，命中后后续剧集优先复用）；
    3. API 接口 extcomment（略过官方 dandanplay 域名）；
    4. 兜底节点（按配置顺序返回第一个有数据的节点）；
    5. 目录搜索：dandanplay/LogVar 兼容接口搜索作品并拉取分集评论，按片名相似度（含季/集、简繁转换、标题清洗与默认标题替换规则）匹配作品和集数；也支持通用 `name/episode` 接口（含 `{name}`/`{episode}` 占位符）；
    6. 360kan 严格片名自动关联（片名精确、唯一作品、明确集数才采用，解析到播放页后复用直链解析与兜底节点）；
    7. 以上都未命中时回落到点播源弹幕接口 `/danmu/auto`。
  - **默认匹配源**：API 接口默认 `https://danmu.cynn.top/cynnsq|炊烟袅袅` 与 `https://api.dandanplay.net`（点播源配置里的 `danmaku` 字段优先，内置默认始终追加兜底）；兜底节点默认 `https://dmku.hls.one` 与 `https://danmaku-api.152468.xyz`。设置页「弹幕」卡片可覆盖 API 接口/兜底节点、开关 360kan 关联与 TMDB 英文片名转换，留空即使用默认。
  - 匹配过程在后台执行，URL 来源链与目录搜索并发但保持来源链优先；已命中的节点写入 `danmaku-history.json` 以加速后续剧集。
  - 手动搜索弹幕同样走默认弹幕源：目录接口（cynnsq/dandanplay 等）与点播源 `/danmusearch/api/search` 并发搜索，目录作品（含封面）优先展示；选择分集后直接从目录接口拉取该集弹幕（`/api/v2/comment`），点播源结果仍走 `/danmu/manual`；
  - 手动选择会记住（按站点+影片+线路），换集时按集数自动沿用；
  - mpv 模式下弹幕转换为 ASS 字幕交给 mpv/libass 叠加渲染；浏览器模式下使用服务端同一份车道/时长布局，由页面 Canvas 叠加渲染。两种模式都支持字号、不透明度、速度，可在播放页开关、重新自动匹配。
- **历史 / 收藏**：自动记录进度（每 5 秒及暂停/停止/切集时写入），支持删除、清空、收藏切换。
- **界面主题**：深色 / 亮色两套主题，默认「跟随系统」随操作系统深浅色模式自动切换；顶栏主题按钮可快速循环切换（跟随系统 → 亮色 → 深色），设置页「外观」卡可选择并立即保存；主题偏好镜像到 localStorage，刷新无闪烁。
- **设置**：源管理（切换/检查更新/重启运行时/清理缓存/查看日志/配置中心）、mpv 参数（仅 mpv 模式显示；路径、hwdec、vo、GPU API、tone-mapping、额外参数）、弹幕、播放与搜索（自动下一集、历史续播、打开视频/切集自动全屏、聚合/快速搜索）、一起看默认值。浏览器模式下设置页会改为显示当前播放模式说明。
- **配置中心**：直接内嵌当前点播源提供的 `/website`（登录网盘、填写 Cookie 等），通过 WebUI 同源反向代理加载。
- **一起看**：创建/加入房间、成员与权限（房主授权/收回控制、指定同步设备、踢出）、聊天、播放同步（LOAD/PLAY/PAUSE/SEEK/SET_SPEED/CHANGE_EPISODE/SNAPSHOT、空闲状态、房间关闭）。播放状态通过 WebSocket + 2 秒快照轮询同步；视频由各自本机点播源解析，不经过房间服务。

### 不支持 / 有意省略

- 只支持 `.js.md5` Node 点播源；不支持 JAR / 内嵌 JS / Python / 普通 JSON/XML 配置或直连解析器配置。
- 不含 Android 版的本地 Node 服务管理、APK 下载 / 缓存下载 / 投屏（DLNA）等平台特性。
- 一起看不含 LiveKit 语音（只同步聊天与播控）。
- 浏览器本地解码模式：不支持 DASH（`.mpd`）；不支持切换内嵌音轨/字幕轨和加载外挂字幕；编码受浏览器限制（10bit/HEVC 通常不如 mpv 可用）；需要 mpv 级解码时请用本机 mpv 模式或手机上的外置 mpv 播放（外置期间网页/遥控器无法控制外置 App，也不自动切下一集）；具体见「Docker / 远程模式」一节。

---

## 本机 mpv 的 Linux 10bit / HDR 播放建议

仅 mpv 模式显示「播放器（mpv）」设置；这些设置会映射为 mpv 启动参数：

| 设置 | mpv 参数 | 说明 |
| --- | --- | --- |
| 硬解 `hwdec` | `--hwdec=<值>` | 默认 `auto-safe`。NVIDIA 通常自动用 `nvdec`/`nvdec-copy`；也可手动选 `nvdec`、`vaapi`、`vaapi-copy`。若出现花屏/崩溃改 `no` 走软件解码（10bit 最稳，CPU 占用更高）。 |
| 视频输出 `vo` | `--vo=<值>` | 默认 `auto`；可指定 `gpu-next`（libplacebo，HDR 映射更好）或 `gpu`。 |
| GPU API | `--gpu-api=vulkan/opengl` | 默认 `auto`。 |
| 色调映射 | `--tone-mapping=<值>` | HDR 内容建议 `bt.2390`；默认 `auto`。 |
| 额外参数 | 原样追加 | 每行/每条一个参数，如 `--http-proxy=http://127.0.0.1:7890`、`--vo=gpu-next`。 |

说明：

- WebUI 启动 mpv 时会清理环境里的 `HTTP_PROXY/HTTPS_PROXY/ALL_PROXY` 等变量，避免本地点播源代理地址（`127.0.0.1`）被系统代理劫持；需要代理访问外网视频流时，用额外参数显式传入 `--http-proxy=...`。
- 修改 mpv 设置后会在**下一次开始播放**时生效（空闲时会重建 mpv 会话）。
- 播放页「视频解码信息」实时展示 `video-params/pixelformat`、`hwdec-current` 等，可用来验证 10bit 是否由 mpv 正常解码。
- 默认关闭 mpv 用户配置（`--no-config`），避免个人配置干扰；声音默认 100，最大 150。

---

## 一起看（Watch Party）

WebUI 可作为客户端连接本仓库的 `watchparty-node` 或 Docker 部署的 `watchparty-server`。

使用本仓库的 Node 服务端（零依赖）：

```bash
cd ../watchparty-node
CREATE_KEY=mykey LISTEN_ADDR=0.0.0.0:8090 PUBLIC_URL=http://192.168.1.10:8090 \
  DATA_DIR=./data node index.js serve
```

然后在 WebUI：

1. 先播放一部影片（或在详情页点「创建一起看房间」），进入「一起看」页；
2. 填服务端地址、建房口令（与服务端 `CREATE_KEY` 一致）、昵称，点击「创建房间」；
3. 其他人输入 6 位房间码加入（字母数字，不含 I/O），或直接在 Android 客户端加入同一个房间。

说明：

- 与 `watchparty-node` 连接时通过 WebSocket 实时同步；连接官方 Go 版 `watchparty-server`（仅通过 LiveKit 广播事件）时，WebUI 会自动依赖 2 秒一次的快照轮询工作（播放状态/成员/聊天最迟约 2 秒更新）。
- 加入方用**自己的**当前点播源解析房间媒体（按 `siteKey + vodId + flag + episodeIndex/episodeName`），不需要视频代理；直链房间（`media.url`）直接播放 URL。
- 非控制方本地播放控制按钮会被禁用，服务端同样会拒绝（提示跟随中）。
- 房主可勾选「共享当前点播源地址」，服务端会校验为 http/https 且非回环地址的 URL；本地源地址不会发送。
- Docker/浏览器本地解码模式同样可建房/加入：房主/授权成员的暂停、跳转、倍速等命令由服务端写入播放器命令队列，经 SSE 下发到浏览器本地播放器执行。
- 不支持语音聊天；房间权限/聊天/播放同步与协议 v1 对齐（`docs/WATCH_PARTY_PROTOCOL.md`）。

---

## 开发与测试

```bash
cd webui
npm test          # 需要 node >= 18、mpv、ffmpeg（mpv 模式测试用 ffmpeg 生成 10bit HEVC 样本）
```

`headless.test.js` 与 `stream-proxy` 相关用例不依赖 mpv/ffmpeg；其余 mpv 播放/一起看测试仍需要本机 mpv 与 ffmpeg。

测试覆盖（`test/`，74 项，全部离线、不访问公网）：

- `unit.test.js`：URL/.md5 解析、配置归一化、loopback 重写、选集/线路拆分、详情/播放标准化、B 站 XML → ASS、弹幕清洗、mpv 参数、设置校验、存储、一起看协议辅助函数。
- `headless.test.js`：浏览器模式（Docker/远程）的签名流代理与播放会话、HLS 主/子列表与密钥/分片重写、上游请求头注入、MP4 Range、签名篡改/会话失效、弹幕 Canvas 布局数据、`/api/player/report` 上报、控制命令 `seq`、播放结束自动下一集、本地媒体目录限制。
- `external.test.js`：外置播放器交接——Outplayer x-callback-url（url/subtitle/position/x-success/cancel/error 编码）与 mpv-android intent URL（HLS/普通流 MIME、fallback）构建；浏览器模式 `POST /api/player/external` 的签名流地址与弹幕 ASS 资源（含篡改/失效校验）、外部状态生命周期（忽略残留上报、拦截播控、按回传位置结束并恢复）、Android/iOS/其他平台与 origin 校验、mpv 模式拒绝、前端入口与覆盖层静态断言。
- `external-progress.test.js`：外置 App 内拖动进度后的返回同步——HLS VOD 分片时间线跟踪（向前/向后拖动、无回调 position 时返回同步进度并回填总时长与历史）、顺序预取不被误判为拖动、单文件 Range 字节比例换算（已知总时长）、MP4（moov/mvhd）与 Matroska/WebM（EBML Info Duration）在时长未知时的元数据探测、仅主列表/未请求分片时保持墙钟外推。
- `transcode.test.js`：服务端按需转码——VAAPI/CPU 参数与原始时间戳偏移、竖屏/4K 缩放偶数尺寸、14 秒 HEVC 10bit 真实样本的虚拟播放列表（4+4+4+2 秒，全量列出而不是已转码片段）、仅创建播放不探测、播放列表返回后写入原片总时长、起点预热且只预取随后 2 片（不越窗）、缓存命中不再访问上游、跳转到末尾分片按需生成 H.264 8bit+AAC 且 TS 时间戳位于原片 12s、上游请求头注入、上报/历史保持原片时间轴、签名篡改 403、停止后 410、关闭设置与直播跳过转码；「HLS 伪装 `.png` 分片」集成用例（master 选流、EXTINF 与上游对齐、伪装分片按需下载并输出 H.264/AAC、上游请求头校验、分片缓存命中、续播位置到对齐分片的映射、AES-128/主列表解析单元断言）；新增短碎片合并用例（1–4 秒长短不一上游分片按 ≥4 秒合并、末尾过短尾片并入前组、`#EXT-X-DISCONTINUITY` 不跨组、默认 prefetch=4/concurrency=3；12 个 1 秒 `.png` 上游分片合并为 3 个约 4 秒虚拟分片，单虚拟分片并行拉取 4 个上游分片并输出 H.264/AAC、时间戳正确）；以及浏览器前端使用转码列表/startPosition/回退原始流/60 秒缓冲配置的静态断言。
- `source.test.js`：用本地 HTTP 提供的假 `.js.md5` 源，端到端验证下载/MD5 校验/启动/健康检查/配置读取/蜘蛛接口（首页/分类/详情/搜索/播放/直播/404 回退/更新/重启/清缓存），以及流式聚合搜索的渐进回调、整体超时与取消。
- `app.test.js`：真实 mpv 解码 10bit 样本（验证像素格式 / 硬件解码诊断）、弹幕自动加载与手动记忆、播放控制、上下集、自动下一集、历史续播、本地文件/直链播放、parse 页面回退、错误路径、HTTP API、SSE、源反向代理、外挂字幕加载。
- `party.test.js`：启动本仓库 `watchparty-node`，双客户端验证创建/加入、本地解析同步、聊天去重、暂停/继续/跳转/切集同步、授权与同步设备切换、空闲与关闭房间、URL 直连房间。
- `sync.test.js`：局域网同步服务器的字段映射、合并策略、与真实 `sync-server/` 的双向同步、站点宽松匹配、删除墓碑与鉴权。
- `runtime.test.js`：内置 Node.js 18 运行时解析与点播源固定使用内置运行时。
- `danmaku-sources.test.js`：安卓默认弹幕源与兜底节点策略、标题清洗/简繁转换/季集与作品匹配、XML/JSON 弹幕解析、六个站点直链解析器（B站/巴哈/芒果/爱奇艺/腾讯/优酷）、亲和节点/extcomment/兜底链、360kan 严格关联、LogVar/通用目录搜索、设置校验，以及 App 播放时优先走安卓默认匹配链的集成测试。

除 `npm test` 外，浏览器模式已用 Firefox headless + geckodriver 做过真实页面验证：HLS（hls.js）、HTTP-FLV（mpegts.js）、MP4 直链均可播放；弹幕 Canvas 有实际像素输出；UI 暂停/继续、服务端控制的跳转/暂停、离开播放页后的后台播放与返回恢复均通过。外置 mpv 播放另用 Playwright Chromium（iPhone iOS 18 UA、Android 16 UA、桌面 UA 与平板横屏）做过冒烟：点击入口上报正确平台与本地进度、服务端进入外置状态并外推进度、网页视频卸载与播控禁用、覆盖层/手机竖屏尺寸、切回网页播放恢复暂停态、`?external=return&position=` 回址结束外置并采用回传进度、`?external=fallback` 弹窗复制地址、桌面仅弹地址弹窗且不中断本地播放，均通过（无头环境实际发起了 `outplayer://` / `intent://` 跳转）。

服务端按需转码另用 Playwright Chromium + 20 秒 HEVC 10bit/AAC 样本实测通过：`video.duration=20`（原片完整时长，而非 4 秒分片）、自定义进度条 `max=20000` 并显示 `00:20`、拖动到 8.2s 后按需取分片继续播放、全程只请求 `/api/transcode` 而未请求原始 `/api/stream`、停止后历史记录 `position≈8–10s / duration≈20s`、再次播放直接按 `startPosition` 请求 8s 附近分片续播（不请求 `seg-00000.ts`）；另用失效 ffmpeg 验证转码分片失败时自动回退原始 `/api/stream` H.264 流并继续播放。NAS（Intel N100）部署后经 `/api/open` 实测 VAAPI 模式：播放列表 5×4s=20s、`mode=vaapi`、按需分片 `seg-00002.ts` 约 0.62s（含排队），输出 H.264 High / yuv420p / 640×360 + AAC，停止后转码地址返回 410。

针对真实失败的「咕噜4K」源（HLS 分片全部伪装成 `.png`，3840×1608 HEVC + AAC，约 46 分钟，上游 901 个分片时长 1–5 秒，CDN 单连接仅约 130–400KB/s）已做手机模拟验证（Playwright Chromium，Android 16 UA、390×844 触屏、关闭外置 mpv 开关）：探测自动放宽扩展名并识别 HLS，虚拟播放列表 901 个上游分片合并为 494 个虚拟分片（平均 5.58 秒、总和 2757.12 秒与原片一致），`video.duration=2757.12`、`videoWidth=1920`、`videoHeight=804` H.264，进度条 `max=2757120` 显示 45:57；起播约 5–8 秒后连续播放稳定 1x，服务端持续预取把缓冲填至 60 秒以上，缓存命中分片请求 27–42ms，在 360s 与 500s 位置分别连续观察 60 秒 / 80 秒均无播放中缓冲（仅起播/跳转等待首片）；全程只请求 `/api/transcode`，无原始 `/api/stream` 请求。旧版（上游分片 1:1 对齐、预取 2、并发 2、128KB×8 Range）在同样环境下平均每片请求耗时约等于分片时长（约 3 秒），没有缓冲余量，CDN 稍慢即出现多次缓冲；现版本已修复。这类检查依赖本机浏览器/ffmpeg 与真实公网源，不随 `npm test` 自动运行。

### 目录结构

```
webui/
  server.js              启动入口（参数/环境变量、播放模式、优雅退出）
  start.sh               启动脚本（检查 Node；mpv 模式检查 mpv）
  Dockerfile             浏览器模式 Docker 镜像（内置 Node 18，无 mpv/转码）
  docker-compose.yml     单服务 Compose，数据卷 /data
  docker-entrypoint.sh   容器入口（使用镜像内置 Node 18）
  src/
    app.js               领域编排：源/蜘蛛/播放/弹幕/历史收藏/一起看适配/SSE
    http-server.js       HTTP 路由、静态文件、SSE、点播源同源代理
    source-manager.js    .js.md5 下载/校验/运行时子进程/更新/日志/URL 重写
    spider.js            Node 源 Spider 调用与响应归一化（选集/线路/播放）
    player.js            mpv 播放状态机（loadfile/属性观测/轨道/事件）
    player-headless.js   浏览器模式播放状态机（上报驱动、控制命令 seq、位置外推）
    external-player.js   外置 mpv 交接：Outplayer x-callback-url / mpv-android intent URL 构建、平台识别与 origin 校验
    stream-proxy.js      /api/stream 签名流代理（Range、请求头注入、HLS 重写、本地媒体目录限制）与 /api/danmaku/asset 会话资源（弹幕 ASS）
    mpv.js               mpv 进程与 JSON IPC 客户端、启动参数构造
    danmaku.js           弹幕 XML 解析、ASS 生成、自动/手动加载与记忆
    danmaku-sources.js   安卓默认弹幕源：站点直链解析/extcomment/fallback/目录搜索/360kan 关联
    danmaku-title.js     弹幕标题清洗、季集解析、简繁与作品/集数匹配
    danmaku-trans.js     简繁映射表（移植自安卓 Trans.java）
    party.js             一起看客户端（REST + WebSocket 客户端/快照轮询/漂移校正）
    ws-client.js         零依赖 RFC6455 客户端
    store.js             设置/源/历史/收藏/弹幕记忆 JSON 存储
    node-bootstrap.js    子进程内运行 .js.md5 脚本（兼容 Node 18）
    util.js              请求、原子写、参数解析等工具
  public/                前端单页应用（原生 ES Modules，无构建步骤）
    js/browser-player.js 浏览器本地解码播放器（hls.js/mpegts.js/原生 video、Canvas 弹幕、状态上报；外置 mpv 播放时卸载本地解码）
    vendor/              hls.js 1.5.20、mpegts.js 1.8.0 及许可证（见 vendor/README.md）
  packaging/              Arch 包与 Docker 离线镜像打包产物
  test/                  离线测试与 fake-node-source 夹具
```

### 主要 HTTP API（WebUI 自身，均位于 `/api`）

| 方法/路径 | 作用 |
| --- | --- |
| `GET /api/state` | 启动状态（源/站点/设置/播放器/一起看/mpv 信息/`transcode` 转码能力与模式/`playbackMode`） |
| `GET /api/events` | SSE：`bootstrap/player/source/party/notice/settings/library` |
| `POST /api/sources` `{url, trust:true}` | 添加并启动 `.js.md5` 源 |
| `POST /api/sources/activate` / `remove` | 切换 / 删除源 |
| `POST /api/source/update` / `restart` / `clear-cache` | 检查更新 / 重启运行时 / 清理源数据缓存 |
| `GET /api/sites?kind=vod|live` | 站点列表 |
| `POST /api/home` / `category` / `detail` / `search` | 点播浏览与聚合搜索 |
| `POST /api/play` / `open` | 播放影片（服务端解析）/ 直链或本地文件 |
| `POST /api/player/*` | pause、resume、toggle、seek、seek-by、volume、mute、speed、fullscreen、track、stop、next、prev、sub |
| `POST /api/player/report` | 仅浏览器模式：浏览器上报播放进度、时长、暂停状态与分辨率（带 `playToken`） |
| `GET /api/stream/<token>/<sig>/<base64url>` | 仅浏览器模式：签名媒体流代理（支持 Range，HLS 列表重写，子资源续签）；原始流供外置 mpv、转码源与回退播放使用 |
| `GET /api/transcode/<id>/<sig>/playlist.m3u8` / `seg-00000.ts` | 仅浏览器模式：服务端按需转码的虚拟 HLS 播放列表（完整原片时长）与按需生成/缓存的分片（MPEG-TS H.264/AAC）；会话与 `playToken` 绑定，停止/切集后 410 |
| `POST /api/player/external` | 仅浏览器模式且 `playback.externalMpv` 开启：外置 mpv 交接 `{platform, origin?, positionMs?}` → 返回 `launchUrl`（Android intent / iOS Outplayer scheme）、`streamUrl`、`subtitleUrl`（弹幕 ASS）、目标与播放器状态；`platform=other` 只返回地址不进入外置状态；关闭开关时返回 409。开启时前端在手机浏览器自动调用该接口并在外置待机覆盖层使用 |
| `POST /api/player/external/end` | 仅浏览器模式：结束外置状态并停在外置进度（可带回传的 `positionMs` / `durationMs`） |
| `GET /api/danmaku/asset/<token>/<sig>/<name>` | 仅浏览器模式：随播放会话签名的文本资源（当前为 `danmaku.ass` 弹幕字幕），供外置 App 作为字幕 URL 加载 |
| `POST /api/danmaku/*` | search、episodes、manual、auto、enable、disable |
| `GET /api/danmaku/comments` | 浏览器模式 Canvas 弹幕布局数据（当前 `contentId` 对应的车道/时间/文本） |
| `GET /api/history` / `POST /api/history/remove|clear` | 历史 |
| `GET /api/keeps` / `POST /api/keeps/toggle|remove` | 收藏 |
| `GET|PUT /api/settings` | 设置读写 |
| `POST /api/party/*` | create、join、leave、close、chat、request-control、transfer-control、control、kick |
| `GET /website*`、`/imageProxy`、`/danmusearch*`、`/danmu/*`、`/spider/*` | 反向代理到当前点播源（配置中心、海报、弹幕、直播/视频代理流） |

---

## 故障排查

| 现象 | 处理 |
| --- | --- |
| 提示找不到 mpv / 无法播放 | 仅默认 mpv 模式需要：安装 mpv（`sudo pacman -S mpv` / `sudo apt install mpv`）或在设置里填写 mpv 绝对路径；若使用 Docker/远程模式，确认以 `--playback browser` 启动（Docker 镜像默认如此） |
| 端口被占用 | `--port 8096` 换端口，或 `PICKTV_WEBUI_PORT=8096` |
| 源启动失败 / 启动超时 | 在设置中展开「运行日志」查看源脚本输出；确认网络可访问 `.js.md5` 地址；或重启运行时/重新检查更新 |
| 10bit 视频花屏、卡顿或黑屏 | 设置 → 播放器：先把 `hwdec` 改为 `no`（软件解码验证是否能播），再尝试 `nvdec` / `vaapi-copy`；HDR 偏灰可设 `vo=gpu-next` + `tone-mapping=bt.2390` |
| 页面能开但片子一直转圈 | 确认点播源站点需要登录（配置中心登录网盘/Cookie）、或换线路/站点重试 |
| 局域网其他设备打不开 | `node server.js --host 0.0.0.0`，或 Docker 检查 `-p 8095:8095`、宿主机防火墙；不要用容器内 `127.0.0.1` 访问 |
| Docker 里页面能打开但视频一直缓冲/报错 | 查看 `docker compose logs -f`；确认容器可访问外网/点播源站点；浏览器开发者工具里 `/api/stream/...` 应为 200/206；换线路或尝试 mpv 模式验证是否编码不受浏览器支持 |
| 浏览器提示“无法播放此视频” / 解码失败 | 浏览器不支持该编码或封装（例如 Linux 浏览器上的 HEVC 10bit、部分 MKV/AVI）；换 H.264/AAC 线路，或改用本机 mpv 模式 |
| 进入播放页后显示“点击继续播放” | 浏览器自动播放策略拦截，点一次即可；并非服务端错误 |
| 点「外置 mpv 播放」/ 起播自动跳转没反应 | Android 需用 Chrome 并安装 mpv-android（`is.xyz.mpv`）；iOS 需 iOS 18+ 并安装 Outplayer；未安装或浏览器拦截自动跳转时，覆盖层会提示，点「重新打开 / 打开 X」即可，或复制流地址手动打开。桌面浏览器无法唤起外置 App，自动回退浏览器播放只弹复制地址弹窗 |
| 外置播放时网页按钮无效 / 遥控器无法控制 | 外置播放期间由手机上的外置 App 自己解码与播控，网页/遥控器/一起看只保留「停止播放」、覆盖层里的重新打开/复制地址/切回网页播放；返回本页后外置模式停在待机覆盖层，可继续外置、切集或点「临时改用浏览器播放」本集回浏览器（或设置页关闭开关彻底恢复浏览器播放） |
| 外置播放后进度不准 / 拖动进度条后不同步 / 没自动下一集 / 不能切集 | 外置期间服务端按真实墙钟持续推进并每 5 秒写历史；流代理同时跟踪外置 App 的媒体请求——HLS 按分片时间线、单文件按 Range 字节偏移比例（总时长未知时自动探测 MP4/MKV 元数据，或使用历史续播/此前浏览器上报的时长），检测到拖动/暂停偏移后返回网页即同步到跟踪位置；有 Outplayer `x-success` 回传 position 时以回传为准。直播/无 ENDLIST 列表与其他未知总时长封装只能回退时钟外推或回调。外置 App 只接收当前单集，无法在其内部远程切集或自动连播，返回网页后在待机覆盖层点上一集/下一集会自动切集并再次交给外置 App；需要 App 内连续连播请关闭开关用浏览器或本机 mpv 播放 |
| 外置 App 里没有弹幕 | 字幕以外挂 ASS 形式交给外置 App（Outplayer 通过 `subtitle` 自动加载；mpv-android 需在播放页手动选字幕/轨道或长按加载），并确保网页端弹幕已「已加载」且不是直链/直播（`nodanmu`） |
| Docker 模式容器的“本地文件”打不开 | 浏览器模式只允许 `PICKTV_WEBUI_MEDIA_DIRS` 指定目录内的文件；把媒体目录挂载到容器并设置该变量，填写容器内绝对路径。不要把变量设为 `/` 或 `/data` |
| 容器重启后原播放页报 410 / 无法续播 | `playToken` 在进程重启后失效：刷新页面并重新选择剧集即可 |
| 国内构建 Docker 镜像下载 Node 失败 | 使用 `--build-arg NODE_MIRROR=https://npmmirror.com/mirrors/node`；apt 源可按需使用构建环境镜像 |
| 一起看创建提示建房口令错误 | 服务端 `CREATE_KEY` 与设置里的建房口令一致吗？ |
| 一起看连上但不实时 | 确认服务端是 `watchparty-node`（WebSocket 实时）；官方 Go 版仅 LiveKit 广播，WebUI 使用 2 秒快照轮询 |

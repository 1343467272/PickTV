# PickTV WebUI Docker 镜像

本目录提供可直接 `docker load` 的远程模式镜像（服务端按需转码 + 浏览器解码 + 手机外置 mpv）以及重建脚本。

## 预构建镜像

- 文件：`picktv-webui-1.0.0-docker.tar.gz`（约 258 MB，Docker archive + gzip；镜像解压后约 741 MB；2026-12-20 基于含「服务端按需转码（VAAPI）/ 预取缓存 / 原片完整时长 HLS / 伪装 .png 分片的 HLS 源（并发 Range 拉取 + 短分片合并虚拟分片 + 3 并发 4 预取）」的源码重建并导出）
- 镜像标签：`picktv-webui:1.0.0`
- 架构：`linux/amd64`
- 基础：`debian:bookworm-slim` + 内置 Node.js 18.20.8（libc 版，非 musl）+ `ffmpeg` / `ffprobe`（Debian 5.1.9）+ Intel VAAPI 驱动（`intel-media-va-driver` iHD、`i965-va-driver`）+ `ca-certificates`
- 运行用户：`picktv`（UID/GID 1000）；数据卷：`/data`（只保存设置/历史/点播源/弹幕缓存；转码分片仅在内存 LRU 中）
- SHA-256：`175fa2d3b39c1afa2fb9e342f960571b9800c1e230da4ad122f0954a0df2b1f8`（见 `picktv-webui-1.0.0-docker.tar.gz.sha256`）
- 镜像内**没有** mpv / 桌面环境 / 系统浏览器

### 浏览器播放：服务端按需转码（默认开启）

- 服务端先 `ffprobe` 读取原片总时长，生成**完整原片时长的虚拟 VOD HLS 播放列表**（一次性列出全部分片并 `#EXT-X-ENDLIST` 闭合）。普通文件按 4 秒固定分片；HLS 片源把连续的上游分片**合并为至少 4 秒的虚拟分片**（不跨 `#EXT-X-DISCONTINUITY`，末尾过短尾片并入前一组），`EXTINF` 为组内上游分片实际时长之和（总和等于原片时长）。上游碎片常为 1–5 秒且 1–2 秒碎片很多，合并后虚拟分片约 4–9 秒（真实 4K 源 901 个上游分片合并为 494 个虚拟分片、平均 5.58 秒），避免 1 秒碎片生成耗时超过实时导致播放中反复缓冲。`hls.js` / `<video>` 立即拿到原片总时长，自定义进度条、原生进度条、续播与历史都使用原片时间轴——不会只显示已转码片段。
- 分片真正被请求时才启动 ffmpeg 单独转码该分片（普通文件 `-ss/-t` 精确切到原片位置；HLS 源并行拉取该虚拟分片覆盖的 1–3 个上游分片并拼成临时 TS 后 `-i 本地TS -ss 偏移 -t 时长` 帧精确裁剪），输出 **H.264 High 8bit yuv420p + AAC** MPEG-TS；TS 时间戳按原片偏移保持连续。默认 3 个并发转码槽位（2 个预取 + 1 个留给按需请求/跳转）预取播放头后的 4 个虚拟分片（HLS 约 20–30 秒内容），转出的分片进入内存 LRU 缓存（默认上限 192 MB，命中请求 27–42ms）；浏览器 `hls.js` 缓冲 60 秒（上限 120 秒/80MB），配合预取形成抗 CDN 抖动余量。
- **HLS 源（含伪装 `.png`/`.jpg` 分片）**：部分点播源把 MPEG-TS 分片伪装成图片扩展名并在 query 中带 `.m3u8`。服务端对 `.m3u8` 源直接以 `-extension_picky 0 -allowed_segment_extensions`（额外放行 png/jpg/jpeg/webp/gif 等）探测，其它地址在扩展名报错时自动重试；随后自行读取上游播放列表（master 选流优先 ≤1920×1080 最高码率，否则最低码率；支持相对地址与 AES-128-CBC 分片解密），携带会话上游请求头（`Referer/User-Agent/Cookie` 等）拉取分片。探测 `ffprobe` 时并行解析播放列表并预取起播位置所在虚拟分片覆盖的上游分片；分片下载先 Range 探测总长再 **8 路 256KB 并发 Range + keep-alive 连接池（最多 16 连接）**拼接（CDN 单连接限速约 130–400KB/s、整段 GET 很慢时显著提速），不支持 Range 则退回整段下载。`#EXT-X-MAP`（fMP4）、`#EXT-X-BYTERANGE` 或非 AES-128 加密会返回 502 并让播放器回退原始流。
- **VAAPI 优先**：容器映射 `/dev/dri` 且进程有 render 组权限时使用 `-hwaccel vaapi -hwaccel_output_format vaapi` → `scale_vaapi`（最大 1080p，4K 自动缩小）→ `h264_vaapi`，N100 实测 1080p HEVC 10bit 转 4 秒分片约 0.4–0.6 秒；硬解/硬编失败或设备不可用时该会话自动降级 CPU `libx264 veryfast + aac`（N100 约 2x 实时）。4K/60fps 或多会话建议 VAAPI。
- **回退**：直播、无法读取时长、ffmpeg/ffprobe 不可用、转码分片失败或关闭设置 `playback.serverTranscode` 时，浏览器播放器自动回退原始 `/api/stream` 签名流，由 hls.js / mpegts.js / 原生 `<video>` 解码；不会黑屏卡死。
- 设置页「播放器（浏览器本地解码）」卡片有「启用服务端按需转码」开关（默认开启，下次起播生效）与「启用外置 mpv 播放模式」开关（外置 App 始终直接拉原始流，不经过转码）。
- 转码会话与 `playToken` 绑定，`/api/transcode/<id>/<sig>/playlist.m3u8` 与 `seg-00000.ts` 均单独 HMAC 签名；停止/切集立即 410 并杀掉运行中的 ffmpeg、释放缓存。上游请求头由服务端经 `-headers/-user_agent` 注入（ffmpeg 子进程清空系统代理环境变量）。

### 外置 mpv 播放（Android 16 / iOS 18+）

- 手机浏览器（Android 16 + Chrome、iOS 18+ + Safari）可把**原始签名流地址**、弹幕 ASS 字幕与续播位置交给设备上的 **mpv-android**（`is.xyz.mpv`，intent 唤起，`i.position` 毫秒 + `S.title` 标题）或 **Outplayer**（`outplayer://x-callback-url/play` 唤起，关闭后自动回本页并回传播放进度）直接解码；外置 App 不经过服务端转码，支持 MKV/HEVC 10bit/HDR/ASS。
- 外置期间服务端按时钟持续推进并写入历史，流代理按 HLS 分片时间线/Range 字节比例跟踪实际播放位置（MP4/MKV 时长未知时自动探测 `moov/mvhd` 或 EBML `Info/Duration`），在外置 App 内拖动进度后返回会同步真实进度并回填总时长；外置播放模式开启时手机起播/切集自动外置，返回后停在待机覆盖层（继续外置/复制地址/临时浏览器播放本集/切集）。

### 运行

```bash
sha256sum -c picktv-webui-1.0.0-docker.tar.gz.sha256
docker load -i picktv-webui-1.0.0-docker.tar.gz
# 推荐用 Compose（已映射 /dev/dri 并加入 render 组；默认 GID 105）
cd ../..
docker compose up -d --no-build
```

或直接 `docker run`（`--group-add 105` 换成宿主机 `getent group render` 查到的 GID；没有 `/dev/dri` 时删除 `--device` 与 `--group-add`，自动 CPU 转码）：

```bash
docker run -d --name picktv-webui --restart unless-stopped \
  -p 8095:8095 \
  --device /dev/dri --group-add 105 \
  -v picktv-webui-data:/data \
  picktv-webui:1.0.0
```

启动后访问 `http://<宿主机 IP>:8095/`。默认环境变量：`PICKTV_WEBUI_PLAYBACK=browser`、`PICKTV_WEBUI_HOST=0.0.0.0`、`PICKTV_WEBUI_PORT=8095`、`PICKTV_WEBUI_DATA=/data`、`PICKTV_TRANSCODE_HWACCEL=auto`、`PICKTV_TRANSCODE_VAAPI_DEVICE=/dev/dri/renderD128`。更多调优变量（分片秒数、预取片数、缓存 MB、并发 ffmpeg 数、最大分辨率、码率、超时、空闲回收等）与安全说明见 [../../README.md](../../README.md) 的「服务端按需转码」与「外置 mpv 播放」章节。WebUI 无内置登录/TLS，只应暴露在可信局域网或带认证的 VPN/反向代理之后。

升级到本功能需要重建/加载本新归档（旧归档不含 `src/transcode.js`、`ffmpeg` 与 VAAPI 驱动）；已部署的 Compose 需包含 `devices: /dev/dri` 与 `group_add: 105`（或自定义 GID）。

- linux/arm64 或其他架构：请使用 `webui/Dockerfile` 在本机构建（构建阶段按目标架构下载并校验 Node 18；apt 会安装对应架构的 ffmpeg/VAAPI 驱动），不要加载本 amd64 归档。
- 预构建归档使用 Docker 基于当前源码构建并导出；升级代码后请重新构建镜像并导出（`docker save picktv-webui:1.0.0 | gzip -9 > picktv-webui-1.0.0-docker.tar.gz`）。
- 注意：Podman 保存本地镜像时通常会给标签加 `localhost/` 前缀；如果直接用 `DOCKER=podman ./build.sh` 生成的归档被 Docker 加载成 `localhost/picktv-webui:1.0.0`，执行 `docker tag localhost/picktv-webui:1.0.0 picktv-webui:1.0.0` 或使用本目录的预构建归档即可。

## 本地重建并导出

需要 Docker Engine / Buildx 或 Podman（`DOCKER=podman` 时会自动加 `--format docker` 以保留 `HEALTHCHECK`）；镜像构建会安装 `ffmpeg` 与 Intel VAAPI 驱动，首次构建需要能访问 apt 源：

```bash
./build.sh
# 可选：NODE_MIRROR=https://npmmirror.com/mirrors/node ./build.sh
# 可选：PLATFORM=linux/arm64 ./build.sh   # 需要可用的 buildx/QEMU
# 使用 Podman：DOCKER=podman ./build.sh
```

脚本会执行 `docker build`（上下文为 `webui/`），随后 `docker save | gzip -9` 并更新 `.sha256` 文件。

# transcode-server —— 局域网 AI 画质转码服务

在 Windows 本机上把播放地址变成一条 fMP4/HLS 流，交给手机播放。重活（Anime4K 着色器 + 硬件编码）
全在 Windows 端做，手机只做解码，因此**字幕和弹幕仍然由 Android 端渲染**。

`transcode-server` 只输出视频+音频，不碰字幕、不碰弹幕，也不知道播放器在看什么。它做三件事：

1. 用 ffmpeg 拉取原始流（支持传入请求头，用于需要 Referer/Cookie 的源）；
2. 可选地跑一遍 Anime4K（libplacebo + Vulkan），把画面锐化/修复到目标分辨率；
3. 用 HEVC 硬件编码输出 fMP4 分片 HLS，边转边播（点播，不做全片转码）。

## 构建

```powershell
cd transcode-server
$env:GOOS='windows'; $env:GOARCH='amd64'; $env:CGO_ENABLED='0'
go build -trimpath -ldflags '-s -w' -o transcode-server.exe .
```

只依赖 Go 标准库。运行时需要：

- `ffmpeg`（带 `libplacebo`、`hevc_nvenc`/`hevc_qsv`/`libx265`；scoop 的 `ffmpeg` 版本满足要求）；
- 想用 `anime4k-lite` / `sharp` 档位时需要 NVIDIA/Intel 驱动支持 Vulkan；
- Anime4K 的 `glsl` 着色器目录（见下方 `-shaders`）。

`transcode-tray/build.ps1` 会把本服务和托盘程序一起打包，并自动复制 Anime4K 着色器。

## 启动

```powershell
transcode-server.exe -addr :8099 `
  -ffmpeg C:\Users\me\scoop\shims\ffmpeg.exe `
  -shaders C:\...\mpv-Yaozhi\portable_config\shaders\Anime4K\glsl
```

一般不用手敲：直接用 `transcode-tray` 的托盘程序启动/停止。

### 参数

| 参数 | 默认值 | 说明 |
| --- | --- | --- |
| `-addr` | `:8099` | HTTP 监听地址 |
| `-ffmpeg` | `ffmpeg` | ffmpeg 可执行文件 |
| `-work` | `<临时目录>/picktv-transcode` | 工作目录，只放着色器 `.hook` 与 libplacebo 着色器缓存（分片不再落盘）；启动时会清掉旧版本遗留的会话目录 |
| `-mem-limit` | `2048` | 单个会话最多在内存中保留多少 MB 分片；`0` 表示不限 |
| `-shaders` | 自动探测 | Anime4K `glsl` 目录（`shaders/Anime4K/glsl`），也可用环境变量 `PICKTV_ANIME4K_SHADERS` |
| `-max-sessions` | `2` | 并发转码会话上限 |
| `-idle-timeout` | `90s` | 空闲多久后回收会话 |
| `-ready-timeout` | `25s` | 等待首个分片的时间 |
| `-vcodec` | `auto` | `auto` 依次探测 `hevc_nvenc` → `hevc_qsv` → `libx265` |
| `-vpreset` | 按编码器 | `p4`（NVENC）/`ultrafast`（x265） |
| `-vcrf` | `23` | 质量（CQ/CRF） |
| `-tenbit` | `false` | 输出 HEVC Main10（10bit） |

## 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/healthz` | `{status, sessions, encoder, probe}`，手机端和托盘都用它判断存活 |
| GET | `/v1/encoders` | 启动时探测到的编码器结果 |
| POST | `/v1/sessions` | 建会话，body：`{url, headers, profile, startSeconds}`，返回 `{id, playlist}` |
| GET | `/v1/sessions/{id}` | 会话状态（进度、是否有分片、ffmpeg 是否退出等） |
| DELETE | `/v1/sessions/{id}` | 结束会话 |
| POST | `/v1/shutdown` | 停止服务，**仅允许本机回环调用**（手机端会收到 403） |
| GET | `/hls/{id}/{file}` | 播放列表与分片 |

`headers` 是原始请求头文本（每行 `Key: Value`），透传给 ffmpeg 的 `-headers`，用来对付需要
Referer/Cookie 的源。返回的 `playlist` 用请求里的 `Host` 拼出来，所以手机请求什么地址，
拿到的就是同一个地址。

### 画质档位（`profile`）

手机端「设置 → 播放设置 → 画质档位」按同一顺序列出这些档位：

| profile | 内容 | 输出分辨率 | 需要 Vulkan |
| --- | --- | --- | --- |
| `off` | 只转码，不加滤镜 | 源分辨率 | 否 |
| `sharp` | libplacebo 去色带 + 轻微锐化 | 源分辨率 | 是 |
| `anime4k-lite` | Clamp_Highlights + Restore_CNN_Soft_S（默认） | 源分辨率 | 是 |
| `anime4k-restore` | Clamp_Highlights + Restore_CNN_M | 源分辨率 | 是 |
| `anime4k-strong` | Clamp_Highlights + Restore_CNN_VL | 源分辨率 | 是 |
| `anime4k-upscale` | Clamp_Highlights + Upscale_CNN_x2_M | **2 倍**（1080p→2160p） | 是 |

四档 Anime4K 依次变强：`lite` 只做轻度线条修复，`restore`/`strong` 逐级更锐（也更容易显得"过锐"），
`upscale` 是唯一真正改变分辨率的档位，**低分辨率源（720p 及以下）收益最大**，1080p 源放大到 2160p
只是让手机再缩回去，主要代价是编码与解码开销。

实测（RTX 4060 + 20 秒 1080p 素材，服务器默认参数下的 ffmpeg 墙钟时间）：`lite` 3.9s、
`restore` 4.0s、`strong` 7.9s、`upscale` 7.1s —— 都远快于实时，满足边转边播。

`anime4k-*` 用的是 Anime4K 官方 `glsl` 着色器，通过 libplacebo 的 `custom_shader_path`
以 mpv `.hook` 链的形式加载，**着色器文件不需要修改**。

### 内存与磁盘

**转码过程完全不写硬盘**：ffmpeg 输出的是管道里的 fragmented MP4（`-f mp4 -movflags +frag_keyframe+empty_moov+default_base_moof -`），服务端读这个管道、按关键帧边界切成 HLS 分片，全部放在内存里，播放列表（`index.m3u8`）也是每次请求时按当前分片现生成的。工作目录里只会出现少量固定文件：着色器 `.hook`（每档一份，约 20KB~150KB）与 libplacebo 着色器缓存。

- `-mem-limit`（默认 2048，即 2 GB）限制单个会话保留的分片总量。超出后**丢弃最旧的分片**、播放列表变成滑动窗口（`#EXT-X-MEDIA-SEQUENCE` 递增、去掉 `EVENT` 类型）。
- 滑动窗口不影响播放：客户端往前拖到窗口之外时，会按目标位置**重建一个会话**（见手机端的"真实时间轴"实现）；往窗口内拖则是普通 seek。
- 一集 49 分钟的 1080p 剧集约 0.9~1.2 GB，2 GB 上限足够；`-mem-limit 0` 表示不淘汰。
- 编码进程被放进一个 **kill-on-close 的 Windows Job Object**：服务端被强杀或崩溃时，ffmpeg 会一起结束，不会留下"卡在写空管道"的孤儿进程。

### 10bit 的限制

`-tenbit` 只和 `profile=off` 兼容：Vulkan 跑完滤镜后 `hwdownload` 无法把 10bit 帧交给
NVENC（会报 `Invalid output format p010le|yuv420p10le`）。因此开着 10bit 时请求
`sharp`/`anime4k-lite` 会直接返回 HTTP 400，而不是悄悄地降级。

## 手机端怎么用

Android 端在「设置 → 播放 → 从 Windows 端获取视频」里填写 `IP:端口`（例如 `192.168.0.4:8099`），
开启开关后播放时会：

- 把解析出来的播放地址 POST 给本服务，改为播放返回的 HLS 地址；
- 字幕、弹幕仍然本地渲染；
- 「仅转码（不做画质处理）」开关打开时，无论画质档位选了什么，发过来的都是 `profile=off`：
  主机只重新编码、不加滤镜（源分辨率、不需要 Vulkan，也是唯一兼容 `-tenbit` 的档位）；
  档位选择会保留，关掉开关后继续生效；
- 预加载与预缓存下一集在 GPU 档位下会跳过：主机会把处理过的画面送过来，直连预取没有意义；
- 打开「仅转码」后，播放到「预加载触发进度」时手机会让主机提前用 `profile=off` 转码下一集：
  这是一条独立会话（单独的 client id，与正在播放的会话并存，因此主机 `-max-sessions` 需要
  至少为默认的 2）；切到下一集时直接复用该会话，跳过重新建会话和等首个分片。预加载期间手机
  定期保活、最多保留 30 分钟，切集或退出播放时关闭；解析出的链接仍然缓存，主机取流失败回退
  直连时用得上；
- **一起看（watch party）在开启期间不可用**：本机拿到的是一条转码流，其他人直接拉原始地址，
  两边进度和清晰度对不上；
- 失败时自动回退到直连播放，不会因为 Windows 端没开就看不了。

首次使用如果手机连不上，多半是 Windows 防火墙拦了入站端口，用托盘菜单的
「添加防火墙规则…」加一条即可。

## 已验证的行为

在本机（Windows 10 19045 + RTX 4060 + 驱动 617.14，scoop ffmpeg 8.x）实测：

- 自动探测选中 `hevc_nvenc`；20 秒 1080p30 片段（Anime4K + NVENC）首个分片约 1.3 秒；
- Anime4K 确实生效：同一片段开/关档位的 `framemd5` 视频哈希不同、音频哈希相同；
- 输出流为 `hevc 1920x1080 yuv420p + aac`；
- `POST /v1/shutdown` 回环可用、来自局域网地址返回 403。

未验证的部分：多路并发会话的实际表现、长时间播放的稳定性，以及不同显卡/驱动的编码器表现。

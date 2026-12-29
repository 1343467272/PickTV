# watchparty-node —— 一起看 Node.js 服务端（适配本机 PeekPro）

把 PickTV 的「一起看」用 **Node.js** 重写，**零 npm 运行时依赖**，可独立运行，
也可按 C:\\Program Files\\PeekPro 的 **Node.js 项目管理**规范导入（`index.js` 导出 `start(config)/stop()`、
`catServerFactory`、`server_port.txt`、`Run on <port>`），并让**本机 PeekPro 作为同步播放设备**。

- HTTP API 与 Go 版 `watchparty-server` **逐路由兼容**（同一 JSON、同一 HS256 会话令牌、同一事件信封），PickTV 客户端可接入。
- 本地 PeekPro 驱动：房间播放状态 → PeekPro 的 `peekpro_external_bridge` 状态文件；轮询 `<state>.event.json` 与配套 Lua（`watchparty_party.lua`）上报 time-pos/pause/speed、消费 play/seek/speed 命令，进度双向同步。
- 自带 TV 友好 Web 界面（创建/加入房间、聊天、播控、选集、权限管理），浏览器或 PeekPro WebView 打开即用。
- 内置导入工具，写入 PeekPro 的 nodejs_config 布局并安装 Lua（Program Files 不可写时自动降级到用户目录）。

## 快速开始（独立运行）

```bash
node index.js serve
```

默认监听 `0.0.0.0:8090`，浏览器打开 `http://<本机IP>:8090`：

1. 填写昵称；
2. **创建房间**：填媒体 URL（支持多选集：每行 `名称|url`），勾选「同时在本机 PeekPro 播放」；
3. 其他设备（浏览器 / 手机）用 6 位房间码**加入**；
4. 房主/成员通过页面播放/暂停/±10s/变速，或由 PeekPro 端选集、暂停、拖进度——房间内全部同步。

> 本机 PeekPro 联动生效的前提：**PeekPro 正在运行，且已打开播放器播放过任意内容**（bridge 脚本只在活动 mpv 实例内轮询状态文件）。首次使用请先播放一次以启用桥接脚本。

## v2：软件内部导入 + 直接使用软件内部站点资源

按「在 PeekPro 软件内部直接导入 nodejs」的方式，本服务的另一个身份是 **CatVod/T4 蜘蛛站点**：

- 协议（已按本机内部运行时实测）：`POST /spider/watchparty/3/<action>`（`/spider/watchparty/<action>` 亦可），
  JSON body，CatVod JSON 响应；action = `init/home/homeVod/homeVideo/category/detail/search/play/support/test`。
- `GET/POST /config` 返回站点注册表 `{video:{sites:[{key:'nodejs_watchparty', name:'一起看', type:3, api:'/spider/watchparty/3'}]}}`，
  与 `/health`(`{ok:true,name:'watchparty-node'}`)、`/check` 对齐 PeekPro 的 NodeJsSpiderService 契约。
- 站点行为：home/category 列出**活动房间**（vod_id=房间码）；search 匹配房间码/标题；detail 触发本机驱动接入该房间；
  play 返回可播地址（URL 房间直连；siteKey/vodId 房间经**内部站点解析器**）。

**内部站点解析器（直接用软件内部的站点资源）**：

- 自动发现 PeekPro 受管的内部 CatVod 运行时（扫描 `data\cache\nodejs_config\*/server_port.txt` + `/health` 名称），
  或 `PEEKPRO_SPIDER_PORT` 显式指定（本机即 9988）。
- 站点映射：读取内部 `/config` 的 `video.sites[]`，按 `site.key`（如 nodejs_wogg / nodejs_erxiao）对应。
- 解析流程：`detail {id: vodId}` → 拆选集（$$/#/$）→ `play`（多形态参数电池，兼容不同站点脚本）→
  `{url, header}`（盘源站点返回内部代理地址 `http://127.0.0.1:<port>/spider/<key>/3/proxy/...`，直接可播）。
- 结果缓存（默认 5 分钟，`RESOLVER_CACHE_TTL_MS`）；失败带原因与 15s 退避重试；仅访问 127.0.0.1 内部端口。

> 已在真实内部站点验证：nodejs_erxiao 的影片解析出夸克盘源代理地址（pst 内置网盘凭据），
> 与 PeekPro 自身播放链路一致；URL 直连房间与内部站点解析两种模式并存（PickTV 语义：siteKey/vodId 各自按本设备配置解析）。

## 与 PeekPro 的适配原理

| 部件 | 说明 |
| --- | --- |
| bridge 状态文件 | 驱动把房间媒体写成 `{version,title,url,episodes[],currentIndex,httpHeaders,danmakuSource,danmakuEnabled}`，PeekPro 内置 `peekpro_external_bridge.lua` 每 0.25s 轮询并切换播放/选集菜单/请求头 |
| 事件文件 | `<state>.event.json` 的 `episodeSelected`/`playbackCompleted` 由驱动解析并回写房间 |
| `watchparty_party.lua` | 安装到 PeekPro 脚本目录；上报 `time-pos/pause/speed/duration/eof` 到 `party_status.json`，并消费 `party_cmd.json` 的 play/seek/speed（驱动每 250ms 轮询，2s 节流回传 SNAPSHOT、漂移>2s 触发 SEEK） |

**状态文件路径**：PeekPro 由 App 运行时决定（app.so 中为 `--script-opts-append=peekpro_external_bridge-state_file=<路径>`）。两种方式：
- 显式指定：`PEEKPRO_STATE_FILE=C:\...\state.json`；
- 自动发现：驱动扫描 `%APPDATA%\com.example\PeekPro`、`%LOCALAPPDATA%\com.example\PeekPro`、`C:\Program Files\PeekPro\data` 下最新含 bridge 字段/`.event.json` 的文件（在 PeekPro 播放过外部源后生效）。

## 导入 PeekPro 的 Node.js 项目管理

```bash
node import/import-to-peekpro.js                  # 演练（dry-run）
node import/import-to-peekpro.js --apply --public-url http://192.168.1.10:8090
node import/import-to-peekpro.js --apply --start  # 导入并用 PeekPro 自带 Node 启动
```

导入内容：

- 项目目录 `PEEKPRO_DIR\data\cache\nodejs_config\<hash>\`（index.js、src/、index.config.js、server_config.json、__wrapper.js、nodejs_cache_meta.json、server_port.txt 由 start 写入）；Program Files 无写权限时自动降级到 `%APPDATA%\com.example\PeekPro\nodejs_config_local\<hash>\`（需要写入受管目录时以管理员身份运行本工具；PeekPro 自带“本地脚本导入”后可用 `--sync-dir` 复用本工具）。
- Lua 与配置 → `portable_config\scripts\watchparty_party.lua` + `script-opts\watchparty_party.conf`（无写权限时降级到 `%APPDATA%\PeekPro\mpv\scripts` 用户配置目录）。

`__wrapper.js` 与 PeekPro 管理契约一致：定义 `globalThis.catServerFactory`（写入 `server_port.txt`、输出 `Run on <port>`）、加载 `index.config.js` + `server_config.json`、调用 `indexModule.start(config)`，SIGINT/SIGTERM 优雅停止。

## API（与 Go watchparty-server 兼容）

| 路由 | 说明 |
| --- | --- |
| `GET /healthz`、`GET /v1/time` | 健康/时间 |
| `POST /v1/rooms` | 创建房间（`createKey`+`nickname`+`deviceID`+`media`，可选 `peekproLocal`） |
| `POST /v1/rooms/{code}/join` | 加入房间 |
| `GET /v1/rooms/{code}` | 房间快照（会话） |
| `POST /v1/rooms/{code}/refresh|heartbeat|leave|playback|snapshot|chat|controller|controller/request|moderation` | 会话操作 |
| `PUT /v1/rooms/{code}/sources`；`PUT|DELETE /v1/rooms/{code}/controllers/{participantId}` | 共享源 / 播放控制授权 |
| `DELETE /v1/rooms/{code}` | 关闭房间（房主） |
| `GET /`、`GET /ws` | Web 界面 / WebSocket 事件通道 |

事件信封：`{version,type,roomId,mediaEpoch,sequence,serverTime,senderId,payload}`，类型 `PLAY/PAUSE/SEEK/SET_SPEED/LOAD/CHANGE_EPISODE/SNAPSHOT`、`CHAT`、`PARTICIPANTS`、`AUTHORITY`、`CONTROL_REQUEST`、`ROOM_CLOSED`、`SOURCE_BUNDLE`；实时通道使用内置 WebSocket，若配置 `LIVEKIT_*` 则同时向 LiveKit room（`topic=picktv.watchparty.v1`）发布并铸造语音令牌。

媒体模型：兼容 `siteKey/vodId`（PickTV 客户端解析）；新增 `url/title/httpHeaders/episodes[]/currentIndex` 支持 **URL 直连房间**（PeekPro 播放所需），创建时二选一必填。

## 配置（环境变量）

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `LISTEN_ADDR` | `0.0.0.0:8090` | 监听地址 |
| `PUBLIC_URL` | `http://<本机LAN IP>:端口` | 对外地址（房间分享/邀请用） |
| `CREATE_KEY` | `watchparty` | 创建房间密钥 |
| `SESSION_SECRET` | 自动生成并持久化 | 会话令牌密钥（≥32 字符） |
| `DATA_DIR` | `./data` | 数据目录（JSON 存储 + 密钥 + peekpro/ 状态） |
| `DATABASE_PATH` | `<DATA_DIR>/watchparty.json` | 存储文件 |
| `PEEKPRO_DIR` | `C:\Program Files\PeekPro` | PeekPro 安装目录 |
| `PEEKPRO_STATE_FILE` | 空（自动发现） | 桥接状态文件路径 |
| `PEEKPRO_SPIDER_PORT` | 0（自动发现） | 内部 CatVod 运行时端口（用于站点解析） |
| `SPIDER_SITE_KEY` / `SPIDER_TYPE` / `SPIDER_SITE_NAME` | watchparty / 3 / 一起看 | 本服务的蜘蛛站点注册 |
| `RESOLVER_CACHE_TTL_MS` | 300000 | 内部站点解析结果缓存时长 |
| `LIVEKIT_URL`/API_KEY/API_SECRET | 空 | 可选 LiveKit（语音+事件，PickTV 客户端兼容） |
| `DEBUG` | - | 详细日志 |

## 与 Go 版 watchparty-server 的差异

1. 事件通道：Go 用 LiveKit data channel；本实现默认用内置 WebSocket（信封结构不变），LiveKit 可选。
2. 持久化：Go 用 SQLite；本实现用 JSON 文件（原子写 + 备份），语义（sequence/mediaEpoch/控制器/回收）逐条对齐。
3. 新增：URL 直连房间、Web 界面、PeekPro 本地驱动、`peekproLocal` 建/加房选项。
4. 语音（WebRTC/LiveKit）为可选；未配置 LiveKit 时 `livekitUrl/livekitToken` 返回空串。

## 测试

```bash
npm test        # node --test --test-force-exit
```

28 项测试：令牌签验/篡改/过期、房间创建/加入/快照/播控权限、控制器转移、聊天校验、清理回收、WebSocket 信封广播、PeekPro 驱动（状态文件写出、进度回传、选集事件、播完事件）。

## 目录结构

```
watchparty-node/
  index.js            入口（start(config)/stop() + CLI serve）
  src/config.js       环境配置
  src/store.js        JSON 存储（对齐 Go store）
  src/tokens.js       HS256 JWT 会话令牌（对齐 Go session）
  src/http.js         REST API（对齐 Go server）
  src/ws.js           极简 WebSocket 服务端 + 房间事件总线
  src/livekit.js      可选 LiveKit（令牌 + twirp 数据广播）
  src/peekpro/        driver.js / party.lua / party.conf / discover.js
  src/web/            TV 友好 Web 界面
  import/             导入 PeekPro Node.js 项目管理的工具
  test/               node:test 测试
```
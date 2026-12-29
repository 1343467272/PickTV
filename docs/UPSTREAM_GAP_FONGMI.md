# 上游 FongMi/TV 对照与借鉴清单

> 对照日期：2026-11-23
> 本项目基线：`5.5.26`（versionCode 576，2026-06-22 从 FongMi TV 导入，最后一次提交 2026-10-07）
> 上游基线：`FongMi/TV` 分支 `fongmi`，`5.8.9`（2026-11-22 最后推送）
> 方法：拉取上游归档源码 + 300 条提交记录，按包/文件级别做差集，再逐项核对本地实现，避免推荐已存在的功能。

## 0. 结论摘要

差距不是「少几个功能」，而是两类：

1. **上游把播放链路重构成"数据源 → 控制器 → 引擎"三层**（`playback/vod`、`playback/live`、`player/engine`、`player/media`），顺带修掉一批状态机问题；
2. **上游爬虫运行时升级成可插拔模块**（`runtime/`、`catvod/runtime/*`、`catvod/net/Net*`），本地 `catvod` 仍停在旧 API 面（25 个类 vs 上游 53 个）。

本项目在另一条路上走得更远（一起看、本地 Node、转码主机、弹幕对齐、Windows 取流、离线下载、95 个单测），这些不要按上游形态回退。**建议只做"嫁接"，不做"换血"。**

优先级建议：

- **P0**：8 项小改动，几乎不碰架构，直接补能力/修体验（跳段解析、解码预热、DRM 预加载、同名外挂字幕、服务绑定、播放日志导出、TV seek 合并、D-pad 弹窗滚动）。
- **P1**：6 项中等改造（直播时移、播放控制器分层、应用内更新、会话级输出设置、Android Auto 搜索、网页遥控/爬虫管理）。
- **P2**：4 项架构级（mpv 第二引擎、runtime 模块化的"版本协商"部分、安全加固对齐、ABI 分包）。

## 1. 基线数据（实测）

| 项目 | 本项目 | 上游 5.8.9 |
| --- | --- | --- |
| app 主源码 java/kt | 689 个文件（含 leanback 94） | 536 个（主模块更薄，爬虫运行时时外置） |
| `com.fongmi.android.tv` 包内文件 | 395 | 332（154 个上游独有，217 个本项目独有） |
| `catvod` 模块 | 25 个类 | 53 个类 |
| 播放相关包 | `player/*` 平铺（62 个） | `playback/{vod,live}` + `player/{engine,media,mpv,effect,track}` |
| 单元测试 | 95 个（danmaku/player 逻辑为主） | 发布源内 0（测试在仓库外/CI） |
| 最大文件 | `mobile/VideoActivity` 2905 行 | `mobile/VideoActivity` 1976 行 + `playback/vod/VodPlaybackController` 798 行 |

上游独有的 154 个类，就是下面清单的原料。

## 2. P0：低风险、直接补能力

### 2.1 片头/片中/片尾跳段（`skips`）解析

- 上游：`bean/SkipSegment.java`、`gson/SkipAdapter.java`、`Result.skips`、`playback/vod/VodSkipPolicy.java`。支持 `opening`/`middle`/`ending`，`end` 为空表示"跳到片尾"，并对脏数据做容错（`SkipAdapter`）。
- 本地：`bean/Result.java` 里**没有 skips 字段**。即使爬虫按新协议返回跳段，本地也直接丢弃；本地现有的片头片尾是靠弹幕/历史推算的。
- 借鉴：照搬 3 个类 + 在 `PlayerManager` 的跳段判定里优先使用 `result.getSkipSegments()`，无则回落到现有推算。
- 风险：低。注意 `end == null` 的语义别写成 0。

### 2.2 下一集预加载时预热解码器

- 上游：`setting/PreloadSetting.shouldPrewarmDecoder()` + `ExoUtil.buildRenderersFactory(...).experimentalSetEnableMediaCodecVideoRendererPrewarming(...)`（提交 `f16d7eb6`）。
- 本地：`setting/PreloadSetting`、`NextEpisodePreloader` 均无预热概念，切集时仍要重新初始化解码器。
- 借鉴：只加开关 + 透传给 renderersFactory。属于"起播加速"方向，与本项目已有的 `Preconnect`/`StartupProbe` 是互补关系。
- 风险：低；个别机型预热会占额外解码实例，默认关、按机型灰度更稳。

### 2.3 DRM / 本地 ClearKey 的下一集预加载

- 上游：`23fbfdfc`（Allow DRM next-episode preloading）、`3808c58d`（Allow local ClearKey next-episode preloading）。
- 本地：`player/NextEpisodePreloader.java` 里没有 drm 分支，预加载路径对加密源基本是绕过的（`ExoPlayerEngine` 只处理当前集）。
- 借鉴：把 `PlaySpec` 的 drm 信息带进预加载，并区分"本地 ClearKey 可直接预加载"与"远端 DRM 只预取 manifest/密钥"。
- 风险：中低；要防止预加载持有 DRM 会话导致当前集切集失败。

### 2.4 本地视频自动发现同目录字幕

- 上游：`player/media/LocalSubtitleScanner.java`（57 行，纯逻辑：同目录 + 同名优先 + 扩展名过滤）。
- 本地：无同目录扫描（`getParentFile` 只出现在预加载缓存和种子解压里）。本地文件/离线播放要手动挂字幕。
- 借鉴：整体照搬，接到 `FileActivity`/离线播放的 `Subs` 装配处；配单测（本项目已有测试习惯）。
- 风险：极低。

### 2.5 播放服务绑定 ViewModel 化

- 上游：`service/PlaybackServiceConnection.java`（63 行）。`AndroidViewModel` 持有 binder，Activity 重建后立刻回灌缓存的 `onServiceConnected`，只在 `onCleared` 解绑。
- 本地：`ui/activity/PlaybackActivity#bindPlaybackService` 在活动生命周期里自绑自解，重建时靠"pending request"兜底（代码注释里已承认这个窗口）。
- 借鉴：照搬这个 63 行的连接器，替换 Activity 内的 bind/unbind。收益：旋转屏/分屏/深色切换时少一次竞态。
- 风险：低，但要确认本项目 `PlaybackActivity` 的 `NavigationCallback` 注入时机。

### 2.6 播放日志导出（排障刚需）

- 上游：`player/PlaybackLog.java`（234 行）+ `player/exo/ExoPlaybackLog.java` + `server/LogSession.java` + `server/process/Log.java`，配套 `a906c788`（导出为纯文本）、`9b534d53`（Markdown 报告）。
- 本地：只有 `player/StartupTrace.java`（起播打点），没有可导出的播放事件流。
- 借鉴：把"起播/切轨/错误/重试/缓冲"记成环形缓冲，导出 txt/md，并复用现有 `/action` 通道取走。
- 风险：低。注意脱敏（URL/header/cookie）。

### 2.7 TV 遥控 seek 合并与"缓冲前不显示 seek 预览"

- 上游：`7bf11575`（合并连击 seek、取消过期会话）、`51813cb6`（控件接管时取消待处理 key seek）、`d5a85ee1`（缓冲前隐藏预览）。
- 本地：`leanback/VideoActivity`（2042 行）里 seek 仍按 key 事件逐次下发。
- 借鉴：按键去抖 + 一个"目标位置 + 单飞任务"的 seek 会话；预览只在 `isBuffering` 为 false 时显示。
- 风险：低，但要在真遥控器上验证长按手感。

### 2.8 弹窗 D-pad 滚动与统一视觉

- 上游：`bda5e1d6`（shared dialog styling and D-pad scrolling）；本地弹窗基类 `BaseAlertDialog`/`BaseBottomSheetDialog`/`BaseSideSheetDialog` 已有，但滚动行为不统一。
- 借鉴：把"D-pad 自动滚动到焦点项"抽到基类，一次性修完全部弹窗。
- 风险：极低。

## 3. P1：中等改造，收益明显

### 3.1 直播时移（唯一"本地完全没有"的整块能力）

- 上游：`bean/Timeshift.java`（32 行，`{time}` 模板 URL + 窗口校验）、`player/TimeshiftPlayback.java`（203 行，用 `SimpleBasePlayer` 伪造时间轴做直播回看/拖动）、`93ba4b7d`/`43bf0b0f`（播放控件接入、请求跟踪简化）。
- 本地：`bean/Catchup.java`（回看节目单）有，但没有"暂停/回拖当前直播"的能力；`LiveActivity` 只有播放/切源。
- 借鉴：整块照搬 `Timeshift` + `TimeshiftPlayback`，接到 `PlayerManager` 的 `PlaySpec`。**这是投入产出比最高的一项功能型借鉴。**
- 风险：中。要处理"回到直播边缘"、"切台清空时移"、"时移 URL 过期"三种边界，上游 `isValid(now)` 已有雏形。

### 3.2 播放链路分层（借结构，不借实现）

- 上游形态：
  - `playback/vod/VodDataSource`（取详情/选集）、`VodPlaybackController`（决策：解析/回退/历史/预加载）、`VodPlaybackHost`（UI 回调）、`VodPreloader`（播放 15s 后触发下一集）、`VodFallbackPolicy`/`VodHistoryPolicy`；
  - `playback/live/*` 同构；
  - `player/media/MediaItemFactory` 统一造 `MediaItem`（subtitleConfigurations / drm / requestMetadata / artwork）。
- 本地：决策逻辑在 `PlaybackActivity`（1606 行）+ `PlayerManager`（814 行），`mobile/VideoActivity` 2905 行。
- 借鉴：不整体搬迁，先抽 3 个接口（`VodDataSource`、`VodPlaybackHost`、`VodPreloader` 的"播放时长门控"），把 `NextEpisodePreloader` 改成上游那种"真实播放 15 秒后才预加载"的可测试策略（`LongSupplier clock` 注入）。
- 风险：中。本项目在这些文件里塞了转码/弹幕/一起看逻辑，抽取时必须保留 hook。

### 3.3 会话级输出设置同步（不重建播放器）

- 上游：`player/exo/ExoPlayerSession` 用 `needsRebuild()` 区分"能热改"和"必须重建"：隧道、音频直通、DV policy、HDR、帧插值热改；解码器/渲染器变更才重建。
- 本地：`ExoUtil` 在 `buildPlayer` 时一次性读设置，改解码方式/隧道基本靠重建。
- 借鉴：`ExoPlayerEngine` 内加一个 session 对象，保存"当前生效值"，暴露 `applyOutputSetting()`；UI 层只在 `needsRebuild()` 时提示重启播放。
- 风险：中；要逐项确认 media3 1.11 的可变命令（`COMMAND_SET_*`）。

### 3.4 应用内更新

- 上游：`Updater.java`、`service/UpdateService.java`、`utils/UpdatePackage`/`ApkCache`/`Github`、`ui/dialog/ModuleDialog`、`model/ModuleViewModel`（提交 `5181b478`）。
- 本地：无应用自更新（只有 `node/LocalNodeUpdater` 更新本地 Node 项目），发版靠 Release 目录 + Telegram workflow。
- 借鉴：只需"检查 GitHub release → 按 ABI 选包 → 系统安装器安装 → 记录已提示版本"。对自建分发渠道比上商店更实用。
- 风险：中低；注意 `REQUEST_INSTALL_PACKAGES` 与 Android 14 的安装器限制。

### 3.5 Android Auto 搜索与播放

- 上游：`browse/BrowseSearch.java`、`browse/BrowsePlayback.java`（`805f7a07`）。
- 本地：只有 `BrowseTree`/`LiveBrowse`/`VodBrowse`，`PlaybackService` 已是 `MediaLibraryService`，底座齐了但缺"搜索"和"播放回调"。
- 借鉴：两个类各百来行，接通即可。
- 风险：低；需要有车机或 Auto 模拟器验证。

### 3.6 网页遥控 / 文件上传 / 爬虫在线测试

- 上游：`server/process/Remote.java`（键值注入、播放控制、截图、字幕上传）、`Upload`、`Log`、`SpiderTest` + `server/SpiderSource` + `ui/dialog/SpiderDialog`（764 行）+ `api/loader/SpiderLoader`/`SpiderTestSession`。
- 本地：`server/process/Action.java` 只有 `/action` 的 file/push/cast/sync/search/setting/refresh/control/danmaku，没有网页端界面与调试端点。
- 借鉴：优先级排序 —— ① 爬虫在线编辑/测试（对内容源维护者价值最高）② 播放日志拉取 ③ 完整遥控页面。
- 风险：中。本项目 `Server` 是 NanoHTTPD + 一起看服务端并行，注意端口与鉴权不要混。

## 4. P2：架构级，先评估再动

### 4.1 爬虫 API 兼容层缺口（最容易踩的坑）

本地 `catvod` 25 类 vs 上游 53 类，上游新增：

- `Runtime`、`runtime/{PythonRuntime, QuickJsRuntime, NodeRuntimeApi, ThunderRuntime, RuntimePlugin}`
- `net/{Net, NetRequest, NetOptions, NetCache, NetStore, NetExchange, NetMap, NetSocket, NetTrace, ProxyRedirectInterceptor, Download, CacheOptions}`
- `utils/{Dialog, Js, Archive, Crypto, Decoder, CallTimeout, Local, Task, RuntimeModule, PackageAbi}`
- `com.fongmi.quickjs.host.Host`

后果：按新协议编写的第三方爬虫在本地会出现 `ClassNotFoundException` 或行为降级（尤其 `Dialog` 交互、`Js` 求值、统一 `Net` 的超时/缓存语义）。

建议：**只补 API 壳**（`Dialog`、`Js`、`CallTimeout`、`Net` 别名转发到本项目现有 OkHttp 层），不引入 `runtime` 插件化。这样兼容性收益最大、改动面最小。

顺带可借：`ProxyRedirectInterceptor`（跨重定向选代理，`2d84dc63`）、`0a4e0f93`（host 为 null 时崩溃）、`ff40eddb`（原始二进制请求体）、`9faef693`（直播 m3u8 的 cookie 解析）——这几条都是"一看就懂、一改就稳"的类型。

### 4.2 mpv 第二引擎

- 上游：`player/mpv/*`（7 个类）+ `PlayerEngineFactory`：默认 mpv，遇到 CMG/SMB/不受支持的 DRM 自动回落 Exo；mpv 以独立模块安装，未安装时隐藏选项（`ef96a482`）。
- 本地：只有 Exo；自定义效果（`player/effect/video/*`）、libass（`cpp/third_party`）、Windows 取流都挂在 Exo 上。
- 判断：**不建议现在做**。收益是"硬解不支持的编码兜底 + gpu-next/Vulkan/帧插值"，成本是再维护一条播放链路，并且会与本项目的转码/取流/弹幕渲染打架。
- 可以先借的最小部分：`PlayerEngineFactory` 的 `requiresExo(spec)` 判定 + `PlayerEngine.Type` 枚举，为将来留口子。

### 4.3 安全与数据加固

上游在 2026-08 集中做了一轮：`5a905f87`（文件系统操作收敛）、`c33e010a`（本地文件服务器加固）、`2ae956ad`（本地文件导入校验）、`d930258e`（数据库备份拆分）、`4c7d02c1`（Crypto 统一）、`16d0960c`（存储权限请求）。

本地有 Node 文件服务、离线下载、加密设备迁移（`migration/` 9 个类），这些都是攻击面。建议按条核对：路径穿越、符号链接、zip 解压炸弹、备份文件权限。

### 4.4 ABI 分包与构建

- 上游：`app/build.gradle` 用 `splits { abi }` + `buildSrc/AbiApkPackaging`，一次构建出分 ABI 的包（`19ce8391`）；runtime 模块按 `-PtvRuntimeModule` 参数构建。
- 本地：`flavorDimensions ["mode","abi"]`，靠两个 flavor 出两份包，变体矩阵翻倍（mobile/leanback × arm64/armv7 × debug/release）。
- 借鉴：若构建时间已成痛点，改 `splits` 能砍掉一半变体；否则维持现状即可。

## 5. 不建议照搬

| 上游做法 | 为什么不建议 |
| --- | --- |
| 爬虫运行时时外置成可安装 APK（python/nodejs/quickjs/thunder/mpv） | 本项目已内置 Node/Chaquopy/QuickJS 且自建分发；动态加载代码在应用商店审核里有额外解释成本，且会破坏"装完即用"体验。只借"模块版本记录/已提示版本"（`56bf1b3b`）的思路。 |
| 播放层整体迁到 `playback/` 包 | 本地在这些链路上叠加了转码、一起看、弹幕、Windows 取流；整体搬迁等于重写。按 3.2 增量抽接口。 |
| 全量替换为 media3 官方 libass + mpv | 本地 `cpp/third_party`（freetype/fribidi/harfbuzz/libass）+ `AssSubtitleRenderer` 已深度定制（双字幕、piliplus 对齐），替换收益不抵风险。 |
| `website/`（Next.js 文档站） | 上游用它承载遥控页面和配置文档；本项目文档在 `docs/*.md`，维护成本更低。若做网页遥控，只做单页静态资源即可。 |

## 6. 建议落地顺序

**第一批（不动架构，先赚体验）**
`skips` 解析 → 同名外挂字幕 → 解码预热 → DRM 预加载 → 播放日志导出 → 服务绑定 ViewModel 化 → TV seek 合并 → 弹窗 D-pad 滚动。

**第二批（功能补齐）**
直播时移 → Android Auto 搜索/播放 → 应用内更新 → 会话级输出设置 → 爬虫 API 壳（Dialog/Js/CallTimeout/Net 转发）+ 重定向代理修复。

**第三批（架构，视排期）**
`playback` 接口分层 → 爬虫在线编辑/测试 → 安全加固对齐 → ABI 分包 → （可选）mpv 引擎预留。

## 7. 验证方式

- 每个搬运的纯逻辑类都配 JVM 单测（本项目已有 95 个测试的惯例，`FormatRetryPolicy` 就是好例子）：`SkipSegment` 容错、`LocalSubtitleScanner` 同名优先、`VodPreloader` 的 15s 门控、`Timeshift.isValid`。
- 播放相关改动至少跑三类片源：普通 m3u8、HLS 伪装成 mp4（触发 `FormatRetryPolicy`）、DRM/ClearKey。
- TV 侧改动要在真遥控器上验证连击 seek、长按、弹窗滚动。
- 时移要验证：暂停后恢复、拖回直播边缘、切台、URL 过期。

## 8. 上游提交索引（按主题）

| 主题 | 提交 |
| --- | --- |
| 播放服务绑定/状态恢复 | `4cf3a25b` `a21a8a6d` `8647d17d` `65b3a417` |
| 下一集预加载 | `87c462e5` `c2e3ca0e` `23fbfdfc` `3808c58d` `f16d7eb6` |
| 输出/解码设置 | `f6f99cf5` `44d2b64e` `56fad471` `14885254` `6519623c` `88612c07` |
| 字幕 | `e7e7dd06` `2645429f` `66471762` `9ebac08e` |
| 直播 | `43bf0b0f` `939747b3` `86ae0983` `f98a376c` `9faef693` |
| 弹窗/焦点/遥控 | `bda5e1d6` `7bf11575` `51813cb6` `d5a85ee1` `aa30eb04` |
| 爬虫 API | `970862c6` `8c296c0d` `c956dbc9` `8de89a10` `2120cd82` `8b499e09` |
| 分发/模块 | `5181b478` `d73a3f44` `23639b7e` `56bf1b3b` `19ce8391` |
| 安全/数据 | `5a905f87` `c33e010a` `2ae956ad` `d930258e` `4c7d02c1` |
| 网络健壮性 | `2d84dc63` `0a4e0f93` `ff40eddb` `c44309d7` `53250872` |

## 9. 落地记录（2026-11-23）

已按 P0/P1 实施，全部改动通过 `assembleMobileArm64_v8aDebug` / `assembleLeanbackArm64_v8aDebug` 与 585 个单元测试。

### P0

| 项 | 落地内容 | 主要文件 |
| --- | --- | --- |
| 跳段协议 | 新增 `skips` 解析（对象数组 / keyed map / 数字字符串，容错丢弃非法项）；`Result` → `PlaySpec` → `PlayerManager` 全链路；进入片段起点 3s 内触发一次，手动拖进片段中段不打断；`PlayerSetting.isSkipSegmentsEnabled()` 默认开 | `bean/SkipSegment.java`、`gson/SkipAdapter.java`、`player/SkipPolicy.java`、`bean/Result.java`、`player/engine/PlaySpec.java`、`player/PlayerManager.java`、两端 `VideoActivity.onTimeChanged` |
| 解码器预热 | `PreloadSetting.isDecoderPrewarmingEnabled()` + 预加载渲染器工厂透传 `experimentalSetEnableMediaCodecVideoRendererPrewarming`（仅预加载会话生效，正常播放不预热） | `setting/PreloadSetting.java`、`player/exo/ExoUtil.java`、`player/subtitle/AssRenderersFactory.java` |
| DRM 预加载 | 核对结论：移动端 `startNextPreload` 已携带 drm 配置并注明 ClearKey 由 `LocalClearKey` 本地应答，无需再加分支。**TV 端完全没有无缝预加载管线**（只有 `NextEpisodePreloader` 解析 + `MediaPrecache` 落盘），属于独立功能，未在本次改动中移植。 | `mobile/VideoActivity.startNextPreload` |
| 同目录字幕 | `LocalSubtitleScanner`：同目录扫描、同名/语言后缀优先、按名称排序；接入直链播放与离线播放结果 | `player/subtitle/LocalSubtitleScanner.java`、`api/SiteApi.java`、`offline/OfflinePlayback.java`、`utils/SubtitleArchive.java` |
| 服务绑定 | `PlaybackServiceConnection`：绑定幂等、binder 缓存后同步回灌、单一解绑点，避免重复注册 PlayerCallback；活动生命周期（重建即重绑/释放会话）保持原设计不变 | `service/PlaybackServiceConnection.java`、`ui/activity/PlaybackActivity.java` |
| 播放日志 | `PlaybackLog` 环形缓冲（400 行，URL 去参数/去 userinfo），记录会话、媒体、状态、首帧、切轨、seek、预加载、解码切换、错误；致命错误自动落盘；新增 `/log` 端点 | `player/PlaybackLog.java`、`server/process/Log.java`、`server/Nano.java`、`player/PlayerManager.java` |
| TV seek | 遥控器快进/快退键改为累积 + 350ms 落定后单次 seek（此前每次按键重复都下发一次）；触屏/长按累积逻辑沿用 `CustomKeyDownVod` | `leanback/VideoActivity.java` |
| 弹窗滚动 | `FocusReveal`：焦点变化时把焦点项滚入可视区，仅对 `ScrollView`/`NestedScrollView` 生效，列表自身滚动不重复触发 | `ui/custom/FocusReveal.java`、`ui/dialog/BaseBottomSheetDialog.java`、`ui/dialog/BaseSideSheetDialog.java` |

### P1

| 项 | 落地内容 | 主要文件 |
| --- | --- | --- |
| 直播时移 | `Timeshift`（`{time}` 模板、window/start 校验、epoch 秒填充、窗口夹取）+ `TimeshiftPlayback`（回退 N 毫秒即按墙钟重新取流，记录段起点、延迟计算）；后退手势在直播下不再是无操作，而是按源提供的窗口重开流 | `bean/Timeshift.java`、`player/TimeshiftPlayback.java`、`bean/Result.java`、`player/PlayerManager.java`、`PlaybackActivity.seekTo` |
| 预加载策略 | 核对结论：`PreloadPlayedTime` + `PreloadPolicy` 已存在且带单测（真实播放时长门控、`LongSupplier` 注入），本次未重写 | `player/PreloadPlayedTime.java`、`setting/PreloadPolicy.java` |
| 应用内更新 | `Updater`：GitHub release 检查、语义化版本比较、按 ABI 选包、下载到 cache、系统安装器安装、未知来源权限引导；两端设置页「版本」行点击触发 | `utils/Updater.java`、mobile `SettingFragment`、leanback `SettingActivity`、三套 `strings.xml` |
| 输出设置 | `ExoPlayerEngine.applyOutputSettings()`（隧道/AAC 走 TrackSelector 热更新）+ `needsRebuildForOutputSettings()`（隧道/直通/DV 快照对比）；进入播放页时应用 | `player/engine/ExoPlayerEngine.java`、`player/engine/PlayerEngine.java`、`player/PlayerManager.java`、`player/subtitle/DualTextTrackSelector.java` |
| Android Auto | 核对结论：`BrowseTree.search` + `VodBrowse` 跨站搜索 + `PlaybackService.onSearch/onGetChildren/onAddMediaItems` 已完整，无需新增 | — |
| 爬虫 API 兼容层 | **未实施**：上游 `Dialog`/`Js` 依赖 `com.github.catvod.Runtime` 运行时代理，单独移植会得到一个空壳；`Net` 是 1246 行的统一网络层，与本地 `OkHttp` 语义不同，直接别名转发会造成行为差异。属"要么整层替换、要么不做"，本次选择不做，避免引入假兼容。 | — |

### 修正此前报告的两处误判

- 「Android Auto 缺搜索/播放」：实际已有（`BrowseTree.search` + `PlaybackService.onSearch`），只是没有拆成 `BrowseSearch`/`BrowsePlayback` 两个类。
- 「`NextEpisodePreloader` 缺 drm 分支」：解析阶段本就不需要 drm 分支；真正承载 drm 的是移动端 `startNextPreload` 的 `PlaySpec.from(cached…)`，它已携带 drm 配置。

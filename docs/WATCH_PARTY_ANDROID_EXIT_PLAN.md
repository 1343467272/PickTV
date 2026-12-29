# Android「一起看」退出播放器 / 后台播放逻辑优化

## 当前行为（最新，覆盖下文旧设计）

- **退出播放器 = 进入画中画**：Android 手机端（VOD/直播）从播放器退出时，`PlaybackActivity.finish()` 先调用 `enterPictureInPictureOnExit()`；mobile 的 `VideoActivity`/`LiveActivity` 重写该方法，用 `PiP.enter(...)`（受「后台播放=画中画」设置约束）把播放移入画中画并返回 true。因此退出全屏播放器**不弹框、不离开房间，房间播放状态保持不变**。
- **回退**：仅当画中画不可用（电视端 `leanback` 无 PiP，或用户把后台播放设为非画中画）时，才回退为「房主发布待播放状态（PAUSE）」；成员只关闭界面、不做任何房间操作。
- **已删除**：成员退出确认弹窗、确认后自动离开房间的逻辑（`WatchPartyExitPolicy` 及其单测）、`party_exit_title`/`party_exit_message` 文案、`showPartyExitDialog`。
- 因此下文「目标与验收标准」中关于**成员退出弹窗并离开房间**的部分已作废，以本节为准；房主在无画中画时仍进入「待播放状态」。

## 目标与验收标准

只改 **Android 客户端**（`app/`，mobile + leanback 两个 mode flavor 共用改动），服务端 / 协议 / 桌面 Flutter / WinUI 均不动。

1. **成员退出播放器**：在播放器界面返回时先弹确认框；确认后离开房间，取消则留在播放器。软件回到桌面并自动进入画中画（悬浮窗）后台播放时，不弹框、不离开房间。
2. **房主退出播放器**：不结束房间；房间进入「无播放状态」（`playing=false`）；房主仍留在房间，之后播放点播时房间重新进入播放状态。画中画后台播放时既不离开房间也不进入无播放状态。

验收（双端人工 + 单测）：

- 成员返回 → 弹框；取消 → 仍在播放器且仍在房间；确认 → 房间成员列表移除该成员。
- 房主返回 → 不弹框、不结束房间；成员端播放暂停，房间 `playing=false`；房主播放同一/另一部点播后，成员端恢复同步播放。
- 两端口按 Home 且「后台播放=画中画」时 → 悬浮窗继续播放，房间状态完全不变。

## 现状（已核对代码）

- 共用基类 `app/src/main/java/com/fongmi/android/tv/ui/activity/PlaybackActivity.java`（mobile/leanback 的 VideoActivity/LiveActivity 都继承它），由 `BaseActivity.onBackInvoked()` → `finish()` / 通知栏停止 `NavigationCallback.onStop()` → `finish()` / PiP `closePiP()` → `finish()` 等多条路径触发退出。
- 当前退出播放器**不会**离开或暂停房间：`PlaybackActivity.onDestroy()` 只 `removeListener`，`WatchPartyManager` 是进程级单例，房间继续以 `playing=true` 保持（房主退出后成员端会一直停在“播放中”但无人推进）。
- 画中画由 mobile flavor 的 `onUserLeaveHint()` → `PiP.enter(...)`（受 `PlayerSetting.isBackgroundPiP()` 控制），进入 PiP **不会** finish Activity；`PlaybackActivity` 已有 `isInPictureInPictureMode()` 使用先例，minSdk=24 可直接调用。
- 手机/电视均已接入一起看：`VideoActivity` 拥有一起看入口与 `getWatchPartyMedia()`；`LiveActivity` 不提供房间媒体（基类默认返回 `null`）。
- 房主/控制器发布状态走 `PlaybackActivity.publishPartyState(type, snapshot)` → `WatchPartyManager.sendPlayback`；服务端只对 `LOAD`/`CHANGE_EPISODE` 接受新媒体，其余命令沿用房间旧媒体。
- 仓库既有「纯策略类 + JUnit」惯例：`watchparty/WatchPartyChatPopupPolicy.java` + `app/src/test/.../WatchPartyChatPopupPolicyTest.java`。

## 设计决策

- **触发点统一在 `PlaybackActivity.finish()`**：覆盖返回、通知栏停止、PiP 收起等所有退出路径，避免在 mobile/leanback × Video/Live 四处重复。用 `isInPictureInPictureMode()` 作为「后台悬浮窗播放」例外，用 `partyExitConfirmed`/`partyExitPromptActive` 防重入。
- **「无播放状态」= 现有协议的不播放态**：仅发布一条可靠 `PAUSE`（`playing=false`），不新增命令类型、不改服务端。协议既有语义下会启动 30 分钟 `playback_idle` 计时，此后仍可能被服务端自动关闭（沿用现状）。
- **房主退出后仍留在房间**：不调用 `closeRoom()/leave()`，因此 `WatchPartyManager` 心跳、LiveKit、房主身份保留，之后本地开播即可让房间恢复播放。
- **只有「参与房间媒体的播放器」才做退出处理**：以 `getWatchPartyMedia() != null` 为准，`LiveActivity` 等自动豁免。
- **房主重新开播且媒体变化时补发 `LOAD`**：否则服务端会忽略 `PLAY` 携带的新媒体，房间会停在旧片源。以「本地媒体与房间媒体 `sameEpisode` 不一致」为唯一条件，成员跟随房间时两者一致，不会回环。

## 实现改动（按子系统）

### 0) 落盘方案文档

新增 `docs/WATCH_PARTY_ANDROID_EXIT_PLAN.md`（本文件）。

### 1) 纯策略 + 单测（新增，可 JVM 测试）

`app/src/main/java/com/fongmi/android/tv/watchparty/WatchPartyExitPolicy.java`：`decide(joined, participates, host, pictureInPicture)` → `NONE` / `CONFIRM_LEAVE` / `PUBLISH_IDLE`。

`app/src/main/java/com/fongmi/android/tv/watchparty/WatchPartyPublishPolicy.java`：`effectiveType(type, snapshot, local, room)`，房间无媒体或与本地 `sameEpisode` 不一致时把可靠命令升级为 `LOAD`。

测试：`app/src/test/java/com/fongmi/android/tv/watchparty/WatchPartyExitPolicyTest.java`、`WatchPartyPublishPolicyTest.java`。

### 2) `PlaybackActivity` 退出拦截

新增字段 `partyExitPromptActive`、`partyExitConfirmed`；重写 `finish()`，调用 `handlePartyExitBeforeFinish()`：

- `NONE`：直接 `super.finish()`。
- `PUBLISH_IDLE`（房主）：`publishPartyIdleState()` 后退出，房间保留为待播。
- `CONFIRM_LEAVE`（成员）：弹 `party_exit_title`/`party_exit_message`；取消复位；确认 `leave()` 后退出。

### 3) 房主待播状态发布

`publishPartyIdleState()` 捕获当前 `captureWatchPartyState()`、把 `playing` 置 `false`、更新 `updatedAt`，发布可靠 `PAUSE`。

### 4) 房主重新开播时同步媒体

`publishPartyState` 调用 `WatchPartyPublishPolicy.effectiveType(...)`，媒体不一致时把 `PLAY`/`SEEK` 等升级为 `LOAD`；周期性 `SNAPSHOT` 不受影响。

### 5) 文案资源

- `app/src/main/res/values/strings.xml`：`party_exit_title`、`party_exit_message`。
- `app/src/main/res/values-zh-rCN/strings.xml`：中文文案。

### 6) 文档

`docs/WATCH_PARTY_PROTOCOL.md` 生命周期小节补充客户端退出/画中画行为。

### 7) 修复：房主退出后切换影视剧被房间旧媒体拉回

共有两条路径会把当前同步设备拉回房间旧片源，均已按「跟随者采用房间媒体、当前同步设备是媒体权威」的原则修复：

1. `PlaybackActivity.applyPartyState` 原先对所有客户端（含当前同步设备）在媒体不一致时都会调用 `onWatchPartyMediaChanged`。现按 `WatchPartyPublishPolicy.shouldAdoptRoomMedia(isActiveController, local, room)` 判定：只有跟随者采用房间媒体；当前同步设备收到回显的旧房间状态时不切换媒体。
2. 两个 `VideoActivity.seedPartyMediaTarget()` 原先无条件把房间旧媒体塞进 `partyMediaResolver`，随后 `setDetail` 里的 `applyPendingPartyMedia(true)` 会把刚打开的新剧切回旧剧。现在仅在 `party.isJoined() && !party.isActiveController()` 时播种，当前同步设备不播种。

修复后，房主打开新剧时本机不再被拉回，并由 `onPlayWhenReadyChanged` 发布带新媒体的 `LOAD`（或换集 `CHANGE_EPISODE`），房间与成员随之前往新剧。

### 8) 无播放状态（房间 idle）在成员端黑屏清空

协议在 `PlaybackState` 增加可选布尔 `idle`（Go `internal/model/model.go`、Node `src/model.js`、Android `WatchPartyModels`）。房主退出播放器（含关闭画中画小窗）时发布 `PAUSE` 且 `idle=true`；成员端收到 `idle=true` 后停止播放器（黑屏）、清空名称/线路/剧集详情并显示「等待房主切换视频…」，收到下一次带媒体的 `LOAD`（`idle=false`）后恢复加载。服务端需重新部署（Go 已构建 `picktv-watchparty-server-linux-amd64`）。

## 数据流 / 接口 / Schema 影响

- 无服务端、无协议、无 DTO/数据库变更；复用现有 `PAUSE` / `LOAD` 与 `playback_idle` 机制。
- 仅新增两个纯策略类、两个 JUnit 测试、两条字符串资源、一份方案文档；`PlaybackActivity` 新增私有方法与两个布尔字段。
- 无反射、无新增依赖，R8/ProGuard 规则无需改动。

## 边界情况与失败模式

- **进入 PiP 不触发 finish**：按 Home 只走 `onUserLeaveHint()`→PiP，房间状态自然不变；`isInPictureInPictureMode()` 守卫兜住「PiP 期间服务换绑 → `closePiP()` → `finish()`」这种非用户退出场景。
- **PiP 被用户划掉 / 点 X**：系统销毁路径不保证调用 `finish()`。`PlaybackActivity` 现在用 `onPictureInPictureModeChanged(false)` 置位 + `onStop` 消费的标记来判定：展开小窗会紧跟 `onResume`（清除标记），关闭小窗后 `onStop` 会发现标记并主动 `finish()`（`pipExitPending` 防止再次进入 PiP），因此关闭小窗一定走退出逻辑并暂停播放，不会再出现「小窗已关但音频仍在播放」。移动端进入 PiP 时还会重新下发播放暂停/下一集远程按钮，避免播放早于控制器连接时丢按钮。例外：画中画里的「仅音频」按钮会 `moveTaskToBack` 并置 `audioOnly`，该路径不 `finish()`，保持后台音频播放与房间状态不变。
- **后台播放未开画中画**：按 Home 只 `onStop`，不 finish，行为不变。
- **房主切换片源/选集**：`VideoActivity.start(...)` 因 `singleTop` 走 `onNewIntent`，不会产生误弹框；同片源换集仍走既有 `CHANGE_EPISODE`。
- **多次快速返回**：`partyExitPromptActive` 防止重复弹框；`partyExitConfirmed` 防止确认后重入。
- **配置变化**：`isChangingConfigurations()` 守卫。
- **`LiveActivity` 等无房间媒体**：`getWatchPartyMedia()==null` → `NONE`。
- **`PAUSE` 发送失败 / 离线**：沿用 `WatchPartyManager.sendPlayback` 失败刷新逻辑，不阻塞退出。
- **房主退出后长时间不播**：服务端仍按 30 分钟 `playback_idle` 回收（现有设计）。

## 测试与验证

- 单测：`./gradlew :app:testMobileArm64_v8aDebugUnitTest :app:testLeanbackArm64_v8aDebugUnitTest`。
- 构建：`./gradlew :app:assembleMobileArm64_v8aDebug :app:assembleLeanbackArm64_v8aDebug`。
- 双机手测：成员返回弹框/取消/确认；房主返回不结束房间且成员端暂停；房主退出后再开播（同片源 & 异片源）房间恢复播放；双方按 Home 进画中画后房间完全不变；电视端返回行为一致。

## 假设 / 显式不做

- 「无播放状态」按现有 `playing=false` 语义实现，不新增 `STOP/IDLE` 协议类型。
- 房主退出后保留在房间（不 `leave`、不 `closeRoom`）；成员退出即离开房间。
- 只给成员加确认弹框；房主按需求不加弹框。
- 仅处理「退出播放器界面」；单纯 App 后台（未开画中画）行为不变。
- 桌面 Flutter（`desktop/`）与 WinUI 客户端本次不改。

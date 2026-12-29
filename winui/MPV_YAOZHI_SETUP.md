# mpv-Yaozhi 已内置（安装本项目无需另装 mpv）

> 本文是 mpv 集成的**唯一权威说明**。
> 更早的 `MPV_INSTALL.md`（手动安装 libmpv/mpv-2.dll）与 `download-mpv-yaozhi.ps1`（下载 libmpv）已删除，
> 文末列出的 `MPV_*` 报告属于历史文档。

## 1. 结论

- mpv-Yaozhi 完整发行版已内置在 **`winui/third_party/mpv-Yaozhi/`**（≈787 MB）。
- `dotnet build` 与 `dotnet publish` 都会自动把 mpv 复制到输出目录 / 发布目录。
- **安装或使用本项目不需要另外安装 mpv-Yaozhi**，发布包自带播放器。
- 播放走**进程模式**（`mpv.exe` + 命名管道 IPC，`MpvProcessPlayer`）。mpv-Yaozhi 不提供 `mpv-2.dll`，
  因此不再需要 libmpv。

## 2. 内置内容

```
winui/third_party/mpv-Yaozhi/
├── mpv.exe                     # 播放器本体（约 129 MB，进程模式）
├── mpv.com / mpv-Atmos.exe     # 控制台入口 / 空间音频入口
├── lua51.dll / luajit.exe      # Lua 运行时（脚本依赖）
├── alass.exe / umpv.exe / umpv.conf
├── jre/                        # 内嵌 JRE（Blu-ray 菜单 disc-menu.lua 需要，约 144 MB）
├── libbluray-j2se-1.5.1.jar / libbluray-awt-j2se-1.5.1.jar
├── lua/ mime/ socket/          # mpv 的子目录依赖
├── mpv/fonts.conf
└── portable_config/            # uosc + uosc_danmaku + 全部 Yaozhi 脚本与配置
```

**不内置**（运行态，构建时也被排除，避免覆盖用户数据）：
`portable_config/cache`（含约 110 MB 的 `atmos-components` 下载缓存）、
`portable_config/files`、`portable_config/screenshots`、`*.log`、`*.jsonl`。

运行时状态统一落在 **`%LOCALAPPDATA%\PickTV\mpv`**（watch_later / 弹幕历史 / 最近播放 / 着色器缓存 / 截图），
不会写进内置目录，也不会被构建删除。

## 3. 构建与发布

```powershell
# 构建（自动集成 mpv 到 bin 目录）
cd winui
dotnet build PickTV.WinUI\PickTV.WinUI.csproj -c Debug -p:Platform=x64

# 发布（发布目录同样自带 mpv）
dotnet publish PickTV.WinUI\PickTV.WinUI.csproj -c Release -p:Platform=x64
```

构建日志应出现：

```
正在集成 mpv-Yaozhi 到 ...\net8.0-windows10.0.19041.0\...
  源目录  : ...\winui\third_party\mpv-Yaozhi  [内置]
  输出目录: ...\net8.0-windows10.0.19041.0
✅ mpv-Yaozhi 集成完成!
```

源目录解析顺序：`-p:MpvSourcePath` > `$env:PICKTV_MPV_SOURCE` > **内置目录** > `%USERPROFILE%\Downloads\Compressed\mpv-Yaozhi`（开发机兜底）。
**找不到 mpv 时构建会直接失败**（不会产出没有播放器的半成品）。

## 4. 升级 / 重建内置副本

只在“升级 mpv-Yaozhi 版本”或“从 git 克隆后缺少内置目录”时才需要执行：

1. 从 https://github.com/Yaozhil/mpv-Yaozhi/releases/latest 下载完整包；
2. 解压到 `%USERPROFILE%\Downloads\Compressed\mpv-Yaozhi`（或任意目录）；
3. 运行：

```powershell
cd winui
.\vendor-mpv-yaozhi.ps1                                   # 用默认源
.\vendor-mpv-yaozhi.ps1 -Source "D:\mpv-Yaozhi"           # 指定源目录
.\vendor-mpv-yaozhi.ps1 -Dest  "C:\src\PickTV\winui\third_party\mpv-Yaozhi"
```

脚本用 `robocopy /MIR` 镜像，自动排除运行态目录与日志。

## 4.1 应用内版本管理（升级 / 降级）

入口：**设置 → MPV 播放器 → 版本管理…**（对话框）。

- 版本列表来自 GitHub Releases（`Yaozhil/mpv-Yaozhi`），只列出带 `.7z` 主发行包的版本，
  自动排除「超分补帧完整依赖包（VisionPack）」。
- **内置版本**随应用分发；其它版本下载到 `%LOCALAPPDATA%\PickTV\mpv\versions\<版本号>\`，
  不写应用目录，升级不需要管理员权限，也不会被应用更新覆盖。
- 点「下载并安装」会下载发行包 → 解压 → 安装到版本目录，并**自动切换到该版本**；
  列表里的「可升级 / 可降级」标签相对当前使用的版本显示。
- 切换会写入 `Player.MpvPath` 并立即刷新 `MpvPlayerFactory`，**下一次播放生效**
  （正在播放的进程不重启）。
- 「删除」用于清理已安装但未使用的版本（每个版本约 300MB+）。
  正在使用或内置的版本不可删除，需先切换。
- 断点续播 / 弹幕历史 / 着色器缓存等运行态始终在 `%LOCALAPPDATA%\PickTV\mpv`，
  切换版本不会丢失。
- 访问 GitHub 时会自动在**「设置里的代理 → 系统代理 → 探测到的本地代理 → 直连」**之间依次尝试，
  选用第一个真正成功的通道，并在对话框里显示实际使用的通道。
  这样系统代理被 GitHub 限流（HTTP 403）时会自动改走直连；受限网络里直连不通时也会自动用上本地代理
  （Clash/mihomo 7890、Clash Verge 7897、v2rayN 10809/10808、常见 SOCKS 1080 等）。
- 在线版本列表有 10 分钟内存缓存；点「刷新列表」会强制重新获取。
- 发行包是 `.7z`，运行时用 `SharpCompress`（`PickTV.Player` 的 NuGet 依赖）解压，
  并跳过 `portable_config/files|cache|screenshots` 等运行态目录。

> 内置版本的版本号来自构建时复制的 `mpv-Yaozhi 更新日志.txt`（`integrate-mpv.ps1` 会把它一并拷到输出目录）；
> 缺日志时退回读取 `mpv.exe --version`。

## 5. 体积裁剪（可选）

`integrate-mpv.ps1` 支持两个开关（默认都不裁，保持 Yaozhi 完整功能）：

- `-SkipBluray`：不复制 `jre/` 与 `libbluray*.jar`（省约 144 MB，Blu-ray 菜单不可用，不影响流媒体）；
- `-SkipAtmos`：不复制 `mpv-Atmos.exe`。

需要在每次构建都生效时，把开关加到 `PickTV.WinUI.csproj` 的 `CopyMpvFiles` 命令末尾。

## 6. 界面：mpv-Yaozhi 原生 UI

播放页以 **mpv-Yaozhi 原本的界面**为准，应用不再叠加一套重复的控制栏：

- 底栏 / 进度条 / 音量 / 设置：`uosc`
- 弹幕（开关、提前/延后、条数、OSD 匹配提示）：`uosc_danmaku`
- 左上状态行（硬解 / 帧率 / 色域 / 编码 / 音频 / 网络速率）：Yaozhi 的 mpv.conf + 脚本
- 缩略图预览、跳片头尾、动态裁剪、RIFE 补帧等：bundle 内脚本

应用侧只保留一条 40px 的极简条（片名 + 「线路 · 选集」按钮），
因为 **XAML 控件无法覆盖在 mpv 的子 HWND 之上**，所有应用侧控件必须放在视频区域之外。
线路/选集侧栏默认收起，展开时播放区自动缩窄，mpv 宿主窗口通过 `SizeChanged` 跟随。

## 7. 常见问题

| 现象 | 处理 |
| --- | --- |
| 构建报错“未找到 mpv-Yaozhi” | 内置目录缺失：按第 4 节运行 `vendor-mpv-yaozhi.ps1`，或下载完整包后重试 |
| 调试页显示“✗ 未找到 MPV” | 输出目录里没有 `mpv.exe`：重新构建，确认构建日志里 `源目录` 指向内置目录 |
| 弹幕不显示 | 内置的 `portable_config/mpv.conf` 需要 `show_danmaku=true`；应用启动时会自动补齐（`MpvPaths.SeedDanmakuEnabled`） |
| 断点续播/历史丢失 | 运行态在 `%LOCALAPPDATA%\PickTV\mpv`；构建的 robocopy /MIR 已排除 `files/cache/screenshots` |

## 8. 历史文档（旧 libmpv 方案，仅作记录）

`MPV_INTEGRATION.md`、`MPV_SETUP.md` 描述的是早期 `mpv-2.dll`（libmpv）集成方式，
与当前进程模式实现不一致，**不要照着做**。当前实现的说明见 `MPV_YAOZHI_SETUP.md` 与 `docs/ARCHITECTURE.md`。

## 9. 输入与续播（本轮优化）

- 启动参数固定带 `--input-cursor=yes`、`--input-vo-keyboard=yes`、`--cursor-autohide=1500`：鼠标/键盘事件进入嵌入的 mpv 窗口，uosc 底栏/顶栏等原生控件才可点击。
- `--script-opts` 追加 `uosc-top_bar=always`、`uosc-top_bar_controls=back`、`uosc_top_bar_title=yes`，对齐 AinanPlayer 的顶栏行为。
- **进度控制条播放时常显**：bundle 的 `uosc.conf` 将 `controls_persistency` 设为 `idle`（播放时底栏/进度条仅在鼠标靠近底部时出现）。应用通过 `uosc-timeline_persistency=video`、`uosc-controls_persistency=idle,video` 覆盖，使**视频加载期间底栏与进度条始终可见**，同时保留空闲页控制条。
- 断点续播：播放页用 `LoadMedia(url, startSeconds)` 把上次进度作为 pending start，mpv 触发 `file-loaded` 后执行一次 `seek absolute`；进度通过缓存的事件值写入历史。
- 播放日志：`%LOCALAPPDATA%\PickTV\player.log` 会记录完整 mpv 命令行（经脱敏）与 `resume seek applied: <T>s`，便于排障。
- **嵌入窗口交互**：mpv 的 `--wid` 子窗口是 `WS_DISABLED`，收不到鼠标；宿主窗口改为主窗口拥有的 `WS_POPUP|WS_EX_TOOLWINDOW` 顶层窗口，并在其 WndProc 里把鼠标经 IPC 转发给 mpv（`mouse` / `keydown`/`keyup MBTN_*`；视频区单击直接 `cycle pause`）。


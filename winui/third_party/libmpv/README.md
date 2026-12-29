# libmpv（可选播放内核）

WinUI 客户端除 mpv-Yaozhi 的 **进程模式**（`mpv.exe` + JSON IPC）外，还支持 **libmpv 进程内内核**。
把 Lua 版 `libmpv-2.dll` 放到本目录，构建/发布时 `winui/integrate-mpv.ps1` 会把它复制到应用目录；
应用通过 `PickTV.Player.Services.MpvNativeLibrary` 同时兼容 `libmpv-2.dll` 与 `mpv-2.dll` 两种命名。

> 本目录下的 `*.dll` 不进 git（见 .gitignore）。

## 必须带 Lua

libmpv 模式下 uosc / uosc_danmaku 弹幕脚本由 mpv 的 Lua 引擎执行。**没有 Lua 的 libmpv 无法加载弹幕脚本**，
会表现成「libmpv 能播但完全没有弹幕」。可用 `PickTV.Test --mpv-lua-test` 自检。

## 获取方式

1. **zhongfly/mpv-winbuild（推荐，构建新且带 Lua）**
   下载 releases 里的 `mpv-dev-lgpl-x86_64-*.7z`（LGPL）或 `mpv-dev-x86_64-*.7z`（GPL），
   解压出 `libmpv-2.dll` 放到本目录即可。
   已验证：`mpv-dev-lgpl-x86_64-20261004-git-c152964208.7z`（LGPL，约 101MB）Lua 可用
   （`PickTV.Test --mpv-lua-test` 全绿）。
   例如（可走代理 192.168.0.4:7890）：
   ```
   curl -L --proxy http://192.168.0.4:7890 -o mpv-dev-lgpl.7z \
     https://github.com/zhongfly/mpv-winbuild/releases/download/<tag>/mpv-dev-lgpl-x86_64-<date>-git-<hash>.7z
   7z x mpv-dev-lgpl.7z libmpv-2.dll
   ```
2. **官方 mpv Windows dev 构建**：SourceForge `mpv-player-windows/files/libmpv/` 下的
   `mpv-dev-x86_64-*.7z`，同样解压 `libmpv-2.dll`。

## 注意

- media_kit / Flutter desktop 侧随附的 `libmpv-2.dll`（`desktop/dist/...`，2023 年构建）**不带 Lua**，
  不能用于复刻 yaozhi 弹幕匹配，仅适合验证视频内核。
- 切换内核：设置 → MPV 播放器 → 关闭「优先使用 mpv.exe 进程模式」（默认进程模式）。
- 进度条缩略图（thumbfast）本质是**另起一个 `mpv.exe` 子进程**来解码，进程内模式没有可用的 `mpv` 进程。
  `MpvLaunchOptions` 会在 libmpv 模式下自动下发
  `--script-opts=thumbfast-mpv_path=<设置/内置 mpv.exe>`，覆盖 `thumbfast.conf` 里的 `mpv_path=mpv`；
  若设置目录与应用目录都没有 `mpv.exe`，缩略图仍会报 `thumbfast: ERROR! cannot create mpv subprocess`。

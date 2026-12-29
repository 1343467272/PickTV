# PickTV WebUI Windows 版

绿色便携版：双击 `PickTV-WebUI.bat` 即可启动，无需安装任何依赖。

## 内容

| 组件 | 位置 | 说明 |
| --- | --- | --- |
| Node.js 18 | `runtime/node/bin/node.exe` | 内置运行时，主服务与 Node 点播源（.js.md5）都使用它 |
| mpv | `runtime/mpv/mpv.exe` | 默认本机播放器（原生窗口解码，支持 HEVC 10bit / HDR） |
| ffmpeg/ffprobe | `runtime/ffmpeg/` | 浏览器模式的服务端按需转码（H.264/AAC HLS） |
| 数据目录 | `data/` | 首次启动自动创建；删除即彻底卸载，不写注册表 |

## 使用

- **默认（mpv 模式）**：双击 `PickTV-WebUI.bat`，自动打开浏览器界面，视频在本机 mpv 窗口播放。
- **SteamOS 风格开机自启（推荐 TV/客厅场景）**：
  1. 双击 `Install-TV开机自启.bat`（当前用户级，无需管理员），会自动创建「启动」文件夹快捷方式并预置 TV 设置；
  2. 之后每次开机：后端隐藏启动 → 自动用 Edge/Chrome **Kiosk 全屏**打开 TV 界面（10-foot 大屏 UI，类似 SteamOS 大图片模式），mpv 起播自动全屏；
  3. 按 `Alt+F4` 关闭全屏窗口，约 2 秒后后端自动退出（也可用手机 `remote.html` 遥控）；
  4. 卸载自启：双击 `Uninstall-TV开机自启.bat`（只删快捷方式，不动软件和数据）。
  5. 可选进阶：想让开机跳过登录直接进 TV，可运行 `netplwiz` 取消「必须输入用户名和密码」（公共/多人电脑不建议）。
- **TV 模式**：设置里开启「默认进入 TV 模式」后重启，服务监听 0.0.0.0，手机在同一局域网打开控制台打印的 `http://<电脑IP>:8095/remote.html` 即可当遥控器。
- **远程 / Docker 用法**：`PickTV-WebUI.bat --playback browser`，视频由浏览器本地解码，服务端按需转码（自动使用内置 ffmpeg）。
- **端口**：默认 8095，可用 `PickTV-WebUI.bat --port 8096` 指定（`PickTV-TV.vbs` 内的 `port` 变量需同步修改）。

## 命令行选项

与 Linux 版完全一致（`server.js --help`）：`--host`、`--port`、`--data-dir`、`--playback mpv|browser`、`--open`、`--exit-on-window-close`。

## 说明与限制

- 默认监听 `127.0.0.1`，仅供本机访问；开启 TV 模式或 `--host 0.0.0.0` 后局域网可访问（无鉴权，仅限可信网络）。
- mpv IPC 在 Windows 上通过命名管道（`\\.\pipe\picktv-webui-*`）通信，随进程自动创建/销毁。
- 若要更换 mpv，可在设置里填写完整路径（例如 `D:\\tools\\mpv.exe`），显式路径优先于内置 mpv。
- 关闭命令行窗口即退出后端；正在播放时 mpv 窗口关闭不影响后端。

# PickTV Transcode Tray —— Windows 简易托盘程序

给 `transcode-server.exe`（局域网 AI 画质转码服务）套一个通知区域图标，用来**手动启动、停止、重启**
服务，并查看状态和日志。没有主窗口，不驻留任何后台服务，退出即结束。

## 构建

```powershell
powershell -ExecutionPolicy Bypass -File transcode-tray\build.ps1
# 目标机器没装 .NET 10 桌面运行时时，加上 -SelfContained（约 70MB）
powershell -ExecutionPolicy Bypass -File transcode-tray\build.ps1 -SelfContained
```

脚本做三件事：交叉编译 `transcode-server.exe`、发布托盘程序（单文件）、把 Anime4K 着色器复制到
输出目录。默认输出到 `transcode-tray\bin\Release\net10.0-windows\win-x64\publish\`。
不装 .NET SDK 也可以只用托盘：先把 `transcode-server.exe` 放进输出目录即可。

## 使用

双击 `PickTV.TranscodeTray.exe`。图标颜色表示状态：

| 图标 | 含义 |
| --- | --- |
| 灰色 | 服务未运行 |
| 黄色 | 正在启动/停止 |
| 绿色 | 服务运行中，鼠标悬停可看到编码器和访问地址 |

右键菜单：

- **状态 / 复制服务地址**：`复制服务地址` 把 `192.168.0.4:8099` 这样的地址放进剪贴板，
  直接粘贴到手机端「设置 → 播放 → 从 Windows 端获取视频 → Windows 端地址」；
- **启动服务 / 停止服务 / 重启服务**：停止走服务的 `POST /v1/shutdown`，服务自己会收尾
  ffmpeg 子进程；只有服务不应答时才强制结束进程树；
- **设置…**：端口、服务程序路径、ffmpeg 路径、Anime4K 着色器目录、并发数、编码器、CRF、
  内存上限（MB，0 = 不限）、10bit 开关；窗口下方有实时状态和日志尾部。分片全部存在内存里
  （不写盘），内存上限决定单会话最多保留多少分片，超出后丢弃最旧的、播放列表变成滑动窗口；
- **开机自启**：写当前用户的 `HKCU\...\Run`，不需要管理员权限；
- **打开日志 / 打开工作目录 / 清空工作目录**：日志在
  `%LOCALAPPDATA%\PickTV\logs\transcode-server-<端口>.log`（超过 2MB 自动轮转一份 `.1`），
  工作目录在 `%LOCALAPPDATA%\PickTV\work`，清空前会要求先停止服务；
- **添加防火墙规则…**：`netsh` 加入站 TCP 规则（会弹 UAC），手机首次连不上时用这个；
- **退出**：停止由本程序启动的服务，然后退出。

`设置…` 里的「托盘启动时自动启动服务」默认开启，所以双击图标后服务就会起来（启动过程需要
几秒钟探测 NVENC/QSV/CPU，期间图标为黄色）。

## 命令行模式

同一个 exe 也支持不打开托盘、直接从命令行操作，方便做快捷方式或开机脚本：

```powershell
PickTV.TranscodeTray.exe start     # 启动并等待就绪，成功打印地址与编码器
PickTV.TranscodeTray.exe stop      # 停止
PickTV.TranscodeTray.exe restart   # 重启
PickTV.TranscodeTray.exe status    # 运行中退出码 0，未运行退出码 3
```

托盘和命令行共用同一份配置，所以两边看到的端口、路径完全一致。

## 配置文件

`%APPDATA%\PickTV\transcode-tray.json`。首次运行会把服务程序、ffmpeg、Anime4K 着色器目录
自动填好（依次找：exe 同目录 → 仓库内的构建产物 → scoop 的 ffmpeg shim），一般不需要手改。
删掉这个文件即可恢复默认。

## 说明与边界

- 托盘**只管理本机的转码服务**，不提供代理、不做端口转发，也不改手机端配置；
- 端口对局域网开放且没有鉴权：任何能访问该端口的设备都可以建转码会话。它设计在家庭内网使用，
  不要暴露到公网；
- 托盘退出时会停止自己启动的服务；如果服务是别的方式启动的（例如命令行手动运行），托盘只做
  监控，停止时提示「由外部启动」；
- 单实例：重复双击只会提示已在运行，不会起第二个。

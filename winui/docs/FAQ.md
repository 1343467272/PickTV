# 常见问题解答 (FAQ)

## 一般问题

### Q: PickTV 是什么？
A: PickTV 是一个基于 mpv-Yaozhi 的现代化 Windows 视频播放器，支持本地视频、在线流媒体和高级弹幕功能。

### Q: PickTV 是免费的吗？
A: 是的，PickTV 是开源软件，基于 GPLv2+ 许可证。

### Q: 支持哪些操作系统？
A: 目前仅支持 Windows 10 (64-bit, 1903+) 和 Windows 11。未来计划支持 Linux 和 macOS。

### Q: 和其他播放器相比有什么优势？
A:
- 基于强大的 mpv 播放器引擎
- 完整的弹幕支持（Bilibili XML/JSON、ASS）
- HDR 和高级音频支持
- 现代化的 WinUI 3 界面
- 开源且可扩展

## 安装和配置

### Q: 为什么需要单独下载 mpv-2.dll？
A: 由于许可证和文件大小限制，mpv 库文件无法包含在安装包中。用户需要从官方渠道下载。

### Q: 下载脚本失败怎么办？
A:
1. 检查网络连接
2. 如果在中国大陆，可能需要配置代理
3. 手动从 mpv-Yaozhi GitHub 下载

### Q: 配置文件在哪里？
A: 默认位置是 `%LOCALAPPDATA%\PickTV\portable_config\`。可以通过在应用目录创建 `portable_config` 文件夹来启用便携模式。

### Q: 如何重置配置？
A: 删除 `%LOCALAPPDATA%\PickTV\` 文件夹，重启应用会自动重新生成默认配置。

### Q: 支持命令行参数吗？
A: 支持。常用参数：
```
PickTV.WinUI.exe [文件/URL] [--fullscreen] [--profile=<名称>]
```

## 播放问题

### Q: 支持哪些视频格式？
A: 支持 mpv 支持的所有格式，包括但不限于：MP4、MKV、AVI、FLV、MOV、WEBM、TS 等。

### Q: 支持 4K/8K 视频吗？
A: 支持，前提是硬件性能足够。建议启用硬件解码。

### Q: 播放卡顿怎么办？
A:
1. 启用硬件解码（设置 → 播放器 → 硬件解码：自动）
2. 降低视频质量
3. 关闭不必要的滤镜和着色器
4. 使用 Fast 性能配置
5. 增加缓存大小

### Q: 音画不同步怎么办？
A: 使用 `+`/`-` 键调整音频延迟，或在设置中配置。

### Q: 支持硬件加速吗？
A: 支持。自动使用 D3D11 硬件解码，支持 NVIDIA、AMD、Intel 显卡。

### Q: HDR 视频颜色不对？
A:
1. 确认显示器支持 HDR 且已在 Windows 设置中启用
2. 调整色调映射算法（设置 → 视频 → HDR → 色调映射）
3. 尝试 bt.2390、hable 或 reinhard 算法

## 弹幕问题

### Q: 支持哪些弹幕格式？
A: Bilibili XML、Bilibili JSON（新版 API）、ASS/SSA 字幕格式。

### Q: 如何加载弹幕？
A:
- 自动搜索：应用会自动匹配在线弹幕
- 手动加载：点击弹幕按钮选择本地文件
- 实时弹幕：连接到弹幕服务器

### Q: 弹幕不显示？
A:
1. 按 `D` 键确保弹幕已开启
2. 检查弹幕透明度是否为 0
3. 检查弹幕文件是否正确加载
4. 确认弹幕时间与视频匹配

### Q: 弹幕太多/太少？
A: 在设置中调整：
- 弹幕密度/数量
- 弹幕类型屏蔽（滚动/顶部/底部）
- 关键词屏蔽

### Q: 弹幕速度太快/太慢？
A: 在弹幕设置中调整弹幕速度，或使用快捷键实时调整。

### Q: 支持发送弹幕吗？
A: 支持。需要连接到支持发送的弹幕服务器。

### Q: 弹幕样式可以自定义吗？
A: 可以。在设置中调整字体、大小、透明度、显示区域等。

## 网络播放

### Q: 支持哪些在线视频源？
A: HTTP/HTTPS 直链、HLS (m3u8)、DASH、RTMP、RTSP。

### Q: 在线视频卡顿？
A:
1. 增加缓存大小（设置 → 网络 → 缓存）
2. 降低视频质量
3. 检查网络连接
4. 尝试使用代理

### Q: 支持 YouTube 吗？
A: 支持播放 YouTube 直链，但不内置搜索功能。建议使用 yt-dlp 获取直链。

### Q: M3U8 播放列表无法播放？
A: 确保 M3U8 文件和分片文件都可访问。某些网站的 M3U8 需要特定的 headers。

### Q: 提示“该站点使用的蜘蛛未在当前 Windows 版引擎中注册”或使用 JSON 配置源报 HTTP 404？
A: 该配置源依赖 **Android dex 蜘蛛包**（配置里的 `spider` 字段指向一个 `.jar` 或伪装成图片的 dex 文件），
而 Windows 版内置的是 Node.js 的 JS 引擎（`cat_spider_server.js` / `douer_spider_server.js`），无法执行 dex，
因此这类站点无法使用。
- 现象：错误信息形如 `Route POST:/spider/xxx/3/home not found`（HTTP 404）。
- 解决一（推荐，可继续用这类源）：用**安卓蜘蛛代理**——手机端 PickTV 打开「播放器设置 → 蜘蛛代理」（默认关闭），记下显示的本机地址；WinUI 端在「设置 → Spider 设置 → 使用安卓蜘蛛代理」打开开关并填入该地址。之后这类 `csp_*`（dex）站点会转发到手机、由手机端的 DexClassLoader 执行，其余站点仍走本机引擎。两端需在同一局域网，且手机端已添加并激活同一份配置源。
- 解决二：改用 JS 引擎源（以 `.js.md5` 结尾的源），或在 Android 版中使用。
- 说明：普通 TVBox JSON 配置里 `api` 为 `csp_Douban`、`csp_Wogg` 等内置类的站点，加载时会自动拉起 9988 引擎，可正常使用；仅 `csp_*Amns` 这类需要外置 dex 的类需要在手机端执行（解决一）。

## 字幕问题

### Q: 支持哪些字幕格式？
A: SRT、ASS、SSA、VTT、SUB 等常见格式。

### Q: 如何加载外挂字幕？
A: 点击字幕按钮 → "加载字幕文件"，或将字幕文件拖放到播放器窗口。

### Q: 字幕乱码？
A: 在设置 → 字幕 → 字幕编码中选择正确的编码（如 GBK、UTF-8）。

### Q: 字幕位置不对？
A: 在设置中调整字幕位置，或使用 `r`/`t` 键实时调整。

### Q: 支持自动下载字幕吗？
A: 支持。应用会自动搜索 Shooter 等字幕源。

## 高级功能

### Q: Lua 脚本如何使用？
A: 将脚本文件或文件夹放到 `portable_config/scripts/` 目录，重启应用即可自动加载。

### Q: 推荐哪些脚本？
A:
- uosc: 现代化 UI 菜单
- autoload: 自动加载播放列表
- stats: 性能统计
- skip-intro: 跳过片头片尾

### Q: 着色器如何使用？
A: 将 GLSL 文件放到 `portable_config/shaders/` 目录，在设置中启用。

### Q: Anime4K 如何配置？
A:
1. 下载 Anime4K 着色器文件
2. 放到 shaders 目录
3. 在设置 → 视频 → 着色器中启用 Anime4K 预设

### Q: 支持 Dolby Atmos 吗？
A: 支持音频直通。在设置 → 音频 → 音频直通中启用，并连接到支持的音频设备。

## 性能问题

### Q: 内存占用过高？
A:
1. 关闭不必要的着色器和滤镜
2. 减少弹幕数量
3. 清空缓存
4. 重启应用

### Q: CPU 占用过高？
A:
1. 启用硬件解码
2. 降低视频质量
3. 使用 Fast 性能配置
4. 关闭不必要的后台任务

### Q: 启动慢？
A:
1. 检查是否在杀毒软件扫描
2. 减少自动加载的脚本
3. 清理播放历史
4. 使用 SSD

## 其他问题

### Q: 支持播放列表吗？
A: 支持。可以创建、管理播放列表，支持 M3U 格式导入导出。

### Q: 播放进度会自动保存吗？
A: 是的。关闭视频时会自动保存进度，下次打开继续播放。

### Q: 支持截图吗？
A: 支持。按 `S` 键截图，保存位置在桌面。

### Q: 快捷键可以自定义吗？
A: 可以。编辑 `portable_config/input.conf` 文件自定义快捷键。

### Q: 如何查看播放统计信息？
A: 按 `I` 键显示详细的播放统计信息（帧率、编码、缓冲等）。

### Q: 更新日志在哪里？
A: 查看 CHANGELOG.md 文件或 GitHub Releases 页面。

### Q: 如何贡献代码？
A: 查看 CONTRIBUTING.md 文件了解贡献指南。

## 获取更多帮助

如果以上 FAQ 没有解决你的问题：

1. **查看文档**: [完整文档](https://github.com/your-repo/PickTV/wiki)
2. **搜索已有问题**: [GitHub Issues](https://github.com/your-repo/PickTV/issues)
3. **提交新问题**: 提供详细的错误信息和日志文件
4. **参与讨论**: [GitHub Discussions](https://github.com/your-repo/PickTV/discussions)

**日志文件位置**:
- 崩溃日志: `%LOCALAPPDATA%\PickTV\crash.log`
- 播放器日志: `%LOCALAPPDATA%\PickTV\player.log`

# Node 点播源（.js.md5）协议与实现说明

实现位置：`PickTV.Core/Services/NodeSourceManager.cs`（宿主、下载、协议）、
`PickTV.Core/Services/SpiderService.cs`（Type 3 适配与响应解析）、
`PickTV.Core/Services/SourceLoader.cs`（配置源导入/同步）。

## 1. 背景

以 `.js.md5` 结尾的点播源并不是“一段可被求值的脚本”，而是一套协议：

1. `GET <manifest>` 返回脚本的 **32 位 MD5**（本仓库实测源需要 Basic 鉴权，无凭据返回 401）。
2. 脚本地址 = 清单 **path 去掉结尾的 `.md5`**（scheme/host/port/query 不变）。
3. 脚本本身是一个 **自托管 HTTP 服务**（fastify/http.createServer），必须由 Node 以进程方式启动。
4. 客户端通过 `/health`、`/config`、`/spider/<key>/<method>` 与之交互。

> 旧实现（`runtime-server.js` + `new Function('exports', script)` + `spider.home()`）与该协议不兼容，已删除。

## 2. 宿主启动

```
node.exe index.js        # cwd = %LOCALAPPDATA%\PickTV\node-source\<sha256(cleanManifest)>\
```

环境变量：

| 变量 | 值 |
| --- | --- |
| `HOST` | `127.0.0.1` |
| `PORT` | 每次启动动态分配的空闲端口 |
| `NODE_PATH` | `<sourceDir>\data`（脚本的数据根，缓存等写入此处） |
| `NODE_ENV` | `production` |

脚本文件名固定为 `index.js`（部分 CatVod 包仅在 argv[1] 名为 `index.js` 时自启动）。
stdout/stderr 写入 `<sourceDir>\node.log`，启动失败时会把末尾日志附在错误信息里。

## 3. HTTP 接口

| 方法 | 路径 | 请求体 | 响应 |
| --- | --- | --- | --- |
| GET | `/health` | - | `{"ok":true,...}` |
| GET | `/config` | - | `{"video":{"sites":[{key,name,type,api,ext?,enable?,searchable?,quickSearch?}],"lives":[...],"parses":[...]}, "danmaku"?}` |
| POST | `/spider/<key>/init` | `{"ext":<any>}` | `{}` |
| POST | `/spider/<key>/home` | `{"filter":true}` | `{"class":[{"type_id","type_name"}],"filters":{...},"list":[VodItem]}` |
| POST | `/spider/<key>/category` | `{"id","page","filter","extend"}` | `{"page","pagecount","limit","total","list":[...]}` |
| POST | `/spider/<key>/search` | `{"key","quick","page"}` | `{"page","pagecount","list":[...]}` |
| POST | `/spider/<key>/detail` | `{"id"}` | `{"list":[{...,"vod_play_from","vod_play_url"}]}` |
| POST | `/spider/<key>/play` | `{"flag","id","flags"}` | `{"url","parse"?,...}` 或裸字符串 |

`method` 为 `home` 返回 404/405 时会回退 `homeVod`。

## 4. 站点归一化

`/config` 的 `video.sites` 会被转成 WinUI 的 `Site`：

| 字段 | 值 |
| --- | --- |
| `Key` | 源 key，若未以 `nodejs_` 开头则补前缀 |
| `Type` | `3` |
| `Api` | `node://local/spider/<key>/3`（运行时解析为 `http://127.0.0.1:<port>/spider/<key>/3`） |
| `NodeManifest` | 去除凭据后的 `.js.md5` 清单地址 |
| `Ext` | 站点自身的 `ext`（原样 JSON，作为 `/init` 的 `ext` 传入） |
| `Searchable` / `QuickSearch` / `Filterable` / `Indexs` | 取自 `/config` |

`enable == false` 的站点会被跳过。

## 5. MD5 策略（有意偏离 Android/桌面实现）

清单与脚本的 MD5 **可能不一致**（源站清单滞后）。实测目标源：清单 `28b535…` vs 脚本 `06bd44…`，
但脚本本身完全可用。因此本实现：

- 清单必须是合法 32 位 hex，否则报错；
- MD5 一致 → `meta.json.verified = true`；
- MD5 不一致 → 记录告警（状态 `Error` 字段）但**继续使用最新脚本**，避免源完全不可用。

鉴权/大小（清单 4KB、脚本 64MB）/重定向上限（5 次，仅同 authority 带 Basic 头）不做放宽。

## 6. 生命周期

- 宿主按需启动：首次访问该源任一站点时 `EnsureHostLockedAsync`。
- 全局同一时刻只有一个 Node 宿主；切换清单会先停旧进程。
- 停止使用 `taskkill /PID <pid> /T /F`（脚本会派生子进程），并回退 `Process.Kill(true)`。
- 应用退出（`Window.Closed`）与 `ProcessExit` 双保险回收，避免残留 `node.exe`。

## 7. 缓存目录

```
%LOCALAPPDATA%\PickTV\node-source\<sha256(cleanManifest)>\
    index.js           # 当前脚本
    index.js.previous  # 上一份可用脚本
    meta.json          # manifest / md5 / verified / updatedAt
    node.log           # 宿主输出
    data\              # NODE_PATH（脚本数据根）
```

## 8. 手动验证

1. 构建：`dotnet build winui/PickTV.slnx -c Debug -p:Platform=x64`
2. 协议冒烟：`dotnet run --project winui/PickTV.Test -- "http://user:pass@host/index.js.md5"`
   期望输出站点数 ≥ 1，并打印首页分类/条目。
3. GUI：删除 `%LOCALAPPDATA%\PickTV\app.db` → 添加该源（勾选“信任此源”）→ 首页/分类应出现内容。
4. 退出应用后 `tasklist | findstr node.exe` 不应有该源残留进程。

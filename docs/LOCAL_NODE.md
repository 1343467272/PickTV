# 本地 Node 服务（Android）

PickTV Android 客户端内置 Node.js 运行时（模块 node-mobile，Node 18.20.4）。
“本地 Node 服务”允许把本机上的 Node.js 项目作为长时间运行的服务管理：启动、停止、
查看端口与日志、并用内置浏览器打开服务页面。

该功能通过对 PeekPro Android 客户端的反编译实现。PeekPro 使用 libnode.so 与
libcnode_wrapper.so（nodeStart / nodeStop）运行一套纯 JavaScript 运行时，位于
其 Flutter 资源 assets/nodejs/ 中：

    service_manager.cjs   控制服务：在 127.0.0.1 上启动控制 HTTP 服务，用 worker_threads 管理子服务
    worker_entry.cjs      单个服务的 worker：探测监听端口、写端口文件、收集日志与消息
    run-bundle.cjs        项目运行器：加载 index.js，调用 start(config) 或 catServerFactory

PickTV 复刻了同一套架构（代码重写、未使用其混淆版本），并补齐了 Android 侧的服务绑定、
项目存储、导入和界面。它与“Node 点播源”（.js.md5，NodeLoader/NodeSpider）互不影响：
点播源运行在主进程的 :node 进程，本地服务运行在独立的 :nodelocal 进程。

## 架构

    Android 主进程
      LocalNodeServiceManager          绑定运行时、调用控制 API、管理项目状态
      LocalNodeProjectStore            projects.json 与项目文件（filesDir/local-node）
      LocalNodeForegroundService       前台通知，保活 :nodelocal 进程
      LocalNodeUpdater                按项目 GitHub 更新地址手动更新源码
      LocalNodeDialog / LocalNodeActions  设置入口与对话框

    :nodelocal 进程（LocalNodeRuntimeService）
      NodeRuntime.start(service_manager.cjs)
        service_manager.cjs            控制服务，端口写入 service_manager_port.txt
          worker_entry.cjs + 项目       每个项目一个 worker_threads.Worker

组件、端口和进程关系：

    :node           远程 Node 点播源（既有功能）
    :nodelocal     本地 Node 服务管理器（本功能）
    127.0.0.1:随机  控制 API（仅回环）
    127.0.0.1:<端口> 各个本地服务

## 控制 API

控制服务仅监听 127.0.0.1，端口在启动后写入 runtime/service_manager_port.txt。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | /start | 请求体 { id, scriptPath, workingDir, env }，返回 { success, id, port } |
| POST | /stop | 请求体 { id } |
| GET | /list | 返回运行中的服务列表 |
| GET | /health | 管理器健康状态 |
| POST | /shutdown | 停止全部服务并退出 |

worker 侧行为（源自 PeekPro worker_entry.cjs）：

- 在任何项目代码加载前挂钩 net.Server.prototype.listen，捕获真实监听端口并向管理器上报。
- 删除并重写项目目录中的 server_port.txt 与 server_ports.json。
- 把 console 输出追加到 service.log；启动失败写入 startup_error.log。
- 将 messageToDart(...) 产生的行写入 message_queue.jsonl（供宿主读取）。
- 拦截 http/https.request，支持 server_config.json 中的 url / authorization 重定向。
- 屏蔽 worker_threads 不支持的 SIGINT/SIGTERM 监听，改由管理器通过消息关闭。

## 项目目录

    filesDir/local-node/
      projects.json          项目列表
      runtime/               service_manager.cjs、worker_entry.cjs、run-bundle.cjs
      projects/<id>/
        index.js             项目入口（或 package.json main / main.js / server.js）
        index.config.js      可选配置，run-bundle 会传给 start(config)
        server_config.json   可选，触发本机请求重定向
        service.log          运行日志
        server_port.txt      最近一次监听端口
        startup_error.log    启动失败信息

## 使用

1. 设置页点击“本地 Node 服务”图标。
2. 点击“示例”可创建一个内置示例服务用于验证运行时。
3. 点击“添加”，选择“从网络地址”或“从本机文件”：网络地址支持 .zip 或 .js 直链；本机文件通过系统（TV 上为应用内）文件选择器选取 .zip 或 .js/.cjs/.mjs，导入时会校验扩展名与压缩包路径安全。
4. 在列表中选择项目，可启动、停止、打开网页、查看日志、手动更新或删除。
5. 服务运行时会出现“本地 Node 服务”前台通知，可一键全部停止。
6. 在项目操作中选择“启动应用时自动启动”，下次启动 PickTV 时会自动拉起该项目（列表中该项目会显示“自动启动”标记）。

导入的 .zip 会做路径穿越校验（拒绝 ..、绝对路径、反斜杠和盘符），并自动去除多余的单层根目录。

## 手动更新

内置的 danmu_api 项目默认带有更新地址（https://github.com/huangxd-/danmu_api），
在项目操作菜单中选择“手动更新”即可：应用会先查询 GitHub 最新 commit，
发现新版本后确认更新，下载源码压缩包并覆盖合并到项目目录。

- 更新前会停止正在运行的服务，覆盖完成后自动重新启动；
- 保留 `config/.env`、`package.json` / `package-lock.json`、`node_modules/`、
  日志与端口状态文件，避免破坏用户配置或触发依赖重装；
- 覆盖后重新为 `danmu_api/server.js` 注入自更新钩子，内置自动更新器继续可用；
- 更新状态写入项目目录的 `.picktv_update_state.json`，并同步
  `.danmu_api_release_state.json` 的 `last_commit`；
- 若上游新增依赖，由于内置运行时无法执行 `npm install`，需等待应用内置压缩包更新；
- 从 GitHub 项目/压缩包地址导入的项目会自动识别为更新源，同样显示“手动更新”。

GitHub API 有匿名调用频率限制（60 次/小时），无法访问时仍会尝试按默认分支
`main` 下载并比较压缩包摘要，避免误报“已是最新”。

## 自动启动

标记为自动启动的项目会在 PickTV 主进程启动后（约 1.5 秒、后台线程）依次拉起，已经在运行的项目不会重复启动。
该功能只在应用被启动时触发，不是开机自启；自动启动失败只记录在各自项目的 `service.log` / `startup_error.log`，不影响应用启动。

内置的 `danmu_api` 弹幕服务默认**不**勾选自动启动，需要它随应用一起跑时，在项目操作中手动打开“启动应用时自动启动”。

## 退出

从最近任务里划掉 PickTV（应用完全退出）时，`LocalNodeForegroundService` 会停止全部本地 Node 服务并关闭运行时，
不会在后台残留 Node 进程或前台通知；下次启动应用时，标记为自动启动的项目会再次拉起。

## 安全与限制

- 本地服务以 PickTV 应用权限运行任意本机 Node.js 代码，仅应导入可信项目。
- 控制 API 与各服务均只监听回环地址；不要在不受信网络或端口转发场景下暴露。
- 每个服务运行在 worker_threads 中，单个服务崩溃或阻塞不会拖垮控制服务。
- Android 进程内存有限，同时运行过多 Node 项目可能被系统回收；前台通知用于降低风险。
- 运行时与点播源各自占用一个 Node 进程，同时使用时内存开销更高。

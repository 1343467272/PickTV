# PickTV 自建历史同步服务器

零依赖的 Node.js 小服务，作为观看历史的集中同步池：任意设备把本机历史上传到服务器，服务器按条目去重合并；其他设备拉取后按 PickTV 既有的同步策略（`History.sync`：按站点/片名匹配、只写回进度与集数）合并进本地。

## 启动

```bash
node server.js                        # 默认端口 9979
PORT=9979 TOKEN=mysecret node server.js   # 自定义端口 + 访问令牌
DATA_FILE=/var/lib/picktv/history.json node server.js  # 自定义数据文件
```

建议用 pm2 / systemd 常驻。数据保存在 `history.json`，删除该文件即重置服务端数据。

## Docker 部署（推荐）

目录内提供三种方式，任选其一：

**方式一：一键脚本**

```bash
./deploy.sh                      # 默认端口 9979，不设令牌
SYNC_TOKEN=mysecret ./deploy.sh  # 启用访问令牌
PORT=8080 ./deploy.sh            # 改宿主机端口
```

脚本会自动：构建镜像 → 删旧容器 → 启动新容器（`--restart unless-stopped`）→ 健康检查。数据持久化在 `./data/history.json`，重复执行不会丢数据。

**方式二：Docker Compose**

```bash
SYNC_TOKEN=mysecret docker compose up -d    # 令牌可省略（不鉴权）
docker compose logs -f                      # 看日志
docker compose up -d --build                # 更新重启
docker compose down                         # 停止
```

端口映射在 `docker-compose.yml` 的 `ports` 里改（`"宿主机端口:9979"`）。

**方式三：纯 docker 命令**

```bash
docker build -t picktv-sync-server .
docker run -d --name picktv-sync --restart unless-stopped \
  -p 9979:9979 -e TOKEN=mysecret -v "$(pwd)/data:/data" \
  picktv-sync-server
```

数据目录挂载到容器 `/data`（容器内默认 `DATA_FILE=/data/history.json`）。容器由 entrypoint 以 root 启动、自动修正 `/data` 属主后降权到 node 用户运行，宿主机 `./data` 目录权限无需手工调整。升级镜像：`docker rm -f picktv-sync && docker build -t picktv-sync-server . &&` 重新 `docker run`（或直接跑 `./deploy.sh`）。

> 常见问题：容器反复重启、日志报 `EACCES: permission denied, open '/app/server.js'`，是旧镜像里 COPY 继承了宿主机文件权限导致 node 用户读不到入口文件，用 2026-12-09 之后的 Dockerfile 重新 `--build` 即可。

## 客户端配置

App 内：**历史记录 → 菜单 → 同步服务器**，输入服务器地址（如 `http://192.168.1.10:9979`，配了令牌则填 `http://192.168.1.10:9979?token=mysecret`），三个按钮：

- **双向同步**：先上传本机历史，再拉取服务器合并
- **仅上传**：只把本机历史推给服务器
- **仅拉取**：只从服务器合并到本机

## 端点

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/` | 状态页（条数、设备、最近更新时间） |
| GET | `/history` | 拉取全部历史 `{ code, count, histories: [...] }` |
| POST | `/history` | 上传历史。支持表单（`device` + `targets`，App 客户端格式）或 JSON（`{"device":"...","histories":[...]}`） |
| POST | `/history/delete` | 删除上报。表单 `keys`（History key 的 JSON 数组）或 JSON `{"keys":[...]}`。服务端打"墓碑"：池内立即移除，且一段时间内拉取不到；若其他设备之后重新观看（createTime 更新）会自动复活 |
| DELETE | `/history` | 清空服务端历史池（同时清空墓碑） |

鉴权（设置 `TOKEN` 后生效）：URL 加 `?token=xxx` 或请求头 `X-Sync-Token: xxx`。

## 合并规则

- 服务端身份：key（`site@@@vodId@@@cid`）解析出 `site(小写)@@@vodId`；key 不规范时退化为规范化片名。cid 因设备配置而异，不参与身份判定。
- 冲突取优：`createTime` 更新者胜；相同则 `position` 更大者胜。
- **删除同步（墓碑）**：客户端删除记录后调 `POST /history/delete`，服务端把身份记入墓碑并从池内移除；拉取时墓碑条目不返回，其他设备再推同一条旧记录也会被拦下。重新观看（createTime 晚于墓碑时间）自动复活。墓碑保留 30 天后自动清理。
- 客户端拉取后走 `History.sync()`：只有本机已有（或站点存在）的记录才会合并进度/集数，不会产生点不开的记录。

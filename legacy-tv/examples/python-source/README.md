# Legacy TV Python 源（Pyramid / Chaquopy 12 / Python 3.8）

本目录提供两套 Python 源：一套是上传範例改写的**完整示範**，一套是**真实可用的苹果CMS 站点**。

## 文件

| 文件 | 说明 |
| --- | --- |
| `mac_spider.py` | **真站点**：通用「苹果CMS(MacCMS) provide/vod」Python 蜘蛛 |
| `mac.json` | 真站点配置：3 个真实接口（光速 / 量子 / 电影天堂） |
| `spider.py` | 上传範例改写的 legacy 示範源（假数据，可当模版） |
| `py.json` | 示範源的配置 |

## 真站点（mac_spider.py + mac.json）

### 已实测（本机直连真接口）

| 站点 | 搜索「庆余年」 | 播放 |
| --- | --- | --- |
| 光速 `api.guangsuapi.com` | 8 条 | 提取到直链 `.../index.m3u8` |
| 量子 `cj.lziapi.com` | 3 条 | 提取到直链（含 sign） |
| 电影天堂 `caiji.dyttzyapi.com` | 7 条 | 提取到直链（含 sign） |

蜘蛛行为：`ac=class` 取分类 → `ac=videolist` 取首页/分类/搜索 → `ac=videolist&ids=` 取详情；
`playerContent` 先判直链，否则抓播放页提取 `m3u8/mp4`（支持绝对与相对路径），取不到才 `parse=1` 交回 App。

### 换站点只改 ext

```json
{
  "key": "mac_custom",
  "name": "我的苹果CMS",
  "type": 3,
  "api": "file:///sdcard/legacy-python/mac_spider.py",
  "searchable": 1, "quickSearch": 1, "filterable": 0,
  "ext": "{\"api\":\"https://你的域名/api.php/provide/vod/\",\"play_header\":{\"Referer\":\"https://你的域名/\"}}"
}
```

## 用法

1. 把 `mac_spider.py` 放到电视，例如 `/sdcard/legacy-python/mac_spider.py`。
2. 把 `mac.json` 放到电视或托管到局域网 HTTP。
3. legacy「设置 → 配置地址」填入 `mac.json` 的路径/地址，确定后等它下载插件。
4. 首页即可看到 3 个「苹果CMS」站点。

托管方式：把 `mac.json` 里的 `api` 改成 `http://<电脑IP>:<端口>/mac_spider.py` 即可。

## 限制

- legacy 的 `searchContent` 由 `trigger.py` 以 `(key, quick)` 调用，**不传 pg**，所以搜索只出第一页；分类分页正常。
- Python 3.8：不要用 `removeprefix` / `removesuffix`、`dict |`、`match` 等 3.9+ 语法。
- 苹果CMS 的 `vod_play_url` 已是 App 要的 `名稱$網址#...` / `線1$$$線2` 格式，直接透传。
- 接口可用性会随时间变化，失效时换一个 `api.php/provide/vod` 即可。

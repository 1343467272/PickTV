"""Legacy TV / Pyramid(Chaquopy 12, Python 3.8) Python 點播爬蟲範例。

由主 app（FongMi）的 Python 範例改寫，去掉主 app 專屬的 WebActivity/OkHttp
呼叫，改用 Pyramid 內建能力，可直接作為 legacy 的 type=3 站點載入：

{
  "key": "PythonDemo",
  "name": "Python 完整範例",
  "type": 3,
  "api": "file:///sdcard/legacy-python/spider.py",
  "searchable": 1, "quickSearch": 1, "filterable": 1,
  "ext": "{\"image_base\":\"https://picsum.photos/seed\",\"request_url\":\"https://example.com/\"}"
}

差異與限制：
- 基底是 pyramid/src/python/base/spider.py 的 Spider（不是主 app 的 base/spider.py）。
- 可用基底方法：fetch/post/postJson/html/xpText/regStr/getCache/setCache/delCache/log。
- Chaquopy 12 是 Python 3.8，沒有 str.removeprefix，本檔案已用 _strip() 取代。
- legacy 的 searchContent 由 trigger.py 以 (key, quick) 呼叫，pg 取預設值，
  因此搜尋不支援翻頁；分類 categoryContent 的 pg 正常。
- style / vod_tag / action 等卡片屬性 legacy 不一定支援，會被忽略。
"""

import json
import re
from urllib.parse import quote, unquote, urlsplit

from base.spider import Spider as BaseSpider


PAGE_SIZE = 4
SEARCH_ALL_KEYWORD = "示範"


def _strip(value, prefix):
    """Python 3.8 沒有 str.removeprefix。"""
    value = str(value or "")
    return value[len(prefix):] if value.startswith(prefix) else value

REQUEST_TIMEOUT_SECONDS = 15
CACHE_KEY = "python_spider_demo_message"
CACHE_VALUE = "Python Local 已寫入"
COOKIE_NAME_PATTERN = re.compile(r"^[!#$%&'*+\-.^_`|~0-9A-Za-z]+$")
USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/124.0.0.0 Safari/537.36"
)

# 真實爬蟲可把這個 tuple 換成 API 或 HTML 解析結果，其餘介面保持不變。
CATALOG = (
    {
        "id": "demo-01", "name": "星光探險隊", "genre": "動畫", "area": "台灣",
        "year": "2026", "director": "林導演", "actors": ("小安", "小晴"),
        "remark": "更新至 3 集", "episodes": ("第 1 集", "第 2 集", "第 3 集"),
        "content": "一群朋友追尋失落星圖的原創示範故事。",
    },
    {
        "id": "demo-02", "name": "城市觀察日記", "genre": "紀錄", "area": "日本",
        "year": "2026", "director": "周導演", "actors": ("阿杰", "小美"),
        "remark": "全 2 集", "episodes": ("上集", "下集"),
        "content": "從日常交通與市場觀察城市生活。",
    },
    {
        "id": "demo-03", "name": "料理研究室", "genre": "綜藝", "area": "韓國",
        "year": "2025", "director": "陳導演", "actors": ("小晴", "大宇"),
        "remark": "更新至 4 集", "episodes": ("第 1 集", "第 2 集", "第 3 集", "第 4 集"),
        "content": "用常見食材完成四道家常料理。",
    },
    {
        "id": "demo-04", "name": "午後推理社", "genre": "戲劇", "area": "台灣",
        "year": "2025", "director": "李導演", "actors": ("阿杰", "若葉"),
        "remark": "全 3 集", "episodes": ("線索", "追蹤", "答案"),
        "content": "三位社員從校園小事練習推理。",
    },
    {
        "id": "demo-05", "name": "海邊小旅行", "genre": "紀錄", "area": "台灣",
        "year": "2024", "director": "周導演", "actors": ("大宇",),
        "remark": "正片", "episodes": ("正片",),
        "content": "沿著海岸記錄自然景色與地方文化。",
    },
    {
        "id": "demo-06", "name": "節奏練習生", "genre": "綜藝", "area": "日本",
        "year": "2024", "director": "陳導演", "actors": ("小美", "若葉"),
        "remark": "全 2 集", "episodes": ("預賽", "決賽"),
        "content": "表演者以節奏合作完成舞台任務。",
    },
    {
        "id": "demo-07", "name": "紙飛機計畫", "genre": "動畫", "area": "日本",
        "year": "2023", "director": "林導演", "actors": ("若葉", "小安"),
        "remark": "全 3 集", "episodes": ("起飛", "風向", "返航"),
        "content": "紙飛機乘著不同風向展開旅程。",
    },
    {
        "id": "demo-08", "name": "轉角咖啡店", "genre": "戲劇", "area": "韓國",
        "year": "2023", "director": "李導演", "actors": ("大宇", "小晴"),
        "remark": "全 2 集", "episodes": ("相遇", "再會"),
        "content": "一間咖啡店串起幾段溫暖的日常。",
    },
    {
        "id": "demo-09", "name": "機器人運動會", "genre": "動畫", "area": "韓國",
        "year": "2022", "director": "林導演", "actors": ("阿杰", "小美"),
        "remark": "全 4 集", "episodes": ("開幕", "接力", "決勝", "閉幕"),
        "content": "小型機器人組隊參加創意競賽。",
    },
    {
        "id": "demo-10", "name": "深夜電台", "genre": "戲劇", "area": "台灣",
        "year": "2022", "director": "李導演", "actors": ("小安", "大宇"),
        "remark": "正片", "episodes": ("正片",),
        "content": "主持人透過來電聽見城市裡的故事。",
    },
    {
        "id": "demo-11", "name": "週末任務隊", "genre": "綜藝", "area": "韓國",
        "year": "2021", "director": "陳導演", "actors": ("若葉", "小晴"),
        "remark": "全 3 集", "episodes": ("任務一", "任務二", "任務三"),
        "content": "成員分組完成城市探索任務。",
    },
    {
        "id": "demo-12", "name": "山林的一天", "genre": "紀錄", "area": "日本",
        "year": "2021", "director": "周導演", "actors": ("小美",),
        "remark": "正片", "episodes": ("正片",),
        "content": "以一天的時間觀察山林生態。",
    },
)


def _filter_rows():
    """每次建立新物件，避免呼叫端若修改選取狀態時污染後續結果。"""
    return [
        {
            "key": "sort", "name": "排序", "init": "latest",
            "value": [
                {"n": "最新", "v": "latest"},
                {"n": "最早", "v": "oldest"},
                {"n": "名稱", "v": "name"},
            ],
        },
        {
            "key": "genre", "name": "類型", "init": "all",
            "value": [{"n": "全部", "v": "all"}] + [
                {"n": name, "v": name} for name in ("動畫", "戲劇", "綜藝", "紀錄")
            ],
        },
        {
            "key": "area", "name": "地區", "init": "all",
            "value": [{"n": "全部", "v": "all"}] + [
                {"n": name, "v": name} for name in ("台灣", "日本", "韓國")
            ],
        },
        {
            "key": "year", "name": "年份", "init": "all",
            "value": [{"n": "全部", "v": "all"}] + [
                {"n": year, "v": year} for year in ("2026", "2025", "2024", "2023", "2022", "2021")
            ],
        },
    ]


class Spider(BaseSpider):
    def init(self, extend=""):
        if isinstance(extend, dict):
            options = extend
        elif extend:
            options = json.loads(extend)
        else:
            options = {}
        if not isinstance(options, dict):
            raise ValueError("Site.ext 必須是 JSON 物件")

        self.options = options
        site_key = str(getattr(self, "siteKey", "") or "default")
        self.cache_key = CACHE_KEY + ":" + site_key
        self.image_base = str(options.get("image_base") or "").rstrip("/")
        self.web_url = str(options.get("web_url") or "https://example.com/")
        self.request_url = str(options.get("request_url") or self.web_url)
        self.cookie_name = str(options.get("cookie_name") or "").strip()
        if self.cookie_name and not COOKIE_NAME_PATTERN.fullmatch(self.cookie_name):
            raise ValueError("cookie_name 格式無效")

        self._absolute_url(self.request_url, "request_url", https_only=False)

    def getName(self):
        return "Python 完整範例"

    def homeContent(self, filter):
        result = {
            "class": [
                {"type_id": "vod_portrait", "type_name": "VOD 直式"},
                {"type_id": "vod_landscape", "type_name": "VOD 橫式"},
                {"type_id": "vod_oval", "type_name": "VOD 圓形"},
                {"type_id": "vod_list", "type_name": "VOD 列表"},
                {"type_id": "class_landscape", "type_name": "分類橫式", "land": 1, "ratio": 1.78},
                {"type_id": "class_oval", "type_name": "分類圓形", "circle": 1, "ratio": 1.0},
                {"type_id": "folders", "type_name": "資料夾", "type_flag": "1"},
                {"type_id": "actions", "type_name": "互動功能", "type_flag": "1"},
            ]
        }
        if filter:
            result["filters"] = {
                type_id: _filter_rows()
                for type_id in (
                    "vod_portrait", "vod_landscape", "vod_oval", "vod_list",
                    "class_landscape", "class_oval",
                )
            }
        return result

    def homeVideoContent(self):
        # 第一筆 VOD 的 style 決定整個首頁區塊，因此每筆都保持相同橫式樣式。
        items = [self._card(item, "landscape") for item in CATALOG[:PAGE_SIZE]]
        return {"list": items}

    def categoryContent(self, tid, pg, filter, extend):
        del filter  # filters 已由 homeContent 宣告；篩選值由 extend 傳入。
        extend = extend if isinstance(extend, dict) else {}

        if tid == "actions":
            items = self._action_cards()
        elif tid == "folders":
            items = self._folder_cards()
        elif tid.startswith("folder/genre/"):
            genre = unquote(_strip(tid, "folder/genre/"))
            items = [self._card(item, "list") for item in CATALOG if item["genre"] == genre]
        elif tid.startswith("folder/area/"):
            area = unquote(_strip(tid, "folder/area/"))
            items = [self._card(item, "list") for item in CATALOG if item["area"] == area]
        elif tid.startswith("actor/"):
            actor = unquote(_strip(tid, "actor/"))
            items = [self._card(item, "list") for item in CATALOG if actor in item["actors"]]
        elif tid.startswith("director/"):
            director = unquote(_strip(tid, "director/"))
            items = [self._card(item, "list") for item in CATALOG if item["director"] == director]
        elif tid in (
            "vod_portrait", "vod_landscape", "vod_oval", "vod_list",
            "class_landscape", "class_oval",
        ):
            records = self._filtered_records(extend)
            card_style = {
                "vod_portrait": "portrait",
                "vod_landscape": "landscape",
                "vod_oval": "oval",
                "vod_list": "list",
            }.get(tid)
            picture_style = {
                "class_landscape": "landscape",
                "class_oval": "oval",
            }.get(tid, card_style)
            # class_* 不放 VOD.style，讓 Class.land / Class.circle 決定整個分類頁樣式。
            items = [self._card(item, card_style, picture_style) for item in records]
        else:
            items = []

        return self._page(items, pg)

    def searchContent(self, key, quick, pg="1"):
        del quick  # 真實站可在 quick=True 時縮小資料量或停用昂貴的遠端搜尋。
        query = str(key or "").strip().casefold()
        if not query:
            return self._page([], pg)
        matches = []
        for item in CATALOG:
            fields = (
                SEARCH_ALL_KEYWORD, item["name"], item["genre"], item["area"],
                item["year"], item["director"], *item["actors"],
            )
            if any(query in str(value).casefold() for value in fields):
                matches.append(self._card(item, "list"))
        return self._page(matches, pg)

    def detailContent(self, ids):
        ident = _strip(str(ids[0] if ids else ""), "vod/")
        record = self._record(ident)
        if record is None:
            return {"list": [], "msg": "找不到此範例影片"}

        flags = ["主要線"]
        urls = [self._episode_line(record, "main")]
        if str(self.options.get("backup_media_url") or "").strip():
            flags.append("備用線")
            urls.append(self._episode_line(record, "backup"))

        item = self._card(record, "portrait")
        item.update({
            "type_name": record["genre"],
            "vod_year": record["year"],
            "vod_area": record["area"],
            "vod_director": self._clickable("director", record["director"]),
            "vod_actor": "、".join(self._clickable("actor", name) for name in record["actors"]),
            "vod_content": record["content"],
            "vod_play_from": "$$$".join(flags),
            "vod_play_url": "$$$".join(urls),
        })
        return {"list": [item]}

    def playerContent(self, flag, id, vipFlags):
        del flag, vipFlags
        parts = str(id or "").split("/")
        if len(parts) != 4 or parts[0] != "play" or parts[3] not in ("main", "backup"):
            return {"parse": 0, "msg": "無效的範例播放 ID"}

        record = self._record(parts[1])
        try:
            episode_index = int(parts[2])
        except ValueError:
            episode_index = -1
        if record is None or not 1 <= episode_index <= len(record["episodes"]):
            return {"parse": 0, "msg": "找不到此範例集數"}

        source = parts[3]
        option_key = "media_url" if source == "main" else "backup_media_url"
        url = str(self.options.get(option_key) or "").strip()
        if not url:
            return {"parse": 0, "msg": "請先設定 ext.%s 再測試播放" % option_key}
        self._absolute_url(url, option_key, https_only=False)

        header_key = "media_headers" if source == "main" else "backup_media_headers"
        headers = self._string_map(self.options.get(header_key), header_key)
        result = {
            "parse": 0,
            "jx": 0,
            "url": url,
            "header": headers,
            "artwork": self._picture(record, "landscape"),
            "desc": "%s・%s" % (record["name"], record["episodes"][episode_index - 1]),
        }

        media_format = str(self.options.get("media_format") or "").strip()
        if media_format:
            result["format"] = media_format

        subtitles = self._subtitles(self.options.get("subtitles"))
        if subtitles:
            result["subs"] = subtitles
        danmaku = self._danmaku(self.options.get("danmaku"))
        if danmaku:
            result["danmaku"] = danmaku
        drm = self._drm(self.options.get("drm"))
        if drm:
            result["drm"] = drm

        if "start_position_ms" in self.options:
            position = self.options["start_position_ms"]
            if isinstance(position, int) and not isinstance(position, bool) and position >= 0:
                result["position"] = position
            else:
                raise ValueError("start_position_ms 必須是大於或等於 0 的整數")
        return result

    def action(self, action):
        if action == "toast":
            return {"msg": "這是 Python action 回傳、由 App 顯示的 Toast"}
        if action == "site_key":
            return {"msg": "目前 Site key：" + str(getattr(self, "siteKey", ""))}
        if action == "request":
            try:
                status, size = self._request()
                return {"msg": "HTTP %s，回應 %s bytes" % (status, size)}
            except Exception as error:
                return {"msg": "請求失敗：" + type(error).__name__}
        if action == "cache_write":
            status = self.setCache(self.cache_key, CACHE_VALUE)
            return {"msg": "已寫入 Python Local" if status == "succeed" else "Python Local 寫入失敗"}
        if action == "cache_read":
            value = self.getCache(self.cache_key)
            return {"msg": str(value) if value is not None else "Python Local 尚無資料"}
        if action == "cache_delete":
            status = self.delCache(self.cache_key)
            return {"msg": "已刪除 Python Local 資料" if status == "succeed" else "Python Local 刪除失敗"}
        return {"msg": "不支援此操作"}

    def manualVideoCheck(self):
        return False

    def isVideoFormat(self, url):
        path = urlsplit(str(url or "")).path.lower()
        return path.endswith((".m3u8", ".mpd", ".mp4", ".mkv", ".flv", ".mp3", ".m4a", ".aac"))

    def destroy(self):
        self.options = {}

    @staticmethod
    def _absolute_url(value, name, https_only):
        try:
            target = urlsplit(str(value))
            allowed = ("https",) if https_only else ("http", "https")
            if target.scheme not in allowed or not target.hostname:
                raise ValueError
            target.port
            return target
        except (TypeError, ValueError):
            protocol = "HTTPS" if https_only else "HTTP(S)"
            raise ValueError("%s 必須是完整 %s 網址" % (name, protocol)) from None

    @staticmethod
    def _origin(target):
        default_port = 443 if target.scheme == "https" else 80
        return target.scheme, target.hostname, target.port or default_port

    @staticmethod
    def _page(items, pg):
        try:
            page = max(1, int(pg))
        except (TypeError, ValueError):
            page = 1
        total = len(items)
        start = (page - 1) * PAGE_SIZE
        return {
            "list": items[start:start + PAGE_SIZE],
            "page": page,
            "pagecount": max(1, (total + PAGE_SIZE - 1) // PAGE_SIZE),
            "limit": PAGE_SIZE,
            "total": total,
        }

    def _filtered_records(self, extend):
        genre = str(extend.get("genre") or "all")
        area = str(extend.get("area") or "all")
        year = str(extend.get("year") or "all")
        records = [
            item for item in CATALOG
            if genre in ("all", item["genre"])
            and area in ("all", item["area"])
            and year in ("all", item["year"])
        ]
        sort = str(extend.get("sort") or "latest")
        if sort == "name":
            records.sort(key=lambda item: item["name"])
        elif sort == "oldest":
            records.sort(key=lambda item: (item["year"], item["id"]))
        else:
            records.sort(key=lambda item: (item["year"], item["id"]), reverse=True)
        return records

    @staticmethod
    def _record(ident):
        return next((item for item in CATALOG if item["id"] == ident), None)

    def _card(self, record, style_name=None, picture_style=None):
        item = {
            "vod_id": "vod/" + record["id"],
            "vod_name": record["name"],
            "vod_pic": self._picture(record, picture_style or style_name or "portrait"),
            "vod_remarks": record["remark"],
            "vod_year": record["year"],
        }
        styles = {
            "portrait": {"type": "rect", "ratio": 0.75},
            "landscape": {"type": "rect", "ratio": 1.78},
            "oval": {"type": "oval", "ratio": 1.0},
            "list": {"type": "list"},
        }
        if style_name in styles:
            item["style"] = styles[style_name].copy()
        return item

    def _picture(self, record, style_name):
        if not self.image_base:
            return ""
        width, height = {
            "landscape": (800, 450),
            "oval": (600, 600),
        }.get(style_name, (600, 800))
        return "%s/%s/%s/%s" % (self.image_base, quote(record["id"], safe=""), width, height)

    def _folder_cards(self):
        items = []
        for genre in ("動畫", "戲劇", "綜藝", "紀錄"):
            items.append(self._folder_card("folder/genre/" + quote(genre, safe=""), genre + "資料夾", "依類型開啟"))
        for area in ("台灣", "日本", "韓國"):
            items.append(self._folder_card("folder/area/" + quote(area, safe=""), area + "資料夾", "依地區開啟"))
        return items

    @staticmethod
    def _folder_card(ident, name, remark):
        return {
            "vod_id": ident,
            "vod_name": name,
            "vod_remarks": remark,
            "vod_tag": "folder",
            "style": {"type": "list"},
        }

    @staticmethod
    def _action_cards():
        return [
            {
                "vod_id": "action/" + action,
                "vod_name": name,
                "vod_remarks": remark,
                "action": action,
                "style": {"type": "list"},
            }
            for action, name, remark in (
                ("toast", "顯示 Toast", "action 回傳 msg，由 App 顯示"),
                ("site_key", "顯示 Site key", "由 Python bridge 注入的 siteKey"),
                ("request", "HTTP 請求", "用 BaseSpider.fetch 顯示狀態"),
                ("cache_write", "寫入 Local", "使用 BaseSpider.setCache 保存短字串"),
                ("cache_read", "讀取 Local", "使用 BaseSpider.getCache 讀取相同 key"),
                ("cache_delete", "刪除 Local", "使用 BaseSpider.delCache 清除資料"),
            )
        ]

    @staticmethod
    def _clickable(kind, name):
        ident = "%s/%s" % (kind, quote(name, safe=""))
        payload = json.dumps(
            {"id": ident, "name": name, "type_flag": "1"},
            ensure_ascii=False,
            separators=(",", ":"),
        )
        return "[a=cr:%s/]%s[/a]" % (payload, name)

    @staticmethod
    def _safe_label(value):
        return str(value or "").replace("$", "＄").replace("#", "＃").strip()

    def _episode_line(self, record, source):
        return "#".join(
            "%s$play/%s/%s/%s" % (self._safe_label(name), record["id"], index, source)
            for index, name in enumerate(record["episodes"], start=1)
        )

    @staticmethod
    def _string_map(value, name):
        if value in (None, ""):
            return {}
        if not isinstance(value, dict):
            raise ValueError(name + " 必須是 JSON 物件")
        result = {}
        for key, item in value.items():
            if item is not None:
                result[str(key)] = str(item)
        return result

    @classmethod
    def _subtitles(cls, value):
        if value in (None, ""):
            return []
        if not isinstance(value, list):
            raise ValueError("subtitles 必須是 JSON 陣列")
        result = []
        for index, item in enumerate(value):
            if not isinstance(item, dict):
                raise ValueError("subtitles[%s] 必須是 JSON 物件" % index)
            url = str(item.get("url") or "").strip()
            if not url:
                continue
            cls._absolute_url(url, "subtitles[%s].url" % index, https_only=False)
            result.append({
                "name": str(item.get("name") or "字幕 %s" % (index + 1)),
                "url": url,
                "lang": str(item.get("lang") or ""),
                "format": str(item.get("format") or ""),
            })
        return result

    @classmethod
    def _danmaku(cls, value):
        if value in (None, ""):
            return []
        if isinstance(value, str):
            cls._absolute_url(value, "danmaku", https_only=False)
            return [{"name": "彈幕", "url": value}]
        if not isinstance(value, list):
            raise ValueError("danmaku 必須是網址字串或 JSON 陣列")
        result = []
        for index, item in enumerate(value):
            if isinstance(item, str):
                name, url = "彈幕 %s" % (index + 1), item
            elif isinstance(item, dict):
                name = str(item.get("name") or "彈幕 %s" % (index + 1))
                url = str(item.get("url") or "")
            else:
                raise ValueError("danmaku[%s] 必須是網址或 JSON 物件" % index)
            url = url.strip()
            if not url:
                continue
            cls._absolute_url(url, "danmaku[%s].url" % index, https_only=False)
            result.append({"name": name, "url": url})
        return result

    @classmethod
    def _drm(cls, value):
        if value in (None, "", {}):
            return None
        if not isinstance(value, dict):
            raise ValueError("drm 必須是 JSON 物件")
        key = str(value.get("key") or "").strip()
        drm_type = str(value.get("type") or "").strip().lower()
        if not key or drm_type not in ("widevine", "playready", "clearkey"):
            raise ValueError("drm 需要 key，type 必須是 widevine、playready 或 clearkey")
        cls._absolute_url(key, "drm.key", https_only=False)
        return {
            "key": key,
            "type": drm_type,
            "forceKey": bool(value.get("forceKey", False)),
            "header": cls._string_map(value.get("header"), "drm.header"),
        }

    def _request(self):
        """用 Pyramid 內建的 requests 抓 request_url，不需要主 app 的 Java 類別。"""
        headers = self._string_map(self.options.get("request_headers"), "request_headers")
        if not any(key.lower() == "user-agent" for key in headers):
            headers["User-Agent"] = USER_AGENT
        response = self.fetch(self.request_url, headers=headers, timeout=REQUEST_TIMEOUT_SECONDS)
        try:
            payload = response.content or b""
            return response.status_code, len(payload)
        finally:
            close = getattr(response, "close", None)
            if callable(close):
                close()

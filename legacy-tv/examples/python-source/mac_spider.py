"""Legacy TV / Pyramid Python 點播爬蟲：真實「蘋果CMS(MacCMS) provide/vod」站點。

site.ext 範例（JSON 物件或 JSON 字串）：

{
  "api": "https://api.guangsuapi.com/api.php/provide/vod/",
  "name": "苹果CMS-光速",
  "headers": {"User-Agent": "Mozilla/5.0"},
  "play_header": {"Referer": "https://api.guangsuapi.com/"}
}

- api 必填：MacCMS 的 provide/vod（或 inc/apijson.php）介面；換站點只改這一個值。
- 分類：ac=class；列表：ac=videolist（可帶 t/class/area/year/by/pg）；
  搜尋：ac=videolist&wd=關鍵字；詳情：ac=videolist&ids=ID。
- 播放：MacCMS 的 vod_play_from / vod_play_url 已是 app 要的格式
  （多線以 $$$ 分隔、多集以 # 分隔、每集「名稱$播放值」），直接回傳。
- Chaquopy 12 / Python 3.8：不使用 3.9+ 語法。
"""

import json
import re
from urllib.parse import urlsplit

from base.spider import Spider as BaseSpider

DEFAULT_API = "https://api.guangsuapi.com/api.php/provide/vod/"
DEFAULT_UA = (
    "Mozilla/5.0 (Linux; Android 4.2.2; TV) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
)
REQUEST_TIMEOUT = 15
TAG_RE = re.compile(r"<[^>]+>")
MEDIA_RE = re.compile(r"""https?://[^"'\\\s<>]+?\.(?:m3u8|mp4|mkv|flv)(?:\?[^"'\\\s<>]*)?""", re.I)
RELATIVE_MEDIA_RE = re.compile(r"""["'](/[^"'\\\s<>]*?\.(?:m3u8|mp4|mkv|flv)(?:\?[^"'\\\s<>]*)?)["']""", re.I)


class Spider(BaseSpider):
    def init(self, extend=""):
        options = self._options(extend)
        self.options = options
        self.api = str(options.get("api") or DEFAULT_API).strip()
        headers = options.get("headers")
        self.headers = {"User-Agent": DEFAULT_UA}
        if isinstance(headers, dict):
            self.headers.update({str(k): str(v) for k, v in headers.items() if v is not None})
        play_header = options.get("play_header")
        self.play_header = dict(self.headers)
        if isinstance(play_header, dict):
            self.play_header.update({str(k): str(v) for k, v in play_header.items() if v is not None})
        self.site_key = str(getattr(self, "siteKey", "") or "default")

    def getName(self):
        return str(self.options.get("name") or "苹果CMS")

    def homeContent(self, filter):
        data = self._api({"ac": "class"})
        classes = []
        seen = set()
        for item in data.get("class") or []:
            tid = str(item.get("type_id") or "").strip()
            name = str(item.get("type_name") or "").strip()
            if not tid or not name or tid in seen:
                continue
            seen.add(tid)
            classes.append({"type_id": tid, "type_name": name})
        return {"class": classes}

    def homeVideoContent(self):
        data = self._api({"ac": "videolist", "pg": "1"})
        return {"list": [self._card(i) for i in (data.get("list") or [])]}

    def categoryContent(self, tid, pg, filter, extend):
        extend = extend if isinstance(extend, dict) else {}
        params = {"ac": "videolist", "t": str(tid), "pg": str(pg)}
        for key in ("class", "area", "year", "by", "lang"):
            value = extend.get(key)
            if value not in (None, "", "all"):
                params[key] = str(value)
        return self._page(self._api(params))

    def searchContent(self, key, quick, pg="1"):
        query = str(key or "").strip()
        if not query:
            return {"list": [], "page": 1, "pagecount": 1, "limit": 0, "total": 0}
        return self._page(self._api({"ac": "videolist", "wd": query, "pg": str(pg)}))

    def detailContent(self, ids):
        ident = str(ids[0] if ids else "").strip()
        if not ident:
            return {"list": []}
        data = self._api({"ac": "videolist", "ids": ident})
        items = data.get("list") or []
        if not items:
            return {"list": []}
        return {"list": [self._detail(items[0])]}

    def playerContent(self, flag, id, vipFlags):
        url = str(id or "").strip()
        if not url:
            return {"parse": 1, "url": "", "header": self.play_header}
        if self.isVideoFormat(url):
            return {"parse": 0, "jx": 0, "url": url, "header": self.play_header}
        media = self._extract_media(url)
        if media:
            return {"parse": 0, "jx": 0, "url": media, "header": self.play_header}
        # 取不到直链時交給 app 的解析/嗅探（parse=1）。
        return {"parse": 1, "url": url, "header": self.play_header}

    @staticmethod
    def _absolute(base, path):
        if path.startswith("http"):
            return path
        parts = urlsplit(base)
        return "%s://%s%s" % (parts.scheme, parts.netloc, path)

    def _extract_media(self, url):
        """MacCMS 常見：播放頁內嵌 m3u8，或 /play/<id> 對應 /play/<id>/index.m3u8。"""
        html = ""
        try:
            rsp = self.fetch(url, headers=self.play_header, timeout=REQUEST_TIMEOUT)
            html = (rsp.text or "").replace("\\/", "/")
        except Exception:
            html = ""
        if html:
            match = MEDIA_RE.search(html)
            if match:
                return match.group(0)
            match = RELATIVE_MEDIA_RE.search(html)
            if match:
                return self._absolute(url, match.group(1))
        if not re.search(r"/play/[^/?#]+/?$", url):
            return ""
        candidate = url.rstrip("/") + "/index.m3u8"
        try:
            rsp = self.fetch(candidate, headers=self.play_header, timeout=REQUEST_TIMEOUT)
            text = (rsp.text or "")[:128]
            if "#EXTM3U" in text:
                return candidate
        except Exception:
            pass
        return ""

    def isVideoFormat(self, url):
        path = str(url or "").split("?")[0].lower()
        return path.endswith((".m3u8", ".mp4", ".mkv", ".flv", ".mpd", ".ts"))

    def manualVideoCheck(self):
        return False

    def action(self, action):
        if action == "toast":
            return {"msg": "苹果CMS：%s\n%s" % (self.site_key, self.api)}
        if action == "site_key":
            return {"msg": "Site key：" + self.site_key}
        return {"msg": "不支援此操作"}

    def liveContent(self, url):
        return []

    def localProxy(self, param):
        return None

    # ------------------------------------------------------------------ tools
    @staticmethod
    def _options(extend):
        if isinstance(extend, dict):
            return extend
        if not extend:
            return {}
        try:
            data = json.loads(extend)
        except Exception:
            return {}
        return data if isinstance(data, dict) else {}

    def _api(self, params):
        rsp = self.fetch(self.api, params=params, headers=self.headers, timeout=REQUEST_TIMEOUT)
        text = rsp.text
        data = json.loads(text)
        code = data.get("code")
        if code not in (1, "1", None):
            raise RuntimeError("MacCMS code=%s msg=%s" % (code, data.get("msg")))
        return data

    def _page(self, data):
        items = [self._card(i) for i in (data.get("list") or [])]
        page = self._int(data.get("page"), 1)
        pagecount = self._int(data.get("pagecount"), 1)
        limit = self._int(data.get("limit"), len(items))
        total = self._int(data.get("total"), len(items))
        return {
            "list": items,
            "page": max(1, page),
            "pagecount": max(1, pagecount),
            "limit": max(0, limit),
            "total": max(0, total),
        }

    @staticmethod
    def _int(value, fallback):
        try:
            return int(value)
        except (TypeError, ValueError):
            return fallback

    def _card(self, item):
        return {
            "vod_id": str(item.get("vod_id") or ""),
            "vod_name": str(item.get("vod_name") or ""),
            "vod_pic": str(item.get("vod_pic") or "").strip(),
            "vod_remarks": str(item.get("vod_remarks") or item.get("vod_note") or ""),
            "vod_year": str(item.get("vod_year") or ""),
            "vod_area": str(item.get("vod_area") or ""),
            "type_name": str(item.get("type_name") or ""),
        }

    def _detail(self, item):
        card = self._card(item)
        card.update({
            "type_name": str(item.get("type_name") or ""),
            "vod_year": str(item.get("vod_year") or ""),
            "vod_area": str(item.get("vod_area") or ""),
            "vod_lang": str(item.get("vod_lang") or ""),
            "vod_actor": str(item.get("vod_actor") or ""),
            "vod_director": str(item.get("vod_director") or ""),
            "vod_content": TAG_RE.sub("", str(item.get("vod_content") or "")).strip(),
            "vod_play_from": str(item.get("vod_play_from") or ""),
            "vod_play_url": str(item.get("vod_play_url") or ""),
        })
        return card

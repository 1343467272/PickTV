'use strict';

const { AppError, clone, truncate } = require('./util');
const { parseExt, rewriteForClient, rewriteForPlayer } = require('./source-manager');

function str(value) {
  if (value === undefined || value === null) return '';
  return typeof value === 'string' ? value : String(value);
}

function normalizeFullWidth(text) {
  return String(text == null ? '' : text)
    .replace(/＆/g, '&')
    .replace(/＝/g, '=')
    .replace(/＄/g, '$')
    .replace(/＃/g, '#');
}

function decodeEntities(text) {
  return String(text == null ? '' : text)
    .replace(/&nbsp;/gi, ' ')
    .replace(/&amp;/gi, '&')
    .replace(/&lt;/gi, '<')
    .replace(/&gt;/gi, '>')
    .replace(/&quot;/gi, '"')
    .replace(/&#39;|&apos;/gi, "'")
    .replace(/&#(\d+);/g, (m, code) => {
      const n = Number(code);
      return Number.isFinite(n) && n > 0 && n < 0x110000 ? String.fromCodePoint(n) : m;
    })
    .replace(/&#x([0-9a-f]+);/gi, (m, code) => {
      const n = parseInt(code, 16);
      return Number.isFinite(n) && n > 0 && n < 0x110000 ? String.fromCodePoint(n) : m;
    });
}

function cleanHtmlText(value) {
  let text = str(value);
  if (!text) return '';
  text = text
    .replace(/<\s*br\s*\/?>/gi, '\n')
    .replace(/<\s*\/\s*p\s*>/gi, '\n')
    .replace(/<\s*p[^>]*>/gi, '')
    .replace(/<\s*\/\s*div\s*>/gi, '\n')
    .replace(/<[^>]+>/g, '');
  text = decodeEntities(text);
  return text.replace(/\r/g, '').replace(/[ \t]+\n/g, '\n').replace(/\n{3,}/g, '\n\n').trim();
}

function normalizeHeader(input) {
  let value = input;
  if (typeof value === 'string') {
    try { value = JSON.parse(value); } catch (e) { value = null; }
  }
  if (!value || typeof value !== 'object' || Array.isArray(value)) return {};
  const out = {};
  for (const [key, entry] of Object.entries(value)) {
    if (!key || entry === undefined || entry === null) continue;
    const name = String(key).trim();
    if (!name || /[\r\n]/.test(name)) continue;
    const val = String(entry).replace(/[\r\n]+/g, ' ').trim();
    if (!val) continue;
    out[name] = val;
    if (Object.keys(out).length >= 50) break;
  }
  return out;
}

function normalizeVod(item, port) {
  if (!item || typeof item !== 'object') return null;
  const rawPic = str(item.vod_pic ?? item.vod_pic_thumb ?? item.pic ?? item.cover ?? '');
  const vodId = str(item.vod_id ?? item.id ?? item.vodId ?? '');
  return {
    vod_id: vodId,
    vod_name: str(item.vod_name ?? item.name ?? item.title ?? ''),
    vod_pic: rewriteForClient(rawPic, port),
    vod_pic_raw: rawPic,
    vod_remarks: str(item.vod_remarks ?? item.remarks ?? item.note ?? ''),
    type_name: str(item.type_name ?? item.typeName ?? ''),
    vod_year: str(item.vod_year ?? item.year ?? ''),
    vod_area: str(item.vod_area ?? item.area ?? ''),
    vod_actor: str(item.vod_actor ?? item.actor ?? ''),
    vod_director: str(item.vod_director ?? item.director ?? ''),
    vod_content: cleanHtmlText(item.vod_content ?? item.des ?? item.content ?? item.vod_blurb ?? ''),
    vod_lang: str(item.vod_lang ?? item.lang ?? ''),
    vod_score: str(item.vod_score ?? item.score ?? ''),
  };
}

function normalizeHome(raw, port) {
  const doc = raw && typeof raw === 'object' ? raw : {};
  const classes = [];
  const inputClasses = Array.isArray(doc.class) ? doc.class : Array.isArray(doc.classes) ? doc.classes : [];
  for (const entry of inputClasses) {
    if (!entry || typeof entry !== 'object') continue;
    const id = str(entry.type_id ?? entry.id ?? entry.typeId ?? '');
    const name = str(entry.type_name ?? entry.name ?? entry.typeName ?? id);
    if (!id) continue;
    classes.push({ id, name: name || id, flag: str(entry.type_flag ?? entry.flag ?? '') });
  }
  const list = (Array.isArray(doc.list) ? doc.list : []).map((item) => normalizeVod(item, port)).filter(Boolean);
  const filters = doc.filters && typeof doc.filters === 'object' && !Array.isArray(doc.filters) ? doc.filters : {};
  return { classes, filters, list };
}

function toNumber(value, fallback) {
  const num = Number(value);
  return Number.isFinite(num) ? num : fallback;
}

function normalizeCategory(raw, port) {
  const doc = raw && typeof raw === 'object' ? raw : {};
  const list = (Array.isArray(doc.list) ? doc.list : []).map((item) => normalizeVod(item, port)).filter(Boolean);
  return {
    page: toNumber(doc.page, 1),
    pagecount: toNumber(doc.pagecount ?? doc.pageCount ?? doc.pages, 1),
    limit: toNumber(doc.limit, list.length),
    total: toNumber(doc.total, 0),
    list,
  };
}

function normalizeSearch(raw, port) {
  const doc = raw && typeof raw === 'object' ? raw : {};
  const list = (Array.isArray(doc.list) ? doc.list : []).map((item) => normalizeVod(item, port)).filter(Boolean);
  return {
    page: toNumber(doc.page, 1),
    pagecount: toNumber(doc.pagecount ?? doc.pageCount ?? doc.pages, 1),
    list,
  };
}

/** Parse one `$$$` group of episodes: `名称$id#名称$id...` */
function parseEpisodes(group) {
  const text = normalizeFullWidth(str(group));
  if (!text.trim()) return [];
  const episodes = [];
  const parts = text.split('#');
  for (let i = 0; i < parts.length; i++) {
    const part = parts[i].trim();
    if (!part) continue;
    const index = part.indexOf('$');
    let name;
    let id;
    if (index >= 0) {
      name = part.slice(0, index).trim();
      id = part.slice(index + 1).trim();
    } else {
      name = '';
      id = part;
    }
    if (!name) name = `第${episodes.length + 1}集`;
    if (!id) continue;
    episodes.push({ name, id });
  }
  return episodes;
}

function splitPlayFlags(from, urlStr) {
  const fromText = normalizeFullWidth(str(from));
  const urlText = normalizeFullWidth(str(urlStr));
  const froms = fromText ? fromText.split('$$$') : [];
  const groups = urlText ? urlText.split('$$$') : [];
  const count = Math.max(froms.length, groups.length);
  const flags = [];
  for (let i = 0; i < count; i++) {
    const name = str(froms[i]).trim() || `线路${i + 1}`;
    const episodes = parseEpisodes(groups[i] || '');
    if (!episodes.length) continue;
    flags.push({ name, episodes });
  }
  return flags;
}

function normalizeDetail(raw, port) {
  if (!raw || typeof raw !== 'object') throw new AppError('详情数据格式无效', 502);
  let item = null;
  if (Array.isArray(raw.list) && raw.list.length) item = raw.list[0];
  else if (!Array.isArray(raw.list) && (raw.vod_id || raw.vod_name || raw.vod_play_url || raw.vod_play_from)) item = raw;
  if (!item || typeof item !== 'object') throw new AppError('未获取到影片详情', 404);
  const vod = normalizeVod(item, port);
  if (!vod.vod_id && raw.vod_id) vod.vod_id = str(raw.vod_id);
  const from = item.vod_play_from !== undefined ? item.vod_play_from : raw.vod_play_from;
  const url = item.vod_play_url !== undefined ? item.vod_play_url : raw.vod_play_url;
  const flags = splitPlayFlags(from, url);
  return { vod, flags };
}

function normalizeSubs(input, port) {
  if (!Array.isArray(input)) return [];
  const out = [];
  for (const entry of input) {
    if (!entry || typeof entry !== 'object') continue;
    const url = rewriteForPlayer(str(entry.url ?? entry.link ?? ''), port);
    if (!/^https?:\/\//i.test(url) && !url.startsWith('/')) continue;
    out.push({
      name: str(entry.name ?? entry.title ?? '字幕'),
      lang: str(entry.lang ?? entry.language ?? ''),
      url,
      format: str(entry.format ?? ''),
    });
    if (out.length >= 30) break;
  }
  return out;
}

function looksLikeDirectMedia(url) {
  const value = String(url || '').toLowerCase();
  if (!/^https?:\/\//.test(value) && !value.startsWith('/')) return false;
  if (/\.(m3u8|mp4|flv|mkv|ts|mpd|webm|mov|avi|m4v|mp3|m4a|aac)(\?|#|$)/.test(value)) return true;
  if (/\/(proxy|play|live)\b.*(m3u8|flv|mp4)/.test(value)) return true;
  return false;
}

function normalizePlay(raw, port, { siteHeader } = {}) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) throw new AppError('播放解析结果格式无效', 502);
  const message = str(raw.msg ?? raw.message ?? '');
  let url = str(raw.url ?? raw.playUrl ?? '');
  if (!url) {
    if (message) throw new AppError(message, 502);
    throw new AppError('播放地址为空', 502);
  }
  const parse = toNumber(raw.parse, 0);
  let header = normalizeHeader(raw.header ?? raw.headers);
  if (!Object.keys(header).length && siteHeader) header = normalizeHeader(siteHeader);
  let extra = {};
  if (raw.extra && typeof raw.extra === 'object' && !Array.isArray(raw.extra)) extra = raw.extra;
  let danmaku = null;
  if (raw.danmaku && typeof raw.danmaku === 'object') {
    danmaku = clone(raw.danmaku);
    if (typeof danmaku.url === 'string') danmaku.url = rewriteForPlayer(danmaku.url, port);
  }
  return {
    url: rewriteForPlayer(url, port),
    parse,
    header,
    format: str(raw.format ?? ''),
    extra,
    subs: normalizeSubs(raw.subs, port),
    danmaku,
    msg: message,
    jx: raw.jx === undefined ? null : raw.jx,
    rawUrl: url,
  };
}

class Spider {
  constructor(sourceManager) {
    this.sm = sourceManager;
    this.detailCache = new Map();
  }

  invalidate() {
    this.detailCache.clear();
  }

  getSites() {
    return this.sm.getSites();
  }

  requireSite(siteKey) {
    const key = String(siteKey == null ? '' : siteKey).trim();
    if (!key) throw new AppError('缺少站点参数');
    const site = this.sm.getSites().find((entry) => entry.key === key);
    if (!site) throw new AppError(`未找到站点：${key}`, 404);
    return site;
  }

  async call(site, method, body, { timeout = 30000, signal } = {}) {
    if (!this.sm.getActivePort()) throw new AppError('Node 点播源未运行', 503);
    const basePath = site.api.replace(/\/+$/, '');
    const initBody = { ext: parseExt(site.ext) };
    await this.sm.nodeRequest('POST', `${basePath}/init`, initBody, { timeout: 20000, signal });
    try {
      return await this.sm.nodeRequest('POST', `${basePath}/${method}`, body || {}, { timeout, signal });
    } catch (error) {
      if (method === 'homeVod' && (error.upstreamStatus === 404 || error.upstreamStatus === 405)) {
        return this.sm.nodeRequest('POST', `${basePath}/home`, body || {}, { timeout, signal });
      }
      throw error;
    }
  }

  async home(siteKey, { filter = true } = {}) {
    const site = this.requireSite(siteKey);
    const port = this.sm.getActivePort();
    const raw = await this.call(site, 'home', { filter: !!filter }, { timeout: 30000 });
    return normalizeHome(raw, port);
  }

  async homeVod(siteKey) {
    const site = this.requireSite(siteKey);
    const port = this.sm.getActivePort();
    const raw = await this.call(site, 'homeVod', {}, { timeout: 30000 });
    return { list: (Array.isArray(raw && raw.list) ? raw.list : []).map((item) => normalizeVod(item, port)).filter(Boolean) };
  }

  async category(siteKey, { tid, page = 1, filter = false, extend = {} } = {}) {
    const site = this.requireSite(siteKey);
    const port = this.sm.getActivePort();
    const body = {
      id: String(tid == null ? '' : tid),
      page: String(page == null ? 1 : page),
      filter: !!filter,
      extend: extend && typeof extend === 'object' ? extend : {},
    };
    const raw = await this.call(site, 'category', body, { timeout: 30000 });
    return normalizeCategory(raw, port);
  }

  async detail(siteKey, id, { fresh = false } = {}) {
    const site = this.requireSite(siteKey);
    const vodId = String(id == null ? '' : id);
    if (!vodId) throw new AppError('缺少影片 ID');
    const cacheKey = `${siteKey}|${vodId}`;
    const cached = this.detailCache.get(cacheKey);
    if (!fresh && cached && Date.now() - cached.at < 5 * 60 * 1000) return clone(cached.data);
    const port = this.sm.getActivePort();
    const raw = await this.call(site, 'detail', { id: vodId }, { timeout: 30000 });
    const result = normalizeDetail(raw, port);
    if (result.vod.vod_id === '') result.vod.vod_id = vodId;
    if (result.flags.length) {
      this.detailCache.set(cacheKey, { at: Date.now(), data: clone(result) });
      if (this.detailCache.size > 200) {
        const oldest = this.detailCache.keys().next().value;
        this.detailCache.delete(oldest);
      }
    } else {
      // 空线路可能只是上游网盘临时解析失败：不缓存，避免 5 分钟内一直显示“无播放源”
      this.detailCache.delete(cacheKey);
    }
    return result;
  }

  async search(site, { key, quick = false, page = '1' }, { timeout = 20000, signal } = {}) {
    const port = this.sm.getActivePort();
    const raw = await this.call(site, 'search', { key: String(key), quick: !!quick, page: String(page) }, { timeout, signal });
    return normalizeSearch(raw, port);
  }

  /**
   * 聚合搜索全部站点。
   * 桌面端并发上限 32（安卓为 12），单站点 10s、整体 15s 超时保护，避免少数失效/卡死站点拖慢整体；
   * 支持 onStart/onResult 回调做渐进式返回（先返回的站点先展示），也可整体 cancel（signal）。
   */
  async searchAll({
    key, quick = false, page = '1', siteKeys = null,
    concurrency = 32, perSiteTimeout = 10000, totalTimeout = 15000,
    onStart = null, onResult = null, signal = null,
  } = {}) {
    const keyword = String(key == null ? '' : key).trim();
    if (!keyword) throw new AppError('请输入搜索关键词');
    const allSites = this.sm.getSites();
    let candidates;
    if (Array.isArray(siteKeys) && siteKeys.length) {
      const byKey = new Map(allSites.map((site) => [site.key, site]));
      candidates = siteKeys.map((siteKey) => byKey.get(siteKey)).filter(Boolean);
    } else {
      candidates = allSites.filter((site) => site.enabled && site.searchable && site.kind !== 'live' && (!quick || site.quickSearch));
    }
    const total = candidates.length;
    if (typeof onStart === 'function') {
      try { onStart({ total, totalSites: total, keyword, quick: !!quick }); } catch (e) { /* ignore listener errors */ }
    }

    const controller = new AbortController();
    let abortedByCaller = false;
    let abortedByTimeout = false;
    const onExternalAbort = () => { abortedByCaller = true; controller.abort(); };
    if (signal) {
      if (signal.aborted) { abortedByCaller = true; controller.abort(); }
      else signal.addEventListener('abort', onExternalAbort, { once: true });
    }
    const totalTimer = totalTimeout > 0
      ? setTimeout(() => { abortedByTimeout = true; controller.abort(); }, totalTimeout)
      : null;
    if (totalTimer && totalTimer.unref) totalTimer.unref();

    const results = new Array(total);
    let cursor = 0;
    let completed = 0;
    const record = (index, entry) => {
      results[index] = entry;
      completed++;
      if (typeof onResult === 'function') {
        try { onResult(entry, { completed, total, index }); } catch (e) { /* ignore listener errors */ }
      }
    };
    const worker = async () => {
      while (cursor < total) {
        const index = cursor++;
        const site = candidates[index];
        if (controller.signal.aborted) {
          record(index, {
            siteKey: site.key, siteName: site.name, page: 1, pagecount: 1, list: [],
            error: (abortedByTimeout && !abortedByCaller) ? '搜索超时' : '搜索已取消',
          });
          continue;
        }
        try {
          const data = await this.search(site, { key: keyword, quick, page }, { timeout: perSiteTimeout, signal: controller.signal });
          record(index, {
            siteKey: site.key, siteName: site.name, page: data.page, pagecount: data.pagecount,
            list: data.list.slice(0, 60), error: '',
          });
        } catch (error) {
          const canceled = controller.signal.aborted;
          let message;
          if (canceled && !abortedByCaller) {
            message = '搜索超时';
          } else if (canceled && abortedByCaller) {
            message = '搜索已取消';
          } else {
            message = truncate(error.message || String(error), 200);
          }
          record(index, { siteKey: site.key, siteName: site.name, page: 1, pagecount: 1, list: [], error: message });
        }
      }
    };
    try {
      const workers = [];
      for (let i = 0; i < Math.min(Math.max(1, concurrency), Math.max(1, total)); i++) workers.push(worker());
      await Promise.all(workers);
    } finally {
      if (totalTimer) clearTimeout(totalTimer);
      if (signal) {
        try { signal.removeEventListener('abort', onExternalAbort); } catch (e) { /* ignore */ }
      }
    }
    return { keyword, quick: !!quick, results, aborted: controller.signal.aborted, timedOut: abortedByTimeout && !abortedByCaller };
  }

  async play(siteKey, flag, episodeId, { flags = [] } = {}) {
    const site = this.requireSite(siteKey);
    const port = this.sm.getActivePort();
    const body = { flag: String(flag == null ? '' : flag), id: String(episodeId == null ? '' : episodeId), flags: Array.isArray(flags) ? flags : [] };
    const raw = await this.call(site, 'play', body, { timeout: 60000 });
    return normalizePlay(raw, port, { siteHeader: site.header });
  }

  async action(siteKey, action) {
    const site = this.requireSite(siteKey);
    const raw = await this.call(site, 'action', { args: [action] }, { timeout: 20000 });
    return raw;
  }
}

module.exports = {
  Spider,
  normalizeVod,
  normalizeHome,
  normalizeCategory,
  normalizeSearch,
  normalizeDetail,
  normalizePlay,
  normalizeSubs,
  normalizeHeader,
  parseEpisodes,
  splitPlayFlags,
  normalizeFullWidth,
  cleanHtmlText,
  decodeEntities,
  looksLikeDirectMedia,
  normalizeFullWidthText: normalizeFullWidth,
};

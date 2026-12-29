'use strict';
// 内部站点解析器：通过 PeekPro 自己配置的内部 CatVod/T4 蜘蛛运行时
// （如 wexfnw/CatVodSpiderios，本机 9988）把 room 媒体的 siteKey/vodId
// 解析为真实播放地址 + 请求头 —— 即「直接用软件内部的站点资源」。
// 协议（已实测）：POST http://127.0.0.1:<port>/spider/<key>/<type>/<action>
//   action: detail {ids:[vodId]} -> {list:[{vod_play_from,vod_play_url,...}]}
//           play  {flag,url,ids,...} -> {url, header}
//   /config (GET) -> {video:{sites:[{key,name,api,type,...}]}}
const http = require('http');
const fs = require('fs');
const path = require('path');

const DEFAULT_TIMEOUT_MS = 12000;
const SITES_TTL_MS = 60000;

function postJson(port, pathname, body, timeoutMs = DEFAULT_TIMEOUT_MS) {
  return new Promise((resolve, reject) => {
    const data = Buffer.from(JSON.stringify(body || {}));
    const req = http.request({
      hostname: '127.0.0.1', port, path: pathname, method: 'POST',
      headers: { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': data.length },
    }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        const text = Buffer.concat(chunks).toString('utf8');
        let json = null;
        try { json = text ? JSON.parse(text) : null; } catch (e) { json = null; }
        resolve({ status: res.statusCode, text, json });
      });
    });
    req.setTimeout(timeoutMs, () => req.destroy(new Error('timeout')));
    req.on('error', reject);
    req.write(data);
    req.end();
  });
}

function getJson(port, pathname, timeoutMs = 3000) {
  return new Promise((resolve, reject) => {
    const req = http.request({ hostname: '127.0.0.1', port, path: pathname, method: 'GET' }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        const text = Buffer.concat(chunks).toString('utf8');
        let json = null;
        try { json = text ? JSON.parse(text) : null; } catch (e) { json = null; }
        resolve({ status: res.statusCode, text, json });
      });
    });
    req.setTimeout(timeoutMs, () => req.destroy(new Error('timeout')));
    req.on('error', reject);
    req.end();
  });
}

class Resolver {
  constructor({ peekproDir, spiderPort, cacheTtlMs }) {
    this.peekproDir = peekproDir || '';
    this.port = Number(spiderPort) || 0;      // 显式端口（PEEKPRO_SPIDER_PORT）
    this.sites = null;                          // [{key,name,api,type}]
    this.sitesAt = 0;
    this.cacheTtl = cacheTtlMs || 5 * 60 * 1000;
    this.cache = new Map();                     // cacheKey -> entry
    this.inflight = new Map();                   // cacheKey -> Promise（并发去重）
    this.discoveryError = null;
    this.sitesError = null;
  }

  // ---------- 内部服务发现（异步） ----------
  async discoverPort() {
    if (this.port) return this.port;
    if (this._discovering) return this._discovering;
    this._discovering = (async () => {
      const configRoot = path.join(this.peekproDir, 'data', 'cache', 'nodejs_config');
      let dirs = [];
      try { dirs = fs.readdirSync(configRoot, { withFileTypes: true }).filter(d => d.isDirectory()).map(d => path.join(configRoot, d.name)); }
      catch (e) { dirs = []; }
      for (const dir of dirs) {
        const portFile = path.join(dir, 'server_port.txt');
        let p = 0;
        try { p = Number(String(fs.readFileSync(portFile, 'utf8')).trim()); } catch (e) { continue; }
        if (!p || p <= 0) continue;
        try {
          const r = await getJson(p, '/health', 2000);
          if (r && r.json && typeof r.json.name === 'string' && /catvodspider/i.test(r.json.name)) {
            this.port = p;
            this.discoveryError = null;
            return p;
          }
        } catch (e) { /* 该端口不是目标运行时 */ }
      }
      this.discoveryError = '未发现内部 CatVod 运行时（' + (configRoot || '') + '）';
      return 0;
    })().finally(() => { this._discovering = null; });
    return this._discovering;
  }

  async ensureSites() {
    const port = await this.discoverPort();
    if (!port) return null;
    if (this.sites && Date.now() - this.sitesAt < SITES_TTL_MS) return this.sites;
    try {
      const r = await getJson(port, '/config', 5000);
      const sites = r && r.json && Array.isArray(r.json.video && r.json.video.sites) ? r.json.video.sites : null;
      if (!sites) { this.sitesError = '内部 /config 未返回站点列表'; return null; }
      this.sites = sites;
      this.sitesAt = Date.now();
      this.sitesError = null;
      return sites;
    } catch (e) {
      this.sitesError = '读取内部站点列表失败: ' + e.message;
      return null;
    }
  }

  siteFor(siteKey) {
    if (!this.sites) return null;
    return this.sites.find((s) => s.key === siteKey) || null;
  }

  apiPathFor(site) {
    // api 形如 /spider/<key>/<type>，可能缺 type
    const api = site.api || ('/spider/' + (site.key || '').replace(/^nodejs_/, '') + '/3');
    return (api.startsWith('/') ? api : '/' + api).replace(/\/+$/, '');
  }

  cacheKey(media, index) {
    return (media.siteKey || '?') + '|' + (media.vodId || '?') + '|' + (index == null ? '_' : index);
  }

  // ---------- 解析 ----------
  // 返回 {ok, url, headers, episodes, title, siteName, error}
  async resolve(media, episodeIndex = 0) {
    const inflightKey = (media && (media.siteKey || media.url || '')) + '|' + (media && media.vodId || '') + '|' + (Number.isFinite(episodeIndex) ? episodeIndex : 0);
    if (this.inflight.has(inflightKey)) {
      try { return await this.inflight.get(inflightKey); } catch (e) { /* 透传 */ }
    }
    const task = this._resolve(media, episodeIndex);
    this.inflight.set(inflightKey, task);
    try { return await task; } finally { this.inflight.delete(inflightKey); }
  }

  async _resolve(media, episodeIndex = 0) {
    if (media && typeof media.url === 'string' && media.url !== '') {
      return { ok: true, source: 'direct', url: media.url, headers: normalizeHeaders(media.httpHeaders), episodes: Array.isArray(media.episodes) ? media.episodes : null, title: media.title || media.vodName };
    }
    if (!media || !media.siteKey || !media.vodId) {
      return { ok: false, error: '缺少 siteKey/vodId，无法使用内部站点解析' };
    }
    const port = await this.discoverPort();
    if (!port) return { ok: false, error: this.discoveryError || '内部 CatVod 运行时不可用' };
    const sites = await this.ensureSites();
    const site = sites ? this.siteFor(media.siteKey) : null;
    if (!site) {
      return { ok: false, error: '内部站点未配置: ' + media.siteKey + '（请先在 PeekPro 中启用该站点）' };
    }
    const api = this.apiPathFor(site);
    const idx = Number.isFinite(episodeIndex) ? Math.max(0, episodeIndex) : 0;

    const key = this.cacheKey(media, idx);
    const cached = this.cache.get(key);
    if (cached && Date.now() - cached.at < this.cacheTtl) {
      return cached.ok ? { ok: true, source: 'internal', url: cached.url, headers: cached.headers, episodes: cached.episodes, title: cached.title, siteName: site.name, rawEpisodes: cached.rawEpisodes } : { ok: false, error: cached.error };
    }

    let detail = null;
    try {
      const r = await postJson(port, api + '/detail', { id: media.vodId, ids: [media.vodId], vod_id: media.vodId, ids2: [media.vodId], pg: 1 });
      detail = r.json && r.json.list && r.json.list.length ? r.json.list[0] : null;
    } catch (e) {
      detail = null;
      const err = '内部 detail 失败: ' + e.message;
      this.cache.set(key, { ok: false, error: err, at: Date.now() });
      return { ok: false, error: err };
    }
    if (!detail) {
      const err = '内部站点无该影片（detail 为空）: ' + media.siteKey + '/' + media.vodId;
      this.cache.set(key, { ok: false, error: err, at: Date.now() });
      return { ok: false, error: err };
    }

    // 解析选集：vod_play_url 形如 "第1集$url1#第2集$url2"
    const from = detail.vod_play_from || 'peekpro';
    const rawUrls = String(detail.vod_play_url || '');
    const episodes = [];
    if (rawUrls) {
      for (const seg of rawUrls.split('#')) {
        const pair = seg.split('$');
        episodes.push({ name: pair[0] || ('第' + (episodes.length + 1) + '集'), url: pair.slice(1).join('$') });
      }
    } else if (detail.vod_url) {
      episodes.push({ name: '正片', url: String(detail.vod_url) });
    }
    const ep = episodes[idx] || episodes[0] || { name: '', url: '' };

    // play 解析（多形态电池：不同站点脚本读取的字段不同）
    let playUrl = '';
    let playHeader = null;
    const epUrl = ep && ep.url ? ep.url : '';
    if (!epUrl) {
      const err = '该影片没有可解析的选集地址: ' + (site.name || media.siteKey);
      this.cache.set(key, { ok: false, error: err, at: Date.now() });
      return { ok: false, error: err };
    }
    const playBodies = [
      { flag: from, id: media.vodId, url: epUrl, vod_id: media.vodId, vod_play_from: from, vod_play_url: epUrl, ids: [media.vodId] },
      { flag: from, id: media.vodId, url: epUrl },
      { flag: from, ids: [media.vodId], url: epUrl },
      { id: media.vodId, url: epUrl },
      { url: epUrl, flag: from },
      { flag: from, url: epUrl, vod_id: media.vodId },
      { id: epUrl },
      { url: epUrl },
    ];
    let lastErr = 'play 返回 500';
    for (const body of playBodies) {
      try {
        const pr = await postJson(port, api + '/play', body);
        const pj = pr.json || {};
        if (pj.url && typeof pj.url === 'string' && pj.url !== '') {
          playUrl = pj.url;
          playHeader = pj.header || pj.headers || pj.headerObj || null;
          break;
        }
        lastErr = pj.error || pj.msg || ('play HTTP ' + pr.status);
      } catch (e) {
        lastErr = 'play 异常: ' + e.message;
      }
    }
    if (!playUrl) {
      const err = '内部站点播放解析失败（' + (site.name || media.siteKey) + '）: ' + lastErr + '（如为夸克/百度盘源，请确认 PeekPro 已配置对应网盘凭据）';
      this.cache.set(key, { ok: false, error: err, at: Date.now() });
      return { ok: false, error: err };
    }

    const entry = { at: Date.now(), url: playUrl, headers: normalizeHeaders(playHeader), episodes: episodes.length ? episodes.map((e) => ({ name: e.name })) : null, title: detail.vod_name || detail.vodname || detail.vod_name || media.vodName, rawEpisodes: episodes.length ? episodes : null };
    this.cache.set(key, entry);
    return { ok: true, source: 'internal', url: playUrl, headers: entry.headers, episodes: entry.episodes, title: entry.title, siteName: site.name, rawEpisodes: entry.rawEpisodes };
  }

  invalidate(media) {
    for (const key of Array.from(this.cache.keys())) {
      if (key.startsWith((media && media.siteKey || '?') + '|' + (media && media.vodId || '?'))) this.cache.delete(key);
    }
  }
}

function normalizeHeaders(headers) {
  if (!headers) return {};
  if (Array.isArray(headers)) {
    const out = {};
    for (const line of headers) {
      const m = String(line).match(/^([^:]+):\s*(.+)$/);
      if (m) out[m[1].trim()] = m[2].trim();
    }
    return out;
  }
  if (typeof headers === 'object') {
    const out = {};
    for (const [k, v] of Object.entries(headers)) out[k] = v;
    return out;
  }
  return {};
}

module.exports = { Resolver, normalizeHeaders, postJson, getJson };
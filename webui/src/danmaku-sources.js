'use strict';

// 移植自安卓端 api/danmaku/*（uosc_danmaku 弹幕来源与调度）：
// 默认接口/兜底节点、站点直链解析（B站/巴哈/芒果/爱奇艺/腾讯/优酷）、extcomment/fallback 节点、
// dandanplay/LogVar 目录搜索、360kan 严格片名自动关联，以及对应的标题/集数解析。
const zlib = require('zlib');
const httpLib = require('http');
const httpsLib = require('https');
const {
  t2s,
} = require('./danmaku-trans');
const {
  DEFAULT_TITLE_REPLACE, episodeNumber, matchCatalog, keyOf, isChinese, normalizeAutoTitle,
} = require('./danmaku-title');
const { md5Hex } = require('./util');

const DEFAULT_API_SERVERS = 'https://danmu.cynn.top/cynnsq|炊烟袅袅,https://api.dandanplay.net';
const DEFAULT_FALLBACK_SERVERS = 'https://dmku.hls.one,https://danmaku-api.152468.xyz';
const DEFAULT_TMDB_API_KEY = 'NmJmYjIxOTZkNzIyN2UyMTIzMGM3Y2YzZjQ4MDNkZGM=';
const DEFAULT_USER_AGENT = 'mpv_danmaku/1.0';
const SOURCE_ORDER = [
  ['腾讯', 'qq'],
  ['优酷', 'youku'],
  ['爱奇艺', 'qiyi'],
  ['芒果TV', 'imgo'],
  ['b站', 'bilibili1'],
];

// ------------------------------------------------------------ server policy

function stripRemark(part) {
  if (part == null) return '';
  let value = String(part).trim();
  const bar = value.indexOf('|');
  const hash = value.indexOf('#');
  let cut = -1;
  if (bar >= 0) cut = bar;
  if (hash >= 0 && (cut < 0 || hash < cut)) cut = hash;
  if (cut >= 0) value = value.substring(0, cut);
  value = value.trim();
  while (value.endsWith('/')) value = value.slice(0, -1);
  return value.trim();
}

function normalizeServer(server) {
  return stripRemark(server);
}

function sameServer(left, right) {
  return normalizeServer(left).toLowerCase() === normalizeServer(right).toLowerCase();
}

function parseServerList(raw) {
  const servers = [];
  if (raw == null) return servers;
  for (const part of String(raw).split(/[,\n]/)) {
    const server = stripRemark(part);
    if (server && !servers.includes(server)) servers.push(server);
  }
  return servers;
}

function fallbackServersFrom(raw, skipServer) {
  return parseServerList(raw).filter((server) => !sameServer(server, skipServer));
}

function extcommentServers(apiServers, skipServer) {
  const filtered = [];
  for (const raw of apiServers || []) {
    const normalized = normalizeServer(raw);
    if (!normalized) continue;
    if (normalized.toLowerCase().includes('dandanplay.net')) continue;
    if (sameServer(normalized, skipServer)) continue;
    if (!filtered.some((item) => sameServer(item, normalized))) filtered.push(normalized);
  }
  return filtered;
}

function isServerConfigured(server, apiServers) {
  if (!server || !apiServers) return false;
  return apiServers.some((item) => sameServer(item, server));
}

function urlEncode(value) {
  if (value == null) return '';
  const bytes = Buffer.from(String(value), 'utf8');
  let out = '';
  for (const b of bytes) {
    const c = b & 0xff;
    if ((c >= 0x61 && c <= 0x7a) || (c >= 0x41 && c <= 0x5a) || (c >= 0x30 && c <= 0x39) || c === 0x2d || c === 0x2e || c === 0x5f || c === 0x7e) {
      out += String.fromCharCode(c);
    } else {
      out += '%' + c.toString(16).toUpperCase().padStart(2, '0');
    }
  }
  return out;
}

function percentDecode(value) {
  if (value == null) return '';
  const raw = Buffer.from(String(value), 'utf8');
  const out = [];
  for (let i = 0; i < raw.length; i++) {
    const c = raw[i] & 0xff;
    if (c === 0x25 && i + 2 < raw.length) {
      const hi = parseInt(String.fromCharCode(raw[i + 1]), 16);
      const lo = parseInt(String.fromCharCode(raw[i + 2]), 16);
      if (Number.isFinite(hi) && Number.isFinite(lo)) {
        out.push((hi << 4) | lo);
        i += 2;
        continue;
      }
    }
    out.push(c);
  }
  return Buffer.from(out).toString('utf8');
}

function extcommentUrl(server, encodedQuery) {
  return `${normalizeServer(server)}/api/v2/extcomment?url=${encodedQuery}`;
}

function fallbackUrl(server, encodedQuery) {
  return `${normalizeServer(server)}/?ac=dm&url=${encodedQuery}`;
}

// ------------------------------------------------------------ HTTP transport

function nodeResponseHeaders(headers) {
  const out = {};
  for (const [key, value] of Object.entries(headers || {})) {
    const name = key.toLowerCase();
    if (value === undefined) continue;
    out[name] = Array.isArray(value) ? value : [String(value)];
  }
  return out;
}

function decodeContentEncoding(buffer, encoding) {
  const kind = String(encoding || '').toLowerCase().trim();
  if (!buffer.length || !kind || kind === 'identity') return buffer;
  try {
    if (kind === 'gzip' || kind === 'x-gzip') return zlib.gunzipSync(buffer);
    if (kind === 'deflate') {
      try { return zlib.inflateSync(buffer); } catch (e) { /* 某些服务器发送无 zlib 头的 raw deflate */ }
      try { return zlib.inflateRawSync(buffer); } catch (e) { return buffer; }
    }
    if (kind === 'br') return zlib.brotliDecompressSync(buffer);
  } catch (e) {
    return buffer;
  }
  return buffer;
}

/**
 * 默认 HTTP 实现（Node http/https，与安卓 DanmakuHttp.Call 对应）：
 * GET/POST、自定义 headers、超时、响应大小限制、gzip/deflate/br 解压、保留 set-cookie。
 * 返回 { code, ok, buffer, text, headers }，headers 统一为小写名 -> 数组。
 */
function createHttpTransport() {
  return {
    call(call) {
      const {
        method = 'GET', url, headers = {}, body = undefined,
        timeoutMs = 12000, failOnError = true, maxBytes = 8 * 1024 * 1024,
      } = call;
      return new Promise((resolve, reject) => {
        let target;
        try { target = new URL(url); } catch (e) { reject(new Error('弹幕 API 地址无效')); return; }
        const transport = target.protocol === 'https:' ? httpsLib : httpLib;
        const req = transport.request({
          protocol: target.protocol,
          hostname: target.hostname,
          port: target.port || (target.protocol === 'https:' ? 443 : 80),
          path: target.pathname + target.search,
          method,
          headers: Object.assign({ 'Accept-Encoding': 'gzip, deflate, br' }, headers),
        }, (res) => {
          const chunks = [];
          let total = 0;
          let aborted = false;
          res.on('data', (chunk) => {
            if (aborted) return;
            total += chunk.length;
            if (total > maxBytes) {
              aborted = true;
              req.destroy();
              reject(new Error('弹幕 API 响应过大'));
              return;
            }
            chunks.push(chunk);
          });
          res.on('end', () => {
            if (aborted) return;
            clearTimeout(timer);
            const raw = Buffer.concat(chunks);
            const buffer = decodeContentEncoding(raw, res.headers['content-encoding']);
            const code = res.statusCode || 0;
            const ok = code >= 200 && code < 300;
            if (failOnError && !ok) {
              reject(new Error('HTTP ' + code));
              return;
            }
            resolve({
              code,
              ok,
              buffer,
              text: buffer.toString('utf8'),
              headers: nodeResponseHeaders(res.headers),
            });
          });
          res.on('error', (error) => {
            if (aborted) return;
            clearTimeout(timer);
            reject(new Error(error.message || '网络请求失败'));
          });
        });
        const timer = setTimeout(() => {
          req.destroy(new Error(`请求超时（${Math.round(timeoutMs / 1000)}s）`));
        }, Math.max(1000, timeoutMs));
        req.on('error', (error) => {
          clearTimeout(timer);
          reject(new Error(error.message || '网络请求失败'));
        });
        if (body !== undefined && body !== null) req.write(String(body));
        req.end();
      });
    },
  };
}

function httpGet(http, url, headers = {}, timeoutMs = 12000, failOnError = true) {
  return http.call({ method: 'GET', url, headers, timeoutMs, failOnError });
}

function httpPost(http, url, body, contentType, headers = {}, timeoutMs = 15000, failOnError = true) {
  const merged = Object.assign({}, headers);
  if (contentType && !Object.keys(merged).some((key) => key.toLowerCase() === 'content-type')) {
    merged['Content-Type'] = contentType;
  }
  return http.call({ method: 'POST', url, headers: merged, body, timeoutMs, failOnError });
}

function parseJson(text) {
  try { return JSON.parse(text); } catch (e) { return null; }
}

function isObject(value) {
  return !!value && typeof value === 'object' && !Array.isArray(value);
}

function jStr(object, key) {
  if (!isObject(object) || !(key in object) || object[key] == null) return '';
  const value = object[key];
  if (typeof value === 'number') {
    return Number.isInteger(value) ? String(value) : String(value);
  }
  if (typeof value === 'string') return value;
  return '';
}

function jNum(object, key) {
  if (!isObject(object) || !(key in object) || object[key] == null) return 0;
  const n = Number(object[key]);
  return Number.isFinite(n) ? n : 0;
}

function jInt(object, key, fallback) {
  if (!isObject(object) || !(key in object) || object[key] == null) return fallback;
  const n = parseInt(object[key], 10);
  return Number.isFinite(n) ? n : fallback;
}

// ------------------------------------------------------------ colors / models

function validColor(value) {
  return Number.isInteger(value) && value >= 0 && value <= 0xffffff;
}

function parseHexColor(hex) {
  const n = parseInt(hex, 16);
  return Number.isFinite(n) ? n : null;
}

function normalizeColor(value, hexHint = false) {
  if (value == null) return null;
  if (typeof value === 'number') {
    return Number.isInteger(value) && validColor(value) ? value : null;
  }
  if (typeof value !== 'string') return null;
  const s = value.trim();
  if (!s) return null;
  let m = /^&[hH]([0-9a-fA-F]+)&?$/.exec(s);
  if (m) {
    if (m[1].length !== 6 && m[1].length !== 8) return null;
    const body = m[1].slice(-6);
    return parseHexColor(body.slice(4, 6) + body.slice(2, 4) + body.slice(0, 2));
  }
  m = /^#([0-9a-fA-F]{3})$/.exec(s);
  if (m) {
    const b = m[1];
    return parseHexColor(b[0] + b[0] + b[1] + b[1] + b[2] + b[2]);
  }
  m = /^(?:#|0[xX])([0-9a-fA-F]{6})$/.exec(s);
  if (m) return parseHexColor(m[1]);
  m = /^rgb\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*\)$/.exec(s.toLowerCase());
  if (m) {
    const r = Number(m[1]); const g = Number(m[2]); const b = Number(m[3]);
    if (r > 255 || g > 255 || b > 255) return null;
    return r * 65536 + g * 256 + b;
  }
  if (hexHint || /[a-fA-F]/.test(s)) {
    if (/^[0-9a-fA-F]{6}$/.test(s)) return parseHexColor(s);
    return null;
  }
  if (!/^\d+$/.test(s)) return null;
  const decimal = parseInt(s, 10);
  return validColor(decimal) ? decimal : null;
}

function fromXmlComment(p, rawText) {
  const fields = String(p == null ? '' : p).split(',');
  const time = parseFloat(fields[0]);
  const mode = parseInt(fields[1], 10);
  const size = parseInt(fields[2], 10);
  const colorSource = fields[3] != null ? String(fields[3]).trim() : '';
  return {
    time: Number.isFinite(time) ? time : 0,
    mode: Number.isFinite(mode) ? mode : 1,
    size: Number.isFinite(size) ? size : 25,
    colorSource,
    color: normalizeColor(colorSource, false),
    text: rawText == null ? '' : String(rawText),
    source: '',
  };
}

function fromServerPComment(p, text, shiftSeconds) {
  const fields = String(p == null ? '' : p).split(',');
  const bilibiliForm = fields.length >= 8;
  const time = parseFloat(fields[0]);
  const mode = parseInt(fields[1], 10);
  const colorSource = fields[bilibiliForm ? 3 : 2] != null ? String(fields[bilibiliForm ? 3 : 2]).trim() : '';
  return {
    time: (Number.isFinite(time) ? time : 0) + (Number(shiftSeconds) || 0),
    mode: Number.isFinite(mode) ? mode : 1,
    size: blibliInt(fields, 2, 25),
    colorSource,
    color: normalizeColor(colorSource, false),
    text: text == null ? '' : String(text),
    source: '',
  };
}

function blibliInt(fields, index, fallback) {
  const n = parseFloat(fields[index]);
  return Number.isFinite(n) ? Math.trunc(n) : fallback;
}

function fromJsonComment(c, text) {
  const fields = String(c == null ? '' : c).split(',');
  const time = parseFloat(fields[0]);
  const colorSource = fields[1] != null ? String(fields[1]).trim() : '';
  const mode = parseFloat(fields[2]);
  const size = parseFloat(fields[3]);
  return {
    time: Number.isFinite(time) ? time : 0,
    mode: Number.isFinite(mode) ? Math.trunc(mode) : 1,
    size: Number.isFinite(size) ? Math.trunc(size) : 25,
    colorSource,
    color: normalizeColor(colorSource, false),
    text: text == null ? '' : String(text),
    source: '',
  };
}

function decodeXmlText(value) {
  let text = String(value == null ? '' : value);
  text = text
    .replace(/&quot;/g, '"')
    .replace(/&apos;/g, "'")
    .replace(/&gt;/g, '>')
    .replace(/&lt;/g, '<')
    .replace(/&amp;/g, '&');
  // numeric entities (after decodeEntities to avoid turning escaped &amp;lt; into <)
  return decodeEntitiesLite(text);
}

function decodeEntitiesLite(text) {
  return String(text).replace(/&#(x[0-9a-f]+|\d+);/gi, (m, raw) => {
    let code;
    if (raw[0] === 'x' || raw[0] === 'X') code = parseInt(raw.slice(1), 16);
    else code = parseInt(raw, 10);
    if (!Number.isFinite(code) || code <= 0 || code > 0x10ffff) return m;
    try { return String.fromCodePoint(code); } catch (e) { return m; }
  });
}

function parseXmlComments(body) {
  const text = String(body == null ? '' : body);
  const comments = [];
  const re = /<d\s+[^>]*?p="([^"]+)"[^>]*>([\s\S]*?)<\/d>/g;
  let m;
  while ((m = re.exec(text))) {
    const raw = m[2].replace(/^<!\[CDATA\[([\s\S]*?)\]\]>$/, '$1').replace(/<[^>]+>/g, '');
    const comment = fromXmlComment(m[1], decodeXmlText(raw));
    if (comment.text.trim()) comments.push(comment);
  }
  comments.sort((a, b) => a.time - b.time);
  return comments;
}

function fromJsonRoot(root) {
  const comments = [];
  if (Array.isArray(root)) {
    for (const entry of root) {
      if (!isObject(entry)) continue;
      const c = jStr(entry, 'c');
      if (!c) continue;
      const comment = fromJsonComment(c, jStr(entry, 'm'));
      comment.source = jStr(entry, 'source');
      if (comment.text.trim()) comments.push(comment);
    }
    comments.sort((a, b) => a.time - b.time);
    return comments;
  }
  if (!isObject(root)) return comments;
  if (Array.isArray(root.comments)) {
    for (const entry of root.comments) {
      if (!isObject(entry)) continue;
      const p = jStr(entry, 'p');
      if (!p) continue;
      const shift = Number(entry.shift) || 0;
      const comment = fromServerPComment(p, jStr(entry, 'm'), shift);
      if (comment.text.trim()) comments.push(comment);
    }
    comments.sort((a, b) => a.time - b.time);
    return comments;
  }
  if (Array.isArray(root.danmuku)) {
    for (const item of root.danmuku) {
      if (!Array.isArray(item)) continue;
      const time = Number(item[0]) || 0;
      const position = item[1] == null ? '' : String(item[1]);
      const color = normalizeColor(item[2], true);
      const text = item[4] != null && String(item[4]) !== '' ? String(item[4]) : (item[3] != null ? String(item[3]) : '');
      if (!text) continue;
      const mode = position === 'top' ? 5 : position === 'bottom' ? 4 : 1;
      comments.push({ time, mode, size: 25, color, colorSource: item[2] == null ? '' : String(item[2]), text, source: '' });
    }
    comments.sort((a, b) => a.time - b.time);
  }
  return comments;
}

/** 解析弹幕响应：兼容 B 站 XML、dandanplay JSON 数组与节点 JSON 对象（comments/danmuku）。 */
function normalizeDanmaku(body) {
  const text = String(body == null ? '' : body).replace(/^\uFEFF/, '');
  if (!text.trim()) return { comments: [], kind: 'empty' };
  const trimmed = text.trim();
  if (trimmed.startsWith('{') || trimmed.startsWith('[')) {
    const parsed = parseJson(trimmed);
    if (parsed != null) {
      const comments = fromJsonRoot(parsed);
      if (comments.length) return { comments, kind: 'json' };
    }
  }
  const xml = parseXmlComments(text);
  if (xml.length) return { comments: xml, kind: 'xml' };
  return { comments: [], kind: 'empty' };
}

function xmlEscape(value) {
  return String(value == null ? '' : value).replace(/[\x00-\x08\x0b\x0c\x0e-\x1f]/g, ' ').replace(/[&<>"'\r\n\t]/g, (c) => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&apos;', '\r': '&#13;', '\n': '&#10;', '\t': '&#9;',
  }[c]));
}

/** 把内部 Comment 列表写成 WebUI 现有 xmlToAss 可消费的 B 站 XML。 */
function commentsToXml(comments) {
  let out = '<?xml version="1.0" encoding="UTF-8"?><i>';
  for (const comment of comments || []) {
    if (!comment || !comment.text || !String(comment.text).trim()) continue;
    const time = Number(comment.time) || 0;
    const mode = Number(comment.mode) || 1;
    const size = Number(comment.size) || 25;
    const color = validColor(comment.color) ? comment.color : 0xffffff;
    out += `<d p="${time.toFixed(2)},${mode},${size},${color}">${xmlEscape(comment.text)}</d>`;
  }
  return out + '</i>';
}

// ------------------------------------------------------------ site extractors

const BROWSER_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';
const MAX_RESPONSE_BYTES = 2 * 1024 * 1024;

function matchesQuery(query, ...needles) {
  if (query == null) return false;
  const text = String(query);
  return needles.some((needle) => needle && text.includes(needle));
}

function parseIntSafe(value, fallback = 0) {
  const n = parseInt(value, 10);
  return Number.isFinite(n) ? n : fallback;
}

async function collectResponses(http, calls, concurrency) {
  const results = new Array(calls.length).fill(null);
  if (!calls.length) return results;
  let cursor = 0;
  const worker = async () => {
    while (cursor < calls.length) {
      const index = cursor++;
      try {
        results[index] = await http.call(calls[index]);
      } catch (e) {
        results[index] = null;
      }
    }
  };
  const workers = [];
  for (let i = 0; i < Math.max(1, Math.min(concurrency || 3, calls.length)); i++) workers.push(worker());
  await Promise.all(workers);
  return results;
}

// ---- Bilibili

const BILI_PAGELIST_API = 'https://api.bilibili.com/x/player/pagelist';
const BILI_BANGUMI_API = 'https://api.bilibili.com/pgc/view/web/season';
const BILI_CHEESE_API = 'https://api.bilibili.com/pugv/view/web/season';
const BILI_COMMENT_API = 'https://comment.bilibili.com/';
const BILI_CDN_RESOURCE = /bilivideo\.[cnom]+.*\/resource\/(\d+)\D+.*/;
const BILI_CDN_SEGMENT = /bilivideo\.[cnom]+.*\/(\d+)-\d+-\d+\..*\?/;

function biliGetIdAndPage(path) {
  const result = { bvid: null, aid: null, page: '1' };
  if (!path) return result;
  let m = /\/video\/(BV[\w]+)/.exec(path);
  if (m) result.bvid = m[1];
  if (!result.bvid) {
    m = /[?&]bvid=(BV[\w]+)/.exec(path);
    if (m) result.bvid = m[1];
  }
  m = /\/video\/av(\d+)/.exec(path);
  if (m) result.aid = m[1];
  m = /[?&]p=(\d+)/.exec(path);
  if (m) result.page = m[1];
  return result;
}

function biliCidFromUrl(path) {
  if (!path) return null;
  for (const pattern of [BILI_CDN_RESOURCE, BILI_CDN_SEGMENT]) {
    const m = pattern.exec(path);
    if (m) return m[1];
  }
  return null;
}

function biliEpId(path) {
  if (!path) return null;
  const m = /ep(\d+)/.exec(path);
  return m ? m[1] : null;
}

function parseBiliPagelistCid(jsonText, page) {
  const root = parseJson(jsonText);
  const pages = root && Array.isArray(root.data) ? root.data : null;
  if (!pages || !pages.length) return null;
  let index = 0;
  const requested = parseInt(page, 10);
  if (Number.isFinite(requested) && requested >= 1 && requested <= pages.length) index = requested - 1;
  const element = pages[index];
  if (!isObject(element)) return null;
  const cid = jStr(element, 'cid');
  return cid || null;
}

function findBiliEpisodeCid(episodes, epid) {
  if (!Array.isArray(episodes)) return null;
  for (const episode of episodes) {
    if (!isObject(episode) || jStr(episode, 'id') !== String(epid)) continue;
    const cid = jStr(episode, 'cid');
    return cid || null;
  }
  return null;
}

function parseBiliBangumiCid(jsonText, epid) {
  const root = parseJson(jsonText);
  const result = root && isObject(root.result) ? root.result : null;
  if (!result) return null;
  let cid = findBiliEpisodeCid(result.episodes, epid);
  if (cid) return cid;
  if (Array.isArray(result.section)) {
    for (const section of result.section) {
      if (!isObject(section)) continue;
      cid = findBiliEpisodeCid(section.episodes, epid);
      if (cid) return cid;
    }
  }
  return null;
}

function parseBiliCheeseCid(jsonText, epid) {
  const root = parseJson(jsonText);
  const data = root && isObject(root.data) ? root.data : null;
  return data ? findBiliEpisodeCid(data.episodes, epid) : null;
}

async function biliPagelistCid(http, bvid, aid, page) {
  const url = bvid ? `${BILI_PAGELIST_API}?bvid=${bvid}` : `${BILI_PAGELIST_API}?aid=${aid}`;
  const headers = {
    Referer: `https://www.bilibili.com/video/${bvid || 'av' + aid}`,
    'User-Agent': BROWSER_UA,
  };
  try {
    const res = await http.call({ url, headers, timeoutMs: 15000, failOnError: true });
    return parseBiliPagelistCid(res.text, page);
  } catch (e) {
    return null;
  }
}

async function biliEpisodeCid(http, api, epid, bangumi) {
  if (!epid) return null;
  try {
    const res = await http.call({
      url: `${api}?ep_id=${epid}`,
      headers: { 'User-Agent': BROWSER_UA },
      timeoutMs: 15000,
      failOnError: true,
    });
    return bangumi ? parseBiliBangumiCid(res.text, epid) : parseBiliCheeseCid(res.text, epid);
  } catch (e) {
    return null;
  }
}

const bilibiliSource = {
  id: 'bilibili',
  accepts(query) {
    if (matchesQuery(query, 'bilibili.com')) return true;
    return !!query && (BILI_CDN_RESOURCE.test(String(query)) || BILI_CDN_SEGMENT.test(String(query)));
  },
  async fetch(http, query) {
    let cid = biliCidFromUrl(query);
    if (!cid) {
      const ids = biliGetIdAndPage(query);
      if (ids.bvid || ids.aid) cid = await biliPagelistCid(http, ids.bvid, ids.aid, ids.page);
      if (!cid && query && query.includes('bangumi/')) cid = await biliEpisodeCid(http, BILI_BANGUMI_API, biliEpId(query), true);
      if (!cid && query && query.includes('cheese/')) cid = await biliEpisodeCid(http, BILI_CHEESE_API, biliEpId(query), false);
    }
    if (!cid) return [];
    const res = await http.call({
      url: `${BILI_COMMENT_API}${cid}.xml`,
      headers: {
        'User-Agent': BROWSER_UA,
        Referer: `https://www.bilibili.com/video/${cid}`,
      },
      timeoutMs: 20000,
      maxBytes: 8 * 1024 * 1024,
      failOnError: false,
    });
    if (!res || !res.ok) return [];
    const body = res.text;
    if (!body || !body.includes('<i')) return [];
    return parseXmlComments(body);
  },
};

// ---- Bahamut

const BAHAMUT_ENDPOINT = 'https://ani.gamer.com.tw/ajax/danmuGet.php';
const BAHAMUT_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/85.0.4183.83 Safari/537.36';

function bahamutResolveSn(input) {
  if (input == null) return null;
  const text = String(input);
  let start = -1;
  let end = -1;
  let count = 0;
  for (let i = 0; i < text.length; i++) {
    if (text[i] !== ':') continue;
    count++;
    if (count === 2) start = i;
    else if (count === 3) { end = i; break; }
  }
  if (start < 0 || end < 0 || end <= start) return null;
  return text.slice(start + 1, end);
}

function parseBahamut(jsonText) {
  const array = parseJson(jsonText);
  if (!Array.isArray(array)) return [];
  const comments = [];
  for (const item of array) {
    if (!isObject(item)) continue;
    const time = jNum(item, 'time') / 10;
    const position = Math.trunc(jNum(item, 'position'));
    const mode = position === 0 ? 1 : position === 1 ? 4 : 5;
    const color = normalizeColor(item.color, true);
    const text = jStr(item, 'text');
    if (text.trim()) comments.push({ time, mode, size: 25, color, colorSource: '', text, source: 'bahamut' });
  }
  comments.sort((a, b) => a.time - b.time);
  return comments;
}

const bahamutSource = {
  id: 'bahamut',
  accepts(query) {
    return matchesQuery(query, 'bahamut.akamaized.net');
  },
  async fetch(http, query) {
    const sn = bahamutResolveSn(percentDecode(query));
    if (!sn) return [];
    const res = await http.call({
      method: 'POST',
      url: BAHAMUT_ENDPOINT,
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded;charset=utf-8',
        Origin: 'https://ani.gamer.com.tw',
        Accept: 'application/json',
        Authority: 'ani.gamer.com.tw',
        'User-Agent': BAHAMUT_UA,
      },
      body: `sn=${sn}`,
      timeoutMs: 12000,
      failOnError: true,
    });
    if (!res || !res.ok) return [];
    return parseBahamut(res.text);
  },
};

// ---- Mgtv

const MGTV_INFO_API = 'https://pcweb.api.mgtv.com/video/info';
const MGTV_BARRAGE_API = 'https://galaxy.bz.mgtv.com/rdbarrage';
const MGTV_SEGMENT_MS = 60000;

function mgtvExtractIds(path) {
  if (path == null) return null;
  const text = String(path);
  let m = /\/b\/(\d+)\/([\w.%_-]+)\.html/.exec(text);
  const trimVid = (vid) => {
    if (vid == null) return '';
    const dot = vid.indexOf('.');
    return dot > 0 ? vid.slice(0, dot) : vid;
  };
  if (m) return [m[1], trimVid(m[2])];
  const segments = text.split('/').filter(Boolean);
  if (segments.length < 2) return null;
  return [segments[segments.length - 2], trimVid(segments[segments.length - 1])];
}

function mgtvParseTime(value) {
  if (value == null) return 0;
  const text = String(value).trim();
  if (!text) return 0;
  const direct = Number(text);
  if (Number.isFinite(direct)) return direct;
  const parts = text.split(':');
  if (parts.length === 3) {
    const vals = parts.map(Number);
    if (vals.every(Number.isFinite)) return vals[0] * 3600 + vals[1] * 60 + vals[2];
  }
  if (parts.length === 2) {
    const vals = parts.map(Number);
    if (vals.every(Number.isFinite)) return vals[0] * 60 + vals[1];
  }
  return 0;
}

function mgtvTotalSeconds(jsonText) {
  const root = parseJson(jsonText);
  if (!isObject(root) || jInt(root, 'code', 0) !== 200) return 0;
  const data = isObject(root.data) ? root.data : null;
  const info = data && isObject(data.info) ? data.info : null;
  return info ? mgtvParseTime(jStr(info, 'time')) : 0;
}

function parseMgtvSegment(jsonText) {
  const root = parseJson(jsonText);
  if (!isObject(root)) return [];
  const data = isObject(root.data) ? root.data : null;
  const items = data && Array.isArray(data.items) ? data.items : null;
  if (!items) return [];
  const comments = [];
  for (const item of items) {
    if (!isObject(item)) continue;
    const text = jStr(item, 'content');
    if (!text.trim()) continue;
    const time = jNum(item, 'time') / 1000;
    const color = normalizeColor(isObject(item) && item.color != null && typeof item.color === 'number' ? item.color : jStr(item, 'color'), false);
    comments.push({ time, mode: 1, size: 25, color, colorSource: '', text, source: 'mgtv' });
  }
  return comments;
}

const mgtvSource = {
  id: 'mgtv',
  accepts(query) {
    return matchesQuery(query, 'mgtv.com');
  },
  async fetch(http, query) {
    const ids = mgtvExtractIds(query);
    if (!ids) return [];
    const [cid, vid] = ids;
    const info = await http.call({
      url: `${MGTV_INFO_API}?cid=${urlEncode(cid)}&vid=${urlEncode(vid)}`,
      headers: { Accept: 'application/json', 'User-Agent': BROWSER_UA },
      timeoutMs: 12000,
      failOnError: true,
    });
    if (!info || !info.ok) return [];
    const totalSeconds = mgtvTotalSeconds(info.text);
    if (totalSeconds <= 0) return [];
    const endMs = Math.floor(totalSeconds * 1000);
    const calls = [];
    for (let offset = 0; offset <= Math.max(0, endMs - 1); offset += MGTV_SEGMENT_MS) {
      calls.push({
        url: `${MGTV_BARRAGE_API}?vid=${urlEncode(vid)}&cid=${urlEncode(cid)}&time=${offset}`,
        headers: { Accept: 'application/json', 'User-Agent': BROWSER_UA },
        timeoutMs: 10000,
        failOnError: true,
      });
    }
    const responses = await collectResponses(http, calls, 6);
    const comments = [];
    for (const res of responses) {
      if (!res || !res.ok) continue;
      comments.push(...parseMgtvSegment(res.text));
    }
    comments.sort((a, b) => a.time - b.time);
    return comments;
  },
};

// ---- Iqiyi

const IQIYI_DECODE_API = 'https://pcw-api.iq.com/api/decode/';
const IQIYI_BASEINFO_API = 'https://pcw-api.iqiyi.com/video/video/baseinfo/';
const IQIYI_BULLET_API = 'https://cmts.iqiyi.com/bullet/';
const IQIYI_SEGMENT_SECONDS = 300;

function iqiyiPageId(url) {
  if (!url) return null;
  const m = /v_(\w+)/.exec(String(url));
  return m ? m[1] : null;
}

function iqiyiParseTvid(jsonText) {
  const root = parseJson(jsonText);
  if (!isObject(root) || !('data' in root) || root.data == null) return null;
  if (typeof root.data === 'number') return root.data.toFixed(0);
  if (typeof root.data === 'string') {
    const value = root.data.trim();
    return value || null;
  }
  return null;
}

function iqiyiSegmentUrls(tvid, albumId, categoryId, pages) {
  const urls = [];
  if (!tvid) return urls;
  const part1 = tvid.length >= 4 ? tvid.slice(tvid.length - 4, tvid.length - 2) : '';
  const part2 = tvid.length >= 2 ? tvid.slice(tvid.length - 2) : tvid;
  const count = Math.max(1, pages || 0);
  for (let page = 1; page <= count; page++) {
    let query = `?rn=0.0123456789123456&business=danmu&is_iqiyi=true&is_video_page=true&tvid=${urlEncode(tvid)}`;
    if (albumId) query += `&albumid=${urlEncode(albumId)}`;
    if (categoryId) query += `&categoryid=${urlEncode(categoryId)}`;
    query += `&qypid=01010021010000000000`;
    urls.push(`${IQIYI_BULLET_API}${part1}/${part2}/${tvid}_300_${page}.z${query}`);
  }
  return urls;
}

function decompressBulletBody(buffer) {
  if (!buffer || !buffer.length) return buffer;
  const b = Buffer.isBuffer(buffer) ? buffer : Buffer.from(buffer);
  const b1 = b[0];
  const b2 = b.length > 1 ? b[1] : 0;
  const text = b.toString('utf8');
  if (text.includes('<')) return b;
  if (b1 === 0x50 && b2 === 0x4b) return b; // zip 容器：Node 无内置 zip 解压，按原样处理
  if (b1 === 0x1f && b2 === 0x8b) {
    try { return zlib.gunzipSync(b); } catch (e) { return null; }
  }
  if (b.length > 6 && ((b1 << 8) + b2) % 31 === 0) {
    try { return zlib.inflateSync(b); } catch (e) { /* try trimmed/raw */ }
    try { return zlib.inflateRawSync(b.slice(2, b.length - 6)); } catch (e) { return null; }
  }
  return b;
}

function extractTag(xml, tag) {
  const re = new RegExp(`<${tag}>([\\s\\S]*?)</${tag}>`, 'g');
  const values = [];
  let m;
  while ((m = re.exec(xml))) values.push(m[1]);
  return values;
}

function firstTag(xml, tag) {
  const values = extractTag(xml, tag);
  return values.length ? values[0] : null;
}

function parseIqiyiBulletins(xml, totalFiles) {
  const comments = [];
  if (!xml) return comments;
  let texts = [];
  let times = [];
  let colors = [];
  const blockRe = /<bulletInfo[^>]*>([\s\S]*?)<\/bulletInfo>/g;
  let m;
  while ((m = blockRe.exec(xml))) {
    const entry = m[1];
    const text = firstTag(entry, 'content');
    if (text == null) continue;
    texts.push(text);
    times.push(firstTag(entry, 'showTime'));
    colors.push(firstTag(entry, 'color'));
  }
  if (!texts.length) {
    texts = extractTag(xml, 'content');
    times = extractTag(xml, 'showTime');
    colors = extractTag(xml, 'color');
    if (colors.length !== texts.length) colors = [];
  }
  if (!texts.length) return comments;
  let step = Math.ceil(texts.length * Math.max(1, totalFiles || 1) / 10000);
  if (step < 1) step = 1;
  for (let i = 0; i < texts.length; i += step) {
    const time = parseFloat(times[i] == null ? '0' : String(times[i]).trim()) || 0;
    const rawColor = colors.length > i ? colors[i] : null;
    const color = rawColor == null ? null : normalizeColor(decodeEntitiesLite(String(rawColor)).trim(), true);
    const text = decodeEntitiesLite(String(texts[i] || '')).trim();
    if (text) comments.push({ time, mode: 1, size: 25, color, colorSource: rawColor == null ? '' : String(rawColor), text, source: 'iqiyi' });
  }
  return comments;
}

const iqiyiSource = {
  id: 'iqiyi',
  accepts(query) {
    return matchesQuery(query, 'iqiyi.com');
  },
  async fetch(http, query) {
    const pageId = iqiyiPageId(query);
    if (!pageId) return [];
    let tvid = null;
    try {
      const decodeRes = await http.call({
        url: `${IQIYI_DECODE_API}${pageId}?platformId=3&modeCode=intl&langCode=sg`,
        headers: { 'User-Agent': BROWSER_UA },
        timeoutMs: 12000,
        failOnError: true,
      });
      tvid = decodeRes ? iqiyiParseTvid(decodeRes.text) : null;
    } catch (e) { tvid = null; }
    if (!tvid) return [];
    let info = null;
    try {
      const baseRes = await http.call({
        url: `${IQIYI_BASEINFO_API}${tvid}`,
        headers: { 'User-Agent': BROWSER_UA },
        timeoutMs: 12000,
        failOnError: true,
      });
      const root = baseRes ? parseJson(baseRes.text) : null;
      info = root && isObject(root.data) ? root.data : null;
    } catch (e) { info = null; }
    if (!info) return [];
    const duration = jNum(info, 'durationSec');
    if (duration <= 0) return [];
    const albumId = jStr(info, 'albumId');
    let categoryId = jStr(info, 'channelId');
    if (!categoryId) categoryId = jStr(info, 'categoryId');
    const pages = Math.ceil(duration / IQIYI_SEGMENT_SECONDS);
    const segments = iqiyiSegmentUrls(tvid, albumId, categoryId, pages);
    const calls = segments.map((url) => ({
      url,
      headers: { 'User-Agent': BROWSER_UA, Accept: '*/*', Referer: String(query) },
      timeoutMs: 15000,
      failOnError: true,
      maxBytes: MAX_RESPONSE_BYTES * 4,
    }));
    const responses = await collectResponses(http, calls, 6);
    const comments = [];
    for (const res of responses) {
      if (!res || !res.ok) continue;
      const body = decompressBulletBody(res.buffer);
      if (!body) continue;
      const text = body.toString('utf8');
      if (!text || !text.includes('<')) continue;
      comments.push(...parseIqiyiBulletins(text, segments.length));
    }
    comments.sort((a, b) => a.time - b.time);
    return comments;
  },
};

// ---- Tencent

const TENCENT_BASE_API = 'https://dm.video.qq.com/barrage/base/';
const TENCENT_SEGMENT_API = 'https://dm.video.qq.com/barrage/segment/';

function tencentExtractVid(url) {
  if (url == null) return null;
  const text = String(url);
  let m = /[?&]vid=([^&?#]+)/.exec(text);
  if (m) return m[1];
  const parts = text.split('/');
  let last = parts[parts.length - 1] || '';
  // 去掉查询串/锚点（Java 正则 LAST_SEGMENT 为 /([^/?#]+)）
  const cut = last.search(/[?#]/);
  if (cut >= 0) last = last.slice(0, cut);
  if (!last) {
    const m2 = /\/([^/?#]+)[?#]?[^/]*$/.exec(text);
    if (m2) last = m2[1];
  }
  if (!last) return null;
  const dot = last.indexOf('.');
  return dot > 0 ? last.slice(0, dot) : last;
}

function tencentSegmentStartMs(segmentUrl) {
  if (!segmentUrl) return 0;
  const m = /\/(\d+)\/\d+\/?$/.exec(String(segmentUrl));
  if (!m) return 0;
  const n = parseInt(m[1], 10);
  return Number.isFinite(n) ? n : 0;
}

function tencentParseBaseSegments(jsonText, vid) {
  const segments = [];
  const root = parseJson(jsonText);
  if (!isObject(root)) return segments;
  const index = root.segment_index;
  if (index == null) return segments;
  if (isObject(index)) {
    for (const [key, value] of Object.entries(index)) {
      let name = '';
      if (isObject(value)) name = jStr(value, 'segment_name');
      if (!name && !/^\d+$/.test(key)) name = key;
      if (name) segments.push(`${TENCENT_SEGMENT_API}${vid}/${name}`);
    }
  } else if (Array.isArray(index)) {
    for (const element of index) {
      if (!isObject(element)) continue;
      const name = jStr(element, 'segment_name');
      if (name) segments.push(`${TENCENT_SEGMENT_API}${vid}/${name}`);
    }
  }
  return segments;
}

function parseTencentSegment(jsonText, segmentUrl) {
  const comments = [];
  const root = parseJson(jsonText);
  if (!isObject(root)) return comments;
  const list = root.barrage_list;
  if (!Array.isArray(list)) return comments;
  const segmentStart = tencentSegmentStartMs(segmentUrl);
  for (const item of list) {
    if (!isObject(item)) continue;
    const rawOffset = Math.trunc(jNum(item, 'time_offset'));
    const timeMs = rawOffset < segmentStart ? segmentStart + rawOffset : rawOffset;
    let mode = 1;
    let color = null;
    let style = item.content_style;
    if (typeof style === 'string') style = parseJson(style);
    if (isObject(style)) {
      if (Array.isArray(style.gradient_colors) && style.gradient_colors.length) {
        color = normalizeColor(jStr(style.gradient_colors, 0));
        if (color == null && style.gradient_colors[0] != null) color = normalizeColor(String(style.gradient_colors[0]), true);
      } else if ('color' in style) {
        color = normalizeColor(style.color, true);
      }
      const position = jInt(style, 'position', 0);
      if (position === 2) mode = 5;
      else if (position === 3) mode = 4;
    }
    const text = jStr(item, 'content');
    if (text.trim()) comments.push({ time: timeMs / 1000, mode, size: 25, color, colorSource: '', text, source: 'tencent' });
  }
  return comments;
}

const tencentSource = {
  id: 'tencent',
  accepts(query) {
    return matchesQuery(query, 'v.qq.com');
  },
  async fetch(http, query) {
    const vid = tencentExtractVid(percentDecode(query));
    if (!vid) return [];
    const baseRes = await http.call({
      url: `${TENCENT_BASE_API}${vid}`,
      headers: { 'User-Agent': BROWSER_UA },
      timeoutMs: 20000,
      failOnError: true,
    });
    if (!baseRes || !baseRes.ok) return [];
    const segments = tencentParseBaseSegments(baseRes.text, vid);
    if (!segments.length) return [];
    const calls = segments.map((url) => ({ url, headers: { 'User-Agent': BROWSER_UA }, timeoutMs: 20000, failOnError: true, maxBytes: MAX_RESPONSE_BYTES * 4 }));
    const responses = await collectResponses(http, calls, 3);
    const comments = [];
    const failed = [];
    for (let i = 0; i < segments.length; i++) {
      const res = responses[i];
      if (!res || !res.ok) { failed.push(segments[i]); continue; }
      comments.push(...parseTencentSegment(res.text, segments[i]));
    }
    for (const segment of failed) {
      for (let attempt = 0; attempt < 2; attempt++) {
        try {
          const res = await http.call({ url: segment, headers: { 'User-Agent': BROWSER_UA }, timeoutMs: 20000, failOnError: true, maxBytes: MAX_RESPONSE_BYTES * 4 });
          if (!res || !res.ok) continue;
          const parsed = parseTencentSegment(res.text, segment);
          if (parsed.length) { comments.push(...parsed); break; }
        } catch (e) { /* 下一次重试 */ }
      }
    }
    comments.sort((a, b) => a.time - b.time);
    return comments;
  },
};

// ---- Youku

const YOUKU_SHOW_API = 'https://openapi.youku.com/v2/videos/show.json';
const YOUKU_CNA_API = 'https://log.mmstat.com/eg.js';
const YOUKU_TK_API = 'https://acs.youku.com/h5/mtop.com.youku.aplatform.weakget/1.0/';
const YOUKU_DANMU_API = 'https://acs.youku.com/h5/mopen.youku.danmu.list/1.0/';
const YOUKU_APP_KEY = '24679788';
const YOUKU_CLIENT_ID = '53e6cc67237fc59a';
const YOUKU_PACKAGE = 'com.huawei.hwvplayer.youku';
const YOUKU_SECRET = 'MkmC9SoIw6xCkSKHhJ7b5D2r51kBiREr';

function youkuExtractVid(url) {
  if (url == null) return null;
  const text = String(url);
  for (const pattern of [/\/v_show\/id_([\w=]+)/, /id_([\w=]+)/]) {
    const m = pattern.exec(text);
    if (m) return m[1];
  }
  const m = /[?&]vid=([^&]+)/.exec(text);
  return m ? m[1] : null;
}

function parseSetCookieHeaders(headers) {
  const cookies = {};
  for (const header of headers || []) {
    if (header == null) continue;
    for (const part of String(header).split(';')) {
      const eq = part.indexOf('=');
      if (eq <= 0) continue;
      const key = part.slice(0, eq).trim();
      const value = part.slice(eq + 1).trim();
      if (key) cookies[key] = value;
    }
  }
  return cookies;
}

function youkuUnwrapJsonp(body) {
  const value = String(body == null ? '' : body).trim();
  const start = value.indexOf('(');
  const end = value.lastIndexOf(')');
  if (start >= 0 && end > start && value.startsWith('utility')) return value.slice(start + 1, end);
  return value;
}

function youkuUnwrap(out) {
  if (!out) return null;
  const outer = parseJson(out);
  if (isObject(outer)) {
    const data = outer.data;
    if (data != null) {
      if (typeof data === 'string' || typeof data === 'number') {
        const inner = parseJson(String(data));
        if (isObject(inner)) return inner;
      } else if (isObject(data)) {
        const result = data.result;
        if (result != null && (typeof result === 'string' || typeof result === 'number')) {
          const inner = parseJson(String(result));
          if (isObject(inner)) return inner;
        } else if (isObject(result)) return data;
      }
    } else {
      const result = outer.result;
      if (result != null && (typeof result === 'string' || typeof result === 'number')) {
        const inner = parseJson(String(result));
        if (isObject(inner)) return inner;
      } else if (isObject(result)) return outer;
    }
  }
  const brace = /\{[\s\S]*\}/.exec(out);
  if (brace) return parseJson(brace[0]);
  return null;
}

function youkuParseResponse(out) {
  const comments = [];
  const parsed = youkuUnwrap(out);
  if (!isObject(parsed)) return comments;
  if (jStr(parsed, 'code') === '-1') return comments;
  let danmus = null;
  const data = isObject(parsed.data) ? parsed.data : null;
  if (data && Array.isArray(data.result)) danmus = data.result;
  if (danmus == null && Array.isArray(parsed.result)) danmus = parsed.result;
  if (danmus == null) return comments;
  for (const item of danmus) {
    if (!isObject(item)) continue;
    const text = jStr(item, 'content');
    if (!text.trim()) continue;
    const time = jNum(item, 'playat') / 1000;
    let color = null;
    const properties = jStr(item, 'propertis');
    if (properties) {
      const parsedProperties = parseJson(properties);
      if (isObject(parsedProperties)) color = normalizeColor(parsedPropsColor(parsedProperties), false);
    }
    comments.push({ time, mode: 1, size: 25, color, colorSource: '', text, source: 'youku' });
  }
  return comments;
}

function parsedPropsColor(props) {
  if (props.color == null) return '';
  return typeof props.color === 'string' ? props.color : String(props.color);
}

function youkuBuildRequest(mat, cna, tk, vid) {
  const now = Date.now();
  const message = { ctime: now, ctype: 10004, cver: 'v1.0', guid: cna, mat, mcount: 1, pid: 0, sver: '3.1.0', type: 1, vid };
  const dataJson = JSON.stringify(message);
  const msgBase64 = Buffer.from(dataJson, 'utf8').toString('base64');
  message.msg = msgBase64;
  message.sign = md5Hex(msgBase64 + YOUKU_SECRET);
  const dataWrapper = JSON.stringify(message);
  const tokenRaw = tk._m_h5_tk || '';
  const token = tokenRaw.length > 32 ? tokenRaw.slice(0, 32) : tokenRaw;
  const t = String(now);
  const params = {
    jsv: '2.5.6',
    appKey: YOUKU_APP_KEY,
    t,
    sign: md5Hex(token + '&' + t + '&' + YOUKU_APP_KEY + '&' + dataWrapper),
    api: 'mopen.youku.danmu.list',
    v: '1.0',
    type: 'originaljson',
    dataType: 'jsonp',
    timeout: '20000',
    jsonpIncPrefix: 'utility',
  };
  const query = Object.entries(params).map(([k, v]) => `${k}=${urlEncode(v)}`).join('&');
  const cookie = `_m_h5_tk=${tk._m_h5_tk || ''};_m_h5_tk_enc=${tk._m_h5_tk_enc || ''};`;
  return { url: `${YOUKU_DANMU_API}?${query}`, data: dataWrapper, cookie };
}

const youkuSource = {
  id: 'youku',
  accepts(query) {
    return matchesQuery(query, 'v.youku.com');
  },
  async fetch(http, query) {
    const vid = youkuExtractVid(query);
    if (!vid) return [];
    let duration = 0;
    try {
      const showRes = await http.call({
        url: `${YOUKU_SHOW_API}?client_id=${YOUKU_CLIENT_ID}&video_id=${urlEncode(vid)}&package=${YOUKU_PACKAGE}&ext=show`,
        headers: { 'User-Agent': BROWSER_UA },
        timeoutMs: 12000,
        failOnError: true,
      });
      if (showRes && showRes.ok) duration = jNum(parseJson(youkuUnwrapJsonp(showRes.text)), 'duration');
    } catch (e) { duration = 0; }
    if (duration <= 0) return [];
    let cna = '';
    try {
      const cnaRes = await http.call({ url: YOUKU_CNA_API, headers: { 'User-Agent': BROWSER_UA }, timeoutMs: 12000, failOnError: true });
      cna = parseSetCookieHeaders(cnaRes && cnaRes.headers ? cnaRes.headers['set-cookie'] : []).cna || '';
    } catch (e) { cna = ''; }
    if (!cna) return [];
    let tk = null;
    try {
      const tkRes = await http.call({
        url: `${YOUKU_TK_API}?jsv=2.5.1&appKey=${YOUKU_APP_KEY}`,
        headers: { 'User-Agent': BROWSER_UA },
        timeoutMs: 12000,
        failOnError: true,
      });
      const cookies = parseSetCookieHeaders(tkRes && tkRes.headers ? tkRes.headers['set-cookie'] : []);
      tk = Object.keys(cookies).length ? cookies : null;
    } catch (e) { tk = null; }
    if (!tk) return [];
    let mats = Math.floor(duration / 60) + 1;
    if (mats < 1) mats = 1;
    const calls = [];
    for (let mat = 0; mat < mats; mat++) {
      const request = youkuBuildRequest(mat, cna, tk, vid);
      calls.push({
        method: 'POST',
        url: request.url,
        headers: {
          'Content-Type': 'application/x-www-form-urlencoded',
          Referer: 'https://v.youku.com',
          'User-Agent': BROWSER_UA,
          Cookie: request.cookie,
        },
        body: `data=${urlEncode(request.data)}`,
        timeoutMs: 20000,
        failOnError: true,
        maxBytes: MAX_RESPONSE_BYTES * 4,
      });
    }
    const responses = await collectResponses(http, calls, 6);
    const comments = [];
    for (const res of responses) {
      if (!res || !res.ok) continue;
      comments.push(...youkuParseResponse(res.text));
    }
    comments.sort((a, b) => a.time - b.time);
    return comments;
  },
};

const SITE_SOURCES = [bilibiliSource, bahamutSource, mgtvSource, iqiyiSource, tencentSource, youkuSource];

// ------------------------------------------------------------ extcomment / fallback

async function fetchExtcomment(http, server, query, probe = false) {
  const url = extcommentUrl(server, urlEncode(query));
  const res = await http.call({
    url,
    headers: { Accept: 'application/json', 'User-Agent': DEFAULT_USER_AGENT },
    timeoutMs: probe ? 6000 : 10000,
    failOnError: true,
  });
  if (!res || !res.ok) return { comments: [], kind: 'empty' };
  return normalizeDanmaku(res.text);
}

async function fetchFallback(http, server, query) {
  const url = fallbackUrl(server, urlEncode(query));
  const res = await http.call({
    url,
    headers: { Accept: 'application/json', 'User-Agent': DEFAULT_USER_AGENT },
    timeoutMs: 10000,
    failOnError: true,
  });
  if (!res || !res.ok) return { comments: [], kind: 'empty' };
  return normalizeDanmaku(res.text);
}

// ------------------------------------------------------------ 360kan association

const K360_SEARCH_API = 'https://api.so.360kan.com/index';
const K360_EPISODES_API = 'https://api.so.360kan.com/episodesv2';
const K360_DETAIL_API = 'https://api.web.360kan.com/v1/detail';
const K360_BATCH = 200;

function safeCommandText(value) {
  if (value == null) return null;
  let text = String(value).replace(/[\r\n]/g, ' ').replace(/[\x00-\x1f\x7f]/g, '').trim();
  return text || null;
}

function safePlaylink(value) {
  const text = safeCommandText(value);
  if (!text || (!text.startsWith('http://') && !text.startsWith('https://'))) return null;
  return text;
}

function splitAutoTitleYear(title) {
  const value = title == null ? '' : String(title);
  let year = null;
  let m = /\((\d{4})\)/.exec(value);
  if (m) year = m[1];
  else {
    m = /(?<!\d)(\d{4})(?!\d)/.exec(value);
    if (m) year = m[1];
  }
  const clean = value.replace(/\s*\(\d{4}\)\s*/g, ' ').replace(/\s+/g, ' ').trim();
  return { cleanTitle: clean, year };
}

function leadingChineseTitle(title) {
  if (title == null) return null;
  const m = /^([^\w\s\p{P}]+)/u.exec(String(title));
  if (!m) return null;
  return m[1] && isChinese(m[1]) ? m[1] : null;
}

function buildAutoSearchTitles(title, autoSearchTmdb, translated) {
  const parts = splitAutoTitleYear(title);
  const clean = parts.cleanTitle;
  const titles = new Set();
  if (isChinese(clean)) {
    const chinese = leadingChineseTitle(clean);
    if (chinese && chinese !== clean) titles.add(chinese);
    titles.add(clean);
  } else {
    if (autoSearchTmdb && translated) titles.add(translated);
    titles.add(clean);
  }
  titles.delete('');
  return Array.from(titles);
}

function parseK360Search(jsonText) {
  const result = { items: [], series: {} };
  const root = parseJson(jsonText);
  const data = root && isObject(root.data) ? root.data : null;
  const longData = data && isObject(data.longData) ? data.longData : null;
  const rows = longData && Array.isArray(longData.rows) ? longData.rows : null;
  if (!rows) return result;
  for (const row of rows) {
    if (!isObject(row)) continue;
    const playlinks = isObject(row.playlinks) ? row.playlinks : null;
    if (!playlinks) continue;
    const cacheId = safeCommandText(jStr(row, 'en_id'));
    const cacheSite = safeCommandText(jStr(row, 'seriesSite'));
    if (cacheId && cacheSite && Array.isArray(row.seriesPlaylinks)) {
      result.series[cacheId] = {
        seriesPlaylinks: row.seriesPlaylinks,
        seriesSite: cacheSite,
        playlink: safePlaylink(jStr(playlinks, cacheSite)),
      };
    }
    const cat = safeCommandText(jStr(row, 'cat_name'));
    const id = safeCommandText(jStr(row, 'en_id'));
    const title = safeCommandText(jStr(row, 'titleTxt'));
    if (!cat || !id || !title) continue;
    const year = safeCommandText(jStr(row, 'year')) || '未知年份';
    for (const [siteName, siteKey] of SOURCE_ORDER) {
      const playlink = safePlaylink(jStr(playlinks, siteKey));
      if (playlink) result.items.push({ title, classType: cat, id, site: siteKey, siteName, playlink, year });
    }
  }
  return result;
}

function buildEpisodeRows(seriesPlaylinks, playlink) {
  const rows = [];
  if (!Array.isArray(seriesPlaylinks)) return rows;
  for (let i = 0; i < seriesPlaylinks.length; i++) {
    const item = seriesPlaylinks[i];
    if (item == null) continue;
    let url = null;
    if (typeof item === 'string' || typeof item === 'number') {
      url = safePlaylink(playlink) || safePlaylink(String(item));
    } else if (isObject(item)) {
      url = safePlaylink(jStr(item, 'url'));
    }
    if (url) rows.push({ index: i + 1, url });
  }
  return rows;
}

function parseK360EpisodesV2(jsonText, playlink) {
  const root = parseJson(jsonText);
  if (!isObject(root) || jInt(root, 'code', -1) !== 0) return [];
  const data = Array.isArray(root.data) ? root.data : [];
  const first = data.find((item) => isObject(item));
  const seriesHtml = first && isObject(first.seriesHTML) ? first.seriesHTML : null;
  if (!seriesHtml) return [];
  return buildEpisodeRows(seriesHtml.seriesPlaylinks, playlink);
}

function parseK360EpisodesV1(jsonText, site) {
  const rows = [];
  const root = parseJson(jsonText);
  const data = root && isObject(root.data) ? root.data : null;
  const all = data && isObject(data.allepidetail) ? data.allepidetail[site] : null;
  if (!Array.isArray(all)) return rows;
  for (const item of all) {
    if (!isObject(item)) continue;
    const indexText = safeCommandText(jStr(item, 'playlink_num'));
    const url = safePlaylink(jStr(item, 'url'));
    if (!indexText || !url) continue;
    const index = parseInt(indexText, 10);
    if (!Number.isFinite(index)) continue;
    rows.push({ index, url });
  }
  return rows;
}

function parseK360Number(jsonText, site) {
  const root = parseJson(jsonText);
  const data = root && isObject(root.data) ? root.data : null;
  const allupinfo = data && isObject(data.allupinfo) ? data.allupinfo : null;
  if (!allupinfo || !(site in allupinfo) || allupinfo[site] == null) return null;
  const n = parseInt(allupinfo[site], 10);
  return Number.isFinite(n) ? n : null;
}

function k360CatOf(classType) {
  if (classType === '电影') return 1;
  if (classType === '电视剧') return 2;
  if (classType === '动漫') return 4;
  return 0;
}

function chooseStrictK360(result, title) {
  const wanted = normalizeAutoTitle(title);
  if (!result || !wanted) return null;
  const works = new Map();
  for (const candidate of result.items) {
    if (candidate.classType !== '电视剧' && candidate.classType !== '动漫') continue;
    if (normalizeAutoTitle(candidate.title) !== wanted) continue;
    const key = `${candidate.classType}|${candidate.id}|${normalizeAutoTitle(candidate.title)}|${candidate.year || ''}`;
    if (!works.has(key)) works.set(key, []);
    works.get(key).push(candidate);
  }
  if (works.size !== 1) return null;
  const sources = works.values().next().value;
  for (const [siteName, siteKey] of SOURCE_ORDER) {
    const hit = sources.find((candidate) => candidate.site === siteKey);
    if (hit) return hit;
  }
  return sources[0];
}

async function k360Search(http, query, classType) {
  let url = `${K360_SEARCH_API}?force_v=1&kw=${urlEncode(query)}`;
  if (classType) url += `&type=${urlEncode(classType)}`;
  try {
    const res = await http.call({
      url,
      headers: { 'User-Agent': BROWSER_UA, Accept: 'application/json' },
      timeoutMs: 9000,
      failOnError: true,
    });
    if (!res || !res.ok) return { items: [], series: {} };
    return parseK360Search(res.text);
  } catch (e) {
    return { items: [], series: {} };
  }
}

async function k360FetchEpisodesV2(http, cat, candidate) {
  const payload = `[{"cat_id":"${cat}","ent_id":"${candidate.id}","site":"${candidate.site}"}]`;
  const url = `${K360_EPISODES_API}?v_ap=1&s=${urlEncode(payload)}`;
  try {
    const res = await http.call({
      url,
      headers: { 'User-Agent': BROWSER_UA, Accept: 'application/json' },
      timeoutMs: 9000,
      failOnError: true,
    });
    if (!res || !res.ok) return [];
    return parseK360EpisodesV2(res.text, candidate.playlink);
  } catch (e) {
    return [];
  }
}

async function k360FetchNumber(http, cat, candidate) {
  const url = `${K360_DETAIL_API}?cat=${cat}&id=${urlEncode(candidate.id)}&site=${urlEncode(candidate.site)}`;
  try {
    const res = await http.call({
      url,
      headers: { 'User-Agent': BROWSER_UA },
      timeoutMs: 9000,
      failOnError: true,
    });
    if (!res || !res.ok) return null;
    return parseK360Number(res.text, candidate.site);
  } catch (e) {
    return null;
  }
}

async function k360FetchEpisodesV1(http, cat, candidate, number) {
  const rows = [];
  let start = 1;
  while (start <= number) {
    const end = Math.min(start + K360_BATCH - 1, number);
    const url = `${K360_DETAIL_API}?cat=${cat}&id=${urlEncode(candidate.id)}&start=${start}&end=${end}&site=${urlEncode(candidate.site)}`;
    try {
      const res = await http.call({ url, headers: { 'User-Agent': BROWSER_UA }, timeoutMs: 9000, failOnError: true });
      if (!res || !res.ok) break;
      rows.push(...parseK360EpisodesV1(res.text, candidate.site));
    } catch (e) {
      break;
    }
    start = end + 1;
  }
  return rows;
}

async function k360Episodes(http, result, candidate, cat) {
  const series = result && result.series ? result.series[candidate.id] : null;
  if ((cat === 2 || cat === 4) && series && candidate.site === series.seriesSite) {
    const rows = buildEpisodeRows(series.seriesPlaylinks, series.playlink);
    if (rows.length) return rows;
  }
  if (cat === 2 || cat === 4) {
    const v2 = await k360FetchEpisodesV2(http, cat, candidate);
    if (v2.length) return v2;
  }
  if (cat !== 2 && cat !== 4) return [];
  const number = await k360FetchNumber(http, cat, candidate);
  if (number == null || number <= 0) return [];
  return k360FetchEpisodesV1(http, cat, candidate, number);
}

async function k360ResolveEpisode(http, result, candidate, wantedEpisode) {
  const cat = k360CatOf(candidate.classType);
  if (cat === 1) return candidate.playlink;
  const episodes = await k360Episodes(http, result, candidate, cat);
  if (!episodes.length) return null;
  if (wantedEpisode == null) return episodes[0].url;
  const hit = episodes.find((episode) => episode.index === wantedEpisode);
  return hit ? hit.url : null;
}

function tmdbDecodeKey(base64Key) {
  if (!base64Key || !String(base64Key).trim()) return '';
  try {
    return Buffer.from(String(base64Key).trim(), 'base64').toString('utf8').trim();
  } catch (e) {
    return '';
  }
}

async function tmdbTitle(http, apiKey, query, type) {
  if (!apiKey) return null;
  try {
    const url = `https://api.tmdb.org/3/search/${type}?api_key=${urlEncode(apiKey)}&query=${urlEncode(query)}&language=zh-CN`;
    const res = await http.call({ url, headers: { Accept: 'application/json' }, timeoutMs: 6000, failOnError: true });
    if (!res || !res.ok) return null;
    const root = parseJson(res.text);
    const results = root && Array.isArray(root.results) ? root.results : [];
    const first = results.find((item) => isObject(item));
    if (!first) return null;
    const name = type === 'tv' ? (jStr(first, 'name') || jStr(first, 'title')) : (jStr(first, 'title') || jStr(first, 'name'));
    return name || null;
  } catch (e) {
    return null;
  }
}

// ------------------------------------------------------------ catalogue search (dandanplay / LogVar / generic)

function trimBase(endpoint) {
  return String(endpoint || '').trim().replace(/\/+$/, '');
}

function appendApiPath(endpoint, path, params) {
  const base = trimBase(endpoint);
  const url = new URL(base);
  // 去掉入口地址自带查询/锚点，保留路径前缀（例如 /cynnsq）
  url.search = '';
  url.hash = '';
  const basePath = url.pathname.replace(/\/+$/, '');
  url.pathname = `${basePath}/${String(path).replace(/^\/+/, '')}`;
  if (params) {
    for (const [key, value] of Object.entries(params)) url.searchParams.set(key, value);
  }
  return url.toString();
}

function endpointPathSegments(endpoint) {
  try {
    const pathname = new URL(trimBase(endpoint)).pathname;
    return pathname.split('/').filter(Boolean);
  } catch (e) {
    return [];
  }
}

function looksLikeLogVar(endpoint) {
  const segments = endpointPathSegments(endpoint);
  return segments.length === 1 && /^kyc[0-9A-Za-z_-]+$/.test(segments[0]);
}

function preferLogVar(endpoint) {
  return endpointPathSegments(endpoint).length <= 1;
}

function integerField(object, key) {
  if (!isObject(object) || !(key in object) || object[key] == null) return null;
  const text = String(object[key]).trim();
  if (!text) return null;
  if (/^-?\d+$/.test(text)) return parseInt(text, 10);
  return episodeNumber(text);
}

function fetchAnimeCatalog(http, entry, anime, order) {
  return (async () => {
    const animeId = jStr(anime, 'animeId');
    if (!animeId) return [];
    const detailRes = await http.call({
      url: appendApiPath(entry, `api/v2/bangumi/${encodeURIComponent(animeId)}`),
      headers: { Accept: 'application/json', 'User-Agent': DEFAULT_USER_AGENT },
      timeoutMs: 12000,
      failOnError: true,
    });
    if (!detailRes || !detailRes.ok) return [];
    const detail = parseJson(detailRes.text);
    const bangumi = detail && isObject(detail.bangumi) ? detail.bangumi : null;
    const episodes = bangumi && Array.isArray(bangumi.episodes) ? bangumi.episodes : null;
    if (!episodes) return [];
    const animeTitle = jStr(anime, 'animeTitle') || jStr(bangumi, 'animeTitle');
    const source = jStr(anime, 'source') || jStr(anime, 'site') || jStr(anime, 'provider') || '默认来源';
    const items = [];
    for (const episode of episodes) {
      if (!isObject(episode)) continue;
      const episodeId = jStr(episode, 'episodeId');
      if (!episodeId) continue;
      let episodeName = jStr(episode, 'episodeTitle') || jStr(episode, 'episodeName');
      const episodeNumberValue = integerField(episode, 'episodeNumber');
      if (!episodeName && episodeNumberValue == null) continue;
      if (!episodeName) episodeName = `第${episodeNumberValue}集`;
      const label = animeTitle ? `${animeTitle} · ${episodeName}` : episodeName;
      const commentUrl = appendApiPath(entry, `api/v2/comment/${encodeURIComponent(episodeId)}`, { format: 'xml' });
      items.push({
        name: label,
        url: commentUrl,
        cover: jStr(anime, 'imageUrl') || jStr(bangumi, 'imageUrl'),
        source,
        animeTitle,
        episodeName,
        episodeNumber: episodeNumberValue,
        episodeId,
        animeId,
        order,
      });
    }
    return items;
  })();
}

async function searchLogVarCatalog(http, endpoint, keyword) {
  const searchUrl = appendApiPath(endpoint, 'api/v2/search/anime', { keyword: t2s(keyword) });
  const res = await http.call({
    url: searchUrl,
    headers: { Accept: 'application/json', 'User-Agent': DEFAULT_USER_AGENT },
    timeoutMs: 12000,
    failOnError: true,
  });
  if (!res || !res.ok) throw new Error('HTTP ' + (res ? res.code : 0));
  const root = parseJson(res.text);
  const animes = root && Array.isArray(root.animes) ? root.animes : [];
  if (!animes.length) return [];

  const limited = animes.slice(0, 12);
  const tasks = [];
  let lastError = null;
  for (let i = 0; i < limited.length; i++) {
    const anime = limited[i];
    if (!isObject(anime)) continue;
    tasks.push((async () => {
      try {
        return await fetchAnimeCatalog(http, endpoint, anime, i);
      } catch (e) {
        lastError = e;
        return [];
      }
    })());
  }
  const lists = await Promise.all(tasks);
  const all = [];
  for (const list of lists) all.push(...list);
  if (!all.length && lastError) throw lastError;

  const seen = new Set();
  const deduped = all.filter((item) => {
    if (!item || !item.episodeId) return false;
    const key = `${item.source}\u0000${item.animeTitle}\u0000${item.episodeId}`;
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
  deduped.sort((a, b) => {
    if (a.source !== b.source) return a.source < b.source ? -1 : 1;
    if (a.order !== b.order) return a.order - b.order;
    const an = a.episodeNumber == null ? Number.MAX_SAFE_INTEGER : a.episodeNumber;
    const bn = b.episodeNumber == null ? Number.MAX_SAFE_INTEGER : b.episodeNumber;
    if (an !== bn) return an - bn;
    return a.episodeName < b.episodeName ? -1 : a.episodeName > b.episodeName ? 1 : 0;
  });
  return deduped;
}

function danmakuArrayFrom(text) {
  let root;
  try { root = JSON.parse(text); } catch (e) { return []; }
  if (typeof root === 'string') {
    const value = root.trim();
    if (value.startsWith('[')) {
      try { root = JSON.parse(value); } catch (e) { return []; }
    } else {
      return value ? [{ name: value, url: value }] : [];
    }
  }
  const array = Array.isArray(root) ? root : [root];
  const items = [];
  for (const element of array) {
    let item;
    if (typeof element === 'string') {
      item = { name: element, url: element };
    } else if (isObject(element)) {
      item = {
        name: jStr(element, 'name'),
        url: jStr(element, 'url'),
        source: jStr(element, 'source') || jStr(element, 'site') || jStr(element, 'provider'),
        animeTitle: jStr(element, 'animeTitle'),
        episodeName: jStr(element, 'episodeName') || jStr(element, 'episode'),
        episodeNumber: element.episodeNumber == null ? null : parseInt(element.episodeNumber, 10),
        episodeId: jStr(element, 'episodeId'),
        animeId: jStr(element, 'animeId'),
        order: 0,
      };
    } else {
      continue;
    }
    if (item && item.url) items.push(item);
  }
  return items;
}

async function searchGenericEndpoint(http, endpoint, name, episode) {
  const keyword = t2s(name);
  const ep = t2s(episode == null ? '' : String(episode));
  let text = '';
  if (endpoint.includes('{name}') || endpoint.includes('{episode}')) {
    const url = endpoint.replace(/\{name\}/g, encodeURIComponent(keyword)).replace(/\{episode\}/g, encodeURIComponent(ep));
    const res = await http.call({ url, headers: { 'User-Agent': DEFAULT_USER_AGENT, Accept: 'application/json, text/xml, */*' }, timeoutMs: 12000, failOnError: true });
    if (res.code < 200 || res.code >= 300) throw new Error('HTTP ' + res.code);
    if (!res.text.trim()) throw new Error('弹幕 API 返回为空');
    text = res.text;
  } else {
    const body = `name=${urlEncode(keyword)}&episode=${urlEncode(ep)}`;
    let res = await http.call({
      method: 'POST',
      url: endpoint,
      headers: { 'User-Agent': DEFAULT_USER_AGENT, 'Content-Type': 'application/x-www-form-urlencoded' },
      body,
      timeoutMs: 12000,
      failOnError: false,
    });
    if (res.code === 404 || res.code === 405) {
      let url;
      try {
        const u = new URL(endpoint);
        u.searchParams.set('name', keyword);
        u.searchParams.set('episode', ep);
        url = u.toString();
      } catch (e) { throw new Error('弹幕 API 地址无效'); }
      res = await http.call({ url, headers: { 'User-Agent': DEFAULT_USER_AGENT, Accept: 'application/json, text/xml, */*' }, timeoutMs: 12000, failOnError: false });
    }
    if (res.code < 200 || res.code >= 300) throw new Error('HTTP ' + res.code);
    if (!res.text.trim()) throw new Error('弹幕 API 返回为空');
    text = res.text;
  }
  return danmakuArrayFrom(text);
}

async function searchCatalogViaEndpoint(http, endpoint, keyword, episodeLabel, target) {
  if (looksLikeLogVar(endpoint)) {
    const catalog = await searchLogVarCatalog(http, endpoint, keyword);
    const match = matchCatalog(catalog, keyword, target);
    return match ? [match] : [];
  }
  if (preferLogVar(endpoint)) {
    try {
      const catalog = await searchLogVarCatalog(http, endpoint, keyword);
      if (catalog.length) {
        const match = matchCatalog(catalog, keyword, target);
        return match ? [match] : [];
      }
    } catch (e) {
      // 不是 LogVar 或不支持该接口：回退通用请求
    }
  }
  return searchGenericEndpoint(http, endpoint, keyword, episodeLabel);
}

async function searchCatalogue(http, options, name, episodeLabel, target) {
  const endpoints = options.apiServers || [];
  if (!endpoints.length) return { items: [], error: null, anySuccess: false };
  let lastError = null;
  let anySuccess = false;
  for (const endpoint of endpoints) {
    try {
      const items = await searchCatalogViaEndpoint(http, endpoint, name, episodeLabel, target);
      anySuccess = true;
      if (items && items.length) return { items, item: items[0], server: endpoint, error: null, anySuccess: true };
    } catch (e) {
      lastError = e;
    }
  }
  return { items: [], item: null, server: null, error: lastError, anySuccess };
}

/**
 * 手动搜索弹幕：对全部配置的 API 接口做目录搜索（不做相似度筛选），
 * 返回按作品分组的结果，供前端「选作品 → 选分集」两步流程使用。
 */
async function searchManualCatalog(http, options, keyword) {
  const endpoints = Array.isArray(options && options.apiServers) ? options.apiServers : [];
  const name = String(keyword || '').trim();
  if (!name || !endpoints.length) return [];
  const collected = [];
  await Promise.all(endpoints.map(async (endpoint) => {
    try {
      if (preferLogVar(endpoint)) {
        const catalog = await searchLogVarCatalog(http, endpoint, name);
        if (catalog.length) collected.push({ server: endpoint, episodes: catalog });
        return;
      }
      const list = await searchGenericEndpoint(http, endpoint, name, '');
      if (list.length) {
        collected.push({
          server: endpoint,
          episodes: list.map((it) => ({
            name: it.name,
            url: it.url,
            cover: it.cover || '',
            source: it.source || '自定义接口',
            animeTitle: it.animeTitle || name,
            episodeName: it.episodeName || it.name,
            episodeNumber: it.episodeNumber == null ? null : it.episodeNumber,
            episodeId: it.episodeId || it.url,
            animeId: it.animeId || '',
            order: 0,
          })),
        });
      }
    } catch (e) {
      // 单个接口失败不影响其它接口的结果
    }
  }));
  // 按接口 → 作品（来源+标题）两级分组，组内按集数排序
  const works = [];
  for (const entry of collected) {
    const groups = new Map();
    for (const ep of entry.episodes) {
      const title = ep.animeTitle || ep.name || name;
      const key = `${ep.source || ''}\u0000${title}`;
      if (!groups.has(key)) {
        groups.set(key, { server: entry.server, title, source: ep.source || '目录', cover: '', episodes: [] });
      }
      const group = groups.get(key);
      if (!group.cover && ep.cover) group.cover = ep.cover;
      group.episodes.push(ep);
    }
    for (const group of groups.values()) {
      group.episodes.sort((a, b) => {
        const an = a.episodeNumber == null ? Number.MAX_SAFE_INTEGER : a.episodeNumber;
        const bn = b.episodeNumber == null ? Number.MAX_SAFE_INTEGER : b.episodeNumber;
        if (an !== bn) return an - bn;
        return String(a.episodeName || a.name).localeCompare(String(b.episodeName || b.name));
      });
      works.push(group);
    }
  }
  return works;
}

async function fetchCatalogueComments(http, item) {
  if (!item || !item.url) return [];
  if (!/^https?:\/\//i.test(item.url)) return [];
  const res = await http.call({
    url: item.url,
    headers: { Accept: 'application/json, text/xml, */*', 'User-Agent': DEFAULT_USER_AGENT },
    // 服务端首次生成整集弹幕可能较慢（实测偶发 >15s），放宽到 25s
    timeoutMs: 25000,
    failOnError: true,
    maxBytes: MAX_RESPONSE_BYTES * 4,
  });
  if (!res || !res.ok) return [];
  return normalizeDanmaku(res.text).comments;
}

// ------------------------------------------------------------ chain

function makeResult(comments, server, mode, extra = {}) {
  const result = {
    comments: comments || [],
    server: server == null ? null : server,
    mode: mode == null ? null : mode,
    label: extra.label == null ? null : extra.label,
    playlink: extra.playlink == null ? null : extra.playlink,
    candidate: extra.candidate || null,
    isEmpty() { return !this.comments || this.comments.length === 0; },
    isAffinityWorthRemembering() {
      return (this.mode === 'api' || this.mode === 'fallback') && !!this.server;
    },
  };
  return result;
}

function emptyResult() {
  return makeResult([], null, null);
}

function rawToAss(comments) {
  return {
    comments,
    kind: 'comments',
  };
}

async function probeAffinity(http, query, options) {
  const server = options.affinityServer;
  const mode = options.affinityMode;
  if (!server || !mode) return emptyResult();
  if (mode !== 'api' && mode !== 'fallback') return emptyResult();
  if (!isServerConfigured(server, options.apiServers) && !isServerConfigured(server, options.fallbackServers)) return emptyResult();
  try {
    const parsed = mode === 'api'
      ? await fetchExtcomment(http, server, query, true)
      : await fetchFallback(http, server, query);
    if (parsed.comments.length) return makeResult(parsed.comments, server, mode);
  } catch (e) { /* 继续完整回退链 */ }
  return emptyResult();
}

async function runExtcomment(http, query, options) {
  const servers = extcommentServers(options.apiServers, null);
  if (!servers.length) return emptyResult();
  const calls = servers.map((server) => (async () => {
    try {
      const parsed = await fetchExtcomment(http, server, query, false);
      return { server, comments: parsed.comments };
    } catch (e) {
      return { server, comments: [] };
    }
  })());
  const results = await Promise.all(calls);
  for (const entry of results) {
    if (entry.comments.length) return makeResult(entry.comments, entry.server, 'api');
  }
  return emptyResult();
}

async function runFallback(http, query, options) {
  const servers = options.fallbackServers || [];
  if (!servers.length) return emptyResult();
  // 并发请求各兜底节点，但仍按配置顺序选第一个有数据的节点（保持优先级且不被慢节点串行拖累）。
  const results = await Promise.all(servers.map(async (server) => {
    try {
      const parsed = await fetchFallback(http, server, query);
      return { server, comments: parsed.comments };
    } catch (e) {
      return { server, comments: [] };
    }
  }));
  for (const entry of results) {
    if (entry.comments.length) return makeResult(entry.comments, entry.server, 'fallback');
  }
  return emptyResult();
}

async function forUrl(http, query, options = {}) {
  if (!query) return emptyResult();
  const opts = Object.assign({ apiServers: [], fallbackServers: [], autoSearchAssociate: true, autoSearchStrict: true, autoSearchTmdb: false, tmdbApiKey: '' }, options);
  for (const source of SITE_SOURCES) {
    if (!source.accepts(query)) continue;
    try {
      const comments = await source.fetch(http, query);
      if (comments && comments.length) return makeResult(comments, source.id, 'site');
    } catch (e) {
      // 站点直连失败静默回退到下一种来源
    }
  }
  const affinity = await probeAffinity(http, query, opts);
  if (!affinity.isEmpty()) return affinity;
  const extcomment = await runExtcomment(http, query, opts);
  if (!extcomment.isEmpty()) return extcomment;
  return runFallback(http, query, opts);
}

async function forTitleAssociation(http, title, episode, options = {}) {
  const opts = Object.assign({ apiServers: [], fallbackServers: [], autoSearchAssociate: true, autoSearchStrict: true, autoSearchTmdb: false, tmdbApiKey: '' }, options);
  if (opts.autoSearchAssociate === false) return emptyResult();
  if (!title || episode == null) return emptyResult();
  let translated = null;
  if (opts.autoSearchTmdb && !isChinese(title) && opts.tmdbApiKey) {
    translated = await tmdbTitle(http, opts.tmdbApiKey, title, 'tv');
  }
  for (const searchTitle of buildAutoSearchTitles(title, opts.autoSearchTmdb, translated)) {
    const search = await k360Search(http, searchTitle, null);
    const candidate = chooseStrictK360(search, searchTitle);
    if (!candidate) continue;
    const playlink = await k360ResolveEpisode(http, search, candidate, episode);
    if (!playlink) continue;
    const chained = await forUrl(http, playlink, opts);
    const label = normalizeAutoTitle(candidate.title);
    if (chained.isEmpty()) {
      return makeResult([], candidate.site, 'extra', { label, playlink, candidate });
    }
    return makeResult(chained.comments, chained.server, 'extra', { label, playlink, candidate });
  }
  return emptyResult();
}

async function forStoredExtra(http, extra, episode, options = {}) {
  if (!extra || !extra.id || !extra.site || !extra.classType || episode == null) return emptyResult();
  let siteName = extra.siteName;
  if (!siteName) {
    const found = SOURCE_ORDER.find((entry) => entry[1] === extra.site);
    siteName = found ? found[0] : '';
  }
  const candidate = {
    title: extra.title || '',
    classType: extra.classType,
    id: extra.id,
    site: extra.site,
    siteName: siteName || '',
    playlink: extra.playlink || '',
    year: extra.year || '',
  };
  const playlink = await k360ResolveEpisode(http, { items: [], series: {} }, candidate, episode);
  if (!playlink) return emptyResult();
  const chained = await forUrl(http, playlink, options);
  const label = normalizeAutoTitle(candidate.title);
  if (chained.isEmpty()) return makeResult([], candidate.site, 'extra', { label, playlink, candidate });
  return makeResult(chained.comments, chained.server, 'extra', { label, playlink, candidate });
}

module.exports = {
  DEFAULT_API_SERVERS,
  DEFAULT_FALLBACK_SERVERS,
  DEFAULT_TMDB_API_KEY,
  DEFAULT_USER_AGENT,
  stripRemark,
  normalizeServer,
  sameServer,
  parseServerList,
  fallbackServersFrom,
  extcommentServers,
  isServerConfigured,
  urlEncode,
  percentDecode,
  extcommentUrl,
  fallbackUrl,
  createHttpTransport,
  normalizeColor,
  normalizeDanmaku,
  parseXmlComments,
  commentsToXml,
  parseK360Search,
  parseK360EpisodesV2,
  parseK360EpisodesV1,
  parseK360Number,
  chooseStrictK360,
  buildAutoSearchTitles,
  splitAutoTitleYear,
  leadingChineseTitle,
  k360CatOf,
  tmdbDecodeKey,
  endpointPathSegments,
  looksLikeLogVar,
  preferLogVar,
  danmakuArrayFrom,
  searchLogVarCatalog,
  searchCatalogue,
  searchManualCatalog,
  searchCatalogViaEndpoint,
  fetchCatalogueComments,
  forUrl,
  forTitleAssociation,
  forStoredExtra,
  emptyResult,
  makeResult,
  SITE_SOURCES,
};

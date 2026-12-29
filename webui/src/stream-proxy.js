'use strict';

/**
 * 远程/浏览器播放的媒体流代理。
 *
 * Docker/远程模式的基础媒体流代理：把点播源解析出的媒体地址以上游请求头代为转发。
 * 浏览器播放默认使用 TranscodeService 的按需转码 HLS；本代理仍负责原始流（外置 mpv、
 * 转码源、直播或转码失败回退）以及外置播放进度跟踪。每个播放会话生成一个 playToken，
 * 子资源（HLS 分片、密钥、子播放列表）通过 HMAC 签名 URL 继续经本代理访问，
 * 既避免浏览器直连 CORS/防盗链，也避免把代理变成任意 URL 的开放转发器。
 */

const http = require('http');
const https = require('https');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { URL, fileURLToPath, pathToFileURL } = require('url');
const { AppError } = require('./util');

const STREAM_PREFIX = '/api/stream/';
const ASSET_PREFIX = '/api/danmaku/asset/';
const MAX_PLAYLIST_BYTES = 4 * 1024 * 1024;
const MAX_REDIRECTS = 5;
const REQUEST_TIMEOUT_MS = 30000;
const DEFAULT_USER_AGENT = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36';

const MEDIA_MIME = {
  '.mp4': 'video/mp4',
  '.m4v': 'video/mp4',
  '.webm': 'video/webm',
  '.mkv': 'video/x-matroska',
  '.mov': 'video/quicktime',
  '.ogv': 'video/ogg',
  '.avi': 'video/x-msvideo',
  '.flv': 'video/x-flv',
  '.ts': 'video/mp2t',
  '.m2ts': 'video/mp2t',
  '.mp3': 'audio/mpeg',
  '.m4a': 'audio/mp4',
  '.aac': 'audio/aac',
  '.ogg': 'audio/ogg',
  '.flac': 'audio/flac',
  '.m3u8': 'application/vnd.apple.mpegurl',
  '.mpd': 'application/dash+xml',
  '.vtt': 'text/vtt; charset=utf-8',
  '.srt': 'application/x-subrip; charset=utf-8',
  '.ass': 'text/x-ssa; charset=utf-8',
};

const BLOCKED_UPSTREAM_HEADERS = new Set([
  'host', 'connection', 'content-length', 'transfer-encoding', 'accept-encoding',
  'range', 'if-range', 'proxy-connection', 'proxy-authorization', 'upgrade', 'te',
]);

function mediaMimeForPath(value) {
  let pathname = String(value || '');
  try { pathname = new URL(pathname).pathname; } catch (e) { /* keep */ }
  return MEDIA_MIME[path.posix.extname(pathname).toLowerCase()] || '';
}

/** 判断浏览器播放器应使用的引擎。 */
function classifyMedia(target, format = '') {
  let pathname = '';
  const text = String(target || '');
  try {
    if (/^(https?|file):/i.test(text)) pathname = new URL(text).pathname.toLowerCase();
  } catch (e) { /* ignore */ }
  if (!pathname) pathname = text.toLowerCase().split(/[?#]/)[0];
  const ext = path.posix.extname(pathname);
  const fmt = String(format || '').toLowerCase();
  if (/mpegurl|m3u8/.test(fmt) || ext === '.m3u8'
    || /\.m3u8(?:$|[?#&=])/i.test(text)) return 'hls';
  if (/(?:x-)?flv/.test(fmt) || ext === '.flv') return 'flv';
  if (/mp2t|mpegts/.test(fmt) || ext === '.ts' || ext === '.m2ts') return 'mpegts';
  if (ext === '.mpd' || /dash/.test(fmt)) return 'dash';
  return 'file';
}

function cleanTarget(value) {
  const text = String(value == null ? '' : value).trim();
  if (!text) throw new AppError('播放地址为空');
  let target = text;
  if (/^https?:/i.test(target)) {
    const parsed = new URL(target);
    parsed.hash = '';
    target = parsed.href;
  } else if (/^file:/i.test(target)) {
    const parsed = new URL(target);
    parsed.hash = '';
    target = parsed.href;
  } else if (target.startsWith('/')) {
    target = pathToFileURL(target).href;
  } else {
    throw new AppError('不支持的播放地址：' + target.slice(0, 80));
  }
  return target;
}

function sanitizeUpstreamHeaders(headers) {
  const out = {};
  if (!headers || typeof headers !== 'object') return out;
  for (const [rawKey, rawValue] of Object.entries(headers)) {
    const key = String(rawKey || '').trim();
    if (!key || BLOCKED_UPSTREAM_HEADERS.has(key.toLowerCase())) continue;
    if (!/^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/.test(key)) continue;
    if (rawValue === undefined || rawValue === null) continue;
    const value = String(rawValue).replace(/[\r\n]+/g, ' ').trim();
    if (!value) continue;
    out[key] = value;
  }
  return out;
}

function sendProxyError(res, status, message) {
  if (res.headersSent) {
    try { res.end(); } catch (e) { /* ignore */ }
    return;
  }
  const body = message || '流代理请求失败';
  res.writeHead(status, {
    'Content-Type': 'text/plain; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
  });
  res.end(body);
}

function parseRangeHeader(value, size) {
  const text = String(value || '').trim();
  if (!text) return null;
  const match = /^bytes=(\d*)-(\d*)$/i.exec(text);
  if (!match) return { invalid: true };
  if (match[1] === '' && match[2] === '') return { invalid: true };
  let start;
  let end;
  if (match[1] === '') {
    const suffix = Number(match[2]);
    if (!Number.isFinite(suffix) || suffix <= 0) return { invalid: true };
    start = Math.max(0, size - suffix);
    end = size - 1;
  } else {
    start = Number(match[1]);
    end = match[2] === '' ? size - 1 : Number(match[2]);
  }
  if (!Number.isFinite(start) || !Number.isFinite(end) || start < 0 || start >= size || end < start) {
    return { invalid: true };
  }
  end = Math.min(end, size - 1);
  return { start, end };
}

/** 从 MP4 的 mvhd box 中读取总时长（毫秒）；不是 MP4 或未找到则返回 0。 */
function parseMvhdDurationMs(buffer) {
  if (!buffer || buffer.length < 20) return 0;
  const needle = Buffer.from('mvhd', 'ascii');
  let idx = buffer.indexOf(needle);
  while (idx >= 0) {
    const p = idx + 4;
    const version = p < buffer.length ? buffer[p] : -1;
    let timescale = 0;
    let duration = 0;
    if (version === 1 && p + 4 + 16 + 4 + 8 <= buffer.length) {
      timescale = buffer.readUInt32BE(p + 4 + 16);
      duration = Number(buffer.readBigUInt64BE(p + 4 + 20));
    } else if (version === 0 && p + 4 + 8 + 4 + 4 <= buffer.length) {
      timescale = buffer.readUInt32BE(p + 4 + 8);
      duration = buffer.readUInt32BE(p + 4 + 12);
    }
    if (timescale > 0 && duration > 0 && Number.isFinite(duration)) {
      const seconds = duration / timescale;
      if (seconds > 0 && seconds < 30 * 86400) return Math.round(seconds * 1000);
    }
    idx = buffer.indexOf(needle, idx + 4);
  }
  return 0;
}

function readEbmlId(buf, pos) {
  if (pos >= buf.length) return null;
  const first = buf[pos];
  if (first === 0) return null;
  let len = 1;
  let mask = 0x80;
  while (len <= 4 && (first & mask) === 0) { mask >>= 1; len += 1; }
  if (len > 4 || pos + len > buf.length) return null;
  let value = 0;
  for (let i = 0; i < len; i += 1) value = value * 256 + buf[pos + i];
  return { len, value };
}

function readEbmlSize(buf, pos) {
  if (pos >= buf.length) return null;
  const first = buf[pos];
  if (first === 0) return null;
  let len = 1;
  let mask = 0x80;
  while (len <= 8 && (first & mask) === 0) { mask >>= 1; len += 1; }
  if (len > 8 || pos + len > buf.length) return null;
  let value = BigInt(first & (mask - 1));
  let allOnes = (first & (mask - 1)) === (mask - 1);
  for (let i = 1; i < len; i += 1) {
    value = (value << 8n) | BigInt(buf[pos + i]);
    if (buf[pos + i] !== 0xff) allOnes = false;
  }
  if (!allOnes && value > BigInt(Number.MAX_SAFE_INTEGER)) return null;
  return { len, size: allOnes ? Infinity : Number(value), unknown: allOnes };
}

/** 解析 Matroska/WebM 头部信息：Segment → Info → TimecodeScale + Duration（毫秒）。 */
function parseMkvDurationMs(buf) {
  if (!buf || buf.length < 16) return 0;
  let pos = 0;
  let id = readEbmlId(buf, pos);
  if (!id || id.value !== 0x1a45dfa3) return 0;
  pos += id.len;
  let size = readEbmlSize(buf, pos);
  if (!size || size.unknown) return 0;
  pos += size.len + size.size;
  id = readEbmlId(buf, pos);
  if (!id || id.value !== 0x18538067) return 0;
  pos += id.len;
  size = readEbmlSize(buf, pos);
  if (!size) return 0;
  pos += size.len;
  const segEnd = size.unknown ? buf.length : Math.min(buf.length, pos + size.size);
  for (let guard = 0; guard < 64 && pos + 2 <= segEnd; guard += 1) {
    const childId = readEbmlId(buf, pos);
    if (!childId) break;
    pos += childId.len;
    const childSize = readEbmlSize(buf, pos);
    if (!childSize) break;
    pos += childSize.len;
    if (childId.value === 0x1549a966) {
      if (childSize.unknown) return 0;
      const infoEnd = Math.min(segEnd, pos + childSize.size);
      let timecodeScale = 1000000;
      let duration = 0;
      let p = pos;
      for (let i = 0; i < 64 && p + 2 <= infoEnd; i += 1) {
        const subId = readEbmlId(buf, p);
        if (!subId) break;
        p += subId.len;
        const subSize = readEbmlSize(buf, p);
        if (!subSize || subSize.unknown) break;
        p += subSize.len;
        const end = p + subSize.size;
        if (end > buf.length || end > infoEnd) break;
        if (subId.value === 0x2ad7b1) {
          let scale = 0;
          for (let k = 0; k < subSize.size; k += 1) scale = scale * 256 + buf[p + k];
          if (scale > 0) timecodeScale = scale;
        } else if (subId.value === 0x4489) {
          if (subSize.size === 4) duration = buf.readFloatBE(p);
          else if (subSize.size === 8) duration = buf.readDoubleBE(p);
        }
        p = end;
      }
      if (duration > 0) {
        const ms = Math.round(duration * timecodeScale / 1e6);
        if (ms > 0 && ms < 30 * 86400 * 1000) return ms;
      }
      return 0;
    }
    if (childSize.unknown) break;
    pos += childSize.size;
  }
  return 0;
}

/** 只读取流的前 limit 字节后销毁上游，避免探测元数据时下载整个文件。 */
function readStreamPrefix(stream, limit) {
  return new Promise((resolve) => {
    const chunks = [];
    let size = 0;
    let settled = false;
    const finish = () => {
      if (settled) return;
      settled = true;
      try { stream.destroy(); } catch (e) { /* ignore */ }
      resolve(Buffer.concat(chunks).subarray(0, limit));
    };
    stream.on('data', (chunk) => {
      if (settled) return;
      chunks.push(chunk);
      size += chunk.length;
      if (size >= limit) finish();
    });
    stream.on('end', finish);
    stream.on('close', finish);
    stream.on('error', finish);
  });
}

function readStreamLimited(stream, limit) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    let settled = false;
    const fail = (error) => {
      if (settled) return;
      settled = true;
      try { stream.destroy(); } catch (e) { /* ignore */ }
      reject(error);
    };
    stream.on('data', (chunk) => {
      size += chunk.length;
      if (size > limit) {
        fail(new AppError('播放列表超过大小限制', 502));
        return;
      }
      chunks.push(chunk);
    });
    stream.on('end', () => {
      if (settled) return;
      settled = true;
      resolve(Buffer.concat(chunks));
    });
    stream.on('error', fail);
    stream.on('aborted', () => fail(new AppError('上游连接中断', 502)));
  });
}

class StreamProxy {
  constructor({ secret, requestTimeoutMs = REQUEST_TIMEOUT_MS, allowedLocalDirs = null } = {}) {
    this.secret = secret || crypto.randomBytes(32).toString('hex');
    this.requestTimeoutMs = requestTimeoutMs;
    this.sessions = new Map();
    // null 表示不做目录限制（仅直接使用 StreamProxy 时）；[] 表示禁止一切本地文件。
    this.allowedLocalDirs = Array.isArray(allowedLocalDirs)
      ? allowedLocalDirs.map((dir) => {
        try { return fs.realpathSync(dir); } catch (e) { return path.resolve(String(dir)); }
      })
      : null;
  }

  _isAllowedLocalFile(file) {
    if (this.allowedLocalDirs === null) return true;
    let real;
    try { real = fs.realpathSync(file); } catch (e) { return false; }
    return this.allowedLocalDirs.some((dir) => real === dir || real.startsWith(dir + path.sep));
  }

  _signature(token, target) {
    return crypto.createHmac('sha256', this.secret)
      .update(String(token) + '\n' + String(target))
      .digest('base64url')
      .slice(0, 24);
  }

  _safeEqual(expected, actual) {
    const expectedBuf = Buffer.from(String(expected || ''), 'utf8');
    const actualBuf = Buffer.from(String(actual || ''), 'utf8');
    if (expectedBuf.length !== actualBuf.length) return false;
    try { return crypto.timingSafeEqual(expectedBuf, actualBuf); } catch (e) { return false; }
  }

  verify(token, signature, target) {
    return this._safeEqual(this._signature(token, target), signature);
  }

  urlFor(token, target) {
    const encoded = Buffer.from(String(target), 'utf8').toString('base64url');
    return STREAM_PREFIX + encodeURIComponent(String(token)) + '/' + this._signature(token, target) + '/' + encoded;
  }

  /**
   * 注册播放会话并返回首个代理地址。
   * 解析出的地址既可以是 http(s)，也可以是服务端本地文件路径（file://）。
   */
  openSession(token, { url, headers } = {}) {
    const id = String(token || '');
    if (!id) throw new AppError('缺少播放会话标识');
    const target = cleanTarget(url);
    const type = classifyMedia(target);
    const session = {
      target,
      headers: sanitizeUpstreamHeaders(headers),
      assets: new Map(),
      createdAt: Date.now(),
      // 外置播放进度跟踪：播放列表分片时间线（目标地址 -> 起播毫秒/时长）与最近一次媒体请求位置
      segments: new Map(),
      progress: null,
      durationMs: 0,
      external: false,
      startPositionMs: null,
      rangeSeek: null,
      _durationProbe: null,
    };
    this.sessions.set(id, session);
    return {
      url: this.urlFor(id, target),
      type,
      target,
      headers: session.headers,
    };
  }

  /**
   * 标记当前播放会话是否处于「外置 App 播放」状态：
   * 进入时清空旧的进度记录；离开时停止跟踪，避免浏览器自己的分片/Range 请求相互干扰。
   */
  setExternal(token, active, { startPositionMs } = {}) {
    const session = this.sessions.get(String(token || ''));
    if (!session) return;
    const next = !!active;
    if (next && !session.external) {
      session.progress = null;
      session.rangeSeek = null;
      const start = Number(startPositionMs);
      session.startPositionMs = Number.isFinite(start) && start >= 0 ? Math.round(start) : null;
    }
    if (!next) {
      session.startPositionMs = null;
      session.rangeSeek = null;
    }
    session.external = next;
  }

  /**
   * 记录外置播放期间媒体请求对应的播放位置（返回网页时用来同步用户拖动后的进度）。
   * 对 HLS 分片，通过相邻两次分片请求的「位置增量 vs 时间增量」判断是否发生了拖动/暂停：
   * 连续播放/预取时两者接近；拖动进度条时位置会大幅跳变，据此标记 seeked。
   */
  noteProgress(token, positionMs, { kind = '', durationMs = 0, segmentDurationMs = 0 } = {}) {
    const session = this.sessions.get(String(token || ''));
    if (!session || !session.external) return;
    const position = Number(positionMs);
    if (!Number.isFinite(position) || position < 0) return;
    const duration = Number(durationMs);
    if (Number.isFinite(duration) && duration > 0) {
      session.durationMs = Math.max(session.durationMs || 0, Math.round(duration));
    }
    const now = Date.now();
    const segMs = Math.max(0, Math.round(Number(segmentDurationMs) || 0));
    const prev = session.progress;
    let seeked = !!(prev && prev.seeked);
    if (kind === 'segment' && !seeked) {
      if (prev && prev.kind === 'segment') {
        const deltaPos = position - prev.positionMs;
        const deltaAt = Math.max(0, now - prev.at);
        const threshold = Math.max(10000, Math.max(segMs, prev.segmentDurationMs || 0) + 3000);
        if (Math.abs(deltaPos - deltaAt) > threshold) seeked = true;
      } else if (!prev && Number.isFinite(session.startPositionMs)) {
        // 首个分片起点正常应落在起播位置所在分片内（允许预取领先一个分片）
        const lead = position - session.startPositionMs;
        const behind = session.startPositionMs - position;
        if (lead > Math.max(segMs * 2, 8000) || behind > Math.max(segMs, 1000)) seeked = true;
      }
    }
    session.progress = {
      positionMs: Math.round(position),
      at: now,
      kind: String(kind || ''),
      segmentDurationMs: segMs,
      seeked,
    };
  }

  /** 学习当前会话的媒体总时长（前端上报、回传信息或播放列表总时长）。 */
  setDuration(token, durationMs) {
    const session = this.sessions.get(String(token || ''));
    const value = Number(durationMs);
    if (!session || !Number.isFinite(value) || value <= 0) return;
    session.durationMs = Math.max(session.durationMs || 0, Math.round(value));
  }

  /** 读取当前会话最近一次媒体请求跟踪到的播放位置。 */
  getProgress(token) {
    const session = this.sessions.get(String(token || ''));
    if (!session || !session.progress) return null;
    return {
      positionMs: session.progress.positionMs,
      at: session.progress.at,
      kind: session.progress.kind,
      segmentDurationMs: session.progress.segmentDurationMs,
      seeked: !!session.progress.seeked,
      durationMs: session.durationMs || 0,
    };
  }

  /**
   * 单文件播发（Range）按起始字节占文件比例估算播放位置：
   * 已知总时长时立即换算；未知时记录 rangeSeek 并在后台探测 MP4 时长（返回前会等待）。
   */
  _noteRangeProgress(token, startByte, totalBytes) {
    const session = this.sessions.get(String(token || ''));
    if (!session || !session.external) return;
    const start = Number(startByte);
    const total = Number(totalBytes);
    if (!Number.isFinite(start) || start <= 0 || !Number.isFinite(total) || total <= 0) return;
    session.rangeSeek = { startByte: start, totalBytes: total, at: Date.now() };
    const durationMs = session.durationMs || 0;
    if (durationMs > 0) {
      const ratio = Math.min(1, Math.max(0, start / total));
      this.noteProgress(token, Math.round(ratio * durationMs), { kind: 'range', durationMs });
      return;
    }
    this.ensureDuration(token).catch(() => {});
  }

  /** 外置 Range 请求是否还在等待总时长探测（返回网页结束外置前调用 ensureDuration 等待）。 */
  needsRangeDuration(token) {
    const session = this.sessions.get(String(token || ''));
    return !!(session && session.external && session.rangeSeek && !(session.durationMs > 0));
  }

  /**
   * 探测当前会话媒体总时长（毫秒）：仅支持单文件 MP4/MOV（沿顶层 box 跳到 moov/mvhd），
   * 本地文件与远程 Range 请求都可用；失败/其他格式返回 0。已学习到时长时直接返回。
   */
  ensureDuration(token, { timeoutMs = 3000 } = {}) {
    const session = this.sessions.get(String(token || ''));
    if (!session) return Promise.resolve(0);
    if (session.durationMs > 0) return Promise.resolve(session.durationMs);
    if (session._durationProbe) return session._durationProbe;
    const probe = (async () => {
      let durationMs = 0;
      try {
        if (/^file:/i.test(session.target)) {
          let file;
          try { file = fileURLToPath(session.target); } catch (e) { file = ''; }
          if (file && this._isAllowedLocalFile(file)) {
            durationMs = this._probeMp4LocalDuration(file) || this._probeMkvLocalDuration(file);
          }
        } else if (/^https?:/i.test(session.target)) {
          durationMs = await this._probeMp4RemoteDuration(session, session.target);
          if (!(durationMs > 0)) durationMs = await this._probeMkvRemoteDuration(session, session.target);
        }
      } catch (e) {
        durationMs = 0;
      }
      if (durationMs > 0) {
        session.durationMs = Math.max(session.durationMs || 0, durationMs);
        if (session.external && session.rangeSeek) {
          const rs = session.rangeSeek;
          const ratio = Math.min(1, Math.max(0, rs.startByte / rs.totalBytes));
          this.noteProgress(token, Math.round(ratio * durationMs), { kind: 'range', durationMs });
        }
      }
      session._durationProbe = null;
      return durationMs;
    })();
    session._durationProbe = probe;
    const timeout = new Promise((resolve) => {
      const timer = setTimeout(() => resolve(0), Math.max(200, Number(timeoutMs) || 3000));
      if (timer.unref) timer.unref();
    });
    return Promise.race([probe, timeout]);
  }

  _probeMp4LocalDuration(file) {
    let stat;
    try { stat = fs.statSync(file); } catch (e) { return 0; }
    if (!stat.isFile() || stat.size < 16) return 0;
    let fd;
    try { fd = fs.openSync(file, 'r'); } catch (e) { return 0; }
    let closed = false;
    const close = () => {
      if (closed) return;
      closed = true;
      try { fs.closeSync(fd); } catch (e) { /* ignore */ }
    };
    try {
      return this._probeMp4DurationSync(readerSync(fd, stat.size), stat.size);
    } finally {
      close();
    }
  }

  async _probeMp4RemoteDuration(session, target) {
    const first = await this._fetchUpstreamRange(session, target, 0, 16);
    if (!first || !(first.totalSize > 16)) return 0;
    const totalSize = first.totalSize;
    const headCache = first.body;
    const reader = async (offset, length) => {
      if (offset === 0 && length <= headCache.length) return headCache.subarray(0, length);
      const res = await this._fetchUpstreamRange(session, target, offset, length);
      if (!res || res.status >= 400) return Buffer.alloc(0);
      // 上游不支持 Range 却返回 200（从头开始）时，偏移读取不可用
      if (offset > 0 && res.status === 200) return Buffer.alloc(0);
      return res.body;
    };
    return this._probeMp4DurationFromReader(reader, totalSize);
  }

  /** 用一次 Range 请求读取上游指定偏移的少量字节（读完即断开，不下载整个文件）。 */
  async _fetchUpstreamRange(session, target, offset, length) {
    const start = Math.max(0, Math.round(Number(offset) || 0));
    const end = start + Math.max(1, Math.round(Number(length) || 0)) - 1;
    const headers = Object.assign({
      'User-Agent': DEFAULT_USER_AGENT,
      'Accept': '*/*',
    }, session.headers, {
      'Accept-Encoding': 'identity',
      Range: `bytes=${start}-${end}`,
    });
    const upstream = await this._requestFollowing(target, { method: 'GET', headers });
    const res = upstream.res;
    const status = res.statusCode || 502;
    if (status < 200 || status >= 300) {
      try { res.destroy(); } catch (e) { /* ignore */ }
      try { upstream.req.destroy(); } catch (e) { /* ignore */ }
      return { status, body: Buffer.alloc(0), totalSize: 0 };
    }
    const contentRange = String(res.headers['content-range'] || '');
    const match = /^bytes\s+(\d+)-(\d+)\/(\d+)$/i.exec(contentRange.trim());
    let totalSize = match ? Number(match[3]) : 0;
    if (!totalSize && status === 200) totalSize = Number(res.headers['content-length'] || 0);
    const want = end - start + 1;
    const body = await readStreamPrefix(res, want);
    try { upstream.req.destroy(); } catch (e) { /* ignore */ }
    return { status, body, totalSize };
  }

  async _probeMp4DurationFromReader(readAt, totalSize) {
    let offset = 0;
    for (let i = 0; i < 32 && offset + 8 <= totalSize; i += 1) {
      const head = await readAt(offset, 16);
      if (!head || head.length < 8) return 0;
      let size = head.readUInt32BE(0);
      const type = head.toString('ascii', 4, 8);
      if (!/^[\x20-\x7e]{4}$/.test(type)) return 0;
      let headerSize = 8;
      if (size === 1) {
        if (head.length < 16) return 0;
        const big = head.readBigUInt64BE(8);
        if (big > BigInt(Number.MAX_SAFE_INTEGER)) return 0;
        size = Number(big);
        headerSize = 16;
      } else if (size === 0) {
        size = totalSize - offset;
      }
      if (!Number.isFinite(size) || size < headerSize) return 0;
      if (type === 'moov') {
        const take = Math.min(size - headerSize, 256 * 1024);
        const body = await readAt(offset + headerSize, take);
        return parseMvhdDurationMs(body || Buffer.alloc(0));
      }
      offset += size;
    }
    return 0;
  }

  _probeMkvLocalDuration(file) {
    let fd;
    try { fd = fs.openSync(file, 'r'); } catch (e) { return 0; }
    try {
      const buf = Buffer.alloc(64 * 1024);
      const read = fs.readSync(fd, buf, 0, buf.length, 0);
      return parseMkvDurationMs(buf.subarray(0, read));
    } catch (e) {
      return 0;
    } finally {
      try { fs.closeSync(fd); } catch (e) { /* ignore */ }
    }
  }

  async _probeMkvRemoteDuration(session, target) {
    const res = await this._fetchUpstreamRange(session, target, 0, 64 * 1024);
    if (!res || res.status >= 300 || !res.body || res.body.length < 16) return 0;
    return parseMkvDurationMs(res.body);
  }

  _probeMp4DurationSync(readAtSync, totalSize) {
    let offset = 0;
    for (let i = 0; i < 32 && offset + 8 <= totalSize; i += 1) {
      const head = readAtSync(offset, 16);
      if (!head || head.length < 8) return 0;
      let size = head.readUInt32BE(0);
      const type = head.toString('ascii', 4, 8);
      if (!/^[\x20-\x7e]{4}$/.test(type)) return 0;
      let headerSize = 8;
      if (size === 1) {
        if (head.length < 16) return 0;
        const big = head.readBigUInt64BE(8);
        if (big > BigInt(Number.MAX_SAFE_INTEGER)) return 0;
        size = Number(big);
        headerSize = 16;
      } else if (size === 0) {
        size = totalSize - offset;
      }
      if (!Number.isFinite(size) || size < headerSize) return 0;
      if (type === 'moov') {
        const take = Math.min(size - headerSize, 256 * 1024);
        const body = readAtSync(offset + headerSize, take);
        return parseMvhdDurationMs(body || Buffer.alloc(0));
      }
      offset += size;
    }
    return 0;
  }

  closeSession(token) {
    this.sessions.delete(String(token || ''));
  }

  hasSession(token) {
    return this.sessions.has(String(token || ''));
  }

  _assetSignature(token, name) {
    return crypto.createHmac('sha256', this.secret)
      .update('asset\n' + String(token) + '\n' + String(name))
      .digest('base64url')
      .slice(0, 24);
  }

  /** 会话级虚拟文本资源（例如弹幕 ASS 字幕）的签名地址，供外置播放器直接拉取。 */
  assetUrl(token, name) {
    const id = String(token || '');
    const assetName = String(name || '');
    return ASSET_PREFIX + encodeURIComponent(id) + '/' + this._assetSignature(id, assetName) + '/' + encodeURIComponent(assetName);
  }

  setAsset(token, name, { content, contentType } = {}) {
    const id = String(token || '');
    const assetName = String(name || '').trim();
    const session = this.sessions.get(id);
    if (!session || !/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(assetName)) return '';
    const body = Buffer.isBuffer(content) ? content : Buffer.from(String(content == null ? '' : content), 'utf8');
    session.assets.set(assetName, {
      body,
      contentType: String(contentType || 'application/octet-stream'),
      updatedAt: Date.now(),
    });
    return this.assetUrl(id, assetName);
  }

  async serveAsset(req, res, pathname) {
    const method = req.method || 'GET';
    if (method !== 'GET' && method !== 'HEAD') {
      sendProxyError(res, 405, 'Method Not Allowed');
      return;
    }
    const rest = String(pathname || '').slice(ASSET_PREFIX.length);
    const parts = rest.split('/');
    if (parts.length !== 3) {
      sendProxyError(res, 404, '资源地址无效');
      return;
    }
    let token;
    let name;
    try {
      token = decodeURIComponent(parts[0]);
      name = decodeURIComponent(parts[2]);
    } catch (e) {
      sendProxyError(res, 400, '资源地址无效');
      return;
    }
    const session = this.sessions.get(token);
    if (!session) {
      sendProxyError(res, 410, '播放会话已失效，请重新开始播放');
      return;
    }
    if (!this._safeEqual(this._assetSignature(token, name), parts[1])) {
      sendProxyError(res, 403, '资源签名无效');
      return;
    }
    const asset = session.assets.get(name);
    if (!asset) {
      sendProxyError(res, 404, '资源不存在或已过期');
      return;
    }
    res.writeHead(200, {
      'Content-Type': asset.contentType,
      'Content-Length': asset.body.length,
      'Cache-Control': 'no-store',
      'X-Content-Type-Options': 'nosniff',
    });
    if (method === 'HEAD') {
      res.end();
      return;
    }
    res.end(asset.body);
  }

  /** 注册额外受签名保护的地址（例如外挂字幕）。返回代理 URL。 */
  signedUrl(token, url) {
    const id = String(token || '');
    const session = this.sessions.get(id);
    if (!session) return '';
    const target = cleanTarget(url);
    return this.urlFor(id, target);
  }

  async serve(req, res, pathname) {
    const method = req.method || 'GET';
    if (method !== 'GET' && method !== 'HEAD') {
      sendProxyError(res, 405, 'Method Not Allowed');
      return;
    }
    const rest = String(pathname || '').slice(STREAM_PREFIX.length);
    const parts = rest.split('/');
    if (parts.length !== 3) {
      sendProxyError(res, 404, '流地址无效');
      return;
    }
    let token;
    let target;
    try {
      token = decodeURIComponent(parts[0]);
      target = Buffer.from(parts[2], 'base64url').toString('utf8');
    } catch (e) {
      sendProxyError(res, 400, '流地址无效');
      return;
    }
    const session = this.sessions.get(token);
    if (!session) {
      sendProxyError(res, 410, '播放会话已失效，请重新开始播放');
      return;
    }
    if (!this.verify(token, parts[1], target)) {
      sendProxyError(res, 403, '流地址签名无效');
      return;
    }
    // 外置 App 拉取 HLS 分片时记录该分片在时间线上的位置：用户在外置 App 拖动进度后返回网页，
    // 服务端据此同步真实进度（不再只依赖墙钟外推或回调参数）。
    const segment = session.segments ? session.segments.get(target) : null;
    if (segment && method !== 'HEAD') {
      this.noteProgress(token, segment.startMs, {
        kind: 'segment',
        durationMs: session.durationMs,
        segmentDurationMs: segment.durationMs,
      });
    }
    try {
      if (/^file:/i.test(target)) {
        await this._serveLocal(req, res, target, token, method);
        return;
      }
      if (!/^https?:/i.test(target)) {
        sendProxyError(res, 400, '不支持的播放地址');
        return;
      }
      await this._serveRemote(req, res, session, token, target, method);
    } catch (error) {
      sendProxyError(res, error instanceof AppError ? error.status : 502, (error && error.message) || '流代理请求失败');
    }
  }

  async _serveLocal(req, res, target, token, method) {
    let file;
    try { file = fileURLToPath(target); } catch (e) { sendProxyError(res, 400, '本地文件地址无效'); return; }
    if (!this._isAllowedLocalFile(file)) { sendProxyError(res, 403, '本地媒体目录未授权'); return; }
    let stat;
    try { stat = fs.statSync(file); } catch (e) { sendProxyError(res, 404, '本地文件不存在'); return; }
    if (!stat.isFile()) { sendProxyError(res, 404, '本地文件不存在'); return; }
    // 本地 HLS：重写播放列表，使其分片/密钥同样经由签名代理（且继续受目录限制）。
    if (/\.m3u8$/i.test(file) && method === 'GET' && !req.headers.range) {
      let text;
      try { text = fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, ''); } catch (e) { sendProxyError(res, 500, '读取本地播放列表失败'); return; }
      if (/^#EXTM3U/.test(text.trimStart())) {
        const rewritten = this.rewritePlaylist(text, target, token);
        res.writeHead(200, {
          'Content-Type': 'application/vnd.apple.mpegurl; charset=utf-8',
          'Content-Length': Buffer.byteLength(rewritten),
          'Cache-Control': 'no-store',
          'X-Content-Type-Options': 'nosniff',
        });
        res.end(rewritten);
        return;
      }
    }
    const mime = mediaMimeForPath(file) || 'application/octet-stream';
    const range = parseRangeHeader(req.headers.range, stat.size);
    const headers = {
      'Content-Type': mime,
      'Accept-Ranges': 'bytes',
      'Cache-Control': 'no-store',
      'X-Content-Type-Options': 'nosniff',
    };
    if (range && range.invalid) {
      headers['Content-Range'] = 'bytes */' + stat.size;
      res.writeHead(416, headers);
      res.end();
      return;
    }
    let start = 0;
    let end = stat.size - 1;
    let status = 200;
    if (range) {
      start = range.start;
      end = range.end;
      status = 206;
      headers['Content-Range'] = 'bytes ' + start + '-' + end + '/' + stat.size;
    }
    if (method !== 'HEAD' && start > 0) this._noteRangeProgress(token, start, stat.size);
    headers['Content-Length'] = String(end >= start ? end - start + 1 : 0);
    if (method === 'HEAD') {
      res.writeHead(status, headers);
      res.end();
      return;
    }
    res.writeHead(status, headers);
    const stream = fs.createReadStream(file, { start, end });
    stream.on('error', () => { try { res.end(); } catch (e) { /* ignore */ } });
    res.on('close', () => { try { stream.destroy(); } catch (e) { /* ignore */ } });
    stream.pipe(res);
  }

  _requestFollowing(target, { method, headers }, redirects = 0) {
    return new Promise((resolve, reject) => {
      let parsed;
      try { parsed = new URL(target); } catch (e) { reject(new AppError('播放地址无效', 400)); return; }
      if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
        reject(new AppError('仅支持 http/https 视频流', 400));
        return;
      }
      const lib = parsed.protocol === 'https:' ? https : http;
      const req = lib.request(parsed, { method, headers }, (upstreamRes) => {
        const status = upstreamRes.statusCode || 502;
        if ([301, 302, 303, 307, 308].includes(status) && upstreamRes.headers.location && redirects < MAX_REDIRECTS) {
          const next = new URL(upstreamRes.headers.location, parsed);
          upstreamRes.resume();
          if (next.protocol !== 'http:' && next.protocol !== 'https:') {
            reject(new AppError('上游重定向地址不受支持', 502));
            return;
          }
          const nextMethod = status === 303 ? 'GET' : method;
          this._requestFollowing(next.href, { method: nextMethod, headers }, redirects + 1).then(resolve, reject);
          return;
        }
        resolve({ req, res: upstreamRes, finalUrl: parsed.href });
      });
      req.setTimeout(this.requestTimeoutMs, () => {
        req.destroy(new AppError('上游响应超时', 504));
      });
      req.on('error', (error) => {
        reject(error instanceof AppError ? error : new AppError((error && error.message) || '上游请求失败', 502));
      });
      req.end();
    });
  }

  _upstreamHeaders(session, req) {
    const headers = Object.assign({
      'User-Agent': DEFAULT_USER_AGENT,
      'Accept': '*/*',
    }, session.headers);
    headers['Accept-Encoding'] = 'identity';
    if (req.headers.range) headers.Range = String(req.headers.range);
    if (req.headers['if-range']) headers['If-Range'] = String(req.headers['if-range']);
    return headers;
  }

  async _serveRemote(req, res, session, token, target, method) {
    const upstream = await this._requestFollowing(target, {
      method,
      headers: this._upstreamHeaders(session, req),
    });
    const upstreamRes = upstream.res;
    const status = upstreamRes.statusCode || 502;

    // 重定向已由服务端跟随；其余 3xx 原样返回。
    if (status >= 300 && status < 400) {
      this._pipeResponse(req, res, upstream, method);
      return;
    }

    const contentType = String(upstreamRes.headers['content-type'] || '');
    const finalPath = (() => { try { return new URL(upstream.finalUrl).pathname.toLowerCase(); } catch (e) { return ''; } })();
    const requestPath = (() => { try { return new URL(target).pathname.toLowerCase(); } catch (e) { return ''; } })();
    const isPlaylist = method === 'GET'
      && !req.headers.range
      && status >= 200 && status < 300
      && (/mpegurl/i.test(contentType) || finalPath.endsWith('.m3u8') || requestPath.endsWith('.m3u8'));

    // 单文件播发：客户端 seek 会带 Range 重新请求，Content-Range 的起始字节可用于估算进度。
    if (!isPlaylist && method !== 'HEAD' && status >= 200 && status < 300) {
      const contentRange = String(upstreamRes.headers['content-range'] || '').trim();
      const match = /^bytes\s+(\d+)-(\d+)\/(\d+)$/i.exec(contentRange);
      if (match) this._noteRangeProgress(token, Number(match[1]), Number(match[3]));
    }

    if (isPlaylist) {
      let body;
      try {
        body = await readStreamLimited(upstreamRes, MAX_PLAYLIST_BYTES);
      } catch (error) {
        sendProxyError(res, 502, error.message || '读取播放列表失败');
        return;
      }
      const text = body.toString('utf8').replace(/^\uFEFF/, '');
      if (!/^#EXTM3U/.test(text.trimStart())) {
        // 不是 HLS 播放列表：按原样返回已缓冲内容。
        const outHeaders = this._responseHeaders(upstreamRes, status, { 'Content-Length': String(body.length) });
        res.writeHead(status, outHeaders);
        res.end(body);
        return;
      }
      const rewritten = this.rewritePlaylist(text, upstream.finalUrl, token);
      const outHeaders = this._responseHeaders(upstreamRes, status, {
        'Content-Type': 'application/vnd.apple.mpegurl; charset=utf-8',
        'Content-Length': String(Buffer.byteLength(rewritten)),
        'Cache-Control': 'no-store',
      });
      res.writeHead(status, outHeaders);
      res.end(rewritten);
      return;
    }

    this._pipeResponse(req, res, upstream, method);
  }

  /** 解析媒体播放列表的 EXTINF 时间线：返回每个分片 URI 的起播毫秒与时长、以及总时长。 */
  _parsePlaylistTimeline(lines) {
    const entries = [];
    let pendingMs = null;
    let totalMs = 0;
    for (const line of lines) {
      const trimmed = line.trim();
      if (!trimmed) continue;
      if (trimmed.startsWith('#')) {
        const match = /^#EXTINF:\s*([0-9]+(?:\.[0-9]+)?)/i.exec(trimmed);
        if (match) pendingMs = Math.max(0, Math.round(Number(match[1]) * 1000));
        continue;
      }
      if (pendingMs !== null) {
        entries.push({ uri: trimmed, startMs: totalMs, durationMs: pendingMs });
        totalMs += pendingMs;
        pendingMs = null;
      }
    }
    return { entries, totalMs };
  }

  rewritePlaylist(text, baseUrl, token) {
    const mapUri = (raw) => {
      const value = String(raw || '').trim();
      if (!value) return raw;
      let resolved;
      try { resolved = new URL(value, baseUrl); } catch (e) { return raw; }
      resolved.hash = '';
      if (resolved.protocol === 'http:' || resolved.protocol === 'https:') return this.urlFor(token, resolved.href);
      if (resolved.protocol === 'file:') {
        let file;
        try { file = fileURLToPath(resolved); } catch (e) { return raw; }
        return this._isAllowedLocalFile(file) ? this.urlFor(token, resolved.href) : raw;
      }
      return raw;
    };
    const source = String(text == null ? '' : text).replace(/\r\n/g, '\n');
    const lines = source.split('\n');
    // 仅 VOD 列表（带 ENDLIST 或声明 VOD）有从 0 开始的固定时间线；直播窗口无法换算绝对进度。
    const session = this.sessions.get(String(token || ''));
    const isVod = /#EXT-X-ENDLIST/i.test(source) || /#EXT-X-PLAYLIST-TYPE:\s*VOD/i.test(source);
    if (session && isVod) {
      const timeline = this._parsePlaylistTimeline(lines);
      if (timeline.entries.length) {
        for (const entry of timeline.entries) {
          let resolved;
          try { resolved = new URL(entry.uri, baseUrl); } catch (e) { continue; }
          resolved.hash = '';
          if (!/^(https?|file):$/.test(resolved.protocol)) continue;
          session.segments.set(resolved.href, { startMs: entry.startMs, durationMs: entry.durationMs });
        }
        if (timeline.totalMs > 0) session.durationMs = Math.max(session.durationMs || 0, timeline.totalMs);
      }
    }
    return lines.map((line) => {
      const trimmed = line.trim();
      if (!trimmed) return line;
      if (trimmed.startsWith('#')) {
        return line.replace(/URI="([^"]*)"/g, (match, uri) => 'URI="' + mapUri(uri) + '"');
      }
      return mapUri(trimmed);
    }).join('\n');
  }

  _responseHeaders(upstreamRes, status, overrides = {}) {
    const headers = {};
    for (const key of ['content-type', 'content-length', 'content-range', 'accept-ranges', 'cache-control', 'etag', 'last-modified', 'content-disposition']) {
      const value = upstreamRes.headers[key];
      if (value !== undefined) headers[key] = Array.isArray(value) ? value.join(', ') : String(value);
    }
    headers['X-Content-Type-Options'] = 'nosniff';
    Object.assign(headers, overrides);
    return headers;
  }

  _pipeResponse(req, res, upstream, method) {
    const upstreamRes = upstream.res;
    const status = upstreamRes.statusCode || 502;
    const headers = this._responseHeaders(upstreamRes, status);
    res.writeHead(status, headers);
    if (method === 'HEAD' || status === 204 || status === 304) {
      upstreamRes.resume();
      res.end();
      return;
    }
    res.on('close', () => {
      try { upstreamRes.destroy(); } catch (e) { /* ignore */ }
      try { upstream.req.destroy(); } catch (e) { /* ignore */ }
    });
    upstreamRes.on('error', () => { try { res.end(); } catch (e) { /* ignore */ } });
    upstreamRes.on('aborted', () => { try { res.end(); } catch (e) { /* ignore */ } });
    upstreamRes.pipe(res);
  }
}

/** 本地文件同步读取器（供 MP4 顶层 box 遍历使用）。 */
function readerSync(fd, totalSize) {
  return (offset, length) => {
    const start = Math.max(0, Math.round(Number(offset) || 0));
    const len = Math.max(0, Math.min(Math.round(Number(length) || 0), totalSize - start));
    if (!len) return Buffer.alloc(0);
    const buf = Buffer.alloc(len);
    const read = fs.readSync(fd, buf, 0, len, start);
    return buf.subarray(0, read);
  };
}

module.exports = {
  StreamProxy,
  STREAM_PREFIX,
  ASSET_PREFIX,
  classifyMedia,
  mediaMimeForPath,
  parseRangeHeader,
  cleanTarget,
  sanitizeUpstreamHeaders,
  sendProxyError,
};

'use strict';

/**
 * 浏览器播放的服务端按需转码（Docker / 远程模式）。
 *
 * 目标：浏览器兼容性不再取决于片源编码（HEVC 10bit / 4K 等统一转成 H.264 High 8bit + AAC），
 * 同时保持「原始视频时长」的进度条与任意跳转：
 *  - 播放列表是虚拟 VOD 列表：按 ffprobe 得到的原始总时长预先列出全部分片（每个 4 秒），
 *    因此 hls.js / <video> 一开始就知道完整时长，进度条显示的是原片进度而不是已转码片段；
 *  - 分片真正被请求时才启动 ffmpeg 转码（可跳转到任意分片，即原始时间轴上的任意位置）；
 *  - 转出分片后并行预取后续分片并放入内存 LRU 缓存，回看/重看直接命中缓存；
 *  - 优先 VAAPI 硬解硬编（配合 /dev/dri），失败或设备不可用时自动降级 libx264 + AAC（CPU）。
 *
 * 转码会话与 playToken 绑定，停止/切集即关闭；外置 mpv 仍直接使用原始流代理，不经过这里。
 */

const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const zlib = require('zlib');
const http = require('http');
const https = require('https');
const { spawn, spawnSync } = require('child_process');
const { URL, fileURLToPath, pathToFileURL } = require('url');
const { sanitizeUpstreamHeaders } = require('./stream-proxy');
const { resolveFfmpegBins } = require('./platform');

const TRANSCODE_PREFIX = '/api/transcode/';
const DEFAULT_USER_AGENT = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36';
const RUNTIME_CACHE = new Map();
// 部分 HLS 源会把 MPEG-TS 分片伪装成 .png/.jpg 等扩展名（防直链/防盗链）：
// 探测与直连转码时允许这些扩展名，并关闭 ffmpeg 的扩展名严格匹配；HLS 分片则尽量由本服务自行拉取后本地转码。
const HLS_ALLOWED_SEGMENT_EXTENSIONS = [
  '3gp', 'aac', 'avi', 'ac3', 'eac3', 'flac', 'mkv', 'm3u8', 'm4a', 'm4s', 'm4v', 'mpg', 'mov',
  'mp2', 'mp3', 'mp4', 'mpeg', 'mpegts', 'ogg', 'ogv', 'oga', 'ts', 'vob', 'vtt', 'wav', 'webvtt',
  'cmfv', 'cmfa', 'ec3', 'fmp4', 'html', 'png', 'jpg', 'jpeg', 'webp', 'gif', 'bmp',
].join(',');
const HLS_MAX_PLAYLIST_BYTES = 8 * 1024 * 1024;
const HLS_MAX_SEGMENT_BYTES = 96 * 1024 * 1024;
const HLS_MAX_REDIRECTS = 5;

/** 解析 HLS 属性列表（如 KEY=METHOD=...,URI="..."）。 */
function parseAttributeList(text) {
  const out = {};
  const source = String(text || '');
  const re = /([A-Z0-9-]+)=("[^"]*"|[^,]*)/gi;
  let match;
  while ((match = re.exec(source))) {
    const key = match[1].toUpperCase();
    let value = match[2].trim();
    if (value.startsWith('"') && value.endsWith('"')) value = value.slice(1, -1);
    out[key] = value;
  }
  return out;
}

/** 子进程环境：去掉系统代理变量，与 Node 侧 fetch/流代理行为保持一致（避免 ffmpeg 走环境代理访问本地/上游）。 */
function proxyFreeEnv() {
  const env = {};
  for (const [key, value] of Object.entries(process.env)) {
    if (value === undefined) continue;
    if (/^(?:http|https|all|no)_proxy$/i.test(key)) continue;
    env[key] = value;
  }
  return env;
}

function envInt(env, name, fallback, min, max) {
  const value = Number(env[name]);
  if (!Number.isFinite(value)) return fallback;
  return Math.min(max, Math.max(min, Math.round(value)));
}

function envNumber(env, name, fallback, min, max) {
  const value = Number(env[name]);
  if (!Number.isFinite(value)) return fallback;
  return Math.min(max, Math.max(min, value));
}

function binaryInfo(bin, args) {
  try {
    const result = spawnSync(bin, args, { encoding: 'utf8', timeout: 4000, windowsHide: true });
    if (result.error || result.status !== 0) {
      return { ok: false, error: result.error ? result.error.message : (String(result.stderr || '').trim().split('\n')[0] || '退出码 ' + result.status) };
    }
    return { ok: true, version: String(result.stdout || '').split('\n')[0].trim() };
  } catch (error) {
    return { ok: false, error: error.message || String(error) };
  }
}

function deviceReady(device) {
  try {
    fs.accessSync(device, fs.constants.R_OK | fs.constants.W_OK);
    return true;
  } catch (e) {
    return false;
  }
}

/** 检测 ffmpeg/ffprobe 与 VAAPI 设备可用性；相同路径结果在进程内缓存，避免重复探测。 */
function runtimeFor(ffmpegPath, ffprobePath, device) {
  const key = [ffmpegPath, ffprobePath, device].join('\n');
  const cached = RUNTIME_CACHE.get(key);
  if (cached) return cached;
  const ffmpeg = binaryInfo(ffmpegPath, ['-version']);
  const ffprobe = binaryInfo(ffprobePath, ['-version']);
  const runtime = {
    ffmpeg,
    ffprobe,
    available: !!(ffmpeg.ok && ffprobe.ok),
    deviceOk: deviceReady(device),
  };
  RUNTIME_CACHE.set(key, runtime);
  return runtime;
}

function normalizeSource(url) {
  const text = String(url == null ? '' : url).trim();
  if (!text) return '';
  if (/^https?:\/\//i.test(text)) {
    try {
      const parsed = new URL(text);
      parsed.hash = '';
      return parsed.href;
    } catch (e) {
      return '';
    }
  }
  if (/^file:/i.test(text)) {
    try {
      const parsed = new URL(text);
      parsed.hash = '';
      return parsed.href;
    } catch (e) {
      return '';
    }
  }
  if (text.startsWith('/')) {
    try { return pathToFileURL(text).href; } catch (e) { return ''; }
  }
  return '';
}

function sendText(res, status, message) {
  if (res.headersSent) {
    try { res.end(); } catch (e) { /* ignore */ }
    return;
  }
  const body = String(message || '转码请求失败');
  res.writeHead(status, {
    'Content-Type': 'text/plain; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
  });
  res.end(body);
}

function safeEqual(expected, actual) {
  const a = Buffer.from(String(expected || ''), 'utf8');
  const b = Buffer.from(String(actual || ''), 'utf8');
  if (a.length !== b.length) return false;
  try { return crypto.timingSafeEqual(a, b); } catch (e) { return false; }
}

class TranscodeService {
  constructor(options = {}) {
    const env = process.env;
    // Windows 版打包内置 runtime/ffmpeg/{ffmpeg,ffprobe}.exe；显式配置/环境变量优先。
    const resolvedBins = resolveFfmpegBins({ appRoot: path.resolve(__dirname, '..'), env });
    this.ffmpegPath = String(options.ffmpeg || resolvedBins.ffmpeg).trim();
    this.ffprobePath = String(options.ffprobe || resolvedBins.ffprobe).trim();
    this.device = String(options.device || env.PICKTV_TRANSCODE_VAAPI_DEVICE || '/dev/dri/renderD128').trim();
    const hw = String(options.hwaccel || env.PICKTV_TRANSCODE_HWACCEL || 'auto').trim().toLowerCase();
    this.cpuOnly = ['cpu', 'none', 'off', 'no', '0', 'false'].includes(hw);
    this.segmentSec = envNumber(env, 'PICKTV_TRANSCODE_SEGMENT_SEC', Number(options.segmentSec) || 4, 1, 10);
    this.segmentMs = Math.max(500, Math.round(this.segmentSec * 1000));
    this.prefetch = envInt(env, 'PICKTV_TRANSCODE_PREFETCH', options.prefetch !== undefined ? Number(options.prefetch) : 4, 0, 12);
    this.cacheBytes = envInt(env, 'PICKTV_TRANSCODE_CACHE_MB', options.cacheMb !== undefined ? Number(options.cacheMb) : 192, 16, 4096) * 1024 * 1024;
    // HLS 上游分片缓存（按 URL 缓存，供相邻虚拟分片复用；上限取总缓存的一半且至少 8MB）。
    this.hlsCacheBytes = Math.max(8 * 1024 * 1024, Math.floor(this.cacheBytes / 2));
    this.maxConcurrency = envInt(env, 'PICKTV_TRANSCODE_CONCURRENCY', options.concurrency !== undefined ? Number(options.concurrency) : 3, 1, 6);
    this.maxWidth = envInt(env, 'PICKTV_TRANSCODE_MAX_WIDTH', options.maxWidth !== undefined ? Number(options.maxWidth) : 1920, 320, 4096);
    this.maxHeight = envInt(env, 'PICKTV_TRANSCODE_MAX_HEIGHT', options.maxHeight !== undefined ? Number(options.maxHeight) : 1080, 180, 2160);
    this.videoKbps = envInt(env, 'PICKTV_TRANSCODE_VIDEO_KBPS', options.videoKbps !== undefined ? Number(options.videoKbps) : 0, 0, 50000);
    this.probeTimeoutMs = envInt(env, 'PICKTV_TRANSCODE_PROBE_TIMEOUT_MS', options.probeTimeoutMs !== undefined ? Number(options.probeTimeoutMs) : 15000, 1000, 120000);
    this.segmentTimeoutMs = envInt(env, 'PICKTV_TRANSCODE_SEGMENT_TIMEOUT_MS', options.segmentTimeoutMs !== undefined ? Number(options.segmentTimeoutMs) : 60000, 2000, 300000);
    this.idleMs = envInt(env, 'PICKTV_TRANSCODE_IDLE_MIN', options.idleMin !== undefined ? Number(options.idleMin) : 360, 1, 10080) * 60000;
    this.ioTimeoutMs = 15000;
    this.childEnv = proxyFreeEnv();
    // HLS 上游请求复用长连接（Range 分块并发时避免每个小块都重新 TLS 握手），并限制并发连接数。
    this.httpAgent = new http.Agent({ keepAlive: true, maxSockets: 16 });
    this.httpsAgent = new https.Agent({ keepAlive: true, maxSockets: 16 });

    this.runtime = runtimeFor(this.ffmpegPath, this.ffprobePath, this.device);
    this.available = !!this.runtime.available;
    // auto：有可用 VAAPI 渲染节点就优先硬解硬编，否则 CPU；显式 cpu 可强制关闭硬件路径。
    this.pool = !this.cpuOnly && this.runtime.deviceOk ? 'vaapi' : 'cpu';
    this.secret = crypto.randomBytes(32).toString('hex');
    this.sessions = new Map();
    this._byToken = new Map();
    this._pending = [];
    this._activeJobs = 0;
    this._activePrefetch = 0;
    this._closed = false;
    this._idleTimer = setInterval(() => this._sweepIdle(), 60000);
    if (this._idleTimer.unref) this._idleTimer.unref();
  }

  getInfo() {
    return {
      available: this.available,
      mode: this.pool,
      vaapiDevice: this.device,
      vaapiDeviceReady: !!this.runtime.deviceOk,
      forcedCpu: this.cpuOnly,
      ffmpeg: this.ffmpegPath,
      ffprobe: this.ffprobePath,
      segmentSec: this.segmentSec,
      prefetch: this.prefetch,
      cacheMb: Math.round(this.cacheBytes / 1024 / 1024),
      concurrency: this.maxConcurrency,
      maxWidth: this.maxWidth,
      maxHeight: this.maxHeight,
      error: this.available ? '' : ((this.runtime.ffmpeg.error || this.runtime.ffprobe.error) || 'ffmpeg/ffprobe 不可用'),
    };
  }

  _sig(id, name) {
    return crypto.createHmac('sha256', this.secret)
      .update(String(id) + '\n' + String(name))
      .digest('base64url')
      .slice(0, 24);
  }

  _url(session, name) {
    return TRANSCODE_PREFIX + encodeURIComponent(session.id) + '/' + this._sig(session.id, name) + '/' + name;
  }

  _inputTarget(session) {
    if (/^file:/i.test(session.target)) {
      try { return fileURLToPath(session.target); } catch (e) { return session.target; }
    }
    return session.target;
  }

  _httpInputArgs(session) {
    if (!/^https?:/i.test(session.target)) return [];
    let ua = '';
    const lines = [];
    for (const [key, value] of Object.entries(session.headers || {})) {
      const name = String(key || '').trim();
      const text = String(value == null ? '' : value).replace(/[\r\n]+/g, ' ').trim();
      if (!name || !text || /[\r\n]/.test(name)) continue;
      if (name.toLowerCase() === 'user-agent') { ua = text; continue; }
      if (name.toLowerCase() === 'accept-encoding') continue;
      lines.push(`${name}: ${text}`);
    }
    const args = ['-user_agent', ua || DEFAULT_USER_AGENT];
    if (lines.length) args.push('-headers', lines.join('\r\n') + '\r\n');
    args.push('-rw_timeout', String(this.ioTimeoutMs * 1000));
    return args;
  }

  _fitSize(width, height) {
    let w = Number(width) > 0 ? Number(width) : 1920;
    let h = Number(height) > 0 ? Number(height) : 1080;
    const scale = Math.min(1, this.maxWidth / w, this.maxHeight / h);
    w = Math.max(2, Math.floor((w * scale) / 2) * 2);
    h = Math.max(2, Math.floor((h * scale) / 2) * 2);
    return { width: w, height: h };
  }

  _runProcess(bin, args, { timeoutMs, session = null } = {}) {
    return new Promise((resolve, reject) => {
      if (session && session.closed) {
        reject(new Error('转码会话已关闭'));
        return;
      }
      let child;
      try {
        child = spawn(bin, args, { stdio: ['ignore', 'pipe', 'pipe'], env: this.childEnv, windowsHide: true });
      } catch (error) {
        reject(new Error(`无法启动 ${path.basename(bin)}：${error.message || error}`));
        return;
      }
      if (session) session.children.add(child);
      let stdout = '';
      let stderr = '';
      let settled = false;
      let timedOut = false;
      const timer = setTimeout(() => {
        timedOut = true;
        try { child.kill('SIGKILL'); } catch (e) { /* ignore */ }
      }, Math.max(200, Number(timeoutMs) || 10000));
      if (timer.unref) timer.unref();
      const finish = (error, result) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        if (session) session.children.delete(child);
        if (error) reject(error);
        else resolve(result);
      };
      child.stdout.on('data', (chunk) => {
        if (stdout.length < 4 * 1024 * 1024) stdout += chunk.toString('utf8');
      });
      child.stderr.on('data', (chunk) => {
        stderr = (stderr + chunk.toString('utf8')).slice(-8000);
      });
      child.on('error', (error) => {
        finish(new Error(`无法启动 ${path.basename(bin)}：${error.message || error}`));
      });
      child.on('close', (code, signal) => {
        if (session) session.children.delete(child);
        if (session && session.closed) {
          finish(new Error('转码会话已关闭'));
          return;
        }
        if (timedOut) {
          finish(new Error(`${path.basename(bin)} 执行超时`));
          return;
        }
        if (code === 0) {
          finish(null, { stdout, stderr });
          return;
        }
        const detail = stderr.trim().split('\n').filter(Boolean).slice(-2).join(' | ').slice(-400)
          || `退出码 ${code}${signal ? '（' + signal + '）' : ''}`;
        finish(new Error(detail));
      });
    });
  }

  /**
   * 创建按需转码会话（不做任何网络/ffmpeg 访问，真正的 ffprobe/转码在浏览器请求时发生）。
   * 返回 { url, state, mode, ... }；ffmpeg/ffprobe 不可用时返回 null，前端回退原始流。
   */
  open(playToken, { url, headers, format = '', startPositionMs = 0, durationMs = 0, onMeta = null } = {}) {
    if (!this.available || this._closed) return null;
    const target = normalizeSource(url);
    if (!target) return null;
    const token = String(playToken || '');
    if (token) this.closeByPlayToken(token);
    const id = crypto.randomBytes(12).toString('hex');
    const start = Number(startPositionMs);
    const hint = Number(durationMs);
    const session = {
      id,
      playToken: token,
      target,
      headers: sanitizeUpstreamHeaders(headers || {}),
      format: String(format || ''),
      startPositionMs: Number.isFinite(start) && start >= 0 ? Math.round(start) : 0,
      durationHintMs: Number.isFinite(hint) && hint > 0 ? Math.round(hint) : 0,
      onMeta: typeof onMeta === 'function' ? onMeta : null,
      createdAt: Date.now(),
      lastAccessAt: Date.now(),
      state: 'idle',
      probePromise: null,
      probeError: '',
      durationMs: 0,
      segmentCount: 0,
      width: 0,
      height: 0,
      outWidth: 0,
      outHeight: 0,
      hasAudio: true,
      codec: '',
      pixFmt: '',
      mode: this.pool,
      playheadIndex: -1,
      vaapiDisabled: false,
      vaapiWarned: false,
      cache: new Map(),
      cacheBytes: 0,
      jobs: new Map(),
      children: new Set(),
      // HLS 源：上游播放列表/分片缓存、密钥与活动 HTTP 请求（关闭会话时一并清理）
      isHls: false,
      formatName: '',
      hls: null,
      hlsLoading: null,
      hlsKeys: new Map(),
      hlsSegCache: new Map(),
      hlsSegCacheBytes: 0,
      hlsSegFetches: new Map(),
      requests: new Set(),
      closed: false,
    };
    this.sessions.set(id, session);
    if (token) this._byToken.set(token, id);
    return {
      url: this._url(session, 'playlist.m3u8'),
      state: 'probing',
      mode: session.mode,
      segmentSec: this.segmentSec,
      prefetch: this.prefetch,
    };
  }

  closeByPlayToken(playToken) {
    const token = String(playToken || '');
    const id = this._byToken.get(token);
    if (!id) return;
    const session = this.sessions.get(id);
    if (session) this.closeSession(session);
    else this._byToken.delete(token);
  }

  closeSession(session) {
    if (!session || session.closed) return;
    session.closed = true;
    session.state = 'closed';
    for (const child of Array.from(session.children)) {
      try { child.kill('SIGKILL'); } catch (e) { /* ignore */ }
    }
    session.children.clear();
    for (const job of Array.from(session.jobs.values())) {
      if (!job.started) {
        job.cancelled = true;
        try { job.reject(new Error('转码会话已关闭')); } catch (e) { /* ignore */ }
      }
    }
    session.jobs.clear();
    this._pending = this._pending.filter((job) => {
      if (job.session !== session) return true;
      job.cancelled = true;
      return false;
    });
    session.cache.clear();
    session.cacheBytes = 0;
    for (const req of Array.from(session.requests || [])) {
      try { req.destroy(new Error('转码会话已关闭')); } catch (e) { /* ignore */ }
    }
    if (session.requests) session.requests.clear();
    session.hls = null;
    session.hlsLoading = null;
    if (session.hlsKeys) session.hlsKeys.clear();
    if (session.hlsSegCache) session.hlsSegCache.clear();
    session.hlsSegCacheBytes = 0;
    if (session.hlsSegFetches) session.hlsSegFetches.clear();
    this.sessions.delete(session.id);
    if (session.playToken && this._byToken.get(session.playToken) === session.id) this._byToken.delete(session.playToken);
  }

  shutdown() {
    this._closed = true;
    if (this._idleTimer) {
      clearInterval(this._idleTimer);
      this._idleTimer = null;
    }
    for (const session of Array.from(this.sessions.values())) this.closeSession(session);
    this._pending = [];
    try { this.httpAgent.destroy(); } catch (e) { /* ignore */ }
    try { this.httpsAgent.destroy(); } catch (e) { /* ignore */ }
  }

  _sweepIdle() {
    const now = Date.now();
    for (const session of Array.from(this.sessions.values())) {
      if (session.closed) continue;
      if (now - session.lastAccessAt > this.idleMs) this.closeSession(session);
    }
  }

  async _probe(session) {
    // URL 明显是 .m3u8（含 query 中伪装成参数的 .m3u8）时直接用放宽扩展名的 HLS 选项，
    // 避免先失败一次再重试；其它地址保持默认探测，仅在伪装扩展名报错时重试。
    const likelyHls = /\.m3u8(?:$|[?#&=])/i.test(session.target || '')
      || /mpegurl|m3u8/i.test(String(session.format || ''));
    if (likelyHls) {
      try {
        return await this._probeOnce(session, true);
      } catch (error) {
        const message = (error && error.message) || '';
        if (session.closed || !/option .*not found|unrecognized option/i.test(message)) throw error;
        return await this._probeOnce(session, false);
      }
    }
    try {
      return await this._probeOnce(session, false);
    } catch (error) {
      const message = (error && error.message) || '';
      // 伪装扩展名（.png/.jpg 等）的 HLS 分片会让 ffprobe 拒绝；放宽扩展名匹配后重试一次。
      if (session.closed || !/allowed_segment_extensions|allowed_extensions|mismatches allowed extensions|extension_picky/i.test(message)) {
        throw error;
      }
      return await this._probeOnce(session, true);
    }
  }

  async _probeOnce(session, hlsOptions) {
    const args = ['-v', 'error', ...this._httpInputArgs(session)];
    if (hlsOptions) {
      args.push('-extension_picky', '0', '-allowed_segment_extensions', HLS_ALLOWED_SEGMENT_EXTENSIONS);
    }
    args.push('-show_format', '-show_streams', '-of', 'json', this._inputTarget(session));
    // HLS 源：探测的同时并行读取上游播放列表，并提前缓存起播位置所在的上游分片（隐藏慢速 CDN 的首段等待）。
    let playlistPromise = null;
    let playlistError = null;
    if (hlsOptions) {
      playlistPromise = this._ensureHlsPlaylist(session).then((parsed) => {
        if (parsed && !parsed.unsupported && parsed.segments.length) {
          const index = this._segmentIndexAt(session, session.startPositionMs);
          const groups = Array.isArray(parsed.groups) && parsed.groups.length ? parsed.groups : null;
          const group = groups ? groups[index] : null;
          if (group) {
            for (let i = group.first; i < group.last; i += 1) {
              const segment = parsed.segments[i];
              if (segment) this._fetchHlsSegment(session, segment).catch(() => {});
            }
          } else if (parsed.segments[index]) {
            this._fetchHlsSegment(session, parsed.segments[index]).catch(() => {});
          }
        }
        return parsed;
      }).catch((error) => {
        playlistError = error;
        return null;
      });
    }
    let probeResult;
    try {
      probeResult = await this._runProcess(this.ffprobePath, args, {
        timeoutMs: this.probeTimeoutMs,
        session,
      });
    } catch (error) {
      if (playlistPromise) await playlistPromise.catch(() => {});
      throw error;
    }
    if (playlistPromise) {
      const parsed = await playlistPromise;
      if (!parsed && playlistError) throw playlistError;
    }
    const { stdout } = probeResult;
    let data;
    try { data = JSON.parse(stdout); } catch (e) { throw new Error('ffprobe 输出无法解析'); }
    const streams = Array.isArray(data.streams) ? data.streams : [];
    const videos = streams.filter((item) => item && item.codec_type === 'video' && Number(item.width) > 0 && Number(item.height) > 0
      && !(item.disposition && item.disposition.attached_pic));
    const video = videos[0];
    if (!video) throw new Error('未找到可转码的视频流');
    let seconds = Number(data.format && data.format.duration);
    if (!(Number.isFinite(seconds) && seconds > 0)) {
      const durations = streams.map((item) => Number(item.duration)).filter((n) => Number.isFinite(n) && n > 0);
      seconds = durations.length ? Math.max(...durations) : 0;
    }
    if (!(Number.isFinite(seconds) && seconds > 0)) {
      throw new Error('无法获取视频总时长（直播流或未知时长源将直接回退浏览器播放）');
    }
    if (seconds > 24 * 3600) throw new Error('视频时长超出服务端按需转码范围');
    const durationMs = Math.max(1, Math.round(seconds * 1000));
    const size = this._fitSize(video.width, video.height);
    const formatName = String((data.format && data.format.format_name) || '');
    return {
      durationMs,
      width: Number(video.width) || 0,
      height: Number(video.height) || 0,
      outWidth: size.width,
      outHeight: size.height,
      codec: String(video.codec_name || ''),
      pixFmt: String(video.pix_fmt || ''),
      formatName,
      isHls: /(?:^|,)hls(?:,|$)/i.test(formatName) || /hls/i.test(formatName),
      hasAudio: streams.some((item) => item && item.codec_type === 'audio'),
    };
  }

  _ensureProbed(session) {
    if (session.closed) return Promise.reject(new Error('转码会话已关闭'));
    if (session.state === 'ready') return Promise.resolve(session);
    if (session.state === 'error') return Promise.reject(new Error(session.probeError || '视频信息探测失败'));
    if (!session.probePromise) {
      session.state = 'probing';
      session.probePromise = this._probe(session).then((meta) => {
        if (session.closed) throw new Error('转码会话已关闭');
        session.state = 'ready';
        session.durationMs = meta.durationMs;
        session.width = meta.width;
        session.height = meta.height;
        session.outWidth = meta.outWidth;
        session.outHeight = meta.outHeight;
        session.hasAudio = meta.hasAudio;
        session.codec = meta.codec;
        session.pixFmt = meta.pixFmt;
        session.formatName = meta.formatName || '';
        session.isHls = !!meta.isHls;
        if (session.isHls && session.hls && !session.hls.unsupported && Array.isArray(session.hls.groups) && session.hls.groups.length) {
          session.segmentCount = session.hls.groups.length;
        } else if (session.isHls && session.hls && !session.hls.unsupported && Array.isArray(session.hls.segments) && session.hls.segments.length) {
          session.segmentCount = session.hls.segments.length;
        } else {
          session.segmentCount = Math.max(1, Math.ceil(meta.durationMs / this.segmentMs));
        }
        session.lastAccessAt = Date.now();
        if (session.onMeta) {
          try {
            session.onMeta(meta.durationMs, {
              mode: session.mode,
              width: meta.outWidth,
              height: meta.outHeight,
              sourceWidth: meta.width,
              sourceHeight: meta.height,
              hasAudio: meta.hasAudio,
              codec: meta.codec,
              segmentSec: this.segmentSec,
              segmentCount: session.segmentCount,
            });
          } catch (e) { /* 回调不影响转码本身 */ }
        }
        return session;
      }).catch((error) => {
        session.state = 'error';
        session.probeError = (error && error.message) || String(error);
        throw error;
      });
    }
    return session.probePromise;
  }

  _buildPlaylist(session) {
    // HLS 源：虚拟分片与上游分片边界一一对齐，每个虚拟分片只需下载/转码一个上游分片（慢速 CDN 下减少一半等待），
    // 但 EXTINF 仍按原始时间轴累计，播放器进度条/续播/历史保持原片时间。
    const hlsGroups = session.isHls && session.hls && !session.hls.unsupported
      ? (Array.isArray(session.hls.groups) ? session.hls.groups : this._groupHlsSegments(session.hls.segments, this.segmentMs))
      : null;
    if (hlsGroups && hlsGroups.length) {
      let maxDurMs = 1000;
      const lines = [
        '#EXTM3U',
        '#EXT-X-VERSION:3',
        '#EXT-X-MEDIA-SEQUENCE:0',
        '#EXT-X-PLAYLIST-TYPE:VOD',
        '#EXT-X-INDEPENDENT-SEGMENTS',
      ];
      const entries = [];
      for (let index = 0; index < hlsGroups.length; index += 1) {
        const group = hlsGroups[index];
        const startMs = group.startMs;
        const endMs = Math.min(group.endMs, session.durationMs || group.endMs);
        const durMs = endMs - startMs;
        if (!(durMs > 0)) break;
        maxDurMs = Math.max(maxDurMs, durMs);
        entries.push(`#EXTINF:${(durMs / 1000).toFixed(3)},`);
        entries.push(this._url(session, `seg-${String(index).padStart(5, '0')}.ts`));
      }
      lines.push(`#EXT-X-TARGETDURATION:${Math.ceil(maxDurMs / 1000)}`);
      lines.push(...entries);
      lines.push('#EXT-X-ENDLIST');
      return lines.join('\n') + '\n';
    }
    const maxDurSec = Math.max(this.segmentMs, session.durationMs ? Math.min(this.segmentMs, session.durationMs) : this.segmentMs) / 1000;
    const lines = [
      '#EXTM3U',
      '#EXT-X-VERSION:3',
      `#EXT-X-TARGETDURATION:${Math.ceil(maxDurSec)}`,
      '#EXT-X-MEDIA-SEQUENCE:0',
      '#EXT-X-PLAYLIST-TYPE:VOD',
      '#EXT-X-INDEPENDENT-SEGMENTS',
    ];
    for (let index = 0; index < session.segmentCount; index += 1) {
      const startMs = index * this.segmentMs;
      const durMs = Math.min(this.segmentMs, session.durationMs - startMs);
      if (!(durMs > 0)) break;
      lines.push(`#EXTINF:${(durMs / 1000).toFixed(3)},`);
      lines.push(this._url(session, `seg-${String(index).padStart(5, '0')}.ts`));
    }
    lines.push('#EXT-X-ENDLIST');
    return lines.join('\n') + '\n';
  }

  /** 原片时间位置 -> 虚拟分片索引（HLS 对齐模式按上游分片边界，普通模式按固定 segmentMs）。 */
  _segmentIndexAt(session, positionMs) {
    const position = Math.max(0, Number(positionMs) || 0);
    const hlsGroups = session.hls
      ? (Array.isArray(session.hls.groups) ? session.hls.groups : this._groupHlsSegments(session.hls.segments, this.segmentMs))
      : null;
    if (hlsGroups && hlsGroups.length) {
      let lo = 0;
      let hi = hlsGroups.length - 1;
      let found = hlsGroups.length - 1;
      while (lo <= hi) {
        const mid = (lo + hi) >> 1;
        if (hlsGroups[mid].endMs > position) { found = mid; hi = mid - 1; } else { lo = mid + 1; }
      }
      return Math.max(0, Math.min(hlsGroups.length - 1, found));
    }
    return Math.min(Math.max(1, session.segmentCount) - 1, Math.floor(position / this.segmentMs));
  }

  _enqueue(session, index, priority) {
    if (session.closed || this._closed) return Promise.reject(new Error('转码会话已关闭'));
    const key = String(index);
    const existing = session.jobs.get(key);
    if (existing) {
      if (priority > existing.priority) existing.priority = priority;
      return existing.promise;
    }
    let resolve;
    let reject;
    const promise = new Promise((res, rej) => { resolve = res; reject = rej; });
    const job = {
      session,
      index,
      priority,
      promise,
      resolve,
      reject,
      started: false,
      cancelled: false,
    };
    session.jobs.set(key, job);
    this._pending.push(job);
    this._pump();
    return promise;
  }

  /** 取消当前预取窗口之外的排队预取任务（用户跳转后不再为旧位置浪费转码）。 */
  _trimPrefetch(session) {
    const start = session.playheadIndex + 1;
    const end = session.playheadIndex + this.prefetch;
    let removed = false;
    for (const [key, job] of Array.from(session.jobs.entries())) {
      if (job.started || job.priority > 0) continue;
      if (job.index < start || job.index > end) {
        job.cancelled = true;
        session.jobs.delete(key);
        try { job.reject(new Error('预取已取消')); } catch (e) { /* ignore */ }
        removed = true;
      }
    }
    if (removed) this._pending = this._pending.filter((job) => !job.cancelled);
  }

  /** 只预取播放头之后连续 prefetch 个分片；窗口不会随着预取完成无限向前滚动。 */
  _schedulePrefetch(session, fromIndex) {
    if (session.closed || session.state !== 'ready' || this.prefetch <= 0) return;
    const base = session.playheadIndex >= 0 ? session.playheadIndex + 1 : fromIndex;
    const end = Math.min(session.segmentCount, base + this.prefetch);
    for (let index = Math.max(0, base); index < end; index += 1) {
      const key = String(index);
      if (session.cache.has(key) || session.jobs.has(key)) continue;
      this._enqueue(session, index, 0).catch(() => {});
    }
  }

  _getSegment(session, index, onDemand) {
    const key = String(index);
    const hit = session.cache.get(key);
    if (hit) {
      // Map 插入顺序即 LRU 顺序：命中后移到末尾。
      hit.at = Date.now();
      session.cache.delete(key);
      session.cache.set(key, hit);
      session.lastAccessAt = Date.now();
      if (onDemand) {
        session.playheadIndex = index;
        this._trimPrefetch(session);
        this._schedulePrefetch(session, index + 1);
        this._pump();
      }
      return Promise.resolve(hit.buffer);
    }
    session.lastAccessAt = Date.now();
    if (!onDemand) return this._enqueue(session, index, 0);
    session.playheadIndex = index;
    // 目标分片可能已在旧预取窗口中：先升级为按需任务，再裁剪其余旧预取。
    const existing = session.jobs.get(key);
    if (existing) existing.priority = Math.max(existing.priority, 10);
    this._trimPrefetch(session);
    const promise = existing ? existing.promise : this._enqueue(session, index, 10);
    this._schedulePrefetch(session, index + 1);
    this._pump();
    return promise;
  }

  _pickJob() {
    // 预取最多占 maxConcurrency-1 个槽位，始终给按需请求留出立即执行的位置。
    const prefetchSlots = Math.max(1, this.maxConcurrency - 1);
    const prefetchAllowed = this._activePrefetch < prefetchSlots;
    let bestIndex = -1;
    let bestPriority = -Infinity;
    for (let i = 0; i < this._pending.length; i += 1) {
      const job = this._pending[i];
      if (job.cancelled || !job.session || job.session.closed) continue;
      const isPrefetch = job.priority <= 0;
      if (isPrefetch && !prefetchAllowed) continue;
      if (job.priority > bestPriority) {
        bestPriority = job.priority;
        bestIndex = i;
      }
    }
    return bestIndex;
  }

  _pump() {
    if (this._closed) return;
    while (this._activeJobs < this.maxConcurrency) {
      const index = this._pickJob();
      if (index < 0) break;
      const [job] = this._pending.splice(index, 1);
      if (!job || job.cancelled || !job.session || job.session.closed) continue;
      this._startJob(job);
    }
  }

  _startJob(job) {
    const session = job.session;
    job.started = true;
    const isPrefetch = job.priority <= 0;
    this._activeJobs += 1;
    if (isPrefetch) this._activePrefetch += 1;
    let buffer = null;
    let failure = null;
    this._generateSegment(session, job.index).then((data) => {
      buffer = data;
    }).catch((error) => {
      failure = error;
    }).then(() => {
      if (!failure && !session.closed) {
        this._cachePut(session, job.index, buffer);
        session.lastAccessAt = Date.now();
      }
      session.jobs.delete(String(job.index));
      if (failure) job.reject(failure);
      else if (session.closed) job.reject(new Error('转码会话已关闭'));
      else job.resolve(buffer);
      this._activeJobs -= 1;
      if (isPrefetch) this._activePrefetch -= 1;
      if (!failure && !session.closed && this.sessions.has(session.id)) {
        this._schedulePrefetch(session, (session.playheadIndex >= 0 ? session.playheadIndex : job.index) + 1);
      }
      this._pump();
    });
  }

  _cachePut(session, index, buffer) {
    if (!buffer || !buffer.length) return;
    const key = String(index);
    const prev = session.cache.get(key);
    if (prev) session.cacheBytes -= prev.bytes;
    session.cache.delete(key);
    const entry = { buffer, bytes: buffer.length, at: Date.now() };
    session.cache.set(key, entry);
    session.cacheBytes += entry.bytes;
    while (session.cacheBytes > this.cacheBytes && session.cache.size > 1) {
      const oldestKey = session.cache.keys().next().value;
      const evicted = session.cache.get(oldestKey);
      session.cache.delete(oldestKey);
      if (evicted) session.cacheBytes -= evicted.bytes;
    }
  }

  _videoKbpsFor(height) {
    if (this.videoKbps > 0) return this.videoKbps;
    if (height <= 480) return 1800;
    if (height <= 720) return 2800;
    return 4500;
  }

  /**
   * 生成单个 4 秒分片的 ffmpeg 参数。
   * - 远程直连（普通 MP4/MKV）：`-ss <起点> -i <上游> -t <时长>`；
   * - 本地 HLS 分片拼接文件：`-i <本地 TS> -ss <窗口内偏移> -t <时长>`（输出侧帧精确裁剪，
   *   避免 ffmpeg HLS demuxer 输入侧 seek 落到下一个分片边界导致丢帧/时长不足）。
   * 每段首帧为 IDR；TS 时间戳按原始时间偏移（-output_ts_offset）保持跨段连续。
   */
  _buildSegmentArgs(session, { startMs, durMs, mode, outFile, localInputFile = '', localOffsetMs = 0 }) {
    const startSec = Math.max(0, Number(startMs) || 0) / 1000;
    const durSec = Math.max(0.01, Number(durMs) || 0) / 1000;
    const width = session.outWidth || this.maxWidth;
    const height = session.outHeight || this.maxHeight;
    const vaapi = mode === 'vaapi';
    const args = ['-hide_banner', '-nostdin', '-loglevel', 'error', '-y'];
    if (vaapi) {
      args.push('-hwaccel', 'vaapi', '-hwaccel_device', this.device, '-hwaccel_output_format', 'vaapi');
    }
    if (localInputFile) {
      args.push(
        '-i', localInputFile,
        '-ss', (Math.max(0, Number(localOffsetMs) || 0) / 1000).toFixed(3),
        '-t', durSec.toFixed(3),
      );
    } else {
      args.push(...this._httpInputArgs(session));
      if (session.isHls) {
        args.push('-extension_picky', '0', '-allowed_segment_extensions', HLS_ALLOWED_SEGMENT_EXTENSIONS);
      }
      args.push('-ss', startSec.toFixed(3), '-i', this._inputTarget(session), '-t', durSec.toFixed(3));
    }
    args.push('-map', '0:v:0');
    if (session.hasAudio !== false) args.push('-map', '0:a:0?');
    args.push('-sn', '-dn');
    if (vaapi) {
      const kbps = this._videoKbpsFor(height);
      args.push(
        '-vf', `scale_vaapi=w=${width}:h=${height}:format=nv12`,
        '-c:v', 'h264_vaapi', '-profile:v', 'high',
        '-b:v', `${kbps}k`, '-maxrate', `${Math.round(kbps * 1.3)}k`, '-bufsize', `${kbps * 2}k`,
        '-g', '240', '-force_key_frames', '0',
      );
    } else {
      args.push(
        '-vf', `scale=${width}:${height}:flags=bicubic,format=yuv420p`,
        '-pix_fmt', 'yuv420p', '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '23',
        '-profile:v', 'high', '-g', '240', '-keyint_min', '24', '-sc_threshold', '0',
        '-force_key_frames', '0',
      );
    }
    if (session.hasAudio !== false) {
      args.push('-c:a', 'aac', '-b:a', '128k', '-ac', '2', '-ar', '48000');
    }
    args.push(
      '-f', 'mpegts',
      '-output_ts_offset', (startSec + 1.4).toFixed(3),
      '-muxdelay', '0', '-muxpreload', '0',
      outFile,
    );
    return args;
  }

  /** 调用 ffmpeg 生成一个分片；VAAPI 失败时该会话降级到 CPU libx264 并重试。 */
  async _encodeSegment(session, { startMs, durMs, index, localInputFile = '', localOffsetMs = 0 }) {
    const outFile = path.join(
      os.tmpdir(),
      `picktv-tc-${process.pid}-${session.id.slice(0, 6)}-${index}-${crypto.randomBytes(3).toString('hex')}.ts`,
    );
    const attempt = async (mode) => {
      const args = this._buildSegmentArgs(session, {
        startMs, durMs, mode, outFile, localInputFile, localOffsetMs,
      });
      await this._runProcess(this.ffmpegPath, args, { timeoutMs: this.segmentTimeoutMs, session });
      const buffer = await fs.promises.readFile(outFile);
      if (!buffer.length) throw new Error('转码输出为空');
      return buffer;
    };
    try {
      if (session.mode === 'vaapi') {
        try {
          return await attempt('vaapi');
        } catch (error) {
          if (session.closed) throw error;
          session.vaapiDisabled = true;
          session.mode = 'cpu';
          if (!session.vaapiWarned) {
            session.vaapiWarned = true;
            // 仅提示一次，后续分片直接走 CPU，避免每个分片都重复失败。
            try { console.warn('[transcode] VAAPI 转码失败，后续改用 CPU：' + ((error && error.message) || error)); } catch (e) { /* ignore */ }
          }
          return await attempt('cpu');
        }
      }
      return await attempt('cpu');
    } finally {
      try { await fs.promises.unlink(outFile); } catch (e) { /* ignore */ }
    }
  }

  // ------------------------------------------------------------------ 上游 HLS 分片按需读取（伪装扩展名 / 精确截取）

  async _httpGet(session, target, { maxBytes = 0, timeoutMs = this.ioTimeoutMs, range = '' } = {}) {
    let url = target;
    for (let redirectsLeft = HLS_MAX_REDIRECTS; ; redirectsLeft -= 1) {
      const result = await this._httpGetOnce(session, url, { maxBytes, timeoutMs, redirectsLeft, range });
      if (result && result.redirect) {
        if (redirectsLeft <= 0) throw new Error('HLS 上游重定向次数过多');
        url = result.redirect;
        continue;
      }
      return result;
    }
  }

  _httpGetOnce(session, target, { maxBytes = 0, timeoutMs = this.ioTimeoutMs, redirectsLeft = HLS_MAX_REDIRECTS, range = '' } = {}) {
    return new Promise((resolve, reject) => {
      if (session.closed) { reject(new Error('转码会话已关闭')); return; }
      let parsed;
      try { parsed = new URL(target); } catch (e) { reject(new Error('HLS 地址无效')); return; }
      if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
        reject(new Error('HLS 仅支持 http/https 地址'));
        return;
      }
      const lib = parsed.protocol === 'https:' ? https : http;
      const headers = Object.assign({
        'User-Agent': DEFAULT_USER_AGENT,
        'Accept': '*/*',
      }, session.headers || {}, { 'Accept-Encoding': 'identity' });
      if (range) headers.Range = String(range);

      let settled = false;
      let timer = null;
      let req = null;
      const finish = (error, value) => {
        if (settled) return;
        settled = true;
        if (timer) clearTimeout(timer);
        if (req) session.requests.delete(req);
        if (error) reject(error);
        else resolve(value);
      };

      req = lib.request(parsed, {
        method: 'GET',
        headers,
        agent: parsed.protocol === 'https:' ? this.httpsAgent : this.httpAgent,
      }, (res) => {
        const status = res.statusCode || 502;
        if ([301, 302, 303, 307, 308].includes(status)) {
          const location = res.headers.location;
          try { res.resume(); } catch (e) { /* ignore */ }
          if (!location || redirectsLeft <= 0) {
            finish(new Error(`HLS 上游重定向异常（HTTP ${status}）`));
            return;
          }
          let next;
          try { next = new URL(location, parsed).href; } catch (e) { finish(new Error('HLS 重定向地址无效')); return; }
          finish(null, { redirect: next });
          return;
        }
        if (status < 200 || status >= 300) {
          try { res.resume(); } catch (e) { /* ignore */ }
          finish(new Error(`HLS 上游返回 HTTP ${status}`));
          return;
        }
        const chunks = [];
        let total = 0;
        let done = false;
        res.on('data', (chunk) => {
          if (done) return;
          total += chunk.length;
          if (maxBytes > 0 && total > maxBytes) {
            done = true;
            try { res.destroy(); } catch (e) { /* ignore */ }
            finish(new Error('HLS 资源超出大小限制'));
            return;
          }
          chunks.push(chunk);
        });
        res.on('end', () => {
          if (done) return;
          done = true;
          let buffer = Buffer.concat(chunks);
          const encoding = String(res.headers['content-encoding'] || '').toLowerCase();
          try {
            if (encoding === 'gzip' || encoding === 'x-gzip') buffer = zlib.gunzipSync(buffer);
            else if (encoding === 'deflate') buffer = zlib.inflateSync(buffer);
            else if (encoding === 'br') buffer = zlib.brotliDecompressSync(buffer);
          } catch (e) {
            finish(new Error('HLS 响应解压失败'));
            return;
          }
          finish(null, {
            buffer,
            url: parsed.href,
            status,
            contentRange: String(res.headers['content-range'] || ''),
          });
        });
        res.on('error', (error) => {
          if (done) return;
          done = true;
          finish(error || new Error('HLS 上游响应失败'));
        });
        res.on('aborted', () => {
          if (done) return;
          done = true;
          finish(new Error('HLS 上游连接中断'));
        });
      });
      timer = setTimeout(() => {
        try { req.destroy(new Error('HLS 上游请求超时')); } catch (e) { /* ignore */ }
      }, Math.max(1000, Number(timeoutMs) || this.ioTimeoutMs));
      if (timer.unref) timer.unref();
      session.requests.add(req);
      req.on('error', (error) => {
        finish(session.closed ? new Error('转码会话已关闭') : (error || new Error('HLS 上游请求失败')));
      });
      req.end();
    });
  }

  /** 主播放列表（多码率）：优先选不超过输出上限的最高码率；都超出则选最低码率以降低转码负载。 */
  _pickHlsVariant(text, baseUrl) {
    const lines = String(text || '').split(/\r?\n/);
    let best = null;
    for (let i = 0; i < lines.length; i += 1) {
      const line = lines[i].trim();
      if (!line.startsWith('#EXT-X-STREAM-INF:')) continue;
      let j = i + 1;
      while (j < lines.length && (!lines[j].trim() || lines[j].trim().startsWith('#'))) j += 1;
      if (j >= lines.length) break;
      const attrs = parseAttributeList(line.slice('#EXT-X-STREAM-INF:'.length));
      let uri = '';
      try { uri = new URL(lines[j].trim(), baseUrl).href; } catch (e) { uri = ''; }
      const bandwidth = Number(attrs['AVERAGE-BANDWIDTH'] || attrs.BANDWIDTH || 0) || 0;
      let width = 0;
      let height = 0;
      const size = /^(\d+)x(\d+)$/i.exec(String(attrs.RESOLUTION || '').trim());
      if (size) { width = Number(size[1]) || 0; height = Number(size[2]) || 0; }
      const fits = (!width || width <= this.maxWidth) && (!height || height <= this.maxHeight);
      const candidate = { uri, bandwidth, fits };
      if (uri && (!best
        || (candidate.fits && !best.fits)
        || (candidate.fits === best.fits && (candidate.fits
          ? candidate.bandwidth > best.bandwidth
          : (candidate.bandwidth > 0 && (!best.bandwidth || candidate.bandwidth < best.bandwidth)))))) {
        best = candidate;
      }
      i = j;
    }
    return best ? best.uri : '';
  }

  _parseHlsMediaPlaylist(text, baseUrl) {
    const lines = String(text || '').split(/\r?\n/);
    const segments = [];
    let mediaSequence = 0;
    let pendingDuration = null;
    let currentKey = null;
    let unsupported = '';
    let totalSeconds = 0;
    let index = 0;
    let pendingDiscontinuity = false;
    for (const raw of lines) {
      const line = raw.trim();
      if (!line) continue;
      if (line.startsWith('#EXT-X-DISCONTINUITY')) {
        pendingDiscontinuity = true;
        continue;
      }
      if (line.startsWith('#EXT-X-MEDIA-SEQUENCE:')) {
        const n = Number(line.slice('#EXT-X-MEDIA-SEQUENCE:'.length).trim());
        if (Number.isFinite(n) && n >= 0) mediaSequence = Math.floor(n);
        continue;
      }
      if (line.startsWith('#EXT-X-KEY:')) {
        const attrs = parseAttributeList(line.slice('#EXT-X-KEY:'.length));
        const method = String(attrs.METHOD || 'NONE').toUpperCase();
        if (method === 'NONE') { currentKey = null; continue; }
        if (method !== 'AES-128' || !attrs.URI) {
          unsupported = unsupported || `HLS 加密方式 ${method || '未知'} 暂不支持按需转码`;
          continue;
        }
        let iv = '';
        if (attrs.IV) {
          const hex = String(attrs.IV).replace(/^0x/i, '');
          if (/^[0-9a-f]{1,32}$/i.test(hex)) iv = hex.padStart(32, '0').toLowerCase();
          else unsupported = unsupported || 'HLS 加密 IV 无效';
        }
        let keyUrl = '';
        try { keyUrl = new URL(attrs.URI, baseUrl).href; } catch (e) { unsupported = unsupported || 'HLS 密钥地址无效'; }
        currentKey = { method, uri: keyUrl, iv };
        continue;
      }
      if (line.startsWith('#EXT-X-MAP:')) {
        unsupported = unsupported || 'HLS fMP4（EXT-X-MAP）暂不支持按需截取';
        continue;
      }
      if (line.startsWith('#EXT-X-BYTERANGE')) {
        unsupported = unsupported || 'HLS 字节范围分片（EXT-X-BYTERANGE）暂不支持按需截取';
        continue;
      }
      if (line.startsWith('#EXTINF:')) {
        const value = Number(line.slice('#EXTINF:'.length).split(',')[0].trim());
        pendingDuration = Number.isFinite(value) && value > 0 ? value : null;
        continue;
      }
      if (line.startsWith('#')) continue;
      if (!(pendingDuration > 0)) continue;
      let segmentUrl = '';
      try { segmentUrl = new URL(line, baseUrl).href; } catch (e) { segmentUrl = ''; }
      if (!segmentUrl) continue;
      const startMs = Math.round(totalSeconds * 1000);
      totalSeconds += pendingDuration;
      const endMs = Math.round(totalSeconds * 1000);
      segments.push({
        url: segmentUrl,
        startMs,
        endMs,
        seq: mediaSequence + index,
        key: currentKey ? Object.assign({}, currentKey) : null,
        discontinuity: pendingDiscontinuity,
      });
      index += 1;
      pendingDuration = null;
      pendingDiscontinuity = false;
    }
    if (!segments.length && !unsupported) unsupported = 'HLS 播放列表中没有媒体分片';
    return {
      segments,
      groups: this._groupHlsSegments(segments, this.segmentMs),
      totalMs: Math.round(totalSeconds * 1000),
      unsupported,
    };
  }

  /**
   * 上游 HLS 分片时长常常很不均匀（1–5 秒，长尾 1 秒片很多）；
   * 按原始分片 1:1 输出虚拟分片会产生大量 1–2 秒碎片，生成一个分片要拉取+编码 2–4 秒，
   * 吞吐直接低于实时。这里把连续上游分片合并成至少 minMs 的虚拟分片（不跨 EXT-X-DISCONTINUITY），
   * 播放列表/转码索引都以虚拟分片为单位，EXTINF 仍按各分片真实时长累计（原片时间轴不变）。
   */
  _groupHlsSegments(segments, minMs) {
    const list = Array.isArray(segments) ? segments : [];
    const threshold = Math.max(1000, Number(minMs) || this.segmentMs || 4000);
    const groups = [];
    let first = 0;
    let duration = 0;
    for (let i = 0; i < list.length; i += 1) {
      const seg = list[i];
      if (i > first && seg.discontinuity) {
        if (i > first) groups.push({ first, last: i, startMs: list[first].startMs, endMs: list[i - 1].endMs });
        first = i;
        duration = 0;
      }
      const segDur = Math.max(0, (Number(seg.endMs) || 0) - (Number(seg.startMs) || 0));
      duration += segDur;
      if (duration >= threshold || i === list.length - 1) {
        groups.push({ first, last: i + 1, startMs: list[first].startMs, endMs: seg.endMs });
        first = i + 1;
        duration = 0;
      }
    }
    // 末尾残余过短的虚拟分片并入前一组（不跨断点），避免出现 <1 秒的尾片。
    if (groups.length >= 2) {
      const tail = groups[groups.length - 1];
      const prev = groups[groups.length - 2];
      const tailDur = Math.max(0, tail.endMs - tail.startMs);
      const crossesDiscontinuity = list.slice(tail.first, tail.last).some((seg) => seg && seg.discontinuity);
      if (!crossesDiscontinuity && tailDur > 0 && tailDur < Math.max(1000, threshold / 2)) {
        prev.last = tail.last;
        prev.endMs = tail.endMs;
        groups.pop();
      }
    }
    return groups;
  }

  async _ensureHlsPlaylist(session) {
    if (session.hls) return session.hls;
    if (session.hlsLoading) return session.hlsLoading;
    const loading = (async () => {
      let url = session.target;
      for (let depth = 0; depth < 3; depth += 1) {
        const fetched = await this._httpGet(session, url, {
          maxBytes: HLS_MAX_PLAYLIST_BYTES,
          timeoutMs: Math.max(this.probeTimeoutMs, this.ioTimeoutMs),
        });
        const text = fetched.buffer.toString('utf8');
        if (!/#EXTM3U/i.test(text)) throw new Error('HLS 播放列表格式无效');
        const variant = this._pickHlsVariant(text, fetched.url);
        if (variant) { url = variant; continue; }
        const parsed = this._parseHlsMediaPlaylist(text, fetched.url);
        session.hls = parsed;
        return parsed;
      }
      throw new Error('HLS 播放列表嵌套层级过多');
    })();
    session.hlsLoading = loading;
    try {
      return await loading;
    } finally {
      if (session.hlsLoading === loading) session.hlsLoading = null;
    }
  }

  _hlsCachePut(session, key, buffer) {
    if (!buffer || !buffer.length) return;
    const prev = session.hlsSegCache.get(key);
    if (prev) session.hlsSegCacheBytes -= prev.bytes;
    session.hlsSegCache.delete(key);
    const entry = { buffer, bytes: buffer.length, at: Date.now() };
    session.hlsSegCache.set(key, entry);
    session.hlsSegCacheBytes += entry.bytes;
    while (session.hlsSegCacheBytes > this.hlsCacheBytes && session.hlsSegCache.size > 1) {
      const oldestKey = session.hlsSegCache.keys().next().value;
      const evicted = session.hlsSegCache.get(oldestKey);
      session.hlsSegCache.delete(oldestKey);
      if (evicted) session.hlsSegCacheBytes -= evicted.bytes;
    }
  }

  async _decryptHlsSegment(session, seg, buffer) {
    const key = seg.key || {};
    if (!key.uri) throw new Error('HLS 加密分片缺少密钥地址');
    let pending = session.hlsKeys.get(key.uri);
    if (!pending) {
      pending = this._httpGet(session, key.uri, { maxBytes: 4096, timeoutMs: this.ioTimeoutMs }).then((fetched) => {
        if (!fetched.buffer || fetched.buffer.length < 16) throw new Error('HLS 密钥长度无效');
        return fetched.buffer.subarray(0, 16);
      });
      session.hlsKeys.set(key.uri, pending);
      const clearOnError = () => {
        if (session.hlsKeys.get(key.uri) === pending) session.hlsKeys.delete(key.uri);
      };
      pending.catch(clearOnError);
    }
    const keyBytes = await pending;
    let iv;
    if (key.iv) {
      iv = Buffer.from(key.iv, 'hex');
    } else {
      iv = Buffer.alloc(16);
      const seq = Number.isFinite(Number(seg.seq)) ? Math.max(0, Math.floor(Number(seg.seq))) : 0;
      iv.writeBigUInt64BE(BigInt(seq), 8);
    }
    if (iv.length !== 16) throw new Error('HLS 加密 IV 无效');
    try {
      const decipher = crypto.createDecipheriv('aes-128-cbc', keyBytes, iv);
      return Buffer.concat([decipher.update(buffer), decipher.final()]);
    } catch (error) {
      throw new Error('HLS AES-128 解密失败：' + ((error && error.message) || error));
    }
  }

  /**
   * 下载上游 HLS 分片：先 Range 探测总长度，若 CDN 支持 Range 则按 256KB 分块并发下载并拼接。
   * 这类源常对单条连接限速（约 130–300 KB/s），并发 Range（256KB×8）可把 2MB 分片从 6–15 秒降到约 1–1.5 秒，
   * 从而让 4K 源按需转码的启动和连续播放都跟得上；不支持 Range 时退回普通整段下载。
   */
  async _downloadHlsSegmentBuffer(session, url, { maxBytes = HLS_MAX_SEGMENT_BYTES, timeoutMs = this.ioTimeoutMs * 2 } = {}) {
    const CHUNK_BYTES = 256 * 1024;
    const CONCURRENCY = 8;
    const first = await this._httpGet(session, url, {
      maxBytes,
      timeoutMs,
      range: `bytes=0-${CHUNK_BYTES - 1}`,
    });
    if (first.status !== 206) return first.buffer;
    const match = /^bytes\s+(\d+)-(\d+)\/(\d+)$/i.exec(String(first.contentRange || '').trim());
    if (!match || Number(match[1]) !== 0) {
      const full = await this._httpGet(session, url, { maxBytes, timeoutMs });
      return full.buffer;
    }
    const firstEnd = Number(match[2]);
    const total = Number(match[3]);
    if (!(total > 0) || first.buffer.length !== firstEnd + 1) {
      const full = await this._httpGet(session, url, { maxBytes, timeoutMs });
      return full.buffer;
    }
    if (total > maxBytes) throw new Error('HLS 分片超出大小限制');
    if (first.buffer.length >= total) return first.buffer.slice(0, total);
    const ranges = [];
    for (let start = firstEnd + 1; start < total; start += CHUNK_BYTES) {
      ranges.push({ start, end: Math.min(total - 1, start + CHUNK_BYTES - 1) });
    }
    const results = new Array(ranges.length);
    let cursor = 0;
    const worker = async () => {
      for (;;) {
        const index = cursor;
        cursor += 1;
        if (index >= ranges.length) return;
        const { start, end } = ranges[index];
        const expected = end - start + 1;
        let lastError = null;
        for (let attempt = 0; attempt < 2; attempt += 1) {
          if (session.closed) throw new Error('转码会话已关闭');
          try {
            const res = await this._httpGet(session, url, {
              maxBytes: expected + 1024,
              timeoutMs,
              range: `bytes=${start}-${end}`,
            });
            if (res.status !== 206) throw new Error(`分段响应 HTTP ${res.status}`);
            if (res.buffer.length !== expected) throw new Error('分段长度不符');
            results[index] = res.buffer;
            lastError = null;
            break;
          } catch (error) {
            lastError = error;
          }
        }
        if (lastError) throw lastError;
      }
    };
    await Promise.all(Array.from({ length: Math.min(CONCURRENCY, ranges.length) }, () => worker()));
    const joined = Buffer.concat([first.buffer, ...results]);
    if (joined.length !== total) throw new Error('HLS 分片拼接长度不符');
    return joined;
  }

  async _fetchHlsSegment(session, seg) {
    const hit = session.hlsSegCache.get(seg.url);
    if (hit) {
      hit.at = Date.now();
      session.hlsSegCache.delete(seg.url);
      session.hlsSegCache.set(seg.url, hit);
      return hit.buffer;
    }
    let pending = session.hlsSegFetches.get(seg.url);
    if (!pending) {
      pending = (async () => {
        let buffer = await this._downloadHlsSegmentBuffer(session, seg.url, {
          maxBytes: HLS_MAX_SEGMENT_BYTES,
          timeoutMs: Math.max(this.ioTimeoutMs * 2, 20000),
        });
        if (seg.key && seg.key.method === 'AES-128') buffer = await this._decryptHlsSegment(session, seg, buffer);
        if (!buffer.length) throw new Error('HLS 上游分片为空');
        this._hlsCachePut(session, seg.url, buffer);
        return buffer;
      })();
      session.hlsSegFetches.set(seg.url, pending);
      const cleanup = () => {
        if (session.hlsSegFetches.get(seg.url) === pending) session.hlsSegFetches.delete(seg.url);
      };
      pending.then(cleanup, cleanup);
    }
    return pending;
  }

  /** 二分查找覆盖 [startMs, endMs) 的上游 HLS 分片范围 [first, last)。 */
  _findHlsWindow(segments, startMs, endMs) {
    let lo = 0;
    let hi = segments.length;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (segments[mid].endMs <= startMs) lo = mid + 1;
      else hi = mid;
    }
    if (lo >= segments.length) return null;
    let last = lo;
    while (last < segments.length && segments[last].startMs < endMs) last += 1;
    if (last <= lo) last = lo + 1;
    return { first: lo, last };
  }

  async _generateHlsSegment(session, index) {
    const playlist = await this._ensureHlsPlaylist(session);
    if (playlist.unsupported) throw new Error(playlist.unsupported);
    const segments = playlist.segments || [];
    const groups = Array.isArray(playlist.groups) && playlist.groups.length
      ? playlist.groups
      : this._groupHlsSegments(segments, this.segmentMs);
    if (!(index >= 0 && index < groups.length)) throw new Error('分片超出视频时长');
    const group = groups[index];
    const startMs = group.startMs;
    const endMs = Math.min(group.endMs, session.durationMs || group.endMs);
    const durMs = endMs - startMs;
    if (!(durMs > 0)) throw new Error('分片超出视频时长');
    const firstIndex = group.first;
    const lastIndex = group.last;
    if (!(firstIndex >= 0 && lastIndex <= segments.length && lastIndex > firstIndex)) {
      throw new Error('HLS 播放列表缺少对应时间段的分片');
    }
    if (lastIndex - firstIndex > 32) throw new Error('HLS 分片过碎，无法按需截取');
    const debug = !!process.env.PICKTV_TRANSCODE_DEBUG;
    const fetchStart = Date.now();
    if (session.closed) throw new Error('转码会话已关闭');
    // 虚拟分片覆盖的多个上游分片并行下载（同一 URL 由 hlsSegFetches 去重）；慢速 CDN 下减少串行等待。
    const slice = segments.slice(firstIndex, lastIndex);
    const buffers = await Promise.all(slice.map((seg) => this._fetchHlsSegment(session, seg)));
    const fetchedAt = Date.now();
    const inputBuffer = Buffer.concat(buffers);
    const firstSeg = segments[firstIndex];
    const offsetMs = Math.max(0, startMs - firstSeg.startMs);
    const inputFile = path.join(
      os.tmpdir(),
      `picktv-hls-${process.pid}-${session.id.slice(0, 6)}-${index}-${crypto.randomBytes(3).toString('hex')}.ts`,
    );
    await fs.promises.writeFile(inputFile, inputBuffer);
    try {
      const output = await this._encodeSegment(session, {
        startMs, durMs, index, localInputFile: inputFile, localOffsetMs: offsetMs,
      });
      if (debug) {
        try {
          console.error(`[transcode-debug] hls seg=${index} upstream=${firstIndex}-${lastIndex - 1} durMs=${Math.round(durMs)} offsetMs=${Math.round(offsetMs)} fetchMs=${fetchedAt - fetchStart} encodeMs=${Date.now() - fetchedAt} in=${inputBuffer.length} out=${output.length}`);
        } catch (e) { /* ignore */ }
      }
      return output;
    } finally {
      try { await fs.promises.unlink(inputFile); } catch (e) { /* ignore */ }
    }
  }

  async _generateSegment(session, index) {
    if (session.state !== 'ready') throw new Error('转码会话尚未就绪');
    if (session.isHls) return this._generateHlsSegment(session, index);
    const startMs = index * this.segmentMs;
    const durMs = Math.min(this.segmentMs, session.durationMs - startMs);
    if (!(durMs > 0)) throw new Error('分片超出视频时长');
    return this._encodeSegment(session, { startMs, durMs, index });
  }

  async _servePlaylist(req, res, session, method) {
    session.lastAccessAt = Date.now();
    try {
      await this._ensureProbed(session);
    } catch (error) {
      sendText(res, session.closed ? 410 : 502, '服务端转码不可用：' + ((error && error.message) || '探测失败'));
      return;
    }
    if (session.closed) {
      sendText(res, 410, '转码会话已失效，请重新开始播放');
      return;
    }
    if (session.isHls) {
      try {
        const parsed = await this._ensureHlsPlaylist(session);
        if (parsed.unsupported) {
          sendText(res, 502, '服务端转码不可用：' + parsed.unsupported);
          return;
        }
        session.segmentCount = Array.isArray(parsed.groups) ? parsed.groups.length : parsed.segments.length;
      } catch (error) {
        sendText(res, session.closed ? 410 : 502, '服务端转码不可用：' + ((error && error.message) || 'HLS 播放列表读取失败'));
        return;
      }
      if (session.closed) {
        sendText(res, 410, '转码会话已失效，请重新开始播放');
        return;
      }
    }
    const playlist = this._buildPlaylist(session);
    res.writeHead(200, {
      'Content-Type': 'application/vnd.apple.mpegurl; charset=utf-8',
      'Content-Length': Buffer.byteLength(playlist),
      'Cache-Control': 'no-store',
      'X-Content-Type-Options': 'nosniff',
    });
    if (method === 'HEAD') {
      res.end();
      return;
    }
    res.end(playlist);
    // 列表先完整返回（全量时长），随后立即预热起播分片并只预取播放头后面的 N 个分片。
    const startIndex = this._segmentIndexAt(session, session.startPositionMs);
    this._getSegment(session, startIndex, true).catch(() => {});
  }

  async _serveSegment(req, res, session, index, method) {
    session.lastAccessAt = Date.now();
    try {
      await this._ensureProbed(session);
    } catch (error) {
      sendText(res, session.closed ? 410 : 502, '服务端转码不可用：' + ((error && error.message) || '探测失败'));
      return;
    }
    if (session.isHls) {
      try {
        const parsed = await this._ensureHlsPlaylist(session);
        if (parsed.unsupported) {
          sendText(res, 502, '服务端转码不可用：' + parsed.unsupported);
          return;
        }
        session.segmentCount = Array.isArray(parsed.groups) ? parsed.groups.length : parsed.segments.length;
      } catch (error) {
        sendText(res, session.closed ? 410 : 502, '服务端转码不可用：' + ((error && error.message) || 'HLS 播放列表读取失败'));
        return;
      }
    }
    if (index < 0 || index >= session.segmentCount) {
      sendText(res, 404, '分片不存在');
      return;
    }
    let buffer;
    try {
      buffer = await this._getSegment(session, index, true);
    } catch (error) {
      sendText(res, session.closed ? 410 : 502, '服务端转码失败：' + ((error && error.message) || '未知错误'));
      return;
    }
    if (session.closed) {
      sendText(res, 410, '转码会话已失效，请重新开始播放');
      return;
    }
    res.writeHead(200, {
      'Content-Type': 'video/mp2t',
      'Content-Length': buffer.length,
      'Cache-Control': 'no-store',
      'X-Content-Type-Options': 'nosniff',
    });
    if (method === 'HEAD') {
      res.end();
      return;
    }
    res.end(buffer);
  }

  async serve(req, res, pathname) {
    const method = req.method || 'GET';
    if (method !== 'GET' && method !== 'HEAD') {
      sendText(res, 405, 'Method Not Allowed');
      return;
    }
    const rest = String(pathname || '').slice(TRANSCODE_PREFIX.length);
    const parts = rest.split('/');
    if (parts.length !== 3) {
      sendText(res, 404, '转码地址无效');
      return;
    }
    let id;
    let name;
    try {
      id = decodeURIComponent(parts[0]);
      name = decodeURIComponent(parts[2]);
    } catch (e) {
      sendText(res, 400, '转码地址无效');
      return;
    }
    const session = this.sessions.get(id);
    if (!session) {
      sendText(res, 410, '转码会话已失效，请重新开始播放');
      return;
    }
    if (!safeEqual(this._sig(id, name), parts[1])) {
      sendText(res, 403, '转码地址签名无效');
      return;
    }
    if (name === 'playlist.m3u8') {
      await this._servePlaylist(req, res, session, method);
      return;
    }
    const match = /^seg-(\d{5})\.ts$/.exec(name);
    if (!match) {
      sendText(res, 404, '转码资源不存在');
      return;
    }
    await this._serveSegment(req, res, session, Number(match[1]), method);
  }
}

module.exports = {
  TranscodeService,
  TRANSCODE_PREFIX,
};

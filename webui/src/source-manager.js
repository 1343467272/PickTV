'use strict';

const fs = require('fs');
const path = require('path');
const net = require('net');
const { spawn } = require('child_process');
const { EventEmitter } = require('events');
const { resolveSourceNodeRuntime } = require('./node-runtime');
const {
  AppError, HttpRequestError, sha256Hex, md5Hex, ensureDir, copyFileSafe, clone, nowMs, sleep,
  fetchBuffer, requestJson, truncate,
} = require('./util');

const MAX_SCRIPT_BYTES = 64 * 1024 * 1024;
const MAX_MANIFEST_BYTES = 4096;
const START_TIMEOUT_MS = 30000;

function parseSourceUrl(raw) {
  const text = String(raw == null ? '' : raw).trim();
  if (!text) throw new AppError('请输入 Node 点播源地址');
  let parsed;
  try {
    parsed = new URL(text);
  } catch (e) {
    throw new AppError('请输入有效的地址（http/https，并以 .js.md5 结尾）');
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    throw new AppError('点播源地址只支持 http:// 或 https://');
  }
  if (!parsed.pathname.toLowerCase().endsWith('.js.md5')) {
    throw new AppError('点播源地址必须以 .js.md5 结尾（例如 https://example.com/cat/index.js.md5）');
  }
  parsed.hash = '';
  let auth = null;
  if (parsed.username || parsed.password) {
    auth = { username: decodeURIComponent(parsed.username), password: decodeURIComponent(parsed.password) };
    parsed.username = '';
    parsed.password = '';
  }
  const url = parsed.toString();
  return { url, auth, id: sha256Hex(url).slice(0, 16) };
}

function scriptUrl(manifestUrl) {
  const parsed = new URL(manifestUrl);
  const pathname = parsed.pathname;
  if (!pathname.toLowerCase().endsWith('.js.md5')) throw new AppError('点播源地址必须以 .js.md5 结尾');
  parsed.pathname = pathname.slice(0, pathname.length - 4);
  return parsed.toString();
}

function parseExt(value) {
  if (value === undefined || value === null) return null;
  if (typeof value !== 'string') return value;
  const text = value.trim();
  if (!text) return null;
  try {
    return JSON.parse(text);
  } catch (e) {
    return value;
  }
}

function flagNumber(value, fallback) {
  if (value === undefined || value === null || value === '') return fallback;
  if (value === false || value === 0 || value === '0' || value === 'false') return 0;
  if (value === true || value === 'true') return 1;
  const num = Number(value);
  return Number.isFinite(num) ? (num ? 1 : 0) : fallback;
}

function isLoopbackHost(hostname) {
  return hostname === '127.0.0.1' || hostname === 'localhost' || hostname === '::1' || hostname === '[::1]';
}

/** Rewrite a loopback URL returned by the node source so it is relative to the WebUI origin. */
function rewriteForClient(value, port) {
  if (typeof value !== 'string' || !value || !port) return value;
  const pattern = new RegExp(`^https?://(?:127\\.0\\.0\\.1|localhost):${port}(?=/|$|\\?|#)`, 'i');
  if (!pattern.test(value)) return value;
  const stripped = value.replace(pattern, '');
  return stripped === '' ? '/' : stripped;
}

/** Rewrite loopback URLs into the active node source port for mpv / server-side fetches. */
function rewriteForPlayer(value, port) {
  if (typeof value !== 'string' || !value) return value;
  let parsed;
  try {
    parsed = new URL(value);
  } catch (e) {
    return value;
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return value;
  if (!isLoopbackHost(parsed.hostname)) return value;
  if (!port) return value;
  parsed.hostname = '127.0.0.1';
  parsed.port = String(port);
  return parsed.toString();
}

function normalizeDanmakuUrl(raw, port) {
  const text = typeof raw === 'string' ? raw.trim() : '';
  if (!text) return '';
  if (/^https?:\/\//i.test(text)) {
    try {
      const parsed = new URL(text);
      if (isLoopbackHost(parsed.hostname) && port) {
        parsed.hostname = '127.0.0.1';
        parsed.port = String(port);
      }
      return parsed.toString();
    } catch (e) {
      return text;
    }
  }
  const suffix = text.startsWith('/') ? text : `/${text}`;
  return `http://127.0.0.1:${port || 80}${suffix}`;
}

function siteKind(key, name) {
  const baseKey = String(key || '').replace(/^nodejs_/, '').toLowerCase();
  if (/直播/.test(name || '')) return 'live';
  if (/(^|_)(huya|douyu|yylive|live)(_|$)/.test(baseKey)) return 'live';
  return 'vod';
}

function normalizeApiPath(api, key) {
  let value = typeof api === 'string' ? api.trim() : '';
  if (/^https?:\/\//i.test(value)) {
    try {
      const parsed = new URL(value);
      value = parsed.pathname + (parsed.search || '');
    } catch (e) {
      value = '';
    }
  }
  if (!value) {
    const baseKey = String(key).replace(/^nodejs_/, '');
    value = `/spider/${encodeURIComponent(baseKey)}/3`;
  }
  if (!value.startsWith('/')) value = '/' + value;
  return value;
}

/**
 * Convert the node source `/config` document into WebUI site records.
 * Mirrors AndroidNodeSourceManager.normalizeConfig() but keeps node://local path semantics.
 */
function normalizeConfig(raw, port) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
    throw new AppError('Node 点播配置格式无效', 502);
  }
  const video = raw.video && typeof raw.video === 'object' && !Array.isArray(raw.video) ? raw.video : {};
  const input = Array.isArray(video.sites) ? video.sites : [];
  const seen = new Set();
  const sites = [];
  for (const entry of input) {
    if (!entry || typeof entry !== 'object') continue;
    let key = String(entry.key == null ? '' : entry.key).trim();
    if (!key || seen.has(key)) continue;
    seen.add(key);
    const name = String(entry.name == null ? key : entry.name).trim() || key;
    const api = normalizeApiPath(entry.api, key);
    const header = entry.header && typeof entry.header === 'object' && !Array.isArray(entry.header) ? entry.header : null;
    sites.push({
      key,
      name,
      type: 3,
      api,
      ext: entry.ext === undefined ? null : entry.ext,
      header,
      style: entry.style && typeof entry.style === 'object' ? entry.style : null,
      searchable: flagNumber(entry.searchable, 1),
      quickSearch: flagNumber(entry.quickSearch, 1),
      filterable: flagNumber(entry.filterable, 1),
      indexs: flagNumber(entry.indexs, 0),
      enabled: entry.enable === false ? 0 : 1,
      hide: flagNumber(entry.hide, 0),
      kind: siteKind(key, name),
    });
  }
  let danmaku = typeof raw.danmuSearchUrl === 'string' ? raw.danmuSearchUrl : '';
  if (!danmaku && typeof video.danmuSearchUrl === 'string') danmaku = video.danmuSearchUrl;
  const danmakuApi = typeof raw.danmaku === 'string' ? raw.danmaku.trim() : '';
  return {
    sites,
    danmakuUrl: normalizeDanmakuUrl(danmaku, port),
    danmakuApi,
    color: Array.isArray(raw.color) ? raw.color : null,
  };
}

function freePort() {
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.unref();
    server.on('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const port = server.address().port;
      server.close(() => resolve(port));
    });
  });
}

function fileMd5(file) {
  return md5Hex(fs.readFileSync(file));
}

function writeFileAtomic(file, buffer) {
  ensureDir(path.dirname(file));
  const tmp = `${file}.${process.pid}.${Date.now()}.tmp`;
  fs.writeFileSync(tmp, buffer);
  fs.renameSync(tmp, file);
}

function publicSource(item) {
  if (!item) return null;
  return {
    id: item.id,
    url: item.url,
    name: item.name || item.url,
    addedAt: item.addedAt || 0,
    updatedAt: item.updatedAt || 0,
    lastUpdateAt: item.lastUpdateAt || 0,
    hasAuth: !!(item.auth && (item.auth.username || item.auth.password)),
  };
}

class SourceManager extends EventEmitter {
  constructor({ dataDir, store, bootstrapPath, nodePath }) {
    super();
    this.dataDir = dataDir;
    this.store = store;
    this.bootstrapPath = bootstrapPath || path.join(__dirname, 'node-bootstrap.js');
    this.explicitNodePath = nodePath || '';
    // Node 点播源固定使用随 WebUI 集成的 Node.js 18 运行时启动，保证与安卓端一致。
    this.nodeRuntime = this._detectNodeRuntime();
    this.nodePath = this.nodeRuntime.available ? this.nodeRuntime.path : '';
    this.runtimeDir = path.join(dataDir, 'runtime');
    this.sourcesDir = path.join(dataDir, 'sources');
    ensureDir(this.runtimeDir);
    ensureDir(this.sourcesDir);
    this.active = null;
    this.pendingRestart = false;
    this.status = {
      state: 'idle', stage: '', error: '', port: 0, id: '', url: '', updatedAt: nowMs(),
    };
  }

  _detectNodeRuntime() {
    if (this.explicitNodePath) {
      return {
        path: this.explicitNodePath,
        source: 'explicit',
        bundled: false,
        available: true,
        version: '',
        error: '',
      };
    }
    return resolveSourceNodeRuntime({ appRoot: path.resolve(__dirname, '..') });
  }

  getNodeRuntimeInfo() {
    return clone(this.nodeRuntime);
  }

  sourceDir(id) {
    return path.join(this.sourcesDir, id);
  }

  scriptFile(id) {
    return path.join(this.sourceDir(id), 'index.js');
  }

  _setStatus(patch) {
    this.status = Object.assign({}, this.status, patch, { updatedAt: nowMs() });
    if (this.status.state !== 'error') this.status.error = patch.error || '';
    this.emit('status', clone(this.status));
  }

  getStatus() {
    return clone(this.status);
  }

  getActive() {
    return this.active;
  }

  getActivePort() {
    return this.active ? this.active.port : 0;
  }

  getSites() {
    return this.active ? clone(this.active.sites) : [];
  }

  getDanmakuUrl() {
    return this.active ? this.active.danmakuUrl : '';
  }

  getDanmakuApi() {
    return this.active && this.active.danmakuApi ? this.active.danmakuApi : '';
  }

  getSourceState() {
    return {
      status: this.getStatus(),
      activeId: this.store.activeId || '',
      sources: this.store.list().map(publicSource),
      sites: this.getSites(),
      danmakuUrl: this.getDanmakuUrl(),
      nodeRuntime: this.getNodeRuntimeInfo(),
    };
  }

  getLogs(maxChars = 4000) {
    const id = this.active ? this.active.id : (this.status.id || this.store.activeId);
    if (!id) return '';
    const file = path.join(this.sourceDir(id), 'runtime.log');
    try {
      const stat = fs.statSync(file);
      const size = Math.min(stat.size, maxChars * 4);
      const fd = fs.openSync(file, 'r');
      const buffer = Buffer.alloc(size);
      fs.readSync(fd, buffer, 0, size, stat.size - size);
      fs.closeSync(fd);
      return truncate(buffer.toString('utf8'), maxChars);
    } catch (e) {
      return '';
    }
  }

  _authHeaders(item, url) {
    if (!item.auth || (!item.auth.username && !item.auth.password)) return {};
    try {
      const a = new URL(item.url);
      const b = new URL(url);
      if (a.origin !== b.origin) return {};
      const token = Buffer.from(`${item.auth.username}:${item.auth.password}`, 'utf8').toString('base64');
      return { Authorization: `Basic ${token}` };
    } catch (e) {
      return {};
    }
  }

  async _downloadBuffer(item, url, { timeout, maxBytes }) {
    let result;
    try {
      result = await fetchBuffer(url, { headers: this._authHeaders(item, url), timeout, maxBytes });
    } catch (error) {
      if (error instanceof HttpRequestError) {
        throw new AppError(`下载失败：${error.message}`, 502);
      }
      throw new AppError(`下载失败：${error.message || error}`, 502);
    }
    if (!result.ok) {
      let detail = '';
      try {
        const json = JSON.parse(result.text);
        detail = json.message || json.msg || '';
      } catch (e) {
        detail = truncate(result.text.replace(/\s+/g, ' ').trim(), 200);
      }
      throw new AppError(`下载失败（HTTP ${result.status}）${detail ? '：' + detail : ''}`, 502);
    }
    return result.buffer;
  }

  /** Download the .md5 manifest and (if needed) verify + store index.js. */
  async _ensureScript(item, { force = false } = {}) {
    // Linux 版每次激活/检查都会重新拉取 .md5，只有脚本 md5 变化才会重新下载校验。
    const dir = this.sourceDir(item.id);
    ensureDir(dir);
    const script = this.scriptFile(item.id);
    this._setStatus({ state: 'downloading', stage: '下载校验文件', id: item.id, url: item.url, error: '', port: 0 });
    const manifestBuffer = await this._downloadBuffer(item, item.url, { timeout: 30000, maxBytes: MAX_MANIFEST_BYTES });
    const expected = manifestBuffer.toString('utf8').trim().toLowerCase();
    if (!/^[a-f0-9]{32}$/.test(expected)) {
      throw new AppError('Node 点播源 MD5 文件无效（应为 32 位十六进制）', 502);
    }
    if (fs.existsSync(script) && fileMd5(script) === expected) {
      try {
        const stamp = path.join(dir, 'updated-at');
        if (!fs.existsSync(stamp)) fs.writeFileSync(stamp, String(nowMs()));
        else fs.utimesSync(stamp, new Date(), new Date());
      } catch (e) { /* ignore */ }
      this._setStatus({ stage: '已是最新' });
      return { updated: false, expected };
    }
    this._setStatus({ state: 'verifying', stage: '下载并校验脚本' });
    let downloadUrl;
    try {
      downloadUrl = scriptUrl(item.url);
    } catch (e) {
      throw new AppError(e.message, 400);
    }
    const bytes = await this._downloadBuffer(item, downloadUrl, { timeout: 180000, maxBytes: MAX_SCRIPT_BYTES });
    const actual = md5Hex(bytes);
    if (actual !== expected) {
      throw new AppError('Node 点播源脚本 MD5 校验失败，已拒绝加载', 502);
    }
    if (fs.existsSync(script)) {
      try {
        copyFileSafe(script, path.join(dir, 'index.js.previous'));
      } catch (e) { /* ignore */ }
    }
    writeFileAtomic(script, bytes);
    const stamp = path.join(dir, 'updated-at');
    const stat = fs.existsSync(stamp) ? fs.statSync(stamp) : null;
    const previousUpdated = stat ? stat.mtimeMs : 0;
    fs.writeFileSync(stamp, String(nowMs()));
    this.store.update(item.id, { lastUpdateAt: nowMs() });
    this._setStatus({ stage: '脚本已校验' });
    return { updated: true, expected, previousUpdated, firstInstall: !previousUpdated };
  }

  async _waitHealthy(child, port, deadlineMs) {
    const end = Date.now() + deadlineMs;
    while (Date.now() < end) {
      if (!child || child.exitCode !== null || child.signalCode) return false;
      try {
        const data = await requestJson(`http://127.0.0.1:${port}/health`, { timeout: 800, maxBytes: 65536 });
        if (data && (data.ok === true || data.status === 'ok')) return true;
      } catch (e) { /* keep probing */ }
      await sleep(200);
    }
    return false;
  }

  async _startRuntime(item, port) {
    if (!this.nodeRuntime.available) {
      // 运行期间补装了内置运行时也无需重启 WebUI 即可生效
      this.nodeRuntime = this._detectNodeRuntime();
      this.nodePath = this.nodeRuntime.available ? this.nodeRuntime.path : '';
    }
    if (!this.nodeRuntime.available || !this.nodePath) {
      const reason = this.nodeRuntime.error || '未找到内置 Node.js 18 运行时';
      throw new AppError(`${reason}。请在 webui 目录运行 ./scripts/install-node.sh 安装内置 Node.js 18 后重试`, 500);
    }
    const dir = this.sourceDir(item.id);
    const script = this.scriptFile(item.id);
    if (!fs.existsSync(script)) throw new AppError('Node 点播源脚本不存在，请重新检查更新', 500);
    const dataDir = path.join(dir, 'data');
    ensureDir(dataDir);
    const runtimeFile = path.join(this.runtimeDir, `runtime-${item.id}.json`);
    const runtimeConfig = {
      script,
      dataDir,
      port,
      environment: { PICKTV_WEBUI: '1' },
    };
    fs.writeFileSync(runtimeFile, JSON.stringify(runtimeConfig));
    const logFile = path.join(dir, 'runtime.log');
    let logFd = null;
    try { logFd = fs.openSync(logFile, 'a'); } catch (e) { logFd = 'ignore'; }
    let child;
    try {
      child = spawn(this.nodePath, [this.bootstrapPath, runtimeFile], {
        cwd: dataDir,
        stdio: ['ignore', logFd, logFd],
        windowsHide: true, // Windows 上 node 子进程是控制台程序，避免弹出黑框
        env: Object.assign({}, process.env, {
          NO_PROXY: [process.env.NO_PROXY, '127.0.0.1', 'localhost', '::1'].filter(Boolean).join(','),
          no_proxy: [process.env.no_proxy, '127.0.0.1', 'localhost', '::1'].filter(Boolean).join(','),
        }),
      });
    } finally {
      if (typeof logFd === 'number') {
        try { fs.closeSync(logFd); } catch (e) { /* ignore */ }
      }
    }
    const runtime = { id: item.id, url: item.url, port, child, runtimeFile, sites: [], danmakuUrl: '', config: null, stopping: false };
    child.on('error', (error) => {
      try { fs.appendFileSync(logFile, `\n[spawn error] ${error.message}\n`); } catch (e) { /* ignore */ }
    });
    child.on('exit', (code, signal) => {
      if (this.active && this.active.child === child) {
        const wasStopping = runtime.stopping || this._stopping;
        this.active = null;
        if (!wasStopping) {
          const message = `Node 点播源进程已退出（${signal || code}）`;
          this._setStatus({ state: 'error', stage: '运行', error: message, port: 0 });
        }
      }
    });
    return runtime;
  }

  async _stopRuntime(runtime, patchStatus = true) {
    if (!runtime) return;
    runtime.stopping = true;
    const child = runtime.child;
    if (child && child.exitCode === null && !child.signalCode) {
      const exited = new Promise((resolve) => child.once('exit', resolve));
      try { child.kill('SIGTERM'); } catch (e) { /* ignore */ }
      const done = await Promise.race([exited.then(() => true), sleep(2500).then(() => false)]);
      if (!done) {
        try { child.kill('SIGKILL'); } catch (e) { /* ignore */ }
        await Promise.race([exited, sleep(800)]);
      }
    }
    if (this.active === runtime) this.active = null;
    if (patchStatus && this.status.state !== 'error') {
      this._setStatus({ state: 'idle', stage: '', port: 0 });
    }
  }

  async stop() {
    this._stopping = true;
    const runtime = this.active;
    this.active = null;
    if (runtime) await this._stopRuntime(runtime, false);
    this.pendingRestart = false;
    this._setStatus({ state: 'idle', stage: '', error: '', port: 0 });
    this._stopping = false;
  }

  async _launch(item, { force = false } = {}) {
    await this._ensureScript(item, { force });
    this._setStatus({ state: 'starting', stage: '启动 Node 运行时', id: item.id, url: item.url, error: '', port: 0 });
    let port;
    try {
      port = await freePort();
    } catch (e) {
      throw new AppError('无法分配本地端口：' + e.message, 500);
    }
    const runtime = await this._startRuntime(item, port);
    this.active = runtime;
    const healthy = await this._waitHealthy(runtime.child, port, START_TIMEOUT_MS);
    if (!healthy) {
      await this._stopRuntime(runtime, false);
      const exited = runtime.child && runtime.child.exitCode !== null;
      const tail = this.getLogs(500).trim();
      throw new AppError(exited ? 'Node 点播源进程启动失败' + (tail ? '：' + tail : '') : 'Node 点播源启动超时', 500);
    }
    let config;
    try {
      config = await requestJson(`http://127.0.0.1:${port}/config`, { timeout: 15000, maxBytes: 8 * 1024 * 1024 });
    } catch (error) {
      await this._stopRuntime(runtime, false);
      throw new AppError('读取 Node 点播配置失败：' + error.message, 502);
    }
    const normalized = normalizeConfig(config, port);
    runtime.config = config;
    runtime.sites = normalized.sites;
    runtime.danmakuUrl = normalized.danmakuUrl;
    runtime.danmakuApi = normalized.danmakuApi;
    runtime.port = port;
    this._setStatus({ state: 'running', stage: '运行中', port, error: '', id: item.id, url: item.url });
    this.store.update(item.id, { lastUpdateAt: nowMs() });
    this.emit('active', { id: item.id, url: item.url, port, sites: clone(runtime.sites) });
    return runtime;
  }

  async activate(id) {
    const item = this.store.find(id);
    if (!item) throw new AppError('未找到该点播源', 404);
    await this.stop();
    this.store.setActive(id);
    this.pendingRestart = false;
    try {
      return await this._launch(item, { force: false });
    } catch (error) {
      const message = error.message || String(error);
      this._setStatus({ state: 'error', stage: '启动', error: message, port: 0, id: item.id, url: item.url });
      throw error instanceof AppError ? error : new AppError(message, 500);
    }
  }

  async addSource(rawUrl, { trust = false } = {}) {
    if (trust !== true) throw new AppError('请先勾选并确认信任该 Node 点播源（它将在本机执行 JavaScript 脚本）');
    const parsed = parseSourceUrl(rawUrl);
    const existing = this.store.find(parsed.id);
    if (existing) {
      this.store.update(existing.id, parsed.auth ? { auth: parsed.auth } : {});
    } else {
      this.store.add({
        id: parsed.id,
        url: parsed.url,
        name: new URL(parsed.url).host + new URL(parsed.url).pathname,
        addedAt: nowMs(),
        updatedAt: nowMs(),
        auth: parsed.auth || undefined,
      });
    }
    return { id: parsed.id };
  }

  async removeSource(id) {
    const item = this.store.find(id);
    if (!item) throw new AppError('未找到该点播源', 404);
    if (this.store.activeId === id || (this.active && this.active.id === id)) {
      await this.stop();
    }
    this.store.remove(id);
    if (this.active) {
      // removed a non-active source
      return;
    }
    this._setStatus({ state: 'idle', stage: '', error: '', port: 0, id: this.store.activeId || '', url: '' });
  }

  async update({ force = false } = {}) {
    if (!this.active) throw new AppError('Node 点播源未运行', 409);
    const item = this.store.find(this.active.id);
    if (!item) throw new AppError('未找到当前点播源', 404);
    this._setStatus({ state: 'updating', stage: '检查更新', port: this.active.port });
    const result = await this._ensureScript(item, { force: true });
    if (!result.updated) {
      this._setStatus({ state: 'running', stage: '已是最新', port: this.active.port });
      return { updated: false };
    }
    this._setStatus({ state: 'updating', stage: '重启运行时', port: this.active.port });
    await this._restartActive();
    return { updated: true };
  }

  async restart() {
    if (!this.active) throw new AppError('Node 点播源未运行', 409);
    this._setStatus({ state: 'starting', stage: '重启 Node 运行时', port: 0 });
    await this._restartActive();
    return true;
  }

  async _restartActive() {
    const id = this.store.activeId || (this.active && this.active.id);
    if (!id) throw new AppError('尚未选择点播源', 409);
    const item = this.store.find(id);
    if (!item) throw new AppError('未找到当前点播源', 404);
    const old = this.active;
    this.active = null;
    if (old) await this._stopRuntime(old, false);
    this.pendingRestart = false;
    try {
      return await this._launch(item, { force: false });
    } catch (error) {
      const message = error.message || String(error);
      this._setStatus({ state: 'error', stage: '启动', error: message, port: 0, id: item.id, url: item.url });
      throw error instanceof AppError ? error : new AppError(message, 500);
    }
  }

  async clearCache() {
    if (!this.active) throw new AppError('Node 点播源未运行', 409);
    const item = this.store.find(this.active.id);
    if (!item) throw new AppError('未找到当前点播源', 404);
    this._setStatus({ state: 'updating', stage: '清理源缓存', port: this.active.port });
    const old = this.active;
    this.active = null;
    await this._stopRuntime(old, false);
    const dataDir = path.join(this.sourceDir(item.id), 'data');
    try { fs.rmSync(dataDir, { recursive: true, force: true }); } catch (e) { /* ignore */ }
    ensureDir(dataDir);
    return this._launch(item, { force: false });
  }

  /** Restart after a deferred update once playback stops. */
  async applyPendingRestart() {
    if (!this.pendingRestart || !this.active) return false;
    this.pendingRestart = false;
    await this._restartActive();
    return true;
  }

  getSource(id) {
    return this.store.find(id);
  }

  async nodeGetText(urlPath, { timeout = 30000, maxBytes = 16 * 1024 * 1024 } = {}) {
    if (!this.active) throw new AppError('Node 点播源未运行', 503);
    const url = urlPath.startsWith('http') ? rewriteForPlayer(urlPath, this.active.port) : `http://127.0.0.1:${this.active.port}${urlPath.startsWith('/') ? urlPath : '/' + urlPath}`;
    let result;
    try {
      result = await fetchBuffer(url, { timeout, maxBytes });
    } catch (error) {
      throw new AppError('Node 点播源未响应：' + (error.message || error), 502);
    }
    if (!result.ok) {
      let message = '';
      try {
        const json = JSON.parse(result.text);
        message = json.message || json.msg || (json.error && json.error.message) || '';
      } catch (e) {
        message = truncate(result.text.replace(/\s+/g, ' ').trim(), 200);
      }
      throw new AppError(message || `Node 点播源返回 HTTP ${result.status}`, 502);
    }
    return result.text;
  }

  async nodeRequest(method, urlPath, body, { timeout = 30000, maxBytes = 16 * 1024 * 1024, signal = undefined } = {}) {
    if (!this.active) throw new AppError('Node 点播源未运行', 503);
    const base = `http://127.0.0.1:${this.active.port}`;
    const pathValue = urlPath.startsWith('http') ? rewriteForPlayer(urlPath, this.active.port) : base + (urlPath.startsWith('/') ? urlPath : '/' + urlPath);
    try {
      return await requestJson(pathValue, { method, body, timeout, maxBytes, signal });
    } catch (error) {
      if (error instanceof HttpRequestError) {
        const wrapped = new AppError(error.message || `Node 点播源返回 HTTP ${error.status}`, 502);
        wrapped.upstreamStatus = error.status;
        throw wrapped;
      }
      throw new AppError('Node 点播源未响应：' + (error.message || error), 502);
    }
  }

  async nodePostText(urlPath, body, { timeout = 30000, maxBytes = 16 * 1024 * 1024 } = {}) {
    if (!this.active) throw new AppError('Node 点播源未运行', 503);
    const url = `http://127.0.0.1:${this.active.port}${urlPath.startsWith('/') ? urlPath : '/' + urlPath}`;
    let result;
    try {
      result = await fetchBuffer(url, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json; charset=utf-8' },
        body: JSON.stringify(body == null ? {} : body),
        timeout,
        maxBytes,
      });
    } catch (error) {
      throw new AppError('Node 点播源未响应：' + (error.message || error), 502);
    }
    if (!result.ok) {
      let message = '';
      let json = null;
      try { json = JSON.parse(result.text); } catch (e) { json = null; }
      if (json) message = json.message || json.msg || '';
      if (!message) message = truncate(result.text.replace(/\s+/g, ' ').trim(), 200);
      const wrapped = new AppError(message || `Node 点播源返回 HTTP ${result.status}`, 502);
      wrapped.upstreamStatus = result.status;
      throw wrapped;
    }
    return result.text;
  }
}

module.exports = {
  SourceManager,
  parseSourceUrl,
  scriptUrl,
  parseExt,
  normalizeConfig,
  normalizeApiPath,
  normalizeDanmakuUrl,
  rewriteForClient,
  rewriteForPlayer,
  isLoopbackHost,
  siteKind,
  publicSource,
  fileMd5,
};

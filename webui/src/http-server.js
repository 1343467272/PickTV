'use strict';

const fs = require('fs');
const path = require('path');
const http = require('http');
const { AppError } = require('./util');
const { ASSET_PREFIX } = require('./stream-proxy');
const { TRANSCODE_PREFIX } = require('./transcode');

/** 由请求头推断客户端访问 WebUI 使用的外部地址（反向代理场景优先 X-Forwarded-*）。 */
function requestOrigin(req) {
  const headers = (req && req.headers) || {};
  const first = (value) => String(Array.isArray(value) ? value[0] : (value || '')).split(',')[0].trim();
  const proto = first(headers['x-forwarded-proto']) || (req && req.socket && req.socket.encrypted ? 'https' : 'http');
  const host = first(headers['x-forwarded-host']) || first(headers.host);
  if (!host) return '';
  try {
    const parsed = new URL(proto + '://' + host);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return '';
    return parsed.origin;
  } catch (e) {
    return '';
  }
}

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.mjs': 'application/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.ico': 'image/x-icon',
  '.woff2': 'font/woff2',
  '.txt': 'text/plain; charset=utf-8',
  '.map': 'application/json; charset=utf-8',
};

function sendJson(res, status, data) {
  const body = JSON.stringify(data === undefined ? null : data);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
  });
  res.end(body);
}

function sendText(res, status, text, contentType = 'text/plain; charset=utf-8') {
  res.writeHead(status, {
    'Content-Type': contentType,
    'Content-Length': Buffer.byteLength(text),
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
  });
  res.end(text);
}

function readBody(req, limit = 1024 * 1024) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > limit) {
        reject(new AppError('请求体过大', 413));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      const text = Buffer.concat(chunks).toString('utf8').trim();
      if (!text) {
        resolve({});
        return;
      }
      try {
        const value = JSON.parse(text);
        if (value === null || typeof value !== 'object' || Array.isArray(value)) {
          reject(new AppError('请求体需为 JSON 对象', 400));
          return;
        }
        resolve(value);
      } catch (e) {
        reject(new AppError('请求体 JSON 格式无效', 400));
      }
    });
    req.on('error', () => reject(new AppError('读取请求失败', 400)));
  });
}

function safeStaticPath(publicDir, pathname) {
  let decoded;
  try {
    decoded = decodeURIComponent(pathname);
  } catch (e) {
    return null;
  }
  if (decoded.includes('\0')) return null;
  const relative = decoded === '/' ? '/index.html' : decoded;
  const target = path.resolve(publicDir, '.' + relative);
  const root = path.resolve(publicDir);
  if (target !== root && !target.startsWith(root + path.sep)) return null;
  return target;
}

function createHttpServer(app, { publicDir, onWindowCountChange } = {}) {
  const root = path.resolve(publicDir || path.join(__dirname, '..', 'public'));
  const sseClients = new Set();
  const windowClients = new Set();

  const notifyWindowCount = () => {
    if (typeof onWindowCountChange !== 'function') return;
    try { onWindowCountChange(windowClients.size); } catch (e) { /* ignore */ }
  };

  const broadcast = (payload) => {
    if (!sseClients.size) return;
    const text = `data: ${JSON.stringify(payload)}\n\n`;
    for (const client of Array.from(sseClients)) {
      try {
        client.res.write(text);
      } catch (e) {
        sseClients.delete(client);
        try { client.res.end(); } catch (err) { /* ignore */ }
      }
    }
  };
  app.on('event', (event) => broadcast(event));

  const sseHeartbeat = setInterval(() => {
    for (const client of Array.from(sseClients).concat(Array.from(windowClients))) {
      try { client.res.write(': keepalive\n\n'); } catch (e) { /* ignore */ }
    }
  }, 20000);
  if (sseHeartbeat.unref) sseHeartbeat.unref();

  const openSse = (req, res) => {
    res.writeHead(200, {
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'no-cache, no-transform',
      Connection: 'keep-alive',
      'X-Accel-Buffering': 'no',
    });
    res.write('retry: 2000\n\n');
    const client = { res };
    sseClients.add(client);
    try {
      res.write(`data: ${JSON.stringify({ type: 'bootstrap', data: app.getBootstrap() })}\n\n`);
    } catch (e) { /* ignore */ }
    const cleanup = () => {
      sseClients.delete(client);
    };
    req.on('close', cleanup);
    res.on('close', cleanup);
    res.on('error', cleanup);
  };

  // 浏览器窗口连接跟踪：页面打开时建立 SSE，关闭标签页/窗口（或离开页面）时断开。
  // 仅用于 --exit-on-window-close；最小化不会关闭连接，因此不会触发后端退出。
  const openWindowSse = (req, res) => {
    res.writeHead(200, {
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'no-cache, no-transform',
      Connection: 'keep-alive',
      'X-Accel-Buffering': 'no',
    });
    res.write('retry: 1000\n\n');
    const client = { res };
    windowClients.add(client);
    notifyWindowCount();
    try {
      res.write(`data: ${JSON.stringify({ type: 'window', connected: windowClients.size })}\n\n`);
    } catch (e) { /* ignore */ }
    let cleaned = false;
    const cleanup = () => {
      if (cleaned) return;
      cleaned = true;
      windowClients.delete(client);
      notifyWindowCount();
    };
    req.on('close', cleanup);
    req.on('aborted', cleanup);
    res.on('close', cleanup);
    res.on('error', cleanup);
  };

  const proxyToNode = (req, res) => {
    const port = app.sourceManager.getActivePort();
    if (!port) {
      sendText(res, 503, 'Node 点播源未运行');
      return;
    }
    const headers = Object.assign({}, req.headers);
    headers.host = `127.0.0.1:${port}`;
    delete headers['accept-encoding'];
    const upstream = http.request({
      host: '127.0.0.1',
      port,
      method: req.method,
      path: req.url,
      headers,
    }, (upstreamRes) => {
      const outHeaders = {};
      for (const key of ['content-type', 'content-length', 'content-range', 'accept-ranges', 'cache-control', 'content-disposition', 'set-cookie', 'location', 'last-modified', 'etag']) {
        if (upstreamRes.headers[key] !== undefined) outHeaders[key] = upstreamRes.headers[key];
      }
      outHeaders['X-Content-Type-Options'] = 'nosniff';
      res.writeHead(upstreamRes.statusCode || 502, outHeaders);
      upstreamRes.pipe(res);
    });
    upstream.on('error', () => {
      if (!res.headersSent) sendText(res, 502, '点播源代理请求失败');
      else {
        try { res.end(); } catch (e) { /* ignore */ }
      }
    });
    req.on('aborted', () => upstream.destroy());
    req.pipe(upstream);
  };

  const isNodeProxyPath = (pathname) => {
    return pathname === '/website' || pathname.startsWith('/website/')
      || pathname === '/imageProxy' || pathname.startsWith('/imageProxy/')
      || pathname === '/danmusearch' || pathname.startsWith('/danmusearch/')
      || pathname.startsWith('/danmu/') || pathname === '/danmuput'
      || pathname.startsWith('/spider/');
  };

  const handler = async (req, res) => {
    let url;
    try {
      url = new URL(req.url, 'http://localhost');
    } catch (e) {
      sendJson(res, 400, { error: '请求地址无效' });
      return;
    }
    const pathname = url.pathname;
    const method = req.method || 'GET';
    res.setHeader('X-Content-Type-Options', 'nosniff');
    if (method === 'OPTIONS') {
      res.writeHead(204);
      res.end();
      return;
    }

    try {
      // ---- Node source reverse proxy (config center website, image proxy, spider streams) ----
      if (isNodeProxyPath(pathname)) {
        proxyToNode(req, res);
        return;
      }

      // ---- SSE ----
      if (pathname === '/api/window' && method === 'GET') {
        openWindowSse(req, res);
        return;
      }
      if (pathname === '/api/events' && method === 'GET') {
        openSse(req, res);
        return;
      }

      // ---- API ----
      if (pathname.startsWith('/api/')) {
        await handleApi(app, req, res, method, pathname, url);
        return;
      }

      // ---- static ----
      if (method !== 'GET' && method !== 'HEAD') {
        sendText(res, 405, 'Method Not Allowed');
        return;
      }
      const file = safeStaticPath(root, pathname);
      if (!file || !fs.existsSync(file) || !fs.statSync(file).isFile()) {
        sendText(res, 404, 'Not Found');
        return;
      }
      const ext = path.extname(file).toLowerCase();
      const data = fs.readFileSync(file);
      const headers = {
        'Content-Type': MIME[ext] || 'application/octet-stream',
        'Content-Length': data.length,
        'Cache-Control': ext === '.html' ? 'no-cache' : 'no-cache',
        'X-Content-Type-Options': 'nosniff',
      };
      res.writeHead(200, headers);
      if (method === 'HEAD') res.end();
      else res.end(data);
    } catch (error) {
      if (res.headersSent) {
        try { res.end(); } catch (e) { /* ignore */ }
        return;
      }
      const status = error instanceof AppError && Number.isInteger(error.status) ? error.status : 500;
      if (status >= 500 && !(error instanceof AppError)) {
        // eslint-disable-next-line no-console
        console.error('[server] unhandled error:', error && error.stack ? error.stack : error);
      }
      sendJson(res, status, { error: (error && error.message) || '服务器内部错误', status });
    }
  };

  const server = http.createServer((req, res) => {
    handler(req, res).catch((error) => {
      if (!res.headersSent) sendJson(res, 500, { error: (error && error.message) || '服务器内部错误', status: 500 });
      else try { res.end(); } catch (e) { /* ignore */ }
    });
  });
  server.keepAliveTimeout = 65000;
  server.on('close', () => {
    clearInterval(sseHeartbeat);
    for (const client of Array.from(sseClients)) {
      try { client.res.end(); } catch (e) { /* ignore */ }
    }
    sseClients.clear();
  });
  return server;
}

async function handleApi(app, req, res, method, pathname, url) {
  // ---------- signed browser media stream (no JSON body) ----------
  if (pathname.startsWith('/api/stream/') && (method === 'GET' || method === 'HEAD')) {
    if (!app.streamProxy) {
      sendJson(res, 404, { error: '当前播放模式不使用媒体流代理', status: 404 });
      return;
    }
    await app.streamProxy.serve(req, res, pathname);
    return;
  }

  // ---------- on-demand server transcode (virtual HLS playlist + prefetched segments) ----------
  if (pathname.startsWith(TRANSCODE_PREFIX) && (method === 'GET' || method === 'HEAD')) {
    if (!app.transcode) {
      sendJson(res, 404, { error: '当前播放模式不使用服务端转码', status: 404 });
      return;
    }
    await app.serveTranscode(req, res, pathname);
    return;
  }

  // ---------- signed session asset (browser mode danmaku ASS for external mpv) ----------
  if (pathname.startsWith(ASSET_PREFIX) && (method === 'GET' || method === 'HEAD')) {
    if (!app.streamProxy) {
      sendJson(res, 404, { error: '当前播放模式不使用媒体流代理', status: 404 });
      return;
    }
    await app.serveDanmakuAsset(req, res, pathname);
    return;
  }

  // ---------- state / system ----------
  if (pathname === '/api/health' && method === 'GET') {
    sendJson(res, 200, { ok: true, app: 'picktv-webui', version: app.version });
    return;
  }
  if (pathname === '/api/state' && method === 'GET') {
    sendJson(res, 200, app.getBootstrap());
    return;
  }
  if (pathname === '/api/state' && method === 'PUT') {
    const body = await readBody(req);
    sendJson(res, 200, app.updateSettings(body));
    return;
  }

  // ---------- sources ----------
  if (pathname === '/api/sources' && method === 'GET') {
    sendJson(res, 200, app.getSources());
    return;
  }
  if (pathname === '/api/sources' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.addSource(body.url, body.trust === true));
    return;
  }
  if (pathname === '/api/sources/activate' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.activateSource(String(body.id || '')));
    return;
  }
  if (pathname === '/api/sources/remove' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.removeSource(String(body.id || '')));
    return;
  }
  if (pathname === '/api/source/update' && method === 'POST') {
    sendJson(res, 200, await app.updateSource());
    return;
  }
  if (pathname === '/api/source/restart' && method === 'POST') {
    sendJson(res, 200, await app.restartSource());
    return;
  }
  if (pathname === '/api/source/clear-cache' && method === 'POST') {
    sendJson(res, 200, await app.clearSourceCache());
    return;
  }
  if (pathname === '/api/source/logs' && method === 'GET') {
    sendJson(res, 200, app.getSourceLogs());
    return;
  }

  // ---------- vod / live ----------
  if (pathname === '/api/sites' && method === 'GET') {
    sendJson(res, 200, { sites: app.getSites(url.searchParams.get('kind') || '') });
    return;
  }
  if (pathname === '/api/home' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.home(body.siteKey, { filter: body.filter !== false }));
    return;
  }
  if (pathname === '/api/category' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.category(body));
    return;
  }
  if (pathname === '/api/detail' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.detail(body));
    return;
  }
  if (pathname === '/api/search' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.search(body));
    return;
  }
  if (pathname === '/api/search/stream' && method === 'POST') {
    const body = await readBody(req);
    if (!String((body && body.key) || '').trim()) throw new AppError('请输入搜索关键词');
    res.writeHead(200, {
      'Content-Type': 'application/x-ndjson; charset=utf-8',
      'Cache-Control': 'no-cache, no-transform',
      Connection: 'keep-alive',
      'X-Accel-Buffering': 'no',
    });
    if (typeof res.flushHeaders === 'function') res.flushHeaders();
    const startedAt = Date.now();
    const controller = new AbortController();
    let clientClosed = false;
    const onClose = () => {
      if (res.writableEnded) return;
      clientClosed = true;
      controller.abort();
    };
    res.on('close', onClose);
    const send = (payload) => {
      if (clientClosed || res.writableEnded) return;
      try { res.write(JSON.stringify(payload) + '\n'); } catch (e) { clientClosed = true; }
    };
    let meta = { completed: 0, total: 0 };
    try {
      const data = await app.search(body, {
        signal: controller.signal,
        onStart: (info) => {
          meta = { completed: 0, total: info && info.total ? info.total : 0 };
          send({ type: 'start', keyword: String(body.key || '').trim(), quick: !!body.quick, total: meta.total });
        },
        onResult: (result, info) => {
          meta = { completed: info.completed, total: info.total };
          send({ type: 'site', result, completed: info.completed, total: info.total });
        },
      });
      const results = Array.isArray(data && data.results) ? data.results : [];
      const hitSites = results.filter((item) => item && item.list && item.list.length).length;
      const hits = results.reduce((sum, item) => sum + ((item && item.list) ? item.list.length : 0), 0);
      send({
        type: 'done',
        keyword: data.keyword,
        quick: data.quick,
        totalSites: meta.total,
        completed: results.length,
        hitSites,
        hits,
        elapsedMs: Date.now() - startedAt,
      });
    } catch (error) {
      send({ type: 'error', message: (error && error.message) || '搜索失败' });
    } finally {
      res.off('close', onClose);
      if (!res.writableEnded) {
        try { res.end(); } catch (e) { /* ignore */ }
      }
    }
    return;
  }

  // ---------- playback ----------
  if (pathname === '/api/play' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.play(body));
    return;
  }
  if (pathname === '/api/open' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.openUrl(body));
    return;
  }
  if (pathname === '/api/player/state' && method === 'GET') {
    sendJson(res, 200, app.getPlayerState());
    return;
  }
  if (pathname === '/api/player/action' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.control(String(body.action || ''), body));
    return;
  }
  if (pathname === '/api/player/sub' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.addSubtitle(body));
    return;
  }
  if (pathname === '/api/player/report' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, app.reportPlayer(body));
    return;
  }
  if (pathname === '/api/player/external' && method === 'POST') {
    const body = await readBody(req);
    const fallbackOrigin = requestOrigin(req);
    sendJson(res, 200, await app.externalPlayerHandoff(Object.assign({}, body, {
      origin: body.origin || fallbackOrigin,
      fallbackOrigin,
    })));
    return;
  }
  if (pathname === '/api/player/external/end' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.endExternalPlayback(body));
    return;
  }
  const simplePlayer = {
    '/api/player/pause': 'pause',
    '/api/player/resume': 'resume',
    '/api/player/toggle': 'toggle',
    '/api/player/stop': 'stop',
    '/api/player/next': 'next',
    '/api/player/prev': 'prev',
    '/api/player/seek': 'seek',
    '/api/player/seek-by': 'seekBy',
    '/api/player/volume': 'volume',
    '/api/player/mute': 'mute',
    '/api/player/speed': 'speed',
    '/api/player/fullscreen': 'fullscreen',
    '/api/player/track': 'track',
  };
  if (simplePlayer[pathname] && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.control(simplePlayer[pathname], body));
    return;
  }

  // ---------- danmaku ----------
  if (pathname === '/api/danmaku/search' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.danmakuSearch(body.keyword));
    return;
  }
  if (pathname === '/api/danmaku/episodes' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, { episodes: await app.danmakuEpisodes(body) });
    return;
  }
  if (pathname === '/api/danmaku/manual' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.danmakuManual(body));
    return;
  }
  if (pathname === '/api/danmaku/auto' && method === 'POST') {
    sendJson(res, 200, await app.danmakuAuto());
    return;
  }
  if (pathname === '/api/danmaku/enable' && method === 'POST') {
    sendJson(res, 200, await app.danmakuEnable());
    return;
  }
  if (pathname === '/api/danmaku/disable' && method === 'POST') {
    sendJson(res, 200, await app.danmakuDisable());
    return;
  }
  if (pathname === '/api/danmaku/comments' && method === 'GET') {
    sendJson(res, 200, app.getActiveDanmaku());
    return;
  }

  // ---------- history / keeps ----------
  if (pathname === '/api/history' && method === 'GET') {
    sendJson(res, 200, app.getHistory());
    return;
  }
  if (pathname === '/api/history/remove' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, app.removeHistory(body.id));
    return;
  }
  if (pathname === '/api/history/clear' && method === 'POST') {
    sendJson(res, 200, app.clearHistory());
    return;
  }
  if (pathname === '/api/sync' && method === 'GET') {
    sendJson(res, 200, app.getSyncState());
    return;
  }
  if (pathname === '/api/sync' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.syncHistory(body));
    return;
  }
  if (pathname === '/api/sync/auto-pull' && method === 'POST') {
    sendJson(res, 200, await app.autoPullHistory());
    return;
  }
  if (pathname === '/api/keeps' && method === 'GET') {
    sendJson(res, 200, app.getKeeps());
    return;
  }
  if (pathname === '/api/keeps/toggle' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, app.toggleKeep(body));
    return;
  }
  if (pathname === '/api/keeps/remove' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, app.removeKeep(body.id));
    return;
  }

  // ---------- settings ----------
  if (pathname === '/api/settings' && method === 'GET') {
    sendJson(res, 200, { settings: app.getPublicSettings(), mpv: app.mpvInfo });
    return;
  }
  if (pathname === '/api/settings' && method === 'PUT') {
    const body = await readBody(req);
    sendJson(res, 200, app.updateSettings(body));
    return;
  }

  // ---------- TV 模式 / 手机遥控器 ----------
  if (pathname === '/api/tv/state' && method === 'GET') {
    sendJson(res, 200, app.getTvState());
    return;
  }
  if (pathname === '/api/tv/key' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.tvKey(String(body.key || ''), body.source));
    return;
  }
  if (pathname === '/api/tv/search' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.tvSearch(body.keyword));
    return;
  }
  if (pathname === '/api/tv/report' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, app.tvReport(body));
    return;
  }
  if (pathname === '/api/tv/lan' && method === 'GET') {
    const os = require('os');
    const addresses = [];
    for (const list of Object.values(os.networkInterfaces())) {
      for (const item of list || []) {
        if (item && item.family === 'IPv4' && !item.internal && item.address) addresses.push(item.address);
      }
    }
    // 优先真实局域网段（192.168.x / 10.x / 172.16-31.x），把虚拟网卡（如 198.18.x、Docker 网段）排到后面。
    const score = (ip) => {
      const parts = ip.split('.').map(Number);
      if (parts[0] === 192 && parts[1] === 168) return 0;
      if (parts[0] === 10) return 1;
      if (parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31) return 2;
      return 3;
    };
    addresses.sort((a, b) => score(a) - score(b));
    const port = Number(url.searchParams.get('port')) || 8095;
    sendJson(res, 200, {
      addresses,
      port,
      remoteUrl: addresses.length ? `http://${addresses[0]}:${port}/remote.html` : '',
      tvUrl: addresses.length ? `http://${addresses[0]}:${port}/tv.html` : '',
      defaultMode: !!(app.getPublicSettings().tv && app.getPublicSettings().tv.defaultMode),
    });
    return;
  }

  // ---------- watch party ----------
  if (pathname === '/api/party' && method === 'GET') {
    sendJson(res, 200, app.party.getState());
    return;
  }
  if (pathname === '/api/party/create' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.partyCreate(body));
    return;
  }
  if (pathname === '/api/party/join' && method === 'POST') {
    const body = await readBody(req);
    sendJson(res, 200, await app.partyJoin(body));
    return;
  }
  if (pathname === '/api/party/leave' && method === 'POST') {
    sendJson(res, 200, await app.partyLeave());
    return;
  }
  if (pathname === '/api/party/close' && method === 'POST') {
    sendJson(res, 200, await app.partyClose());
    return;
  }
  if (pathname === '/api/party/chat' && method === 'POST') {
    const body = await readBody(req);
    const message = await app.party.chat(body.text);
    sendJson(res, 200, { message });
    return;
  }
  if (pathname === '/api/party/request-control' && method === 'POST') {
    await app.party.requestControl();
    sendJson(res, 200, app.party.getState());
    return;
  }
  if (pathname === '/api/party/transfer-control' && method === 'POST') {
    const body = await readBody(req);
    await app.party.transferControl(String(body.participantId || ''));
    sendJson(res, 200, app.party.getState());
    return;
  }
  if (pathname === '/api/party/control' && method === 'POST') {
    const body = await readBody(req);
    await app.party.setControl(String(body.participantId || ''), body.granted !== false);
    sendJson(res, 200, app.party.getState());
    return;
  }
  if (pathname === '/api/party/kick' && method === 'POST') {
    const body = await readBody(req);
    await app.party.kick(String(body.participantId || ''));
    sendJson(res, 200, app.party.getState());
    return;
  }

  sendJson(res, 404, { error: '接口不存在', status: 404 });
}

module.exports = { createHttpServer, sendJson, sendText, readBody };

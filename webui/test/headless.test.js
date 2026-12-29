'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const { App } = require('../src/app');
const { createHttpServer } = require('../src/http-server');
const { StreamProxy, classifyMedia, parseRangeHeader } = require('../src/stream-proxy');
const { xmlToAss } = require('../src/danmaku');
const {
  makeTempDir, startManifestServer, writeSourceFixtureConfig, waitFor,
} = require('./helpers');

const MP4_BYTES = Buffer.from('0123456789abcdefghijklmnopqrstuvwxyz');
const HLS_VARIANT = [
  '#EXTM3U',
  '#EXT-X-VERSION:3',
  '#EXT-X-TARGETDURATION:1',
  '#EXT-X-MEDIA-SEQUENCE:0',
  '#EXT-X-KEY:METHOD=AES-128,URI="/key.bin"',
  '#EXTINF:1.0,',
  'seg0.ts',
  '#EXT-X-ENDLIST',
  '',
].join('\n');

function startMediaServer() {
  const hits = [];
  const server = http.createServer((req, res) => {
    const u = new URL(req.url, 'http://localhost');
    hits.push({ path: u.pathname, headers: req.headers, method: req.method });
    if (u.pathname === '/hls/master.m3u8') {
      const body = '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000\nvariant/playlist.m3u8\n';
      res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl', 'Content-Length': Buffer.byteLength(body) });
      res.end(body);
      return;
    }
    if (u.pathname === '/hls/variant/playlist.m3u8') {
      res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl', 'Content-Length': Buffer.byteLength(HLS_VARIANT) });
      res.end(HLS_VARIANT);
      return;
    }
    if (u.pathname === '/hls/variant/seg0.ts') {
      const body = Buffer.from('SEGMENT-DATA');
      res.writeHead(200, { 'Content-Type': 'video/mp2t', 'Content-Length': body.length });
      res.end(body);
      return;
    }
    if (u.pathname === '/key.bin') {
      const body = Buffer.from('0123456789abcdef');
      res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Length': body.length });
      res.end(body);
      return;
    }
    if (u.pathname === '/video.mp4') {
      const range = req.headers.range;
      if (range) {
        const match = /bytes=(\d+)-(\d+)/.exec(range);
        if (match) {
          const start = Number(match[1]);
          const end = Math.min(Number(match[2]), MP4_BYTES.length - 1);
          res.writeHead(206, {
            'Content-Type': 'video/mp4', 'Accept-Ranges': 'bytes',
            'Content-Range': `bytes ${start}-${end}/${MP4_BYTES.length}`,
            'Content-Length': end - start + 1,
          });
          res.end(MP4_BYTES.subarray(start, end + 1));
          return;
        }
      }
      res.writeHead(200, { 'Content-Type': 'video/mp4', 'Content-Length': MP4_BYTES.length, 'Accept-Ranges': 'bytes' });
      res.end(MP4_BYTES);
      return;
    }
    res.writeHead(404, { 'Content-Type': 'text/plain' });
    res.end('not found');
  });
  return new Promise((resolve, reject) => {
    server.on('error', reject);
    server.listen(0, '0.0.0.0', () => {
      const port = server.address().port;
      resolve({
        server,
        port,
        hits,
        base: `http://127.0.0.2:${port}`,
        close: () => new Promise((done) => { try { server.close(() => done()); } catch (e) { done(); } setTimeout(done, 300).unref(); }),
      });
    });
  });
}

async function setupBrowser(t, { withHttp = true } = {}) {
  const media = await startMediaServer();
  const manifest = await startManifestServer();
  const dataDir = makeTempDir();
  const app = new App({
    dataDir,
    playbackMode: 'browser',
    danmakuHttp: { async call() { throw new Error('测试环境禁止访问外网弹幕源'); } },
  });
  app.updateSettings({
    danmaku: { apiServers: 'http://127.0.0.1:1/api', fallbackServers: 'http://127.0.0.1:1/fb', autoSearchAssociate: false },
  });
  await app.addSource(manifest.url, true);
  writeSourceFixtureConfig(dataDir, { mediaUrl: `${media.base}/hls/master.m3u8` });
  let base = '';
  let server = null;
  if (withHttp) {
    server = createHttpServer(app, { publicDir: path.join(__dirname, '..', 'public') });
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${server.address().port}`;
  }
  t.after(async () => {
    try { await app.stop(); } catch (e) { /* ignore */ }
    await manifest.close();
    await media.close();
    if (server) {
      await new Promise((resolve) => {
        try { if (server.closeAllConnections) server.closeAllConnections(); } catch (e) { /* ignore */ }
        try { server.close(resolve); } catch (e) { resolve(); }
      });
    }
  });
  return { app, media, manifest, dataDir, base, server };
}

const V1_MEDIA = {
  siteKey: 'nodejs_mock', vodId: 'v1', vodName: '测试影片一', flag: '线路一',
  episodeName: '第1集', episodeIndex: 0, kind: 'vod',
};

test('StreamProxy: URL classification, range parsing and signed access', () => {
  assert.equal(classifyMedia('https://example.com/a/master.m3u8'), 'hls');
  assert.equal(classifyMedia('https://example.com/live.flv', 'video/x-flv'), 'flv');
  assert.equal(classifyMedia('/tmp/movie.mp4'), 'file');
  assert.equal(classifyMedia('https://example.com/movie.mpd'), 'dash');
  assert.equal(classifyMedia('https://xfyvideo.online/m.php?data=abc&xfy.m3u8'), 'hls');
  assert.deepEqual(parseRangeHeader('bytes=0-4', 10), { start: 0, end: 4 });
  assert.deepEqual(parseRangeHeader('bytes=5-', 10), { start: 5, end: 9 });
  assert.deepEqual(parseRangeHeader('bytes=-3', 10), { start: 7, end: 9 });
  assert.deepEqual(parseRangeHeader('bytes=20-30', 10), { invalid: true });

  const proxy = new StreamProxy({ secret: 'test-secret' });
  const opened = proxy.openSession('tok', { url: 'https://example.com/a.m3u8', headers: { Referer: 'https://ref/', Host: 'bad.example', Range: 'bytes=0-1' } });
  assert.equal(opened.type, 'hls');
  assert.match(opened.url, /^\/api\/stream\/tok\//);
  const parts = opened.url.split('/');
  const target = Buffer.from(parts[5], 'base64url').toString('utf8');
  assert.equal(proxy.verify('tok', parts[4], target), true);
  assert.equal(proxy.verify('tok', 'x'.repeat(24), target), false);
  assert.equal(proxy.sessions.get('tok').headers.Referer, 'https://ref/');
  assert.equal(proxy.sessions.get('tok').headers.host, undefined);
  assert.equal(proxy.sessions.get('tok').headers.range, undefined);
  proxy.closeSession('tok');
  assert.equal(proxy.hasSession('tok'), false);

  const xml = '<i><d p="1.0,1,25,16777215,1700000000,0,0,1">滚动</d><d p="2.0,5,25,16711680,1700000000,0,0,2">顶部</d><d p="3.0,4,25,255,1700000000,0,0,3">底部</d><d p="4.0,6,25,16777215,1700000000,0,0,4">逆向</d></i>';
  const result = xmlToAss(xml);
  assert.equal(result.count, 4);
  assert.equal(result.width, 1920);
  assert.equal(result.height, 1080);
  assert.deepEqual(result.items.map((item) => item.mode).sort(), ['bottom', 'reverse', 'scroll', 'top']);
  for (const item of result.items) {
    assert.equal(typeof item.t, 'number');
    assert.ok(item.d > 0);
    assert.ok(item.width > 0);
    assert.ok(item.fontSize >= 16);
    assert.ok(item.text.length > 0);
  }
});

test('browser playback mode: HLS/MP4 stream proxy, headers, range, danmaku layout, report API', { timeout: 60000 }, async (t) => {
  const { app, media, dataDir, base } = await setupBrowser(t);

  const state = await app.play(V1_MEDIA);
  assert.equal(state.headless, true);
  assert.equal(state.proxied, true);
  assert.equal(state.streamType, 'hls');
  assert.match(state.url, /^\/api\/stream\//);
  assert.equal(state.originUrl, `${media.base}/hls/master.m3u8`);
  assert.ok(state.playToken);
  assert.equal(Object.prototype.hasOwnProperty.call(state, 'headers'), false);
  assert.equal(state.url.includes('ref.example'), false);

  // HLS master playlist is rewritten to signed proxy URLs.
  let res = await fetch(base + state.url);
  assert.equal(res.status, 200);
  assert.match(res.headers.get('content-type'), /mpegurl/);
  let master = await res.text();
  const variantLine = master.split('\n').find((line) => line && !line.startsWith('#'));
  assert.match(variantLine, /^\/api\/stream\//);
  assert.equal(master.includes(media.base), false);
  res = await fetch(base + variantLine);
  assert.equal(res.status, 200);
  let variant = await res.text();
  assert.match(variant, /#EXT-X-KEY:METHOD=AES-128,URI="\/api\/stream\//);
  assert.equal(variant.includes(media.base), false);
  const keyLine = /URI="([^"]+)"/.exec(variant)[1];
  const segLine = variant.split('\n').find((line) => line && !line.startsWith('#'));
  res = await fetch(base + keyLine);
  assert.equal(res.status, 200);
  assert.equal(await res.text(), '0123456789abcdef');
  res = await fetch(base + segLine);
  assert.equal(res.status, 200);
  assert.equal(await res.text(), 'SEGMENT-DATA');
  const upstream = media.hits.find((hit) => hit.path === '/hls/variant/seg0.ts');
  assert.equal(upstream.headers.referer, 'https://ref.example/');
  assert.equal(upstream.headers['user-agent'], 'FixtureUA/1.0');
  assert.equal(upstream.headers['accept-encoding'], 'identity');

  // Danmaku layout is exposed to the browser and no ASS file is generated in headless mode.
  const dmState = await waitFor(() => app.getState().player.danmaku.status === 'loaded' && app.getState().player.danmaku, { label: 'danmaku loaded' });
  assert.equal(dmState.count, 5);
  assert.ok(dmState.contentId > 0);
  res = await fetch(base + '/api/danmaku/comments');
  assert.equal(res.status, 200);
  const layout = await res.json();
  assert.equal(layout.id, dmState.contentId);
  assert.equal(layout.state.status, 'loaded');
  assert.equal(layout.items.length, 5);
  assert.deepEqual([...new Set(layout.items.map((item) => item.mode))].sort(), ['bottom', 'reverse', 'scroll', 'top']);
  assert.equal(fs.existsSync(path.join(dataDir, 'danmaku')), false);

  // Browser telemetry is accepted, but reports from another play session are ignored.
  res = await fetch(base + '/api/player/report', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      playToken: state.playToken, reportSeq: 1, positionMs: 5000, durationMs: 22000,
      paused: false, status: 'playing', video: { width: 1280, height: 720 },
    }),
  });
  assert.equal(res.status, 200);
  let reported = await res.json();
  assert.ok(reported.positionMs >= 5000 && reported.positionMs < 5100);
  assert.equal(reported.video.width, 1280);
  res = await fetch(base + '/api/player/report', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ playToken: 'stale-token', reportSeq: 2, positionMs: 9999, status: 'playing' }),
  });
  reported = await res.json();
  assert.ok(reported.positionMs >= 5000 && reported.positionMs < 5200);

  // Server-side control writes an increasing command seq for the browser.
  const paused = await app.control('pause');
  assert.equal(paused.command.type, 'pause');
  assert.equal(paused.command.seq, paused.revision);
  const seek = await app.control('seek', { positionMs: 7000 });
  assert.deepEqual(seek.command, { seq: seek.revision, type: 'seek', positionMs: 7000 });
  const speed = await app.control('speed', { speed: 1.5 });
  assert.equal(speed.command.type, 'speed');
  assert.equal(speed.command.speed, 1.5);

  // Direct MP4 stream with Range and header forwarding.
  const mp4 = await app.openUrl({ url: `${media.base}/video.mp4`, title: 'range test' });
  assert.equal(mp4.streamType, 'file');
  res = await fetch(base + mp4.url, { headers: { Range: 'bytes=2-5' } });
  assert.equal(res.status, 206);
  assert.equal(res.headers.get('content-range'), `bytes 2-5/${MP4_BYTES.length}`);
  assert.equal(await res.text(), '2345');

  // Tampered signatures are rejected; stopping invalidates the session URL.
  const parts = mp4.url.split('/');
  const badUrl = parts.slice(0, 4).concat(['A'.repeat(24)], parts.slice(5)).join('/');
  res = await fetch(base + badUrl);
  assert.equal(res.status, 403);
  await app.stopPlayback();
  res = await fetch(base + mp4.url);
  assert.equal(res.status, 410);
});

test('browser playback mode: report-driven ended event auto plays the next episode', { timeout: 60000 }, async (t) => {
  const { app, media } = await setupBrowser(t, { withHttp: false });
  const state = await app.play(V1_MEDIA);
  const firstToken = state.playToken;
  app.reportPlayer({
    playToken: firstToken, reportSeq: 1, positionMs: 21000, durationMs: 22000,
    paused: false, status: 'playing',
  });
  assert.ok(Math.abs(app.getState().player.positionMs - 21000) <= 5);
  app.reportPlayer({ playToken: firstToken, reportSeq: 2, positionMs: 22000, durationMs: 22000, paused: true, status: 'ended' });
  const next = await waitFor(() => {
    const player = app.getState().player;
    return player.playToken && player.playToken !== firstToken && player.media && player.media.episodeIndex === 1 ? player : null;
  }, { timeout: 15000, label: 'auto next episode' });
  assert.equal(next.media.episodeName, '第2集');
  assert.equal(next.status, 'playing');
  assert.equal(next.playToken === firstToken, false);
  const second = await app.getPlayerState();
  assert.equal(second.danmaku.status === 'loaded' || second.danmaku.status === 'loading' || second.danmaku.status === 'idle', true);
  // 停止播放后旧播放 token 的流地址失效。
  await app.stopPlayback();
  assert.equal(app.getState().player.status, 'idle');
  assert.equal(media.hits.length, 0);
});

test('browser playback mode: local files are limited to PICKTV_WEBUI_MEDIA_DIRS', { timeout: 30000 }, async (t) => {
  const previous = process.env.PICKTV_WEBUI_MEDIA_DIRS;
  const allowedDir = makeTempDir('picktv-media-');
  const outsideDir = makeTempDir('picktv-outside-');
  const allowedFile = path.join(allowedDir, 'clip.mp4');
  const outsideFile = path.join(outsideDir, 'secret.mp4');
  fs.writeFileSync(allowedFile, MP4_BYTES);
  fs.writeFileSync(outsideFile, MP4_BYTES);
  process.env.PICKTV_WEBUI_MEDIA_DIRS = allowedDir;
  const dataDir = makeTempDir();
  const app = new App({ dataDir, playbackMode: 'browser', danmakuHttp: { async call() { throw new Error('offline'); } } });
  t.after(async () => {
    try { await app.stop(); } catch (e) { /* ignore */ }
    if (previous === undefined) delete process.env.PICKTV_WEBUI_MEDIA_DIRS;
    else process.env.PICKTV_WEBUI_MEDIA_DIRS = previous;
  });
  await assert.rejects(() => app.openUrl({ url: outsideFile }), /PICKTV_WEBUI_MEDIA_DIRS/);
  const state = await app.openUrl({ url: allowedFile, title: 'allowed clip' });
  assert.equal(state.headless, true);
  assert.equal(state.streamType, 'file');
  assert.equal(state.originUrl, allowedFile);
  assert.match(state.url, /^\/api\/stream\//);
});

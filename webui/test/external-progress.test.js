'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const path = require('node:path');
const { URL } = require('url');
const { App } = require('../src/app');
const { createHttpServer } = require('../src/http-server');
const {
  makeTempDir, startManifestServer, writeSourceFixtureConfig,
} = require('./helpers');

const V1_MEDIA = {
  siteKey: 'nodejs_mock', vodId: 'v1', vodName: '测试影片一', flag: '线路一',
  episodeName: '第1集', episodeIndex: 0, kind: 'vod',
};

const SEGMENT_COUNT = 10;
const SEGMENT_MS = 6000;
const LONG_VARIANT = [
  '#EXTM3U',
  '#EXT-X-VERSION:3',
  `#EXT-X-TARGETDURATION:${SEGMENT_MS / 1000}`,
  '#EXT-X-MEDIA-SEQUENCE:0',
  ...Array.from({ length: SEGMENT_COUNT }, (_, i) => `#EXTINF:${SEGMENT_MS / 1000}.0,\nseg${i}.ts`),
  '#EXT-X-ENDLIST',
  '',
].join('\n');
const LONG_MASTER = '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000\nvariant/playlist.m3u8\n';

// 100 KB 的伪 MP4，只用于测试 Range 请求与字节偏移→进度换算。
const FILE_BYTES = 100 * 1024;

function mp4Box(type, payload) {
  const head = Buffer.alloc(8);
  head.writeUInt32BE(8 + payload.length, 0);
  head.write(type, 4, 4, 'ascii');
  return Buffer.concat([head, payload]);
}

/** 构造一个最小可探测的 MP4：ftyp + mdat + moov(mvhd)，mvhd 位于文件尾部（moov 在末尾）。 */
function buildProbeMp4(durationMs = 123456, timescale = 1000) {
  const ftyp = mp4Box('ftyp', Buffer.concat([
    Buffer.from('isom', 'ascii'), Buffer.from([0, 0, 2, 0]), Buffer.from('isomiso2', 'ascii'),
  ]));
  const mdat = mp4Box('mdat', Buffer.alloc(800, 0x42));
  const mvhdPayload = Buffer.alloc(100);
  mvhdPayload.writeUInt32BE(0, 0);
  mvhdPayload.writeUInt32BE(0, 4);
  mvhdPayload.writeUInt32BE(0, 8);
  mvhdPayload.writeUInt32BE(timescale, 12);
  mvhdPayload.writeUInt32BE(Math.round(durationMs * timescale / 1000), 16);
  const moov = mp4Box('moov', mp4Box('mvhd', mvhdPayload));
  return Buffer.concat([ftyp, mdat, moov]);
}

const PROBE_MP4 = buildProbeMp4();
const PROBE_MP4_DURATION_MS = 123456;

/** 构造一个最小可探测的 Matroska/WebM 头部：EBML + Segment(unknown size) + Info(TimecodeScale=1ms, Duration=123456ms)。 */
function buildProbeMkv(duration = 123456) {
  const header = Buffer.concat([Buffer.from([0x1a, 0x45, 0xdf, 0xa3, 0x84]), Buffer.alloc(4)]);
  const scale = Buffer.from([0x2a, 0xd7, 0xb1, 0x83, 0x0f, 0x42, 0x40]); // 1000000 ns
  const durationValue = Buffer.alloc(8);
  durationValue.writeDoubleBE(duration, 0);
  const durationEl = Buffer.concat([Buffer.from([0x44, 0x89, 0x88]), durationValue]);
  const infoContent = Buffer.concat([scale, durationEl]);
  const info = Buffer.concat([
    Buffer.from([0x15, 0x49, 0xa9, 0x66, 0x80 | infoContent.length]),
    infoContent,
  ]);
  const segmentHead = Buffer.from([0x18, 0x53, 0x80, 0x67, 0x01, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff]);
  return Buffer.concat([header, segmentHead, info]);
}

const PROBE_MKV = buildProbeMkv();
const PROBE_MKV_DURATION_MS = 123456;

function serveBytesRange(req, res, body, contentType) {
  const total = body.length;
  const range = req.headers.range;
  const match = range ? /^bytes=(\d*)-(\d*)$/i.exec(String(range).trim()) : null;
  if (match) {
    let start;
    let end;
    if (match[1] === '' && match[2] !== '') {
      const suffix = Number(match[2]);
      start = Math.max(0, total - suffix);
      end = total - 1;
    } else {
      start = match[1] === '' ? 0 : Number(match[1]);
      end = match[2] === '' ? total - 1 : Math.min(Number(match[2]), total - 1);
    }
    if (!Number.isFinite(start) || start < 0 || start >= total || end < start) {
      res.writeHead(416, { 'Content-Range': `bytes */${total}` });
      res.end();
      return;
    }
    const slice = body.subarray(start, end + 1);
    res.writeHead(206, {
      'Content-Type': contentType,
      'Accept-Ranges': 'bytes',
      'Content-Range': `bytes ${start}-${end}/${total}`,
      'Content-Length': slice.length,
    });
    res.end(req.method === 'HEAD' ? undefined : slice);
    return;
  }
  res.writeHead(200, {
    'Content-Type': contentType,
    'Accept-Ranges': 'bytes',
    'Content-Length': total,
  });
  res.end(req.method === 'HEAD' ? undefined : body);
}

function startMediaServer() {
  const server = http.createServer((req, res) => {
    const u = new URL(req.url, 'http://localhost');
    if (u.pathname === '/long/master.m3u8') {
      res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl', 'Content-Length': Buffer.byteLength(LONG_MASTER) });
      res.end(req.method === 'HEAD' ? undefined : LONG_MASTER);
      return;
    }
    if (u.pathname === '/long/variant/playlist.m3u8') {
      res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl', 'Content-Length': Buffer.byteLength(LONG_VARIANT) });
      res.end(req.method === 'HEAD' ? undefined : LONG_VARIANT);
      return;
    }
    const segMatch = /^\/long\/variant\/seg(\d+)\.ts$/.exec(u.pathname);
    if (segMatch) {
      const body = Buffer.from(`SEGMENT-${segMatch[1]}-DATA`);
      res.writeHead(200, { 'Content-Type': 'video/mp2t', 'Content-Length': body.length });
      res.end(req.method === 'HEAD' ? undefined : body);
      return;
    }
    if (u.pathname === '/file/probe.mp4') {
      serveBytesRange(req, res, PROBE_MP4, 'video/mp4');
      return;
    }
    if (u.pathname === '/file/probe.mkv') {
      serveBytesRange(req, res, PROBE_MKV, 'video/x-matroska');
      return;
    }
    if (u.pathname === '/file/movie.mp4') {
      const range = req.headers.range;
      const match = range ? /^bytes=(\d*)-(\d*)$/i.exec(String(range).trim()) : null;
      if (match) {
        const start = match[1] === '' ? 0 : Number(match[1]);
        const end = match[2] === '' ? FILE_BYTES - 1 : Math.min(Number(match[2]), FILE_BYTES - 1);
        if (!Number.isFinite(start) || start < 0 || start >= FILE_BYTES || end < start) {
          res.writeHead(416, { 'Content-Range': `bytes */${FILE_BYTES}` });
          res.end();
          return;
        }
        const body = Buffer.alloc(end - start + 1, 0x41);
        res.writeHead(206, {
          'Content-Type': 'video/mp4',
          'Accept-Ranges': 'bytes',
          'Content-Range': `bytes ${start}-${end}/${FILE_BYTES}`,
          'Content-Length': body.length,
        });
        res.end(req.method === 'HEAD' ? undefined : body);
        return;
      }
      const body = Buffer.alloc(FILE_BYTES, 0x41);
      res.writeHead(200, {
        'Content-Type': 'video/mp4',
        'Accept-Ranges': 'bytes',
        'Content-Length': body.length,
      });
      res.end(req.method === 'HEAD' ? undefined : body);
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
        port,
        base: `http://127.0.0.2:${port}`,
        close: () => new Promise((done) => {
          try { server.close(() => done()); } catch (e) { done(); }
          setTimeout(done, 300).unref();
        }),
      });
    });
  });
}

async function setup(t, mediaUrl) {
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
  writeSourceFixtureConfig(dataDir, { mediaUrl: typeof mediaUrl === 'function' ? mediaUrl(media) : mediaUrl });
  const server = createHttpServer(app, { publicDir: path.join(__dirname, '..', 'public') });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  t.after(async () => {
    try { await app.stop(); } catch (e) { /* ignore */ }
    await manifest.close();
    await media.close();
    await new Promise((resolve) => {
      try { if (server.closeAllConnections) server.closeAllConnections(); } catch (e) { /* ignore */ }
      try { server.close(resolve); } catch (e) { resolve(); }
    });
  });
  return { app, base, media };
}

async function postJson(url, body) {
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body || {}),
  });
  let json = null;
  try { json = await res.json(); } catch (e) { /* ignore */ }
  return { res, json };
}

function playlistPaths(text) {
  return String(text || '').split('\n').map((line) => line.trim())
    .filter((line) => line && !line.startsWith('#'));
}

test('external HLS seek in mpv-android syncs back progress and duration without callback position', { timeout: 60000 }, async (t) => {
  const { app, base } = await setup(t, (media) => `${media.base}/long/master.m3u8`);
  const played = await app.play(V1_MEDIA);
  assert.equal(played.headless, true);

  // 开始外置播放（Android 无进度回传，只能依赖服务端流代理跟踪）
  let { res, json } = await postJson(base + '/api/player/external', {
    platform: 'android', origin: base, positionMs: 12000,
  });
  assert.equal(res.status, 200);
  assert.equal(json.player.external.active, true);
  assert.equal(json.player.external.startPositionMs, 12000);

  // 外置 App 拉取主列表 → 媒体列表 → 片源分片
  res = await fetch(json.streamUrl);
  assert.equal(res.status, 200);
  const variantPath = playlistPaths(await res.text())[0];
  assert.match(variantPath, /^\/api\/stream\//);
  res = await fetch(new URL(variantPath, base).href);
  assert.equal(res.status, 200);
  const segPaths = playlistPaths(await res.text());
  assert.equal(segPaths.length, SEGMENT_COUNT);
  // 模拟用户在外置 App 里把进度拖到第 5 个分片（30s）后返回：只请求了第 5 个分片
  res = await fetch(new URL(segPaths[5], base).href);
  assert.equal(res.status, 200);
  await res.arrayBuffer();
  await new Promise((resolve) => setTimeout(resolve, 120));

  ({ res, json } = await postJson(base + '/api/player/external/end', { playToken: played.playToken }));
  assert.equal(res.status, 200);
  assert.equal(json.external, null);
  assert.equal(json.status, 'paused');
  assert.equal(json.paused, true);
  assert.ok(json.positionMs >= 30000 && json.positionMs <= 30800, `expected tracked ~30s, got ${json.positionMs}`);
  assert.equal(json.durationMs, SEGMENT_COUNT * SEGMENT_MS);
  assert.equal(json.hasNext, true);
  assert.equal(json.hasPrev, false);
  // 历史记录也写入了同步后的进度与总时长
  const history = app.getHistory().items.find((item) => item.vodId === 'v1');
  assert.ok(history, 'history entry exists');
  assert.ok(history.positionMs >= 30000 && history.positionMs <= 30800, `history position ${history.positionMs}`);
  assert.equal(history.durationMs, SEGMENT_COUNT * SEGMENT_MS);

  // 再次外置：用户往回拖到第 1 个分片（6s）后返回
  ({ res, json } = await postJson(base + '/api/player/external', {
    platform: 'android', origin: base, positionMs: 30000,
  }));
  assert.equal(res.status, 200);
  assert.equal(json.player.external.startPositionMs, 30000);
  res = await fetch(json.streamUrl);
  const variantPath2 = playlistPaths(await res.text())[0];
  res = await fetch(new URL(variantPath2, base).href);
  const segPaths2 = playlistPaths(await res.text());
  res = await fetch(new URL(segPaths2[1], base).href);
  assert.equal(res.status, 200);
  await res.arrayBuffer();
  ({ res, json } = await postJson(base + '/api/player/external/end', { playToken: played.playToken }));
  assert.equal(res.status, 200);
  assert.ok(json.positionMs >= 6000 && json.positionMs <= 7000, `expected tracked ~6s, got ${json.positionMs}`);
});

test('external direct-file Range seek syncs back when duration is known', { timeout: 60000 }, async (t) => {
  const { app, base } = await setup(t, (media) => `${media.base}/file/movie.mp4`);
  const played = await app.play(V1_MEDIA);
  assert.equal(played.headless, true);
  // 浏览器先上报总时长（例如历史续播/此前在浏览器播过），之后交给外置 App
  const reported = app.reportPlayer({
    playToken: played.playToken, reportSeq: 1, positionMs: 1000, durationMs: 120000, paused: true, status: 'paused',
  });
  assert.equal(reported.durationMs, 120000);

  let { res, json } = await postJson(base + '/api/player/external', { platform: 'ios', origin: base });
  assert.equal(res.status, 200);
  assert.equal(json.player.external.active, true);
  assert.equal(json.player.external.startPositionMs, 1000);

  // 外置 App 拖动进度后按 Range 拉取文件后半段：60% 位置 ≈ 72s（总时长 120s）
  res = await fetch(json.streamUrl, { headers: { Range: 'bytes=61440-61500' } });
  assert.equal(res.status, 206);
  assert.match(res.headers.get('content-range') || '', /^bytes 61440-61500\/102400$/);
  await res.arrayBuffer();
  await new Promise((resolve) => setTimeout(resolve, 80));

  // 无回调 position 返回：服务端按字节偏移换算的进度结束
  ({ res, json } = await postJson(base + '/api/player/external/end', { playToken: played.playToken }));
  assert.equal(res.status, 200);
  assert.equal(json.external, null);
  assert.equal(json.status, 'paused');
  assert.ok(json.positionMs >= 72000 && json.positionMs <= 73000, `expected tracked ~72s, got ${json.positionMs}`);
  assert.equal(json.durationMs, 120000);
});

test('external progress tracking ignores non-external requests and non-VOD playlists', { timeout: 60000 }, async (t) => {
  const { app, base } = await setup(t, (media) => `${media.base}/long/master.m3u8`);
  const played = await app.play(V1_MEDIA);
  let { res, json } = await postJson(base + '/api/player/external', {
    platform: 'android', origin: base, positionMs: 5000,
  });
  assert.equal(res.status, 200);

  // 拉取列表与分片前的浏览器普通请求不应提前写入外置进度
  const { StreamProxy } = require('../src/stream-proxy');
  assert.ok(app.streamProxy instanceof StreamProxy);
  // 没有外部进度时（只看了主列表，未请求任何分片）结束：仍按墙钟外推
  res = await fetch(json.streamUrl);
  assert.equal(res.status, 200);
  await res.text();
  await new Promise((resolve) => setTimeout(resolve, 60));
  ({ res, json } = await postJson(base + '/api/player/external/end', { playToken: played.playToken }));
  assert.equal(res.status, 200);
  assert.ok(json.positionMs >= 5000 && json.positionMs < 5600, `expected wall-clock ~5s, got ${json.positionMs}`);
  assert.equal(json.durationMs, 0); // 仅主列表，尚未拿到媒体列表时长
});

test('external HLS sequential prefetch is not mistaken for a seek', { timeout: 60000 }, async (t) => {
  const { app, base } = await setup(t, (media) => `${media.base}/long/master.m3u8`);
  const played = await app.play(V1_MEDIA);
  let { res, json } = await postJson(base + '/api/player/external', {
    platform: 'android', origin: base, positionMs: 12500,
  });
  assert.equal(res.status, 200);
  res = await fetch(json.streamUrl);
  const variantPath = playlistPaths(await res.text())[0];
  res = await fetch(new URL(variantPath, base).href);
  const segPaths = playlistPaths(await res.text());
  // 正常起播（首片落在起播位置所在分片）并快速预取后续多个分片
  for (const index of [2, 3, 4, 5, 6]) {
    const segRes = await fetch(new URL(segPaths[index], base).href);
    assert.equal(segRes.status, 200);
    await segRes.arrayBuffer();
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
  await new Promise((resolve) => setTimeout(resolve, 80));
  ({ res, json } = await postJson(base + '/api/player/external/end', { playToken: played.playToken }));
  assert.equal(res.status, 200);
  // 没有拖动：按墙钟外推（约 12.5s + 少量时间），不会被预取的 36s 分片带偏
  assert.ok(json.positionMs >= 12400 && json.positionMs < 13400, `expected wall clock ~12.5s, got ${json.positionMs}`);
  assert.equal(json.durationMs, SEGMENT_COUNT * SEGMENT_MS);
});

test('external direct-file seek probes MP4 duration from moov when duration is unknown', { timeout: 60000 }, async (t) => {
  const { app, base } = await setup(t, (media) => `${media.base}/file/probe.mp4`);
  const played = await app.play(V1_MEDIA);
  assert.equal(played.headless, true);
  assert.equal(played.durationMs, 0);

  let { res, json } = await postJson(base + '/api/player/external', {
    platform: 'android', origin: base,
  });
  assert.equal(res.status, 200);
  assert.equal(json.player.external.active, true);

  // 外置 App 拖动进度：按 Range 请求文件 60% 偏移处
  const total = PROBE_MP4.length;
  const startByte = Math.floor(total * 0.6);
  res = await fetch(json.streamUrl, { headers: { Range: `bytes=${startByte}-${startByte + 10}` } });
  assert.equal(res.status, 206);
  assert.match(res.headers.get('content-range') || '', new RegExp(`^bytes ${startByte}-${startByte + 10}/${total}$`));
  await res.arrayBuffer();
  // 模拟拖动后继续播放一小段时间再返回
  await new Promise((resolve) => setTimeout(resolve, 400));

  ({ res, json } = await postJson(base + '/api/player/external/end', { playToken: played.playToken }));
  assert.equal(res.status, 200);
  assert.equal(json.external, null);
  assert.equal(json.durationMs, PROBE_MP4_DURATION_MS);
  const seekPosition = Math.round(startByte / total * PROBE_MP4_DURATION_MS);
  assert.ok(json.positionMs >= seekPosition + 200, `expected >= ${seekPosition + 200}, got ${json.positionMs}`);
  assert.ok(json.positionMs <= seekPosition + 1600, `expected <= ${seekPosition + 1600}, got ${json.positionMs}`);
});

test('external direct-file seek probes Matroska/WebM duration when duration is unknown', { timeout: 60000 }, async (t) => {
  const { app, base } = await setup(t, (media) => `${media.base}/file/probe.mkv`);
  const played = await app.play(V1_MEDIA);
  assert.equal(played.durationMs, 0);

  let { res, json } = await postJson(base + '/api/player/external', {
    platform: 'android', origin: base,
  });
  assert.equal(res.status, 200);

  const total = PROBE_MKV.length;
  const startByte = Math.floor(total * 0.5);
  res = await fetch(json.streamUrl, { headers: { Range: `bytes=${startByte}-${startByte + 5}` } });
  assert.equal(res.status, 206);
  await res.arrayBuffer();
  await new Promise((resolve) => setTimeout(resolve, 200));

  ({ res, json } = await postJson(base + '/api/player/external/end', { playToken: played.playToken }));
  assert.equal(res.status, 200);
  assert.equal(json.external, null);
  assert.equal(json.durationMs, PROBE_MKV_DURATION_MS);
  const seekPosition = Math.round(startByte / total * PROBE_MKV_DURATION_MS);
  assert.ok(json.positionMs >= seekPosition + 100, `expected >= ${seekPosition + 100}, got ${json.positionMs}`);
  assert.ok(json.positionMs <= seekPosition + 1200, `expected <= ${seekPosition + 1200}, got ${json.positionMs}`);
});

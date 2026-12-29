'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { execFileSync } = require('child_process');
const { App } = require('../src/app');
const { createHttpServer } = require('../src/http-server');
const { TranscodeService, TRANSCODE_PREFIX } = require('../src/transcode');
const {
  startManifestServer, writeSourceFixtureConfig, makeTempDir, waitFor,
} = require('./helpers');

const V1_MEDIA = {
  siteKey: 'nodejs_mock', vodId: 'v1', vodName: '测试影片一', flag: '线路一',
  episodeName: '第1集', episodeIndex: 0, kind: 'vod',
};

/** 生成 14 秒 HEVC 10bit + AAC 测试片（4 个 4 秒分片），缓存到临时目录跨测试复用。 */
function ensureTranscodeSample() {
  const dir = path.join(os.tmpdir(), 'picktv-webui-test-media');
  fs.mkdirSync(dir, { recursive: true });
  const file = path.join(dir, 'transcode-hevc10-14s.mp4');
  const marker = file + '.v2';
  if (!fs.existsSync(marker) || !fs.existsSync(file) || fs.statSync(file).size < 1000) {
    execFileSync('ffmpeg', [
      '-hide_banner', '-loglevel', 'error', '-y',
      '-f', 'lavfi', '-i', 'testsrc2=size=640x360:rate=24:duration=14',
      '-f', 'lavfi', '-i', 'sine=frequency=440:duration=14',
      '-pix_fmt', 'yuv420p10le', '-c:v', 'libx265', '-x265-params', 'log-level=error', '-tag:v', 'hvc1',
      '-c:a', 'aac', '-b:a', '128k', file,
    ], { stdio: 'pipe' });
    fs.writeFileSync(marker, '1');
  }
  return file;
}

/** 生成与真实源类似的「HLS + 伪装 .png 扩展名」测试片（14 秒，按 keyframe 分包）。 */
function ensureHlsSample() {
  const dir = path.join(os.tmpdir(), 'picktv-webui-test-media', 'hls-png');
  const marker = path.join(dir, 'ready.ok');
  if (!fs.existsSync(marker) || !fs.existsSync(path.join(dir, 'index.m3u8'))) {
    const sample = ensureTranscodeSample();
    fs.mkdirSync(dir, { recursive: true });
    for (const name of fs.readdirSync(dir)) {
      try { fs.unlinkSync(path.join(dir, name)); } catch (e) { /* ignore */ }
    }
    execFileSync('ffmpeg', [
      '-hide_banner', '-loglevel', 'error', '-y', '-i', sample,
      '-c', 'copy', '-f', 'hls', '-hls_time', '4', '-hls_list_size', '0',
      '-hls_segment_filename', path.join(dir, 'seg%03d.png'), path.join(dir, 'index.m3u8'),
    ], { stdio: 'pipe' });
    fs.writeFileSync(path.join(dir, 'master.m3u8'),
      '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360\nindex.m3u8\n');
    fs.writeFileSync(marker, '1');
  }
  return dir;
}

/** 生成 12 秒、每片 1 秒的短分片 HLS 样本（验证短碎片被合并为 >=4 秒的虚拟分片）。 */
function ensureHlsShortSample() {
  const dir = path.join(os.tmpdir(), 'picktv-webui-test-media', 'hls-short-png');
  const marker = path.join(dir, 'ready.ok');
  if (!fs.existsSync(marker) || !fs.existsSync(path.join(dir, 'index.m3u8'))) {
    fs.mkdirSync(dir, { recursive: true });
    for (const name of fs.readdirSync(dir)) {
      try { fs.unlinkSync(path.join(dir, name)); } catch (e) { /* ignore */ }
    }
    execFileSync('ffmpeg', [
      '-hide_banner', '-loglevel', 'error', '-y',
      '-f', 'lavfi', '-i', 'testsrc2=size=320x180:rate=24:duration=12',
      '-f', 'lavfi', '-i', 'sine=frequency=440:duration=12',
      '-c:v', 'libx264', '-preset', 'veryfast', '-pix_fmt', 'yuv420p',
      '-g', '24', '-keyint_min', '24', '-sc_threshold', '0', '-c:a', 'aac', '-b:a', '64k',
      '-f', 'hls', '-hls_time', '1', '-hls_list_size', '0',
      '-hls_segment_filename', path.join(dir, 'seg%03d.png'), path.join(dir, 'index.m3u8'),
    ], { stdio: 'pipe' });
    fs.writeFileSync(path.join(dir, 'master.m3u8'),
      '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=320x180\nindex.m3u8\n');
    fs.writeFileSync(marker, '1');
  }
  return dir;
}

function startHlsServer(dir) {
  const files = new Map();
  for (const name of fs.readdirSync(dir)) {
    if (/\.(?:m3u8|png|ts)$/i.test(name)) files.set('/hls/' + name, fs.readFileSync(path.join(dir, name)));
  }
  const hits = [];
  const server = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://localhost');
    hits.push({ path: url.pathname, headers: req.headers });
    const full = files.get(url.pathname);
    if (!full) { res.writeHead(404); res.end('not found'); return; }
    const type = url.pathname.endsWith('.m3u8') ? 'application/vnd.apple.mpegurl' : 'image/png';
    let body = full;
    let status = 200;
    const headers = { 'Content-Type': type, 'Accept-Ranges': 'bytes' };
    const range = /^bytes=(\d*)-(\d*)$/.exec(String(req.headers.range || '').trim());
    if (range) {
      let start = range[1] === '' ? 0 : Number(range[1]);
      let end = range[2] === '' || range[1] === '' ? full.length - 1 : Math.min(Number(range[2]), full.length - 1);
      if (!Number.isFinite(start) || start < 0 || start > end || start >= full.length) {
        res.writeHead(416, { 'Content-Range': `bytes */${full.length}` });
        res.end();
        return;
      }
      status = 206;
      headers['Content-Range'] = `bytes ${start}-${end}/${full.length}`;
      body = full.subarray(start, end + 1);
    }
    headers['Content-Length'] = body.length;
    res.writeHead(status, headers);
    if (req.method === 'HEAD') { res.end(); return; }
    res.end(body);
  });
  return new Promise((resolve, reject) => {
    server.on('error', reject);
    server.listen(0, '0.0.0.0', () => {
      resolve({
        base: `http://127.0.0.2:${server.address().port}`,
        hits,
        close: () => new Promise((done) => {
          try { if (server.closeAllConnections) server.closeAllConnections(); } catch (e) { /* ignore */ }
          try { server.close(() => done()); } catch (e) { done(); }
          setTimeout(done, 500).unref();
        }),
      });
    });
  });
}

function startRangeServer(file) {
  const stat = fs.statSync(file);
  const hits = [];
  const server = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://localhost');
    hits.push({ path: url.pathname, headers: req.headers });
    if (url.pathname !== '/media/source.mp4') {
      res.writeHead(404);
      res.end('not found');
      return;
    }
    let start = 0;
    let end = stat.size - 1;
    let status = 200;
    const headers = { 'Content-Type': 'video/mp4', 'Accept-Ranges': 'bytes' };
    const range = /^bytes=(\d*)-(\d*)$/.exec(String(req.headers.range || '').trim());
    if (range) {
      if (range[1] === '') {
        const suffix = Number(range[2]);
        start = Math.max(0, stat.size - suffix);
      } else {
        start = Number(range[1]);
        end = range[2] === '' ? stat.size - 1 : Math.min(Number(range[2]), stat.size - 1);
      }
      if (Number.isFinite(start) && Number.isFinite(end) && start <= end && start < stat.size) {
        status = 206;
        headers['Content-Range'] = `bytes ${start}-${end}/${stat.size}`;
      } else {
        res.writeHead(416, { 'Content-Range': `bytes */${stat.size}` });
        res.end();
        return;
      }
    }
    headers['Content-Length'] = end - start + 1;
    res.writeHead(status, headers);
    if (req.method === 'HEAD') {
      res.end();
      return;
    }
    fs.createReadStream(file, { start, end }).pipe(res);
  });
  return new Promise((resolve, reject) => {
    server.on('error', reject);
    // 监听 0.0.0.0 并通过 127.0.0.2 访问：避免点播源 loopback 地址改写把 127.0.0.1 媒体地址改写到源端口。
    server.listen(0, '0.0.0.0', () => {
      resolve({
        base: `http://127.0.0.2:${server.address().port}`,
        hits,
        close: () => new Promise((done) => {
          try { if (server.closeAllConnections) server.closeAllConnections(); } catch (e) { /* ignore */ }
          try { server.close(() => done()); } catch (e) { done(); }
          setTimeout(done, 500).unref();
        }),
      });
    });
  });
}

function probeTs(buffer, dir) {
  const file = path.join(dir, 'segment.ts');
  fs.writeFileSync(file, buffer);
  const out = execFileSync('ffprobe', [
    '-v', 'error', '-show_entries',
    'format=start_time,duration:stream=codec_type,codec_name,pix_fmt,width,height',
    '-of', 'json', file,
  ], { encoding: 'utf8' });
  return JSON.parse(out);
}

test('TranscodeService: VAAPI/CPU args, original timeline offsets and full-duration virtual playlist', () => {
  const service = new TranscodeService({ hwaccel: 'cpu', segmentSec: 4, prefetch: 2 });
  const session = {
    id: 'abc123',
    target: 'https://cdn.example.com/movie.mp4',
    headers: { Referer: 'https://ref.example/', 'User-Agent': 'FixtureUA/1.0' },
    outWidth: 1920,
    outHeight: 1080,
    hasAudio: true,
  };
  const vaapi = service._buildSegmentArgs(session, {
    startMs: 8000, durMs: 4000, mode: 'vaapi', outFile: '/tmp/out.ts',
  });
  assert.ok(vaapi.includes('h264_vaapi'));
  assert.ok(vaapi.includes('scale_vaapi=w=1920:h=1080:format=nv12'));
  assert.deepEqual(vaapi.slice(vaapi.indexOf('-ss'), vaapi.indexOf('-ss') + 6), ['-ss', '8.000', '-i', 'https://cdn.example.com/movie.mp4', '-t', '4.000']);
  const headerValue = vaapi[vaapi.indexOf('-headers') + 1];
  assert.match(headerValue, /Referer: https:\/\/ref\.example\//);
  assert.equal(vaapi[vaapi.indexOf('-user_agent') + 1], 'FixtureUA/1.0');
  assert.equal(vaapi[vaapi.indexOf('-output_ts_offset') + 1], '9.400');
  assert.ok(!vaapi.includes('http://'));

  const cpu = service._buildSegmentArgs(session, {
    startMs: 4000, durMs: 4000, mode: 'cpu', outFile: '/tmp/out.ts',
  });
  assert.ok(cpu.includes('libx264'));
  assert.ok(cpu.some((arg) => arg.includes('format=yuv420p')));
  assert.ok(!cpu.includes('-hwaccel'));
  assert.equal(cpu[cpu.indexOf('-output_ts_offset') + 1], '5.400');

  // 竖屏视频只缩小不放大，且输出宽高保持偶数。
  assert.deepEqual(service._fitSize(3840, 2160), { width: 1920, height: 1080 });
  const vertical = service._fitSize(1080, 1920);
  assert.equal(vertical.width % 2, 0);
  assert.equal(vertical.height % 2, 0);
  assert.ok(vertical.width <= 1920 && vertical.height <= 1080);
  assert.deepEqual(service._fitSize(640, 360), { width: 640, height: 360 });

  // 播放列表一次性列出完整原片时长的全部分片，而不是只列已转码分片。
  const playlist = service._buildPlaylist({
    id: 'abc123', durationMs: 10001, segmentCount: 3, startPositionMs: 0,
  });
  const durationsMs = playlist.split('\n').filter((line) => line.startsWith('#EXTINF:')).map((line) => {
    const seconds = Number(line.slice('#EXTINF:'.length).replace(/,$/, ''));
    return Math.round(seconds * 1000);
  });
  assert.deepEqual(durationsMs, [4000, 4000, 2001]);
  assert.equal(durationsMs.reduce((a, b) => a + b, 0), 10001);
  assert.match(playlist, /#EXT-X-PLAYLIST-TYPE:VOD/);
  assert.match(playlist, /#EXT-X-ENDLIST/);
  assert.equal((playlist.match(/^\/api\/transcode\//gm) || []).length, 3);

  // 伪装扩展名的 HLS 播放列表解析与 master 选流。
  const parsed = service._parseHlsMediaPlaylist(
    '#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x1\n#EXTINF:4.000,\nseg0.png\n#EXTINF:2.500,\nseg1.jpg\n#EXT-X-ENDLIST\n',
    'https://cdn.example.com/hls/index.m3u8',
  );
  assert.equal(parsed.unsupported, '');
  assert.deepEqual(parsed.segments.map((seg) => [seg.startMs, seg.endMs]), [[0, 4000], [4000, 6500]]);
  assert.equal(parsed.segments[0].url, 'https://cdn.example.com/hls/seg0.png');
  assert.equal(parsed.segments[1].url, 'https://cdn.example.com/hls/seg1.jpg');
  assert.equal(parsed.segments[0].key.uri, 'https://cdn.example.com/hls/key.bin');
  assert.equal(parsed.segments[0].key.iv, '00000000000000000000000000000001');
  assert.equal(parsed.segments[0].seq, 0);
  assert.equal(parsed.segments[1].seq, 1);
  const variant = service._pickHlsVariant(
    '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=1920x1080\n1080.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=3840x2160\n4k.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=500000,RESOLUTION=1280x720\n720.m3u8\n',
    'https://cdn.example.com/hls/master.m3u8',
  );
  assert.equal(variant, 'https://cdn.example.com/hls/1080.m3u8');
  assert.equal(service._findHlsWindow(parsed.segments, 3000, 7000).first, 0);
  assert.equal(service._findHlsWindow(parsed.segments, 3000, 7000).last, 2);
  assert.deepEqual(service._findHlsWindow(parsed.segments, 4000, 6500), { first: 1, last: 2 });
  service.shutdown();
});

test('browser playback: on-demand VAAPI/CPU transcode exposes full original duration, seeks anywhere, prefetches and caches', { timeout: 90000 }, async (t) => {
  const sample = ensureTranscodeSample();
  const media = await startRangeServer(sample);
  const manifest = await startManifestServer();
  const dataDir = makeTempDir();
  const prevEnv = {
    hwaccel: process.env.PICKTV_TRANSCODE_HWACCEL,
    segmentSec: process.env.PICKTV_TRANSCODE_SEGMENT_SEC,
    prefetch: process.env.PICKTV_TRANSCODE_PREFETCH,
    cacheMb: process.env.PICKTV_TRANSCODE_CACHE_MB,
  };
  // 测试固定走 CPU 路径，避免依赖测试机 GPU。
  process.env.PICKTV_TRANSCODE_HWACCEL = 'cpu';
  process.env.PICKTV_TRANSCODE_SEGMENT_SEC = '4';
  process.env.PICKTV_TRANSCODE_PREFETCH = '2';
  process.env.PICKTV_TRANSCODE_CACHE_MB = '64';
  const restoreEnv = () => {
    for (const [key, envName] of [['hwaccel', 'PICKTV_TRANSCODE_HWACCEL'], ['segmentSec', 'PICKTV_TRANSCODE_SEGMENT_SEC'], ['prefetch', 'PICKTV_TRANSCODE_PREFETCH'], ['cacheMb', 'PICKTV_TRANSCODE_CACHE_MB']]) {
      if (prevEnv[key] === undefined) delete process.env[envName];
      else process.env[envName] = prevEnv[key];
    }
  };
  const app = new App({
    dataDir,
    playbackMode: 'browser',
    danmakuHttp: { async call() { throw new Error('测试环境禁止访问外网弹幕源'); } },
  });
  app.updateSettings({
    danmaku: { apiServers: 'http://127.0.0.1:1/api', fallbackServers: 'http://127.0.0.1:1/fb', autoSearchAssociate: false },
  });
  let base = '';
  let server = null;
  let closed = false;
  t.after(async () => {
    try { await app.stop(); } catch (e) { /* ignore */ }
    restoreEnv();
    await manifest.close();
    await media.close();
    if (server) {
      try { if (server.closeAllConnections) server.closeAllConnections(); } catch (e) { /* ignore */ }
      await new Promise((resolve) => {
        try { server.close(() => resolve()); } catch (e) { resolve(); }
        setTimeout(resolve, 500).unref();
      });
    }
  });

  await app.addSource(manifest.url, true);
  writeSourceFixtureConfig(dataDir, { mediaUrl: `${media.base}/media/source.mp4` });
  server = createHttpServer(app, { publicDir: path.join(__dirname, '..', 'public') });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${server.address().port}`;

  const state = await app.play(V1_MEDIA);
  assert.ok(state.transcode, '应生成服务端转码描述');
  assert.match(state.transcode.url, new RegExp('^' + TRANSCODE_PREFIX));
  assert.equal(state.transcode.state, 'probing');
  assert.equal(state.transcode.mode, 'cpu');
  assert.equal(state.transcode.segmentSec, 4);
  // 仅创建播放状态时不探测、不转码（按需）。
  await new Promise((resolve) => setTimeout(resolve, 150));
  assert.equal(media.hits.length, 0);
  const session = Array.from(app.transcode.sessions.values()).find((item) => item.playToken === state.playToken);
  assert.ok(session, '应存在转码会话');
  assert.equal(session.state, 'idle');

  // 请求虚拟播放列表：一次性返回完整 14 秒原片时间线（4+4+4+2）。
  let res = await fetch(base + state.transcode.url);
  const playlist = await res.text();
  assert.equal(res.status, 200, playlist);
  assert.match(res.headers.get('content-type'), /mpegurl/);
  const segUrls = playlist.split('\n').filter((line) => line.startsWith(TRANSCODE_PREFIX));
  const extinf = playlist.split('\n').filter((line) => line.startsWith('#EXTINF:')).map((line) => Number(line.slice(8).replace(/,$/, '')));
  assert.equal(extinf.length, 4);
  assert.deepEqual(extinf.slice(0, 3), [4, 4, 4]);
  assert.ok(extinf[3] >= 2 && extinf[3] <= 2.5, `last EXTINF=${extinf[3]}`);
  assert.equal(segUrls.length, 4);
  assert.match(playlist, /#EXT-X-ENDLIST/);
  assert.ok(playlist.indexOf('#EXT-X-ENDLIST') > playlist.lastIndexOf('#EXTINF:'));
  assert.equal(session.cache.size, 0, '刚返回播放列表时不应已经转码分片');

  // 原片总时长写入播放器状态（页面进度条 / 续播 / 历史都使用原片时间轴）。
  const withDuration = await waitFor(() => {
    const current = app.getPlayerState();
    return current.durationMs >= 13900 ? current : null;
  }, { timeout: 10000, label: 'transcode duration meta' });
  assert.ok(withDuration.durationMs >= 13900 && withDuration.durationMs <= 14100, `duration=${withDuration.durationMs}`);
  assert.equal(withDuration.transcode.state, 'ready');
  assert.ok(withDuration.transcode.durationMs >= 13900);
  assert.equal(withDuration.transcode.segmentCount, 4);

  // 播放列表返回后自动预热起点分片 0，并只预取其后 2 片（1、2）；不会无限滚动预取第 4 片（索引 3）。
  await waitFor(() => session.cache.has('0') && session.cache.has('1') && session.cache.has('2'), {
    timeout: 30000, label: 'prefetch start window (0,1,2)',
  });
  await new Promise((resolve) => setTimeout(resolve, 400));
  assert.equal(session.cache.has('3'), false, '预取窗口之外的分片不应提前转码');
  assert.ok(session.cacheBytes > 0 && session.cacheBytes <= app.transcode.cacheBytes);

  // 命中缓存：重复请求起始分片依然是合法 MPEG-TS，且不会增加上游媒体请求。
  const hitsBefore = media.hits.length;
  res = await fetch(base + segUrls[0]);
  assert.equal(res.status, 200);
  assert.match(res.headers.get('content-type'), /video\/mp2t/);
  const seg0 = Buffer.from(await res.arrayBuffer());
  assert.equal(seg0[0], 0x47);
  assert.equal(media.hits.length, hitsBefore, '缓存命中的分片不再访问上游/转码');

  // 任意跳转到原片末尾分片（索引 3，2 秒）：按需即时转码，输出 H.264 High 8bit + AAC，时间戳仍在原片 12s 处。
  const beginJump = Date.now();
  res = await fetch(base + segUrls[3]);
  assert.equal(res.status, 200);
  const seg3 = Buffer.from(await res.arrayBuffer());
  assert.ok(seg3.length > 1000);
  assert.equal(seg3[0], 0x47);
  assert.ok(Date.now() - beginJump < 20000);
  const probe3 = probeTs(seg3, makeTempDir());
  const video3 = probe3.streams.find((stream) => stream.codec_type === 'video');
  assert.equal(video3.codec_name, 'h264');
  assert.equal(video3.pix_fmt, 'yuv420p');
  assert.equal(video3.width, 640);
  assert.equal(video3.height, 360);
  assert.ok(probe3.streams.some((stream) => stream.codec_type === 'audio' && stream.codec_name === 'aac'));
  assert.ok(Number(probe3.format.duration) >= 1.9 && Number(probe3.format.duration) <= 2.6, `seg3 duration=${probe3.format.duration}`);
  assert.ok(Number(probe3.format.start_time) >= 13.0 && Number(probe3.format.start_time) < 14.0, `seg3 start=${probe3.format.start_time}`);
  assert.ok(session.cache.has('3'), '末尾分片应按需生成并进入缓存');
  assert.equal(app.transcode.prefetch, 2);

  // 上游请求携带点播源要求的请求头（ffprobe/ffmpeg 经 -headers 传递）。
  assert.ok(media.hits.some((hit) => hit.headers.referer === 'https://ref.example/'
    && hit.headers['user-agent'] === 'FixtureUA/1.0'), '上游请求应带 Referer 与 User-Agent');

  // 播放器上报仍使用原片时间轴：位置 11 秒 / 总时长 14 秒（不会被压成已转码分片长度）。
  const reported = app.reportPlayer({
    playToken: state.playToken, reportSeq: 1, positionMs: 11000, durationMs: 14000,
    paused: false, status: 'playing', video: { width: 640, height: 360, codec: 'h264', pixelFormat: 'yuv420p' },
  });
  assert.ok(reported.positionMs >= 11000 && reported.positionMs < 11200);
  assert.ok(reported.durationMs >= 13900 && reported.durationMs <= 14100);

  // 签名篡改被拒绝。
  const parts = state.transcode.url.split('/');
  const tampered = parts.slice(0, 4).concat(['A'.repeat(24), 'playlist.m3u8']).join('/');
  res = await fetch(base + tampered);
  assert.equal(res.status, 403);

  // 停止播放后转码会话关闭：列表与分片地址返回 410，ffmpeg 子进程被清理。
  await app.stopPlayback();
  closed = true;
  res = await fetch(base + state.transcode.url).catch(() => null);
  assert.equal(res.status, 410);
  assert.equal(app.transcode.sessions.size, 0);
  assert.equal(session.closed, true);

  // 关闭「服务端按需转码」后不再生成转码描述，浏览器直接使用原始签名流。
  app.updateSettings({ playback: { serverTranscode: false } });
  const direct = await app.play(V1_MEDIA);
  assert.equal(direct.transcode, null);
  assert.match(direct.url, /^\/api\/stream\//);
  // 直播类型不走服务端点播转码。
  app.updateSettings({ playback: { serverTranscode: true } });
  const liveAllowed = app.player._transcodeAllowed({ kind: 'live' }, {});
  assert.equal(liveAllowed, false);
  await app.stopPlayback();
});

test('HLS source with disguised png segments: probe fallback, local concat + output trim, headers and cache', { timeout: 90000 }, async (t) => {
  const hlsDir = ensureHlsSample();
  const hls = await startHlsServer(hlsDir);
  const manifest = await startManifestServer();
  const dataDir = makeTempDir();
  const envNames = ['PICKTV_TRANSCODE_HWACCEL', 'PICKTV_TRANSCODE_SEGMENT_SEC', 'PICKTV_TRANSCODE_PREFETCH', 'PICKTV_TRANSCODE_CACHE_MB'];
  const prevEnv = {};
  for (const name of envNames) prevEnv[name] = process.env[name];
  process.env.PICKTV_TRANSCODE_HWACCEL = 'cpu';
  process.env.PICKTV_TRANSCODE_SEGMENT_SEC = '4';
  process.env.PICKTV_TRANSCODE_PREFETCH = '1';
  process.env.PICKTV_TRANSCODE_CACHE_MB = '64';
  const restoreEnv = () => {
    for (const name of envNames) {
      if (prevEnv[name] === undefined) delete process.env[name];
      else process.env[name] = prevEnv[name];
    }
  };
  const app = new App({
    dataDir,
    playbackMode: 'browser',
    danmakuHttp: { async call() { throw new Error('测试环境禁止访问外网弹幕源'); } },
  });
  app.updateSettings({
    danmaku: { apiServers: 'http://127.0.0.1:1/api', fallbackServers: 'http://127.0.0.1:1/fb', autoSearchAssociate: false },
  });
  let server = null;
  t.after(async () => {
    try { await app.stop(); } catch (e) { /* ignore */ }
    restoreEnv();
    await manifest.close();
    await hls.close();
    if (server) {
      try { if (server.closeAllConnections) server.closeAllConnections(); } catch (e) { /* ignore */ }
      await new Promise((resolve) => {
        try { server.close(() => resolve()); } catch (e) { resolve(); }
        setTimeout(resolve, 500).unref();
      });
    }
  });

  await app.addSource(manifest.url, true);
  writeSourceFixtureConfig(dataDir, { mediaUrl: `${hls.base}/hls/master.m3u8` });
  server = createHttpServer(app, { publicDir: path.join(__dirname, '..', 'public') });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;

  const state = await app.play(V1_MEDIA);
  assert.ok(state.transcode, '应生成服务端转码描述');
  const session = Array.from(app.transcode.sessions.values()).find((item) => item.playToken === state.playToken);
  assert.ok(session);

  // .m3u8 源直接带放宽扩展名的 HLS 选项探测（.png 伪装分片不再导致探测失败）；虚拟分片按上游分片对齐。
  let res = await fetch(base + state.transcode.url);
  const playlist = await res.text();
  assert.equal(res.status, 200, playlist);
  const extinf = playlist.split('\n').filter((line) => line.startsWith('#EXTINF:')).map((line) => Number(line.slice(8).replace(/,$/, '')));
  assert.equal(extinf.length, 2);
  assert.ok(extinf[0] >= 9 && extinf[0] <= 11, `first EXTINF=${extinf[0]}`);
  assert.ok(extinf[1] >= 3 && extinf[1] <= 4.5, `last EXTINF=${extinf[1]}`);
  assert.ok(Math.abs(extinf[0] + extinf[1] - 14.125) <= 0.1, `EXTINF sum=${extinf[0] + extinf[1]}`);
  const segUrls = playlist.split('\n').filter((line) => line.startsWith(TRANSCODE_PREFIX));
  assert.equal(segUrls.length, 2);
  assert.match(playlist, /#EXT-X-ENDLIST/);
  await waitFor(() => (app.getPlayerState().durationMs >= 13900 ? true : false), { timeout: 10000, label: 'HLS probe meta' });
  assert.equal(session.isHls, true);
  assert.equal(session.hls.unsupported, '');
  assert.equal(session.segmentCount, 2);
  assert.equal(session.segments === undefined, true, '虚拟分片直接使用上游 HLS 分片列表');
  assert.equal(app.getPlayerState().transcode.segmentCount, 2);

  // 第二个上游分片（原片 10.4–14.1 秒，伪装 .png 扩展名）：本地 TS 输出仍是 H.264 High 8bit + AAC。
  const begin = Date.now();
  res = await fetch(base + segUrls[1]);
  assert.equal(res.status, 200);
  const seg1 = Buffer.from(await res.arrayBuffer());
  assert.ok(seg1.length > 1000 && seg1[0] === 0x47);
  assert.ok(Date.now() - begin < 30000);
  const probe1 = probeTs(seg1, makeTempDir());
  const v1 = probe1.streams.find((stream) => stream.codec_type === 'video');
  assert.equal(v1.codec_name, 'h264');
  assert.equal(v1.pix_fmt, 'yuv420p');
  assert.equal(v1.width, 640);
  assert.equal(v1.height, 360);
  assert.ok(probe1.streams.some((stream) => stream.codec_type === 'audio' && stream.codec_name === 'aac'));
  assert.ok(Number(probe1.format.duration) >= 3.2 && Number(probe1.format.duration) <= 4.3, `seg1 duration=${probe1.format.duration}`);
  assert.ok(Number(probe1.format.start_time) >= 11.0 && Number(probe1.format.start_time) < 12.6, `seg1 start=${probe1.format.start_time}`);
  assert.ok(hls.hits.some((hit) => hit.path === '/hls/seg001.png'), '按需请求了第二个伪装 .png 分片');
  assert.ok(hls.hits.some((hit) => hit.path === '/hls/seg001.png' && /^bytes=/.test(String(hit.headers.range || ''))), '大分片通过并发 Range 分块下载并拼接');
  assert.ok(app.transcode._segmentIndexAt(session, 0) === 0 && app.transcode._segmentIndexAt(session, 12000) === 1, '续播位置映射到对齐后的上游分片');

  // 上游播放列表与伪装 .png 分片请求都带点播源要求的请求头（含自定义 UA / Referer）。
  const playlistHits = hls.hits.filter((hit) => hit.path === '/hls/index.m3u8');
  const segmentHits = hls.hits.filter((hit) => /\.png$/.test(hit.path));
  assert.ok(playlistHits.length >= 1 && segmentHits.length >= 1);
  for (const hit of hls.hits) {
    assert.equal(hit.headers.referer, 'https://ref.example/', `missing referer on ${hit.path}`);
    assert.equal(hit.headers['user-agent'], 'FixtureUA/1.0', `missing UA on ${hit.path}`);
  }
  assert.ok(hls.hits.some((hit) => hit.path === '/hls/master.m3u8'), 'master playlist 被读取并选择变体');
  assert.ok(segmentHits.every((hit) => hit.path.endsWith('.png')));

  // 命中 HLS 分片缓存与虚拟分片缓存：再次请求不再访问上游。
  const hitsBefore = hls.hits.length;
  res = await fetch(base + segUrls[1]);
  assert.equal(res.status, 200);
  await res.arrayBuffer();
  assert.equal(hls.hits.length, hitsBefore, '缓存命中后不应再次访问上游');

  await app.stopPlayback();
  res = await fetch(base + state.transcode.url).catch(() => null);
  assert.equal(res.status, 410);
  assert.equal(app.transcode.sessions.size, 0);
  assert.equal(session.closed, true);
});

test('HLS short upstream fragments are grouped into >= segmentSec virtual segments without crossing discontinuities', () => {
  const service = new TranscodeService({ hwaccel: 'cpu', segmentSec: 4 });
  // 构造 1–4 秒不等的短碎片，检查按 >=4s 合并以及末尾过短尾片并入前一组。
  const segments = [];
  let t = 0;
  for (const duration of [1000, 3300, 1000, 1400, 4600, 1200]) {
    segments.push({ startMs: t, endMs: t + duration, url: `https://cdn.example.com/s${segments.length}.ts` });
    t += duration;
  }
  const groups = service._groupHlsSegments(segments, 4000);
  assert.deepEqual(groups, [
    { first: 0, last: 2, startMs: 0, endMs: 4300 },
    { first: 2, last: 6, startMs: 4300, endMs: 12500 },
  ]);
  // 合并后虚拟分片时长均 >= 4 秒左右，避免 1 秒碎片导致生成速度低于实时。
  for (const group of groups) assert.ok(group.endMs - group.startMs >= 3500);
  assert.equal(groups[0].startMs, segments[0].startMs);
  assert.equal(groups[groups.length - 1].endMs, segments[segments.length - 1].endMs);

  // 不跨 EXT-X-DISCONTINUITY 合并。
  const withDisc = [
    { startMs: 0, endMs: 1000, url: 'a.ts' },
    { startMs: 1000, endMs: 3000, url: 'b.ts', discontinuity: true },
    { startMs: 3000, endMs: 4500, url: 'c.ts' },
  ];
  const discGroups = service._groupHlsSegments(withDisc, 4000);
  assert.deepEqual(discGroups.map((g) => [g.first, g.last, g.startMs, g.endMs]), [
    [0, 1, 0, 1000],
    [1, 3, 1000, 4500],
  ]);
  const parsed = service._parseHlsMediaPlaylist(
    '#EXTM3U\n#EXTINF:1,\na.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:2,\nb.ts\n#EXTINF:1.5,\nc.ts\n',
    'https://cdn.example.com/hls/index.m3u8',
  );
  assert.equal(parsed.segments[0].discontinuity, false);
  assert.equal(parsed.segments[1].discontinuity, true);
  assert.equal(parsed.segments[2].discontinuity, false);
  assert.equal(parsed.groups.length, 2);
  assert.deepEqual([parsed.groups[0].first, parsed.groups[0].last], [0, 1]);
  assert.deepEqual([parsed.groups[1].first, parsed.groups[1].last], [1, 3]);

  // 默认预取/并发上调，给 CDN 抖动留出余量。
  const defaults = new TranscodeService({ hwaccel: 'cpu' });
  assert.equal(defaults.prefetch, 4);
  assert.equal(defaults.maxConcurrency, 3);
  defaults.shutdown();
  service.shutdown();
});

test('HLS source with many 1s fragments: coalesces upstream segments, playlist matches groups and one virtual segment transcodes multiple upstream files', { timeout: 90000 }, async (t) => {
  const hlsDir = ensureHlsShortSample();
  const hls = await startHlsServer(hlsDir);
  const manifest = await startManifestServer();
  const dataDir = makeTempDir();
  const envNames = ['PICKTV_TRANSCODE_HWACCEL', 'PICKTV_TRANSCODE_SEGMENT_SEC', 'PICKTV_TRANSCODE_PREFETCH', 'PICKTV_TRANSCODE_CACHE_MB'];
  const prevEnv = {};
  for (const name of envNames) prevEnv[name] = process.env[name];
  process.env.PICKTV_TRANSCODE_HWACCEL = 'cpu';
  process.env.PICKTV_TRANSCODE_SEGMENT_SEC = '4';
  process.env.PICKTV_TRANSCODE_PREFETCH = '1';
  process.env.PICKTV_TRANSCODE_CACHE_MB = '64';
  const restoreEnv = () => {
    for (const name of envNames) {
      if (prevEnv[name] === undefined) delete process.env[name];
      else process.env[name] = prevEnv[name];
    }
  };
  const app = new App({
    dataDir,
    playbackMode: 'browser',
    danmakuHttp: { async call() { throw new Error('测试环境禁止访问外网弹幕源'); } },
  });
  app.updateSettings({
    danmaku: { apiServers: 'http://127.0.0.1:1/api', fallbackServers: 'http://127.0.0.1:1/fb', autoSearchAssociate: false },
  });
  let server = null;
  t.after(async () => {
    try { await app.stop(); } catch (e) { /* ignore */ }
    restoreEnv();
    await manifest.close();
    await hls.close();
    if (server) {
      try { if (server.closeAllConnections) server.closeAllConnections(); } catch (e) { /* ignore */ }
      await new Promise((resolve) => {
        try { server.close(() => resolve()); } catch (e) { resolve(); }
        setTimeout(resolve, 500).unref();
      });
    }
  });

  await app.addSource(manifest.url, true);
  writeSourceFixtureConfig(dataDir, { mediaUrl: `${hls.base}/hls/master.m3u8` });
  server = createHttpServer(app, { publicDir: path.join(__dirname, '..', 'public') });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;

  const state = await app.play(V1_MEDIA);
  const session = Array.from(app.transcode.sessions.values()).find((item) => item.playToken === state.playToken);
  let res = await fetch(base + state.transcode.url);
  const playlist = await res.text();
  assert.equal(res.status, 200, playlist);
  const extinf = playlist.split('\n').filter((line) => line.startsWith('#EXTINF:')).map((line) => Number(line.slice(8).replace(/,$/, '')));
  await waitFor(() => (app.getPlayerState().durationMs >= 11800 ? true : false), { timeout: 10000, label: 'short HLS probe meta' });
  const segments = session.hls.segments;
  const groups = session.hls.groups;
  assert.ok(segments.length >= 8, `upstream segments=${segments.length}`);
  assert.ok(groups.length >= 2 && groups.length < segments.length, `groups=${groups.length} vs segments=${segments.length}`);
  assert.equal(extinf.length, groups.length);
  assert.equal(session.segmentCount, groups.length);
  // 12 个 1 秒分片 -> 3 个约 4 秒虚拟分片；总时长与原片一致。
  assert.equal(groups.length, 3);
  for (const value of extinf) assert.ok(value >= 3.2 && value <= 5.2, `virtual EXTINF=${value}`);
  assert.ok(Math.abs(extinf.reduce((a, b) => a + b, 0) - 12) <= 0.3);
  const segUrls = playlist.split('\n').filter((line) => line.startsWith(TRANSCODE_PREFIX));
  assert.equal(segUrls.length, groups.length);

  // 按需请求第 2 个虚拟分片：内部并行拉取 4 个上游 1 秒分片并在本地拼接转码，时长约 4 秒。
  const begin = Date.now();
  res = await fetch(base + segUrls[1]);
  assert.equal(res.status, 200);
  const seg1 = Buffer.from(await res.arrayBuffer());
  assert.ok(Date.now() - begin < 30000);
  assert.ok(seg1.length > 1000 && seg1[0] === 0x47);
  const probe = probeTs(seg1, makeTempDir());
  const video = probe.streams.find((stream) => stream.codec_type === 'video');
  assert.equal(video.codec_name, 'h264');
  assert.equal(video.pix_fmt, 'yuv420p');
  assert.ok(video.width === 320 && video.height === 180);
  assert.ok(probe.streams.some((stream) => stream.codec_type === 'audio' && stream.codec_name === 'aac'));
  assert.ok(Number(probe.format.duration) >= 3.3 && Number(probe.format.duration) <= 4.6, `virtual seg1 duration=${probe.format.duration}`);
  assert.ok(Number(probe.format.start_time) >= 5.0 && Number(probe.format.start_time) < 6.7, `virtual seg1 start=${probe.format.start_time}`);
  for (let i = groups[1].first; i < groups[1].last; i += 1) {
    assert.ok(hls.hits.some((hit) => hit.path === `/hls/seg${String(i).padStart(3, '0')}.png`), `应拉取上游分片 ${i}`);
  }
  await app.stopPlayback();
  assert.equal(app.transcode.sessions.size, 0);
});

test('browser-player source: uses transcode HLS, seeds startPosition, falls back to original stream', () => {
  const source = fs.readFileSync(path.join(__dirname, '..', 'public', 'js', 'browser-player.js'), 'utf8');
  assert.match(source, /state\.transcode && state\.transcode\.url/);
  assert.match(source, /this\._loadHls\(transcodeUrl, seq, \{ transcode: true, startPosition: startMs \/ 1000 \}\)/);
  assert.match(source, /_fallbackFromTranscode/);
  assert.match(source, /config\.startPosition = startPosition/);
  assert.match(source, /this\.usingTranscode = false/);
  assert.match(source, /maxBufferLength: 60/);
  assert.match(source, /maxMaxBufferLength: 120/);
});

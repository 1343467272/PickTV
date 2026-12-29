'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const { URL, URLSearchParams } = require('url');
const { App } = require('../src/app');
const { createHttpServer } = require('../src/http-server');
const {
  cleanOrigin, detectPlatform, resolveExternalTarget, externalTargetLabel,
  buildOutplayerUrl, buildAndroidMpvUrl,
} = require('../src/external-player');
const {
  makeTempDir, startManifestServer, writeSourceFixtureConfig, waitFor,
} = require('./helpers');

const HLS_MASTER = '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000\nvariant/playlist.m3u8\n';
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

function startHlsServer() {
  const server = http.createServer((req, res) => {
    const u = new URL(req.url, 'http://localhost');
    if (u.pathname === '/hls/master.m3u8') {
      res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl', 'Content-Length': Buffer.byteLength(HLS_MASTER) });
      res.end(HLS_MASTER);
      return;
    }
    if (u.pathname === '/hls/variant/playlist.m3u8') {
      res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl', 'Content-Length': Buffer.byteLength(HLS_VARIANT) });
      res.end(HLS_VARIANT);
      return;
    }
    if (u.pathname === '/hls/variant/seg0.ts') {
      res.writeHead(200, { 'Content-Type': 'video/mp2t', 'Content-Length': 12 });
      res.end('SEGMENT-DATA');
      return;
    }
    if (u.pathname === '/key.bin') {
      res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Length': 16 });
      res.end('0123456789abcdef');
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
        close: () => new Promise((done) => { try { server.close(() => done()); } catch (e) { done(); } setTimeout(done, 300).unref(); }),
      });
    });
  });
}

const V1_MEDIA = {
  siteKey: 'nodejs_mock', vodId: 'v1', vodName: '测试影片一', flag: '线路一',
  episodeName: '第1集', episodeIndex: 0, kind: 'vod',
};

async function setup(t) {
  const media = await startHlsServer();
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
  return { app, media, dataDir, base };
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

async function playAndWaitDanmaku(app) {
  const state = await app.play(V1_MEDIA);
  const dm = await waitFor(() => {
    const player = app.getState().player;
    return player.danmaku && player.danmaku.status === 'loaded' ? player.danmaku : null;
  }, { label: 'danmaku loaded' });
  return { state, dm };
}

test('external player URL builders: Outplayer x-callback-url and mpv-android intent', () => {
  assert.equal(cleanOrigin('http://192.168.1.2:8095/foo?x=1'), 'http://192.168.1.2:8095');
  assert.equal(cleanOrigin('https://tv.example.com'), 'https://tv.example.com');
  assert.equal(cleanOrigin('ftp://example.com'), '');
  assert.equal(cleanOrigin('javascript:alert(1)'), '');
  assert.equal(cleanOrigin(''), '');

  assert.equal(detectPlatform('android'), 'android');
  assert.equal(detectPlatform('ios'), 'ios');
  assert.equal(detectPlatform('other'), 'other');
  assert.equal(detectPlatform('', 'Mozilla/5.0 (Linux; Android 16; BKO-AN10) AppleWebKit/537.36 Chrome/140 Mobile Safari/537.36'), 'android');
  assert.equal(detectPlatform('', 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1'), 'ios');
  assert.equal(detectPlatform('', 'Mozilla/5.0 (X11; Linux x86_64) Firefox/140.0'), '');
  assert.equal(resolveExternalTarget('android'), 'mpv-android');
  assert.equal(resolveExternalTarget('ios'), 'outplayer');
  assert.equal(resolveExternalTarget('other'), 'copy');
  assert.equal(externalTargetLabel('mpv-android'), 'mpv-android');
  assert.equal(externalTargetLabel('outplayer'), 'Outplayer');

  const stream = 'http://192.168.1.2:8095/api/stream/h1-1/sig/abc';
  const sub = 'http://192.168.1.2:8095/api/danmaku/asset/h1-1/sig/danmaku.ass';
  const ret = 'http://192.168.1.2:8095/?external=return#/player';
  const ios = buildOutplayerUrl({ streamUrl: stream, subtitleUrl: sub, positionMs: 915999, returnUrl: ret });
  assert.ok(ios.startsWith('outplayer://x-callback-url/play?'));
  const iosParams = new URLSearchParams(ios.slice(ios.indexOf('?') + 1));
  assert.equal(iosParams.get('url'), stream);
  assert.equal(iosParams.get('subtitle'), sub);
  assert.equal(iosParams.get('position'), '915');
  assert.equal(iosParams.get('x-success'), ret);
  assert.equal(iosParams.get('x-cancel'), ret);
  assert.equal(iosParams.get('x-error'), ret);
  // 无字幕 / 起播为 0 时不带 subtitle / position 参数
  const iosBare = buildOutplayerUrl({ streamUrl: stream, positionMs: 0, returnUrl: ret });
  const bareParams = new URLSearchParams(iosBare.slice(iosBare.indexOf('?') + 1));
  assert.equal(bareParams.has('subtitle'), false);
  assert.equal(bareParams.has('position'), false);
  assert.equal(bareParams.get('url'), stream);
  assert.throws(() => buildOutplayerUrl({}), /缺少视频流地址/);

  const androidHls = buildAndroidMpvUrl({
    streamUrl: stream, streamType: 'hls', fallbackUrl: 'http://192.168.1.2:8095/?external=fallback#/player',
  });
  assert.equal(
    androidHls,
    'intent://192.168.1.2:8095/api/stream/h1-1/sig/abc#Intent;scheme=http;type=application/vnd.apple.mpegurl;package=is.xyz.mpv;'
      + 'S.browser_fallback_url=http%3A%2F%2F192.168.1.2%3A8095%2F%3Fexternal%3Dfallback%23%2Fplayer;end',
  );
  const androidFile = buildAndroidMpvUrl({ streamUrl: stream, streamType: 'file' });
  assert.equal(
    androidFile,
    'intent://192.168.1.2:8095/api/stream/h1-1/sig/abc#Intent;scheme=http;type=video/mp4;package=is.xyz.mpv;end',
  );
  const androidHttps = buildAndroidMpvUrl({ streamUrl: 'https://tv.example.com:8443/api/stream/t/s/a', streamType: 'flv' });
  assert.match(androidHttps, /^intent:\/\/tv\.example\.com:8443\/api\/stream\/t\/s\/a#Intent;scheme=https;type=video\/mp4;package=is\.xyz\.mpv;end$/);
  // 带起播位置（Int 毫秒）与标题 extra
  const androidResume = buildAndroidMpvUrl({
    streamUrl: stream, streamType: 'mp4', positionMs: 915999, title: '测试影片 · 第1集', fallbackUrl: 'http://192.168.1.2:8095/?external=fallback#/player',
  });
  assert.match(androidResume, /;i\.position=915999;S\.title=/);
  assert.ok(androidResume.includes(encodeURIComponent('测试影片 · 第1集')));
  assert.throws(() => buildAndroidMpvUrl({ streamUrl: 'file:///tmp/a.mp4' }), /仅支持 http\/https/);
});

test('browser mode external handoff: Outplayer + mpv-android URLs, signed stream/ASS assets, external state lifecycle', { timeout: 60000 }, async (t) => {
  const { app, base } = await setup(t);

  // 未开始播放时拒绝交接
  let { res, json } = await postJson(base + '/api/player/external', { platform: 'ios', origin: base });
  assert.equal(res.status, 409);
  assert.match(json.error, /请先开始播放/);

  // ---- iOS 18 → Outplayer ----
  const { state, dm } = await playAndWaitDanmaku(app);
  assert.equal(dm.count, 5);
  ({ res, json } = await postJson(base + '/api/player/external', {
    platform: 'ios', origin: base, positionMs: 4200,
  }));
  assert.equal(res.status, 200);
  assert.equal(json.platform, 'ios');
  assert.equal(json.target, 'outplayer');
  assert.equal(json.label, 'Outplayer');
  assert.equal(json.streamUrl, base + state.url);
  assert.equal(json.positionMs, 4200);
  assert.ok(json.launchUrl.startsWith('outplayer://x-callback-url/play?'));
  const params = new URLSearchParams(json.launchUrl.slice(json.launchUrl.indexOf('?') + 1));
  assert.equal(params.get('url'), json.streamUrl);
  assert.equal(params.get('position'), '4');
  assert.equal(params.get('subtitle'), json.subtitleUrl);
  assert.equal(params.get('x-success'), `${base}/?external=return#/player`);
  assert.equal(params.get('x-error'), `${base}/?external=return#/player`);
  assert.match(json.subtitleUrl, /\/api\/danmaku\/asset\//);
  assert.match(json.subtitleUrl.replace(base, ''), /\/danmaku\.ass$/);
  assert.equal(json.player.external.active, true);
  assert.equal(json.player.external.label, 'Outplayer');
  assert.equal(json.player.external.startPositionMs, 4200);
  assert.equal(json.player.status, 'playing');
  assert.equal(json.player.paused, false);

  // 外置播放期间：弹幕 ASS 可经签名地址拉取（Outplayer 的 subtitle 参数）
  res = await fetch(json.subtitleUrl);
  assert.equal(res.status, 200);
  assert.match(res.headers.get('content-type'), /text\/x-ssa/);
  assert.equal(res.headers.get('x-content-type-options'), 'nosniff');
  const ass = await res.text();
  assert.match(ass, /^\[Script Info\]/);
  assert.match(ass, /Dialogue:/);
  assert.match(ass, /Danmaku/);
  // HEAD 也可用；篡改签名 / 资源名被拒绝
  res = await fetch(json.subtitleUrl, { method: 'HEAD' });
  assert.equal(res.status, 200);
  assert.equal((await res.text()).length, 0);
  const assetParts = json.subtitleUrl.replace(base, '').split('/');
  const tamperedAsset = assetParts.slice(0, 5).concat(['A'.repeat(24)], assetParts.slice(6)).join('/');
  res = await fetch(base + tamperedAsset);
  assert.equal(res.status, 403);
  res = await fetch(base + assetParts.slice(0, 6).concat(['other.ass']).join('/'));
  assert.equal(res.status, 403);
  // 签名流地址（绝对地址）可直接拉取，HLS 列表仍被重写为同源签名代理
  res = await fetch(json.streamUrl);
  assert.equal(res.status, 200);
  assert.match(await res.text(), /#EXTM3U/);

  // 外置播放期间服务端时钟不设 5 秒上限：持续按墙钟推进（历史/返回进度不会卡住）
  app.player._clockAt = Date.now() - 30000;
  const advanced = await (await fetch(base + '/api/state')).json();
  assert.ok(advanced.player.positionMs >= 4200 + 29000, `external clock should keep advancing past 5s, got ${advanced.player.positionMs}`);
  app.player._clockAt = Date.now();

  // 外置播放期间忽略浏览器残留上报，并拦截网页端播控
  await new Promise((resolve) => setTimeout(resolve, 120));
  ({ res, json } = await postJson(base + '/api/player/report', {
    playToken: state.playToken, reportSeq: 9, positionMs: 1000, paused: true, status: 'paused',
  }));
  assert.equal(res.status, 200);
  assert.equal(json.external.active, true);
  assert.equal(json.status, 'playing');
  assert.equal(json.paused, false);
  assert.ok(json.positionMs >= 4200, 'position extrapolates while external app plays');
  for (const [action, body] of [['pause', {}], ['seek', { positionMs: 1000 }], ['volume', { volume: 10 }], ['next', {}], ['fullscreen', { fullscreen: true }]]) {
    const out = await postJson(base + `/api/player/${action}`, body);
    assert.equal(out.res.status, 409, `${action} should be blocked while external player is active`);
    assert.match(out.json.error, /外置 mpv 播放/);
  }

  // 从外置 App 返回网页：结束外置状态并停在进度上（可由 x-success 回传位置）
  let ended = await postJson(base + '/api/player/external/end', { positionMs: 6543, durationMs: 22000 });
  assert.equal(ended.res.status, 200);
  assert.equal(ended.json.external, null);
  assert.equal(ended.json.status, 'paused');
  assert.equal(ended.json.paused, true);
  assert.equal(ended.json.positionMs, 6543);
  assert.equal(ended.json.durationMs, 22000);
  assert.equal(ended.json.hasNext, true);
  assert.equal(ended.json.hasPrev, false);
  // x-success 回址晚于 visibilitychange 结束时：允许按回传 position 补正刚结束的外置会话
  let late = await postJson(base + '/api/player/external/end', {
    playToken: state.playToken, positionMs: 7777, durationMs: 22000,
  });
  assert.equal(late.res.status, 200);
  assert.equal(late.json.external, null);
  assert.equal(late.json.positionMs, 7777);
  const stale = await postJson(base + '/api/player/external/end', {
    playToken: 'wrong-token', positionMs: 8888,
  });
  assert.equal(stale.json.positionMs, 7777);
  // 回到网页播放后恢复正常上报与播控
  const paused = await postJson(base + '/api/player/pause', {});
  assert.equal(paused.res.status, 200);
  assert.equal(paused.json.status, 'paused');
  ({ res, json } = await postJson(base + '/api/player/report', {
    playToken: state.playToken, reportSeq: 12, positionMs: 7000, paused: true, status: 'paused',
  }));
  assert.equal(res.status, 200);
  assert.equal(json.positionMs, 7000);
  // 无 positionMs 时按外推进度结束
  ({ res, json } = await postJson(base + '/api/player/external', { platform: 'ios', origin: base }));
  assert.equal(res.status, 200);
  assert.equal(json.player.external.active, true);
  await new Promise((resolve) => setTimeout(resolve, 80));
  ended = await postJson(base + '/api/player/external/end', {});
  assert.equal(ended.res.status, 200);
  assert.equal(ended.json.external, null);
  assert.ok(ended.json.positionMs >= 7000 && ended.json.positionMs < 9000, `unexpected end position ${ended.json.positionMs}`);

  // ---- Android 16 → mpv-android（origin 由请求 Host 推断） ----
  await app.stopPlayback();
  const second = await playAndWaitDanmaku(app);
  ({ res, json } = await postJson(base + '/api/player/external', { platform: 'android' }));
  assert.equal(res.status, 200);
  assert.equal(json.platform, 'android');
  assert.equal(json.target, 'mpv-android');
  assert.equal(json.label, 'mpv-android');
  assert.equal(json.origin, base);
  assert.equal(json.streamUrl, base + second.state.url);
  const u = new URL(base);
  assert.ok(json.player.external.startPositionMs > 0, 'Android 交接带入当前起播位置');
  assert.equal(
    json.launchUrl,
    `intent://${u.host}${second.state.url}#Intent;scheme=http;type=application/vnd.apple.mpegurl;package=is.xyz.mpv;`
      + `S.browser_fallback_url=${encodeURIComponent(`${base}/?external=fallback#/player`)};`
      + `i.position=${json.player.external.startPositionMs};S.title=${encodeURIComponent(json.title)};end`,
  );
  assert.equal(json.player.external.active, true);
  assert.equal(json.player.external.target, 'mpv-android');
  // Android 的签名流地址与弹幕 ASS 同样可直接访问
  res = await fetch(json.streamUrl);
  assert.equal(res.status, 200);
  res = await fetch(json.subtitleUrl);
  assert.equal(res.status, 200);
  assert.match(await res.text(), /Dialogue:/);
  await postJson(base + '/api/player/external/end', {});

  // ---- 其他平台：只返回地址，不进入外置状态 ----
  ({ res, json } = await postJson(base + '/api/player/external', { platform: 'other', origin: base }));
  assert.equal(res.status, 200);
  assert.equal(json.target, 'copy');
  assert.equal(json.launchUrl, '');
  assert.ok(json.streamUrl.startsWith(base + '/api/stream/'));
  assert.equal(json.player.external || null, null);
  assert.match(json.subtitleUrl, /danmaku\.ass$/);

  // ---- 设置开关：关闭「外置 mpv 播放」后拒绝交接，重新开启后恢复 ----
  app.updateSettings({ playback: { externalMpv: false } });
  ({ res, json } = await postJson(base + '/api/player/external', { platform: 'ios', origin: base }));
  assert.equal(res.status, 409);
  assert.match(json.error, /外置 mpv 播放已在设置中关闭/);
  assert.equal(app.getState().player.external || null, null);
  app.updateSettings({ playback: { externalMpv: true } });
  ({ res, json } = await postJson(base + '/api/player/external', { platform: 'other', origin: base }));
  assert.equal(res.status, 200);
  assert.equal(json.target, 'copy');

  // 停止播放后：外置资源地址随播放会话失效
  await app.stopPlayback();
  res = await fetch(json.subtitleUrl);
  assert.equal(res.status, 410);
  res = await fetch(json.streamUrl);
  assert.equal(res.status, 410);

  // 跟随一起看时不能把播放交给外置 App；平台缺失 / origin 非法返回 400
  ({ res, json } = await postJson(base + '/api/player/external', { platform: '', origin: base }));
  assert.equal(res.status, 400);
  ({ res, json } = await postJson(base + '/api/player/external', { platform: 'ios', origin: 'ftp://bad' }));
  assert.equal(res.status, 400);
});

test('external handoff is rejected in native mpv playback mode', async (t) => {
  const dataDir = makeTempDir();
  const app = new App({ dataDir, playbackMode: 'mpv', danmakuHttp: { async call() { throw new Error('offline'); } } });
  t.after(async () => { try { await app.stop(); } catch (e) { /* ignore */ } });
  await assert.rejects(
    () => app.externalPlayerHandoff({ platform: 'ios', origin: 'http://127.0.0.1:8095' }),
    /仅支持 Docker/,
  );
});

test('frontend exposes external mpv playback controls, overlay and return sync', () => {
  const root = path.join(__dirname, '..', 'public');
  const appJs = fs.readFileSync(path.join(root, 'js', 'app.js'), 'utf8');
  const bpJs = fs.readFileSync(path.join(root, 'js', 'browser-player.js'), 'utf8');
  const css = fs.readFileSync(path.join(root, 'style.css'), 'utf8');
  const publicCss = css;
  // 播放页入口：控制条外置按钮 + 快捷操作按钮
  assert.match(appJs, /id="pl-external"/);
  assert.match(appJs, /js-open-external/);
  assert.match(appJs, /bind\('#pl-external', 'click', \(\) => openExternalPlayer\(\)\)/);
  assert.match(appJs, /\/api\/player\/external/);
  // 覆盖层与返回同步
  assert.match(appJs, /function externalStageHtml/);
  assert.match(appJs, /pl-ext-reopen/);
  assert.match(appJs, /pl-ext-copy/);
  assert.match(appJs, /pl-ext-return/);
  assert.match(appJs, /finishExternalPlayback/);
  assert.match(appJs, /\/api\/player\/external\/end/);
  assert.match(appJs, /parseExternalReturnParams/);
  assert.match(appJs, /x-success|\?external=return/);
  assert.match(appJs, /visibilitychange/);
  assert.match(appJs, /scheduleExternalReturnFinish/);
  assert.match(appJs, /applyExternalReturnProgress/);
  assert.match(appJs, /playToken: player\.playToken/);
  assert.match(appJs, /handoff\b|handleExternalUrlFlags/);
  assert.match(appJs, /outplayer|Outplayer/);
  assert.match(appJs, /mpv-android/);
  assert.match(appJs, /function detectClientPlatform/);
  // 外置 mpv 播放开关：设置页复选框 + 播放页条件显示 + 服务端拒绝
  assert.match(appJs, /id="set-external-mpv"/);
  assert.match(appJs, /set-external-save/);
  assert.match(appJs, /function externalMpvEnabled/);
  assert.match(appJs, /const externalActionVisible = !!\(headless && externalAllowed && !externalOnly\)/);
  assert.match(appJs, /playback: \{ externalMpv:/);
  // 外置 mpv 模式：开关开启 + 手机浏览器时起播/切集自动交给外置 App，不挂载浏览器解码
  assert.match(appJs, /function shouldUseExternalOnly/);
  assert.match(appJs, /function isExternalOnlyPlayer/);
  assert.match(appJs, /function maybeAutoStartExternal/);
  assert.match(appJs, /function externalStandbyStageHtml/);
  assert.match(appJs, /browserPlayer\.suspendLocal\(\)/);
  assert.match(appJs, /await openExternalPlayer\(\);/);
  assert.match(appJs, /switchToBrowserPlayback/);
  assert.match(appJs, /pl-ext-browser/);
  assert.match(publicCss, /\.external-stage-standby|\.external-stage\b/);
  // 浏览器播放器在 external.active 时停止本地解码，且能提供当前本地进度
  assert.match(bpJs, /state\.external && state\.external\.active/);
  assert.match(bpJs, /currentPositionMs\(\)/);
  // 播放页外置覆盖层样式（含手机窄屏适配）
  assert.match(css, /\.external-stage\b/);
  assert.match(css, /\.player-card\.has-stage \.external-stage/);
});

'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { App } = require('../src/app');
const { createHttpServer } = require('../src/http-server');
const {
  makeTempDir, startManifestServer, ensureSampleVideos, writeSourceFixtureConfig, waitFor,
} = require('./helpers');

async function setupApp(t, { mpvExtraArgs = '--vo=null\n--ao=null' } = {}) {
  const mediaDir = ensureSampleVideos();
  const manifest = await startManifestServer();
  manifest.serveMedia('/media/sample10-long.mp4', path.join(mediaDir, 'sample10-long.mp4'));
  manifest.serveMedia('/media/short10.mp4', path.join(mediaDir, 'short10.mp4'));
  const dataDir = makeTempDir();
  const app = new App({ dataDir, danmakuHttp: { async call() { throw new Error('测试环境禁止访问外网弹幕源'); } } });
  app.updateSettings({
    mpv: { extraArgs: mpvExtraArgs },
    party: { nickname: '测试用户' },
    // 离线测试：把安卓默认弹幕源/兜底节点覆盖为立即失败的本地地址并关闭 360kan，走点播源弹幕接口路径
    danmaku: { apiServers: 'http://127.0.0.1:1/api', fallbackServers: 'http://127.0.0.1:1/fb', autoSearchAssociate: false },
  });
  t.after(async () => {
    try { await app.stop(); } catch (e) { /* ignore */ }
    await manifest.close();
  });
  await app.addSource(manifest.url, true);
  writeSourceFixtureConfig(dataDir, {
    mediaUrl: `${manifest.mediaBase}/media/sample10-long.mp4`,
    mediaFile: path.join(mediaDir, 'sample10-long.mp4'),
  });
  return { app, manifest, dataDir, mediaDir };
}

function setShortMedia(dataDir, manifest, mediaDir) {
  writeSourceFixtureConfig(dataDir, {
    mediaUrl: `${manifest.mediaBase}/media/short10.mp4`,
    mediaFile: path.join(mediaDir, 'short10.mp4'),
  });
}

test('App + HTTP API: sources, browse, search, settings, library, danmaku API, proxy, SSE', { timeout: 60000 }, async (t) => {
  const { app, manifest } = await setupApp(t);
  const server = createHttpServer(app, { publicDir: path.join(__dirname, '..', 'public') });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  t.after(() => new Promise((resolve) => {
    try { if (server.closeAllConnections) server.closeAllConnections(); } catch (e) { /* ignore */ }
    server.close(resolve);
  }));

  const api = async (method, pathname, body) => {
    const res = await fetch(base + pathname, {
      method,
      headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const text = await res.text();
    let json = null;
    try { json = JSON.parse(text); } catch (e) { /* ignore */ }
    return { status: res.status, json, text, headers: res.headers };
  };

  let res = await api('GET', '/api/health');
  assert.equal(res.status, 200);
  assert.equal(res.json.ok, true);

  res = await api('GET', '/api/state');
  assert.equal(res.status, 200);
  assert.equal(res.json.version, '1.0.0');
  assert.equal(res.json.source.status.state, 'running');
  assert.equal(res.json.source.sites.length, 4);
  assert.equal(res.json.player.status, 'idle');
  assert.equal(res.json.party.joined, false);
  assert.equal(res.json.mpv.available, true);
  assert.equal(res.json.settings.mpv.extraArgs, '--vo=null\n--ao=null');
  assert.equal(res.json.settings.party.deviceId, undefined);

  res = await api('GET', '/api/sites?kind=vod');
  assert.deepEqual(res.json.sites.map((s) => s.key), ['nodejs_mock', 'nodejs_baseset']);
  res = await api('GET', '/api/sites?kind=live');
  assert.deepEqual(res.json.sites.map((s) => s.key), ['nodejs_mocklive']);

  res = await api('POST', '/api/home', { siteKey: 'nodejs_mock' });
  assert.equal(res.status, 200);
  assert.equal(res.json.classes.length, 2);
  assert.equal(res.json.list.length, 3);
  assert.ok(res.json.list[0].vod_pic.startsWith('/imageProxy?'));
  assert.equal(res.json.list[0].vod_pic_raw.startsWith('http://127.0.0.1:'), true);

  res = await api('POST', '/api/category', { siteKey: 'nodejs_mock', tid: '1', page: 1, filter: true, extend: { year: '2025' } });
  assert.equal(res.status, 200);
  assert.equal(res.json.list.length, 2);
  assert.equal(res.json.list[0].vod_remarks, 'cat:1:true:{"year":"2025"}');

  res = await api('POST', '/api/detail', { siteKey: 'nodejs_mock', id: 'v1' });
  assert.equal(res.status, 200);
  assert.equal(res.json.vod.vod_name, '测试影片一');
  assert.equal(res.json.flags.length, 2);
  assert.equal(res.json.flags[0].episodes.length, 3);
  assert.equal(res.json.siteName, '测试点播');

  // 空线路详情不缓存，且播放遇到空线路会强制 fresh 重试一次
  res = await api('POST', '/api/detail', { siteKey: 'nodejs_mock', id: 'flaky' });
  assert.equal(res.status, 200);
  assert.equal(res.json.flags.length, 0);
  res = await api('POST', '/api/detail', { siteKey: 'nodejs_mock', id: 'flaky' });
  assert.equal(res.status, 200);
  assert.equal(res.json.flags.length, 1);
  assert.equal(res.json.flags[0].name, '夸克原画');
  const flakyPlay = await app._resolveMedia({
    siteKey: 'nodejs_mock', vodId: 'flakyPlay', flag: '夸克原画', episodeName: '第1集', episodeIndex: 0,
  });
  assert.equal(flakyPlay.flagName, '夸克原画');
  assert.equal(flakyPlay.url, `${manifest.mediaBase}/media/sample10-long.mp4`);

  res = await api('POST', '/api/search', { key: '测试', quick: false });
  assert.equal(res.status, 200);
  assert.equal(res.json.results.length, 1);
  assert.equal(res.json.results[0].siteKey, 'nodejs_mock');
  assert.equal(res.json.results[0].list.length, 2);
  res = await api('POST', '/api/search', { key: '测试', siteKey: 'nodejs_mock' });
  assert.equal(res.json.results.length, 1);
  assert.equal(res.json.results[0].list[0].vod_remarks, 'quick:false');
  res = await api('POST', '/api/search', { key: '' });
  assert.equal(res.status, 400);

  // Streaming aggregate search (NDJSON): start → site → done, mirrors Android progressive results
  const streamRes = await fetch(base + '/api/search/stream', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ key: '测试', quick: false }),
  });
  assert.equal(streamRes.status, 200);
  assert.match(streamRes.headers.get('content-type') || '', /ndjson/);
  const streamEvents = (await streamRes.text()).trim().split('\n').map((line) => JSON.parse(line));
  assert.equal(streamEvents[0].type, 'start');
  assert.equal(streamEvents[0].total, 1);
  const siteEvent = streamEvents.find((evt) => evt.type === 'site');
  assert.ok(siteEvent);
  assert.equal(siteEvent.result.siteKey, 'nodejs_mock');
  assert.equal(siteEvent.result.list.length, 2);
  assert.equal(siteEvent.completed, 1);
  assert.equal(siteEvent.total, 1);
  const doneEvent = streamEvents[streamEvents.length - 1];
  assert.equal(doneEvent.type, 'done');
  assert.equal(doneEvent.totalSites, 1);
  assert.equal(doneEvent.completed, 1);
  assert.equal(doneEvent.hitSites, 1);
  assert.equal(doneEvent.hits, 2);
  res = await api('POST', '/api/search/stream', { key: '' });
  assert.equal(res.status, 400);

  // Play through the HTTP API (real mpv, real 10-bit decode)
  res = await api('POST', '/api/play', {
    siteKey: 'nodejs_mock', vodId: 'v1', vodName: '测试影片一', vodPic: '/x', flag: '线路一', episodeName: '第1集', episodeIndex: 0,
  });
  assert.equal(res.status, 200);
  assert.equal(res.json.status, 'playing');
  assert.match(res.json.video.pixelFormat, /yuv420p10|p010/);
  assert.equal(res.json.media.episodeName, '第1集');
  assert.equal(res.json.media.party.siteKey, 'nodejs_mock');

  res = await api('POST', '/api/player/sub', { url: `${manifest.mediaBase}/sub.srt`, title: '测试外挂字幕' });
  assert.equal(res.status, 200);
  assert.ok(res.json.tracks.sub.some((track) => track.title === '测试外挂字幕' && track.external));
  res = await api('POST', '/api/player/sub', { url: 'ftp://example.com/a.srt', title: 'bad' });
  assert.equal(res.status, 400);

  res = await api('POST', '/api/player/pause');
  assert.equal(res.status, 200);
  assert.equal(res.json.paused, true);
  res = await api('POST', '/api/player/resume');
  assert.equal(res.json.paused, false);
  res = await api('POST', '/api/player/seek', { positionMs: 2000 });
  assert.ok(res.json.positionMs >= 2000);
  res = await api('POST', '/api/player/seek-by', { deltaMs: 500 });
  assert.ok(res.json.positionMs >= 2500);
  res = await api('POST', '/api/player/speed', { speed: 1.25 });
  assert.equal(res.json.speed, 1.25);
  res = await api('POST', '/api/player/volume', { volume: 80 });
  assert.equal(res.json.volume, 80);
  res = await api('POST', '/api/player/mute', { muted: true });
  assert.equal(res.json.muted, true);
  res = await api('POST', '/api/player/fullscreen', { fullscreen: true });
  assert.equal(res.json.fullscreen, true);
  res = await api('POST', '/api/player/fullscreen', { fullscreen: false });
  assert.equal(res.json.fullscreen, false);
  res = await api('POST', '/api/player/fullscreen', { fullscreen: false });

  res = await api('GET', '/api/history');
  assert.equal(res.status, 200);
  assert.equal(res.json.items.length, 1);
  assert.equal(res.json.items[0].id, 'nodejs_mock|v1');
  assert.equal(res.json.items[0].episodeName, '第1集');
  assert.ok(res.json.items[0].positionMs >= 2000);
  assert.equal(res.json.items[0].vodPic, '/imageProxy?url=' + encodeURIComponent('https://img.example/v1.jpg'));

  res = await api('POST', '/api/keeps/toggle', {
    siteKey: 'nodejs_mock', siteName: '测试点播', vodId: 'v1', vodName: '测试影片一', vodPic: '/imageProxy?url=x', remarks: '测试备注',
  });
  assert.equal(res.json.active, true);
  assert.equal(res.json.items.length, 1);
  res = await api('GET', '/api/keeps');
  assert.equal(res.json.items.length, 1);
  res = await api('POST', '/api/keeps/toggle', { siteKey: 'nodejs_mock', vodId: 'v1', vodName: '测试影片一' });
  assert.equal(res.json.active, false);
  res = await api('POST', '/api/keeps/toggle', { siteKey: 'nodejs_mock', vodId: 'v1', vodName: '测试影片一' });
  assert.equal(res.json.items.length, 1);
  res = await api('POST', '/api/keeps/remove', { id: 'nodejs_mock|v1' });
  assert.equal(res.json.items.length, 0);

  res = await api('GET', '/api/settings');
  assert.equal(res.json.settings.playback.autoNext, true);
  res = await api('PUT', '/api/settings', { danmaku: { enabled: false }, playback: { autoNext: false } });
  assert.equal(res.status, 200);
  assert.equal(res.json.settings.danmaku.enabled, false);
  assert.equal(res.json.settings.playback.autoNext, false);
  assert.equal(res.json.settings.party.nickname, '测试用户');
  res = await api('PUT', '/api/settings', { mpv: { hwdec: 'bogus' } });
  assert.equal(res.status, 400);
  res = await api('PUT', '/api/settings', { danmaku: { enabled: true }, playback: { autoNext: true } });

  // Danmaku API
  res = await api('POST', '/api/danmaku/search', { keyword: '测试' });
  assert.equal(res.status, 200);
  assert.equal(res.json.items.length, 2);
  assert.equal(res.json.items[0].id, 'anime1');
  res = await api('POST', '/api/danmaku/episodes', { animeId: 'anime1' });
  assert.equal(res.json.episodes.length, 2);
  assert.equal(res.json.episodes[0].key, 'ep1');
  res = await api('POST', '/api/danmaku/disable');
  assert.equal(res.json.state.status, 'off');
  res = await api('POST', '/api/danmaku/search', { keyword: '报错' });
  assert.equal(res.status, 502);
  assert.match(res.json.error, /弹幕搜索失败/);

  // Library: history remove
  res = await api('POST', '/api/history/remove', { id: 'nodejs_mock|v1' });
  assert.equal(res.json.items.length, 0);

  // Node source reverse proxy: config center, API, image proxy, spider stream
  res = await api('GET', '/website');
  assert.equal(res.status, 200);
  assert.match(res.text, /配置中心/);
  res = await api('GET', '/website/api/ping');
  assert.equal(res.json.ok, true);
  res = await api('GET', '/imageProxy?url=x');
  assert.equal(res.status, 200);
  assert.equal(res.headers.get('content-type'), 'image/png');
  res = await api('GET', '/spider/mock/3/proxy/stream');
  assert.equal(res.status, 200);
  assert.equal(res.headers.get('content-type'), 'video/mp4');

  // SSE initial bootstrap event
  const controller = new AbortController();
  const sseRes = await fetch(base + '/api/events', { signal: controller.signal });
  assert.equal(sseRes.status, 200);
  assert.match(sseRes.headers.get('content-type'), /text\/event-stream/);
  const reader = sseRes.body.getReader();
  const decoder = new TextDecoder();
  let sseText = '';
  const deadline = Date.now() + 5000;
  while (Date.now() < deadline && !sseText.includes('"type":"bootstrap"')) {
    const { value, done } = await reader.read();
    if (done) break;
    sseText += decoder.decode(value, { stream: true });
  }
  assert.match(sseText, /"type":"bootstrap"/);
  controller.abort();
  await reader.cancel().catch(() => {});

  // Stop playback via API and verify errors
  res = await api('POST', '/api/player/stop');
  assert.equal(res.status, 200);
  assert.equal(res.json.status, 'idle');
  res = await api('POST', '/api/home', { siteKey: 'nope' });
  assert.equal(res.status, 404);
  res = await api('POST', '/api/play', { siteKey: 'nodejs_mock', vodId: 'emptymsg', flag: '默认', episodeName: '正片', episodeIndex: 0 });
  assert.equal(res.status, 502);
  assert.match(res.json.error, /需要登录网盘/);
  res = await api('POST', '/api/sources', { url: 'https://example.com/a.js.md5' });
  assert.equal(res.status, 400);
  assert.match(res.json.error, /信任/);
  res = await api('GET', '/api/does-not-exist');
  assert.equal(res.status, 404);
  res = await api('POST', '/api/nope', {});
  assert.equal(res.status, 404);
});

test('App playback: mpv 10bit decode, danmaku ASS, controls, next/prev, history resume', { timeout: 90000 }, async (t) => {
  const { app, manifest } = await setupApp(t);

  const played = await app.play({
    siteKey: 'nodejs_mock', vodId: 'v1', vodName: '测试影片一', vodPic: '/imageProxy?url=x',
    flag: '线路一', episodeName: '第1集', episodeIndex: 0,
  });
  assert.equal(played.status, 'playing');
  assert.equal(played.paused, false);
  assert.equal(played.media.vodId, 'v1');
  assert.equal(played.media.flag, '线路一');
  assert.equal(played.media.episodeName, '第1集');
  assert.equal(played.media.episodeIndex, 0);
  assert.equal(played.url, `${manifest.mediaBase}/media/sample10-long.mp4`);
  assert.equal(played.title, '测试影片一 · 第1集');
  assert.equal(played.subs.length, 1);
  assert.equal(played.subs[0].name, '中文字幕');
  assert.equal(played.durationMs > 20000 && played.durationMs < 24000, true);
  assert.match(played.video.pixelFormat, /yuv420p10|p010/);
  assert.equal(played.video.width, 320);
  assert.equal(played.video.height, 240);
  assert.equal(played.video.codec, 'hevc');
  assert.equal(typeof played.video.hwdec, 'string');
  assert.equal(played.tracks.video.length, 1);
  assert.equal(played.tracks.video[0].codec, 'hevc');
  assert.equal(played.media.party.siteKey, 'nodejs_mock');
  assert.equal(played.media.party.vodPic, `http://127.0.0.1:${app.sourceManager.getActivePort()}/imageProxy?url=` + encodeURIComponent('https://img.example/v1.jpg'));

  // Danmaku auto-loaded from node source and attached as mpv subtitle track
  const dm = await waitFor(() => {
    const st = app.getPlayerState();
    return st.danmaku.status === 'loaded' ? st : null;
  }, { label: 'auto danmaku loaded' });
  assert.equal(dm.danmaku.count, 5);
  assert.equal(dm.danmaku.source, 'auto');
  assert.equal(dm.danmaku.name, '测试影片一 第1集');
  const subTrack = app.player.getState().tracks.sub.find((track) => track.title === '弹幕');
  assert.ok(subTrack, 'danmaku subtitle track should exist');
  assert.equal(subTrack.external, true);
  assert.equal(subTrack.selected, true);
  assert.equal(dm.danmaku.trackId, subTrack.id);
  const assFiles = fs.readdirSync(path.join(app.dataDir, 'danmaku'));
  assert.ok(assFiles.some((name) => name.endsWith('.ass')));
  const assText = fs.readFileSync(path.join(app.dataDir, 'danmaku', assFiles[0]), 'utf8');
  assert.match(assText, /\[Events\]/);
  assert.match(assText, /\\move\(1920,/);
  // 外挂字幕与弹幕同屏时，弹幕可能位于副字幕轨；副字幕也必须保留 ASS 原始样式。
  assert.match(String(await app.player.session.getProperty('secondary-sub-ass-override')), /^(no|false)$/i);

  // Controls
  let state = await app.control('pause');
  assert.equal(state.paused, true);
  assert.equal(app.getPlayerState().status, 'paused');
  state = await app.control('resume');
  assert.equal(state.paused, false);
  state = await app.control('seek', { positionMs: 1200 });
  await waitFor(() => app.player.getState().positionMs >= 1200, { label: 'seek position' });
  state = await app.control('seekBy', { deltaMs: 600 });
  await waitFor(() => app.player.getState().positionMs >= 1800, { label: 'seekBy position' });
  state = await app.control('speed', { speed: 1.5 });
  assert.equal(state.speed, 1.5);
  state = await app.control('speed', { speed: 1 });
  state = await app.control('volume', { volume: 150 });
  assert.equal(state.volume, 150);
  state = await app.control('mute', { muted: true });
  assert.equal(state.muted, true);
  state = await app.control('mute', { muted: false });
  state = await app.control('fullscreen', { fullscreen: true });
  assert.equal(state.fullscreen, true);
  state = await app.control('fullscreen', { fullscreen: false });
  state = await app.control('track', { kind: 'sub', id: 'no' });
  assert.equal(app.player.getState().tracks.sub.every((track) => !track.selected), true);
  state = await app.control('track', { kind: 'sub', id: subTrack.id });
  assert.equal(app.player.getState().tracks.sub.find((track) => track.id === subTrack.id).selected, true);
  await assert.rejects(() => app.control('bogus'), /不支持的播放控制/);

  // History saved with accurate position, metadata, and poster
  await app._saveHistoryNow();
  let history = app.getHistory().items;
  assert.equal(history.length, 1);
  assert.equal(history[0].id, 'nodejs_mock|v1');
  assert.equal(history[0].vodName, '测试影片一');
  assert.equal(history[0].flag, '线路一');
  assert.equal(history[0].episodeName, '第1集');
  assert.equal(history[0].episodeIndex, 0);
  assert.equal(history[0].siteName, '测试点播');
  assert.ok(history[0].positionMs >= 1800);
  assert.ok(history[0].durationMs > 20000);
  assert.ok(history[0].vodPic.startsWith('/imageProxy?'));
  assert.equal(history[0].remarks, '测试备注');
  assert.equal(history[0].typeName, '电影');

  // Next episode (loopback proxy URL rewritten to active source port)
  await app.control('next');
  const ep2 = await waitFor(() => {
    const st = app.getPlayerState();
    return st.media && st.media.episodeIndex === 1 && st.status === 'playing' ? st : null;
  }, { label: 'next episode' });
  assert.equal(ep2.media.episodeName, '第2集');
  assert.equal(ep2.url, `http://127.0.0.1:${app.sourceManager.getActivePort()}/spider/mock/3/proxy/stream?x=1`);
  assert.match(ep2.video.pixelFormat, /yuv420p10|p010/);
  await waitFor(() => app.getPlayerState().danmaku.status === 'loaded' && app.getPlayerState().danmaku.name === '测试影片一 第2集', { label: 'ep2 danmaku' });
  assert.equal(app.getPlayerState().danmaku.count, 1);
  await app._saveHistoryNow();
  history = app.getHistory().items;
  assert.equal(history.length, 1);
  assert.equal(history[0].episodeName, '第2集');
  assert.equal(history[0].episodeIndex, 1);

  // Prev back to episode 1
  await app.control('prev');
  const back = await waitFor(() => {
    const st = app.getPlayerState();
    return st.media && st.media.episodeIndex === 0 && st.status === 'playing' ? st : null;
  }, { label: 'prev episode' });
  assert.equal(back.media.episodeName, '第1集');

  // Prev at first episode returns null and stays
  const boundary = await app.control('prev');
  assert.equal(boundary, null);
  assert.equal(app.getPlayerState().media.episodeIndex, 0);

  // Keep toggle via app
  const detail = await app.detail({ siteKey: 'nodejs_mock', id: 'v1' });
  let keep = app.toggleKeep({
    siteKey: 'nodejs_mock', siteName: '测试点播', vodId: 'v1', vodName: detail.vod.vod_name,
    vodPic: detail.vod.vod_pic, remarks: detail.vod.vod_remarks, typeName: detail.vod.type_name,
  });
  assert.equal(keep.active, true);
  assert.equal(keep.items[0].vodPic, '/imageProxy?url=' + encodeURIComponent('https://img.example/v1.jpg'));
  keep = app.toggleKeep({ siteKey: 'nodejs_mock', vodId: 'v1', vodName: '测试影片一' });
  assert.equal(keep.active, false);
  keep = app.toggleKeep({ siteKey: 'nodejs_mock', vodId: 'v1', vodName: '测试影片一' });
  assert.equal(keep.items.length, 1);
  assert.equal(app.removeKeep('nodejs_mock|v1').items.length, 0);

  // Resume position from history
  await app.control('seek', { positionMs: 8000 });
  await waitFor(() => app.player.getState().positionMs >= 8000, { label: 'seek 8000' });
  await app._saveHistoryNow();
  assert.ok(app.getHistory().items[0].positionMs >= 8000);
  const v2 = await app.play({ siteKey: 'nodejs_mock', vodId: 'v2', flag: '默认', episodeName: '正片', episodeIndex: 0 });
  assert.equal(v2.media.vodId, 'v2');
  assert.equal(v2.media.episodeName, '正片');
  const resumed = await app.play({ siteKey: 'nodejs_mock', vodId: 'v1', flag: '线路一', episodeName: '第1集', episodeIndex: 0 });
  assert.ok(resumed.positionMs >= 7500, 'expected resume position, got ' + resumed.positionMs);
  assert.ok(resumed.positionMs < 10000, 'expected resume position near 8000, got ' + resumed.positionMs);

  // Resume disabled → starts from beginning
  app.updateSettings({ playback: { resume: false } });
  await app.play({ siteKey: 'nodejs_mock', vodId: 'v2', flag: '默认', episodeName: '正片', episodeIndex: 0 });
  const fresh = await app.play({ siteKey: 'nodejs_mock', vodId: 'v1', flag: '线路一', episodeName: '第1集', episodeIndex: 0 });
  assert.ok(fresh.positionMs < 2000, 'expected start from beginning, got ' + fresh.positionMs);

  // Stop playback keeps history
  await app.control('stop');
  assert.equal(app.getPlayerState().status, 'idle');
  assert.equal(app.current, null);
  assert.equal(app.getPlayerState().media, null);
  assert.ok(app.getHistory().items.length >= 1);
});

test('App playback: 打开视频、切集自动全屏开关默认关闭，开启后 mpv 起播/切集/直链自动全屏', { timeout: 60000 }, async (t) => {
  const { app, manifest } = await setupApp(t);
  assert.equal(app.settings.get().playback.autoFullscreen, false, '默认关闭');

  const first = await app.play({
    siteKey: 'nodejs_mock', vodId: 'v1', flag: '线路一', episodeName: '第1集', episodeIndex: 0,
  });
  assert.equal(first.fullscreen, false, '关闭时起播不进入全屏');

  app.updateSettings({ playback: { autoFullscreen: true } });
  const second = await app.play({
    siteKey: 'nodejs_mock', vodId: 'v1', flag: '线路一', episodeName: '第1集', episodeIndex: 0,
  });
  assert.equal(second.fullscreen, true, '开启后起播自动全屏');

  // 手动退出全屏后切集，开启状态下新一集起播会再次自动全屏
  await app.control('fullscreen', { fullscreen: false });
  assert.equal(app.getPlayerState().fullscreen, false);
  const next = await app.control('next');
  assert.equal(next.media.episodeIndex, 1);
  assert.equal(next.fullscreen, true, '切集起播同样自动全屏');

  // 打开视频（直链/本地文件走 openUrl）同样自动全屏
  await app.control('fullscreen', { fullscreen: false });
  assert.equal(app.getPlayerState().fullscreen, false);
  const opened = await app.openUrl({ url: `${manifest.mediaBase}/media/sample10-long.mp4`, title: '直链测试' });
  assert.equal(opened.fullscreen, true, '打开视频同样自动全屏');

  // 关闭开关后不再自动全屏
  app.updateSettings({ playback: { autoFullscreen: false } });
  await app.control('fullscreen', { fullscreen: false });
  const third = await app.play({
    siteKey: 'nodejs_mock', vodId: 'v2', flag: '默认', episodeName: '正片', episodeIndex: 0,
  });
  assert.equal(third.fullscreen, false, '关闭后起播不再自动全屏');
});

test('App auto-next episode when playback ends (short 10-bit sample)', { timeout: 45000 }, async (t) => {
  const { app, manifest, dataDir, mediaDir } = await setupApp(t);
  setShortMedia(dataDir, manifest, mediaDir);
  await app.play({ siteKey: 'nodejs_mock', vodId: 'v1', flag: '线路一', episodeName: '第1集', episodeIndex: 0 });
  const next = await waitFor(() => {
    const st = app.getPlayerState();
    if (st.media && st.media.episodeIndex === 1) return st;
    return null;
  }, { timeout: 10000, label: 'auto next episode' });
  assert.equal(next.media.episodeName, '第2集');
  await app.stopPlayback();
  assert.equal(app.getPlayerState().status, 'idle');
});

test('App direct link / local file playback, parsing fallback and error paths', { timeout: 60000 }, async (t) => {
  const { app, manifest, mediaDir, dataDir } = await setupApp(t);
  const shortFile = path.join(mediaDir, 'short10.mp4');

  // Local 10-bit file opens directly through mpv
  const localState = await app.openUrl({ url: shortFile });
  assert.equal(localState.status, 'playing');
  assert.match(localState.video.pixelFormat, /yuv420p10|p010/);
  assert.equal(localState.media.siteKey, '__direct__');
  assert.equal(localState.media.vodName, 'short10.mp4');
  assert.equal(localState.media.party, null);
  await app.stopPlayback();

  // HTTP direct URL
  const directUrl = `${manifest.mediaBase}/media/sample10-long.mp4`;
  const httpState = await app.openUrl({ url: directUrl, title: '直链测试' });
  assert.equal(httpState.status, 'playing');
  assert.equal(httpState.media.vodName, '直链测试');
  assert.deepEqual(httpState.media.party, { url: directUrl, title: '直链测试' });
  assert.equal(httpState.url, directUrl);
  await app.stopPlayback();
  const history = app.getHistory().items;
  const directEntry = history.find((item) => item.id === '__direct__|' + directUrl);
  assert.ok(directEntry, 'http direct entry should be in history');
  assert.equal(directEntry.vodName, '直链测试');

  await assert.rejects(() => app.openUrl({ url: '' }), /请输入/);
  await assert.rejects(() => app.openUrl({ url: '/no/such/file.mp4' }), /绝对文件路径|存在的本地文件/);
  await assert.rejects(() => app.openUrl({ url: 'ftp://example.com/a.mp4' }), /http/);

  // Parse fallback (parse=1 page → generic HTML extraction)
  const resolved = await app._resolveMedia({ siteKey: 'nodejs_mock', vodId: 'parse1', flag: '需解析', episodeName: '第1集', episodeIndex: 0 });
  assert.equal(resolved.url, 'https://cdn.example.com/parsed/index.m3u8?sign=1');
  assert.equal(resolved.parse, undefined);

  // Error paths
  await assert.rejects(() => app.play({ siteKey: 'nodejs_mock', vodId: 'emptymsg', flag: '默认', episodeName: '正片', episodeIndex: 0 }), /需要登录网盘/);
  await assert.rejects(() => app.play({ siteKey: 'nodejs_mock', vodId: 'errors', flag: '默认', episodeName: '正片', episodeIndex: 0 }), /播放解析失败/);
  await assert.rejects(() => app.detail({ siteKey: 'nodejs_mock', id: 'missing' }), /未获取到影片详情/);
  await assert.rejects(() => app.play({ siteKey: 'nodejs_mock', vodId: 'v1', flag: '不存在线路', episodeName: '第1集', episodeIndex: 0 }), /未找到播放线路/);
  await assert.rejects(() => app.play({ siteKey: 'nodejs_mock', vodId: 'v1', flag: '线路一', episodeName: '不存在集', episodeIndex: 99 }), /未找到对应剧集/);
  await assert.rejects(() => app.play({ siteKey: 'nope', vodId: 'v1', flag: 'x' }), /未找到站点/);

  // Source management API on App: update says up to date, logs readable, restart/clear-cache guard while playing
  const up = await app.updateSource();
  assert.equal(up.updated, false);
  const logs = app.getSourceLogs().logs;
  assert.equal(typeof logs, 'string');
  await app.openUrl({ url: shortFile });
  await assert.rejects(() => app.restartSource(), /正在播放中/);
  await assert.rejects(() => app.clearSourceCache(), /正在播放中/);
  await assert.rejects(() => app.updateSource(), /正在播放中/);
  await app.stopPlayback();
  const restarted = await app.restartSource();
  assert.equal(restarted.status.state, 'running');
  const cleared = await app.clearSourceCache();
  assert.equal(cleared.status.state, 'running');
});

test('Danmaku service: manual search/episodes, memory across episodes, enable/disable, errors', { timeout: 60000 }, async (t) => {
  const { app } = await setupApp(t);

  const search = await app.danmakuSearch('测试');
  assert.equal(search.items.length, 2);
  assert.equal(search.items[0].provider, 'danmuapi');
  assert.equal(search.items[0].name, '测试影片 第一季');
  const episodes = await app.danmakuEpisodes({ animeId: 'anime1' });
  assert.equal(episodes.length, 2);
  assert.equal(episodes[1].fileNum, 2);
  await assert.rejects(() => app.danmakuSearch('报错'), /弹幕搜索失败/);
  await assert.rejects(() => app.danmakuSearch(''), /请输入/);
  await assert.rejects(() => app.danmakuEpisodes({}), /缺少/);
  const emptySearch = await app.danmakuSearch('无结果');
  assert.equal(emptySearch.items.length, 0);

  // Play episode 1: auto danmaku
  await app.play({ siteKey: 'nodejs_mock', vodId: 'v1', flag: '线路一', episodeName: '第1集', episodeIndex: 0 });
  await waitFor(() => app.getPlayerState().danmaku.status === 'loaded' && app.getPlayerState().danmaku.source === 'auto', { label: 'auto danmaku' });
  const hasSmoothFilter = async () => {
    const vf = await app.player.session.getProperty('vf');
    return Array.isArray(vf) && vf.some((item) => item.label === 'picktv-danmaku' && /^fps=\d+$/.test((item.params && item.params.graph) || ''));
  };
  assert.equal(await hasSmoothFilter(), true, 'danmaku smoothing frame filter should be active');

  // Manual pick episode 2 of anime1 while playing ep1
  const manual = await app.danmakuManual({ episodeKey: 'ep2', episodes, keyword: '测试', item: { id: 'anime1' } });
  assert.equal(manual.state.status, 'loaded');
  assert.equal(manual.state.source, 'manual');
  assert.equal(manual.state.count, 1);
  assert.equal(manual.state.name, '第2集');
  const memory = JSON.parse(fs.readFileSync(path.join(app.dataDir, 'danmaku-memory.json'), 'utf8'));
  const memShow = memory.shows['nodejs_mock|v1|线路一'];
  assert.equal(memShow.keyword, '测试');
  assert.equal(memShow.animeId, 'anime1');
  assert.equal(memShow.selected['0'], 'ep2');
  assert.equal(memShow.episodes.length, 2);

  // Switch to episode 2: memory maps FileNum 2 → ep2, loads manual count 1
  await app.play({ siteKey: 'nodejs_mock', vodId: 'v1', flag: '线路一', episodeName: '第2集', episodeIndex: 1 });
  await waitFor(() => {
    const st = app.getPlayerState();
    return st.media && st.media.episodeIndex === 1 && st.danmaku.status === 'loaded';
  }, { label: 'memory manual danmaku ep2' });
  const stEp2 = app.getPlayerState();
  assert.equal(stEp2.danmaku.source, 'manual');
  assert.equal(stEp2.danmaku.count, 1);
  assert.equal(stEp2.danmaku.name, '第2集');

  // Disable / enable danmaku
  const disabled = await app.danmakuDisable();
  assert.equal(disabled.state.status, 'off');
  assert.equal(app.player.getState().tracks.sub.some((track) => track.title === '弹幕'), false);
  const vfDisabled = await app.player.session.getProperty('vf');
  assert.equal(Array.isArray(vfDisabled) && vfDisabled.some((item) => item.label === 'picktv-danmaku'), false, 'danmaku smoothing filter should be removed when disabled');
  const enabled = await app.danmakuEnable();
  assert.equal(enabled.state.status, 'loaded');
  assert.equal(enabled.state.count, 1);
  assert.ok(app.player.getState().tracks.sub.some((track) => track.title === '弹幕'));
  assert.equal(await hasSmoothFilter(), true, 'danmaku smoothing frame filter should be restored');

  // Live/nodanmu sources skip danmaku
  await app.danmaku.prepareForPlayback({ siteKey: 'nodejs_mocklive', vodId: 'live1', kind: 'live', vodName: '直播', episodeName: '', episodeIndex: 0 }, { nodanmu: true });
  assert.equal(app.getPlayerState().danmaku.status, 'off');

  // Auto empty / failure states
  await app.danmaku.prepareForPlayback({ siteKey: 'nodejs_mock', vodId: 'vX', flag: 'f', vodName: '无弹幕影片', episodeName: '第1集', episodeIndex: 0 }, {});
  await waitFor(() => app.getPlayerState().danmaku.status === 'empty', { label: 'empty danmaku' });
  await app.danmaku.prepareForPlayback({ siteKey: 'nodejs_mock', vodId: 'vY', flag: 'f', vodName: '自动弹幕报错影片', episodeName: '第1集', episodeIndex: 0 }, {});
  await waitFor(() => app.getPlayerState().danmaku.status === 'failed', { label: 'failed danmaku' });
  assert.match(app.getPlayerState().danmaku.error, /自动弹幕失败/);
  await app.stopPlayback();
});

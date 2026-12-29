'use strict';
const { test, before, after } = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { startServer, deviceId, wait } = require('./helpers');

let srv, port, dataDir;
let stateFile, eventFile;

let mock;
before(async () => {
  // 模拟内部 CatVod 运行时
  mock = http.createServer((req, res) => {
    const send = (obj) => { const j = JSON.stringify(obj); res.writeHead(200, { 'Content-Type': 'application/json' }); res.end(j); };
    const url = new URL(req.url, 'http://localhost');
    if (url.pathname === '/health') return send({ ok: true, name: 'CatVodSpiderios' });
    if (url.pathname === '/config') return send({ video: { sites: [{ key: 'nodejs_mock', name: '模拟站', type: 3, api: '/spider/mock/3' }] } });
    if (url.pathname === '/spider/mock/3/detail') return send({ list: [{ vod_id: 'v1', vod_name: '模拟片', vod_play_from: 'mock', vod_play_url: '第1集$http://a/1.m3u8#第2集$http://a/2.m3u8' }] });
    if (url.pathname === '/spider/mock/3/play') {
      const chunks = [];
      req.on('data', (c) => chunks.push(c));
      req.on('end', () => {
        let body = {};
        try { body = JSON.parse(Buffer.concat(chunks).toString('utf8')); } catch (e) { /* ignore */ }
        return send({ url: String(body.url || '') + '_resolved', header: { Referer: 'http://a/' } });
      });
      return;
    }
    return send({ list: [] });
  });
  await new Promise((res) => mock.listen(0, '127.0.0.1', res));
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'wp-driver-'));
  stateFile = path.join(tmp, 'bridge_state.json');
  eventFile = stateFile + '.event.json';
  const r = await startServer({ peekproStateFile: stateFile, spiderPort: mock.address().port });
  srv = r.info; port = r.port; dataDir = r.dataDir;
});

after(async () => {
  mock.close();
  const { stop } = require('../index');
  await stop();
});

const client = require('./client');
async function api(method, url, body, token) {
  return client.api('http://127.0.0.1:' + port, method, url, body, token);
}

function statusPath() { return path.join(dataDir, 'peekpro', 'party_status.json'); }
function writeJson(file, obj) { fs.mkdirSync(path.dirname(file), { recursive: true }); fs.writeFileSync(file, JSON.stringify(obj), 'utf8'); }

test('creates with peekproLocal -> bridge state file written + driver joined', async () => {
  const media = { url: 'http://example.com/1.m3u8', title: '剧集', episodes: [{ name: '第1集', url: 'http://example.com/1.m3u8' }, { name: '第2集', url: 'http://example.com/2.m3u8' }], episodeIndex: 0, httpHeaders: { Referer: 'http://example.com/' } };
  const c = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主', deviceID: deviceId(), media, peekproLocal: true });
  assert.equal(c.status, 201, JSON.stringify(c.data));
  const code = c.data.roomCode;
  await wait(500);
  assert.ok(fs.existsSync(stateFile), 'bridge 状态文件应已写入');
  const st = JSON.parse(fs.readFileSync(stateFile, 'utf8'));
  assert.equal(st.url, 'http://example.com/1.m3u8');
  assert.equal(st.title, '剧集');
  assert.deepEqual(st.episodes, [{ index: 0, name: '第1集' }, { index: 1, name: '第2集' }]);
  assert.equal(st.currentIndex, 0);
  const snap = await api('GET', '/v1/rooms/' + code, null, c.data.sessionToken);
  const driver = snap.data.participants.find((p) => p.nickname === '本机PeekPro');
  assert.ok(driver, '本机PeekPro 参与人应存在');
});

async function roomWithDriver() {
  const media = { url: 'http://example.com/1.m3u8', title: '剧集' };
  const c = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主', deviceID: deviceId(), media, peekproLocal: true });
  assert.equal(c.status, 201);
  const code = c.data.roomCode;
  await wait(400);
  const snap = await api('GET', '/v1/rooms/' + code, null, c.data.sessionToken);
  const driver = snap.data.participants.find((p) => p.nickname === '本机PeekPro');
  assert.ok(driver);
  // 授权 + 把控制器交给驱动（驱动负责回传进度）
  const grant = await api('PUT', '/v1/rooms/' + code + '/controllers/' + driver.id, { participantId: driver.id }, c.data.sessionToken);
  assert.equal(grant.status, 204);
  const transfer = await api('POST', '/v1/rooms/' + code + '/controller', { participantId: driver.id }, c.data.sessionToken);
  assert.equal(transfer.status, 200);
  return { code, session: c.data.sessionToken };
}

test('driver: status snapshot flows into room and pause is published', async () => {
  const { code, session } = await roomWithDriver();
  const st = statusPath();
  writeJson(st, { version: 1, path: 'http://example.com/1.m3u8', title: '剧集', playing: true, positionMs: 10000, durationMs: 600000, speed: 1, eof: false, updatedAt: Date.now() });
  await wait(1600);
  let snap = await api('GET', '/v1/rooms/' + code, null, session);
  assert.equal(snap.data.room.playback.playing, true, '状态应回传 playing=true');
  assert.equal(snap.data.room.playback.positionMs, 10000, '状态应回传 position');

  writeJson(st, { version: 2, path: 'http://example.com/1.m3u8', title: '剧集', playing: false, positionMs: 15000, durationMs: 600000, speed: 1, eof: false, updatedAt: Date.now() });
  await wait(1200);
  snap = await api('GET', '/v1/rooms/' + code, null, session);
  assert.equal(snap.data.room.playback.playing, false, '应发布 PAUSE');
  assert.equal(snap.data.room.playback.positionMs, 15000);
});

test('driver: episodeSelected event -> CHANGE_EPISODE updates room and bridge', async () => {
  const media = { url: 'http://example.com/1.m3u8', title: '剧集', episodes: [{ name: '第1集', url: 'http://example.com/1.m3u8' }, { name: '第2集', url: 'http://example.com/2.m3u8' }], episodeIndex: 0 };
  const c = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主', deviceID: deviceId(), media, peekproLocal: true });
  assert.equal(c.status, 201);
  const code = c.data.roomCode;
  await wait(400);
  const snap = await api('GET', '/v1/rooms/' + code, null, c.data.sessionToken);
  const driver = snap.data.participants.find((p) => p.nickname === '本机PeekPro');
  await api('PUT', '/v1/rooms/' + code + '/controllers/' + driver.id, { participantId: driver.id }, c.data.sessionToken);
  writeJson(eventFile, { event: 'episodeSelected', nonce: 'n-abc', index: 1 });
  await wait(1500);
  const snap2 = await api('GET', '/v1/rooms/' + code, null, c.data.sessionToken);
  assert.equal(snap2.data.room.playback.media.episodeIndex, 1, '房间媒体应切到第2集');
  assert.equal(snap2.data.room.playback.media.url, 'http://example.com/2.m3u8');
  await wait(400);
  const st = JSON.parse(fs.readFileSync(stateFile, 'utf8'));
  assert.equal(st.url, 'http://example.com/2.m3u8');
  assert.equal(st.currentIndex, 1);
});

test('driver: siteKey/vodId 房间经内部站点解析写入 bridge 状态文件', async () => {
  const media = { siteKey: 'nodejs_mock', vodId: 'v1', vodName: '模拟片' };
  const c = await api('POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主S', deviceID: deviceId(), media, peekproLocal: true });
  assert.equal(c.status, 201, JSON.stringify(c.data));
  const code = c.data.roomCode;
  await wait(1800); // 驱动轮询 + 解析
  assert.ok(fs.existsSync(stateFile), 'bridge 状态文件应已写入');
  const st = JSON.parse(fs.readFileSync(stateFile, 'utf8'));
  assert.ok(String(st.url).startsWith('http://a/1.m3u8'), '应写入内部站点解析后的地址: ' + st.url);
  assert.deepEqual(st.episodes, [{ index: 0, name: '第1集' }, { index: 1, name: '第2集' }]);
  // 分辨率状态
  const rs = await api('GET', '/peekpro/resolve?room=' + code, null, null);
  assert.ok(rs.data.resolved === true || rs.data.resolved === undefined, JSON.stringify(rs.data));
});

test('driver: playbackCompleted event -> room paused at end', async () => {
  const { code, session } = await roomWithDriver();
  await api('POST', '/v1/rooms/' + code + '/playback', { type: 'PLAY', state: { media: { url: 'http://example.com/1.m3u8' }, positionMs: 5000, durationMs: 600000, playing: true, speed: 1 } }, session);
  writeJson(eventFile, { event: 'playbackCompleted', nonce: 'n-done' });
  await wait(1200);
  const snap = await api('GET', '/v1/rooms/' + code, null, session);
  assert.equal(snap.data.room.playback.playing, false);
});
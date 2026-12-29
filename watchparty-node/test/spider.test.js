'use strict';
const { test, before, after } = require('node:test');
const assert = require('node:assert');
const http = require('http');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { startServer, deviceId, wait } = require('./helpers');
const { api: clientApi } = require('./client');

let srv, port;
let stateFile;

// 模拟内部 CatVod 运行时（PeekPro 内部站点）
let mock;
function startMock() {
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
        return send({ url: String(body.url || '') + '_t' + Date.now() });
      });
      return;
    }
    return send({ list: [] });
  });
  return new Promise((resolve, reject) => {
    mock.listen(0, '127.0.0.1', () => { resolve(mock.address().port); });
    mock.on('error', reject);
  });
}

function post(url, body) {
  return new Promise((resolve, reject) => {
    const data = Buffer.from(JSON.stringify(body || {}));
    const req = http.request({ hostname: '127.0.0.1', port, path: url, method: 'POST', headers: { 'Content-Type': 'application/json', 'Content-Length': data.length } }, (res) => {
      const ch = [];
      res.on('data', (c) => ch.push(c));
      res.on('end', () => resolve({ status: res.statusCode, text: Buffer.concat(ch).toString('utf8') }));
    });
    req.on('error', reject);
    req.write(data);
    req.end();
  });
}

before(async () => {
  const mockPort = await startMock();
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'wp-spider-'));
  stateFile = path.join(tmp, 'bridge_state.json');
  const r = await startServer({ peekproStateFile: stateFile, spiderPort: mockPort });
  srv = r.info; port = r.port;
});

after(async () => {
  mock.close();
  const { stop } = require('../index');
  await stop();
});

test('spider: config/health/check contract', async () => {
  const cfg = await clientApi('http://127.0.0.1:' + port, 'GET', '/config');
  assert.equal(cfg.status, 200);
  assert.equal(cfg.data.video.sites[0].key, 'nodejs_watchparty');
  assert.ok(cfg.data.video.sites[0].api.startsWith('/spider/watchparty/'));
  const health = await clientApi('http://127.0.0.1:' + port, 'GET', '/health');
  assert.equal(health.data.ok, true);
  const check = await clientApi('http://127.0.0.1:' + port, 'GET', '/check');
  assert.equal(check.data.run, true);
});

test('spider: URL 房间 broker + detail 触发驱动接入 + play 返回直连', async () => {
  const media = { url: 'http://example.com/tv.m3u8', title: '演示片' };
  const c = await clientApi('http://127.0.0.1:' + port, 'POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主', deviceID: deviceId(), media });
  assert.equal(c.status, 201);
  const code = c.data.roomCode;

  const home = JSON.parse((await post('/spider/watchparty/3/home', { pg: 1 })).text);
  assert.ok(Array.isArray(home.list));
  assert.ok(home.list.some((v) => v.vod_id === code), '房间应出现在 home 列表');

  const detail = JSON.parse((await post('/spider/watchparty/3/detail', { ids: [code] })).text);
  assert.equal(detail.list.length, 1);
  assert.equal(detail.list[0].vod_play_from, 'peekpro');
  assert.ok(detail.list[0].vod_play_url.includes('http://example.com/tv.m3u8'));
  await wait(300);
  // detail 触发驱动接入
  const snap = await clientApi('http://127.0.0.1:' + port, 'GET', '/v1/rooms/' + code, null, c.data.sessionToken);
  const driver = snap.data.participants.find((p) => p.nickname === '本机PeekPro');
  assert.ok(driver, '驱动应已接入房间');

  const play = JSON.parse((await post('/spider/watchparty/3/play', { flag: 'peekpro', ids: [code] })).text);
  assert.equal(play.parse, 0);
  assert.equal(play.url, 'http://example.com/tv.m3u8');
});

test('spider: siteKey/vodId 房间 play 经内部站点解析', async () => {
  const media = { siteKey: 'nodejs_mock', vodId: 'v1', vodName: '模拟片' };
  const c = await clientApi('http://127.0.0.1:' + port, 'POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主2', deviceID: deviceId(), media });
  assert.equal(c.status, 201);
  const code = c.data.roomCode;
  const play = JSON.parse((await post('/spider/watchparty/3/play', { flag: 'peekpro', ids: [code] })).text);
  assert.equal(play.error, undefined, '不应有错误: ' + JSON.stringify(play));
  assert.ok(String(play.url).startsWith('http://a/1.m3u8'), '应解析出内部站点地址: ' + JSON.stringify(play));
});

test('spider: search 按房间码/标题匹配；未知房间 play 报错', async () => {
  const media = { url: 'http://example.com/x.m3u8', title: '搜索片' };
  const c = await clientApi('http://127.0.0.1:' + port, 'POST', '/v1/rooms', { createKey: 'test-key', nickname: '房主3', deviceID: deviceId(), media });
  const code = c.data.roomCode;
  const sr = JSON.parse((await post('/spider/watchparty/3/search', { wd: code })).text);
  assert.ok(sr.list.some((v) => v.vod_id === code));
  const sr2 = JSON.parse((await post('/spider/watchparty/3/search', { wd: '搜索片' })).text);
  assert.ok(sr2.list.some((v) => v.vod_id === code));
  const bad = JSON.parse((await post('/spider/watchparty/3/play', { ids: ['ZZZZZZ'] })).text);
  assert.ok(bad.error, '未知房间应报错');
});

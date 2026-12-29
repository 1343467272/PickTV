'use strict';
const { test, before, after } = require('node:test');
const assert = require('node:assert');
const http = require('http');
const { Resolver } = require('../src/peekpro/resolver');

let mock;
let mockPort;
let playCalls = [];
let detailCalls = [];
function startMock() {
  mock = http.createServer((req, res) => {
    const send = (obj) => { const j = JSON.stringify(obj); res.writeHead(200, { 'Content-Type': 'application/json' }); res.end(j); };
    const url = new URL(req.url, 'http://localhost');
    if (url.pathname === '/health') return send({ ok: true, name: 'CatVodSpiderios' });
    if (url.pathname === '/config') return send({ video: { sites: [{ key: 'nodejs_mock', name: '模拟站', type: 3, api: '/spider/mock/3' }, { key: 'nodejs_noapi', name: '无api', type: 3 }] } });
    if (url.pathname === '/spider/mock/3/detail') {
      detailCalls.push(url.pathname);
      return send({ list: [{ vod_id: 'v1', vod_name: '模拟片', vod_play_from: 'mock', vod_play_url: '第1集$http://a/1.m3u8#第2集$http://a/2.m3u8' }] });
    }
    if (url.pathname === '/spider/mock/3/play') {
      const chunks = [];
      req.on('data', (c) => chunks.push(c));
      req.on('end', () => {
        let body = {};
        try { body = JSON.parse(Buffer.concat(chunks).toString('utf8')); } catch (e) { /* ignore */ }
        playCalls.push({ path: url.pathname, body });
        return send({ url: String(body.url || '') + '_resolved', header: { Referer: 'http://a/' } });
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

before(async () => { mockPort = await startMock(); });
after(async () => { mock.close(); });

function mk() {
  playCalls = []; detailCalls = [];
  return new Resolver({ peekproDir: '', spiderPort: mockPort, cacheTtlMs: 60000 });
}

test('resolver: detail 拆分选集 + play 解析合并 headers', async () => {
  const r = await mk().resolve({ siteKey: 'nodejs_mock', vodId: 'v1' }, 0);
  assert.equal(r.ok, true, JSON.stringify(r));
  assert.equal(r.url, 'http://a/1.m3u8_resolved');
  assert.deepEqual(r.headers, { Referer: 'http://a/' });
  assert.deepEqual(r.episodes, [{ name: '第1集' }, { name: '第2集' }]);
  assert.equal(r.siteName, '模拟站');
  assert.equal(detailCalls.length, 1);
  assert.equal(playCalls.length, 1);
});

test('resolver: 按选集下标换集（缓存按 index 分开）', async () => {
  const resolver = mk();
  let r = await resolver.resolve({ siteKey: 'nodejs_mock', vodId: 'v1' }, 1);
  assert.equal(r.ok, true);
  assert.equal(r.url, 'http://a/2.m3u8_resolved');
  const first = playCalls.length;
  // 缓存命中
  await resolver.resolve({ siteKey: 'nodejs_mock', vodId: 'v1' }, 1);
  assert.equal(playCalls.length, first, '缓存命中应不再调用 play');
});

test('resolver: 直连 url 优先（不调用内部）', async () => {
  const resolver = mk();
  const r = await resolver.resolve({ url: 'http://direct/x.m3u8', siteKey: 'nodejs_mock', vodId: 'v1' }, 0);
  assert.equal(r.ok, true);
  assert.equal(r.url, 'http://direct/x.m3u8');
  assert.equal(detailCalls.length, 0);
});

test('resolver: 站点未配置 / 缺少字段 的错误路径', async () => {
  const resolver = mk();
  const unknown = await resolver.resolve({ siteKey: 'nodejs_unknown', vodId: 'v1' }, 0);
  assert.equal(unknown.ok, false);
  assert.match(unknown.error, /未配置/);
  const missing = await resolver.resolve({ vodId: 'v1' }, 0);
  assert.equal(missing.ok, false);
  await resolver.ensureSites();
  // api 缺失的站点：回退默认 api（/spider/noapi/3）
  const s = resolver.siteFor('nodejs_noapi');
  assert.ok(s);
  assert.equal(resolver.apiPathFor(s), '/spider/noapi/3');
});

test('resolver: 内部端口不可达 → 明确错误', async () => {
  const dead = new Resolver({ peekproDir: '', spiderPort: 1, cacheTtlMs: 1000 });
  const r = await dead.resolve({ siteKey: 'nodejs_mock', vodId: 'v1' }, 0);
  assert.equal(r.ok, false);
});

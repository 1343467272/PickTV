'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { App } = require('../src/app');
const { createHttpServer } = require('../src/http-server');
const { SettingsStore, HistoryStore } = require('../src/store');
const {
  normalizeSyncServerUrl, syncDeleteUrl, parseKey, remoteKeyFor, identityFromKey, identityFromLocalId,
  preferCandidate, resolveSiteKey, localToRemoteHistory, exportTargets, mergeRemoteHistories,
} = require('../src/sync');
const {
  FIXTURE_DIR, REPO_ROOT, makeTempDir, freePort, startManifestServer, waitFor,
} = require('./helpers');

function startSyncServer({ token = '', dataFile } = {}) {
  const script = path.join(REPO_ROOT, 'sync-server', 'server.js');
  return freePort().then((port) => new Promise((resolve, reject) => {
    const file = dataFile || path.join(makeTempDir('picktv-sync-'), 'history.json');
    const child = spawn(process.execPath, [script], {
      env: Object.assign({}, process.env, {
        PORT: String(port),
        TOKEN: token,
        DATA_FILE: file,
      }),
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let log = '';
    child.stdout.on('data', (d) => { log += d.toString(); });
    child.stderr.on('data', (d) => { log += d.toString(); });
    const base = `http://127.0.0.1:${port}`;
    const url = token ? `${base}?token=${encodeURIComponent(token)}` : base;
    const headers = token ? { 'X-Sync-Token': token } : {};
    const isUp = () => fetch(`${base}/`, { headers }).then((r) => r.ok).catch(() => false);
    const deadline = Date.now() + 8000;
    const poll = async () => {
      if (await isUp()) {
        resolve({
          port, base, url, token, dataFile: file,
          async getHistories() {
            const res = await fetch(`${base}/history${token ? `?token=${encodeURIComponent(token)}` : ''}`);
            const json = await res.json();
            return json.histories || [];
          },
          async postHistory(payload) {
            const res = await fetch(`${base}/history${token ? `?token=${encodeURIComponent(token)}` : ''}`, {
              method: 'POST',
              headers: Object.assign({ 'Content-Type': 'application/json' }, headers),
              body: JSON.stringify(payload),
            });
            return { status: res.status, json: await res.json() };
          },
          async close() {
            child.kill('SIGTERM');
            await new Promise((done) => {
              child.once('exit', done);
              setTimeout(done, 800).unref();
            });
          },
        });
        return;
      }
      if (Date.now() > deadline) {
        reject(new Error('sync server did not start\n' + log));
        return;
      }
      setTimeout(poll, 80);
    };
    child.once('exit', (code) => {
      if (code && code !== 0 && Date.now() < deadline) reject(new Error(`sync server exited ${code}\n${log}`));
    });
    poll();
  }));
}

async function setupSyncApp(t, sync = {}) {
  const manifest = await startManifestServer();
  const dataDir = makeTempDir();
  const app = new App({ dataDir });
  t.after(async () => {
    try { app.sync.shutdown(); await app.stop(); } catch (e) { /* ignore */ }
    try { await manifest.close(); } catch (e) { /* ignore */ }
  });
  if (sync.serverUrl !== undefined) app.updateSettings({ sync });
  await app.addSource(manifest.url, true);
  if (sync.serverUrl !== undefined) app.updateSettings({ sync });
  return { app, dataDir, manifest };
}

function historyEntry(overrides = {}) {
  return Object.assign({
    id: 'nodejs_mock|v1',
    siteKey: 'nodejs_mock',
    siteName: '测试点播',
    vodId: 'v1',
    vodName: '测试影片一',
    vodPic: '/imageProxy?url=x',
    vodPicRaw: 'https://img.example/v1.jpg',
    flag: '线路一',
    episodeName: '第2集',
    episodeIndex: 1,
    positionMs: 30000,
    durationMs: 600000,
    kind: 'vod',
    remarks: '测试备注',
    typeName: '电影',
    updatedAt: 2000,
  }, overrides);
}

test('sync helpers: URL normalization, identity and site resolution mirror Android policy', () => {
  assert.equal(normalizeSyncServerUrl('192.168.1.10:9979'), 'http://192.168.1.10:9979/history');
  assert.equal(normalizeSyncServerUrl(' http://192.168.1.10:9979?token=abc '), 'http://192.168.1.10:9979/history?token=abc');
  assert.equal(normalizeSyncServerUrl('https://sync.example.com/path?token=a&x=1#f'), 'https://sync.example.com/history?token=a&x=1');
  assert.equal(syncDeleteUrl('http://host:9979/history?token=abc'), 'http://host:9979/history/delete?token=abc');
  assert.throws(() => normalizeSyncServerUrl(''), /请输入/);
  assert.throws(() => normalizeSyncServerUrl('ftp://host/x'), /地址无效/);
  assert.throws(() => normalizeSyncServerUrl('not a url'), /地址无效/);

  assert.deepEqual(parseKey('nodejs_mock@@@/play/1@@@3'), { siteKey: 'nodejs_mock', vodId: '/play/1', cid: '3' });
  assert.equal(parseKey('bad'), null);
  assert.equal(remoteKeyFor('nodejs_mock', 'v1'), 'nodejs_mock@@@v1@@@0');
  assert.equal(identityFromKey('NodeJS_Mock@@@V1@@@2'), 'nodejs_mock@@@V1');
  assert.equal(identityFromLocalId('NodeJS_Mock|v1'), 'nodejs_mock@@@v1');
  assert.equal(identityFromLocalId('__direct__|/tmp/a.mkv'), '');

  assert.equal(preferCandidate(2000, 10, 'a', 1000, 999, 'z'), true);
  assert.equal(preferCandidate(1000, 10, 'a', 1000, 20, 'b'), false);
  assert.equal(preferCandidate(1000, 20, 'a', 1000, 20, 'b'), true);
  assert.equal(preferCandidate(1000, 20, 'b', 1000, 20, 'a'), false);

  const sites = [
    { key: 'nodejs_huban', name: '虎斑|4K' },
    { key: 'nodejs_jutou', name: '剧透|4K' },
    { key: 'AiNewJuTou', name: '爱牛聚头' },
  ];
  assert.equal(resolveSiteKey(['nodejs_huban'], sites), 'nodejs_huban');
  assert.equal(resolveSiteKey(['huban'], sites), 'nodejs_huban');
  assert.equal(resolveSiteKey(['虎斑'], sites), 'nodejs_huban');
  assert.equal(resolveSiteKey(['AiNewJuTou'], sites), 'AiNewJuTou');
  assert.equal(resolveSiteKey(['nodejs_jutou'], sites), 'nodejs_jutou');
  assert.equal(resolveSiteKey(['zzzzzz'], sites), '');
  assert.equal(resolveSiteKey(['nodejs_huban'], []), '');
});

test('localToRemoteHistory / mergeRemoteHistories map fields and keep local fields', () => {
  const local = historyEntry();
  const remote = localToRemoteHistory(local);
  assert.equal(remote.key, 'nodejs_mock@@@v1@@@0');
  assert.equal(remote.vodFlag, '线路一');
  assert.equal(remote.vodRemarks, '第2集');
  assert.equal(remote.position, 30000);
  assert.equal(remote.duration, 600000);
  assert.equal(remote.createTime, 2000);
  assert.equal(remote.sourceKey, 'nodejs_mock');
  assert.equal(remote.vodPic, 'https://img.example/v1.jpg');
  assert.equal(remote.vodPicRaw, undefined);
  assert.equal(exportTargets([local, historyEntry({ id: '__direct__|/x', siteKey: '__direct__', vodId: '/x' })]).length, 1);

  const sites = [{ key: 'nodejs_mock', name: '测试点播' }];
  const locals = [
    historyEntry(),
    historyEntry({ id: 'nodejs_mock|v2', vodId: 'v2', vodName: '旧片', positionMs: 100, updatedAt: 100 }),
  ];
  const merged = mergeRemoteHistories(locals, [
    // newer progress for existing local: only progress/episode should change
    { key: 'nodejs_mock@@@v1@@@9', sourceKey: 'different_site', vodName: '测试影片一', vodFlag: '远端线路', vodRemarks: '第5集', position: 50000, duration: 700000, createTime: 4000, vodPic: 'https://remote/pic.jpg' },
    // older progress for v2: should be skipped
    { key: 'nodejs_mock@@@v2@@@0', vodName: '旧片', vodRemarks: '第9集', position: 900, createTime: 50 },
    // new record on an existing site
    { key: 'old_key@@@v3@@@1', sourceKey: 'nodejs_mock', vodName: '新片', vodFlag: '线路二', vodRemarks: '正片', position: 1234, duration: 5000, createTime: 3000, vodPic: 'https://remote/v3.jpg' },
    // unknown site and unknown name: skip
    { key: 'unknown@@@v4@@@1', sourceKey: 'unknown', vodName: '不存在', position: 10, createTime: 5000 },
    // unknown site but same name as local v1: matched by name, updates local
    { key: 'other@@@zzz@@@1', sourceKey: 'other', vodName: '测试影片一', vodFlag: 'x', vodRemarks: '第6集', position: 60000, createTime: 6000 },
  ], sites);
  assert.equal(merged.received, 5);
  assert.equal(merged.updated, 2);
  assert.equal(merged.imported, 1);
  assert.equal(merged.skipped, 2);
  const byId = new Map(merged.updates.map((u) => [u.id, u]));
  const p1 = byId.get('nodejs_mock|v1').patch;
  assert.equal(p1.positionMs, 60000); // name match with newer createTime won after the first update
  assert.equal(p1.episodeName, '第6集');
  assert.equal(p1.updatedAt, 6000);
  assert.equal(p1.flag, undefined);
  assert.equal(byId.has('nodejs_mock|v2'), false, 'older remote record must be skipped');
  const v3 = byId.get('nodejs_mock|v3').entry;
  assert.equal(v3.siteKey, 'nodejs_mock');
  assert.equal(v3.siteName, '测试点播');
  assert.equal(v3.flag, '线路二');
  assert.equal(v3.episodeName, '正片');
  assert.equal(v3.positionMs, 1234);
  assert.equal(v3.updatedAt, 3000);
  assert.equal(merged.updates.some((u) => u.id.includes('v4')), false);
});

test('HistoryStore.upsertMany preserves remote updatedAt and emits once', () => {
  const store = new HistoryStore(makeTempDir());
  let events = 0;
  store.on('change', () => events++);
  const count = store.upsertMany([
    historyEntry({ id: 'a|1', siteKey: 'a', vodId: '1', updatedAt: 1111 }),
    historyEntry({ id: 'a|2', siteKey: 'a', vodId: '2', updatedAt: 2222 }),
  ]);
  assert.equal(count, 2);
  assert.equal(events, 1);
  const items = store.list();
  assert.equal(items[0].id, 'a|2');
  assert.equal(items[1].updatedAt, 1111);
  store.upsert({ id: 'a|1', positionMs: 9 });
  assert.ok(store.get('a|1').updatedAt > 1111, 'manual upsert should refresh updatedAt');
});

test('SettingsStore validates sync settings', () => {
  const settings = new SettingsStore(makeTempDir());
  assert.equal(settings.get().sync.auto, true);
  assert.equal(settings.get().sync.serverUrl, '');
  const next = settings.update({ sync: { serverUrl: ' 192.168.1.10:9979?token=abc ', auto: false } });
  assert.equal(next.sync.serverUrl, '192.168.1.10:9979?token=abc');
  assert.equal(next.sync.auto, false);
  assert.throws(() => settings.update({ sync: { serverUrl: 'ftp://bad' } }), /地址无效/);
  const reloaded = new SettingsStore(settings.file ? path.dirname(settings.file) : '');
  assert.equal(reloaded.get().sync.serverUrl, '192.168.1.10:9979?token=abc');
});

test('HistorySyncService bidirectional sync with real sync-server, site mapping and tombstones', { timeout: 60000 }, async (t) => {
  const server = await startSyncServer({ token: 's3cret' });
  t.after(() => server.close());

  const { app: appA } = await setupSyncApp(t, { serverUrl: server.url, auto: true });
  const { app: appB } = await setupSyncApp(t, { serverUrl: server.url, auto: true });

  // A has one syncable history + one direct/local entry that must never be uploaded
  appA.historyStore.upsertMany([
    historyEntry(),
    historyEntry({ id: '__direct__|/tmp/a.mkv', siteKey: '__direct__', vodId: '/tmp/a.mkv', vodName: '本地文件' }),
  ]);

  let res = await appA.syncHistory({ action: 'push' });
  assert.equal(res.action, 'push');
  assert.equal(res.pushed, 1);
  let histories = await server.getHistories();
  assert.equal(histories.length, 1);
  assert.equal(histories[0].key, 'nodejs_mock@@@v1@@@0');
  assert.equal(histories[0].sourceKey, 'nodejs_mock');
  assert.equal(histories[0].vodName, '测试影片一');
  assert.equal(histories[0].vodFlag, '线路一');
  assert.equal(histories[0].vodRemarks, '第2集');
  assert.equal(histories[0].position, 30000);
  assert.equal(histories[0].duration, 600000);
  assert.equal(histories[0].createTime, 2000);
  assert.equal(histories[0].vodPic, 'https://img.example/v1.jpg');

  // B already has an older local v1 with its own local-only fields
  appB.historyStore.upsert(historyEntry({
    flag: '本地线路', vodPic: '/local.jpg', vodPicRaw: '', episodeName: '第1集', episodeIndex: 0,
    positionMs: 1000, durationMs: 100000, updatedAt: 1000,
  }));
  res = await appB.syncHistory({ action: 'pull' });
  assert.equal(res.received, 1);
  assert.equal(res.updated, 1);
  assert.equal(res.imported, 0);
  let local = appB.historyStore.get('nodejs_mock|v1');
  assert.equal(local.positionMs, 30000);
  assert.equal(local.durationMs, 600000);
  assert.equal(local.episodeName, '第2集');
  assert.equal(local.updatedAt, 2000);
  assert.equal(local.flag, '本地线路');
  assert.equal(local.vodPic, '/local.jpg');
  assert.equal(local.vodName, '测试影片一');

  // A watches episode 3 (newer) and adds v2; B pulls → v1 updated, v2 imported
  appA.historyStore.upsert({ id: 'nodejs_mock|v1', positionMs: 45000, episodeName: '第3集', episodeIndex: 2, updatedAt: 2500 });
  appA.historyStore.upsert(historyEntry({
    id: 'nodejs_mock|v2', vodId: 'v2', vodName: '测试影片二', flag: '线路二', episodeName: '正片', episodeIndex: 0,
    positionMs: 5000, durationMs: 90000, updatedAt: 3000, vodPicRaw: 'https://img.example/v2.jpg',
  }));
  res = await appA.syncHistory({ action: 'all' });
  assert.equal(res.pushed, 2);
  assert.equal(res.imported, 0);
  assert.equal(res.updated, 0); // A's own pool records have equal timestamps, so nothing is re-applied
  res = await appB.syncHistory({ action: 'pull' });
  local = appB.historyStore.get('nodejs_mock|v1');
  assert.equal(local.positionMs, 45000);
  assert.equal(local.episodeName, '第3集');
  assert.equal(local.updatedAt, 2500);
  const imported = appB.historyStore.get('nodejs_mock|v2');
  assert.ok(imported);
  assert.equal(imported.siteKey, 'nodejs_mock');
  assert.equal(imported.siteName, '测试点播');
  assert.equal(imported.flag, '线路二');
  assert.equal(imported.episodeName, '正片');
  assert.equal(imported.positionMs, 5000);
  assert.equal(imported.updatedAt, 3000);

  // B watches v2 further and pushes; A pulls and receives the update
  appB.historyStore.upsert({ id: 'nodejs_mock|v2', positionMs: 25000, updatedAt: 5000 });
  await appB.syncHistory({ action: 'push' });
  res = await appA.syncHistory({ action: 'pull' });
  assert.equal(res.updated, 1);
  assert.equal(appA.historyStore.get('nodejs_mock|v2').positionMs, 25000);
  assert.equal(appA.historyStore.get('nodejs_mock|v2').flag, '线路二');

  // Android-style remote entry with a renamed site resolves to local site nodejs_mock
  await server.postHistory({
    device: 'Android Phone',
    histories: [
      { key: 'old_site@@@v9@@@1', sourceKey: 'nodejs_mock', vodName: '跨端影片', vodFlag: '安卓线路', vodRemarks: '第3集', position: 9000, duration: 100000, createTime: 7000, vodPic: 'https://remote/v9.jpg' },
      { key: 'unknown@@@v8@@@1', sourceKey: 'unknown_site', vodName: '不存在的站点影片', position: 1, createTime: 7000 },
    ],
  });
  res = await appA.syncHistory({ action: 'pull' });
  assert.equal(res.imported, 1);
  assert.equal(res.skipped, 3); // v1/v2 own records unchanged + unknown site skipped
  const v9 = appA.historyStore.get('nodejs_mock|v9');
  assert.ok(v9);
  assert.equal(v9.siteName, '测试点播');
  assert.equal(v9.flag, '安卓线路');
  assert.equal(v9.episodeName, '第3集');
  assert.equal(v9.positionMs, 9000);
  assert.equal(appA.historyStore.get('unknown|v8'), null);

  // Auto push debounce pushes changed history to server
  appA.sync.autoPushDelayMs = 30;
  appA.historyStore.upsert({ id: 'nodejs_mock|v9', positionMs: 12345, updatedAt: Date.now() + 5000 });
  appA.sync.scheduleAutoPush();
  await waitFor(async () => {
    const list = await server.getHistories();
    const item = list.find((h) => h.key === 'nodejs_mock@@@v9@@@0');
    return item && item.position === 12345;
  }, { timeout: 4000, label: 'auto push' });

  // Auto pull merges remote changes silently
  await server.postHistory({
    device: 'Android Phone',
    histories: [
      { key: 'nodejs_mock@@@v9@@@1', sourceKey: 'nodejs_mock', vodName: '跨端影片', vodFlag: '安卓线路', vodRemarks: '第6集', position: 60000, duration: 100000, createTime: Date.now() + 9000 },
    ],
  });
  const pulled = await appA.sync.autoPull();
  assert.equal(pulled.updated, 1);
  assert.equal(appA.historyStore.get('nodejs_mock|v9').positionMs, 60000);
  assert.equal(appA.historyStore.get('nodejs_mock|v9').episodeName, '第6集');

  // Delete history → auto delete sends tombstone; server removes it and refuses stale re-push
  appA.sync.autoDeleteDelayMs = 30;
  let removeRes = appA.removeHistory('nodejs_mock|v1');
  assert.equal(removeRes.items.some((i) => i.id === 'nodejs_mock|v1'), false);
  await waitFor(async () => !(await server.getHistories()).some((h) => h.key === 'nodejs_mock@@@v1@@@0'), { timeout: 4000, label: 'auto delete tombstone' });

  // B still has old v1 and pushes it; tombstone blocks resurrection because createTime is old
  res = await appB.syncHistory({ action: 'push' });
  await waitFor(async () => !(await server.getHistories()).some((h) => h.key === 'nodejs_mock@@@v1@@@0'), { timeout: 2000, label: 'tombstone blocks stale push' });

  // Re-watching on B with newer createTime resurrects the entry on the server
  appB.historyStore.upsert({ id: 'nodejs_mock|v1', positionMs: 500, episodeName: '第1集', updatedAt: Date.now() + 20000 });
  await appB.syncHistory({ action: 'push' });
  histories = await server.getHistories();
  assert.ok(histories.some((h) => h.key === 'nodejs_mock@@@v1@@@0'));

  // Clear history on B → auto delete tombstones all local entries (pull first so B also has v9)
  await appB.syncHistory({ action: 'pull' });
  const bV9 = appB.historyStore.get('nodejs_mock|v9');
  assert.ok(bV9 && Array.isArray(bV9.syncAliases) && bV9.syncAliases.includes('old_site@@@v9'), 'renamed remote key alias should be remembered');
  appB.sync.autoDeleteDelayMs = 30;
  appB.clearHistory();
  await waitFor(async () => {
    const list = await server.getHistories();
    return list.every((h) => String(h.key).startsWith('unknown@@@v8'));
  }, { timeout: 4000, label: 'clear auto delete' });

  // Auth / validation failures are reported with clear messages
  await assert.rejects(() => appA.syncHistory({ action: 'pull', serverUrl: `${server.base}?token=wrong` }), /鉴权|token/);
  await assert.rejects(() => appA.syncHistory({ action: 'all', serverUrl: 'ftp://bad' }), /地址无效/);
  await assert.rejects(() => appA.syncHistory({ action: 'bogus' }), /不支持/);
  appA.updateSettings({ sync: { serverUrl: server.url } });

  // HTTP API
  const http = createHttpServer(appA, { publicDir: path.join(__dirname, '..', 'public') });
  await new Promise((resolve) => http.listen(0, '127.0.0.1', resolve));
  t.after(() => new Promise((resolve) => {
    try { if (http.closeAllConnections) http.closeAllConnections(); } catch (e) { /* ignore */ }
    http.close(resolve);
  }));
  const base = `http://127.0.0.1:${http.address().port}`;
  let apiRes = await fetch(base + '/api/sync');
  let apiJson = await apiRes.json();
  assert.equal(apiRes.status, 200);
  assert.equal(apiJson.configured, true);
  assert.equal(apiJson.auto, true);
  apiRes = await fetch(base + '/api/sync', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ action: 'pull', serverUrl: server.url, auto: true }),
  });
  apiJson = await apiRes.json();
  assert.equal(apiRes.status, 200);
  assert.equal(apiJson.action, 'pull');
  assert.match(apiJson.message, /已从同步服务器合并/);
  assert.ok(apiJson.settings && apiJson.settings.sync);
});

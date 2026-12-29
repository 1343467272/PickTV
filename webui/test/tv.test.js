'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { App } = require('../src/app');
const { createHttpServer } = require('../src/http-server');
const { TvSession, NAV_KEYS, PLAYBACK_KEYS, ALL_KEYS } = require('../src/tv');
const { SettingsStore, validateSettings, DEFAULT_SETTINGS } = require('../src/store');
const { makeTempDir } = require('./helpers');

function makeApp(t, options = {}) {
  const dataDir = makeTempDir();
  const app = new App({ dataDir, playbackMode: options.playbackMode || 'browser' });
  t.after(async () => { try { await app.stop(); } catch (e) { /* ignore */ } });
  return { app, dataDir };
}

async function startServer(t, app) {
  const server = createHttpServer(app, { publicDir: path.join(__dirname, '..', 'public') });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  t.after(() => new Promise((resolve) => {
    try { if (server.closeAllConnections) server.closeAllConnections(); } catch (e) { /* ignore */ }
    server.close(resolve);
  }));
  return { base: `http://127.0.0.1:${server.address().port}`, server };
}

function api(base, method, pathname, body) {
  return fetch(base + pathname, {
    method,
    headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  }).then(async (res) => {
    const text = await res.text();
    let json = null;
    try { json = JSON.parse(text); } catch (e) { /* ignore */ }
    return { status: res.status, json, text };
  });
}

test('TV 模式设置项：默认关闭、校验与持久化', () => {
  const dir = makeTempDir();
  const store = new SettingsStore(dir);
  assert.equal(store.get().tv.defaultMode, false, '默认不进入 TV 模式');

  const updated = store.update({ tv: { defaultMode: true } });
  assert.equal(updated.tv.defaultMode, true);

  const reloaded = new SettingsStore(dir);
  assert.equal(reloaded.get().tv.defaultMode, true, '设置已持久化');

  // 白名单校验：未知字段被忽略，布尔值归一
  const merged = validateSettings({ tv: { defaultMode: 'yes', remotePin: 'x' } }, DEFAULT_SETTINGS);
  assert.equal(merged.tv.defaultMode, true);
  assert.equal(merged.tv.remotePin, undefined);
});

test('TvSession：按键 seq 递增、状态上报、事件广播', () => {
  const tv = new TvSession();
  assert.equal(tv.getState().seq, 0);
  assert.equal(ALL_KEYS.length, NAV_KEYS.length + PLAYBACK_KEYS.length);

  const commands = [];
  const statuses = [];
  tv.on('command', (c) => commands.push(c));
  tv.on('status', (s) => statuses.push(s));

  tv.press('up');
  tv.press('select');
  const search = tv.search('庆余年');
  assert.equal(search.seq, 3);
  assert.equal(search.lastCommand.key, 'search');
  assert.equal(search.lastCommand.keyword, '庆余年');
  assert.deepEqual(commands.map((c) => c.seq), [1, 2, 3]);
  assert.equal(commands[0].key, 'up');

  assert.throws(() => tv.press('invalid'), /不支持的遥控按键/);
  assert.throws(() => tv.search('  '), /请输入搜索关键词/);

  tv.report({ view: 'detail', title: ' 测试影片 ', subtitle: '选集', poster: 'http://x/y.jpg' });
  assert.equal(tv.getState().status.view, 'detail');
  assert.equal(tv.getState().status.title, ' 测试影片 '.trim());
  assert.equal(statuses.length, 1);

  const state = tv.getState();
  assert.equal(state.lastCommand.seq, 3);
  assert.ok(Array.isArray(state.keys));
  // 深拷贝：外部修改不影响内部
  state.status.title = 'changed';
  assert.equal(tv.getState().status.title, ' 测试影片 '.trim());
});

test('TV 模式 HTTP API：state / key / search / report / lan', { timeout: 20000 }, async (t) => {
  const { app } = makeApp(t);
  const { base } = await startServer(t, app);

  let res = await api(base, 'GET', '/api/tv/state');
  assert.equal(res.status, 200);
  assert.equal(res.json.seq, 0);
  assert.equal(res.json.defaultMode, false);
  assert.ok(res.json.keys.includes('playPause'));

  res = await api(base, 'POST', '/api/tv/key', { key: 'right' });
  assert.equal(res.status, 200);
  assert.equal(res.json.seq, 1);
  assert.equal(res.json.lastCommand.key, 'right');

  res = await api(base, 'POST', '/api/tv/key', { key: 'bad-key' });
  assert.equal(res.status, 400);

  res = await api(base, 'POST', '/api/tv/search', { keyword: '  test  ' });
  assert.equal(res.status, 200);
  assert.equal(res.json.lastCommand.keyword, 'test');

  res = await api(base, 'POST', '/api/tv/report', { view: 'home', title: '主页', subtitle: '推荐', poster: '' });
  assert.equal(res.status, 200);
  assert.equal(res.json.title, '主页');

  res = await api(base, 'GET', '/api/tv/state');
  assert.equal(res.json.status.title, '主页');
  assert.equal(res.json.seq, 2);

  res = await api(base, 'GET', '/api/tv/lan?port=9999');
  assert.equal(res.status, 200);
  assert.equal(res.json.port, 9999);
  assert.ok(Array.isArray(res.json.addresses));
  assert.match(res.json.tvUrl, /:9999\/tv\.html$/);
});

test('TV 模式静态资源：tv.html / remote.html / js / css 可访问', { timeout: 20000 }, async (t) => {
  const { app } = makeApp(t);
  const { base } = await startServer(t, app);
  for (const file of ['/tv.html', '/remote.html', '/tv.css', '/remote.css', '/js/tv.js', '/js/remote.js']) {
    const res = await fetch(base + file);
    assert.equal(res.status, 200, `${file} 应可访问`);
    const text = await res.text();
    assert.ok(text.length > 20, `${file} 不应为空`);
  }
});

test('TV 模式播放键：通过 App.control 驱动播放器状态', { timeout: 20000 }, async (t) => {
  const { app } = makeApp(t);
  // 无片源时播放键应抛出可预期的 409，不应让 seq 回退
  const before = app.getTvState().seq;
  await assert.rejects(() => app.tvKey('playPause'), /当前没有可继续的播放/);
  assert.equal(app.getTvState().seq, before + 1, '按键即使失败也应记录到 seq');

  // 导航键不应触碰播放器
  const state = await app.tvKey('down');
  assert.equal(state.lastCommand.key, 'down');
});

test('bootstrap 携带 TV 状态', { timeout: 20000 }, async (t) => {
  const { app } = makeApp(t);
  await app.tvKey('up');
  await app.tvReport({ view: 'home', title: '首页', subtitle: '', poster: '' });
  const boot = app.getBootstrap();
  assert.ok(boot.tv);
  assert.equal(boot.tv.seq, 1);
  assert.equal(boot.tv.status.title, '首页');
});

test('TV 模式与普通模式共用同一套前端入口（只换 UI 皮肤）', () => {
  const publicDir = path.join(__dirname, '..', 'public');
  const tvHtml = fs.readFileSync(path.join(publicDir, 'tv.html'), 'utf8');
  const indexHtml = fs.readFileSync(path.join(publicDir, 'index.html'), 'utf8');
  // tv.html 使用与普通模式相同的 app.js、同一套页面外壳与弹窗/播放条容器
  assert.match(tvHtml, /<script type="module" src="\/js\/app\.js"><\/script>/);
  assert.match(tvHtml, /<script type="module" src="\/js\/tv\.js"><\/script>/);
  assert.match(tvHtml, /<body class="tv-mode">/);
  for (const id of ['view', 'nav', 'playerbar', 'toasts', 'modal-root', 'btn-direct', 'btn-party-chip', 'btn-theme', 'tv-remote-help']) {
    assert.ok(tvHtml.includes(`id="${id}"`), `tv.html 缺少 #${id}`);
    if (id !== 'tv-remote-help') assert.ok(indexHtml.includes(`id="${id}"`), `index.html 缺少 #${id}`);
  }
  // tv.css 只做外观覆盖与焦点环，不定义另一套业务页面
  const tvCss = fs.readFileSync(path.join(publicDir, 'tv.css'), 'utf8');
  assert.match(tvCss, /body\.tv-mode/);
  assert.match(tvCss, /\.tv-focused/);
  // TV 交互层负责方向键焦点/遥控事件/上报，不重复实现业务接口
  const tvJs = fs.readFileSync(path.join(publicDir, 'js', 'tv.js'), 'utf8');
  assert.match(tvJs, /\/api\/tv\/report/);
  assert.match(tvJs, /tv-focused/);
  assert.doesNotMatch(tvJs, /\/api\/search\/stream|\/api\/detail|\/api\/play'/);
});

test('播放自动全屏：设置页开关与浏览器模式起播全屏接入', () => {
  const publicDir = path.join(__dirname, '..', 'public');
  const appJs = fs.readFileSync(path.join(publicDir, 'js', 'app.js'), 'utf8');
  const browserPlayerJs = fs.readFileSync(path.join(publicDir, 'js', 'browser-player.js'), 'utf8');
  assert.match(appJs, /id="set-auto-fullscreen"/);
  assert.match(appJs, /打开视频、切集自动全屏/);
  assert.match(appJs, /autoFullscreen: \$\('#set-auto-fullscreen', view\)\.checked/);
  assert.match(appJs, /applyPlayerState\(data\.player, \{ autoFullscreen: false \}\)/);
  assert.match(browserPlayerJs, /_tryAutoFullscreen/);
  assert.match(browserPlayerJs, /onAutoFullscreen/);
  assert.match(browserPlayerJs, /keepFullscreen/);
  assert.match(appJs, /onAutoFullscreen[\s\S]{0,200}\/api\/player\/fullscreen/);
});

test('手机遥控器：进度条可跳转（标准 /api/player/seek）且带返回键与全屏键', () => {
  const publicDir = path.join(__dirname, '..', 'public');
  const remoteHtml = fs.readFileSync(path.join(publicDir, 'remote.html'), 'utf8');
  const remoteCss = fs.readFileSync(path.join(publicDir, 'remote.css'), 'utf8');
  const remoteJs = fs.readFileSync(path.join(publicDir, 'js', 'remote.js'), 'utf8');
  const browserPlayerJs = fs.readFileSync(path.join(publicDir, 'js', 'browser-player.js'), 'utf8');
  assert.match(remoteHtml, /id="rm-progress"/);
  assert.match(remoteHtml, /data-key="back"/);
  assert.match(remoteHtml, /data-key="fullscreen"/);
  assert.match(remoteCss, /\.rm-round\.active/);
  assert.match(remoteJs, /\/api\/player\/seek/);
  assert.match(remoteJs, /updateFullscreenButton/);
  // 浏览器本地解码模式下遥控全屏缺少用户手势时的降级路径
  assert.match(browserPlayerJs, /bp-pseudo-fullscreen/);
});

test('遥控静音键与普通模式一致地基于 muted 状态切换', { timeout: 20000 }, async (t) => {
  const { app } = makeApp(t);
  await app.tvKey('mute');
  assert.equal(app.getPlayerState().muted, true, '首次静音应打开 muted');
  await app.tvKey('mute');
  assert.equal(app.getPlayerState().muted, false, '再次静音应恢复为未静音');
});

test('浏览器模式 iOS Safari 全屏：自定义全屏按钮与视频原生全屏按钮一致走原生视频全屏', () => {
  const publicDir = path.join(__dirname, '..', 'public');
  const browserPlayerJs = fs.readFileSync(path.join(publicDir, 'js', 'browser-player.js'), 'utf8');
  assert.match(browserPlayerJs, /function isIOSWebKit\(\)/);
  assert.match(browserPlayerJs, /webkitEnterFullscreen/);
  assert.match(browserPlayerJs, /webkitExitFullscreen/);
  assert.match(browserPlayerJs, /webkitbeginfullscreen/);
  assert.match(browserPlayerJs, /webkitendfullscreen/);
  assert.match(browserPlayerJs, /webkitDisplayingFullscreen/);
  // iOS 下进入原生全屏（而非无退出入口的页面内伪全屏），退出时同步服务端 fullscreen 状态
  assert.match(browserPlayerJs, /if \(isIOSWebKit\(\) && this\._canNativeVideoFullscreen\(\)\)/);
  assert.match(browserPlayerJs, /webkitendfullscreen[\s\S]{0,400}\/api\/player\/fullscreen[\s\S]{0,80}fullscreen: false/);
  assert.match(browserPlayerJs, /fullscreenDirect\(\)[\s\S]{0,300}native \|\| document\.fullscreenElement \|\| pseudo/);
});

test('遥控全屏键与普通模式一致：无播放时拒绝，播放中切换 fullscreen', { timeout: 20000 }, async (t) => {
  const { app } = makeApp(t);
  assert.ok(app.getTvState().keys.includes('fullscreen'), '遥控键列表应包含 fullscreen');
  await assert.rejects(() => app.tvKey('fullscreen'), /请先开始播放再切换全屏/);

  app.player.state.status = 'paused';
  app.player.state.media = { vodName: '测试影片', siteKey: '__direct__', vodId: 'test' };
  await app.tvKey('fullscreen');
  assert.equal(app.getPlayerState().fullscreen, true, '首次全屏应开启');
  await app.tvKey('fullscreen');
  assert.equal(app.getPlayerState().fullscreen, false, '再次全屏应退出');
});

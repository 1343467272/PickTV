'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { spawn } = require('node:child_process');
const {
  normalizeOpenMode,
  hasGuiSession,
  appWindowCandidates,
  resolveAppWindowBin,
  resolveOpenTarget,
} = require('../src/open-ui');
const { makeTempDir, freePort, waitFor } = require('./helpers');

test('normalizeOpenMode: 只接受 auto/window/browser', () => {
  assert.equal(normalizeOpenMode('auto'), 'auto');
  assert.equal(normalizeOpenMode(' WINDOW '), 'window');
  assert.equal(normalizeOpenMode('browser'), 'browser');
  assert.equal(normalizeOpenMode(''), '');
  assert.equal(normalizeOpenMode('qt'), '');
  assert.equal(normalizeOpenMode(undefined), '');
});

test('hasGuiSession: Linux 图形会话判断', () => {
  assert.equal(hasGuiSession({ platform: 'linux', env: { WAYLAND_DISPLAY: 'wayland-1' } }), true);
  assert.equal(hasGuiSession({ platform: 'linux', env: { DISPLAY: ':0' } }), true);
  assert.equal(hasGuiSession({ platform: 'linux', env: { XDG_SESSION_TYPE: 'wayland' } }), true);
  assert.equal(hasGuiSession({ platform: 'linux', env: { XDG_SESSION_TYPE: 'x11' } }), true);
  assert.equal(hasGuiSession({ platform: 'linux', env: {} }), false);
  assert.equal(hasGuiSession({ platform: 'linux', env: { XDG_SESSION_TYPE: 'tty' } }), false);
  assert.equal(hasGuiSession({ platform: 'win32', env: { DISPLAY: ':0' } }), false);
  assert.equal(hasGuiSession({ platform: 'darwin', env: { DISPLAY: ':0' } }), false);
});

test('resolveAppWindowBin: 显式环境变量优先，其次安装目录与开发构建目录', () => {
  const existsSet = (files) => (f) => files.includes(f);
  assert.deepEqual(appWindowCandidates({ appRoot: '/opt/picktv-webui', platform: 'linux' }), [
    '/opt/picktv-webui/picktv-app',
    '/opt/picktv-webui/qt/build/picktv-app',
  ]);
  assert.deepEqual(appWindowCandidates({ appRoot: '/opt/picktv-webui', platform: 'win32' }), []);
  assert.equal(resolveAppWindowBin({
    appRoot: '/opt/picktv-webui', platform: 'linux', env: { PICKTV_WEBUI_APP: '/custom/picktv-app' },
    exists: existsSet(['/custom/picktv-app', '/opt/picktv-webui/picktv-app']),
  }), '/custom/picktv-app');
  assert.equal(resolveAppWindowBin({
    appRoot: '/opt/picktv-webui', platform: 'linux', env: { PICKTV_WEBUI_APP: '/missing/app' },
    exists: existsSet(['/opt/picktv-webui/picktv-app']),
  }), '/opt/picktv-webui/picktv-app');
  assert.equal(resolveAppWindowBin({
    appRoot: '/src/webui', platform: 'linux', env: {},
    exists: existsSet(['/src/webui/qt/build/picktv-app']),
  }), '/src/webui/qt/build/picktv-app');
  assert.equal(resolveAppWindowBin({
    appRoot: '/opt/picktv-webui', platform: 'linux', env: {}, exists: () => false,
  }), '');
});

test('resolveOpenTarget: auto/window/browser 分支与回退', () => {
  const url = 'http://127.0.0.1:8095/tv.html';
  const exists = (f) => f === '/opt/picktv-webui/picktv-app';
  const win = resolveOpenTarget({
    mode: 'auto', url, appRoot: '/opt/picktv-webui', platform: 'linux',
    env: { WAYLAND_DISPLAY: 'wayland-1' }, exists,
  });
  assert.deepEqual(win, { type: 'window', file: '/opt/picktv-webui/picktv-app', args: ['--url', url] });

  const noGui = resolveOpenTarget({
    mode: 'auto', url, appRoot: '/opt/picktv-webui', platform: 'linux', env: {}, exists,
  });
  assert.equal(noGui.type, 'browser');
  assert.equal(noGui.file, 'xdg-open');
  assert.deepEqual(noGui.args, [url]);
  assert.equal(noGui.note, '');

  const forcedBrowser = resolveOpenTarget({
    mode: 'browser', url, appRoot: '/opt/picktv-webui', platform: 'linux',
    env: { WAYLAND_DISPLAY: 'wayland-1' }, exists,
  });
  assert.equal(forcedBrowser.type, 'browser');
  assert.equal(forcedBrowser.file, 'xdg-open');

  const noBin = resolveOpenTarget({
    mode: 'window', url, appRoot: '/opt/picktv-webui', platform: 'linux',
    env: { WAYLAND_DISPLAY: 'wayland-1' }, exists: () => false,
  });
  assert.equal(noBin.type, 'browser');
  assert.match(noBin.note, /独立窗口程序/);

  const windowNoGui = resolveOpenTarget({
    mode: 'window', url, appRoot: '/opt/picktv-webui', platform: 'linux', env: {}, exists,
  });
  assert.equal(windowNoGui.type, 'browser');
  assert.match(windowNoGui.note, /图形会话/);

  const nonLinux = resolveOpenTarget({
    mode: 'auto', url, appRoot: '/opt/picktv-webui', platform: 'win32', env: { DISPLAY: ':0' }, exists,
  });
  assert.equal(nonLinux.type, 'browser');
  assert.equal(nonLinux.file, 'rundll32');
});

test('server --open --window 会用独立窗口程序打开并传入页面地址', { timeout: 20000 }, async (t) => {
  const serverScript = path.join(__dirname, '..', 'server.js');
  const bundledNode = path.join(__dirname, '..', 'runtime', 'node', 'bin', 'node');
  const node = fs.existsSync(bundledNode) ? bundledNode : process.execPath;
  const port = await freePort();
  const dataDir = makeTempDir();
  const logFile = path.join(dataDir, 'fake-app.log');
  const fakeApp = path.join(dataDir, 'picktv-app');
  fs.writeFileSync(fakeApp, '#!/bin/sh\nprintf "%s\\n" "$@" > "$PICKTV_FAKE_APP_LOG"\nexec sleep 30\n', { mode: 0o755 });

  const child = spawn(node, [
    serverScript,
    '--host', '127.0.0.1',
    '--port', String(port),
    '--data-dir', dataDir,
    '--playback', 'browser',
    '--open',
    '--window',
    '--exit-on-window-close',
  ], {
    env: Object.assign({}, process.env, {
      PICKTV_WEBUI_REEXEC: '1',
      PICKTV_WEBUI_APP: fakeApp,
      PICKTV_FAKE_APP_LOG: logFile,
    }),
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let output = '';
  child.stdout.on('data', (chunk) => { output += chunk.toString(); });
  child.stderr.on('data', (chunk) => { output += chunk.toString(); });
  const exited = new Promise((resolve) => child.once('exit', (code, signal) => resolve({ code, signal })));
  t.after(async () => {
    if (child.exitCode === null) {
      try { child.kill('SIGKILL'); } catch (e) { /* ignore */ }
      await exited;
    }
  });

  const base = `http://127.0.0.1:${port}`;
  await waitFor(async () => {
    const res = await fetch(base + '/api/health');
    return res.ok && fs.existsSync(logFile);
  }, { timeout: 8000, label: '独立窗口程序被拉起' }).catch((error) => {
    throw new Error(error.message + '\n' + output);
  });

  const args = fs.readFileSync(logFile, 'utf8').trim().split('\n');
  assert.deepEqual(args, ['--url', `http://127.0.0.1:${port}/`]);
  assert.match(output, /打开方式: 独立桌面窗口/);
  assert.equal(child.exitCode, null);

  // 停止后端时一并结束它拉起的独立窗口进程。
  child.kill('SIGTERM');
  const result = await Promise.race([
    exited,
    new Promise((resolve) => setTimeout(() => resolve({ timeout: true }), 5000)),
  ]);
  assert.equal(result.timeout, undefined, 'server did not exit on SIGTERM\n' + output);
});

test('已有 PickTV 实例占用端口时，再次 --open 直接打开界面而不是报端口占用', { timeout: 20000 }, async (t) => {
  const serverScript = path.join(__dirname, '..', 'server.js');
  const bundledNode = path.join(__dirname, '..', 'runtime', 'node', 'bin', 'node');
  const node = fs.existsSync(bundledNode) ? bundledNode : process.execPath;
  const port = await freePort();
  const dataDirA = makeTempDir();
  const dataDirB = makeTempDir();
  const logFile = path.join(dataDirB, 'fake-app.log');
  const fakeApp = path.join(dataDirB, 'picktv-app');
  fs.writeFileSync(fakeApp, '#!/bin/sh\nprintf "%s\\n" "$@" > "$PICKTV_FAKE_APP_LOG"\nexit 0\n', { mode: 0o755 });

  const first = spawn(node, [
    serverScript, '--host', '127.0.0.1', '--port', String(port),
    '--data-dir', dataDirA, '--playback', 'browser',
  ], {
    env: Object.assign({}, process.env, { PICKTV_WEBUI_REEXEC: '1' }),
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const firstExited = new Promise((resolve) => first.once('exit', resolve));
  t.after(async () => {
    if (first.exitCode === null) {
      try { first.kill('SIGKILL'); } catch (e) { /* ignore */ }
      await firstExited;
    }
  });
  const base = `http://127.0.0.1:${port}`;
  await waitFor(async () => {
    const res = await fetch(base + '/api/health');
    return res.ok && (await res.json()).app === 'picktv-webui';
  }, { timeout: 8000, label: 'first picktv instance' });

  const second = spawn(node, [
    serverScript, '--host', '127.0.0.1', '--port', String(port),
    '--data-dir', dataDirB, '--playback', 'browser', '--open', '--window',
  ], {
    env: Object.assign({}, process.env, {
      PICKTV_WEBUI_REEXEC: '1',
      PICKTV_WEBUI_APP: fakeApp,
      PICKTV_FAKE_APP_LOG: logFile,
    }),
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let output = '';
  second.stdout.on('data', (chunk) => { output += chunk.toString(); });
  second.stderr.on('data', (chunk) => { output += chunk.toString(); });
  const secondResult = await new Promise((resolve) => {
    second.once('exit', (code) => resolve({ code }));
    setTimeout(() => { try { second.kill('SIGKILL'); } catch (e) { /* ignore */ } resolve({ timeout: true }); }, 6000);
  });
  assert.equal(secondResult.timeout, undefined, 'second instance did not exit\n' + output);
  assert.equal(secondResult.code, 0, output);
  assert.match(output, /已在运行（端口/);
  await waitFor(() => fs.existsSync(logFile), { timeout: 3000, label: 'fake app launched' });
  assert.deepEqual(fs.readFileSync(logFile, 'utf8').trim().split('\n'), ['--url', `http://127.0.0.1:${port}/`]);
  // 已有实例不受影响。
  assert.equal((await fetch(base + '/api/health')).ok, true);
});

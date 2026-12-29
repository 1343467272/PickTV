'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { spawn } = require('node:child_process');
const { App } = require('../src/app');
const { createHttpServer } = require('../src/http-server');
const { REPO_ROOT, makeTempDir, freePort, waitFor } = require('./helpers');

const PUBLIC_DIR = path.join(__dirname, '..', 'public');

function openWindowStream(base) {
  return new Promise((resolve, reject) => {
    const req = http.get(base + '/api/window', (res) => {
      if (res.statusCode !== 200) {
        reject(new Error('unexpected status ' + res.statusCode));
        return;
      }
      res.once('data', () => resolve({ req, res }));
      res.once('error', reject);
    });
    req.once('error', reject);
  });
}

test('window SSE endpoint reports open/close to callback', { timeout: 15000 }, async (t) => {
  const app = new App({ dataDir: makeTempDir(), playbackMode: 'browser' });
  const counts = [];
  const server = createHttpServer(app, {
    publicDir: PUBLIC_DIR,
    onWindowCountChange: (count) => counts.push(count),
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  t.after(async () => {
    try { if (server.closeAllConnections) server.closeAllConnections(); } catch (e) { /* ignore */ }
    await new Promise((resolve) => server.close(resolve));
    try { await app.stop(); } catch (e) { /* ignore */ }
  });

  assert.equal((await fetch(base + '/api/health')).ok, true);
  const first = await openWindowStream(base);
  await waitFor(() => counts[counts.length - 1] === 1, { timeout: 3000, label: 'window connected' });
  const second = await openWindowStream(base);
  await waitFor(() => counts[counts.length - 1] === 2, { timeout: 3000, label: 'second window connected' });
  first.req.destroy();
  await waitFor(() => counts[counts.length - 1] === 1, { timeout: 3000, label: 'first window closed' });
  second.req.destroy();
  await waitFor(() => counts[counts.length - 1] === 0, { timeout: 3000, label: 'last window closed' });
});

test('server exits after the last WebUI window closes, but survives reconnect', { timeout: 20000 }, async (t) => {
  const serverScript = path.join(__dirname, '..', 'server.js');
  const bundledNode = path.join(__dirname, '..', 'runtime', 'node', 'bin', 'node');
  const node = fs.existsSync(bundledNode) ? bundledNode : process.execPath;
  const port = await freePort();
  const dataDir = makeTempDir();
  const child = spawn(node, [
    serverScript,
    '--host', '127.0.0.1',
    '--port', String(port),
    '--data-dir', dataDir,
    '--playback', 'browser',
    '--exit-on-window-close',
  ], {
    env: Object.assign({}, process.env, { PICKTV_WEBUI_REEXEC: '1' }),
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let output = '';
  child.stdout.on('data', (chunk) => { output += chunk.toString(); });
  child.stderr.on('data', (chunk) => { output += chunk.toString(); });
  const exited = new Promise((resolve) => {
    child.once('exit', (code, signal) => resolve({ code, signal }));
  });
  t.after(async () => {
    if (child.exitCode === null) {
      try { child.kill('SIGKILL'); } catch (e) { /* ignore */ }
      await exited;
    }
  });

  const base = `http://127.0.0.1:${port}`;
  await waitFor(async () => {
    const res = await fetch(base + '/api/health');
    return res.ok;
  }, { timeout: 8000, label: 'webui server start' }).catch((error) => {
    throw new Error(error.message + '\n' + output);
  });

  // 窗口打开后关闭再快速重连（模拟页面刷新）：不应退出。
  const first = await openWindowStream(base);
  first.req.destroy();
  await new Promise((resolve) => setTimeout(resolve, 500));
  const second = await openWindowStream(base);
  await new Promise((resolve) => setTimeout(resolve, 2600));
  assert.equal((await fetch(base + '/api/health')).ok, true, 'server should survive window reconnect');
  assert.equal(child.exitCode, null);

  // 关闭最后一个窗口：后端自动退出。
  second.req.destroy();
  const result = await Promise.race([
    exited,
    new Promise((resolve) => setTimeout(() => resolve({ timeout: true }), 6000)),
  ]);
  assert.equal(result.timeout, undefined, 'server did not exit after window closed\n' + output);
  assert.equal(result.code, 0);
  assert.match(output, /WebUI 窗口已关闭/);
});

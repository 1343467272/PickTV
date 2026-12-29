'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { makeTempDir } = require('./helpers');
const {
  bundledNodePath,
  nodeMajor,
  resolveNodeRuntime,
  resolveSourceNodeRuntime,
  MIN_NODE_MAJOR,
} = require('../src/node-runtime');
const { SourceManager } = require('../src/source-manager');

const APP_ROOT = path.join(__dirname, '..');

function writeFakeNode(appRoot, version, { executable = true } = {}) {
  const file = bundledNodePath(appRoot);
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, `#!/bin/sh\necho ${version}\n`, { mode: executable ? 0o755 : 0o644 });
  return file;
}

test('webui integrates a bundled Node.js 18 runtime', () => {
  const runtime = resolveNodeRuntime({ appRoot: APP_ROOT, env: {} });
  assert.equal(runtime.source, 'bundled');
  assert.equal(runtime.bundled, true);
  assert.equal(runtime.available, true);
  assert.ok(runtime.version.startsWith('v18.'), `expected bundled Node 18, got ${runtime.version}`);
  assert.equal(nodeMajor(runtime.version), 18);
  assert.equal(runtime.path, bundledNodePath(APP_ROOT));
  assert.ok(fs.existsSync(runtime.path));
});

test('resolveNodeRuntime prefers bundled node over current process', () => {
  const root = makeTempDir();
  writeFakeNode(root, 'v18.20.8');
  const runtime = resolveNodeRuntime({ appRoot: root, env: {} });
  assert.equal(runtime.source, 'bundled');
  assert.equal(runtime.version, 'v18.20.8');
  assert.equal(runtime.path, bundledNodePath(root));
});

test('resolveNodeRuntime honours PICKTV_WEBUI_NODE override', () => {
  const root = makeTempDir();
  writeFakeNode(root, 'v18.20.8');
  const custom = path.join(root, 'custom-node');
  fs.writeFileSync(custom, '#!/bin/sh\necho v20.11.0\n', { mode: 0o755 });
  const runtime = resolveNodeRuntime({ appRoot: root, env: { PICKTV_WEBUI_NODE: custom } });
  assert.equal(runtime.source, 'env');
  assert.equal(runtime.bundled, false);
  assert.equal(runtime.version, 'v20.11.0');
  assert.equal(runtime.available, true);
});

test('resolveNodeRuntime falls back when bundled node is missing, broken or too old', () => {
  const missingRoot = makeTempDir();
  const missing = resolveNodeRuntime({ appRoot: missingRoot, env: {} });
  assert.equal(missing.source, 'system');
  assert.equal(missing.bundled, false);
  assert.equal(missing.path, process.execPath);

  const oldRoot = makeTempDir();
  writeFakeNode(oldRoot, 'v16.20.2');
  const old = resolveNodeRuntime({ appRoot: oldRoot, env: {} });
  assert.equal(old.source, 'system');
  assert.equal(old.path, process.execPath);

  const nonExecRoot = makeTempDir();
  writeFakeNode(nonExecRoot, 'v18.20.8', { executable: false });
  const nonExec = resolveNodeRuntime({ appRoot: nonExecRoot, env: {} });
  assert.equal(nonExec.source, 'system');
  assert.ok(MIN_NODE_MAJOR === 18);
});

test('resolveSourceNodeRuntime pins .js.md5 sources to the bundled Node 18', () => {
  const runtime = resolveSourceNodeRuntime({ appRoot: APP_ROOT });
  assert.equal(runtime.source, 'bundled');
  assert.equal(runtime.bundled, true);
  assert.equal(runtime.available, true);
  assert.equal(nodeMajor(runtime.version), 18);
  assert.equal(runtime.path, bundledNodePath(APP_ROOT));

  const sm = new SourceManager({ dataDir: makeTempDir(), store: { list: () => [] } });
  assert.equal(sm.nodeRuntime.source, 'bundled');
  assert.equal(nodeMajor(sm.nodeRuntime.version), 18);
  assert.equal(sm.nodePath, bundledNodePath(APP_ROOT));
  assert.equal(sm.getNodeRuntimeInfo().path, bundledNodePath(APP_ROOT));
});

test('resolveSourceNodeRuntime reports missing or non-18 bundled runtime', () => {
  const missingRoot = makeTempDir();
  const missing = resolveSourceNodeRuntime({ appRoot: missingRoot });
  assert.equal(missing.available, false);
  assert.match(missing.error, /未找到内置 Node\.js 18/);
  assert.equal(missing.path, bundledNodePath(missingRoot));

  const oldRoot = makeTempDir();
  writeFakeNode(oldRoot, 'v16.20.2');
  const old = resolveSourceNodeRuntime({ appRoot: oldRoot });
  assert.equal(old.available, false);
  assert.match(old.error, /不是 18/);
});

'use strict';

// Windows 平台适配单元测试（在 Linux 上通过注入 platform 运行）。

const { test } = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { defaultDataDir, resolveMpvBin, resolveFfmpegBins, openBrowserCommand } = require('../src/platform');
const { makeSocketPath } = require('../src/mpv');
const { bundledNodePath } = require('../src/node-runtime');

function tmpRoot() {
  return fs.mkdtempSync(path.join(os.tmpdir(), 'picktv-win-test-'));
}

test('defaultDataDir: Windows 使用 %APPDATA%\\picktv-webui', () => {
  const dir = defaultDataDir({ platform: 'win32', env: { APPDATA: 'C:\\Users\\t\\AppData\\Roaming' } });
  assert.strictEqual(dir, path.join('C:\\Users\\t\\AppData\\Roaming', 'picktv-webui'));
});

test('defaultDataDir: Windows 缺少 APPDATA 时回退 home\\AppData\\Roaming', () => {
  const home = os.tmpdir();
  const dir = defaultDataDir({ platform: 'win32', env: {}, home });
  assert.strictEqual(dir, path.join(home, 'AppData', 'Roaming', 'picktv-webui'));
});

test('defaultDataDir: Linux 沿用 XDG 约定', () => {
  const home = os.tmpdir();
  assert.strictEqual(
    defaultDataDir({ platform: 'linux', env: { XDG_DATA_HOME: '/xdg' }, home }),
    path.join('/xdg', 'picktv-webui'),
  );
  assert.strictEqual(
    defaultDataDir({ platform: 'linux', env: {}, home }),
    path.join(home, '.local', 'share', 'picktv-webui'),
  );
});

test('resolveMpvBin: 显式配置路径优先', () => {
  const root = tmpRoot();
  assert.strictEqual(
    resolveMpvBin({ configured: 'D:\\tools\\mpv.exe', appRoot: root, platform: 'win32', exists: () => true }),
    'D:\\tools\\mpv.exe',
  );
});

test('resolveMpvBin: Windows 优先使用内置 runtime/mpv/mpv.exe', () => {
  const root = tmpRoot();
  const bundled = path.join(root, 'runtime', 'mpv', 'mpv.exe');
  fs.mkdirSync(path.dirname(bundled), { recursive: true });
  fs.writeFileSync(bundled, 'exe');
  assert.strictEqual(resolveMpvBin({ configured: 'mpv', appRoot: root, platform: 'win32' }), bundled);
  assert.strictEqual(resolveMpvBin({ configured: '', appRoot: root, platform: 'win32' }), bundled);
});

test('resolveMpvBin: Windows 无内置 mpv 时回退 PATH', () => {
  const root = tmpRoot();
  assert.strictEqual(resolveMpvBin({ appRoot: root, platform: 'win32' }), 'mpv');
  assert.strictEqual(resolveMpvBin({ appRoot: root, platform: 'linux' }), 'mpv');
});

test('resolveFfmpegBins: Windows 优先内置 runtime/ffmpeg', () => {
  const root = tmpRoot();
  const ffmpeg = path.join(root, 'runtime', 'ffmpeg', 'ffmpeg.exe');
  const ffprobe = path.join(root, 'runtime', 'ffmpeg', 'ffprobe.exe');
  fs.mkdirSync(path.dirname(ffmpeg), { recursive: true });
  fs.writeFileSync(ffmpeg, 'exe');
  fs.writeFileSync(ffprobe, 'exe');
  const bins = resolveFfmpegBins({ appRoot: root, platform: 'win32', env: {} });
  assert.strictEqual(bins.ffmpeg, ffmpeg);
  assert.strictEqual(bins.ffprobe, ffprobe);
});

test('resolveFfmpegBins: 环境变量优先于内置', () => {
  const root = tmpRoot();
  const bins = resolveFfmpegBins({
    appRoot: root, platform: 'win32',
    env: { PICKTV_TRANSCODE_FFMPEG: 'C:\\ff.exe', PICKTV_TRANSCODE_FFPROBE: 'C:\\fp.exe' },
  });
  assert.deepStrictEqual(bins, { ffmpeg: 'C:\\ff.exe', ffprobe: 'C:\\fp.exe' });
});

test('resolveFfmpegBins: Linux 默认走 PATH', () => {
  const bins = resolveFfmpegBins({ platform: 'linux', env: {} });
  assert.deepStrictEqual(bins, { ffmpeg: 'ffmpeg', ffprobe: 'ffprobe' });
});

test('openBrowserCommand: 平台分支', () => {
  assert.strictEqual(openBrowserCommand('http://x', 'win32').file, 'rundll32');
  assert.strictEqual(openBrowserCommand('http://x', 'linux').file, 'xdg-open');
  assert.strictEqual(openBrowserCommand('http://x', 'darwin').file, 'open');
  assert.deepStrictEqual(openBrowserCommand('http://x', 'win32').args, ['url.dll,FileProtocolHandler', 'http://x']);
});

test('makeSocketPath: Windows 生成命名管道路径', () => {
  const p = makeSocketPath('win32');
  assert.ok(p.startsWith('\\\\.\\pipe\\picktv-webui-'), p);
});

test('makeSocketPath: Linux 生成 tmpdir 下的 .sock', () => {
  const p = makeSocketPath('linux');
  assert.ok(p.startsWith(os.tmpdir()));
  assert.ok(p.endsWith('.sock'));
});

test('bundledNodePath: Windows 为 node.exe，Linux 为 node', () => {
  const root = tmpRoot();
  assert.strictEqual(bundledNodePath(root, 'win32'), path.join(root, 'runtime', 'node', 'bin', 'node.exe'));
  assert.strictEqual(bundledNodePath(root, 'linux'), path.join(root, 'runtime', 'node', 'bin', 'node'));
});

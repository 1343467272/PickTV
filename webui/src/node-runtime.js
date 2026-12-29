'use strict';

// 解析 WebUI 应使用的 Node.js 运行时：
// 1. PICKTV_WEBUI_NODE 显式指定
// 2. webui/runtime/node/bin/node 内置的 Node.js 18
// 3. 当前进程的 Node.js（系统安装）
const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');

const MIN_NODE_MAJOR = 18;

function defaultAppRoot() {
  return path.resolve(__dirname, '..');
}

function bundledNodePath(appRoot, platform = process.platform) {
  // Windows 内置运行时为 runtime/node/bin/node.exe，其余为 runtime/node/bin/node
  const base = path.join(appRoot || defaultAppRoot(), 'runtime', 'node', 'bin', 'node');
  return platform === 'win32' ? base + '.exe' : base;
}

function isExecutableFile(file) {
  try {
    const stat = fs.statSync(file);
    if (!stat.isFile()) return false;
    fs.accessSync(file, fs.constants.X_OK);
    return true;
  } catch (e) {
    return false;
  }
}

function probeNodeVersion(bin) {
  try {
    return execFileSync(bin, ['-v'], {
      encoding: 'utf8',
      timeout: 4000,
      stdio: ['ignore', 'pipe', 'ignore'],
    }).trim();
  } catch (e) {
    return '';
  }
}

function nodeMajor(version) {
  const match = /^v?(\d+)/.exec(String(version || ''));
  return match ? Number(match[1]) : 0;
}

function resolveNodeRuntime({ appRoot, env } = {}) {
  const sourceEnv = env || process.env;
  const root = appRoot || defaultAppRoot();
  if (sourceEnv.PICKTV_WEBUI_NODE) {
    const custom = path.resolve(sourceEnv.PICKTV_WEBUI_NODE);
    return {
      path: custom,
      source: 'env',
      bundled: false,
      version: probeNodeVersion(custom) || '',
      available: isExecutableFile(custom),
    };
  }
  const bundled = bundledNodePath(root);
  if (isExecutableFile(bundled)) {
    const version = probeNodeVersion(bundled);
    if (nodeMajor(version) >= MIN_NODE_MAJOR) {
      return { path: bundled, source: 'bundled', bundled: true, version, available: true };
    }
  }
  return {
    path: process.execPath,
    source: 'system',
    bundled: false,
    version: process.version,
    available: true,
  };
}

// Node 点播源（.js.md5）专用：固定使用随 WebUI 集成的 Node.js 18，
// 不跟随 PICKTV_WEBUI_NODE 或系统 Node，保证源脚本运行环境与安卓端一致。
function resolveSourceNodeRuntime({ appRoot } = {}) {
  const root = appRoot || defaultAppRoot();
  const bundled = bundledNodePath(root);
  if (!isExecutableFile(bundled)) {
    return {
      path: bundled,
      source: 'bundled',
      bundled: true,
      available: false,
      version: '',
      error: `未找到内置 Node.js 18 运行时：${bundled}`,
    };
  }
  const version = probeNodeVersion(bundled);
  if (nodeMajor(version) !== MIN_NODE_MAJOR) {
    return {
      path: bundled,
      source: 'bundled',
      bundled: true,
      available: false,
      version,
      error: `内置 Node.js 运行时不是 18.x：${version || '无法执行'}`,
    };
  }
  return {
    path: bundled,
    source: 'bundled',
    bundled: true,
    available: true,
    version,
    error: '',
  };
}

module.exports = {
  MIN_NODE_MAJOR,
  bundledNodePath,
  isExecutableFile,
  probeNodeVersion,
  nodeMajor,
  resolveNodeRuntime,
  resolveSourceNodeRuntime,
};

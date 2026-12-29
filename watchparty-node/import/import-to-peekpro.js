#!/usr/bin/env node
'use strict';
// 把 watchparty-node（一起看）导入到 PeekPro 的 Node.js 项目管理布局：
//   C:\Program Files\PeekPro\data\cache\nodejs_config\<hash>\
//     index.js / index.config.js / server_config.json / __wrapper.js / nodejs_cache_meta.json / data\
// 并把配套 Lua（watchparty_party.lua）与配置安装到 PeekPro portable_config。
// 用法:
//   node import/import-to-peekpro.js [--apply] [--peekpro-dir <dir>] [--public-url <url>]
//                                    [--sync-dir <dir>] [--start] [--stop] [--lua-only] [--dry-run]
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { spawn } = require('child_process');

const ROOT = path.join(__dirname, '..');
const VERSION = require(path.join(ROOT, 'package.json')).version;

function parseArgs(argv) {
  const out = { dry: true };
  for (let i = 2; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--apply') out.dry = false;
    else if (a === '--lua-only') out.luaOnly = true;
    else if (a === '--start') out.start = true;
    else if (a === '--stop') out.stop = true;
    else if (a.startsWith('--peekpro-dir=')) out.peekproDir = a.split('=')[1];
    else if (a.startsWith('--public-url=')) out.publicUrl = a.split('=')[1];
    else if (a.startsWith('--sync-dir=')) out.syncDir = a.split('=')[1];
    else if (a.startsWith('--port=')) out.port = a.split('=')[1];
    else if (a === '--dry-run') out.dry = true;
  }
  return out;
}

const args = parseArgs(process.argv);
const PEEKPRO_DIR = args.peekproDir || process.env.PEEKPRO_DIR || 'C:\\Program Files\\PeekPro';
const NODEJS_CONFIG = path.join(PEEKPRO_DIR, 'data', 'cache', 'nodejs_config');
const HASH = crypto.createHash('md5').update('picktv-watchparty-node@' + VERSION).digest('hex');
const USER_NODE_DIR = process.env.APPDATA
  ? path.join(process.env.APPDATA, 'com.example', 'PeekPro', 'nodejs_config_local')
  : null;
let TARGET_DIR = args.syncDir || path.join(NODEJS_CONFIG, HASH);
let DATA_DIR = path.join(TARGET_DIR, 'data');

function log(msg) { console.log((args.dry ? '[dry-run] ' : '[import] ') + msg); }
function ensure(dir) { try { fs.mkdirSync(dir, { recursive: true }); } catch (e) { throw e; } }
function writable(dir) {
  try {
    ensure(dir);
    const probe = path.join(dir, '.wprobe');
    fs.writeFileSync(probe, 'ok');
    fs.unlinkSync(probe);
    return true;
  } catch (e) { return false; }
}
function userMpvDir() {
  const candidates = [
    process.env.APPDATA ? path.join(process.env.APPDATA, 'PeekPro', 'mpv') : '',
    process.env.APPDATA ? path.join(process.env.APPDATA, 'com.example', 'PeekPro', 'mpv') : '',
  ];
  return candidates.filter(Boolean).find((d) => writable(d)) || (process.env.APPDATA ? path.join(process.env.APPDATA, 'PeekPro', 'mpv') : null);
}
function writeIf(rel, content) {
  const p = path.join(TARGET_DIR, rel);
  ensure(path.dirname(p));
  if (!args.dry) fs.writeFileSync(p, content, 'utf8');
  log('写入 ' + rel + (args.dry ? '' : ' (' + fs.statSync(p).size + ' B)'));
}
function copyIf(rel) {
  const src = path.join(ROOT, rel);
  const dst = path.join(TARGET_DIR, rel);
  ensure(path.dirname(dst));
  if (!args.dry) fs.copyFileSync(src, dst);
  log('复制 ' + rel);
}

function wrapperJs() {
  return `// 一起看 watchparty-node 启动包装（兼容 PeekPro Node.js 项目管理：catServerFactory / server_port.txt / "Run on <port>"）
const http = require('http');
const fs = require('fs');
const path = require('path');

const PROJECT_DIR = '${TARGET_DIR.replace(/\\/g, '\\\\')}';

globalThis.catServerFactory = function (handle) {
  const server = http.createServer(handle);
  server.on('error', function (err) {
    if (err.code === 'ERR_HTTP_HEADERS_SENT') return;
    console.error('[Server] 服务器错误:', err.message);
  });
  server.on('listening', function () {
    const port = server.address().port;
    console.log('Run on ' + port);
    try { fs.writeFileSync(path.join(PROJECT_DIR, 'server_port.txt'), String(port), 'utf8'); } catch (e) { /* ignore */ }
  });
  return server;
};

let config = {};
try {
  const cfgModule = require(path.join(PROJECT_DIR, 'index.config.js'));
  config = cfgModule.default || cfgModule;
} catch (e) { /* 空配置 */ }
try {
  const serverConfig = require(path.join(PROJECT_DIR, 'server_config.json'));
  if (serverConfig && serverConfig.url) config.server = serverConfig;
} catch (e) { /* ignore */ }

const indexModule = require(path.join(PROJECT_DIR, 'index.js'));
if (typeof indexModule.start === 'function') {
  indexModule.start(config).then(function () {
    console.log('watchparty started, dataDir=' + (config.dataDir || ''));
  }).catch(function (e) {
    console.error('服务器启动失败:', e && e.stack || e);
    process.exit(1);
  });
} else {
  console.error('index.js 中未找到 start 函数');
  process.exit(1);
}

function stopServer() {
  if (typeof indexModule.stop === 'function') {
    indexModule.stop().then(function () { process.exit(0); }).catch(function () { process.exit(1); });
  } else { process.exit(0); }
}
process.on('SIGTERM', stopServer);
process.on('SIGINT', stopServer);
`;
}

function indexConfigJs(dataDir, publicUrl) {
  return `module.exports = {
  default: {
    dataDir: '${dataDir.replace(/\\/g, '\\\\')}',
    listenAddr: '0.0.0.0:${args.port || '8090'}',
    publicUrl: '${publicUrl || ''}',
    createKey: process.env.CREATE_KEY || 'watchparty',
    peekproDir: '${PEEKPRO_DIR.replace(/\\/g, '\\\\')}',
    peekproStateFile: process.env.PEEKPRO_STATE_FILE || '',
    spiderSiteKey: 'watchparty',
    spiderType: 3,
    spiderSiteName: '一起看',
    sites: { list: [{ key: 'nodejs_watchparty', name: '一起看', type: 3, enable: true, searchable: 1, quickSearch: 1, filterable: 1, changeable: 0 }] }
  }
};
`;
}

// ---------- Lua 安装（优先 portable_config；无写权限则降级到用户 mpv 配置目录） ----------
function installLua(dataDir) {
  const statusFile = path.join(dataDir, 'peekpro', 'party_status.json');
  const cmdFile = path.join(dataDir, 'peekpro', 'party_cmd.json');
  const luaSrc = path.join(ROOT, 'src', 'peekpro', 'party.lua');
  const confText =
    '# 一起看 PeekPro 同步辅助脚本配置（由 watchparty-node 安装）\n' +
    'status_file=' + statusFile + '\n' +
    'cmd_file=' + cmdFile + '\n';
  let scriptsDir = '';
  let optsDir = '';
  const portableScripts = path.join(PEEKPRO_DIR, 'portable_config', 'scripts');
  const portableOpts = path.join(PEEKPRO_DIR, 'portable_config', 'script-opts');
  const userMpvDir = (() => {
    const candidates = [
      process.env.APPDATA ? path.join(process.env.APPDATA, 'PeekPro', 'mpv') : '',
      process.env.APPDATA ? path.join(process.env.APPDATA, 'com.example', 'PeekPro', 'mpv') : '',
    ];
    return candidates.filter(Boolean).find((d) => writable(d)) || null;
  })();
  if (writable(portableScripts) && writable(portableOpts)) {
    scriptsDir = portableScripts; optsDir = portableOpts;
  } else if (userMpvDir) {
    scriptsDir = path.join(userMpvDir, 'scripts');
    optsDir = path.join(userMpvDir, 'script-opts');
    log('Program Files 不可写，改用用户配置目录: ' + userMpvDir + '（如需写入 portable_config 请以管理员身份运行）');
  } else {
    log('错误：找不到可写的 PeekPro mpv 脚本目录');
    return;
  }
  if (!args.dry) {
    ensure(scriptsDir); ensure(optsDir); ensure(path.dirname(statusFile));
    fs.copyFileSync(luaSrc, path.join(scriptsDir, 'watchparty_party.lua'));
    fs.writeFileSync(path.join(optsDir, 'watchparty_party.conf'), confText, 'utf8');
  }
  log('Lua -> ' + path.join(scriptsDir, 'watchparty_party.lua'));
  log('conf -> ' + path.join(optsDir, 'watchparty_party.conf'));
  log('      status_file=' + statusFile);
  log('      cmd_file=' + cmdFile);
}

// ---------- 主流程 ----------
function main() {
  log('PeekPro 目录: ' + PEEKPRO_DIR);
  log('目标项目目录: ' + TARGET_DIR);

  if (args.luaOnly) {
    // 仅安装 Lua（独立运行模式，数据目录用项目自身 data）
    installLua(path.join(ROOT, 'data'));
    return;
  }

  if (!fs.existsSync(NODEJS_CONFIG)) {
    log('未找到 PeekPro nodejs_config 目录（' + NODEJS_CONFIG + '），请确认 PEEKPRO_DIR');
    process.exit(1);
  }
  // 若 Program Files 不可写，降级到用户目录（PeekPro 管理面板无法自动发现时用 --sync-dir 指向其实际项目目录）
  if (!args.syncDir && !writable(NODEJS_CONFIG) && USER_NODE_DIR) {
    log('Program Files 的 nodejs_config 不可写，改用用户目录: ' + USER_NODE_DIR);
    TARGET_DIR = path.join(USER_NODE_DIR, HASH);
    DATA_DIR = path.join(TARGET_DIR, 'data');
  }

  // 1) 项目布局（整棵 src/ 打进受管目录，index.js 依赖 ./src/*）
  copyIf('index.js');
  {
    const srcDir = path.join(ROOT, 'src');
    const dstDir = path.join(TARGET_DIR, 'src');
    if (!args.dry) fs.cpSync(srcDir, dstDir, { recursive: true });
    log('复制 src/ （共 ' + fs.readdirSync(srcDir, { recursive: true }).length + ' 个文件）');
  }
  writeIf('index.config.js', indexConfigJs(DATA_DIR, args.publicUrl));
  writeIf('server_config.json', JSON.stringify({ url: args.publicUrl || '', authorization: '' }, null, 2));
  writeIf('__wrapper.js', wrapperJs());
  writeIf('nodejs_cache_meta.json', JSON.stringify({
    projectName: 'picktv-watchparty-node', version: VERSION, hash: HASH,
    installedAt: new Date().toISOString(), runtimeCacheVersion: 'nodejs-runtime-2026-07-18-v2',
  }, null, 2));
  writeIf('data/.keep', '');
  writeIf('wexfnwconfig.json', JSON.stringify({
    config: { sites: { list: [{ key: 'nodejs_watchparty', name: '一起看', type: 3, enable: true, searchable: 1, quickSearch: 1, filterable: 1, changeable: 0 }] } },
    _meta: { updatedAt: Date.now(), project: 'picktv-watchparty-node' },
  }, null, 2));
  if (!args.dry) ensure(DATA_DIR);

  // 2) Lua 安装（数据目录指向受管项目 data）
  installLua(DATA_DIR);

  // 3) 启动 / 停止（使用 PeekPro 自带 Node）
  const nodeExe = path.join(PEEKPRO_DIR, 'data', 'nodejs', 'node.exe');
  if (args.start) {
    if (!fs.existsSync(nodeExe)) { log('未找到 ' + nodeExe); process.exit(1); }
    const logFile = path.join(TARGET_DIR, 'peekpro_node_project.log');
    const pidFile = path.join(TARGET_DIR, 'server.pid');
    if (fs.existsSync(pidFile)) {
      const oldPid = Number(fs.readFileSync(pidFile, 'utf8'));
      try { process.kill(oldPid, 0); log('服务已在运行（pid ' + oldPid + '），如需重启先 --stop'); return; } catch (e) { /* 旧进程已退出 */ }
    }
    const child = spawn(nodeExe, [path.join(TARGET_DIR, '__wrapper.js')], {
      cwd: TARGET_DIR, stdio: ['ignore', 'ignore', 'inherit'], detached: false,
    });
    const fd = fs.openSync(logFile, 'a');
    child.stdout.on('data', (d) => fs.appendFileSync(logFile, d));
    if (!args.dry) {
      fs.writeFileSync(pidFile, String(child.pid), 'utf8');
      log('已启动（pid ' + child.pid + '），日志: ' + logFile);
    }
  } else if (args.stop) {
    const pidFile = path.join(TARGET_DIR, 'server.pid');
    if (fs.existsSync(pidFile)) {
      const pid = Number(fs.readFileSync(pidFile, 'utf8'));
      try { process.kill(pid); log('已发送停止信号 pid ' + pid); } catch (e) { log('进程不存在: ' + e.message); }
      if (!args.dry) fs.unlinkSync(pidFile);
    } else {
      log('没有 server.pid');
    }
  }

  if (args.dry) log('以上为演练（dry-run），加 --apply 实际写入。');
  log('完成。提示：如使用 PeekPro 自身的“Node.js 项目管理/本地脚本导入”，可把本项目的 index.js 导入后，再用 --sync-dir=<该目录> 复用本工具安装 Lua。');
}

if (require.main === module) main();
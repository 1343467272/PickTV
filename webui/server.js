#!/usr/bin/env node
'use strict';

const path = require('path');
const os = require('os');
const fs = require('fs');
const http = require('http');
const { spawn } = require('child_process');
const { App, APP_VERSION, normalizePlaybackMode } = require('./src/app');
const { createHttpServer } = require('./src/http-server');
const { resolveNodeRuntime } = require('./src/node-runtime');
const { defaultDataDir: platformDefaultDataDir, openBrowserCommand } = require('./src/platform');
const { resolveOpenTarget } = require('./src/open-ui');


// 探测端口上是否已有 PickTV WebUI 在运行（而不是其他程序占用端口）。
function probeExistingPickTv(port, timeoutMs = 500) {
  return new Promise((resolve) => {
    let settled = false;
    const finish = (value) => {
      if (!settled) {
        settled = true;
        resolve(value);
      }
    };
    let req;
    try {
      req = http.get({ host: '127.0.0.1', port, path: '/api/health', timeout: timeoutMs }, (res) => {
        let body = '';
        res.setEncoding('utf8');
        res.on('data', (chunk) => { if (body.length < 4096) body += chunk; });
        res.on('end', () => {
          try {
            const data = JSON.parse(body);
            finish(res.statusCode === 200 && data && data.ok === true && data.app === 'picktv-webui' ? data : null);
          } catch (e) {
            finish(null);
          }
        });
        res.on('error', () => finish(null));
      });
    } catch (e) {
      finish(null);
      return;
    }
    req.on('timeout', () => {
      req.destroy();
      finish(null);
    });
    req.on('error', () => finish(null));
  });
}

function parseArgs(argv) {
  const options = { open: false, exitOnWindowClose: false, window: false, browser: false };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--open' || arg === '-o') options.open = true;
    else if (arg === '--window' || arg === '--app-window') options.window = true;
    else if (arg === '--browser') options.browser = true;
    else if (arg === '--exit-on-window-close' || arg === '--auto-close') options.exitOnWindowClose = true;
    else if (arg === '--host') options.host = argv[++i];
    else if (arg.startsWith('--host=')) options.host = arg.slice(7);
    else if (arg === '--port' || arg === '-p') options.port = argv[++i];
    else if (arg.startsWith('--port=')) options.port = arg.slice(7);
    else if (arg === '--data-dir') options.dataDir = argv[++i];
    else if (arg.startsWith('--data-dir=')) options.dataDir = arg.slice(11);
    else if (arg === '--playback') options.playback = argv[++i];
    else if (arg.startsWith('--playback=')) options.playback = arg.slice(11);
    else if (arg === '--version' || arg === '-v') options.version = true;
    else if (arg === '--help' || arg === '-h') options.help = true;
  }
  return options;
}

function defaultDataDir() {
  return platformDefaultDataDir();
}

function printHelp() {
  process.stdout.write(`PickTV WebUI ${APP_VERSION} — 本机网页界面（Linux / Windows）+ mpv / 浏览器本地解码

用法: node server.js [选项]

选项:
  -p, --port <端口>      监听端口（默认 8095，也可用 PICKTV_WEBUI_PORT）
      --host <地址>      监听地址（默认 127.0.0.1，也可用 PICKTV_WEBUI_HOST）
      --data-dir <目录>  数据目录（默认 ~/.local/share/picktv-webui，Windows 为 %APPDATA%\\picktv-webui）
      --playback <模式>  mpv（本机原生窗口，默认）或 browser（远程/Docker，浏览器本地解码）
  -o, --open             启动后自动打开 WebUI 窗口（Linux 桌面优先独立窗口，否则默认浏览器；
                         TV 默认模式下始终自动打开电视界面）
      --window           用独立桌面窗口打开 WebUI（找不到窗口程序/无图形会话时回退浏览器）
      --browser          强制用默认浏览器打开 WebUI
                         （也可用环境变量 PICKTV_WEBUI_OPEN_MODE=auto|window|browser）
      --exit-on-window-close
                         关闭最后一个 WebUI 窗口后自动退出后端（最小化不会退出）
  -v, --version          显示版本
  -h, --help             显示帮助

也可用环境变量 PICKTV_WEBUI_PLAYBACK=mpv|browser。浏览器模式由 Node 服务解析
点播源与弹幕，并在浏览器播放时按需转码为 H.264/AAC HLS（优先 VAAPI，失败回退 CPU；
完整原片时长进度条、分片预取缓存）；直播/不可用/失败时回退 /api/stream 原始流。
手机浏览器可把播放交给外置 mpv 类 App（直接拉取原始流，不经过服务端转码）。

内置 Node.js 18 运行时（runtime/node/bin/node），缺失时回退到系统 Node.js 18+。
可用 PICKTV_WEBUI_NODE 指定 WebUI 主服务使用的 Node 可执行文件。
Node 点播源（.js.md5）始终使用内置 Node.js 18（runtime/node/bin/node）运行。
只支持 .js.md5 Node 点播源。
`);
}

function reexecWithBundledNode(runtime) {
  if (!runtime.bundled) return Promise.resolve(false);
  if (process.env.PICKTV_WEBUI_REEXEC === '1') return Promise.resolve(false);
  if (path.resolve(process.execPath) === path.resolve(runtime.path)) return Promise.resolve(false);
  return new Promise((resolve) => {
    const child = spawn(runtime.path, [path.resolve(__filename), ...process.argv.slice(2)], {
      stdio: 'inherit',
      env: Object.assign({}, process.env, { PICKTV_WEBUI_REEXEC: '1' }),
    });
    child.once('error', (error) => {
      process.stderr.write(`内置 Node.js 启动失败，改用当前运行时: ${error.message}\n`);
      resolve(false);
    });
    child.once('exit', (code, signal) => {
      process.exit(code == null ? (signal ? 1 : 0) : code);
    });
  });
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) {
    printHelp();
    return;
  }
  if (args.version) {
    process.stdout.write(APP_VERSION + '\n');
    return;
  }
  const runtime = resolveNodeRuntime({ appRoot: __dirname });
  if (await reexecWithBundledNode(runtime)) return;
  if (runtime.source === 'env' && !runtime.available) {
    process.stderr.write(`PICKTV_WEBUI_NODE 指向的 Node.js 不存在或不可执行: ${runtime.path}\n`);
    process.exit(1);
  }
  const playbackMode = normalizePlaybackMode(args.playback !== undefined ? args.playback : (process.env.PICKTV_WEBUI_PLAYBACK || 'mpv'));
  if (!playbackMode) {
    process.stderr.write('播放模式无效，请使用 mpv 或 browser\n');
    process.exit(2);
  }
  const port = Number(args.port || process.env.PICKTV_WEBUI_PORT || 8095);
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    process.stderr.write('端口无效\n');
    process.exit(2);
  }
  const dataDir = path.resolve(args.dataDir || process.env.PICKTV_WEBUI_DATA || defaultDataDir());
  fs.mkdirSync(dataDir, { recursive: true });

  const app = new App({ dataDir, version: APP_VERSION, playbackMode });
  const tvDefaultMode = !!(app.getPublicSettings().tv && app.getPublicSettings().tv.defaultMode);
  // 显式 --host / 环境变量优先；否则 TV 模式默认模式监听 0.0.0.0，方便手机局域网遥控。
  const explicitHost = args.host || process.env.PICKTV_WEBUI_HOST;
  const host = explicitHost || (tvDefaultMode ? '0.0.0.0' : '127.0.0.1');
  if (tvDefaultMode && !explicitHost) {
    process.stdout.write('  TV 模式已开启：监听 0.0.0.0，手机可在同一局域网访问遥控器（仅可信网络使用）\n');
  }
  const openRequested = args.open || tvDefaultMode;
  const openMode = args.window
    ? 'window'
    : (args.browser ? 'browser' : (process.env.PICKTV_WEBUI_OPEN_MODE || 'auto'));
  const displayHost = host === '0.0.0.0' || host === '::' ? '127.0.0.1' : host;
  const localUiUrl = tvDefaultMode
    ? `http://127.0.0.1:${port}/tv.html`
    : `http://127.0.0.1:${port}/`;

  // 已有 PickTV 实例占用该端口时不再报错退出：像再次点击桌面图标一样，直接打开/前置
  // 它的界面（独立窗口版通过 Qt 单实例激活已有窗口；否则用默认浏览器打开）。
  if (openRequested && await probeExistingPickTv(port)) {
    const target = resolveOpenTarget({ mode: openMode, url: localUiUrl, appRoot: __dirname });
    const opener = target.type === 'window'
      ? { file: target.file, args: target.args }
      : { file: target.file, args: target.args };
    try {
      const child = spawn(opener.file, opener.args, { detached: true, stdio: 'ignore' });
      child.on('error', (error) => {
        process.stderr.write(`打开已有 PickTV 界面失败: ${error.message}\n`);
      });
      child.unref();
      process.stdout.write(target.type === 'window'
        ? `PickTV WebUI 已在运行（端口 ${port}），已打开独立桌面窗口\n`
        : `PickTV WebUI 已在运行（端口 ${port}），已用默认浏览器打开界面\n`);
      return;
    } catch (e) { /* 落到下面正常的端口占用报错 */ }
  }
  let server = null;
  let stopping = false;
  let windowShutdownTimer = null;
  let windowSeen = false;
  let appWindowChild = null;

  const shutdown = async (reason) => {
    if (stopping) return;
    stopping = true;
    if (windowShutdownTimer) {
      clearTimeout(windowShutdownTimer);
      windowShutdownTimer = null;
    }
    process.stdout.write(`\n${reason}，正在退出…\n`);
    // 后端被外部停止（SIGINT/SIGTERM）时一并关掉自己拉起的独立窗口，避免留下空壳窗口。
    try {
      if (appWindowChild && appWindowChild.exitCode === null) appWindowChild.kill('SIGTERM');
    } catch (e) { /* ignore */ }
    try { server && server.close(); } catch (e) { /* ignore */ }
    try { await app.stop(); } catch (e) { /* ignore */ }
    setTimeout(() => process.exit(0), 200).unref();
  };

  const handleWindowCountChange = (count) => {
    if (!args.exitOnWindowClose) return;
    if (count > 0) {
      windowSeen = true;
      if (windowShutdownTimer) {
        clearTimeout(windowShutdownTimer);
        windowShutdownTimer = null;
      }
      return;
    }
    // 页面刷新/跳转会先断开再重连，留出宽限时间；最小化不会断开连接。
    if (!windowSeen || stopping || windowShutdownTimer) return;
    windowShutdownTimer = setTimeout(() => {
      windowShutdownTimer = null;
      if (!stopping) shutdown('WebUI 窗口已关闭');
    }, 2000);
    if (windowShutdownTimer.unref) windowShutdownTimer.unref();
  };

  server = createHttpServer(app, {
    publicDir: path.join(__dirname, 'public'),
    onWindowCountChange: handleWindowCountChange,
  });

  await new Promise((resolve, reject) => {
    server.once('error', (error) => {
      if (error.code === 'EADDRINUSE') {
        reject(new Error(`端口 ${port} 已被占用，请使用 --port 指定其他端口`));
      } else {
        reject(error);
      }
    });
    server.listen(port, host, () => resolve());
  });

  const url = `http://${displayHost}:${port}/`;
  const openUrl = tvDefaultMode ? `http://${displayHost}:${port}/tv.html` : url;
  process.stdout.write(`PickTV WebUI ${APP_VERSION} 已启动\n`);
  process.stdout.write(`  界面地址: ${url}\n`);
  if (tvDefaultMode) {
    process.stdout.write(`  TV 界面  : ${openUrl}\n`);
    // 列出局域网地址，方便手机直接打开遥控器页面
    const addresses = [];
    for (const list of Object.values(os.networkInterfaces())) {
      for (const item of list || []) {
        if (item && item.family === 'IPv4' && !item.internal && item.address) addresses.push(item.address);
      }
    }
    const score = (ip) => {
      const parts = ip.split('.').map(Number);
      if (parts[0] === 192 && parts[1] === 168) return 0;
      if (parts[0] === 10) return 1;
      if (parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31) return 2;
      return 3;
    };
    addresses.sort((a, b) => score(a) - score(b));
    for (const ip of addresses.slice(0, 3)) {
      process.stdout.write(`  手机遥控 : http://${ip}:${port}/remote.html\n`);
    }
  }
  process.stdout.write(`  数据目录: ${dataDir}\n`);
  const runtimeLabel = runtime.source === 'bundled' ? '内置' : (runtime.source === 'env' ? '指定' : '系统');
  process.stdout.write(`  Node 运行时: ${runtime.version || '未知'}（${runtimeLabel} ${runtime.path}）\n`);
  if (playbackMode === 'browser') {
    const tc = app.transcode ? app.transcode.getInfo() : null;
    if (tc && tc.available) {
      process.stdout.write(`  播放器  : 浏览器解码 + 服务端按需转码（${tc.mode === 'vaapi' ? 'VAAPI 硬解硬编' : 'CPU libx264'}，${tc.segmentSec}s 分片，预取 ${tc.prefetch} 片，缓存 ${tc.cacheMb}MB）\n`);
    } else {
      process.stdout.write('  播放器  : 浏览器本地解码（未检测到可用的 ffmpeg/ffprobe，服务端转码不可用，直接播放原始流）\n');
    }
  }
  else if (app.mpvInfo.available) process.stdout.write(`  播放器  : ${app.mpvInfo.version || 'mpv'} (${app.mpvInfo.path})\n`);
  else process.stdout.write(`  播放器  : 未检测到 mpv — ${app.mpvInfo.error || '请安装 mpv'}\n`);
  if (args.exitOnWindowClose) process.stdout.write('  退出方式: 关闭 WebUI 窗口（最小化不会退出）或按 Ctrl+C\n');
  else process.stdout.write('  按 Ctrl+C 退出\n');

  app.start().catch((error) => {
    process.stderr.write(`初始化失败: ${error.message || error}\n`);
  });

  const openBrowser = (targetUrl) => {
    const opener = openBrowserCommand(targetUrl);
    try {
      const child = spawn(opener.file, opener.args, { detached: true, stdio: 'ignore' });
      child.on('error', (error) => {
        process.stderr.write(`自动打开 WebUI 窗口失败: ${error.message}\n`);
      });
      child.unref();
    } catch (e) { /* ignore */ }
  };

  const openUi = () => {
    const target = resolveOpenTarget({ mode: openMode, url: openUrl, appRoot: __dirname });
    if (target.type !== 'window') {
      if (target.note) process.stdout.write(`  ${target.note}\n`);
      openBrowser(openUrl);
      return;
    }
    process.stdout.write('  打开方式: 独立桌面窗口\n');
    const startedAt = Date.now();
    let fellBack = false;
    const fallbackToBrowser = (reason) => {
      if (fellBack || stopping) return;
      fellBack = true;
      process.stderr.write(`${reason}，改用默认浏览器打开\n`);
      openBrowser(openUrl);
    };
    let child;
    try {
      child = spawn(target.file, target.args, { stdio: 'inherit' });
    } catch (error) {
      fallbackToBrowser(`独立窗口启动失败: ${error.message}`);
      return;
    }
    appWindowChild = child;
    child.on('error', (error) => {
      if (appWindowChild === child) appWindowChild = null;
      fallbackToBrowser(`独立窗口启动失败: ${error.message}`);
    });
    child.on('exit', (code) => {
      if (appWindowChild === child) appWindowChild = null;
      // 启动数秒内异常退出（缺库、显示环境不可用等）时回退浏览器；正常关闭(code=0)不处理。
      if (code && Date.now() - startedAt < 5000) {
        fallbackToBrowser(`独立窗口异常退出（${code}）`);
      }
    });
  };

  if (openRequested) openUi();

  process.on('SIGINT', () => shutdown('收到 SIGINT'));
  process.on('SIGTERM', () => shutdown('收到 SIGTERM'));
  process.on('unhandledRejection', (error) => {
    process.stderr.write('[unhandledRejection] ' + (error && error.stack ? error.stack : String(error)) + '\n');
  });
}

main().catch((error) => {
  process.stderr.write(`启动失败: ${error.message || error}\n`);
  process.exit(1);
});

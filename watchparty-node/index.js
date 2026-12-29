#!/usr/bin/env node
'use strict';
// 一起看（watchparty）Node.js 服务端
// - 独立运行: node index.js serve
// - PeekPro Node.js 项目管理启动: 导出 start(config)/stop()（由 __wrapper.js 调用）
const http = require('http');
const fs = require('fs');
const path = require('path');

const { loadConfig } = require('./src/config');
const { Store } = require('./src/store');
const { Signer } = require('./src/tokens');
const { WsBus, Heartbeat } = require('./src/ws');
const { LiveKit } = require('./src/livekit');
const { createServerApp } = require('./src/http');
const { PeekProDriver } = require('./src/peekpro/driver');
const { Resolver } = require('./src/peekpro/resolver');

let runtime = null;

async function start(extra) {
  if (runtime) return runtime.info;
  const cfg = loadConfig(extra || {});
  const store = new Store(cfg.databasePath);
  store.load();
  const signer = new Signer(cfg.sessionSecret);
  const bus = new WsBus();
  const heartbeat = new Heartbeat(bus);
  const livekit = new LiveKit(cfg);
  const driver = new PeekProDriver({ cfg, bus });
  const resolver = new Resolver({ peekproDir: cfg.peekproDir, spiderPort: cfg.spiderPort, cacheTtlMs: cfg.resolverCacheTtlMs });

  const ctx = { cfg, store, signer, bus, livekit, driver: null, resolver: null };
  const app = createServerApp(ctx);
  ctx.driver = driver;
  ctx.resolver = resolver;
  driver.internal = app.internal;
  driver.setResolver(resolver);
  driver.startTimers();

  bus.setup((conn, text) => {
    let msg;
    try { msg = JSON.parse(text); } catch (e) { return; }
    if (!msg || typeof msg !== 'object') return;
    try {
      if (msg.type === 'hello' && typeof msg.sessionToken === 'string') {
        const claims = signer.verify(msg.sessionToken);
        const p = store.participantSafe(claims.room, claims.participant);
        if (!p || p.deviceId !== claims.device || !p.active) return;
        bus.subscribe(conn, claims.room);
        conn.sendText(JSON.stringify({ type: 'hello-ok', room: claims.room, participantId: claims.participant }));
      } else if (msg.type === 'heartbeat') {
        conn.sendText(JSON.stringify({ type: 'pong', serverTime: Date.now() }));
      }
    } catch (e) { /* 无效会话直接忽略 */ }
  });
  bus.heartbeat = heartbeat;
  heartbeat.bus = bus;
  heartbeat.start();

  let server = null;
  let port = 0;
  let host = cfg.host;
  let managed = false;

  // PeekPro 项目管理模式：使用其 catServerFactory（自动写 server_port.txt 并输出 "Run on <port>"）
  if (typeof globalThis.catServerFactory === 'function') {
    managed = true;
    server = globalThis.catServerFactory(app.handler);
    bus.attach(server);
    await new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen(0, '0.0.0.0', () => {
        port = server.address().port;
        resolve();
      });
    });
  } else {
    server = http.createServer(app.handler);
    bus.attach(server);
    await new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen(cfg.port, cfg.host, () => {
        port = server.address().port;
        resolve();
      });
    });
    const portFile = path.join(cfg.dataDir, 'server_port.txt');
    try { fs.mkdirSync(cfg.dataDir, { recursive: true }); fs.writeFileSync(portFile, String(port), 'utf8'); } catch (e) { /* ignore */ }
    console.log('一起看服务器已启动: http://' + host + ':' + port + '  (公网地址: ' + cfg.publicUrl + ')');
  }

  const cleanupTimer = setInterval(() => {
    try { app.cleanupTick(); } catch (e) { console.error('[cleanup] error:', e.message); }
  }, 5000);
  if (cleanupTimer.unref) cleanupTimer.unref();

  runtime = { cfg, store, signer, bus, heartbeat, livekit, driver, resolver, app, server, cleanupTimer, managed };
  runtime.info = { port, url: 'http://' + host + ':' + port, publicUrl: cfg.publicUrl, managed };
  return runtime.info;
}

async function stop() {
  if (!runtime) return;
  if (runtime.cleanupTimer) clearInterval(runtime.cleanupTimer);
  if (runtime.heartbeat) runtime.heartbeat.stop();
  if (runtime.driver) runtime.driver.stopTimers();
  if (runtime.driver) runtime.driver.deactivate();
  await new Promise((resolve) => {
    const done = () => resolve();
    if (!runtime.server) return done();
    try { runtime.server.close(done); } catch (e) { done(); }
    setTimeout(done, 500).unref();
  });
  try { runtime.store.persist(); } catch (e) { /* ignore */ }
  runtime = null;
}

// CLI
if (require.main === module) {
  const cmd = process.argv[2] || 'serve';
  if (cmd === 'serve') {
    start()
      .then((info) => {
        console.log('[watchparty] listening', info.url, 'managed=' + info.managed);
      })
      .catch((err) => {
        console.error('[watchparty] 启动失败:', err.message);
        process.exit(1);
      });
    const shutdown = () => {
      stop().then(() => {
        console.log('[watchparty] 已停止');
        process.exit(0);
      });
    };
    process.on('SIGINT', shutdown);
    process.on('SIGTERM', shutdown);
  } else if (cmd === 'version') {
    console.log(require('./package.json').version);
  } else {
    console.error('用法: node index.js [serve|version]');
    process.exit(1);
  }
}

module.exports = { start, stop, loadConfig, Store, Signer, WsBus, LiveKit, createServerApp, PeekProDriver };
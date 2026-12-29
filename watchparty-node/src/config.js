'use strict';
// 环境配置：默认值 + env 覆盖；兼容 PeekPro Node.js 项目管理传入的 config 对象。
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const fs = require('fs');

const ROOM_CODE_ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ0123456789';
const ROOM_CODE_LENGTH = 6;
const MAX_SOURCE_URL_LENGTH = 4096;
const TOPIC = 'picktv.watchparty.v1';

function defaultDataDir() {
  return path.join(__dirname, '..', 'data');
}

function defaultPublicUrl(port) {
  const nets = os.networkInterfaces();
  let ip = '127.0.0.1';
  for (const name of Object.keys(nets || {})) {
    for (const net of nets[name] || []) {
      if (net.family === 'IPv4' && !net.internal) { ip = net.address; break; }
    }
    if (ip !== '127.0.0.1') break;
  }
  return 'http://' + ip + ':' + port;
}

function loadSecret(dataDir) {
  const file = path.join(dataDir, 'session-secret');
  try {
    const existing = fs.readFileSync(file, 'utf8').trim();
    if (existing.length >= 32) return existing;
  } catch (e) { /* missing */ }
  const secret = crypto.randomBytes(32).toString('hex');
  try { fs.mkdirSync(dataDir, { recursive: true }); fs.writeFileSync(file, secret, 'utf8'); } catch (e) { /* ignore */ }
  return secret;
}

function parseListen(addr) {
  addr = String(addr || '0.0.0.0:8090');
  const idx = addr.lastIndexOf(':');
  if (idx === -1) return { host: '0.0.0.0', port: parseInt(addr, 10) || 8090 };
  return { host: addr.slice(0, idx), port: parseInt(addr.slice(idx + 1), 10) || 8090 };
}

function loadConfig(extra) {
  const merged = Object.assign({}, extra || {});
  const env = process.env;
  const dataDir = merged.dataDir || env.DATA_DIR || defaultDataDir();
  let listenAddr = merged.listenAddr || env.LISTEN_ADDR || '0.0.0.0:8090';
  let port = parseListen(listenAddr).port;
  let publicUrl = (merged.publicUrl || env.PUBLIC_URL || '').replace(/\/+$/, '');
  if (!publicUrl) publicUrl = defaultPublicUrl(port);
  let livekitUrl = merged.livekitUrl || env.LIVEKIT_URL || '';
  const cfg = {
    listenAddr,
    host: merged.host || parseListen(listenAddr).host,
    port: merged.port || port,
    publicUrl,
    livekitUrl,
    livekitApiUrl: merged.livekitApiUrl || env.LIVEKIT_API_URL || livekitUrl,
    livekitKey: merged.livekitKey || env.LIVEKIT_API_KEY || '',
    livekitSecret: merged.livekitSecret || env.LIVEKIT_API_SECRET || '',
    createKey: merged.createKey || env.CREATE_KEY || 'watchparty',
    sessionSecret: merged.sessionSecret || env.SESSION_SECRET || loadSecret(dataDir),
    databasePath: merged.databasePath || env.DATABASE_PATH || path.join(dataDir, 'watchparty.json'),
    dataDir,
    sessionTTLMs: 2 * 60 * 60 * 1000,
    emptyRoomTTLMs: 10 * 60 * 1000,
    playbackIdleTTLMs: 30 * 60 * 1000,
    disconnectTTLMs: 30 * 1000,
    trustProxy: (merged.trustProxy || env.TRUST_PROXY || 'false') === 'true',
    peekproDir: merged.peekproDir || env.PEEKPRO_DIR || 'C:\\Program Files\\PeekPro',
    peekproStateFile: merged.peekproStateFile || env.PEEKPRO_STATE_FILE || '',
    spiderSiteKey: merged.spiderSiteKey || env.SPIDER_SITE_KEY || 'watchparty',
    spiderType: Number(merged.spiderType || env.SPIDER_TYPE || 3),
    spiderSiteName: merged.spiderSiteName || env.SPIDER_SITE_NAME || '一起看',
    spiderPort: Number(merged.spiderPort || env.PEEKPRO_SPIDER_PORT || 0),
    resolverCacheTtlMs: Number(merged.resolverCacheTtlMs || env.RESOLVER_CACHE_TTL_MS || 5 * 60 * 1000),
    peekproEnabled: merged.peekproEnabled !== false,
    debug: !!merged.debug || env.DEBUG === '1',
    roomCodeAlphabet: ROOM_CODE_ALPHABET,
    roomCodeLength: ROOM_CODE_LENGTH,
    maxSourceURLLength: MAX_SOURCE_URL_LENGTH,
    topic: TOPIC,
  };
  return cfg;
}

module.exports = { loadConfig, parseListen, TOPIC, ROOM_CODE_ALPHABET, ROOM_CODE_LENGTH, MAX_SOURCE_URL_LENGTH, defaultPublicUrl };
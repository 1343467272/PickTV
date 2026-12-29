#!/usr/bin/env node
/**
 * PickTV 自建历史同步服务器（零依赖，Node.js >= 14）
 *
 * 端点：
 *   GET    /history   拉取服务端已合并的全部历史   { code, count, histories: [...] }
 *   POST   /history   上传本机历史（form: device + targets，targets 为 History JSON 数组）
 *   DELETE /history   清空服务端历史
 *   GET    /          状态页（数量、设备、更新时间）
 *
 * 合并规则（与服务端无关具体站点配置，只做池内去重）：
 *   - 身份 = key 解析出的 site(小写)@@@vodId；key 不含分隔符时退化为规范化片名
 *   - 冲突时优先 createTime 更新的记录；createTime 相同则 position 更大者胜
 *
 * 启动：
 *   node server.js
 *   PORT=9979 TOKEN=mysecret node server.js   # 可选端口与访问令牌
 *
 * 访问令牌：设置 TOKEN 后，请求需带 ?token=mysecret 或请求头 X-Sync-Token: mysecret
 */

'use strict';

const http = require('http');
const fs = require('fs');
const path = require('path');
const querystring = require('querystring');

const PORT = parseInt(process.env.PORT || '9979', 10);
const TOKEN = process.env.TOKEN || '';
const DATA_FILE = process.env.DATA_FILE || path.join(__dirname, 'history.json');

const SEPARATOR = '@@@';
// 内存中的历史池：identity -> History 对象
const pool = new Map();
// 删除墓碑：identity -> 删除时间戳。删除必须同步到服务端，否则拉取会"复活"已删记录。
// 重新观看（createTime 晚于墓碑）时自动复活。
const tombstones = new Map();
const TOMBSTONE_TTL = 30 * 24 * 60 * 60 * 1000; // 30 天后自动清理
// 各设备最近一次上传时间：deviceName -> timestamp
const devices = new Map();

function load() {
  try {
    fs.mkdirSync(path.dirname(DATA_FILE), { recursive: true });
    const raw = JSON.parse(fs.readFileSync(DATA_FILE, 'utf8'));
    for (const item of raw.histories || []) pool.set(identityOf(item), item);
    for (const [name, time] of Object.entries(raw.devices || {})) devices.set(name, time);
    for (const [id, time] of Object.entries(raw.tombstones || {})) tombstones.set(id, time);
    pruneTombstones();
  } catch (e) {
    if (e.code !== 'ENOENT') console.error('[sync] 读取数据文件失败:', e.message);
  }
}

let saveTimer = null;
function save() {
  // 轻微防抖，连续上传时不重复刷盘
  if (saveTimer) return;
  saveTimer = setTimeout(() => {
    saveTimer = null;
    pruneTombstones();
    const data = {
      updated: Date.now(),
      devices: Object.fromEntries(devices),
      tombstones: Object.fromEntries(tombstones),
      histories: [...pool.values()],
    };
    const tmp = DATA_FILE + '.tmp';
    try {
      fs.writeFileSync(tmp, JSON.stringify(data));
      fs.renameSync(tmp, DATA_FILE);
    } catch (e) {
      console.error('[sync] 写入数据文件失败:', e.message);
    }
  }, 300);
}

/** 解析 key：site@@@vodId@@@cid，取 site(小写)+vodId 作为跨设备稳定身份 */
function identityOf(item) {
  if (!item) return '';
  const key = typeof item.key === 'string' ? item.key : '';
  if (key.includes(SEPARATOR)) {
    const parts = key.split(SEPARATOR);
    if (parts.length >= 2 && parts[0] && parts[1]) {
      return parts[0].trim().toLowerCase() + SEPARATOR + parts[1].trim();
    }
  }
  return normalizeName(item.vodName || '');
}

function normalizeName(name) {
  return String(name).trim().toLowerCase().replace(/\s+/g, ' ');
}

/** 清理过期墓碑（避免无限增长） */
function pruneTombstones() {
  const cutoff = Date.now() - TOMBSTONE_TTL;
  for (const [id, time] of tombstones) if (time < cutoff) tombstones.delete(id);
}

/** 记录删除墓碑：移出池内并记下删除时间 */
function tombstone(identities) {
  let removed = 0;
  for (const id of identities || []) {
    if (!id) continue;
    if (pool.delete(id)) removed++;
    tombstones.set(id, Date.now());
  }
  save();
  return removed;
}

/** createTime 新者胜；相同则 position 大者胜 */
function prefer(candidate, current) {
  if (!current) return true;
  if ((candidate.createTime || 0) !== (current.createTime || 0)) {
    return (candidate.createTime || 0) > (current.createTime || 0);
  }
  return (candidate.position || 0) > (current.position || 0);
}

function merge(histories, device) {
  let added = 0, updated = 0;
  for (const item of histories || []) {
    if (!item || typeof item !== 'object') continue;
    const id = identityOf(item);
    if (!id) continue;
    const deletedAt = tombstones.get(id);
    if (deletedAt != null) {
      // 在其他设备上重新观看（createTime 晚于删除时间）→ 复活；否则保持删除
      if ((item.createTime || 0) <= deletedAt) continue;
      tombstones.delete(id);
    }
    if (!pool.has(id)) {
      pool.set(id, item);
      added++;
    } else if (prefer(item, pool.get(id))) {
      pool.set(id, item);
      updated++;
    }
  }
  if (device) devices.set(device, Date.now());
  save();
  return { added, updated };
}

function checkAuth(req, url) {
  if (!TOKEN) return true;
  const token = url.searchParams.get('token') || req.headers['x-sync-token'] || '';
  return token === TOKEN;
}

function send(res, status, body, type) {
  const text = typeof body === 'string' ? body : JSON.stringify(body);
  res.writeHead(status, { 'Content-Type': type || 'application/json; charset=utf-8', 'Access-Control-Allow-Origin': '*' });
  res.end(text);
}

function readBody(req, cb) {
  const chunks = [];
  let size = 0;
  req.on('data', chunk => {
    size += chunk.length;
    if (size > 32 * 1024 * 1024) { req.destroy(); return; }
    chunks.push(chunk);
  });
  req.on('end', () => cb(Buffer.concat(chunks).toString('utf8')));
}

function handlePost(req, res, url) {
  readBody(req, raw => {
    let device = '', histories = [];
    const contentType = (req.headers['content-type'] || '').split(';')[0].trim();
    try {
      if (contentType === 'application/json') {
        const json = JSON.parse(raw || '{}');
        device = json.device || '';
        histories = json.histories || [];
      } else {
        // 默认按表单解析（客户端 FormBody：device + targets）
        const form = querystring.parse(raw);
        device = String(form.device || '');
        if (form.targets) histories = JSON.parse(Array.isArray(form.targets) ? form.targets[0] : form.targets);
      }
    } catch (e) {
      return send(res, 400, { code: -1, message: 'bad request: ' + e.message });
    }
    const result = merge(histories, device);
    console.log(`[sync] 上传来自 ${device || '未知设备'}：收到 ${(histories || []).length} 条，新增 ${result.added}，更新 ${result.updated}，池中 ${pool.size}`);
    send(res, 200, { code: 0, message: 'ok', count: pool.size, ...result });
  });
}

function handleDelete(req, res) {
  readBody(req, raw => {
    let keys = [];
    try {
      const contentType = (req.headers['content-type'] || '').split(';')[0].trim();
      if (contentType === 'application/json') {
        keys = JSON.parse(raw || '{}').keys || [];
      } else {
        const form = querystring.parse(raw);
        if (form.keys) keys = JSON.parse(Array.isArray(form.keys) ? form.keys[0] : form.keys);
      }
    } catch (e) {
      return send(res, 400, { code: -1, message: 'bad request: ' + e.message });
    }
    const identities = (Array.isArray(keys) ? keys : []).map(k => identityOf(typeof k === 'string' ? { key: k } : k));
    const removed = tombstone(identities);
    console.log(`[sync] 删除上报：收到 ${identities.length} 条，移除池内 ${removed}，墓碑 ${tombstones.size}`);
    send(res, 200, { code: 0, message: 'ok', deleted: removed, tombstones: tombstones.size });
  });
}

function statusPage(res) {
  const body = {
    code: 0,
    service: 'PickTV History Sync Server',
    count: pool.size,
    tombstones: tombstones.size,
    devices: Object.fromEntries([...devices].map(([name, time]) => [name, new Date(time).toISOString()])),
    updated: pool.size ? new Date(Math.max(...[...pool.values()].map(h => h.createTime || 0))).toISOString() : null,
  };
  send(res, 200, body);
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url, 'http://localhost');
  res.setHeader('Access-Control-Allow-Methods', 'GET, POST, DELETE, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type, X-Sync-Token');
  if (req.method === 'OPTIONS') return send(res, 204, '');

  if (!checkAuth(req, url)) return send(res, 401, { code: -2, message: 'invalid token' });

  const route = url.pathname.replace(/\/+$/, '') || '/';
  if (req.method === 'GET' && route === '/') return statusPage(res);
  if (route !== '/history' && route !== '/history/delete') return send(res, 404, { code: -1, message: 'not found' });

  if (req.method === 'GET') {
    const histories = [...pool.values()].filter(h => !tombstones.has(identityOf(h)));
    return send(res, 200, { code: 0, message: 'ok', count: histories.length, histories });
  }
  if (req.method === 'POST' && route === '/history/delete') return handleDelete(req, res);
  if (req.method === 'POST') return handlePost(req, res, url);
  if (req.method === 'DELETE') {
    pool.clear();
    tombstones.clear();
    devices.clear();
    save();
    return send(res, 200, { code: 0, message: 'cleared', count: 0 });
  }
  send(res, 405, { code: -1, message: 'method not allowed' });
});

load();
server.listen(PORT, () => {
  console.log(`[sync] PickTV 历史同步服务器已启动: http://0.0.0.0:${PORT}`);
  if (TOKEN) console.log('[sync] 已启用访问令牌鉴权');
  console.log(`[sync] 数据文件: ${DATA_FILE}`);
});

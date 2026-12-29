'use strict';
// 发现 PeekPro 桥接状态文件路径。
// PeekPro 播放外部源时以 --script-opts-append=peekpro_external_bridge-state_file=<path>
// 启动内部 mpv，桥接脚本轮询该 JSON（state_file）并写 <state_file>.event.json。
// 本模块：显式配置优先，否则在常见应用数据目录中扫描最新匹配文件。
const fs = require('fs');
const path = require('path');

function listFiles(dir, maxDepth, out, depth) {
  if (!dir || !fs.existsSync(dir)) return out;
  let entries;
  try { entries = fs.readdirSync(dir, { withFileTypes: true }); } catch (e) { return out; }
  for (const ent of entries) {
    if (ent.name === 'node_modules' || ent.name === 'Cache' || ent.name === 'EBWebView') continue;
    const full = path.join(dir, ent.name);
    if (ent.isDirectory()) {
      if (depth < maxDepth) listFiles(full, maxDepth, out, depth + 1);
    } else if (ent.isFile()) {
      out.push({ full, mtime: fs.statSync(full).mtimeMs });
    }
  }
  return out;
}

function looksLikeBridgeState(file) {
  try {
    const raw = fs.readFileSync(file, 'utf8');
    if (raw.length > 2 * 1024 * 1024) return false;
    const obj = JSON.parse(raw);
    if (!obj || typeof obj !== 'object') return false;
    const keys = Object.keys(obj).join(',');
    if (keys.includes('danmakuSource') && (keys.includes('url') || keys.includes('episodes'))) return true;
    if (keys.split(',').filter(k => k === 'version' || k === 'title' || k === 'url').length >= 2 && keys.includes('episodes') === false) return false;
    return false;
  } catch (e) { return false; }
}

function discoverStateFile({ peekproDir, explicit, dataDir }) {
  if (explicit) {
    const stateFile = String(explicit).trim();
    const eventFile = stateFile ? stateFile + '.event.json' : '';
    return { stateFile, eventFile, detected: fs.existsSync(eventFile) || fs.existsSync(stateFile), explicit: true };
  }
  const candidates = [];
  if (process.env.APPDATA) candidates.push(path.join(process.env.APPDATA, 'com.example', 'PeekPro'));
  if (process.env.LOCALAPPDATA) candidates.push(path.join(process.env.LOCALAPPDATA, 'com.example', 'PeekPro'));
  if (peekproDir) {
    candidates.push(path.join(peekproDir, 'data'));
    candidates.push(peekproDir);
  }
  const files = [];
  for (const dir of candidates) listFiles(dir, 3, files, 0);
  // 1) 找 *.event.json → 状态文件 = 去掉 .event.json
  let best = null;
  let bestScore = 0;
  for (const f of files) {
    const name = f.full;
    let score = 0;
    if (/\\([^\\/]*\.event\.json)$/.test(name)) {
      const statePath = name.replace(/\.event\.json$/, '');
      score = 3 + (fs.existsSync(statePath) ? 1 : 0);
      if (!best || score > bestScore) { best = { stateFile: statePath, eventFile: name, detected: true, explicit: false }; bestScore = score; }
      continue;
    }
    if (!/\.json$/.test(name)) continue;
    const base = path.basename(name).toLowerCase();
    if (base.includes('event') || base.includes('tmp')) continue;
    if (looksLikeBridgeState(name)) {
      score = 2;
      if (!best || score > bestScore) { best = { stateFile: name, eventFile: name + '.event.json', detected: true, explicit: false }; bestScore = score; }
    }
  }
  if (best) return best;
  return { stateFile: '', eventFile: '', detected: false, explicit: false };
}

module.exports = { discoverStateFile };

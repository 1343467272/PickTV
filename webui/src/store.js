'use strict';

const fs = require('fs');
const path = require('path');
const { EventEmitter } = require('events');
const { AppError, readJsonFile, writeJsonFile, clone, randomHex, nowMs, truncate } = require('./util');
const { normalizeSyncServerUrl } = require('./sync');

const ENUMS = {
  hwdec: ['auto-safe', 'auto', 'nvdec', 'vaapi', 'vaapi-copy', 'vdpau', 'no'],
  vo: ['auto', 'gpu-next', 'gpu', 'xv', 'sdl', 'tct', 'wlshm'],
  gpuApi: ['auto', 'vulkan', 'opengl'],
  toneMapping: ['auto', 'clip', 'mobius', 'reinhard', 'hable', 'bt.2390', 'spline', 'bt.2446a'],
};

const DEFAULT_SETTINGS = {
  mpv: {
    path: 'mpv',
    hwdec: 'auto-safe',
    vo: 'auto',
    gpuApi: 'auto',
    toneMapping: 'auto',
    extraArgs: '',
  },
  danmaku: {
    enabled: true,
    auto: true,
    size: 1,
    opacity: 0.9,
    speed: 1,
    // 弹幕匹配源（留空使用安卓同款默认：炊烟袅袅 + dandanplay、dmku/152468 兜底节点）
    apiServers: '',
    fallbackServers: '',
    autoSearchAssociate: true,
    autoSearchTmdb: false,
    titleReplace: '',
  },
  playback: {
    autoNext: true,
    resume: true,
    autoFullscreen: false,
    // Docker/远程（浏览器本地解码）模式：是否允许把播放交给手机上的外置 mpv 类 App
    externalMpv: true,
    // Docker/远程（浏览器本地解码）模式：浏览器播放走服务端按需转码（H.264/AAC 虚拟 HLS，优先 VAAPI）
    serverTranscode: true,
  },
  search: {
    quick: false,
    aggregate: true,
  },
  party: {
    serverUrl: '',
    createKey: '',
    nickname: '',
    shareSources: true,
    deviceId: '',
  },
  sync: {
    serverUrl: '',
    auto: true,
  },
  // TV 模式：大屏电视界面 + 手机局域网遥控器
  tv: {
    defaultMode: false, // 启动软件后默认进入 TV 模式
  },
  ui: {
    vodSite: '',
    liveSite: '',
    theme: 'system',
  },
};

function isPlainObject(value) {
  return !!value && typeof value === 'object' && !Array.isArray(value);
}

function clampNumber(value, min, max, fallback) {
  const num = Number(value);
  if (!Number.isFinite(num)) return fallback;
  return Math.min(max, Math.max(min, num));
}

function validateSettings(patch, base) {
  if (!isPlainObject(patch)) throw new AppError('设置格式无效');
  const next = clone(base);
  const apply = (section, key, transform) => {
    if (patch[section] && Object.prototype.hasOwnProperty.call(patch[section], key)) {
      next[section][key] = transform(patch[section][key]);
    }
  };
  for (const section of Object.keys(DEFAULT_SETTINGS)) {
    if (patch[section] !== undefined && !isPlainObject(patch[section])) throw new AppError(`设置分组 ${section} 格式无效`);
  }
  // mpv
  apply('mpv', 'path', (v) => {
    const s = String(v == null ? '' : v).trim();
    if (!s) throw new AppError('mpv 可执行文件路径不能为空');
    return s.slice(0, 300);
  });
  apply('mpv', 'hwdec', (v) => {
    const s = String(v || '').trim();
    if (!ENUMS.hwdec.includes(s)) throw new AppError('硬解方式不支持：' + s);
    return s;
  });
  apply('mpv', 'vo', (v) => {
    const s = String(v || '').trim();
    if (!ENUMS.vo.includes(s)) throw new AppError('视频输出驱动不支持：' + s);
    return s;
  });
  apply('mpv', 'gpuApi', (v) => {
    const s = String(v || '').trim();
    if (!ENUMS.gpuApi.includes(s)) throw new AppError('GPU API 不支持：' + s);
    return s;
  });
  apply('mpv', 'toneMapping', (v) => {
    const s = String(v || '').trim();
    if (!ENUMS.toneMapping.includes(s)) throw new AppError('色调映射不支持：' + s);
    return s;
  });
  apply('mpv', 'extraArgs', (v) => String(v == null ? '' : v).slice(0, 4000));
  // danmaku
  apply('danmaku', 'enabled', (v) => !!v);
  apply('danmaku', 'auto', (v) => !!v);
  apply('danmaku', 'size', (v) => clampNumber(v, 0.5, 2, base.danmaku.size));
  apply('danmaku', 'opacity', (v) => clampNumber(v, 0.2, 1, base.danmaku.opacity));
  apply('danmaku', 'speed', (v) => clampNumber(v, 0.3, 2, base.danmaku.speed));
  apply('danmaku', 'apiServers', (v) => String(v == null ? '' : v).trim().slice(0, 2000));
  apply('danmaku', 'fallbackServers', (v) => String(v == null ? '' : v).trim().slice(0, 2000));
  apply('danmaku', 'autoSearchAssociate', (v) => !!v);
  apply('danmaku', 'autoSearchTmdb', (v) => !!v);
  apply('danmaku', 'titleReplace', (v) => String(v == null ? '' : v).trim().slice(0, 4000));
  // playback
  apply('playback', 'autoNext', (v) => !!v);
  apply('playback', 'resume', (v) => !!v);
  apply('playback', 'autoFullscreen', (v) => !!v);
  apply('playback', 'externalMpv', (v) => !!v);
  apply('playback', 'serverTranscode', (v) => !!v);
  // search
  apply('search', 'quick', (v) => !!v);
  apply('search', 'aggregate', (v) => !!v);
  // party
  apply('party', 'serverUrl', (v) => {
    const s = String(v == null ? '' : v).trim().replace(/\/+$/, '');
    if (s && !/^https?:\/\//i.test(s)) throw new AppError('一起看服务端地址需以 http:// 或 https:// 开头');
    return s.slice(0, 500);
  });
  apply('party', 'createKey', (v) => String(v == null ? '' : v).trim().slice(0, 200));
  apply('party', 'nickname', (v) => String(v == null ? '' : v).trim().slice(0, 24));
  apply('party', 'shareSources', (v) => !!v);
  // sync
  apply('sync', 'serverUrl', (v) => {
    const s = String(v == null ? '' : v).trim();
    if (s) normalizeSyncServerUrl(s);
    return s.slice(0, 500);
  });
  apply('sync', 'auto', (v) => !!v);
  // tv
  apply('tv', 'defaultMode', (v) => !!v);
  // ui
  apply('ui', 'vodSite', (v) => String(v == null ? '' : v).trim().slice(0, 100));
  apply('ui', 'liveSite', (v) => String(v == null ? '' : v).trim().slice(0, 100));
  apply('ui', 'theme', (v) => {
    const s = String(v == null || v === '' ? 'system' : v);
    if (!['system', 'dark', 'light'].includes(s)) throw new AppError(`界面主题不支持：${s}`);
    return s;
  });
  return next;
}

class SettingsStore extends EventEmitter {
  constructor(dataDir) {
    super();
    this.file = path.join(dataDir, 'settings.json');
    const saved = readJsonFile(this.file, {});
    this.value = this._withDefaults(saved);
    if (!this.value.party.deviceId) {
      this.value.party.deviceId = 'webui-' + randomHex(10);
      this._persist();
    }
  }

  _withDefaults(saved) {
    const base = clone(DEFAULT_SETTINGS);
    if (isPlainObject(saved)) {
      for (const section of Object.keys(base)) {
        if (!isPlainObject(saved[section])) continue;
        for (const key of Object.keys(base[section])) {
          if (!Object.prototype.hasOwnProperty.call(saved[section], key)) continue;
          try {
            const patch = { [section]: { [key]: saved[section][key] } };
            const merged = validateSettings(patch, base);
            base[section][key] = merged[section][key];
          } catch (e) {
            /* ignore invalid saved value, keep default */
          }
        }
      }
    }
    return base;
  }

  _persist() {
    writeJsonFile(this.file, this.value);
  }

  get() {
    return clone(this.value);
  }

  update(patch) {
    const before = clone(this.value);
    const next = validateSettings(patch || {}, before);
    this.value = next;
    this._persist();
    const after = this.get();
    const changed = [];
    for (const section of Object.keys(DEFAULT_SETTINGS)) {
      for (const key of Object.keys(DEFAULT_SETTINGS[section])) {
        if (JSON.stringify(before[section][key]) !== JSON.stringify(after[section][key])) changed.push(`${section}.${key}`);
      }
    }
    this.emit('change', { before, after, changed });
    return after;
  }
}

/** Saved .js.md5 sources, ordered by add time. */
class SourceStore extends EventEmitter {
  constructor(dataDir) {
    super();
    this.file = path.join(dataDir, 'sources.json');
    const saved = readJsonFile(this.file, { activeId: '', items: [] });
    this.activeId = typeof saved.activeId === 'string' ? saved.activeId : '';
    this.items = Array.isArray(saved.items) ? saved.items.filter((item) => item && typeof item.url === 'string' && item.id) : [];
  }

  _persist() {
    writeJsonFile(this.file, { activeId: this.activeId, items: this.items });
  }

  list() {
    return clone(this.items);
  }

  find(id) {
    return this.items.find((item) => item.id === id) || null;
  }

  add(item) {
    const existing = this.items.find((entry) => entry.url === item.url);
    if (existing) return existing;
    this.items.push(item);
    this._persist();
    return item;
  }

  update(id, patch) {
    const item = this.items.find((entry) => entry.id === id);
    if (!item) return null;
    Object.assign(item, patch, { updatedAt: nowMs() });
    this._persist();
    return item;
  }

  remove(id) {
    const index = this.items.findIndex((entry) => entry.id === id);
    if (index < 0) return false;
    this.items.splice(index, 1);
    if (this.activeId === id) this.activeId = '';
    this._persist();
    return true;
  }

  setActive(id) {
    this.activeId = id || '';
    this._persist();
  }
}

class HistoryStore extends EventEmitter {
  constructor(dataDir) {
    super();
    this.file = path.join(dataDir, 'history.json');
    const saved = readJsonFile(this.file, []);
    this.items = Array.isArray(saved) ? saved.filter((item) => item && item.id) : [];
  }

  _persist() {
    writeJsonFile(this.file, this.items);
  }

  list() {
    return clone(this.items).sort((a, b) => (b.updatedAt || 0) - (a.updatedAt || 0));
  }

  get(id) {
    const item = this.items.find((entry) => entry.id === id);
    return item ? clone(item) : null;
  }

  _applyEntry(entry) {
    if (!entry || !entry.id) return null;
    const index = this.items.findIndex((item) => item.id === entry.id);
    const previous = index >= 0 ? this.items[index] : null;
    const at = Number(entry.updatedAt);
    const merged = Object.assign({}, previous || {}, entry, {
      updatedAt: Number.isFinite(at) && at > 0 ? at : nowMs(),
    });
    if (index >= 0) this.items[index] = merged;
    else this.items.unshift(merged);
    return merged;
  }

  _trim() {
    if (this.items.length > 300) {
      this.items.sort((a, b) => (b.updatedAt || 0) - (a.updatedAt || 0));
      this.items.length = 300;
    }
  }

  /** Insert or update; entries are keyed by siteKey|vodId. */
  upsert(entry) {
    const merged = this._applyEntry(entry);
    if (!merged) return null;
    this._trim();
    this._persist();
    this.emit('change');
    return clone(merged);
  }

  /** Merge many entries (e.g. synced histories) with a single persist/change event. */
  upsertMany(entries) {
    let count = 0;
    for (const entry of entries || []) {
      if (this._applyEntry(entry)) count++;
    }
    if (!count) return 0;
    this._trim();
    this._persist();
    this.emit('change');
    return count;
  }

  remove(id) {
    const before = this.items.length;
    this.items = this.items.filter((item) => item.id !== id);
    if (this.items.length !== before) {
      this._persist();
      this.emit('change');
      return true;
    }
    return false;
  }

  clear() {
    this.items = [];
    this._persist();
    this.emit('change');
  }
}

class KeepsStore extends EventEmitter {
  constructor(dataDir) {
    super();
    this.file = path.join(dataDir, 'keeps.json');
    const saved = readJsonFile(this.file, []);
    this.items = Array.isArray(saved) ? saved.filter((item) => item && item.id) : [];
  }

  _persist() {
    writeJsonFile(this.file, this.items);
  }

  list() {
    return clone(this.items).sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0));
  }

  has(id) {
    return this.items.some((item) => item.id === id);
  }

  add(entry) {
    if (!entry || !entry.id) throw new AppError('收藏条目无效');
    const index = this.items.findIndex((item) => item.id === entry.id);
    if (index >= 0) {
      this.items[index] = Object.assign({}, this.items[index], entry);
    } else {
      this.items.push(Object.assign({ createdAt: nowMs() }, entry));
    }
    this._persist();
    this.emit('change');
    return clone(entry);
  }

  remove(id) {
    const before = this.items.length;
    this.items = this.items.filter((item) => item.id !== id);
    if (this.items.length !== before) {
      this._persist();
      this.emit('change');
      return true;
    }
    return false;
  }

  toggle(entry) {
    if (this.has(entry.id)) {
      this.remove(entry.id);
      return false;
    }
    this.add(entry);
    return true;
  }
}

/**
 * Danmaku manual picks, keyed by `${siteKey}|${vodId}|${flag}`.
 * { animeId, keyword, episodes: [{key,name,fileNum,url}], selected: { "<episodeIndex>": "<episodeKey>" } }
 */
class DanmakuMemoryStore {
  constructor(dataDir) {
    this.file = path.join(dataDir, 'danmaku-memory.json');
    const saved = readJsonFile(this.file, { shows: {} });
    this.shows = saved && isPlainObject(saved.shows) ? saved.shows : {};
  }

  _persist() {
    writeJsonFile(this.file, { shows: this.shows });
  }

  get(key) {
    return this.shows[key] ? clone(this.shows[key]) : null;
  }

  set(key, value) {
    this.shows[key] = clone(value);
    this._persist();
  }

  remove(key) {
    if (this.shows[key]) {
      delete this.shows[key];
      this._persist();
    }
  }

  clear() {
    this.shows = {};
    this._persist();
  }
}

module.exports = {
  DEFAULT_SETTINGS,
  ENUMS,
  SettingsStore,
  SourceStore,
  HistoryStore,
  KeepsStore,
  DanmakuMemoryStore,
  validateSettings,
};

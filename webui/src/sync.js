'use strict';

const os = require('os');
const { EventEmitter } = require('events');
const { AppError, clone, fetchBuffer, nowMs } = require('./util');

const SEPARATOR = '@@@';
const SITE_TOKEN_PREFIXES = ['nodejs', 'csp', 'appv7', 'appv', 'wex', 'wx', 'json'];

function safeString(value) {
  return value == null ? '' : String(value);
}

/** 规范化同步服务器地址：补 http://，路径固定为 /history，保留 ?token=xxx 等查询参数。 */
function normalizeSyncServerUrl(address) {
  let raw = safeString(address).trim();
  if (!raw) throw new AppError('请输入同步服务器地址');
  if (!raw.includes('://')) raw = 'http://' + raw;
  let parsed;
  try {
    parsed = new URL(raw);
  } catch (e) {
    throw new AppError('服务器地址无效');
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') throw new AppError('服务器地址无效');
  if (!parsed.hostname) throw new AppError('服务器地址无效');
  const target = new URL(parsed.toString());
  target.pathname = '/history';
  target.hash = '';
  return target.toString();
}

function syncDeleteUrl(target) {
  const url = new URL(target);
  url.pathname = '/history/delete';
  return url.toString();
}

function normalizeName(value) {
  return safeString(value).trim().replace(/[\s\p{Z}]+/gu, ' ').toLowerCase();
}

function parseKey(key) {
  const parts = safeString(key).split(SEPARATOR);
  if (parts.length < 2 || !parts[0] || !parts[1]) return null;
  return { siteKey: parts[0], vodId: parts[1], cid: parts[2] !== undefined ? parts[2] : '' };
}

function remoteKeyFor(siteKey, vodId, cid = 0) {
  return `${safeString(siteKey)}${SEPARATOR}${safeString(vodId)}${SEPARATOR}${cid == null || cid === '' ? 0 : cid}`;
}

/** 跨设备身份：site(小写)@@@vodId，与 sync-server 的 identityOf / 安卓 PENDING_DELETE 一致。 */
function identityFromKey(key) {
  const parts = parseKey(key);
  if (!parts) return '';
  return `${parts.siteKey.trim().toLowerCase()}${SEPARATOR}${parts.vodId.trim()}`;
}

function identityFromLocalId(id) {
  const text = safeString(id);
  const index = text.indexOf('|');
  if (index <= 0) return '';
  const site = text.slice(0, index).trim();
  const vodId = text.slice(index + 1).trim();
  if (!site || !vodId || site === '__direct__') return '';
  return `${site.toLowerCase()}${SEPARATOR}${vodId}`;
}

function identity(name, key) {
  const normalized = normalizeName(name);
  return normalized ? 'name:' + normalized : 'key:' + safeString(key);
}

function preferCandidate(candidateTime, candidatePosition, candidateKey, currentTime, currentPosition, currentKey) {
  const ct = Number(candidateTime) || 0;
  const lt = Number(currentTime) || 0;
  if (ct !== lt) return ct > lt;
  const cp = Number(candidatePosition) || 0;
  const lp = Number(currentPosition) || 0;
  if (cp !== lp) return cp > lp;
  return safeString(candidateKey) < safeString(currentKey);
}

function normalizeSiteToken(value) {
  const lower = safeString(value).trim().toLowerCase();
  let out = '';
  for (const ch of lower) {
    const code = ch.codePointAt(0);
    if ((code >= 0x30 && code <= 0x39) || (code >= 0x61 && code <= 0x7a) || (code >= 0x41 && code <= 0x5a)) out += ch;
    else if (code >= 0x2e80) out += ch;
    else if (/[\p{L}\p{N}]/u.test(ch)) out += ch;
  }
  return out;
}

function stripNodePrefix(value) {
  const trimmed = safeString(value).trim();
  return trimmed.slice(0, 7).toLowerCase() === 'nodejs_' ? trimmed.slice(7) : trimmed;
}

function stripSiteTokenPrefix(value) {
  const text = safeString(value);
  for (const prefix of SITE_TOKEN_PREFIXES) {
    if (text.length > prefix.length && text.startsWith(prefix)) return text.slice(prefix.length);
  }
  return text;
}

function longestCommonSubstringLength(a, b) {
  if (!a || !b) return 0;
  let previous = new Array(b.length + 1).fill(0);
  let best = 0;
  for (let i = 1; i <= a.length; i++) {
    const current = new Array(b.length + 1).fill(0);
    for (let j = 1; j <= b.length; j++) {
      if (a[i - 1] === b[j - 1]) {
        current[j] = previous[j - 1] + 1;
        if (current[j] > best) best = current[j];
      }
    }
    previous = current;
  }
  return best;
}

function isMostlyCjk(value) {
  for (const ch of safeString(value)) {
    if (ch.codePointAt(0) >= 0x2e80) return true;
  }
  return false;
}

/** 把对端站点标识宽松解析到本机配置里的站点 key（对齐安卓 HistorySyncPolicy.resolveSiteKey）。 */
function resolveSiteKey(candidates, sites) {
  const list = Array.isArray(sites) ? sites : [];
  if (!list.length) return '';
  const tokens = [];
  for (const candidate of candidates || []) {
    const normalized = normalizeSiteToken(stripNodePrefix(candidate));
    if (normalized && !tokens.includes(normalized)) tokens.push(normalized);
  }
  if (!tokens.length) return '';
  let bestKey = '';
  let bestScore = 0;
  for (const site of list) {
    const siteKey = safeString(site && site.key).trim();
    if (!siteKey) continue;
    const siteTokens = [
      stripSiteTokenPrefix(normalizeSiteToken(stripNodePrefix(siteKey))),
      normalizeSiteToken(site && site.name),
    ];
    for (const token of siteTokens) {
      if (!token) continue;
      for (const candidate of tokens) {
        let score;
        if (candidate === token) score = 1000;
        else if (candidate.includes(token) || token.includes(candidate)) score = 400 + Math.min(candidate.length, token.length);
        else {
          const lcs = longestCommonSubstringLength(candidate, token);
          const threshold = isMostlyCjk(candidate) || isMostlyCjk(token) ? 2 : 4;
          score = lcs >= threshold ? 100 + lcs : 0;
        }
        if (score > bestScore) {
          bestScore = score;
          bestKey = siteKey;
        }
      }
    }
  }
  return bestScore >= 100 ? bestKey : '';
}

function isSyncableHistory(item) {
  return !!(item && item.siteKey && item.siteKey !== '__direct__' && item.vodId);
}

/** WebUI 历史 -> 同步服务器/安卓 History JSON。 */
function localToRemoteHistory(item) {
  const siteKey = safeString(item.siteKey);
  const vodId = safeString(item.vodId);
  return {
    key: remoteKeyFor(siteKey, vodId, 0),
    vodPic: safeString(item.vodPicRaw || item.vodPic),
    vodName: safeString(item.vodName),
    vodFlag: safeString(item.flag),
    vodRemarks: safeString(item.episodeName),
    episodeUrl: '',
    revSort: false,
    revPlay: false,
    createTime: Number(item.updatedAt) > 0 ? Math.round(Number(item.updatedAt)) : nowMs(),
    opening: -1,
    ending: -1,
    position: Math.max(0, Math.round(Number(item.positionMs) || 0)),
    duration: Math.max(0, Math.round(Number(item.durationMs) || 0)),
    speed: 1,
    scale: -1,
    cid: 0,
    sourceKey: siteKey,
    siteKey,
  };
}

function exportTargets(historyItems) {
  return (historyItems || []).filter(isSyncableHistory).map(localToRemoteHistory);
}

function findSiteByKey(siteKey, sites) {
  const wanted = safeString(siteKey).trim().toLowerCase();
  if (!wanted) return null;
  return (sites || []).find((site) => safeString(site && site.key).trim().toLowerCase() === wanted) || null;
}

/**
 * 把服务器历史合并进本机历史（对齐安卓 History.reconcileForSync + HistorySyncPolicy）：
 * - 已存在的本机记录只写回进度与集数（position/duration/episodeName/updatedAt），保留线路、封面等本机字段；
 * - 匹配顺序：解析后的站点+vodId → sourceKey+vodId → 规范化片名；
 * - 没有本机记录时，仅当对端站点能解析到本机配置中的站点才导入；
 * - 冲突优先级：createTime 新者胜，其次 position 更大者胜，最后 key 字典序更小者胜。
 */
function mergeRemoteHistories(localItems, remoteHistories, sites) {
  const localById = new Map();
  const localByName = new Map();
  for (const item of localItems || []) {
    if (!item || !item.id) continue;
    localById.set(item.id, item);
    const ident = identity(item.vodName, remoteKeyFor(item.siteKey, item.vodId, 0));
    if (!localByName.has(ident)) localByName.set(ident, item);
  }
  const updates = [];
  let imported = 0;
  let updated = 0;
  let skipped = 0;
  const list = Array.isArray(remoteHistories) ? remoteHistories : [];
  for (const remote of list) {
    if (!remote || typeof remote !== 'object' || !remote.key) {
      skipped++;
      continue;
    }
    const parsed = parseKey(remote.key);
    if (!parsed || !parsed.vodId) {
      skipped++;
      continue;
    }
    const remoteVodId = parsed.vodId;
    const resolvedSite = resolveSiteKey([remote.sourceKey, remote.siteKey, parsed.siteKey], sites)
      || (findSiteByKey(remote.sourceKey, sites) || {}).key
      || (findSiteByKey(parsed.siteKey, sites) || {}).key
      || '';
    const remoteKey = safeString(remote.key);
    const createTime = Number(remote.createTime) || 0;
    const position = Math.max(0, Math.round(Number(remote.position) || 0));
    const duration = Math.max(0, Math.round(Number(remote.duration) || 0));
    const episodeName = safeString(remote.vodRemarks);

    let local = null;
    if (resolvedSite) local = localById.get(`${resolvedSite}|${remoteVodId}`) || null;
    if (!local && remote.sourceKey) {
      const sourceSite = findSiteByKey(remote.sourceKey, sites);
      if (sourceSite) local = localById.get(`${sourceSite.key}|${remoteVodId}`) || null;
    }
    if (!local) local = localById.get(`${parsed.siteKey}|${remoteVodId}`) || null;
    if (!local) local = localByName.get(identity(remote.vodName, remoteKey)) || null;

    if (local) {
      const localKey = remoteKeyFor(local.siteKey, local.vodId, 0);
      if (!preferCandidate(createTime, position, remoteKey, local.updatedAt, local.positionMs, localKey)) {
        skipped++;
        continue;
      }
      const sameEpisode = !!episodeName && episodeName === safeString(local.episodeName);
      const localIdentity = `${safeString(local.siteKey).toLowerCase()}${SEPARATOR}${safeString(local.vodId)}`;
      const remoteIdentity = identityFromKey(remoteKey);
      const aliases = new Set(Array.isArray(local.syncAliases) ? local.syncAliases : []);
      if (remoteIdentity && remoteIdentity !== localIdentity) aliases.add(remoteIdentity);
      const patch = {
        positionMs: position,
        durationMs: duration,
        episodeName: episodeName || safeString(local.episodeName),
        episodeIndex: sameEpisode ? (Number.isFinite(Number(local.episodeIndex)) ? Number(local.episodeIndex) : 0) : 0,
        updatedAt: createTime || nowMs(),
      };
      if (aliases.size) patch.syncAliases = Array.from(aliases);
      updates.push({ id: local.id, patch });
      updated++;
      continue;
    }

    if (!resolvedSite) {
      skipped++;
      continue;
    }
    const site = findSiteByKey(resolvedSite, sites) || { key: resolvedSite, name: '' };
    const entry = {
      id: `${site.key}|${remoteVodId}`,
      siteKey: site.key,
      siteName: safeString(site.name),
      vodId: remoteVodId,
      vodName: safeString(remote.vodName),
      vodPic: safeString(remote.vodPic),
      vodPicRaw: safeString(remote.vodPic),
      flag: safeString(remote.vodFlag),
      episodeName,
      episodeIndex: 0,
      positionMs: position,
      durationMs: duration,
      kind: 'vod',
      remarks: '',
      typeName: '',
      updatedAt: createTime || nowMs(),
    };
    const importIdentity = identityFromKey(remoteKey);
    const localIdentity = `${safeString(site.key).toLowerCase()}${SEPARATOR}${remoteVodId}`;
    if (importIdentity && importIdentity !== localIdentity) entry.syncAliases = [importIdentity];
    updates.push({ id: entry.id, entry });
    localById.set(entry.id, entry);
    const ident = identity(entry.vodName, remoteKey);
    if (!localByName.has(ident)) localByName.set(ident, entry);
    imported++;
  }
  return { updates, imported, updated, skipped, received: list.length };
}

class HistorySyncService extends EventEmitter {
  constructor({
    settingsStore, historyStore, sitesProvider, deviceName,
    autoPushDelayMs = 5000, autoDeleteDelayMs = 2000, autoDeleteRetries = 3,
  } = {}) {
    super();
    this.settings = settingsStore;
    this.history = historyStore;
    this.sitesProvider = typeof sitesProvider === 'function' ? sitesProvider : () => [];
    this.deviceName = deviceName || `PickTV WebUI · ${os.hostname()}`;
    this.autoPushDelayMs = autoPushDelayMs;
    this.autoDeleteDelayMs = autoDeleteDelayMs;
    this.autoDeleteRetries = autoDeleteRetries;
    this.pendingDelete = new Set();
    this._pushTimer = null;
    this._deleteTimer = null;
    this._deleteRetries = 0;
    this._pushPending = false;
    this._pullInFlight = null;
    this._state = { lastSyncAt: 0, lastAction: '', lastResult: '', lastError: '' };
  }

  _config() {
    const sync = (this.settings.get() && this.settings.get().sync) || {};
    return { serverUrl: safeString(sync.serverUrl).trim(), auto: sync.auto !== false };
  }

  isAutoEnabled() {
    const cfg = this._config();
    return cfg.auto && !!cfg.serverUrl;
  }

  getState() {
    const cfg = this._config();
    return {
      serverUrl: cfg.serverUrl,
      auto: cfg.auto,
      configured: !!cfg.serverUrl,
      pendingDeletes: this.pendingDelete.size,
      ...clone(this._state),
    };
  }

  _setResult(action, result, error) {
    this._state = {
      lastSyncAt: nowMs(),
      lastAction: action,
      lastResult: error ? '' : (result && result.message) || '',
      lastError: error ? safeString(error.message || error) : '',
    };
    this.emit('change', this.getState());
  }

  async _request(url, options) {
    let res;
    try {
      res = await fetchBuffer(url, options);
    } catch (error) {
      throw new AppError(`连接同步服务器失败：${error.message || error}`, 502);
    }
    let json = null;
    if (res.text) {
      try { json = JSON.parse(res.text); } catch (e) { json = null; }
    }
    const code = json && json.code !== undefined ? Number(json.code) : 0;
    if (!res.ok || (json && json.code !== undefined && code !== 0)) {
      if (res.status === 401 || res.status === 403 || code === -2) {
        throw new AppError('同步服务器鉴权失败（请检查地址中的 token）', 502);
      }
      const detail = json && (json.message || json.msg) ? `：${json.message || json.msg}` : `（HTTP ${res.status}）`;
      throw new AppError(`同步服务器返回错误${detail}`, 502);
    }
    return { res, json };
  }

  async pushTo(address, { silent = false, timeout = 15000 } = {}) {
    const target = normalizeSyncServerUrl(address);
    const targets = exportTargets(this.history.list());
    const body = new URLSearchParams({ device: this.deviceName, targets: JSON.stringify(targets) }).toString();
    const { json } = await this._request(target, {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8' },
      body,
      timeout,
      maxBytes: 1024 * 1024,
    });
    const result = {
      pushed: targets.length,
      serverAdded: Number(json && json.added) || 0,
      serverUpdated: Number(json && json.updated) || 0,
      serverCount: Number(json && json.count) || 0,
      message: `已上传 ${targets.length} 条历史到同步服务器`,
    };
    if (!silent) this._setResult('push', result, null);
    this._pushPending = false;
    return result;
  }

  _filterPendingDelete(remoteHistories) {
    if (!this.pendingDelete.size) return remoteHistories || [];
    return (remoteHistories || []).filter((item) => {
      const identityKey = identityFromKey(item && item.key);
      return !identityKey || !this.pendingDelete.has(identityKey);
    });
  }

  async pullFrom(address, { silent = false, timeout = 15000 } = {}) {
    const target = normalizeSyncServerUrl(address);
    const { json } = await this._request(target, { method: 'GET', timeout, maxBytes: 8 * 1024 * 1024 });
    if (!json || !Array.isArray(json.histories)) throw new AppError('同步服务器返回格式无效', 502);
    const remote = this._filterPendingDelete(json.histories);
    const merge = mergeRemoteHistories(this.history.list(), remote, this.sitesProvider());
    const entries = [];
    for (const update of merge.updates) {
      if (update.entry) entries.push(update.entry);
      else entries.push(Object.assign({ id: update.id }, update.patch));
    }
    const changed = entries.length ? this.history.upsertMany(entries) : 0;
    const result = {
      received: remote.length,
      imported: merge.imported,
      updated: merge.updated,
      skipped: merge.skipped,
      changed,
      message: `已从同步服务器合并 ${remote.length} 条历史：新增 ${merge.imported} 条，更新 ${merge.updated} 条`,
    };
    if (!silent) this._setResult('pull', result, null);
    return result;
  }

  async run(action, address) {
    const act = String(action || 'all').toLowerCase();
    if (!['all', 'push', 'pull'].includes(act)) throw new AppError('不支持的同步操作');
    const url = address !== undefined && address !== null && String(address).trim() ? address : this._config().serverUrl;
    normalizeSyncServerUrl(url);
    try {
      if (act === 'push') {
        const push = await this.pushTo(url);
        this._setResult('push', push, null);
        return push;
      }
      if (act === 'pull') {
        const pull = await this.pullFrom(url);
        this._setResult('pull', pull, null);
        return pull;
      }
      const push = await this.pushTo(url, { silent: true });
      const pull = await this.pullFrom(url, { silent: true });
      const result = Object.assign({}, pull, {
        pushed: push.pushed,
        serverAdded: push.serverAdded,
        serverUpdated: push.serverUpdated,
        serverCount: push.serverCount,
        message: `同步完成：上传 ${push.pushed} 条，新增 ${pull.imported} 条，更新 ${pull.updated} 条`,
      });
      this._setResult('all', result, null);
      return result;
    } catch (error) {
      this._setResult(act, null, error);
      throw error;
    }
  }

  async autoPull() {
    if (!this.isAutoEnabled()) return null;
    if (this._pullInFlight) return this._pullInFlight;
    const url = this._config().serverUrl;
    this._pullInFlight = this.pullFrom(url, { silent: true }).catch(() => null).finally(() => { this._pullInFlight = null; });
    return this._pullInFlight;
  }

  scheduleAutoPush() {
    if (!this.isAutoEnabled()) return;
    this._pushPending = true;
    if (this._pushTimer) clearTimeout(this._pushTimer);
    this._pushTimer = setTimeout(() => {
      this._pushTimer = null;
      if (!this.isAutoEnabled()) return;
      this.pushTo(this._config().serverUrl, { silent: true }).catch(() => {});
    }, Math.max(0, this.autoPushDelayMs));
    if (this._pushTimer.unref) this._pushTimer.unref();
  }

  async flushAutoPush(timeout = 3000) {
    if (this._pushTimer) {
      clearTimeout(this._pushTimer);
      this._pushTimer = null;
    }
    if (!this._pushPending || !this.isAutoEnabled()) return null;
    return this.pushTo(this._config().serverUrl, { silent: true, timeout }).catch(() => null);
  }

  scheduleAutoDelete(ids) {
    if (!this.isAutoEnabled()) return;
    for (const item of ids || []) {
      if (item && typeof item === 'object') {
        const key = identityFromLocalId(item.id);
        if (key) this.pendingDelete.add(key);
        // 跨端导入时对端站点 key 与本机不同（如旧名称），删除时把对端身份一起打墓碑
        for (const alias of item.syncAliases || []) {
          const aliasKey = identityFromKey(alias) || safeString(alias);
          if (aliasKey) this.pendingDelete.add(aliasKey);
        }
        continue;
      }
      const text = safeString(item);
      const key = text.includes(SEPARATOR) ? identityFromKey(text) : identityFromLocalId(text);
      if (key) this.pendingDelete.add(key);
    }
    if (!this.pendingDelete.size) return;
    if (this._deleteTimer) clearTimeout(this._deleteTimer);
    this._deleteTimer = setTimeout(() => {
      this._deleteTimer = null;
      this._doAutoDelete().catch(() => {});
    }, Math.max(0, this.autoDeleteDelayMs));
    if (this._deleteTimer.unref) this._deleteTimer.unref();
  }

  async _doAutoDelete() {
    if (!this.pendingDelete.size) return;
    if (!this.isAutoEnabled()) return;
    let target;
    try { target = normalizeSyncServerUrl(this._config().serverUrl); } catch (e) { this.pendingDelete.clear(); return; }
    const keys = Array.from(this.pendingDelete);
    const body = new URLSearchParams({ keys: JSON.stringify(keys) }).toString();
    try {
      await this._request(syncDeleteUrl(target), {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8' },
        body,
        timeout: 15000,
        maxBytes: 1024 * 1024,
      });
      for (const key of keys) this.pendingDelete.delete(key);
      this._deleteRetries = 0;
    } catch (e) {
      this._deleteRetries++;
      if (this._deleteRetries >= this.autoDeleteRetries) {
        this._deleteRetries = 0;
        this.pendingDelete.clear();
        return;
      }
      if (!this._deleteTimer) {
        this._deleteTimer = setTimeout(() => {
          this._deleteTimer = null;
          this._doAutoDelete().catch(() => {});
        }, Math.max(0, this.autoDeleteDelayMs));
        if (this._deleteTimer.unref) this._deleteTimer.unref();
      }
    }
  }

  shutdown() {
    if (this._pushTimer) clearTimeout(this._pushTimer);
    if (this._deleteTimer) clearTimeout(this._deleteTimer);
    this._pushTimer = null;
    this._deleteTimer = null;
  }
}

module.exports = {
  HistorySyncService,
  normalizeSyncServerUrl,
  syncDeleteUrl,
  normalizeName,
  parseKey,
  remoteKeyFor,
  identityFromKey,
  identityFromLocalId,
  identity,
  preferCandidate,
  resolveSiteKey,
  isSyncableHistory,
  localToRemoteHistory,
  exportTargets,
  mergeRemoteHistories,
};

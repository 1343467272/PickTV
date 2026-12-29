'use strict';

const fs = require('fs');
const path = require('path');
const { spawnSync } = require('child_process');
const { EventEmitter } = require('events');
const {
  AppError, clone, ensureDir, fetchBuffer, sleep, nowMs,
} = require('./util');
const {
  SettingsStore, SourceStore, HistoryStore, KeepsStore, DanmakuMemoryStore,
} = require('./store');
const {
  SourceManager, rewriteForClient, rewriteForPlayer, isLoopbackHost,
} = require('./source-manager');
const { Spider, looksLikeDirectMedia } = require('./spider');
const { PlayerManager } = require('./player');
const { HeadlessPlayerManager } = require('./player-headless');
const { StreamProxy, classifyMedia } = require('./stream-proxy');
const { TranscodeService } = require('./transcode');
const { DanmakuService } = require('./danmaku');
const { PartyClient } = require('./party');
const { HistorySyncService } = require('./sync');
const { TvSession } = require('./tv');
const {
  cleanOrigin, detectPlatform, resolveExternalTarget, externalTargetLabel,
  buildOutplayerUrl, buildAndroidMpvUrl,
} = require('./external-player');
const { resolveMpvBin } = require('./platform');

const APP_VERSION = '1.0.0';

/** 播放模式：mpv（本机原生窗口）或 browser（远程/Docker，浏览器本地解码）。 */
function normalizePlaybackMode(value) {
  const text = String(value == null ? '' : value).trim().toLowerCase();
  if (!text || text === 'mpv' || text === 'native' || text === 'local') return 'mpv';
  if (text === 'browser' || text === 'remote' || text === 'headless' || text === 'docker') return 'browser';
  return null;
}

function isFile(file) {
  try {
    return fs.statSync(file).isFile();
  } catch (e) {
    return false;
  }
}

class App extends EventEmitter {
  constructor({ dataDir, version = APP_VERSION, danmakuHttp, playbackMode } = {}) {
    super();
    if (!dataDir) throw new Error('dataDir is required');
    this.dataDir = dataDir;
    this.version = version;
    const rawPlaybackMode = playbackMode !== undefined ? playbackMode : process.env.PICKTV_WEBUI_PLAYBACK;
    const resolvedPlaybackMode = normalizePlaybackMode(rawPlaybackMode);
    if (!resolvedPlaybackMode) throw new Error('不支持的播放模式：' + rawPlaybackMode + '（可选 mpv / browser）');
    this.playbackMode = resolvedPlaybackMode;
    // Windows 版打包会把内置 mpv/ffmpeg 放在 runtime/ 下，播放器与转码都要能找到。
    this.appRoot = path.resolve(__dirname, '..');
    // 远程/浏览器模式下允许打开的服务端本地媒体目录（PICKTV_WEBUI_MEDIA_DIRS，路径分隔符分隔）。
    const mediaDirsRaw = process.env.PICKTV_WEBUI_MEDIA_DIRS || '';
    this.mediaDirs = mediaDirsRaw.split(path.delimiter).map((item) => item.trim()).filter(Boolean).map((item) => {
      try { return fs.realpathSync(item); } catch (e) { return path.resolve(item); }
    });
    try { ensureDir(dataDir); fs.chmodSync(dataDir, 0o700); } catch (e) { /* ignore */ }
    this.settings = new SettingsStore(dataDir);
    this.sourceStore = new SourceStore(dataDir);
    this.historyStore = new HistoryStore(dataDir);
    this.keepsStore = new KeepsStore(dataDir);
    this.danmakuMemory = new DanmakuMemoryStore(dataDir);

    this.sourceManager = new SourceManager({ dataDir, store: this.sourceStore });
    this.spider = new Spider(this.sourceManager);
    this.streamProxy = this.playbackMode === 'browser'
      ? new StreamProxy({ allowedLocalDirs: this.mediaDirs })
      : null;
    this.transcode = this.playbackMode === 'browser' ? new TranscodeService() : null;
    this.player = this.playbackMode === 'browser'
      ? new HeadlessPlayerManager({ settingsStore: this.settings, streamProxy: this.streamProxy, transcode: this.transcode })
      : new PlayerManager({ settingsStore: this.settings, appRoot: this.appRoot });
    this.danmaku = new DanmakuService({
      sourceManager: this.sourceManager,
      settingsStore: this.settings,
      player: this.player,
      memoryStore: this.danmakuMemory,
      dataDir,
      httpTransport: danmakuHttp,
    });
    this.party = new PartyClient({ settingsStore: this.settings, adapter: this._createPartyAdapter() });
    this.tv = new TvSession();
    this.sync = new HistorySyncService({
      settingsStore: this.settings,
      historyStore: this.historyStore,
      sitesProvider: () => this.sourceManager.getSites(),
    });

    this.current = null; // { media, resolved }
    this._startSeq = 0;
    this.mpvInfo = { path: '', available: false, version: '', error: '' };
    this._refreshMpvInfo();
    this._wireEvents();
    this._historyTimer = setInterval(() => {
      if (this.current && (this.player.isActive() || this.player.getState().status === 'ended')) {
        this._saveHistoryNow().catch(() => {});
      }
    }, 5000);
    if (this._historyTimer.unref) this._historyTimer.unref();
    this._bootPromise = null;
    this._stopped = false;
  }

  _wireEvents() {
    this.sourceManager.on('status', () => {
      this._emit('source', this.sourceManager.getSourceState());
    });
    this.sourceManager.on('active', () => {
      this.spider.invalidate();
      this._emit('source', this.sourceManager.getSourceState());
      // 片源配置就绪后静默拉取同步服务器历史（失败静默）
      this.sync.autoPull().catch(() => {});
    });
    this.player.on('change', () => {
      this._emit('player', this.getPlayerState());
    });
    this.player.on('ended', () => {
      this._onEnded().catch((error) => {
        this._emit('notice', { level: 'error', message: '自动播放下一集失败：' + (error.message || error) });
      });
    });
    this.player.on('error', (error) => {
      this._emit('notice', { level: 'error', message: error.message || '播放失败' });
    });
    this.danmaku.on('change', () => {
      this._emit('player', this.getPlayerState());
    });
    this.party.on('change', (state) => {
      this._emit('party', state);
    });
    this.party.on('notice', (notice) => {
      this._emit('notice', notice);
    });
    this.tv.on('command', (command) => {
      this._emit('tv', { kind: 'command', command });
    });
    this.tv.on('status', (status) => {
      this._emit('tv', { kind: 'status', status });
    });
    this.historyStore.on('change', () => this._emit('library', { history: true }));
    this.keepsStore.on('change', () => this._emit('library', { keeps: true }));
  }

  _emit(type, data) {
    this.emit('event', { type, data });
  }

  _notice(level, message) {
    this._emit('notice', { level, message });
  }

  _refreshMpvInfo() {
    if (this.playbackMode === 'browser') {
      this.mpvInfo = { path: '', available: false, version: '', error: '当前为浏览器本地解码模式（远程/Docker），不使用 mpv' };
      return this.mpvInfo;
    }
    const mpvPath = resolveMpvBin({ configured: this.settings.get().mpv.path, appRoot: this.appRoot });
    try {
      const result = spawnSync(mpvPath, ['--version'], { encoding: 'utf8', timeout: 4000 });
      if (result.error) {
        this.mpvInfo = { path: mpvPath, available: false, version: '', error: result.error.code === 'ENOENT' ? '未找到 mpv，请安装 mpv 或在设置中填写路径' : result.error.message };
      } else if (result.status !== 0) {
        this.mpvInfo = { path: mpvPath, available: false, version: '', error: (result.stderr || '').trim().split('\n')[0] || 'mpv 无法运行' };
      } else {
        const firstLine = String(result.stdout || '').split('\n')[0].trim();
        this.mpvInfo = { path: mpvPath, available: true, version: firstLine, error: '' };
      }
    } catch (error) {
      this.mpvInfo = { path: mpvPath, available: false, version: '', error: error.message || String(error) };
    }
    return this.mpvInfo;
  }

  async start() {
    if (this._bootPromise) return this._bootPromise;
    this._bootPromise = (async () => {
      const state = this.sourceStore;
      let targetId = state.activeId;
      const items = state.list();
      if ((!targetId || !state.find(targetId)) && items.length) targetId = items[0].id;
      if (targetId) {
        state.setActive(targetId);
        this.sourceManager.activate(targetId).catch((error) => {
          const message = error && error.message ? error.message : String(error);
          this._emit('notice', { level: 'error', message: 'Node 点播源启动失败：' + message });
        });
      }
    })();
    return this._bootPromise;
  }

  async stop() {
    this._stopped = true;
    if (this._historyTimer) clearInterval(this._historyTimer);
    try { await this._saveHistoryNow(); } catch (e) { /* ignore */ }
    try { await this.sync.flushAutoPush(2500); } catch (e) { /* ignore */ }
    this.sync.shutdown();
    try { await this.party.leave({ notify: true }); } catch (e) { /* ignore */ }
    this.danmaku.reset();
    try { await this.player.quit(); } catch (e) { /* ignore */ }
    if (this.transcode) {
      try { this.transcode.shutdown(); } catch (e) { /* ignore */ }
    }
    try { await this.sourceManager.stop(); } catch (e) { /* ignore */ }
  }

  // ---------------------------------------------------------------- state

  getPublicSettings() {
    const value = this.settings.get();
    if (value.party) delete value.party.deviceId;
    return value;
  }

  getPlayerState() {
    const state = this.player.getState();
    state.danmaku = this.danmaku.getState();
    state.playbackMode = this.playbackMode;
    state.canNextPrev = !!(this.current && this.current.resolved && Array.isArray(this.current.resolved.flags));
    if (this.current && this.current.resolved && Array.isArray(this.current.resolved.flags)) {
      const flags = this.current.resolved.flags;
      const flag = flags.find((item) => item.name === this.current.media.flag);
      if (flag) {
        state.episodeCount = flag.episodes.length;
        state.hasPrev = this.current.media.episodeIndex > 0;
        state.hasNext = this.current.media.episodeIndex < flag.episodes.length - 1;
      }
    }
    if (state.media) {
      state.media = Object.assign({}, state.media, { party: this._safePartyMedia(state.media) });
    }
    return state;
  }

  _safePartyMedia(media) {
    try {
      return this.getPartyMedia(media);
    } catch (e) {
      return null;
    }
  }

  getBootstrap() {
    const sourceRuntime = this.sourceManager.getNodeRuntimeInfo();
    return {
      version: this.version,
      node: sourceRuntime.version || process.version,
      nodeRuntime: sourceRuntime,
      playbackMode: this.playbackMode,
      platform: process.platform,
      source: this.sourceManager.getSourceState(),
      settings: this.getPublicSettings(),
      player: this.getPlayerState(),
      party: this.party.getState(),
      tv: this.getTvState(),
      mpv: clone(this.mpvInfo),
      transcode: this.transcode ? this.transcode.getInfo() : null,
      dataDir: this.dataDir,
    };
  }

  getState() {
    return {
      playbackMode: this.playbackMode,
      source: this.sourceManager.getSourceState(),
      siteCount: this.sourceManager.getSites().length,
      player: this.getPlayerState(),
      party: this.party.getState(),
    };
  }

  // ---------------------------------------------------------------- sources

  getSources() {
    return this.sourceManager.getSourceState();
  }

  getSites(kind) {
    const sites = this.sourceManager.getSites().filter((site) => site.enabled !== 0 && !site.hide);
    if (kind === 'vod' || kind === 'live') return sites.filter((site) => site.kind === kind);
    return sites;
  }

  async addSource(url, trust) {
    const added = await this.sourceManager.addSource(url, { trust });
    try {
      await this.sourceManager.activate(added.id);
    } catch (error) {
      this.spider.invalidate();
      throw error;
    }
    this.spider.invalidate();
    this._emit('source', this.sourceManager.getSourceState());
    return this.sourceManager.getSourceState();
  }

  async activateSource(id) {
    if (this.player.isActive()) await this._stopPlaybackForSwitch();
    await this.sourceManager.activate(id);
    this.spider.invalidate();
    this._emit('source', this.sourceManager.getSourceState());
    return this.sourceManager.getSourceState();
  }

  async _stopPlaybackForSwitch() {
    try {
      if (this.party.isJoined() && this.party.canControl()) await this.party.onLocalIdle();
    } catch (e) { /* ignore */ }
    try { await this.player.stop(); } catch (e) { /* ignore */ }
    this.danmaku.reset();
    this.current = null;
    this.sync.scheduleAutoPush();
  }

  async removeSource(id) {
    const activeId = this.sourceStore.activeId;
    if (id === activeId && this.player.isActive()) await this._stopPlaybackForSwitch();
    const wasActive = id === activeId;
    await this.sourceManager.removeSource(id);
    if (wasActive) {
      this.spider.invalidate();
      const remaining = this.sourceStore.list();
      if (remaining.length) {
        // Automatically fall back to the next saved source.
        try {
          await this.sourceManager.activate(remaining[0].id);
        } catch (error) {
          this._notice('error', '切换到下一个点播源失败：' + error.message);
        }
      } else {
        await this.sourceManager.stop();
      }
    } else if (!this.sourceManager.getActive()) {
      await this.sourceManager.stop();
    }
    this.spider.invalidate();
    this._emit('source', this.sourceManager.getSourceState());
    return this.sourceManager.getSourceState();
  }

  async updateSource() {
    if (this.player.isActive()) throw new AppError('正在播放中，请先停止播放后再检查更新', 409);
    const result = await this.sourceManager.update({ force: true });
    if (result.updated) this.spider.invalidate();
    this._emit('source', this.sourceManager.getSourceState());
    return { updated: result.updated, source: this.sourceManager.getSourceState() };
  }

  async restartSource() {
    if (this.player.isActive()) throw new AppError('正在播放中，请先停止播放后再重启运行时', 409);
    await this.sourceManager.restart();
    this.spider.invalidate();
    this._emit('source', this.sourceManager.getSourceState());
    return this.sourceManager.getSourceState();
  }

  async clearSourceCache() {
    if (this.player.isActive()) throw new AppError('正在播放中，请先停止播放后再清理缓存', 409);
    await this.sourceManager.clearCache();
    this.spider.invalidate();
    this._emit('source', this.sourceManager.getSourceState());
    return this.sourceManager.getSourceState();
  }

  getSourceLogs() {
    return { logs: this.sourceManager.getLogs(6000) };
  }

  // ---------------------------------------------------------------- vod

  _requireActivePort() {
    if (!this.sourceManager.getActivePort()) throw new AppError('请先添加并启用 .js.md5 Node 点播源', 503);
  }

  async home(siteKey, { filter = true } = {}) {
    this._requireActivePort();
    return this.spider.home(siteKey, { filter });
  }

  async category(params) {
    this._requireActivePort();
    const siteKey = params && params.siteKey;
    this.spider.requireSite(siteKey);
    return this.spider.category(siteKey, {
      tid: params.tid, page: params.page || 1, filter: params.filter, extend: params.extend || {},
    });
  }

  async detail(params) {
    this._requireActivePort();
    const siteKey = params && params.siteKey;
    this.spider.requireSite(siteKey);
    if (!params.id) throw new AppError('缺少影片 ID');
    const data = await this.spider.detail(siteKey, params.id, { fresh: !!params.fresh });
    const site = this.spider.requireSite(siteKey);
    return { siteKey, siteName: site.name, kind: site.kind, vod: data.vod, flags: data.flags };
  }

  async search(params, { signal, onStart, onResult } = {}) {
    this._requireActivePort();
    const key = String((params && params.key) || '').trim();
    if (!key) throw new AppError('请输入搜索关键词');
    const quick = !!(params && params.quick);
    const page = String((params && params.page) || '1');
    if (params && params.siteKey) {
      const site = this.spider.requireSite(params.siteKey);
      if (typeof onStart === 'function') {
        try { onStart({ total: 1, keyword: key, quick }); } catch (e) { /* ignore */ }
      }
      const data = await this.spider.search(site, { key, quick, page }, { timeout: 25000, signal });
      const entry = {
        siteKey: site.key, siteName: site.name, page: data.page, pagecount: data.pagecount, list: data.list, error: '',
      };
      if (typeof onResult === 'function') {
        try { onResult(entry, { completed: 1, total: 1, index: 0 }); } catch (e) { /* ignore */ }
      }
      return { keyword: key, quick, results: [entry] };
    }
    const result = await this.spider.searchAll({
      key, quick, page,
      siteKeys: Array.isArray(params && params.siteKeys) && params.siteKeys.length ? params.siteKeys : null,
      signal, onStart, onResult,
    });
    return { keyword: result.keyword, quick: result.quick, results: result.results };
  }

  // ---------------------------------------------------------------- playback internals

  _absPic(pic) {
    const value = String(pic || '');
    if (!value) return '';
    if (/^https?:\/\//i.test(value)) return value;
    const port = this.sourceManager.getActivePort();
    if (value.startsWith('/') && port) return `http://127.0.0.1:${port}${value}`;
    return value;
  }

  _clientPic(pic) {
    const value = String(pic || '');
    if (!value) return '';
    if (value.startsWith('/')) return value;
    const port = this.sourceManager.getActivePort();
    if (/^https?:\/\//i.test(value)) {
      try {
        const parsed = new URL(value);
        if (isLoopbackHost(parsed.hostname)) return parsed.pathname + (parsed.search || '');
      } catch (e) { /* ignore */ }
    }
    return value;
  }

  getPartyMedia(media) {
    if (!media) throw new AppError('当前没有媒体信息');
    const direct = media.siteKey === '__direct__' || (!media.siteKey && media.url) || (media.url && media.kind === 'direct');
    if (direct) {
      const url = String(media.url || '');
      if (!/^https?:\/\//i.test(url)) throw new AppError('本地文件无法共享到一起看房间，请使用 http/https 直链或点播源影片', 400);
      return { url, title: media.vodName || media.title || url };
    }
    if (!media.siteKey || !media.vodId) throw new AppError('媒体信息不完整，无法共享');
    return {
      siteKey: media.siteKey,
      vodId: media.vodId,
      vodName: media.vodName || '',
      vodPic: this._absPic(media.vodPicRaw || media.vodPic),
      flag: media.flag || '',
      episodeName: media.episodeName || '',
      episodeIndex: Number.isFinite(Number(media.episodeIndex)) ? Number(media.episodeIndex) : 0,
    };
  }

  _buildInternalMedia(input) {
    const source = input && typeof input === 'object' ? input : {};
    return {
      siteKey: String(source.siteKey || ''),
      vodId: String(source.vodId || ''),
      vodName: String(source.vodName || source.title || ''),
      vodPic: String(source.vodPic || ''),
      vodPicRaw: String(source.vodPicRaw || ''),
      flag: String(source.flag || ''),
      episodeName: String(source.episodeName || ''),
      episodeIndex: Number.isFinite(Number(source.episodeIndex)) ? Number(source.episodeIndex) : 0,
      kind: source.kind === 'live' ? 'live' : 'vod',
      url: String(source.url || ''),
      title: String(source.title || ''),
    };
  }

  _isAllowedLocalMedia(file) {
    if (this.playbackMode !== 'browser') return true;
    if (!this.mediaDirs.length) return false;
    let real;
    try { real = fs.realpathSync(file); } catch (e) { return false; }
    return this.mediaDirs.some((dir) => real === dir || real.startsWith(dir + path.sep));
  }

  _mediaForPlayerState(media) {
    const out = {
      siteKey: media.siteKey, vodId: media.vodId, vodName: media.vodName || '', vodPic: this._clientPic(media.vodPic || media.vodPicRaw),
      vodPicRaw: media.vodPicRaw || '', flag: media.flag || '', episodeName: media.episodeName || '',
      episodeIndex: media.episodeIndex || 0, kind: media.kind || 'vod',
    };
    if (media.url) out.url = media.url;
    return out;
  }

  async _tryGenericParse(url, headers) {
    let result;
    try {
      result = await fetchBuffer(url, { headers: headers || {}, timeout: 15000, maxBytes: 2 * 1024 * 1024 });
    } catch (e) {
      return null;
    }
    if (!result.ok) return null;
    const text = result.text || '';
    try {
      const json = JSON.parse(text);
      for (const key of ['url', 'playUrl', 'play_url']) {
        if (json && typeof json[key] === 'string' && /^https?:\/\//i.test(json[key])) return json[key];
      }
    } catch (e) { /* not json */ }
    const unescaped = text.replace(/\\\//g, '/');
    const candidates = unescaped.match(/https?:\/\/[^\s"'<>\\]+/g) || [];
    for (const candidate of candidates) {
      const cleaned = candidate.replace(/[),;]+$/, '');
      if (looksLikeDirectMedia(cleaned)) return cleaned;
    }
    return null;
  }

  async _resolveMedia(media, { freshDetail = false } = {}) {
    const port = this.sourceManager.getActivePort();
    const isDirect = media.siteKey === '__direct__' || (!media.siteKey && media.url);
    if (isDirect) {
      const url = String(media.url || '').trim();
      if (!url) throw new AppError('播放地址为空');
      const isHttp = /^https?:\/\//i.test(url);
      if (!isHttp) {
        if (!(url.startsWith('/') && isFile(url))) {
          throw new AppError('请输入有效的 http/https 地址或存在的本地文件路径');
        }
        if (this.playbackMode === 'browser' && !this._isAllowedLocalMedia(url)) {
          throw new AppError('远程/浏览器模式仅允许播放 PICKTV_WEBUI_MEDIA_DIRS 指定目录内的本地文件', 400);
        }
      }
      const title = media.vodName || media.title || (isHttp ? url : path.basename(url));
      return {
        direct: true, url, headers: {}, format: '', subs: [], extra: { nodanmu: true },
        flags: null, flagName: '', episodeName: '', episodeIndex: 0,
        vodName: title, vodPicClient: media.vodPic || '', vodPicAbs: media.vodPicRaw || this._absPic(media.vodPic),
        kind: 'vod', typeName: '', vodRemarks: '',
      };
    }
    if (!media.siteKey || !media.vodId) throw new AppError('缺少站点或影片 ID');
    let detail = await this.spider.detail(media.siteKey, media.vodId, { fresh: freshDetail });
    let flags = detail.flags || [];
    if (!flags.length && !freshDetail) {
      // 空线路可能是上游网盘临时限制/缓存了降级结果：播放时强制 fresh 重试一次
      detail = await this.spider.detail(media.siteKey, media.vodId, { fresh: true });
      flags = detail.flags || [];
    }
    if (!flags.length) throw new AppError('该影片没有可播放线路', 404);
    let flag = flags.find((item) => item.name === media.flag);
    if (!flag && !media.flag && flags.length === 1) flag = flags[0];
    if (!flag && !media.flag) flag = flags[0];
    if (!flag) throw new AppError(`未找到播放线路：${media.flag}`, 404);
    let index = -1;
    if (media.episodeName) index = flag.episodes.findIndex((ep) => ep.name === media.episodeName);
    if (index < 0 && media.episodeIndex !== undefined && media.episodeIndex !== null && media.episodeIndex !== '') {
      const candidate = Number(media.episodeIndex);
      if (Number.isInteger(candidate) && candidate >= 0 && candidate < flag.episodes.length) index = candidate;
    }
    if (index < 0 && flag.episodes.length === 1) index = 0;
    if (index < 0) throw new AppError('未找到对应剧集');
    const episode = flag.episodes[index];
    const play = await this.spider.play(media.siteKey, flag.name, episode.id, { flags: [] });
    let finalUrl = play.url;
    let parse = play.parse;
    if (parse && parse !== 0 && !looksLikeDirectMedia(finalUrl)) {
      const parsed = await this._tryGenericParse(finalUrl, play.header);
      if (parsed) {
        finalUrl = rewriteForPlayer(parsed, port);
      } else {
        throw new AppError('该播放地址需要解析器，当前源未提供可用解析', 502);
      }
    }
    const site = this.sourceManager.getSites().find((item) => item.key === media.siteKey);
    const kind = media.kind || (site && site.kind) || 'vod';
    const vodPicClient = detail.vod.vod_pic || (detail.vod.vod_pic_raw ? rewriteForClient(detail.vod.vod_pic_raw, port) : '');
    const vodPicAbs = detail.vod.vod_pic_raw ? rewriteForPlayer(detail.vod.vod_pic_raw, port) : this._absPic(vodPicClient);
    const extra = Object.assign({}, play.extra || {});
    if (kind === 'live') extra.nodanmu = true;
    return {
      direct: false, url: finalUrl, headers: play.header || {}, format: play.format || '',
      subs: play.subs || [], extra, flags,
      flagName: flag.name, episodeName: episode.name, episodeIndex: index,
      vodName: detail.vod.vod_name || media.vodName || '',
      vodPicClient, vodPicAbs, kind,
      typeName: detail.vod.type_name || '', vodRemarks: detail.vod.vod_remarks || '',
      vod: detail.vod,
    };
  }

  _historyId(media) {
    return `${media.siteKey}|${media.vodId}`;
  }

  _historyMatchesEpisode(entry, media) {
    if (!entry) return false;
    if (entry.siteKey !== media.siteKey || entry.vodId !== media.vodId) return false;
    if (media.siteKey === '__direct__') return true;
    if (media.flag && entry.flag && media.flag !== entry.flag) return false;
    if (media.episodeIndex !== undefined && entry.episodeIndex === media.episodeIndex && entry.flag === media.flag) return true;
    if (media.episodeName && entry.episodeName === media.episodeName) return true;
    return false;
  }

  async _saveHistoryNow(extra = {}) {
    if (!this.current) return;
    const media = this.current.media;
    const resolved = this.current.resolved;
    if (!media || (media.kind || resolved.kind) === 'live') return;
    const state = this.player.getState();
    if (!state.media) return;
    const id = this._historyId(media);
    const site = this.sourceManager.getSites().find((item) => item.key === media.siteKey);
    this.historyStore.upsert({
      id,
      siteKey: media.siteKey,
      siteName: site ? site.name : (media.siteKey === '__direct__' ? '直链播放' : ''),
      vodId: media.vodId,
      vodName: resolved.vodName || media.vodName || '',
      vodPic: resolved.vodPicClient || media.vodPic || '',
      vodPicRaw: resolved.vodPicAbs || media.vodPicRaw || '',
      flag: resolved.flagName || media.flag || '',
      episodeName: resolved.episodeName || media.episodeName || '',
      episodeIndex: resolved.episodeIndex !== undefined ? resolved.episodeIndex : (media.episodeIndex || 0),
      positionMs: Math.max(0, Math.round(state.positionMs || 0)),
      durationMs: Math.max(0, Math.round(state.durationMs || 0)),
      kind: resolved.kind || media.kind || 'vod',
      remarks: resolved.vodRemarks || '',
      typeName: resolved.typeName || '',
      ...extra,
    });
  }

  async _startMedia(media, options = {}) {
    const seq = ++this._startSeq;
    const resolved = await this._resolveMedia(media, { freshDetail: !!options.freshDetail });
    if (seq !== this._startSeq) throw new AppError('播放请求已被新的请求替换', 409);
    await this._saveHistoryNow().catch(() => {});
    const settings = this.settings.get();
    const effective = {
      siteKey: media.siteKey,
      vodId: media.vodId,
      vodName: resolved.vodName || media.vodName || media.title || '',
      vodPic: resolved.vodPicClient || media.vodPic || '',
      vodPicRaw: resolved.vodPicAbs || media.vodPicRaw || '',
      flag: resolved.flagName || media.flag || '',
      episodeName: resolved.episodeName || media.episodeName || '',
      episodeIndex: resolved.episodeIndex !== undefined ? resolved.episodeIndex : (media.episodeIndex || 0),
      kind: resolved.kind || media.kind || 'vod',
    };
    if (media.url) effective.url = media.url;
    let startMs = options.positionMs;
    let knownDurationMs = 0;
    if (options.resume !== false && settings.playback.resume) {
      const entry = this.historyStore.get(this._historyId(effective));
      if (entry && this._historyMatchesEpisode(entry, effective)) {
        // 历史里记录过总时长时作为初始时长（直链 Range 跟踪/进度条显示可用）
        if (entry.durationMs > 0) knownDurationMs = Math.round(entry.durationMs);
        if (startMs === undefined && entry.positionMs > 5000
            && (!entry.durationMs || entry.positionMs < entry.durationMs - 10000)) {
          startMs = entry.positionMs;
        }
      }
    }
    startMs = Math.max(0, Number(startMs) || 0);
    const titleParts = [effective.vodName];
    if (effective.episodeName) titleParts.push(effective.episodeName);
    const title = titleParts.filter(Boolean).join(' · ') || effective.vodName || 'PickTV';
    const playing = options.playing !== false;
    const speed = Number(options.speed) > 0 ? Number(options.speed) : 1;
    try {
      await this.player.play({
        media: this._mediaForPlayerState(effective),
        url: resolved.url,
        title,
        headers: resolved.headers || {},
        format: resolved.format || '',
        subs: resolved.subs || [],
        extra: resolved.extra || {},
        startMs,
        durationMs: knownDurationMs,
        playing,
        speed,
      });
      if (settings.playback.autoFullscreen && this.playbackMode !== 'browser') {
        await this.player.setFullscreen(true).catch(() => {});
      }
    } catch (error) {
      throw error instanceof AppError ? error : new AppError(error.message || '播放失败', 502);
    }
    if (seq !== this._startSeq) throw new AppError('播放请求已被新的请求替换', 409);
    this.current = { media: effective, resolved };
    await this._saveHistoryNow().catch(() => {});
    this.danmaku.prepareForPlayback(effective, resolved.extra || {}, { playbackUrl: resolved.url }).catch(() => {});
    if (options.noticeResume && startMs > 5000) {
      this._notice('info', `已从 ${Math.floor(startMs / 60000)}:${String(Math.floor((startMs % 60000) / 1000)).padStart(2, '0')} 继续播放`);
    }
    return this.getPlayerState();
  }

  async play(body) {
    this._requireActivePort();
    if (this.party.isJoined() && !this.party.canControl()) {
      throw new AppError('当前正在跟随房间同步，由房主/授权成员控制播放', 403);
    }
    const media = this._buildInternalMedia(body);
    if (!media.siteKey || !media.vodId) throw new AppError('缺少站点或影片 ID');
    const settings = this.settings.get();
    const positionMs = body && body.positionMs !== undefined ? Number(body.positionMs) : undefined;
    await this._startMedia(media, {
      resume: positionMs === undefined,
      positionMs,
      noticeResume: positionMs === undefined && settings.playback.resume,
    });
    if (this.party.isJoined() && this.party.canControl() && this.current) {
      await this.party.onLocalLoad(this.getPartyMedia(this.current.media));
    }
    return this.getPlayerState();
  }

  async openUrl({ url, title } = {}) {
    const value = String(url == null ? '' : url).trim();
    if (!value) throw new AppError('请输入视频地址或本地文件路径');
    if (this.party.isJoined() && !this.party.canControl()) {
      throw new AppError('当前正在跟随房间同步，由房主/授权成员控制播放', 403);
    }
    const isHttp = /^https?:\/\//i.test(value);
    if (!isHttp) {
      if (!(value.startsWith('/') && isFile(value))) {
        throw new AppError('请输入 http/https 地址，或本机存在的绝对文件路径');
      }
      if (this.playbackMode === 'browser' && !this._isAllowedLocalMedia(value)) {
        throw new AppError('远程/浏览器模式仅允许播放 PICKTV_WEBUI_MEDIA_DIRS 指定目录内的本地文件，请把媒体目录挂载进容器后设置该环境变量', 400);
      }
    }
    if (!isHttp && this.party.isJoined()) {
      throw new AppError('本地文件无法共享到一起看房间，请使用 http/https 直链', 400);
    }
    const name = String(title || '').trim() || (isHttp ? value : path.basename(value));
    const media = this._buildInternalMedia({
      siteKey: '__direct__', vodId: value, vodName: name, flag: '', episodeName: '', episodeIndex: 0,
      kind: 'vod', url: value, title: name,
    });
    const settings = this.settings.get();
    await this._startMedia(media, { resume: false, noticeResume: false });
    if (this.party.isJoined() && this.party.canControl() && this.current) {
      await this.party.onLocalLoad(this.getPartyMedia(this.current.media)).catch((error) => {
        this._notice('error', error.message || String(error));
      });
    }
    return this.getPlayerState();
  }

  _localControlGuard() {
    if (this.party.isJoined() && !this.party.canControl()) {
      throw new AppError('当前正在跟随房间同步，由房主/授权成员控制播放', 403);
    }
  }

  async control(action, payload = {}) {
    if (action === 'stop') return this.stopPlayback();
    this._localControlGuard();
    const external = this.player.getState().external;
    if (external && external.active) {
      throw new AppError('当前正在使用外置 mpv 播放，请在手机上的外置 App 中操作，或先切回网页播放', 409);
    }
    switch (action) {
      case 'pause': {
        const state = await this.player.pause();
        await this.party.onLocalPause();
        await this._saveHistoryNow().catch(() => {});
        return state;
      }
      case 'resume': {
        const state = await this.player.resume();
        await this.party.onLocalResume();
        return state;
      }
      case 'toggle': {
        if (this.player.isPlaying()) {
          await this.player.pause();
          await this.party.onLocalPause();
          await this._saveHistoryNow().catch(() => {});
        } else if (this.player.isActive()) {
          await this.player.resume();
          await this.party.onLocalResume();
        } else {
          throw new AppError('当前没有可继续的播放', 409);
        }
        return this.getPlayerState();
      }
      case 'seek': {
        const state = await this.player.seek(Number(payload.positionMs) || 0);
        await this.party.onLocalSeek();
        await this._saveHistoryNow().catch(() => {});
        return state;
      }
      case 'seekBy': {
        const state = await this.player.seekBy(Number(payload.deltaMs) || 0);
        await this.party.onLocalSeek();
        return state;
      }
      case 'volume':
        return this.player.setVolume(payload.volume);
      case 'mute':
        return this.player.setMute(!!payload.muted);
      case 'speed': {
        const state = await this.player.setSpeed(payload.speed);
        await this.party.onLocalSpeed();
        return state;
      }
      case 'fullscreen':
        return this.player.setFullscreen(!!payload.fullscreen);
      case 'track':
        return this.player.selectTrack(payload.kind, payload.id);
      case 'next':
        return this.changeEpisode(1);
      case 'prev':
        return this.changeEpisode(-1);
      default:
        throw new AppError('不支持的播放控制：' + action);
    }
  }

  // ---------------------------------------------------------------- TV 模式

  getTvState() {
    return Object.assign(this.tv.getState(), {
      defaultMode: !!this.settings.get().tv.defaultMode,
    });
  }

  /** 手机遥控器按键入口：导航键广播给 TV 页面，播放键直接驱动播放器。 */
  async tvKey(key, source = 'remote') {
    const state = this.tv.press(key, source);
    const { PLAYBACK_KEYS } = require('./tv');
    if (!PLAYBACK_KEYS.includes(key)) return state;
    this._localControlGuard();
    const playerState = this.player.getState();
    const volume = Number(playerState.volume);
    const current = Number.isFinite(volume) ? volume : 100;
    switch (key) {
      case 'playPause': await this.control('toggle'); break;
      case 'play': await this.control('resume'); break;
      case 'pause': await this.control('pause'); break;
      case 'stop': await this.control('stop'); break;
      case 'next': await this.control('next'); break;
      case 'prev': await this.control('prev'); break;
      case 'volumeUp': await this.control('volume', { volume: Math.min(100, current + 5) }); break;
      case 'volumeDown': await this.control('volume', { volume: Math.max(0, current - 5) }); break;
      case 'mute': await this.control('mute', { muted: !playerState.muted }); break;
      case 'forward': await this.control('seekBy', { deltaMs: 10000 }); break;
      case 'backward': await this.control('seekBy', { deltaMs: -10000 }); break;
      case 'fullscreen':
        if (!playerState.media || playerState.status === 'idle') throw new AppError('请先开始播放再切换全屏', 409);
        await this.control('fullscreen', { fullscreen: !playerState.fullscreen });
        break;
      default: break;
    }
    return state;
  }

  async tvSearch(keyword) {
    return this.tv.search(keyword);
  }

  tvReport(patch) {
    return this.tv.report(patch);
  }

  async addSubtitle({ url, title } = {}) {
    const value = String(url == null ? '' : url).trim();
    if (!/^https?:\/\//i.test(value)) throw new AppError('字幕地址需为 http/https 链接');
    if (this.playbackMode === 'browser') throw new AppError('远程/浏览器本地解码模式暂不支持加载外挂字幕', 400);
    if (!this.player.isActive()) throw new AppError('请先开始播放再加载字幕', 409);
    const name = String(title == null ? '' : title).trim().slice(0, 80) || '外挂字幕';
    await this.player.addSub(value, { select: true, title: name });
    return this.getPlayerState();
  }

  async changeEpisode(delta, { auto = false } = {}) {
    this._localControlGuard();
    if (!this.current || !this.current.resolved) throw new AppError('当前没有正在播放的影片', 409);
    const resolved = this.current.resolved;
    if (!Array.isArray(resolved.flags) || !resolved.flags.length) return null;
    const flag = resolved.flags.find((item) => item.name === this.current.media.flag) || resolved.flags[0];
    const currentIndex = this.current.media.episodeIndex;
    const nextIndex = currentIndex + Number(delta || 0);
    if (nextIndex < 0 || nextIndex >= flag.episodes.length) return null;
    const nextEpisode = flag.episodes[nextIndex];
    const media = Object.assign({}, this.current.media, {
      flag: flag.name, episodeIndex: nextIndex, episodeName: nextEpisode.name,
    });
    await this._startMedia(media, { resume: false, positionMs: 0 });
    if (this.party.isJoined() && this.party.canControl() && this.current) {
      await this.party.onLocalLoad(this.getPartyMedia(this.current.media));
    }
    return this.getPlayerState();
  }

  async _onEnded() {
    await this._saveHistoryNow().catch(() => {});
    this.sync.scheduleAutoPush();
    if (this.party.isJoined()) {
      if (!this.party.canControl()) return;
      if (this.settings.get().playback.autoNext) {
        try {
          const next = await this.changeEpisode(1, { auto: true });
          if (next) return;
        } catch (error) {
          this._notice('error', '自动播放下一集失败：' + (error.message || error));
        }
      }
      await this.party.onLocalPause().catch(() => {});
      return;
    }
    if (!this.settings.get().playback.autoNext) return;
    try {
      const next = await this.changeEpisode(1, { auto: true });
      if (!next) return;
    } catch (error) {
      this._notice('error', '自动播放下一集失败：' + (error.message || error));
    }
  }

  async stopPlayback() {
    if (this.party.isJoined() && !this.party.canControl()) {
      throw new AppError('当前正在跟随房间同步，由房主/授权成员控制播放', 403);
    }
    await this._saveHistoryNow().catch(() => {});
    if (this.party.isJoined() && this.party.canControl()) {
      await this.party.onLocalIdle().catch(() => {});
    }
    await this.player.stop().catch(() => {});
    this.danmaku.reset();
    this.current = null;
    this.sync.scheduleAutoPush();
    this._emit('player', this.getPlayerState());
    return this.getPlayerState();
  }

  /** 浏览器本地解码模式的播放状态上报（/api/player/report）。 */
  reportPlayer(patch = {}) {
    if (this.playbackMode !== 'browser') throw new AppError('当前为 mpv 播放模式，不接受浏览器状态上报', 409);
    this.player.report(patch || {});
    const state = this.player.getState();
    if (this.streamProxy && state.playToken && state.durationMs > 0) this.streamProxy.setDuration(state.playToken, state.durationMs);
    return this.getPlayerState();
  }

  /**
   * Docker / 远程模式：把当前播放交给手机上的外置 mpv 类 App。
   * 返回唤起地址（Android mpv-android intent://、iOS 18+ Outplayer x-callback-url）、
   * 签名流地址与弹幕 ASS 字幕地址；真正唤起时同时把播放器状态切到 external。
   */
  async externalPlayerHandoff(body = {}) {
    if (this.playbackMode !== 'browser' || !this.streamProxy) {
      throw new AppError('外置 mpv 播放仅支持 Docker / 远程（浏览器本地解码）模式', 409);
    }
    if (this.settings.get().playback.externalMpv === false) {
      throw new AppError('外置 mpv 播放已在设置中关闭', 409);
    }
    this._localControlGuard();
    const platform = detectPlatform(body.platform, body.userAgent);
    if (!platform) throw new AppError('无法识别设备平台（请使用 Android 或 iOS 设备的浏览器）', 400);
    const origin = body && body.origin !== undefined && body.origin !== null && String(body.origin).trim() !== ''
      ? cleanOrigin(body.origin)
      : cleanOrigin(body && body.fallbackOrigin);
    if (!origin) throw new AppError('WebUI 访问地址无效或缺失', 400);
    const state = this.player.getState();
    if (!this.player.isActive() || !state.playToken || !/^\/api\/stream\//.test(String(state.url || ''))) {
      throw new AppError('请先开始播放，再使用外置 mpv 播放', 409);
    }
    const target = resolveExternalTarget(platform);
    const label = externalTargetLabel(target);
    const title = String(state.title || (state.media && (state.media.vodName || state.media.vodTitle)) || 'PickTV');
    const requestedPosition = Number(body.positionMs);
    const positionMs = body.positionMs !== undefined && Number.isFinite(requestedPosition) && requestedPosition >= 0
      ? Math.round(requestedPosition)
      : Math.round(state.positionMs || 0);
    const streamUrl = origin + state.url;
    if (this.streamProxy && state.durationMs > 0) this.streamProxy.setDuration(state.playToken, state.durationMs);
    let subtitleUrl = '';
    const activeAss = this.danmaku.getActiveAss();
    if (activeAss && activeAss.ass) {
      const assetPath = this.streamProxy.setAsset(state.playToken, 'danmaku.ass', {
        content: activeAss.ass,
        contentType: 'text/x-ssa; charset=utf-8',
      });
      if (assetPath) subtitleUrl = origin + assetPath;
    }
    let launchUrl = '';
    if (target === 'outplayer') {
      launchUrl = buildOutplayerUrl({
        streamUrl,
        subtitleUrl,
        positionMs,
        returnUrl: origin + '/?external=return#/player',
      });
    } else if (target === 'mpv-android') {
      launchUrl = buildAndroidMpvUrl({
        streamUrl,
        streamType: state.streamType || classifyMedia(state.originUrl || '', state.format || ''),
        fallbackUrl: origin + '/?external=fallback#/player',
        positionMs,
        title,
      });
    }
    if (launchUrl) {
      this.player.beginExternal({ target, label, positionMs });
      if (this.streamProxy) this.streamProxy.setExternal(state.playToken, true, { startPositionMs: positionMs });
      await this._saveHistoryNow().catch(() => {});
    }
    const playerState = this.getPlayerState();
    return {
      platform,
      target,
      label,
      title,
      origin,
      streamUrl,
      subtitleUrl,
      launchUrl,
      positionMs: playerState.external && playerState.external.active ? playerState.external.startPositionMs : positionMs,
      playToken: state.playToken,
      player: playerState,
    };
  }

  /**
   * 外置 App 内拖动进度后，从流代理请求反推出的返回位置：
   * - HLS 分片请求对应播放列表时间线上的起播位置；
   * - 单文件 Range 请求按起始字节比例 × 总时长估算。
   * 如果跟踪位置与墙钟外推不一致（用户在 App 里拖了进度条），返回跟踪到的位置与总时长；
   * 否则返回 null（位置继续用墙钟外推），但总时长仍可回填。
   */
  _externalTrackedEnd(before, now = Date.now()) {
    if (!this.streamProxy || !before || !before.playToken) return null;
    const tracked = this.streamProxy.getProgress(before.playToken);
    if (!tracked) return null;
    const result = { durationMs: tracked.durationMs > 0 ? tracked.durationMs : undefined };
    const speed = Number(before.speed) > 0 ? Number(before.speed) : 1;
    const elapsedTotal = Math.max(0, now - tracked.at);
    let useTracked = !!tracked.seeked;
    if (!useTracked && tracked.kind === 'range') {
      // 单文件 Range 请求按起始字节比例换算的位置；与墙钟差异较大说明拖动了进度条
      const currentWall = this.player.getState().positionMs;
      const wallAtTracked = currentWall - elapsedTotal * speed;
      if (Math.abs(tracked.positionMs - wallAtTracked) > 10000) useTracked = true;
    }
    if (useTracked) {
      // HLS 分片请求持续到来，用最近一次分片起点 + 该分片内已播放时间估算；
      // 单文件 Range 只在拖动时出现一次，需从该次请求起按墙钟外推（不设 10 秒上限）。
      const advance = tracked.kind === 'range'
        ? elapsedTotal * speed
        : Math.min(elapsedTotal * speed, Math.max(2000, tracked.segmentDurationMs || 6000));
      let positionMs = tracked.positionMs + advance;
      if (tracked.durationMs > 0) positionMs = Math.min(positionMs, tracked.durationMs);
      result.positionMs = Math.max(0, Math.round(positionMs));
    }
    return result;
  }

  /** 结束外置播放器交接（从外置 App 返回网页时调用）：停在外置播放进度并回到暂停态。 */
  async endExternalPlayback(patch = {}) {
    if (this.playbackMode !== 'browser') return this.getPlayerState();
    const before = this.player.getState();
    let positionMs = patch && patch.positionMs !== undefined ? patch.positionMs : undefined;
    let durationMs = patch && patch.durationMs !== undefined ? patch.durationMs : undefined;
    const token = patch && patch.playToken ? String(patch.playToken) : '';
    if (token && token !== before.playToken) return this.getPlayerState();
    if (!before.external || !before.external.active) {
      // 回址晚于页面可见/重载：允许按回传进度补正刚结束的外置会话（需同一 playToken 且未重新播放）
      if (this.player.applyExternalReturnPosition({ positionMs, durationMs })) {
        await this._saveHistoryNow().catch(() => {});
        return this.getPlayerState();
      }
      return this.getPlayerState();
    }
    // 外置 App 内拖动进度条/暂停后，回调可能不带 position：用流代理跟踪到的真实播放位置补正。
    // 单文件 Range 若尚未探测到总时长，先等 MP4 元数据探测完成再换算进度。
    if (this.streamProxy && this.streamProxy.needsRangeDuration && this.streamProxy.needsRangeDuration(before.playToken)) {
      await this.streamProxy.ensureDuration(before.playToken, { timeoutMs: 2500 }).catch(() => 0);
    }
    const tracked = this._externalTrackedEnd(before);
    if (tracked) {
      if (positionMs === undefined && tracked.positionMs !== undefined) positionMs = tracked.positionMs;
      if (durationMs === undefined && tracked.durationMs > 0) durationMs = tracked.durationMs;
    }
    this.player.endExternal({ positionMs, durationMs });
    if (this.streamProxy) this.streamProxy.setExternal(before.playToken, false);
    await this._saveHistoryNow().catch(() => {});
    // 返回完整播放状态（含 hasNext/hasPrev、弹幕、playbackMode），避免切集按钮状态丢失
    return this.getPlayerState();
  }

  /** 浏览器播放的服务端按需转码资源（虚拟 HLS 列表、按需分片），签名校验在 TranscodeService 内。 */
  serveTranscode(req, res, pathname) {
    if (!this.transcode) throw new AppError('当前播放模式不支持服务端转码', 404);
    return this.transcode.serve(req, res, pathname);
  }

  /** 弹幕 ASS 等会话资源的请求转交 StreamProxy 处理（签名校验在 StreamProxy 内）。 */
  serveDanmakuAsset(req, res, pathname) {
    if (!this.streamProxy) throw new AppError('当前播放模式不支持弹幕字幕资源', 404);
    return this.streamProxy.serveAsset(req, res, pathname);
  }

  /** 当前弹幕的 Canvas 布局数据（/api/danmaku/comments）。 */
  getActiveDanmaku() {
    const state = this.danmaku.getState();
    return Object.assign({ state }, this.danmaku.getActiveComments());
  }

  // ---------------------------------------------------------------- danmaku

  async danmakuSearch(keyword) {
    this._requireActivePort();
    return this.danmaku.search(keyword);
  }

  async danmakuEpisodes(params) {
    this._requireActivePort();
    return this.danmaku.episodes(params || {});
  }

  async danmakuManual(params) {
    this._requireActivePort();
    const result = await this.danmaku.loadManual(params || {});
    return { state: this.danmaku.getState(), result };
  }

  async danmakuAuto() {
    this._requireActivePort();
    const result = await this.danmaku.autoLoadCurrent();
    return { state: this.danmaku.getState(), result };
  }

  async danmakuEnable() {
    this._requireActivePort();
    const result = await this.danmaku.enable();
    return { state: this.danmaku.getState(), result };
  }

  async danmakuDisable() {
    await this.danmaku.disable();
    return { state: this.danmaku.getState() };
  }

  // ---------------------------------------------------------------- library

  getHistory() {
    return { items: this.historyStore.list() };
  }

  removeHistory(id) {
    const key = String(id || '');
    const item = this.historyStore.get(key);
    const removed = this.historyStore.remove(key);
    if (removed) this.sync.scheduleAutoDelete([item || key]);
    return { items: this.historyStore.list() };
  }

  clearHistory() {
    const items = this.historyStore.list();
    this.historyStore.clear();
    if (items.length) {
      // 删除必须同步到服务器（墓碑），否则下次拉取会把已删记录"复活"。
      this.sync.scheduleAutoDelete(items);
      this.sync.scheduleAutoPush();
    }
    return { items: [] };
  }

  getSyncState() {
    return this.sync.getState();
  }

  async syncHistory(params = {}) {
    const action = String(params.action || 'all').toLowerCase();
    if (!['all', 'push', 'pull'].includes(action)) throw new AppError('不支持的同步操作');
    const patch = {};
    if (Object.prototype.hasOwnProperty.call(params, 'serverUrl')) patch.serverUrl = String(params.serverUrl == null ? '' : params.serverUrl).trim();
    if (Object.prototype.hasOwnProperty.call(params, 'auto')) patch.auto = !!params.auto;
    if (Object.keys(patch).length) this.updateSettings({ sync: patch });
    const url = this.settings.get().sync.serverUrl;
    if (!url) throw new AppError('请先填写同步服务器地址');
    const result = await this.sync.run(action, url);
    return Object.assign({ action }, result, { settings: this.getPublicSettings(), state: this.sync.getState() });
  }

  async autoPullHistory() {
    const result = await this.sync.autoPull();
    return { result, state: this.sync.getState() };
  }

  getKeeps() {
    return { items: this.keepsStore.list() };
  }

  toggleKeep(entry) {
    if (!entry || !entry.siteKey || !entry.vodId) throw new AppError('收藏条目缺少站点或影片 ID');
    const id = `${entry.siteKey}|${entry.vodId}`;
    const record = {
      id,
      siteKey: String(entry.siteKey),
      siteName: String(entry.siteName || ''),
      vodId: String(entry.vodId),
      vodName: String(entry.vodName || ''),
      vodPic: String(entry.vodPic || ''),
      vodPicRaw: String(entry.vodPicRaw || ''),
      remarks: String(entry.remarks || ''),
      typeName: String(entry.typeName || ''),
    };
    const active = this.keepsStore.toggle(record);
    return { active, id, items: this.keepsStore.list() };
  }

  removeKeep(id) {
    this.keepsStore.remove(String(id || ''));
    return { items: this.keepsStore.list() };
  }

  // ---------------------------------------------------------------- settings

  updateSettings(patch) {
    const before = this.settings.get();
    const after = this.settings.update(patch || {});
    if (this.playbackMode !== 'browser' && JSON.stringify(before.mpv) !== JSON.stringify(after.mpv)) {
      this._refreshMpvInfo();
      this.player.applySettingsIfIdle().catch(() => {});
    }
    const payload = {
      settings: this.getPublicSettings(),
      mpv: clone(this.mpvInfo),
    };
    this._emit('settings', payload);
    return payload;
  }

  // ---------------------------------------------------------------- watch party

  async partyCreate(params) {
    const body = params || {};
    if (!body.media) {
      if (this.current && this.current.media) {
        body.media = this.getPartyMedia(this.current.media);
      } else {
        throw new AppError('请先播放一部影片，或在详情页发起一起看');
      }
    }
    const local = this._partyLocalPlayback();
    const playback = body.playback || (local ? {
      positionMs: local.positionMs, durationMs: local.durationMs, playing: local.playing, idle: false, speed: local.speed,
    } : null);
    const state = await this.party.create({
      serverUrl: body.serverUrl, createKey: body.createKey, nickname: body.nickname,
      roomCode: body.roomCode, media: body.media, playback,
      shareSources: body.shareSources, sourceBundle: body.sourceBundle,
    });
    return state;
  }

  async partyJoin(params) {
    return this.party.join(params || {});
  }

  async partyLeave() {
    await this.party.leave({ notify: true });
    return this.party.getState();
  }

  async partyClose() {
    await this.party.closeRoom();
    return this.party.getState();
  }

  // ---------------------------------------------------------------- party adapter

  _partyLocalPlayback() {
    if (!this.current || !this.current.media) return null;
    let media;
    try {
      media = this.getPartyMedia(this.current.media);
    } catch (e) {
      return null;
    }
    const state = this.player.getState();
    return {
      media,
      positionMs: Math.max(0, Math.round(state.positionMs || 0)),
      durationMs: Math.max(0, Math.round(state.durationMs || 0)),
      playing: this.player.isPlaying(),
      speed: state.speed || 1,
      status: state.status,
      active: this.player.isActive(),
    };
  }

  _createPartyAdapter() {
    return {
      getLocalPlayback: () => this._partyLocalPlayback(),
      getActiveSource: () => {
        const activeId = this.sourceStore.activeId;
        const item = activeId ? this.sourceStore.find(activeId) : null;
        return item ? { url: item.url } : null;
      },
      loadRemoteMedia: async (media, opts) => {
        await this._loadRemoteMedia(media, opts || {});
      },
      pauseLocal: async () => { await this.player.pause(); },
      resumeLocal: async () => { await this.player.resume(); },
      seekLocal: async (ms) => {
        const duration = this.player.getState().durationMs;
        let target = Math.max(0, Number(ms) || 0);
        if (duration > 0) target = Math.min(target, Math.max(0, duration - 200));
        await this.player.seek(target);
      },
      setSpeedLocal: async (speed) => { await this.player.setSpeed(speed); },
      stopLocalIfActive: async () => {
        if (this.player.isActive() || this.current) {
          await this._saveHistoryNow().catch(() => {});
          await this.player.stop().catch(() => {});
          this.danmaku.reset();
          this.current = null;
          this.sync.scheduleAutoPush();
          this._emit('player', this.getPlayerState());
        }
      },
    };
  }

  async _loadRemoteMedia(remoteMedia, { positionMs = 0, playing = true, speed = 1 } = {}) {
    const media = remoteMedia && typeof remoteMedia === 'object' ? remoteMedia : {};
    const isUrlOnly = typeof media.url === 'string' && media.url && !(media.siteKey && media.vodId && media.siteKey !== '__direct__');
    let internal;
    if (isUrlOnly) {
      const url = String(media.url || '');
      if (!/^https?:\/\//i.test(url)) throw new AppError('房间共享的视频地址无效');
      internal = this._buildInternalMedia({
        siteKey: '__direct__', vodId: url, vodName: media.title || media.vodName || url,
        vodPic: media.vodPic || '', vodPicRaw: media.vodPicRaw || '', flag: '', episodeName: '',
        episodeIndex: Number.isFinite(Number(media.episodeIndex)) ? Number(media.episodeIndex) : 0,
        kind: 'vod', url, title: media.title || '',
      });
    } else {
      if (!media.siteKey || !media.vodId) throw new AppError('房间媒体信息不完整');
      const site = this.sourceManager.getSites().find((item) => item.key === media.siteKey);
      internal = this._buildInternalMedia({
        siteKey: media.siteKey, vodId: media.vodId, vodName: media.vodName || '',
        vodPic: this._clientPic(media.vodPic || ''), vodPicRaw: media.vodPic || '',
        flag: media.flag || '', episodeName: media.episodeName || '',
        episodeIndex: Number.isFinite(Number(media.episodeIndex)) ? Number(media.episodeIndex) : 0,
        kind: media.kind === 'live' || (site && site.kind === 'live') ? 'live' : 'vod',
      });
    }
    await this._startMedia(internal, {
      resume: false,
      positionMs: Math.max(0, Number(positionMs) || 0),
      playing: playing !== false,
      speed: Number(speed) > 0 ? Number(speed) : 1,
    });
  }
}

module.exports = { App, APP_VERSION, normalizePlaybackMode };

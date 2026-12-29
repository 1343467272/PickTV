'use strict';

const fs = require('fs');
const path = require('path');
const { EventEmitter } = require('events');
const { AppError, clone, ensureDir, sha256Hex, fetchBuffer, truncate, readJsonFile, writeJsonFile } = require('./util');
const { decodeEntities } = require('./spider');
const { DEFAULT_TITLE_REPLACE, keyOf, titleReplace, episodeNumber } = require('./danmaku-title');
const danmakuSources = require('./danmaku-sources');

const SCREEN_W = 1920;
const SCREEN_H = 1080;

function two(n) {
  return n < 10 ? '0' + n : String(n);
}

function assTime(seconds) {
  const total = Math.max(0, Number(seconds) || 0);
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = Math.floor(total % 60);
  const cs = Math.min(99, Math.floor((total - Math.floor(total)) * 100));
  return `${h}:${two(m)}:${two(s)}.${two(cs)}`;
}

function escapeAssText(text) {
  return String(text)
    .replace(/\\/g, '＼')
    .replace(/\{/g, '｛')
    .replace(/\}/g, '｝')
    .replace(/[\r\n\t]+/g, ' ')
    .replace(/\s{2,}/g, ' ')
    .trim();
}

function estimateTextWidth(text, fontSize) {
  let width = 0;
  for (const ch of String(text)) {
    const code = ch.codePointAt(0);
    if (code > 0x2e7f) width += fontSize; // CJK & full width
    else if (ch === ' ') width += fontSize * 0.3;
    else width += fontSize * 0.56;
  }
  return width;
}

function colorToAss(value) {
  let color = Number(value);
  if (!Number.isFinite(color) || color < 0) color = 0xffffff;
  color = Math.floor(color) & 0xffffff;
  if (color === 0) color = 0xffffff;
  const r = (color >> 16) & 0xff;
  const g = (color >> 8) & 0xff;
  const b = color & 0xff;
  return `&H00${two(b.toString(16).toUpperCase())}${two(g.toString(16).toUpperCase())}${two(r.toString(16).toUpperCase())}&`;
}

/** Parse Bilibili style XML (`<i><d p="time,mode,size,color,...">text</d></i>`). */
function parseDanmakuXml(xml) {
  const text = String(xml == null ? '' : xml);
  const items = [];
  const re = /<d\s+p="([^"]*)"\s*>([\s\S]*?)<\/d>/gi;
  let match;
  while ((match = re.exec(text))) {
    const parts = match[1].split(',');
    const time = parseFloat(parts[0]);
    const mode = parseInt(parts[1], 10);
    const size = parseInt(parts[2], 10) || 25;
    const color = parseInt(parts[3], 10) || 0xffffff;
    let content = match[2];
    if (content.includes('<![CDATA[')) {
      content = content.replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, '$1');
    }
    content = decodeEntities(content.replace(/<[^>]+>/g, '')).replace(/\s+/g, ' ').trim();
    if (!Number.isFinite(time) || time < 0 || !content) continue;
    if (![1, 2, 3, 4, 5, 6].includes(mode)) continue;
    const chars = Array.from(content);
    if (chars.length > 80) content = chars.slice(0, 80).join('');
    items.push({ time, mode, size, color, text: content });
  }
  return items;
}

/**
 * Convert danmaku XML into an ASS subtitle script that mpv (libass) renders above the video.
 * This keeps danmaku rendering independent from the browser and works on top of mpv's 10-bit output.
 */
function xmlToAss(xml, options = {}) {
  const sizeScale = Math.min(2, Math.max(0.5, Number(options.size) || 1));
  const opacity = Math.min(1, Math.max(0.2, options.opacity === undefined ? 0.9 : Number(options.opacity)));
  const speedScale = Math.min(2, Math.max(0.3, Number(options.speed) || 1));
  const area = Math.min(0.95, Math.max(0.3, Number(options.area) || 0.72));
  const maxCount = Math.max(100, Math.min(20000, Number(options.maxCount) || 5000));
  const items = parseDanmakuXml(xml);
  const alpha = Math.round((1 - opacity) * 255).toString(16).toUpperCase().padStart(2, '0');
  const baseLaneHeight = Math.round(44 * sizeScale);
  const scrollLaneCount = Math.max(4, Math.floor((SCREEN_H * area) / baseLaneHeight));
  const staticLaneCount = Math.max(2, Math.floor((SCREEN_H * 0.28) / baseLaneHeight));
  const scrollFree = new Array(scrollLaneCount).fill(-Infinity);
  const topFree = new Array(staticLaneCount).fill(-Infinity);
  const bottomFree = new Array(staticLaneCount).fill(-Infinity);
  const events = [];
  const layout = [];
  let skipped = 0;
  for (const item of items) {
    if (events.length >= maxCount) {
      skipped++;
      continue;
    }
    const fontSize = Math.max(16, Math.min(96, Math.round(item.size * 1.4 * sizeScale)));
    const text = escapeAssText(item.text);
    if (!text) {
      skipped++;
      continue;
    }
    const color = colorToAss(item.color);
    const width = estimateTextWidth(text, fontSize);
    const upperMode = item.mode === 4 || item.mode === 5;
    const duration = upperMode ? 4.0 / speedScale : Math.min(14, Math.max(4.5, (SCREEN_W + width) / (270 * speedScale / sizeScale)));
    const start = item.time;
    const end = start + duration;
    let line = null;
    if (upperMode) {
      const pool = item.mode === 5 ? topFree : bottomFree;
      for (let i = 0; i < pool.length; i++) {
        if (pool[i] <= start - 0.1) {
          pool[i] = start + duration + 0.15;
          line = i;
          break;
        }
      }
      if (line === null) {
        skipped++;
        continue;
      }
      if (item.mode === 5) {
        const y = Math.round(14 + line * baseLaneHeight + baseLaneHeight / 2);
        events.push(`Dialogue: 0,${assTime(start)},${assTime(end)},Danmaku,,0,0,0,,{\\an8\\pos(960,${y})\\c${color}\\1a&H${alpha}&}${text}`);
        layout.push({ t: start, d: duration, mode: 'top', color: item.color, fontSize, width, text: item.text, y, lane: line });
      } else {
        const y = Math.round(SCREEN_H - 14 - line * baseLaneHeight - baseLaneHeight / 2);
        events.push(`Dialogue: 0,${assTime(start)},${assTime(end)},Danmaku,,0,0,0,,{\\an2\\pos(960,${y})\\c${color}\\1a&H${alpha}&}${text}`);
        layout.push({ t: start, d: duration, mode: 'bottom', color: item.color, fontSize, width, text: item.text, y, lane: line });
      }
    } else {
      const reverse = item.mode === 6;
      for (let i = 0; i < scrollFree.length; i++) {
        if (scrollFree[i] <= start - 0.1) {
          // previous comment must have moved far enough that the new one does not overlap
          scrollFree[i] = start + duration * (width / (SCREEN_W + Math.max(1, width))) + 0.35;
          line = i;
          break;
        }
      }
      if (line === null) {
        skipped++;
        continue;
      }
      const y = Math.round(12 + line * baseLaneHeight);
      if (reverse) {
        events.push(`Dialogue: 0,${assTime(start)},${assTime(end)},Danmaku,,0,0,0,,{\\an7\\move(${-Math.ceil(width)},${y},${SCREEN_W},${y})\\c${color}\\1a&H${alpha}&}${text}`);
      } else {
        events.push(`Dialogue: 0,${assTime(start)},${assTime(end)},Danmaku,,0,0,0,,{\\an7\\move(${SCREEN_W},${y},${-Math.ceil(width)},${y})\\c${color}\\1a&H${alpha}&}${text}`);
      }
      layout.push({ t: start, d: duration, mode: reverse ? 'reverse' : 'scroll', color: item.color, fontSize, width, text: item.text, y, lane: line });
    }
  }
  const header = [
    '[Script Info]',
    'ScriptType: v4.00+',
    `PlayResX: ${SCREEN_W}`,
    `PlayResY: ${SCREEN_H}`,
    'WrapStyle: 2',
    'ScaledBorderAndShadow: yes',
    'YCbCr Matrix: TV.709',
    '',
    '[V4+ Styles]',
    'Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding',
    `Style: Danmaku,sans-serif,${Math.round(40 * sizeScale)},&H00FFFFFF,&H00FFFFFF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,1,2,1,7,0,0,0,1`,
    '',
    '[Events]',
    'Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text',
  ];
  if (events.length) events.sort((a, b) => {
    const ta = a.split(',')[1];
    const tb = b.split(',')[1];
    return ta < tb ? -1 : ta > tb ? 1 : 0;
  });
  layout.sort((a, b) => (a.t - b.t) || (a.lane - b.lane));
  return {
    ass: header.join('\n') + '\n' + events.join('\n') + '\n',
    count: events.length,
    skipped,
    total: items.length,
    width: SCREEN_W,
    height: SCREEN_H,
    opacity,
    items: layout,
  };
}

/**
 * 弹幕源记忆（对齐安卓端 danmaku-history.json 的 _resolver_affinity）：
 * 记住某部剧在某播放域名下真正命中的社区节点，后续切集直接先试该节点。
 */
class DanmakuSourceHistory {
  constructor(dataDir) {
    this.file = path.join(dataDir, 'danmaku-history.json');
    const saved = readJsonFile(this.file, {});
    this.root = saved && typeof saved === 'object' && !Array.isArray(saved) ? saved : {};
  }

  _save() {
    try { writeJsonFile(this.file, this.root); } catch (e) { /* ignore */ }
  }

  static sourceKey(query) {
    if (!query) return null;
    try {
      const url = new URL(String(query).trim());
      let host = url.hostname.toLowerCase();
      if (host.startsWith('www.')) host = host.slice(4);
      return host || null;
    } catch (e) {
      return null;
    }
  }

  getAffinity(context, query) {
    if (!context || !query) return null;
    const key = DanmakuSourceHistory.sourceKey(query);
    if (!key) return null;
    const byDirectory = this.root._resolver_affinity && this.root._resolver_affinity[context];
    const record = byDirectory && byDirectory[key];
    if (!record || typeof record !== 'object' || !record.server) return null;
    return { server: record.server, mode: record.mode || '' };
  }

  setAffinity(context, query, server, mode) {
    if (!context || !query || !server) return;
    if (mode !== 'api' && mode !== 'fallback') return;
    const key = DanmakuSourceHistory.sourceKey(query);
    if (!key) return;
    if (!this.root._resolver_affinity || typeof this.root._resolver_affinity !== 'object') this.root._resolver_affinity = {};
    if (!this.root._resolver_affinity[context] || typeof this.root._resolver_affinity[context] !== 'object') this.root._resolver_affinity[context] = {};
    this.root._resolver_affinity[context][key] = {
      server: danmakuSources.normalizeServer(server),
      mode,
      updated_at: Math.floor(Date.now() / 1000),
    };
    this._save();
  }
}

class DanmakuService extends EventEmitter {
  constructor({ sourceManager, settingsStore, player, memoryStore, dataDir, httpTransport }) {
    super();
    this.sm = sourceManager;
    this.settings = settingsStore;
    this.player = player;
    this.memory = memoryStore;
    this.dataDir = dataDir;
    this.cacheDir = path.join(dataDir, 'danmaku');
    this.http = httpTransport || danmakuSources.createHttpTransport();
    this.sourceHistory = new DanmakuSourceHistory(dataDir);
    this.current = null; // { media, extra, playbackUrl }
    this.trackId = null;
    // 浏览器模式下不写 ASS 文件，但保留当前弹幕的 ASS 文本，供外置 mpv（Outplayer / mpv-android）作为字幕轨拉取。
    this.activeAss = null;
    this._catalogWorks = new Map(); // 手动搜索的目录作品缓存（id -> {server,title,source,cover,episodes}）
    this.state = { status: 'off', count: 0, name: '', source: '', provider: '', error: '', trackId: null, contentId: 0 };
    this.activeComments = { id: 0, items: [], width: SCREEN_W, height: SCREEN_H, opacity: 0.9, name: '', provider: '' };
    this._contentSeq = 0;
    this._seq = 0;
    this._trackQueue = Promise.resolve();
  }

  /** 安卓同款默认来源与用户覆盖：用户配置 > 点播源 config.danmaku > 内置默认（始终追加默认兜底）。 */
  sourceOptions() {
    const s = (this.settings.get() && this.settings.get().danmaku) || {};
    let apiServers = danmakuSources.parseServerList(s.apiServers);
    if (!apiServers.length && typeof this.sm.getDanmakuApi === 'function') {
      apiServers = danmakuSources.parseServerList(this.sm.getDanmakuApi());
    }
    for (const server of danmakuSources.parseServerList(danmakuSources.DEFAULT_API_SERVERS)) {
      if (!apiServers.some((item) => danmakuSources.sameServer(item, server))) apiServers.push(server);
    }
    let fallbackServers = danmakuSources.parseServerList(s.fallbackServers);
    if (!fallbackServers.length) fallbackServers = danmakuSources.parseServerList(danmakuSources.DEFAULT_FALLBACK_SERVERS);
    const tmdbRaw = s.tmdbApiKey || danmakuSources.DEFAULT_TMDB_API_KEY;
    return {
      apiServers,
      fallbackServers,
      autoSearchAssociate: s.autoSearchAssociate !== false,
      autoSearchStrict: true,
      autoSearchTmdb: !!s.autoSearchTmdb,
      tmdbApiKey: danmakuSources.tmdbDecodeKey(tmdbRaw),
      titleReplace: s.titleReplace || DEFAULT_TITLE_REPLACE,
    };
  }

  _contextKey(name) {
    return keyOf(name) || 'default';
  }

  _rememberAffinity(context, playbackUrl, result) {
    if (!result || typeof result.isAffinityWorthRemembering !== 'function' || !result.isAffinityWorthRemembering()) return;
    if (!playbackUrl) return;
    try { this.sourceHistory.setAffinity(context, playbackUrl, result.server, result.mode); } catch (e) { /* ignore */ }
  }

  /** 安卓默认自动匹配：站点直链解析 → 记忆节点 → extcomment → fallback → 目录搜索 → 360kan 严格关联。 */
  async _androidAuto(name, number, playbackUrl, media) {
    const options = this.sourceOptions();
    const context = this._contextKey(name);
    const episodeLabel = (media && media.episodeName) || (number ? `第${number}集` : '');
    const target = number > 0 ? number : episodeNumber(episodeLabel);
    let lastError = null;
    const cleanName = titleReplace(name || '', options.titleReplace) || name || '';
    const local = !playbackUrl || !/^https?:\/\//i.test(playbackUrl);
    const chainTask = (async () => {
      if (local) return null;
      const affinity = this.sourceHistory.getAffinity(context, playbackUrl);
      if (affinity) {
        options.affinityServer = affinity.server;
        options.affinityMode = affinity.mode;
      }
      try {
        const chain = await danmakuSources.forUrl(this.http, playbackUrl, options);
        if (!chain.isEmpty()) {
          this._rememberAffinity(context, playbackUrl, chain);
          const provider = `${chain.mode}:${chain.server || ''}${chain.label ? ' · ' + chain.label : ''}`;
          return { comments: chain.comments, provider };
        }
      } catch (error) {
        lastError = error;
      }
      return null;
    })();

    const catalogTask = (async () => {
      try {
        const catalog = await danmakuSources.searchCatalogue(this.http, options, cleanName, episodeLabel, target);
        if (catalog.item) {
          try {
            const comments = await danmakuSources.fetchCatalogueComments(this.http, catalog.item);
            if (comments.length) {
              let host = catalog.server;
              try { host = new URL(catalog.server).host; } catch (e) { /* keep */ }
              return {
                comments,
                provider: `目录:${catalog.item.source || '默认来源'}${host ? ' @' + host : ''}`,
              };
            }
          } catch (error) {
            lastError = error;
          }
        } else if (catalog.error) {
          lastError = catalog.error;
        }
      } catch (error) {
        lastError = error;
      }
      return null;
    })();

    // URL 来源链与目录搜索并发执行以缩短等待，但结果优先级仍按安卓顺序：来源链优先于目录搜索。
    const [chainResult, catalogResult] = await Promise.all([chainTask, catalogTask]);
    if (chainResult) return { comments: chainResult.comments, provider: chainResult.provider, error: null };
    if (catalogResult) return { comments: catalogResult.comments, provider: catalogResult.provider, error: null };

    if (options.autoSearchAssociate) {
      try {
        const extra = await danmakuSources.forTitleAssociation(this.http, cleanName, target, options);
        if (!extra.isEmpty()) {
          const siteLabel = extra.candidate ? (extra.candidate.siteName || extra.candidate.site) : (extra.mode || '');
          return {
            comments: extra.comments,
            provider: `360kan:${siteLabel}${extra.server ? ' · ' + extra.mode + ':' + extra.server : ''}`,
            error: null,
          };
        }
      } catch (error) {
        if (!lastError) lastError = error;
      }
    }

    return { comments: [], provider: '', error: lastError };
  }

  _enqueueTrack(fn) {
    const run = this._trackQueue.then(fn, fn);
    this._trackQueue = run.catch(() => {});
    return run;
  }

  _setState(patch) {
    this.state = Object.assign({}, this.state, patch, { trackId: this.trackId });
    this.emit('change', clone(this.state));
  }

  getState() {
    return Object.assign({}, clone(this.state), { trackId: this.trackId });
  }

  /** 浏览器 Canvas 渲染所需的当前弹幕布局（与 ASS 轨使用同一套车道/时间结果）。 */
  getActiveComments() {
    return clone(this.activeComments);
  }

  /** 当前已加载弹幕对应的 ASS 字幕文本（浏览器模式供外置 mpv 作为字幕 URL 加载）。 */
  getActiveAss() {
    if (this.state.status !== 'loaded' || !this.activeAss || !this.activeAss.ass) return null;
    return { name: this.activeAss.name || '', count: this.activeAss.count || 0, ass: this.activeAss.ass };
  }

  memoryKey(media) {
    if (!media) return '';
    return `${media.siteKey || ''}|${media.vodId || ''}|${media.flag || ''}`;
  }

  episodeNumberFor(media) {
    const name = String(media && media.episodeName ? media.episodeName : '');
    let match = name.match(/第\s*(\d+)\s*[集话話期回]/);
    if (!match) match = name.match(/(\d+)/);
    if (match) {
      const num = parseInt(match[1], 10);
      if (Number.isFinite(num) && num > 0) return num;
    }
    return Math.max(1, (Number(media && media.episodeIndex) || 0) + 1);
  }

  _danmakuBase() {
    const base = this.sm.getDanmakuUrl();
    if (!base) return null;
    try {
      return new URL(base);
    } catch (e) {
      return null;
    }
  }

  async _getText(url) {
    let result;
    try {
      result = await fetchBuffer(url, { timeout: 25000, maxBytes: 32 * 1024 * 1024 });
    } catch (error) {
      throw new AppError('弹幕接口请求失败：' + (error.message || error), 502);
    }
    if (!result.ok) {
      let message = '';
      try {
        const json = JSON.parse(result.text);
        message = json.message || json.msg || '';
      } catch (e) {
        message = truncate(result.text.replace(/\s+/g, ' ').trim(), 160);
      }
      throw new AppError(message || `弹幕接口返回 HTTP ${result.status}`, 502);
    }
    return result.text;
  }

  async _getJson(url) {
    const text = await this._getText(url);
    let json;
    try {
      json = JSON.parse(text);
    } catch (e) {
      throw new AppError('弹幕接口返回格式无效', 502);
    }
    if (json && json.code !== undefined && Number(json.code) !== 200) {
      throw new AppError(json.message || '弹幕接口返回错误', 502);
    }
    return json;
  }

  async _removeCurrentTrackUnlocked() {
    const id = this.trackId;
    this.trackId = null;
    this.activeAss = null;
    try {
      await this.player.setDanmakuSmooth(false);
    } catch (e) { /* player may not be running */ }
    if (id === null || id === undefined) return;
    try {
      await this.player.removeSub(id);
    } catch (e) { /* file may have been replaced */ }
  }

  _removeCurrentTrack() {
    return this._enqueueTrack(() => this._removeCurrentTrackUnlocked());
  }

  reset() {
    this._seq++;
    this.current = null;
    this.activeAss = null;
    this.activeComments = { id: 0, items: [], width: SCREEN_W, height: SCREEN_H, opacity: 0.9, name: '', provider: '' };
    this._removeCurrentTrack().catch(() => {});
    this._setState({ status: 'off', count: 0, name: '', source: '', provider: '', error: '', contentId: 0 });
  }

  /** Called after a new video has loaded. Starts automatic/manual-memory danmaku loading. */
  async prepareForPlayback(media, extra, options = {}) {
    this._seq++;
    const seq = this._seq;
    const playbackUrl = options && options.playbackUrl ? String(options.playbackUrl) : '';
    this.current = media ? { media: clone(media), extra: clone(extra || {}), playbackUrl } : null;
    // 先清空界面状态，避免新视频加载期间 UI/调用方仍看到上一集的弹幕状态。
    this._setState({ status: 'idle', count: 0, name: '', source: '', provider: '', error: '', contentId: 0 });
    await this._removeCurrentTrack();
    if (seq !== this._seq) return;
    const settings = this.settings.get();
    if (!this.current) return;
    if (!settings.danmaku.enabled || (extra && extra.nodanmu)) {
      this._setState({ status: 'off' });
      return;
    }
    const mediaInfo = this.current.media;
    if (!mediaInfo || !mediaInfo.siteKey || mediaInfo.siteKey === '__direct__') {
      this._setState({ status: 'off' });
      return;
    }
    try {
      const mem = this.memory.get(this.memoryKey(mediaInfo));
      const number = this.episodeNumberFor(mediaInfo);
      if (mem) {
        let episodeKey = '';
        if (mem.selected && mem.selected[String(mediaInfo.episodeIndex)]) {
          episodeKey = mem.selected[String(mediaInfo.episodeIndex)];
        } else if (Array.isArray(mem.episodes) && mem.episodes.length) {
          const matched = mem.episodes.find((ep) => Number(ep.fileNum) === number)
            || mem.episodes.find((ep) => new RegExp(`第\\s*0*${number}\\s*[集话話期回]`).test(ep.name || ''));
          if (matched) episodeKey = matched.key;
        }
        if (episodeKey) {
          await this._loadManual(episodeKey, mem.episodes || [], { keyword: mem.keyword, item: { id: mem.animeId }, fromMemory: true }, seq);
          return;
        }
        if (mem.keyword && settings.danmaku.auto) {
          // try episodes lookup from remembered keyword before falling back
          try {
            const episodes = await this.episodes({ anime: mem.keyword });
            const matched = episodes.find((ep) => Number(ep.fileNum) === number)
              || episodes.find((ep) => new RegExp(`第\\s*0*${number}\\s*[集话話期回]`).test(ep.name || ''));
            if (matched) {
              await this._loadManual(matched.key, episodes, { keyword: mem.keyword, item: { id: mem.animeId }, fromMemory: true }, seq);
              return;
            }
          } catch (e) { /* fall back to auto */ }
        }
      }
      if (settings.danmaku.auto) {
        await this._autoLoad(mediaInfo.vodName, number, seq);
      }
    } catch (error) {
      if (seq !== this._seq) return;
      this._setState({ status: 'failed', error: truncate(error.message || String(error), 200), contentId: 0 });
    }
  }

  async _autoLoad(name, number, seq) {
    const base = this._danmakuBase();
    const label = `${name} 第${number}集`;
    if (seq !== undefined) this._setState({ status: 'loading', source: 'auto', provider: '', name: label, error: '', contentId: 0 });
    let chainResult = null;
    if (this.current && this.current.media) {
      try {
        chainResult = await this._androidAuto(name, number, this.current.playbackUrl || '', this.current.media);
      } catch (error) {
        chainResult = { comments: [], provider: '', error };
      }
      if (seq !== undefined && seq !== this._seq) return { count: 0 };
      if (chainResult && chainResult.comments && chainResult.comments.length) {
        return this._applyComments(chainResult.comments, { name: label, source: 'auto', provider: chainResult.provider }, seq);
      }
    }
    if (base) {
      const url = `${base.origin}/danmu/auto?name=${encodeURIComponent(name || '')}&episode=${encodeURIComponent(String(number))}`;
      const xml = await this._getText(url);
      if (seq !== undefined && seq !== this._seq) return;
      return this._applyXml(xml, { name: label, source: 'auto', provider: '点播源接口' }, seq);
    }
    if (chainResult && chainResult.error) throw chainResult.error;
    if (seq !== undefined && seq === this._seq) this._setState({ status: 'empty', count: 0, name: label, source: 'auto', provider: '', error: '', contentId: 0 });
    return { count: 0 };
  }

  async _applyComments(comments, { name, source, provider }, seq) {
    if (!comments || !comments.length) {
      if (seq === undefined || seq === this._seq) this._setState({ status: 'empty', count: 0, name, source, provider: provider || '', error: '', contentId: 0 });
      return { count: 0 };
    }
    return this._applyXml(danmakuSources.commentsToXml(comments), { name, source, provider }, seq);
  }

  _commitActiveComments(result, { name, provider }) {
    this.activeComments = {
      id: ++this._contentSeq,
      items: result.items || [],
      width: result.width || SCREEN_W,
      height: result.height || SCREEN_H,
      opacity: result.opacity === undefined ? 0.9 : result.opacity,
      name: name || '',
      provider: provider || '',
    };
    return this.activeComments.id;
  }

  async _applyXml(xml, { name, source, provider }, seq) {
    const result = xmlToAss(xml, this.settings.get().danmaku);
    if (!result.count) {
      if (seq === undefined || seq === this._seq) {
        this.activeAss = null;
        this._setState({ status: 'empty', count: 0, name, source, provider: provider || '', error: '', contentId: 0 });
      }
      return { count: 0 };
    }
    return this._enqueueTrack(async () => {
      if (seq !== undefined && seq !== this._seq) return { count: 0 };
      await this._removeCurrentTrackUnlocked();
      if (seq !== undefined && seq !== this._seq) return { count: 0 };
      if (this.player.headless) {
        // Docker/远程模式：不写 ASS 文件，浏览器端用同一份布局数据在 Canvas 上叠加渲染；
        // 同时保留 ASS 文本，外置 mpv 播放时可作为字幕 URL 交给外置 App。
        this.trackId = null;
        this.activeAss = { name, count: result.count, ass: result.ass };
        const contentId = this._commitActiveComments(result, { name, provider });
        this._setState({ status: 'loaded', count: result.count, name, source, provider: provider || '', error: '', contentId });
        return { count: result.count, skipped: result.skipped, total: result.total };
      }
      ensureDir(this.cacheDir);
      const file = path.join(this.cacheDir, `danmaku-${sha256Hex(String(name) + '|' + result.count + '|' + result.ass.length).slice(0, 20)}.ass`);
      fs.writeFileSync(file, result.ass, 'utf8');
      const id = await this.player.addSub(file, { select: true, title: '弹幕' });
      if (seq !== undefined && seq !== this._seq) {
        if (id !== null && id !== undefined) {
          try { await this.player.removeSub(id); } catch (e) { /* ignore */ }
          try { await this.player.setDanmakuSmooth(false); } catch (e) { /* ignore */ }
        }
        return { count: 0 };
      }
      this.trackId = id;
      // 滚动弹幕在视频帧率下会抖动，加载弹幕后提升输出帧率让弹幕按显示刷新率逐步移动。
      await this.player.setDanmakuSmooth(true).catch(() => {});
      const contentId = this._commitActiveComments(result, { name, provider });
      this._setState({ status: 'loaded', count: result.count, name, source, provider: provider || '', error: '', contentId });
      return { count: result.count, skipped: result.skipped, total: result.total };
    });
  }

  /** 点播源自带的弹幕搜索接口（nodejs 源 /danmusearch）。 */
  async _sourceSearch(text) {
    const base = this._danmakuBase();
    if (!base) return { providers: [], items: [] };
    const json = await this._getJson(`${base.origin}/danmusearch/api/search?keyword=${encodeURIComponent(text)}`);
    const data = json && json.data ? json.data : {};
    const items = [];
    const providers = [];
    if (Array.isArray(data)) {
      for (const entry of data) {
        if (!entry || typeof entry !== 'object') continue;
        items.push({
          id: String(entry.Id ?? entry.id ?? ''),
          name: String(entry.Name ?? entry.name ?? entry.title ?? ''),
          searchName: String(entry.SearchName ?? entry.name ?? ''),
          cover: String(entry.cover ?? entry.pic ?? ''),
          source: String(entry.source ?? ''),
          provider: '',
        });
      }
    } else if (data && typeof data === 'object') {
      for (const [key, group] of Object.entries(data)) {
        if (!group || typeof group !== 'object') continue;
        const label = String(group.name || key);
        providers.push({ key, name: label });
        const list = Array.isArray(group.data) ? group.data : Array.isArray(group.list) ? group.list : [];
        for (const entry of list) {
          if (!entry || typeof entry !== 'object') continue;
          items.push({
            id: String(entry.Id ?? entry.id ?? entry.animeId ?? ''),
            name: String(entry.Name ?? entry.name ?? entry.title ?? ''),
            searchName: String(entry.SearchName ?? entry.name ?? ''),
            cover: String(entry.cover ?? entry.pic ?? ''),
            source: String(entry.source ?? ''),
            provider: key,
          });
        }
      }
    }
    return { providers, items };
  }

  /**
   * 手动搜索弹幕：安卓同款目录源（cynnsq/dandanplay 等 API 接口）与
   * 点播源自带接口并发搜索，目录作品在前、点播源结果在后。
   */
  async search(keyword) {
    const text = (keyword == null ? '' : String(keyword)).trim();
    if (!text) throw new AppError('请输入要搜索的影片名称');
    const options = this.sourceOptions();
    let catalogError = null;
    let sourceError = null;
    const [works, sourceResult] = await Promise.all([
      danmakuSources.searchManualCatalog(this.http, options, text).catch((error) => {
        catalogError = error;
        return [];
      }),
      this._sourceSearch(text).catch((error) => {
        sourceError = error;
        return { providers: [], items: [] };
      }),
    ]);
    const items = [];
    const providers = [];
    for (const work of works) {
      const id = 'cat:' + sha256Hex(`${work.server}|${work.source}|${work.title}`).slice(0, 16);
      this._catalogWorks.set(id, work);
      if (this._catalogWorks.size > 60) {
        const oldest = this._catalogWorks.keys().next().value;
        this._catalogWorks.delete(oldest);
      }
      let host = '';
      try { host = new URL(work.server).host; } catch (e) { /* keep */ }
      items.push({
        id,
        name: work.title,
        searchName: work.title,
        cover: work.cover || '',
        source: work.source || '目录',
        provider: host,
      });
    }
    if (works.length && sourceResult.items.length) providers.push({ key: 'catalog', name: '目录源' });
    if (sourceResult.items.length) {
      for (const provider of sourceResult.providers) providers.push(provider);
      items.push(...sourceResult.items);
    }
    // 所有来源都失败且没有任何结果时，向上抛出错误（前端展示失败横幅而非“无结果”）
    if (!items.length && (catalogError || sourceError)) throw catalogError || sourceError;
    return { keyword: text, providers, items };
  }

  async episodes({ animeId, anime } = {}) {
    // 目录源作品：直接使用搜索时缓存的分集（含弹幕直链 url）
    const id = animeId == null ? '' : String(animeId);
    if (id.startsWith('cat:')) {
      const work = this._catalogWorks.get(id);
      if (!work) throw new AppError('弹幕作品缓存已过期，请重新搜索');
      return work.episodes.map((ep) => ({
        key: 'cat:' + String(ep.episodeId || ep.url),
        name: String(ep.episodeName || ep.name || ''),
        fileNum: Number(ep.episodeNumber) || 0,
        url: String(ep.url || ''),
        source: String(ep.source || work.source || ''),
        direct: true,
      })).filter((entry) => entry.name || entry.url);
    }
    const base = this._danmakuBase();
    if (!base) throw new AppError('当前源未提供弹幕搜索接口');
    let query;
    if (animeId) query = 'animeId=' + encodeURIComponent(String(animeId));
    else if (anime) query = 'anime=' + encodeURIComponent(String(anime));
    else throw new AppError('缺少作品 ID 或名称');
    const json = await this._getJson(`${base.origin}/danmusearch/api/episodes?${query}`);
    const list = Array.isArray(json.data) ? json.data : [];
    return list.map((entry) => ({
      key: String(entry.Key ?? entry.key ?? entry.id ?? ''),
      name: String(entry.Name ?? entry.name ?? ''),
      fileNum: Number(entry.FileNum ?? entry.fileNum ?? 0) || 0,
      url: String(entry.Url ?? entry.url ?? ''),
    })).filter((entry) => entry.key);
  }

  async _loadManual(episodeKey, episodes, { keyword = '', item = null } = {}, seq) {
    this._setState({ status: 'loading', source: 'manual', provider: '', error: '', contentId: 0 });
    const episode = (episodes || []).find((ep) => ep && ep.key === episodeKey);
    const label = episode ? (episode.name || `弹幕 ${episodeKey}`) : `弹幕 ${episodeKey}`;
    let result;
    if (episode && episode.direct && /^https?:\/\//i.test(String(episode.url || ''))) {
      // 目录源直链分集：直接抓取该集弹幕并解析
      const comments = await danmakuSources.fetchCatalogueComments(this.http, episode);
      if (seq !== undefined && seq !== this._seq) return { count: 0 };
      let host = '';
      try { host = new URL(episode.url).host; } catch (e) { /* ignore */ }
      result = await this._applyComments(comments, {
        name: label,
        source: 'manual',
        provider: `目录:${episode.source || '目录'}${host ? ' @' + host : ''}`,
      }, seq);
    } else {
      const base = this._danmakuBase();
      if (!base) throw new AppError('当前源未提供弹幕接口');
      const xml = await this._getText(`${base.origin}/danmu/manual?id=${encodeURIComponent(String(episodeKey))}`);
      if (seq !== undefined && seq !== this._seq) return { count: 0 };
      result = await this._applyXml(xml, { name: label, source: 'manual' }, seq);
    }
    // persist manual pick for the current media
    const media = this.current && this.current.media;
    if (media && media.siteKey && media.siteKey !== '__direct__') {
      const key = this.memoryKey(media);
      const memory = this.memory.get(key) || { animeId: '', keyword: '', episodes: [], selected: {} };
      memory.keyword = keyword || memory.keyword || '';
      if (item && item.id) memory.animeId = String(item.id);
      if (Array.isArray(episodes) && episodes.length) memory.episodes = episodes;
      memory.selected = memory.selected || {};
      if (media.episodeIndex !== undefined && media.episodeIndex !== null) {
        memory.selected[String(media.episodeIndex)] = String(episodeKey);
      }
      this.memory.set(key, memory);
    }
    return result;
  }

  async loadManual({ episodeKey, episodes = [], keyword = '', item = null } = {}) {
    if (!episodeKey) throw new AppError('缺少弹幕分集标识');
    if (!this.player.isActive()) throw new AppError('请先开始播放再加载弹幕', 409);
    this._seq++;
    const seq = this._seq;
    return this._loadManual(String(episodeKey), episodes, { keyword, item }, seq);
  }

  async autoLoadCurrent() {
    if (!this.player.isActive()) throw new AppError('请先开始播放再加载弹幕', 409);
    const media = this.current && this.current.media;
    if (!media) throw new AppError('当前没有正在播放的影片', 409);
    this._seq++;
    const seq = this._seq;
    this._setState({ status: 'loading', source: 'auto', provider: '', error: '', contentId: 0 });
    return this._autoLoad(media.vodName || media.title || '', this.episodeNumberFor(media), seq);
  }

  async enable() {
    if (!this.current || !this.current.media) throw new AppError('当前没有正在播放的影片', 409);
    const media = this.current.media;
    const extra = this.current.extra;
    // Bypass the "enabled" gate by checking memory/auto explicitly.
    this._seq++;
    const seq = this._seq;
    await this._removeCurrentTrack();
    this._setState({ status: 'loading', provider: '', error: '', contentId: 0 });
    try {
      const mem = this.memory.get(this.memoryKey(media));
      const number = this.episodeNumberFor(media);
      if (mem && mem.selected && mem.selected[String(media.episodeIndex)]) {
        return await this._loadManual(mem.selected[String(media.episodeIndex)], mem.episodes, { keyword: mem.keyword, item: { id: mem.animeId } }, seq);
      }
      if (mem && Array.isArray(mem.episodes) && mem.episodes.length) {
        const matched = mem.episodes.find((ep) => Number(ep.fileNum) === number);
        if (matched) return await this._loadManual(matched.key, mem.episodes, { keyword: mem.keyword, item: { id: mem.animeId } }, seq);
      }
      if (extra && extra.nodanmu) {
        this._setState({ status: 'empty', error: '该视频不支持弹幕', contentId: 0 });
        return { count: 0 };
      }
      return await this._autoLoad(media.vodName || media.title || '', number, seq);
    } catch (error) {
      if (seq === this._seq) this._setState({ status: 'failed', error: truncate(error.message || String(error), 200) });
      throw error;
    }
  }

  async disable() {
    this._seq++;
    await this._removeCurrentTrack();
    this._setState({ status: 'off', count: 0, name: '', source: '', provider: '', error: '', contentId: 0 });
  }
}

module.exports = { DanmakuService, parseDanmakuXml, xmlToAss, assTime, escapeAssText, colorToAss };

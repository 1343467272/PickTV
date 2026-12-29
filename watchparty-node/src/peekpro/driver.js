'use strict';
// PeekPro 本地播放驱动：把房间播放状态投递到 PeekPro 的外部桥接状态文件
// （peekpro_external_bridge.lua 每 0.25s 轮询该 JSON），读取事件文件
// （episodeSelected / playbackCompleted），并通过配套 Lua（peekpro_party）
// 上报 time-pos/pause/speed/duration/eof、消费 play/seek/speed 命令。
const fs = require('fs');
const path = require('path');
const os = require('os');
const { discoverStateFile } = require('./discover');

const SEEK_THRESHOLD_MS = 2000;
const SNAPSHOT_INTERVAL_MS = 1500;
const STATUS_POLL_MS = 250;
const EVENT_POLL_MS = 300;

function readJsonSafe(file) {
  try {
    if (!fs.existsSync(file)) return null;
    return JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch (e) { return null; }
}

function writeJsonAtomic(file, obj) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  const tmp = file + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(obj), 'utf8');
  fs.renameSync(tmp, file);
}

class PeekProDriver {
  constructor({ cfg, bus }) {
    this.cfg = cfg;
    this.bus = bus;
    this.internal = null;          // app.internal（创建后注入）
    this.activeRoom = null;
    this.participant = null;
    this.claims = null;
    this.unsubscribe = null;
    this.discovered = null;
    this.stateFile = '';
    this.eventFile = '';
    this.statusFile = path.join(cfg.dataDir, 'peekpro', 'party_status.json');
    this.cmdFile = path.join(cfg.dataDir, 'peekpro', 'party_cmd.json');
    this.lastAppliedStatus = null; // 上次已应用到播放器的状态（含时间线）
    this.lastEventNonce = null;
    this.lastCmdVersion = 0;
    this.lastSnapshotAt = 0;
    this.lastBridgeState = null;   // 上次写入 bridge 的序列化
    this.resolver = null;
    this.lastResolve = null;          // {ok,url,headers,episodes,title,siteName,error}
    this.lastResolveAt = 0;
    this.retryResolveMs = 15000;
    this.timers = [];
  }

  setResolver(resolver) { this.resolver = resolver; }

  async resolveMedia(media, episodeIndex) {
    if (!this.resolver) return { ok: false, error: '解析器未就绪' };
    const r = await this.resolver.resolve(media, episodeIndex);
    this.lastResolve = r;
    this.lastResolveAt = Date.now();
    return r;
  }

  resolveFiles() {
    const d = discoverStateFile({ peekproDir: this.cfg.peekproDir, explicit: this.cfg.peekproStateFile, dataDir: this.cfg.dataDir });
    this.discovered = d;
    this.stateFile = d.stateFile;
    this.eventFile = d.stateFile ? d.stateFile + '.event.json' : '';
    if (d.detected && d.stateFile) console.log('[peekpro] 已发现/使用 PeekPro 桥接状态文件:', d.stateFile);
  }

  activateForRoom(code, opts) {
    if (!this.internal) throw new Error('driver internal not injected');
    if (this.activeRoom === code) return;
    this.deactivate();
    this.resolveFiles();
    const deviceId = 'peekpro-local-' + os.hostname().slice(0, 40);
    const joined = this.internal.joinAsDevice(code, { nickname: opts.nickname || '本机PeekPro', deviceId });
    this.activeRoom = code;
    this.participant = joined.participant;
    this.claims = joined.claims;
    this.lastAppliedStatus = null;
    this.lastEventNonce = null;
    this.unsubscribe = this.bus.subscribeFn(code, (env) => this.onBusEnvelope(env));
    // 立即把当前房间状态投递到 PeekPro
    try {
      const room = this.internal.getStore().roomSafe(code);
      if (room) this.applyRoomPlayback({ type: 'SNAPSHOT', payload: room.playback, room }).catch((e) => console.warn('[peekpro] 初始投递失败:', e.message));
    } catch (e) { console.warn('[peekpro] 初始投递失败:', e.message); }
    console.log('[peekpro] 已接入房间', code, '（参与人:', this.participant.id, '）');
  }

  deactivate() {
    if (this.unsubscribe) { try { this.unsubscribe(); } catch (e) { /* ignore */ } this.unsubscribe = null; }
    this.activeRoom = null;
    this.participant = null;
    this.claims = null;
    this.lastAppliedStatus = null;
  }

  onBusEnvelope(env) {
    if (!this.activeRoom || !this.participant) return;
    if (env.senderId === this.participant.id) return; // 自己的事件回环
    if (env.type === 'ROOM_CLOSED') { this.deactivate(); return; }
    if (['PLAY', 'PAUSE', 'SEEK', 'SET_SPEED', 'LOAD', 'CHANGE_EPISODE', 'SNAPSHOT'].includes(env.type)) {
      try {
        const room = this.internal.getStore().roomSafe(env.roomId);
        if (room) this.applyRoomPlayback({ type: env.type, payload: env.payload, room });
      } catch (e) { /* room gone */ }
    }
  }

  // 房间状态 → bridge 状态文件 + party 命令文件（异步：必要时经内部站点解析）
  async applyRoomPlayback({ type, payload, room }) {
    if (!payload) return;
    let media = payload.media || room.playback.media || {};
    const episodesRaw = Array.isArray(media.episodes) ? media.episodes : [];
    const index = typeof media.episodeIndex === 'number' ? media.episodeIndex : (typeof media.currentIndex === 'number' ? media.currentIndex : 0);
    if (!(media.url && media.url !== '') && media.siteKey && this.resolver) {
      try {
        const r = await this.resolveMedia(media, index);
        if (r && r.ok) {
          media = Object.assign({}, media, {
            url: r.url,
            httpHeaders: (r.headers && Object.keys(r.headers).length ? r.headers : media.httpHeaders),
            episodes: (r.episodes && r.episodes.length ? r.episodes : media.episodes),
            title: r.title || media.title || media.vodName,
          });
          console.log('[peekpro] 已用内部站点解析 [' + (r.siteName || media.siteKey) + '] -> ' + r.url);
        } else {
          console.warn('[peekpro] 内部站点解析失败:', r && r.error);
        }
      } catch (e) {
        this.lastResolve = { ok: false, error: e.message };
        this.lastResolveAt = Date.now();
        console.warn('[peekpro] 内部站点解析异常:', e.message);
      }
    }
    const episodes = Array.isArray(media.episodes) ? media.episodes : [];
    const title = media.title || media.vodName || payload.title || '';
    const currentEp = episodes[index] || null;
    const state = {
      version: room.sequence,
      title,
      url: currentEp && currentEp.url ? currentEp.url : (media.url || ''),
      danmakuSource: media.danmakuSource || '',
      danmakuEnabled: !!media.danmakuEnabled,
      episodes: episodes.length > 1 ? episodes.map((e, i) => ({ index: i, name: e.name })) : [],
      currentIndex: index,
      ...(media.httpHeaders ? { httpHeaders: media.httpHeaders } : {}),
    };
    const serialized = JSON.stringify(state);
    if (serialized !== this.lastBridgeState) {
      if (this.stateFile) {
        try { writeJsonAtomic(this.stateFile, state); this.lastBridgeState = serialized; }
        catch (e) { console.warn('[peekpro] 写状态文件失败:', e.message); }
      } else {
        console.warn('[peekpro] 未配置/未发现 PeekPro 桥接状态文件（设置 PEEKPRO_STATE_FILE 可覆盖）');
      }
    }
    if (type === 'PLAY' || type === 'PAUSE' || type === 'SEEK' || type === 'SET_SPEED') {
      this.lastCmdVersion += 1;
      const cmd = { version: this.lastCmdVersion, roomSequence: room.sequence, mediaUrl: media.url || '' };
      if (type === 'PLAY' || type === 'PAUSE') cmd.play = payload.playing === true;
      if (type === 'SEEK') cmd.seekMs = Math.max(0, payload.positionMs || 0);
      if (type === 'SET_SPEED') cmd.speed = payload.speed || 1;
      try { writeJsonAtomic(this.cmdFile, cmd); } catch (e) { /* ignore */ }
      this.lastAppliedStatus = {
        playing: payload.playing === true,
        positionMs: Math.max(0, payload.positionMs || 0),
        durationMs: Math.max(0, payload.durationMs || 0),
        speed: payload.speed || 1,
        at: Date.now(),
      };
    }
  }

  startTimers() {
    if (this.timers.length) return;
    this.timers.push(setInterval(() => { try { this.pollStatus(); } catch (e) { /* ignore */ } }, STATUS_POLL_MS));
    this.timers.push(setInterval(() => { try { this.pollEvents(); } catch (e) { /* ignore */ } }, EVENT_POLL_MS));
    for (const t of this.timers) if (t.unref) t.unref();
  }
  stopTimers() { for (const t of this.timers) clearInterval(t); this.timers = []; }

  expectedPosition() {
    if (!this.lastAppliedStatus) return null;
    const s = this.lastAppliedStatus;
    if (!s.playing) return s.positionMs;
    return s.positionMs + (Date.now() - s.at) * s.speed;
  }

  pollStatus() {
    if (!this.activeRoom || !this.participant || !this.claims || !this.internal) return;
    // 内部站点解析退避重试（失败或尚未尝试时）
    try {
      const room0 = this.internal.getStore().roomSafe(this.activeRoom);
      if (room0) {
        const m0 = room0.playback.media || {};
        const unresolved = !(m0.url && m0.url !== '') && m0.siteKey && this.resolver;
        if (unresolved && (this.lastResolveAt === 0 || (this.lastResolve && !this.lastResolve.ok && Date.now() - this.lastResolveAt >= this.retryResolveMs))) {
          this.applyRoomPlayback({ type: 'SNAPSHOT', payload: room0.playback, room: room0 }).catch(() => {});
        }
      }
    } catch (e) { /* ignore */ }
    const status = readJsonSafe(this.statusFile);
    if (!status || typeof status !== 'object') return;
    const room = this.internal.getStore().roomSafe(this.activeRoom);
    if (!room) return;
    const pid = this.participant.id;
    let p;
    try { p = this.internal.getStore().participant(this.activeRoom, pid); } catch (e) { return; }
    if (!p.active) return;
    const canControl = p.canControl;
    const isController = room.controllerId === pid;
    const media = room.playback.media;
    const statusPos = Math.max(0, status.positionMs || 0);
    const statusDur = Math.max(0, status.durationMs || 0);
    const now = Date.now();
    const statusSpeed = typeof status.speed === 'number' ? status.speed : 1;

    const buildState = (overrides) => Object.assign({ media, positionMs: statusPos, durationMs: statusDur, speed: statusSpeed, playing: status.playing === true }, overrides);

    const prev = this.lastAppliedStatus;
    if (prev && prev.playing !== status.playing) {
      if (canControl) {
        this.internal.applyPlayback(this.activeRoom, pid, { type: status.playing ? 'PLAY' : 'PAUSE', state: buildState() }, true);
        this.lastAppliedStatus = { playing: status.playing === true, positionMs: statusPos, durationMs: statusDur, speed: statusSpeed, at: now };
        return;
      }
    }
    if (prev && Math.abs(prev.speed - statusSpeed) > 0.05 && canControl) {
      this.internal.applyPlayback(this.activeRoom, pid, { type: 'SET_SPEED', state: buildState() }, true);
      this.lastAppliedStatus = { playing: status.playing === true, positionMs: statusPos, durationMs: statusDur, speed: statusSpeed, at: now };
      return;
    }
    if (prev && status.playing) {
      const expected = this.expectedPosition();
      if (expected !== null && Math.abs(statusPos - expected) > SEEK_THRESHOLD_MS && canControl) {
        this.internal.applyPlayback(this.activeRoom, pid, { type: 'SEEK', state: buildState() }, true);
        this.lastAppliedStatus = { playing: true, positionMs: statusPos, durationMs: statusDur, speed: statusSpeed, at: now };
        return;
      }
    }
    if (isController && now - this.lastSnapshotAt >= SNAPSHOT_INTERVAL_MS) {
      this.internal.applyPlayback(this.activeRoom, pid, { type: 'SNAPSHOT', state: buildState() }, false);
      this.lastSnapshotAt = now;
      this.lastAppliedStatus = { playing: status.playing === true, positionMs: statusPos, durationMs: statusDur, speed: statusSpeed, at: now };
    }
  }

  pollEvents() {
    if (!this.activeRoom || !this.participant || !this.claims || !this.internal || !this.eventFile) return;
    const ev = readJsonSafe(this.eventFile);
    if (!ev || !ev.event || !ev.nonce) return;
    if (ev.nonce === this.lastEventNonce) return;
    this.lastEventNonce = ev.nonce;
    try {
      if (ev.event === 'episodeSelected') {
        this.onEpisodeSelected(Number(ev.index));
      } else if (ev.event === 'playbackCompleted') {
        const room = this.internal.getStore().roomSafe(this.activeRoom);
        if (!room || room.controllerId !== this.participant.id) return;
        this.internal.applyPlayback(this.activeRoom, this.participant.id, {
          type: 'SNAPSHOT',
          state: { media: room.playback.media, positionMs: Math.max(0, room.playback.durationMs || 0), durationMs: room.playback.durationMs || 0, playing: false, speed: room.playback.speed || 1 },
        }, false);
      }
    } catch (e) { console.warn('[peekpro] 事件处理失败:', e.message); }
  }

  onEpisodeSelected(index) {
    if (index === undefined || index < 0) return;
    const room = this.internal.getStore().roomSafe(this.activeRoom);
    if (!room) return;
    const media = room.playback.media;
    const episodes = Array.isArray(media.episodes) ? media.episodes : [];
    if (index >= episodes.length) return;
    const ep = episodes[index];
    let p = null;
    try { p = this.internal.getStore().participant(this.activeRoom, this.participant.id); } catch (e) { return; }
    if (!p || !p.canControl) return; // 未授权不推送（跟随即可）
    const newMedia = Object.assign({}, media, {
      episodeIndex: index,
      currentIndex: index,
      episodeName: ep.name,
      title: ep.name || media.title || '',
    });
    // 内部站点解析的房间：清空 url，让 applyRoomPlayback 按新选集重新解析；
    // URL 直连多集房间：沿用该集自带的 url
    if (media.siteKey && this.resolver && !(media.url && media.url !== '')) {
      delete newMedia.url;
    } else {
      newMedia.url = ep.url || media.url || '';
    }
    try {
      const res = this.internal.applyPlayback(this.activeRoom, this.participant.id, {
        type: 'CHANGE_EPISODE',
        state: { media: newMedia, positionMs: 0, durationMs: 0, playing: true, speed: 1 },
      }, true);
      if (res && res.ok) {
        const r = this.internal.getStore().roomSafe(this.activeRoom);
        if (r) this.applyRoomPlayback({ type: 'CHANGE_EPISODE', payload: r.playback, room: r }).catch(() => {});
        this.lastAppliedStatus = { playing: true, positionMs: 0, durationMs: 0, speed: 1, at: Date.now() };
      }
    } catch (e) { console.warn('[peekpro] 选集推送失败:', e.message); }
  }
}

module.exports = { PeekProDriver, readJsonSafe, writeJsonAtomic };
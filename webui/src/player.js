'use strict';

const { EventEmitter } = require('events');
const { AppError, clone, sleep } = require('./util');
const { buildMpvArgs, makeSocketPath, MpvSession, MpvError } = require('./mpv');
const { resolveMpvBin } = require('./platform');

const OBSERVED = [
  [1, 'time-pos'],
  [2, 'duration'],
  [3, 'pause'],
  [4, 'volume'],
  [5, 'mute'],
  [6, 'speed'],
  [7, 'fullscreen'],
  [8, 'track-list'],
  [9, 'eof-reached'],
];

function emptyState() {
  return {
    status: 'idle',
    media: null,
    url: '',
    title: '',
    format: '',
    positionMs: 0,
    durationMs: 0,
    paused: true,
    speed: 1,
    volume: 100,
    muted: false,
    fullscreen: false,
    tracks: { audio: [], sub: [], video: [] },
    video: {},
    subs: [],
    extra: {},
    error: '',
    loadedAt: 0,
    hasHeaders: false,
  };
}

function parseTracks(list) {
  const tracks = { audio: [], sub: [], video: [] };
  if (!Array.isArray(list)) return tracks;
  for (const item of list) {
    if (!item || typeof item !== 'object') continue;
    let kind = null;
    if (item.type === 'audio') kind = 'audio';
    else if (item.type === 'sub') kind = 'sub';
    else if (item.type === 'video') kind = 'video';
    if (!kind) continue;
    tracks[kind].push({
      id: item.id,
      title: String(item.title || item['track-title'] || ''),
      lang: String(item.lang || ''),
      codec: String(item.codec || ''),
      selected: !!item.selected,
      external: !!item.external,
      default: !!item.default,
    });
  }
  return tracks;
}

class PlayerManager extends EventEmitter {
  constructor({ settingsStore, appRoot = '' }) {
    super();
    this.settingsStore = settingsStore;
    this.appRoot = appRoot || require('path').resolve(__dirname, '..');
    this.session = null;
    this.socketPath = '';
    this._argsKey = '';
    this._headers = {};
    this._pendingLoad = null;
    this._loadSeq = 0;
    this._changeTimer = null;
    this._lastChangeAt = 0;
    this._refreshing = null;
    this._refreshAgain = false;
    this._destroying = false;
    this._danmakuSmoothFilter = '';
    this.state = emptyState();
  }

  _mpvSettings() {
    return this.settingsStore.get().mpv;
  }

  _argsSignature(mpvSettings) {
    return JSON.stringify(buildMpvArgs(mpvSettings, '<socket>'));
  }

  async _ensureSession() {
    const mpv = this._mpvSettings();
    const signature = this._argsSignature(mpv);
    if (this.session && this._argsKey === signature && !this.session.exited) return this.session;
    if (this.session) await this._destroySession();
    const socketPath = makeSocketPath();
    const args = buildMpvArgs(mpv, socketPath);
    const session = new MpvSession({ bin: resolveMpvBin({ configured: mpv.path, appRoot: this.appRoot }), args, socketPath });
    this.session = session;
    this.socketPath = socketPath;
    this._argsKey = signature;
    this._danmakuSmoothFilter = '';
    session.on('property', (name, data) => {
      if (this.session === session) this._onProperty(name, data);
    });
    session.on('event', (event, message) => {
      if (this.session === session) this._onEvent(event, message);
    });
    session.on('exit', (info) => {
      if (this.session === session) {
        this.session = null;
        this._onSessionExit(info);
      }
    });
    try {
      await session.start();
    } catch (error) {
      if (this.session === session) this.session = null;
      await session.destroy().catch(() => {});
      throw new AppError(error.message || '无法启动 mpv', 500);
    }
    for (const [id, name] of OBSERVED) {
      await session.observe(id, name).catch(() => {});
    }
    return session;
  }

  async _destroySession() {
    const session = this.session;
    this.session = null;
    this._danmakuSmoothFilter = '';
    this._cancelPendingLoad(new MpvError('mpv 已重启'));
    if (!session) return;
    session.removeAllListeners();
    await session.destroy().catch(() => {});
  }

  async applySettingsIfIdle() {
    const signature = this._argsSignature(this._mpvSettings());
    if (this.session && this._argsKey !== signature && !this.isActive()) {
      await this._destroySession();
    }
  }

  isActive() {
    return ['loading', 'playing', 'paused'].includes(this.state.status);
  }

  isPlaying() {
    return this.state.status === 'playing' && !this.state.paused;
  }

  getState() {
    return clone(this.state);
  }

  _cancelPendingLoad(error) {
    const pending = this._pendingLoad;
    this._pendingLoad = null;
    if (pending) {
      clearTimeout(pending.timer);
      pending.reject(error);
    }
  }

  _setStatusFromPause() {
    if (this.state.status !== 'playing' && this.state.status !== 'paused') return;
    this.state.status = this.state.paused ? 'paused' : 'playing';
  }

  _emitChanged(immediate = false) {
    if (immediate) {
      if (this._changeTimer) {
        clearTimeout(this._changeTimer);
        this._changeTimer = null;
      }
      this._lastChangeAt = Date.now();
      this.emit('change', this.getState());
      return;
    }
    if (this._changeTimer) return;
    const elapsed = Date.now() - this._lastChangeAt;
    const delay = Math.max(0, 180 - elapsed);
    this._changeTimer = setTimeout(() => {
      this._changeTimer = null;
      this._lastChangeAt = Date.now();
      this.emit('change', this.getState());
    }, delay);
    if (this._changeTimer.unref) this._changeTimer.unref();
  }

  _onProperty(name, data) {
    const state = this.state;
    switch (name) {
      case 'time-pos':
        if (typeof data === 'number' && Number.isFinite(data)) {
          state.positionMs = Math.max(0, Math.round(data * 1000));
          this._emitChanged(false);
        }
        break;
      case 'duration':
        if (typeof data === 'number' && Number.isFinite(data) && data > 0) {
          state.durationMs = Math.round(data * 1000);
          this._emitChanged(false);
        }
        break;
      case 'pause':
        if (typeof data === 'boolean') {
          state.paused = data;
          this._setStatusFromPause();
          this._emitChanged(true);
        }
        break;
      case 'volume':
        if (typeof data === 'number' && Number.isFinite(data)) {
          state.volume = Math.round(data * 10) / 10;
          this._emitChanged(false);
        }
        break;
      case 'mute':
        if (typeof data === 'boolean') {
          state.muted = data;
          this._emitChanged(true);
        }
        break;
      case 'speed':
        if (typeof data === 'number' && Number.isFinite(data)) {
          state.speed = data;
          this._emitChanged(false);
        }
        break;
      case 'fullscreen':
        if (typeof data === 'boolean') {
          state.fullscreen = data;
          this._emitChanged(true);
        }
        break;
      case 'track-list':
        state.tracks = parseTracks(data);
        this._scheduleRefresh();
        this._emitChanged(true);
        break;
      default:
        break;
    }
  }

  _onEvent(event, message) {
    if (event === 'file-loaded') {
      if (this.state.status === 'loading' && this._pendingLoad) {
        this._completeLoad(this._pendingLoad).catch(() => {});
      }
      return;
    }
    if (event === 'end-file') {
      const reason = message && message.reason ? String(message.reason) : '';
      const errorText = message && message.error ? String(message.error) : '';
      // 'stop' / 'quit' / 'redirect' can be stale notifications from a previous playlist entry
      // (e.g. stop() followed immediately by a new loadfile) and must not abort a pending load.
      if (reason === 'stop' || reason === 'quit' || reason === 'redirect') return;
      if (this._pendingLoad && this.state.status === 'loading') {
        const pending = this._pendingLoad;
        this._pendingLoad = null;
        clearTimeout(pending.timer);
        const messageText = errorText ? `播放失败：${errorText}` : '播放失败：无法打开视频';
        this.state.status = 'error';
        this.state.error = messageText;
        pending.reject(new AppError(messageText, 502));
        this._emitChanged(true);
        this.emit('error', new AppError(messageText, 502));
        return;
      }
      if (reason === 'eof') {
        if (this.state.status === 'playing' || this.state.status === 'paused') {
          this.state.status = 'ended';
          this.state.paused = true;
          if (this.state.durationMs > 0) this.state.positionMs = this.state.durationMs;
          this._emitChanged(true);
          this.emit('ended', this.getState());
        }
      } else if (reason === 'error') {
        if (this.state.status !== 'idle') {
          const messageText = errorText ? `播放失败：${errorText}` : '播放失败：无法继续播放';
          this.state.status = 'error';
          this.state.error = messageText;
          this._emitChanged(true);
          this.emit('error', new AppError(messageText, 502));
        }
      }
      return;
    }
    if (event === 'video-reconfig' || event === 'playback-restart') {
      this._scheduleRefresh();
    }
  }

  _onSessionExit(info) {
    const wasActive = this.isActive() || this.state.status === 'loading';
    this._cancelPendingLoad(new MpvError('mpv 已退出'));
    if (wasActive) {
      this.state.status = 'error';
      this.state.error = 'mpv 进程已退出';
      this._emitChanged(true);
      this.emit('error', new AppError('mpv 进程已退出', 500));
    }
  }

  _scheduleRefresh() {
    if (this._refreshing) {
      this._refreshAgain = true;
      return;
    }
    this._refreshing = this._refreshInfo()
      .catch(() => {})
      .finally(() => {
        this._refreshing = null;
        if (this._refreshAgain) {
          this._refreshAgain = false;
          this._scheduleRefresh();
        }
      });
  }

  async _refreshInfo() {
    const session = this.session;
    if (!session) return;
    const get = (name, fallback) => session.getProperty(name).catch(() => fallback);
    const [duration, timePos, pause, volume, mute, speed, fullscreen, trackList, videoParams, hwdecCurrent, videoFormat, videoCodec, videoFps, fileFormat] = await Promise.all([
      get('duration', undefined),
      get('time-pos', undefined),
      get('pause', undefined),
      get('volume', undefined),
      get('mute', undefined),
      get('speed', undefined),
      get('fullscreen', undefined),
      get('track-list', undefined),
      get('video-params', null),
      get('hwdec-current', ''),
      get('video-format', ''),
      get('video-codec', ''),
      get('container-fps', undefined),
      get('file-format', ''),
    ]);
    if (this.session !== session) return;
    const state = this.state;
    if (typeof duration === 'number' && Number.isFinite(duration)) state.durationMs = Math.round(duration * 1000);
    if (typeof timePos === 'number' && Number.isFinite(timePos)) state.positionMs = Math.max(0, Math.round(timePos * 1000));
    if (typeof pause === 'boolean') {
      state.paused = pause;
      this._setStatusFromPause();
    }
    if (typeof volume === 'number' && Number.isFinite(volume)) state.volume = Math.round(volume * 10) / 10;
    if (typeof mute === 'boolean') state.muted = mute;
    if (typeof speed === 'number' && Number.isFinite(speed)) state.speed = speed;
    if (typeof fullscreen === 'boolean') state.fullscreen = fullscreen;
    if (trackList !== undefined) state.tracks = parseTracks(trackList);
    const video = {};
    if (videoParams && typeof videoParams === 'object') {
      video.width = Number(videoParams.w || videoParams.dw || 0) || 0;
      video.height = Number(videoParams.h || videoParams.dh || 0) || 0;
      video.pixelFormat = String(videoParams.pixelformat || '');
      video.colormatrix = String(videoParams.colormatrix || '');
      video.primaries = String(videoParams.primaries || '');
      video.gamma = String(videoParams.gamma || '');
      video.colorlevels = String(videoParams.colorlevels || '');
      video.sigPeak = Number(videoParams['sig-peak'] || 0) || 0;
      video.light = String(videoParams.light || '');
      video.hdr = !!(videoParams.primaries && String(videoParams.primaries).toLowerCase().includes('bt.2020')) || video.sigPeak > 1;
      video.aspect = Number(videoParams.aspect || 0) || 0;
    }
    video.hwdec = String(hwdecCurrent || '');
    video.codec = String(videoFormat || '') || String(videoCodec || '').split(' ')[0];
    video.codecName = String(videoCodec || '');
    if (typeof videoFps === 'number' && Number.isFinite(videoFps)) video.fps = Math.round(videoFps * 1000) / 1000;
    state.video = video;
    if (typeof fileFormat === 'string' && fileFormat && !state.format) state.format = fileFormat;
    this._emitChanged(true);
  }

  async refreshNow() {
    await this._refreshInfo().catch(() => {});
    return this.getState();
  }

  async _applyPlaybackProperties(headers, title) {
    const session = this.session;
    const normalized = {};
    for (const [key, value] of Object.entries(headers || {})) {
      if (value === undefined || value === null) continue;
      normalized[String(key)] = String(value);
    }
    this._headers = normalized;
    let userAgent = '';
    const headerFields = [];
    for (const [key, value] of Object.entries(normalized)) {
      if (key.toLowerCase() === 'user-agent') userAgent = value;
      else headerFields.push(`${key}: ${value}`);
    }
    try {
      await session.setProperty('http-header-fields', headerFields);
    } catch (e) { /* ignore */ }
    try {
      await session.setProperty('user-agent', userAgent || 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36');
    } catch (e) { /* ignore */ }
    try {
      await session.setProperty('force-media-title', title || '');
    } catch (e) { /* ignore */ }
  }

  async play(options) {
    const {
      media = null, url, title = '', headers = {}, format = '', subs = [], extra = {},
      startMs = 0, playing = true, speed = 1,
    } = options || {};
    if (!url) throw new AppError('播放地址为空');
    const session = await this._ensureSession();
    this._cancelPendingLoad(new MpvError('被新的播放请求替换'));
    const seq = ++this._loadSeq;
    this.state = Object.assign(emptyState(), {
      status: 'loading',
      media: media ? clone(media) : null,
      url,
      title,
      format: format || '',
      subs: Array.isArray(subs) ? subs : [],
      extra: extra && typeof extra === 'object' ? extra : {},
      paused: !playing,
      hasHeaders: Object.keys(headers || {}).length > 0,
      loadedAt: 0,
    });
    this._emitChanged(true);
    const waiter = { seq, startMs: Math.max(0, Number(startMs) || 0), playing: playing !== false, speed: Number(speed) || 1 };
    waiter.promise = new Promise((resolve, reject) => {
      waiter.resolve = resolve;
      waiter.reject = reject;
      waiter.timer = setTimeout(() => {
        if (this._pendingLoad === waiter) {
          this._pendingLoad = null;
          const error = new AppError('打开视频超时', 504);
          this.state.status = 'error';
          this.state.error = error.message;
          this._emitChanged(true);
          reject(error);
        }
      }, 25000);
      if (waiter.timer.unref) waiter.timer.unref();
    });
    // Avoid unhandled rejections when callers stop playback early.
    waiter.promise.catch(() => {});
    this._pendingLoad = waiter;
    try {
      await this._applyPlaybackProperties(headers, title);
      await session.command('loadfile', url, 'replace');
    } catch (error) {
      if (this._pendingLoad === waiter) {
        this._pendingLoad = null;
        clearTimeout(waiter.timer);
      }
      this.state.status = 'error';
      this.state.error = error.message || '无法打开视频';
      this._emitChanged(true);
      throw error;
    }
    return waiter.promise;
  }

  async _completeLoad(waiter) {
    const session = this.session;
    if (!session || this._pendingLoad !== waiter || this.state.status !== 'loading') return;
    try {
      if (waiter.startMs > 0) {
        await session.command('seek', waiter.startMs / 1000, 'absolute+exact').catch(() => {});
      }
      if (waiter.speed && waiter.speed !== 1) {
        await session.setProperty('speed', waiter.speed).catch(() => {});
      }
      await session.setProperty('pause', !waiter.playing).catch(() => {});
      if (this._pendingLoad !== waiter || this.session !== session) return;
      await this._refreshInfo().catch(() => {});
      // Some decoders expose video-params a few frames after file-loaded; wait briefly for 10bit diagnostics.
      for (let attempt = 0; attempt < 10; attempt++) {
        if (this._pendingLoad !== waiter || this.session !== session) return;
        const hasVideoTrack = (this.state.tracks.video || []).length > 0;
        if (!hasVideoTrack || (this.state.video && this.state.video.pixelFormat)) break;
        await sleep(80);
        await this._refreshInfo().catch(() => {});
      }
      if (this._pendingLoad !== waiter || this.session !== session) return;
      this._pendingLoad = null;
      clearTimeout(waiter.timer);
      this.state.status = waiter.playing ? 'playing' : 'paused';
      this.state.paused = !waiter.playing;
      this.state.loadedAt = Date.now();
      this.state.error = '';
      this._emitChanged(true);
      waiter.resolve(this.getState());
    } catch (error) {
      if (this._pendingLoad === waiter) {
        this._pendingLoad = null;
        clearTimeout(waiter.timer);
      }
      this.state.status = 'error';
      this.state.error = error.message || '播放失败';
      this._emitChanged(true);
      waiter.reject(error);
    }
  }

  _requireSession() {
    if (!this.session) throw new AppError('播放器未启动', 409);
    return this.session;
  }

  async pause() {
    if (!this.isActive()) return this.getState();
    const session = this._requireSession();
    await session.setProperty('pause', true);
    this.state.paused = true;
    this._setStatusFromPause();
    this._emitChanged(true);
    return this.getState();
  }

  async resume() {
    if (!this.isActive()) return this.getState();
    const session = this._requireSession();
    await session.setProperty('pause', false);
    this.state.paused = false;
    this._setStatusFromPause();
    this._emitChanged(true);
    return this.getState();
  }

  async toggle() {
    if (this.state.paused) return this.resume();
    return this.pause();
  }

  async seek(positionMs) {
    if (!this.session || !this.isActive()) return this.getState();
    let target = Math.max(0, Number(positionMs) || 0);
    if (this.state.durationMs > 0) target = Math.min(target, this.state.durationMs);
    await this.session.command('seek', target / 1000, 'absolute+exact');
    this.state.positionMs = Math.round(target);
    this._emitChanged(true);
    return this.getState();
  }

  async seekBy(deltaMs) {
    return this.seek(this.state.positionMs + (Number(deltaMs) || 0));
  }

  async setVolume(volume) {
    const session = this._requireSession();
    const value = Math.min(200, Math.max(0, Number(volume) || 0));
    await session.setProperty('volume', value);
    this.state.volume = value;
    this._emitChanged(true);
    return this.getState();
  }

  async setMute(muted) {
    const session = this._requireSession();
    await session.setProperty('mute', !!muted);
    this.state.muted = !!muted;
    this._emitChanged(true);
    return this.getState();
  }

  async setSpeed(speed) {
    const session = this._requireSession();
    const value = Math.min(4, Math.max(0.25, Number(speed) || 1));
    await session.setProperty('speed', value);
    this.state.speed = value;
    this._emitChanged(true);
    return this.getState();
  }

  async setFullscreen(fullscreen) {
    const session = this._requireSession();
    await session.setProperty('fullscreen', !!fullscreen);
    this.state.fullscreen = !!fullscreen;
    this._emitChanged(true);
    return this.getState();
  }

  async selectTrack(kind, value) {
    const session = this._requireSession();
    const property = { audio: 'aid', sub: 'sid', video: 'vid' }[kind];
    if (!property) throw new AppError('不支持的轨道类型');
    let target = value;
    if (target === undefined || target === null || target === '') target = 'no';
    else if (typeof target === 'string' && /^\d+$/.test(target)) target = Number(target);
    await session.setProperty(property, target);
    await sleep(80);
    await this._refreshInfo().catch(() => {});
    return this.getState();
  }

  /**
   * mpv 只在每个视频帧上渲染一次字幕，24/25fps 视频上的滚动弹幕会以视频帧率跳动。
   * 弹幕加载时通过 lavfi fps 滤镜做帧复制（不插帧、不改变画面内容），让输出帧率提升到
   * 显示刷新率（最高 60fps），libass 每帧都会重新定位弹幕，从而让滚动弹幕保持流畅。
   */
  async _danmakuSmoothTargetFps(session) {
    let fps = 60;
    try {
      const display = await session.getProperty('display-fps');
      if (typeof display === 'number' && Number.isFinite(display) && display >= 48 && display <= 75) {
        fps = Math.round(display);
      }
    } catch (e) { /* use default 60 */ }
    return Math.max(30, Math.min(60, fps));
  }

  async setDanmakuSmooth(enabled) {
    const session = this.session;
    if (!session || session.exited) {
      this._danmakuSmoothFilter = '';
      return false;
    }
    if (!enabled) {
      if (!this._danmakuSmoothFilter) return false;
      this._danmakuSmoothFilter = '';
      try { await session.command('vf', 'remove', '@picktv-danmaku'); } catch (e) { /* filter already gone */ }
      return false;
    }
    if (this._danmakuSmoothFilter) return true;
    const fps = await this._danmakuSmoothTargetFps(session);
    const spec = `@picktv-danmaku:lavfi=graph="fps=${fps}"`;
    try {
      // Drop a stale copy first in case the filter chain survived a reload.
      try { await session.command('vf', 'remove', '@picktv-danmaku'); } catch (e) { /* not present */ }
      await session.command('vf', 'add', spec);
      this._danmakuSmoothFilter = spec;
      await sleep(60);
      await this._refreshInfo().catch(() => {});
    } catch (e) {
      this._danmakuSmoothFilter = '';
      return false;
    }
    return true;
  }

  async addSub(file, { select = true, title = '字幕' } = {}) {
    const session = this._requireSession();
    const beforeIds = new Set((this.state.tracks.sub || []).map((track) => track.id));
    await session.command('sub-add', file, select ? 'select' : 'auto', title);
    // Some mpv builds return null from sub-add; resolve the new track id from track-list instead.
    // Poll briefly: track-list updates can lag behind the sub-add response during video reconfig.
    let track = null;
    for (let attempt = 0; attempt < 12; attempt++) {
      await sleep(attempt === 0 ? 100 : 60);
      const list = await session.getProperty('track-list').catch(() => null);
      const subs = Array.isArray(list) ? parseTracks(list).sub : (this.state.tracks.sub || []);
      track = subs.find((item) => item.external && item.title === title && (select ? item.selected : true));
      if (!track) track = subs.find((item) => item.external && !beforeIds.has(item.id));
      if (!track) track = [...subs].reverse().find((item) => item.external);
      if (track) break;
    }
    await this._refreshInfo().catch(() => {});
    return track ? track.id : null;
  }

  async removeSub(id) {
    const session = this._requireSession();
    await session.command('sub-remove', id);
    await sleep(60);
    await this._refreshInfo().catch(() => {});
  }

  async stop() {
    const session = this.session;
    this._cancelPendingLoad(new MpvError('播放已停止'));
    if (session && !session.exited) {
      if (this._danmakuSmoothFilter) {
        this._danmakuSmoothFilter = '';
        await session.command('vf', 'remove', '@picktv-danmaku').catch(() => {});
      }
      await session.command('stop').catch(() => {});
    }
    this.state = Object.assign(emptyState(), {
      volume: this.state.volume,
      muted: this.state.muted,
      speed: 1,
      fullscreen: this.state.fullscreen,
    });
    this._emitChanged(true);
    return this.getState();
  }

  /** Stop local playback without emitting an end notification (used for remote party idle). */
  async stopQuiet() {
    return this.stop();
  }

  async quit() {
    this._destroying = true;
    await this._destroySession();
    this.state = emptyState();
    this._emitChanged(true);
  }
}

module.exports = { PlayerManager, parseTracks, emptyState };

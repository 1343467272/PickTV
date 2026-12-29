'use strict';

/**
 * Headless 播放管理器（Docker / 远程模式）：
 * 不启动本机 mpv，视频由客户端浏览器本地解码播放。
 * 后端只负责解析出播放地址，并通过 StreamProxy 生成签名同源流地址；
 * 播放进度/分辨率等由前端通过 /api/player/report 上报，服务端维护统一的
 * player 状态供播放条、历史、一起看和 SSE 使用。
 *
 * 与 PlayerManager 保持相同的外部接口，App/party/danmaku 无需感知差异。
 * 控制命令（暂停/跳转/倍速/音量）会以递增 seq 的 command 写入状态，
 * 浏览器端据此让本地 <video> 与“一起看”等远端控制保持同步。
 */

const { EventEmitter } = require('events');
const { AppError, clone, truncate } = require('./util');
const { classifyMedia } = require('./stream-proxy');

const VIDEO_FIELDS = {
  width: 'number', height: 'number', fps: 'number',
  codec: 'string', pixelFormat: 'string', hwdec: 'string',
  primaries: 'string', colormatrix: 'string', gamma: 'string',
  hdr: 'boolean', droppedFrames: 'number',
};

function emptyState() {
  return {
    status: 'idle',
    media: null,
    url: '', // 浏览器实际加载的地址（一般为 /api/stream/... 签名代理地址）
    originUrl: '', // 源解析出的原始地址
    proxied: false,
    streamType: '',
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
    headless: true,
    revision: 0,
    command: null,
    reportSeq: 0,
    playToken: '',
    // 服务端按需转码信息（浏览器播放使用的虚拟 HLS 列表；null 表示直接播放原始流）
    // { url, state: 'probing'|'ready', mode: 'vaapi'|'cpu', segmentSec, prefetch, ... }
    transcode: null,
    // 外置播放器交接状态：交给手机上的 mpv-android / Outplayer 播放期间为非空
    // { active: true, target, label, since, startPositionMs }
    external: null,
  };
}

function sanitizeVideoPatch(value) {
  if (!value || typeof value !== 'object') return null;
  const out = {};
  for (const [key, kind] of Object.entries(VIDEO_FIELDS)) {
    if (!Object.prototype.hasOwnProperty.call(value, key)) continue;
    if (kind === 'number') {
      const num = Number(value[key]);
      if (Number.isFinite(num) && num >= 0) out[key] = Math.round(num * 1000) / 1000;
    } else if (kind === 'boolean') {
      out[key] = !!value[key];
    } else {
      out[key] = truncate(String(value[key] == null ? '' : value[key]), 80);
    }
  }
  return Object.keys(out).length ? out : null;
}

class HeadlessPlayerManager extends EventEmitter {
  constructor({ settingsStore, streamProxy = null, transcode = null } = {}) {
    super();
    this.settingsStore = settingsStore;
    this.streamProxy = streamProxy;
    this.transcode = transcode;
    this.session = null;
    this._sourceUrl = '';
    this._sourceHeaders = {};
    this._sourceFormat = '';
    this.headless = true;
    this.state = emptyState();
    this._tokenSeq = 0;
    this._activeToken = '';
    this._changeTimer = null;
    this._clockAt = 0;
    // 最近一次外置播放结束记录：允许 x-success 回调晚于页面可见时补正返回进度
    this._lastExternal = null;
  }

  isActive() {
    return ['loading', 'playing', 'paused'].includes(this.state.status);
  }

  isPlaying() {
    return this.state.status === 'playing' && !this.state.paused;
  }

  /** 按墙钟时间外推播放位置：浏览器端约每秒上报一次，一起看漂移校正与进度条需要更细的粒度。 */
  _currentPositionMs() {
    let pos = Number(this.state.positionMs) || 0;
    if (this.state.status === 'playing' && !this.state.paused && this._clockAt) {
      // 浏览器约每秒上报一次，所以普通播放最多外推 5 秒；外置 App 播放期间没有上报，
      // 必须从交接时刻起按真实墙钟持续推进，否则进度/历史会卡在交接后 5 秒。
      const raw = Math.max(0, Date.now() - this._clockAt);
      const elapsed = this.state.external && this.state.external.active ? raw : Math.min(5000, raw);
      pos += elapsed * (Number(this.state.speed) || 1);
      if (this.state.durationMs > 0) pos = Math.min(pos, this.state.durationMs);
    }
    return Math.max(0, Math.round(pos));
  }

  getState() {
    const state = clone(this.state);
    state.positionMs = this._currentPositionMs();
    return state;
  }

  _emitChanged(immediate = false) {
    // 上报驱动的位置更新会高频到来，非强制更新统一走 180ms 合并（与 PlayerManager 一致）。
    if (immediate) {
      this.emit('change', this.getState());
      return;
    }
    if (this._changeTimer) return;
    this._changeTimer = setTimeout(() => {
      this._changeTimer = null;
      this.emit('change', this.getState());
    }, 180);
    if (this._changeTimer.unref) this._changeTimer.unref();
  }

  makePlayToken() {
    this._tokenSeq += 1;
    return `h${Date.now().toString(36)}-${this._tokenSeq}`;
  }

  _closeActiveSession() {
    if (this._activeToken) {
      if (this.streamProxy) {
        try { this.streamProxy.closeSession(this._activeToken); } catch (e) { /* ignore */ }
      }
      if (this.transcode) {
        try { this.transcode.closeByPlayToken(this._activeToken); } catch (e) { /* ignore */ }
      }
    }
    this._activeToken = '';
  }

  _transcodeAllowed(media, options = {}) {
    if (!this.transcode || !this.transcode.available) return false;
    if (media && media.kind === 'live') return false;
    if (options.transcode === false) return false;
    try {
      const settings = this.settingsStore && this.settingsStore.get();
      if (settings && settings.playback && settings.playback.serverTranscode === false) return false;
    } catch (e) { /* 读取设置失败时按默认开启处理 */ }
    return true;
  }

  /** 转码列表探测完成后回填原片总时长：进度条与历史始终使用原始时间轴。 */
  _onTranscodeMeta(playToken, durationMs, info = {}) {
    if (!this.state.playToken || playToken !== this.state.playToken) return;
    if (!this.isActive()) return;
    const duration = Number(durationMs);
    if (Number.isFinite(duration) && duration > 0) {
      const rounded = Math.round(duration);
      if (rounded > 0) this.state.durationMs = Math.max(this.state.durationMs || 0, rounded);
      if (this.streamProxy) {
        try { this.streamProxy.setDuration(playToken, rounded); } catch (e) { /* ignore */ }
      }
    }
    if (this.state.transcode && typeof this.state.transcode === 'object') {
      this.state.transcode = Object.assign({}, this.state.transcode, {
        state: 'ready',
        mode: info.mode || this.state.transcode.mode || '',
        durationMs: Number.isFinite(duration) && duration > 0 ? Math.round(duration) : 0,
        width: info.width || 0,
        height: info.height || 0,
        sourceWidth: info.sourceWidth || 0,
        sourceHeight: info.sourceHeight || 0,
        hasAudio: info.hasAudio !== false,
        codec: info.codec || '',
        segmentCount: info.segmentCount || 0,
      });
    }
    this._emitChanged(true);
  }

  _nextRevision() {
    this.state.revision = (this.state.revision || 0) + 1;
    return this.state.revision;
  }

  _setCommand(type, extra = {}) {
    const seq = this._nextRevision();
    this.state.command = Object.assign({ seq, type }, extra);
    return seq;
  }

  _applyPlay(options) {
    this._lastExternal = null;
    const {
      media = null, url, title = '', headers = {}, format = '', subs = [], extra = {},
      startMs = 0, durationMs = 0, playing = true, speed = 1,
    } = options || {};
    if (!url) throw new AppError('播放地址为空');
    const token = this.makePlayToken();
    let opened = null;
    if (this.streamProxy) {
      opened = this.streamProxy.openSession(token, { url, headers });
    }
    if (this._activeToken) this._closeActiveSession();
    this._activeToken = opened ? token : '';
    this._sourceUrl = url;
    this._sourceHeaders = clone(headers || {});
    this._sourceFormat = format || '';
    const streamType = opened ? opened.type : classifyMedia(url, format);
    const proxied = !!opened;
    this.state = Object.assign(emptyState(), {
      status: 'playing',
      media: media ? clone(media) : null,
      url: opened ? opened.url : url,
      originUrl: url,
      proxied,
      streamType,
      title,
      format: format || '',
      subs: Array.isArray(subs) ? subs : [],
      extra: extra && typeof extra === 'object' ? extra : {},
      positionMs: Math.max(0, Number(startMs) || 0),
      durationMs: Math.max(0, Number(durationMs) || 0),
      paused: playing === false,
      speed: Number(speed) > 0 ? Number(speed) : 1,
      hasHeaders: Object.keys(headers || {}).length > 0,
      loadedAt: Date.now(),
      revision: (this.state.revision || 0) + 1,
      command: null,
      reportSeq: 0,
      playToken: token,
    });
    // 服务端按需转码会话：只是登记，不触发探测/转码；浏览器实际请求虚拟播放列表时才按需启动。
    if (opened && opened.target && this._transcodeAllowed(media, options)) {
      try {
        const descriptor = this.transcode.open(token, {
          url: opened.target,
          headers: opened.headers || headers || {},
          format,
          startPositionMs: this.state.positionMs,
          durationMs: this.state.durationMs,
          onMeta: (ms, info) => this._onTranscodeMeta(token, ms, info),
        });
        if (descriptor) {
          this.state.transcode = {
            url: descriptor.url,
            state: descriptor.state || 'probing',
            mode: descriptor.mode || '',
            segmentSec: descriptor.segmentSec || 0,
            prefetch: descriptor.prefetch || 0,
          };
        }
      } catch (error) {
        this.state.transcode = null;
      }
    }
    this._clockAt = Date.now();
  }

  /** 解析完成后的播放请求：不真正加载，记录状态并把签名流地址交给前端。 */
  async play(options) {
    this._applyPlay(options);
    this._emitChanged(true);
    return this.getState();
  }

  /**
   * 切到外置播放器（手机上的 mpv-android / Outplayer）：
   * 浏览器端随后停止本地解码，播放进度改由服务端的时钟外推继续推进（历史记录也随之更新）。
   */
  beginExternal({ target = '', label = '', positionMs } = {}) {
    if (!this.isActive() || !this.state.playToken) {
      throw new AppError('请先开始播放，再使用外置 mpv 播放', 409);
    }
    let startPositionMs = this._currentPositionMs();
    const requested = Number(positionMs);
    if (positionMs !== undefined && positionMs !== null && Number.isFinite(requested) && requested >= 0) {
      startPositionMs = Math.round(requested);
      if (this.state.durationMs > 0) startPositionMs = Math.min(startPositionMs, this.state.durationMs);
    }
    startPositionMs = Math.max(0, startPositionMs);
    this.state.positionMs = startPositionMs;
    this.state.status = 'playing';
    this.state.paused = false;
    this._clockAt = Date.now();
    this._lastExternal = null;
    this.state.external = {
      active: true,
      target: String(target || ''),
      label: String(label || ''),
      since: Date.now(),
      startPositionMs,
    };
    this._emitChanged(true);
    return this.getState();
  }

  /**
   * 结束外置播放：停在外置 App 返回时的进度并回到暂停态，之后可在网页里继续播放。
   * patch.positionMs / durationMs 可选（例如 Outplayer 通过 x-success 回传的播放信息）。
   */
  endExternal(patch = {}) {
    const ext = this.state.external;
    if (!ext || !ext.active) return this.getState();
    let positionMs = this._currentPositionMs();
    const givenPosition = patch && patch.positionMs !== undefined ? Number(patch.positionMs) : NaN;
    if (Number.isFinite(givenPosition) && givenPosition >= 0) positionMs = Math.round(givenPosition);
    const givenDuration = patch && patch.durationMs !== undefined ? Number(patch.durationMs) : NaN;
    if (Number.isFinite(givenDuration) && givenDuration > 0) this.state.durationMs = Math.round(givenDuration);
    if (this.state.durationMs > 0) positionMs = Math.min(positionMs, this.state.durationMs);
    this.state.positionMs = Math.max(0, Math.round(positionMs));
    this.state.external = null;
    this.state.status = 'paused';
    this.state.paused = true;
    this._clockAt = Date.now();
    this._lastExternal = { playToken: this.state.playToken, endedAt: Date.now() };
    this._setCommand('pause');
    this._emitChanged(true);
    return this.getState();
  }

  /**
   * 外置播放结束后补正进度：x-success 回址可能晚于 visibilitychange 触发的结束，
   * 在短时间内（60s）且未重新开始播放时，用外置 App 回传的 position/duration 修正暂停进度。
   */
  applyExternalReturnPosition(patch = {}) {
    const last = this._lastExternal;
    if (!last || last.playToken !== this.state.playToken) return false;
    if (this.state.status !== 'paused') return false;
    if (Date.now() - last.endedAt > 60000) return false;
    const givenPosition = patch && patch.positionMs !== undefined ? Number(patch.positionMs) : NaN;
    if (!Number.isFinite(givenPosition) || givenPosition < 0) return false;
    const givenDuration = patch && patch.durationMs !== undefined ? Number(patch.durationMs) : NaN;
    if (Number.isFinite(givenDuration) && givenDuration > 0) this.state.durationMs = Math.round(givenDuration);
    let positionMs = Math.round(givenPosition);
    if (this.state.durationMs > 0) positionMs = Math.min(positionMs, this.state.durationMs);
    this.state.positionMs = Math.max(0, positionMs);
    this._clockAt = Date.now();
    this._lastExternal = null;
    this._setCommand('seek', { positionMs: this.state.positionMs });
    this._emitChanged(true);
    return true;
  }

  /** 前端播放状态上报（/api/player/report）。 */
  report(patch = {}) {
    if (!this.isActive()) return this.getState();
    // 已交给外置播放器：忽略浏览器端残留/迟到的上报，位置由服务端按时钟外推。
    if (this.state.external && this.state.external.active) return this.getState();
    if (patch.playToken !== undefined && String(patch.playToken) !== this.state.playToken) {
      return this.getState();
    }
    const state = this.state;
    const nextSeq = Number(patch.reportSeq);
    if (Number.isFinite(nextSeq) && nextSeq < state.reportSeq) return this.getState();
    if (Number.isFinite(nextSeq)) state.reportSeq = nextSeq;
    const prevStatus = state.status;
    if (typeof patch.positionMs === 'number' && Number.isFinite(patch.positionMs)) {
      state.positionMs = Math.max(0, Math.round(patch.positionMs));
    }
    if (typeof patch.durationMs === 'number' && Number.isFinite(patch.durationMs) && patch.durationMs > 0) {
      state.durationMs = Math.round(patch.durationMs);
    }
    if (typeof patch.speed === 'number' && Number.isFinite(patch.speed) && patch.speed > 0) {
      state.speed = Math.min(4, Math.max(0.25, patch.speed));
    }
    if (typeof patch.paused === 'boolean') {
      state.paused = patch.paused;
      if (['playing', 'paused', 'loading'].includes(state.status)) {
        state.status = patch.paused ? 'paused' : 'playing';
      }
    }
    const video = sanitizeVideoPatch(patch.video);
    if (video) state.video = Object.assign({}, state.video, video);
    if (typeof patch.error === 'string' && patch.error) state.error = truncate(patch.error, 300);
    if (typeof patch.status === 'string') {
      if (patch.status === 'ended') {
        state.status = 'ended';
        state.paused = true;
        if (state.durationMs > 0) state.positionMs = state.durationMs;
      } else if (patch.status === 'error') {
        state.status = 'error';
        state.error = truncate(String(patch.error || '浏览器播放失败'), 300);
      } else if (['playing', 'paused', 'loading'].includes(patch.status)) {
        state.status = patch.status;
        if (patch.status === 'playing') state.paused = false;
        if (patch.status === 'paused') state.paused = true;
      }
    }
    this._clockAt = Date.now();
    this._emitChanged(true);
    if (prevStatus !== 'ended' && state.status === 'ended') {
      this.emit('ended', this.getState());
    }
    if (prevStatus !== 'error' && state.status === 'error') {
      this.emit('error', new AppError(state.error || '播放失败', 502));
    }
    return this.getState();
  }

  async refreshNow() {
    return this.getState();
  }

  async applySettingsIfIdle() { /* headless 无 mpv 设置 */ }

  // ------- 控制命令：可来自本机前端按钮，也可来自一起看远端同步 -------

  async pause() {
    if (!this.isActive()) return this.getState();
    this.state.positionMs = this._currentPositionMs();
    this._clockAt = Date.now();
    this.state.paused = true;
    this.state.status = 'paused';
    this._setCommand('pause');
    this._emitChanged(true);
    return this.getState();
  }

  async resume() {
    if (!this.isActive()) return this.getState();
    this.state.positionMs = this._currentPositionMs();
    this._clockAt = Date.now();
    this.state.paused = false;
    this.state.status = 'playing';
    this._setCommand('resume');
    this._emitChanged(true);
    return this.getState();
  }

  async toggle() {
    return this.state.paused ? this.resume() : this.pause();
  }

  async seek(positionMs) {
    if (!this.isActive()) return this.getState();
    let target = Math.max(0, Number(positionMs) || 0);
    if (this.state.durationMs > 0) target = Math.min(target, this.state.durationMs);
    this.state.positionMs = Math.round(target);
    this._clockAt = Date.now();
    this._setCommand('seek', { positionMs: this.state.positionMs });
    this._emitChanged(true);
    return this.getState();
  }

  async seekBy(deltaMs) {
    return this.seek(this.state.positionMs + (Number(deltaMs) || 0));
  }

  async setVolume(volume) {
    this.state.volume = Math.min(200, Math.max(0, Number(volume) || 0));
    this._setCommand('volume', { volume: this.state.volume });
    this._emitChanged(true);
    return this.getState();
  }

  async setMute(muted) {
    this.state.muted = !!muted;
    this._setCommand('mute', { muted: this.state.muted });
    this._emitChanged(true);
    return this.getState();
  }

  async setSpeed(speed) {
    this.state.positionMs = this._currentPositionMs();
    this._clockAt = Date.now();
    this.state.speed = Math.min(4, Math.max(0.25, Number(speed) || 1));
    this._setCommand('speed', { speed: this.state.speed });
    this._emitChanged(true);
    return this.getState();
  }

  async setFullscreen(fullscreen) {
    this.state.fullscreen = !!fullscreen;
    this._setCommand('fullscreen', { fullscreen: this.state.fullscreen });
    this._emitChanged(true);
    return this.getState();
  }

  async selectTrack() {
    return this.getState();
  }

  async setDanmakuSmooth() {
    return false; // 弹幕由前端 Canvas 渲染，无需帧率滤镜
  }

  async addSub() {
    return null;
  }

  async removeSub() { /* no-op */ }

  async stop() {
    this._closeActiveSession();
    this._clockAt = 0;
    this._lastExternal = null;
    this.state = Object.assign(emptyState(), {
      volume: this.state.volume,
      muted: this.state.muted,
      fullscreen: false,
      revision: (this.state.revision || 0) + 1,
    });
    this._emitChanged(true);
    return this.getState();
  }

  async stopQuiet() {
    return this.stop();
  }

  async quit() {
    this._closeActiveSession();
    this._clockAt = 0;
    this._lastExternal = null;
    this.state = emptyState();
    this._emitChanged(true);
  }
}

module.exports = { HeadlessPlayerManager };

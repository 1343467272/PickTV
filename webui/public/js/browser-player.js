// 浏览器本地解码播放器（Docker / 远程模式）
// 视频流经服务端 /api/stream 签名代理转发，解码、画面、弹幕叠加都在浏览器本地完成。

import { get, post } from './api.js';

const HLS_SRC = '/vendor/hls.min.js';
const MPEGTS_SRC = '/vendor/mpegts.min.js';
const scriptCache = new Map();

function loadScriptOnce(src) {
  if (scriptCache.has(src)) return scriptCache.get(src);
  const promise = new Promise((resolve, reject) => {
    const existing = document.querySelector('script[data-bp-lib="' + src + '"]');
    if (existing) {
      if (existing.dataset.loaded === '1') { resolve(); return; }
      existing.addEventListener('load', () => resolve(), { once: true });
      existing.addEventListener('error', () => reject(new Error('加载脚本失败：' + src)), { once: true });
      return;
    }
    const script = document.createElement('script');
    script.src = src;
    script.async = true;
    script.dataset.bpLib = src;
    script.addEventListener('load', () => { script.dataset.loaded = '1'; resolve(); }, { once: true });
    script.addEventListener('error', () => { script.remove(); scriptCache.delete(src); reject(new Error('加载播放组件失败：' + src)); }, { once: true });
    document.head.appendChild(script);
  });
  scriptCache.set(src, promise);
  return promise;
}

function clamp(value, min, max) {
  const num = Number(value);
  if (!Number.isFinite(num)) return min;
  return Math.min(max, Math.max(min, num));
}

function colorHex(value) {
  const num = Number(value);
  if (!Number.isFinite(num) || num <= 0) return '#ffffff';
  return '#' + (Math.floor(num) & 0xffffff).toString(16).padStart(6, '0');
}

/** iOS Safari（iPhone / iPad，含 iPadOS 桌面版 UA）不支持对普通元素 requestFullscreen，
 * 视频画面内的原生全屏按钮走的是 video.webkitEnterFullscreen()。 */
function isIOSWebKit() {
  const ua = (typeof navigator !== 'undefined' && navigator.userAgent) || '';
  if (/iphone|ipad|ipod/i.test(ua)) return true;
  return /macintosh/i.test(ua) && Number(navigator.maxTouchPoints) > 1;
}

export class BrowserPlayer {
  constructor() {
    this.root = null;
    this.video = null;
    this.canvas = null;
    this.ctx = null;
    this.hls = null;
    this.mpegts = null;
    this.engine = '';
    this.playToken = '';
    this.currentState = null;
    this.lastCommandSeq = 0;
    this.reportTimer = null;
    this.reportDebounce = null;
    this.reportSeq = 0;
    this.pendingStartMs = 0;
    this.startApplied = false;
    this.tearingDown = false;
    this.failed = false;
    this.promptVisible = false;
    this.danmaku = null;
    this.danmakuContentId = 0;
    this.danmakuRequestedId = 0;
    this.danmakuRequestSeq = 0;
    this.raf = 0;
    this.lastProgressAt = 0;
    this.loadSeq = 0;
    this.hlsRetries = 0;
    this.lastDirectSeek = { positionMs: -1, at: 0 };
    this.wantFullscreen = false;
    this.nativeFullscreen = false;
    this.autoFullscreen = false;
    this.autoFullscreenPending = false;
    this._autoFullscreenTimer = null;
    this.usingTranscode = false;
    this.fallbackToken = '';
    this.onProgress = null;
    this.onServerState = null;
    this.onAutoFullscreen = null;
    this._tick = this._tick.bind(this);
  }

  get active() {
    return !!this.playToken;
  }

  isPaused() {
    return !this.video || this.video.paused;
  }

  /** 当前本地解码进度（毫秒）：交给外置播放器时作为起播位置。 */
  currentPositionMs() {
    if (!this.playToken) return Math.round(Number(this.pendingStartMs) || 0);
    const video = this.video;
    if (video) {
      const seconds = Number(video.currentTime);
      if (Number.isFinite(seconds) && (seconds > 0 || video.readyState > 0)) return Math.max(0, Math.round(seconds * 1000));
    }
    return Math.max(0, Math.round(Number(this.pendingStartMs) || 0));
  }

  /** 主动停止本地解码，不向服务端上报暂停/错误（用于把播放交给外置 App 前后）。 */
  suspendLocal() {
    if (this.playToken) this._teardownMedia();
  }

  _ensureDom() {
    if (this.root) return;
    const host = document.createElement('div');
    host.id = 'browser-player-host';
    host.className = 'bp-hidden';
    document.body.appendChild(host);
    const root = document.createElement('div');
    root.className = 'bp-root';
    root.innerHTML = '<video class="bp-video" playsinline preload="auto"></video>'
      + '<canvas class="bp-danmaku" aria-hidden="true"></canvas>'
      + '<div class="bp-spinner"><span class="spinner"></span><span class="bp-spinner-text">正在加载视频…</span></div>'
      + '<button class="bp-prompt" type="button" hidden>▶ 点击继续播放</button>'
      + '<div class="bp-error" hidden></div>';
    host.appendChild(root);
    this.root = root;
    this.video = root.querySelector('.bp-video');
    this._syncMobileControls();
    // 手机/窄屏使用原生 video 控件：内联与全屏都能直接暂停、拖动进度和退出全屏，
    // 页面下方的自定义控制条仍保留（桌面宽屏维持原有无原生控件的外观）。
    try {
      const mq = window.matchMedia && window.matchMedia('(pointer: coarse), (max-width: 820px)');
      if (mq) {
        const onChange = () => this._syncMobileControls();
        if (mq.addEventListener) mq.addEventListener('change', onChange);
        else if (mq.addListener) mq.addListener(onChange);
      }
    } catch (e) { /* ignore */ }
    this.canvas = root.querySelector('.bp-danmaku');
    this.ctx = this.canvas.getContext('2d');
    this.spinner = root.querySelector('.bp-spinner');
    this.spinnerText = root.querySelector('.bp-spinner-text');
    this.prompt = root.querySelector('.bp-prompt');
    this.errorBox = root.querySelector('.bp-error');
    this._bindDom();
  }

  _syncMobileControls() {
    const video = this.video;
    if (!video) return;
    let mobile = false;
    try {
      mobile = !!(window.matchMedia && window.matchMedia('(pointer: coarse), (max-width: 820px)').matches);
    } catch (e) { /* ignore */ }
    if (mobile) {
      if (!video.hasAttribute('controls')) video.setAttribute('controls', '');
      if (!video.hasAttribute('controlslist')) video.setAttribute('controlslist', 'nodownload');
    } else {
      if (video.hasAttribute('controls')) video.removeAttribute('controls');
      if (video.hasAttribute('controlslist')) video.removeAttribute('controlslist');
    }
  }

  _bindDom() {
    const video = this.video;
    video.addEventListener('loadedmetadata', () => {
      if (this.tearingDown || !this.playToken) return;
      this._applyPendingStart();
      this._showLoading(false);
      this._updateVideoInfo();
      this._scheduleReport(80);
      if (this.currentState && !this.currentState.paused) this._attemptPlay();
    });
    video.addEventListener('canplay', () => {
      if (!this.playToken) return;
      this._showLoading(false);
    });
    video.addEventListener('playing', () => {
      if (!this.playToken) return;
      this._hidePrompt();
      this._showLoading(false);
      this._hideError();
      this._scheduleReport(40);
    });
    video.addEventListener('pause', () => {
      if (!this.playToken) return;
      this._scheduleReport();
    });
    video.addEventListener('waiting', () => {
      if (this.playToken && !video.paused && !video.ended) this._showLoading(true, '正在缓冲…');
    });
    video.addEventListener('seeked', () => {
      if (!this.playToken) return;
      this._scheduleReport(60);
    });
    video.addEventListener('ended', () => {
      if (!this.playToken) return;
      this._stopReportTimer();
      this._sendReport({ status: 'ended', paused: true });
    });
    video.addEventListener('error', () => {
      if (this.tearingDown || !this.playToken) return;
      this._fail(this._describeMediaError());
    });
    video.addEventListener('timeupdate', () => {
      if (!this.onProgress || !this.playToken) return;
      const now = performance.now();
      if (now - this.lastProgressAt < 250) return;
      this.lastProgressAt = now;
      const duration = Number.isFinite(video.duration) ? Math.round(video.duration * 1000) : 0;
      this.onProgress({
        playToken: this.playToken,
        positionMs: Math.round((video.currentTime || 0) * 1000),
        durationMs: duration,
      });
    });
    if (this.prompt) {
      this.prompt.addEventListener('click', () => {
        if (!this.playToken) return;
        this._hidePrompt();
        this._attemptPlay();
        post('/api/player/resume', {}, { timeout: 15000 }).then((state) => {
          if (state && state.playToken === this.playToken && this.onServerState) this.onServerState(state);
        }).catch(() => {});
      });
    }
    document.addEventListener('fullscreenchange', () => {
      // 原生视频全屏由 webkitbegin/endfullscreen 维护状态，避免 iOS 上报的 document 全屏事件干扰。
      if (this.nativeFullscreen || (this.video && this.video.webkitDisplayingFullscreen)) return;
      // 用户按 Esc 退出真实全屏时同步回服务端，让遥控器与播放条的状态保持一致。
      if (!document.fullscreenElement && this.wantFullscreen) {
        this.wantFullscreen = false;
        this._setPseudoFullscreen(false);
        if (this.playToken) post('/api/player/fullscreen', { fullscreen: false }).catch(() => {});
      }
    });
    // iOS 原生视频全屏：视频画面内的原生全屏按钮与自定义全屏按钮/遥控全屏键最终都走这里。
    // 用户点原生「完成」退出时页面停留在播放页（不改变路由），同时把状态同步回服务端。
    video.addEventListener('webkitbeginfullscreen', () => {
      if (!this.playToken) return;
      this.nativeFullscreen = true;
      this.wantFullscreen = true;
      this._setPseudoFullscreen(false);
      post('/api/player/fullscreen', { fullscreen: true }, { timeout: 15000 }).catch(() => {});
    });
    video.addEventListener('webkitendfullscreen', () => {
      const wasActive = this.nativeFullscreen;
      this.nativeFullscreen = false;
      if (!wasActive) return;
      this.wantFullscreen = false;
      if (this.playToken) post('/api/player/fullscreen', { fullscreen: false }, { timeout: 15000 }).catch(() => {});
    });
  }

  attachTo(slot) {
    if (!slot || !this.root) return;
    if (this.root.parentNode !== slot) slot.appendChild(this.root);
    if (this.autoFullscreenPending) this._tryAutoFullscreen();
  }

  mountHidden() {
    if (!this.root) return;
    const host = document.getElementById('browser-player-host');
    if (host && this.root.parentNode !== host) host.appendChild(this.root);
  }

  _hidePrompt() {
    if (this.prompt) this.prompt.hidden = true;
    this.promptVisible = false;
  }

  _showPrompt() {
    if (!this.prompt) return;
    this.prompt.hidden = false;
    this.promptVisible = true;
  }

  _showLoading(show, text) {
    if (!this.spinner) return;
    if (text) this.spinnerText.textContent = text;
    this.spinner.hidden = !show;
  }

  _showError(message) {
    if (!this.errorBox) return;
    this.errorBox.textContent = message || '';
    this.errorBox.hidden = !message;
  }

  _hideError() {
    if (this.errorBox) this.errorBox.hidden = true;
  }

  _describeMediaError() {
    const error = this.video && this.video.error;
    if (!error) return '浏览器播放失败';
    switch (error.code) {
      case 1: return '视频加载被中断';
      case 2: return '视频网络加载失败';
      case 3: return '浏览器解码失败（视频流损坏或编码不受支持）';
      case 4: return '浏览器无法播放此视频：封装或编码不受支持（可尝试换线路；浏览器通常支持 H.264/AAC、VP9/AV1，HEVC/10bit 取决于浏览器与系统）';
      default: return error.message || '浏览器播放失败';
    }
  }

  _updateVideoInfo() {
    const video = this.video;
    if (!video) return;
    const info = {
      width: Number(video.videoWidth) || 0,
      height: Number(video.videoHeight) || 0,
      hwdec: '浏览器 / 系统解码',
    };
    this._videoInfo = info;
    this._scheduleReport(80);
  }

  _applyPendingStart() {
    if (this.startApplied || !this.video) return;
    this.startApplied = true;
    const targetMs = this.pendingStartMs;
    if (!(targetMs > 500)) return;
    try {
      const duration = this.video.duration;
      let target = targetMs / 1000;
      if (Number.isFinite(duration) && duration > 0) target = Math.min(target, Math.max(0, duration - 0.5));
      if (target > 0.2) this.video.currentTime = target;
    } catch (e) { /* 某些直播流不支持跳转 */ }
  }

  _seek(ms) {
    if (!this.video) return;
    const target = Math.max(0, Number(ms) || 0);
    if (!this.startApplied) {
      this.pendingStartMs = target;
      this.startApplied = true;
      return;
    }
    try {
      const duration = this.video.duration;
      let seconds = target / 1000;
      if (Number.isFinite(duration) && duration > 0) seconds = Math.min(seconds, Math.max(0, duration - 0.2));
      this.video.currentTime = seconds;
    } catch (e) { /* live 流不能跳转 */ }
  }

  _applyInitialSettings(state) {
    const video = this.video;
    if (!video) return;
    video.volume = clamp(Number(state.volume) / 100, 0, 1);
    video.muted = !!state.muted;
    video.playbackRate = clamp(Number(state.speed) || 1, 0.25, 4);
  }

  _attemptPlay() {
    const video = this.video;
    if (!video || !this.playToken) return;
    let promise;
    try { promise = video.play(); } catch (error) { this._fail('浏览器播放失败：' + (error.message || error)); return; }
    if (promise && typeof promise.catch === 'function') {
      promise.catch((error) => {
        if (error && (error.name === 'AbortError' || error.name === 'NotSupportedError')) {
          if (error.name === 'NotSupportedError') this._fail(this._describeMediaError());
          return;
        }
        if (error && error.name === 'NotAllowedError') {
          // 浏览器自动播放策略拦截：显示“点击继续播放”，并同步实际暂停状态。
          this._showPrompt();
          this._scheduleReport(80);
          return;
        }
        if (!this.failed && this.playToken) this._fail('浏览器播放失败：' + (error.message || error.name || error));
      });
    }
  }

  _applyCommand(command) {
    if (!command || !this.video) return;
    const video = this.video;
    switch (command.type) {
      case 'pause':
        if (!video.paused) video.pause();
        break;
      case 'resume':
        this._attemptPlay();
        break;
      case 'seek': {
        // 本机已直接跳转时，服务端回显的同一条 seek 命令不再重复设置 currentTime（避免 HLS 二次 seek 卡顿）。
        const target = Math.round(Number(command.positionMs) || 0);
        const last = this.lastDirectSeek;
        if (last && last.positionMs === target && Date.now() - last.at < 2000) {
          this.lastDirectSeek = { positionMs: -1, at: 0 };
          break;
        }
        this._seek(target);
        break;
      }
      case 'volume':
        video.volume = clamp(Number(command.volume) / 100, 0, 1);
        break;
      case 'mute':
        video.muted = !!command.muted;
        break;
      case 'speed':
        video.playbackRate = clamp(Number(command.speed) || 1, 0.25, 4);
        break;
      case 'fullscreen':
        this._setFullscreen(!!command.fullscreen);
        break;
      default:
        break;
    }
  }

  _canNativeVideoFullscreen() {
    return !!(this.video && typeof this.video.webkitEnterFullscreen === 'function');
  }

  _enterNativeVideoFullscreen() {
    const video = this.video;
    if (!video || typeof video.webkitEnterFullscreen !== 'function') return;
    if (video.webkitDisplayingFullscreen || this.nativeFullscreen) return;
    try { video.webkitEnterFullscreen(); } catch (e) { /* ignore */ }
  }

  _exitNativeVideoFullscreen() {
    const video = this.video;
    if (!video || typeof video.webkitExitFullscreen !== 'function') return;
    if (!video.webkitDisplayingFullscreen && !this.nativeFullscreen) return;
    try { video.webkitExitFullscreen(); } catch (e) { /* ignore */ }
  }

  _setFullscreen(flag) {
    const want = !!flag;
    // iOS Safari 不支持对普通元素 requestFullscreen，旧逻辑会降级为页面内伪全屏：
    // 伪全屏没有退出入口，用户只能靠 Safari 侧滑返回，结果直接回到上一级页面。
    // 这里与视频内原生全屏按钮保持一致，统一调用 video.webkitEnterFullscreen()，
    // 退出时用原生「完成」按钮即可回到播放控制界面。
    if (isIOSWebKit() && this._canNativeVideoFullscreen()) {
      this.wantFullscreen = want;
      this._setPseudoFullscreen(false);
      if (want) this._enterNativeVideoFullscreen();
      else this._exitNativeVideoFullscreen();
      return;
    }
    this.wantFullscreen = want;
    if (!want) {
      this._setPseudoFullscreen(false);
      try {
        if (document.fullscreenElement && document.exitFullscreen) {
          const result = document.exitFullscreen();
          if (result && typeof result.catch === 'function') result.catch(() => {});
        }
      } catch (e) { /* ignore */ }
      return;
    }
    this._setPseudoFullscreen(false);
    if (document.fullscreenElement === this.root) return;
    try {
      // 手机遥控器触发的全屏没有电视页面的用户手势，浏览器会拒绝 requestFullscreen；
      // 此时降级为页面内伪全屏（铺满整个视口的播放器），保证遥控全屏键在浏览器解码模式下也生效。
      if (!document.fullscreenElement && this.root && this.root.requestFullscreen) {
        const result = this.root.requestFullscreen();
        if (result && typeof result.then === 'function') {
          result.then(() => this._setPseudoFullscreen(false)).catch(() => {
            if (this.wantFullscreen) this._setPseudoFullscreen(true);
          });
        } else {
          setTimeout(() => {
            if (this.wantFullscreen && !document.fullscreenElement) this._setPseudoFullscreen(true);
          }, 500);
        }
        return;
      }
    } catch (e) { /* ignore */ }
    this._setPseudoFullscreen(true);
  }

  _setPseudoFullscreen(flag) {
    try {
      document.documentElement.classList.toggle('bp-pseudo-fullscreen', !!flag);
    } catch (e) { /* ignore */ }
  }

  _exitFullscreen() {
    this.wantFullscreen = false;
    this._setPseudoFullscreen(false);
    if (this.nativeFullscreen || (this.video && this.video.webkitDisplayingFullscreen)) {
      this._exitNativeVideoFullscreen();
      this.nativeFullscreen = false;
    }
    try {
      if (document.fullscreenElement === this.root && document.exitFullscreen) {
        const result = document.exitFullscreen();
        if (result && typeof result.catch === 'function') result.catch(() => {});
      }
    } catch (e) { /* ignore */ }
  }

  _cancelAutoFullscreen() {
    this.autoFullscreenPending = false;
    if (this._autoFullscreenTimer) {
      clearTimeout(this._autoFullscreenTimer);
      this._autoFullscreenTimer = null;
    }
  }

  _scheduleAutoFullscreen() {
    this._cancelAutoFullscreen();
    this.autoFullscreenPending = true;
    // 等待播放页挂载播放器节点；若此时不在播放页（节点仍在隐藏宿主中）则放弃本次自动全屏。
    this._autoFullscreenTimer = setTimeout(() => {
      this._autoFullscreenTimer = null;
      if (!this.autoFullscreenPending) return;
      this._tryAutoFullscreen(true);
    }, 400);
  }

  _tryAutoFullscreen(expireIfDetached = false) {
    if (!this.autoFullscreenPending || !this.playToken) return;
    const root = this.root;
    if (!root || !root.isConnected) return;
    const parent = root.parentNode;
    if (!parent || parent.id === 'browser-player-host') {
      if (expireIfDetached) this._cancelAutoFullscreen();
      return;
    }
    this._cancelAutoFullscreen();
    this._setFullscreen(true);
    if (typeof this.onAutoFullscreen === 'function') {
      try { this.onAutoFullscreen(); } catch (e) { /* ignore */ }
    }
  }

  // ---------------- server state sync ----------------

  sync(state, opts = {}) {
    if (!state || !state.headless) return;
    // 已交给外置 mpv（手机 App）：立即停止浏览器本地解码并保持空闲，由播放页覆盖层接管。
    if (state.external && state.external.active) {
      if (this.playToken) this._teardownMedia();
      this.currentState = state;
      return;
    }
    if (!state.playToken || !state.media || state.status === 'idle') {
      if (this.playToken) this._teardownMedia();
      return;
    }
    if (state.playToken !== this.playToken) {
      const autoFullscreen = opts.autoFullscreen !== false && !!this.autoFullscreen;
      this._load(state, { autoFullscreen });
      return;
    }
    this.currentState = state;
    if (state.command && state.command.seq !== this.lastCommandSeq) {
      this.lastCommandSeq = state.command.seq;
      this._applyCommand(state.command);
    }
    this._syncDanmaku(state.danmaku);
  }

  _load(state, opts = {}) {
    const fallback = !!opts.fallback;
    const autoFullscreen = !!opts.autoFullscreen && !fallback;
    // 服务端按需转码：使用虚拟 HLS 列表（完整原片时长）播放；转码失败时回退到原始流地址。
    if (!fallback) this.fallbackToken = '';
    const useTranscode = !fallback && !!(state.transcode && state.transcode.url);
    const startMs = opts.positionMs !== undefined ? Math.max(0, Number(opts.positionMs) || 0) : Math.max(0, Number(state.positionMs) || 0);
    // 自动全屏开启时，切集/自动下一集保持当前的全屏状态，避免退出后重新请求全屏失去用户手势；
    // 转码回退原始流时（opts.keepFullscreen）也保持当前全屏，不额外请求全屏。
    const alreadyFullscreen = document.fullscreenElement === this.root
      || document.documentElement.classList.contains('bp-pseudo-fullscreen')
      || this.nativeFullscreen || !!(this.video && this.video.webkitDisplayingFullscreen);
    const keepFullscreen = alreadyFullscreen && (!!opts.keepFullscreen || autoFullscreen);
    this._teardownMedia({ keepFullscreen });
    if (keepFullscreen) {
      // 新一集/回退原始流沿用当前全屏状态，同步给服务端避免播放条/遥控器显示为退出全屏。
      if (typeof this.onAutoFullscreen === 'function') {
        try { this.onAutoFullscreen(); } catch (e) { /* ignore */ }
      }
    } else if (autoFullscreen) {
      this._scheduleAutoFullscreen();
    }
    this._ensureDom();
    this.loadSeq += 1;
    const seq = this.loadSeq;
    this.playToken = state.playToken;
    this.currentState = state;
    this.lastCommandSeq = state.command ? state.command.seq : 0;
    this.pendingStartMs = startMs;
    this.lastDirectSeek = { positionMs: -1, at: 0 };
    this.startApplied = false;
    this.tearingDown = false;
    this.failed = false;
    this.hlsRetries = 0;
    this.reportSeq = 0;
    this._videoInfo = { width: 0, height: 0 };
    this._hidePrompt();
    this._hideError();
    this._applyInitialSettings(state);
    this._showLoading(true, '正在加载视频…');
    this._syncDanmaku(state.danmaku);
    const type = state.streamType || 'file';
    if (useTranscode) {
      this.usingTranscode = true;
      this.engine = 'hls';
      const transcodeUrl = new URL(state.transcode.url, window.location.href).href;
      // startPosition 让 hls.js 直接请求原片续播位置对应的分片，避免从 0 秒转码/加载。
      this._loadHls(transcodeUrl, seq, { transcode: true, startPosition: startMs / 1000 });
      return;
    }
    this.usingTranscode = false;
    const url = new URL(state.url, window.location.href).href;
    this.engine = type === 'hls' ? 'hls' : type === 'flv' || type === 'mpegts' ? 'mpegts' : 'native';
    if (type === 'dash') {
      this._fail('浏览器本地解码暂不支持 DASH（.mpd）视频流，请切换点播线路');
      return;
    }
    if (type === 'hls') {
      this._loadHls(url, seq, { startPosition: startMs / 1000 });
      return;
    }
    if (type === 'flv' || type === 'mpegts') {
      this._loadMpegts(url, seq, type === 'flv' && !!(state.media && state.media.kind === 'live'));
      return;
    }
    this.video.src = url;
    this.video.load();
  }

  /** 服务端转码播放失败（探测失败/分片无法生成等）时，自动回退到原始签名流，保持原有可播放性。 */
  _fallbackFromTranscode(reason) {
    const state = this.currentState;
    if (!this.usingTranscode || !state || !this.playToken) return false;
    if (this.fallbackToken === state.playToken) return false;
    this.fallbackToken = state.playToken;
    const positionMs = this.currentPositionMs();
    // 记录原因便于排查（不影响用户界面，原流再失败时会显示真正的错误）。
    try { console.warn('[browser-player] 服务端转码播放失败，回退原始流：' + (reason || '')); } catch (e) { /* ignore */ }
    this.usingTranscode = false;
    this._load(state, { fallback: true, positionMs, keepFullscreen: true });
    return true;
  }

  _loadHls(url, seq, opts = {}) {
    const transcode = !!opts.transcode;
    const startPosition = Number(opts.startPosition) > 0.5 ? Number(opts.startPosition) : 0;
    loadScriptOnce(HLS_SRC).then(() => {
      if (seq !== this.loadSeq || !this.playToken) return;
      const HlsCtor = window.Hls;
      if (HlsCtor && HlsCtor.isSupported && HlsCtor.isSupported()) {
        const config = {
          enableWorker: true,
          backBufferLength: 30,
          // 服务端转码分片生成比实时略快但存在 CDN 抖动：浏览器侧多缓冲一些，形成足够抗抖动余量。
          maxBufferLength: 60,
          maxMaxBufferLength: 120,
          maxBufferSize: 80 * 1000 * 1000,
        };
        if (startPosition > 0.5) config.startPosition = startPosition;
        if (transcode) {
          // 分片由服务端按需生成：失败时尽快回退原始流，避免长时间重试等待。
          config.manifestLoadingMaxRetry = 1;
          config.levelLoadingMaxRetry = 1;
          config.fragLoadingMaxRetry = 1;
          config.playlistLoadingTimeOut = 25000;
          config.fragLoadingTimeOut = 45000;
        }
        const hls = new HlsCtor(config);
        this.hls = hls;
        const fail = (message) => {
          if (seq !== this.loadSeq) return;
          if (transcode && this._fallbackFromTranscode(message)) return;
          this._fail(message);
        };
        hls.on(HlsCtor.Events.MEDIA_ATTACHED, () => {
          if (seq !== this.loadSeq) return;
          hls.loadSource(url);
        });
        hls.on(HlsCtor.Events.MANIFEST_PARSED, () => {
          if (seq !== this.loadSeq) return;
          this._applyPendingStart();
          this._showLoading(false);
          this._scheduleReport(80);
          if (this.currentState && !this.currentState.paused) this._attemptPlay();
        });
        hls.on(HlsCtor.Events.ERROR, (event, data) => {
          if (seq !== this.loadSeq || !data || !data.fatal) return;
          if (data.type === HlsCtor.ErrorTypes.NETWORK_ERROR && this.hlsRetries < 1) {
            this.hlsRetries += 1;
            if (data.details === 'manifestLoadError' || data.details === 'manifestLoadTimeOut') {
              try { hls.startLoad(); } catch (e) { /* ignore */ }
              return;
            }
            if (!transcode) {
              try { hls.startLoad(); } catch (e) { /* ignore */ }
              return;
            }
            // 转码分片请求失败（如 ffmpeg 无法输出）时回退原始流。
            if (this._fallbackFromTranscode(data.details || 'fragment load failed')) return;
          }
          if (data.type === HlsCtor.ErrorTypes.MEDIA_ERROR && this.hlsRetries < 2) {
            this.hlsRetries += 1;
            try { hls.recoverMediaError(); } catch (e) { /* ignore */ }
            return;
          }
          fail('HLS 播放失败：' + (data.details || data.type || '未知错误'));
        });
        hls.attachMedia(this.video);
        return;
      }
      // Safari 等浏览器原生支持 HLS。
      if (this.video.canPlayType('application/vnd.apple.mpegurl')) {
        this.video.src = url;
        this.video.load();
        return;
      }
      fail('当前浏览器不支持 HLS 播放');
    }).catch((error) => {
      if (seq === this.loadSeq) {
        const message = error.message || '加载 HLS 播放组件失败';
        if (transcode && this._fallbackFromTranscode(message)) return;
        this._fail(message);
      }
    });
  }

  _loadMpegts(url, seq, isLive) {
    loadScriptOnce(MPEGTS_SRC).then(() => {
      if (seq !== this.loadSeq || !this.playToken) return;
      const mpegts = window.mpegts;
      if (!mpegts || (mpegts.isSupported && !mpegts.isSupported())) {
        this._fail('当前浏览器不支持 FLV/MPEG-TS 播放');
        return;
      }
      try {
        const player = mpegts.createPlayer({ type: 'flv', url, isLive: !!isLive }, {
          enableWorker: true,
          enableStashBuffer: false,
        });
        this.mpegts = player;
        player.on(mpegts.Events.ERROR, (type, detail, info) => {
          if (seq !== this.loadSeq) return;
          this._fail('FLV/TS 播放失败：' + (info && info.msg ? info.msg : detail || type));
        });
        player.attachMediaElement(this.video);
        player.load();
      } catch (error) {
        this._fail('FLV/TS 播放失败：' + (error.message || error));
      }
    }).catch((error) => {
      if (seq === this.loadSeq) this._fail(error.message || '加载 FLV 播放组件失败');
    });
  }

  _fail(message) {
    if (this.failed || !this.playToken) return;
    this.failed = true;
    this._showLoading(false);
    this._hidePrompt();
    this._showError(message);
    this._stopReportTimer();
    this._stopDanmakuLoop();
    this._sendReport({
      status: 'error',
      error: String(message || '浏览器播放失败'),
      paused: true,
    });
  }

  _teardownMedia(opts = {}) {
    const keepFullscreen = !!opts.keepFullscreen;
    this.tearingDown = true;
    this._cancelAutoFullscreen();
    if (!keepFullscreen) this._exitFullscreen();
    this._stopReportTimer();
    if (this.reportDebounce) { clearTimeout(this.reportDebounce); this.reportDebounce = null; }
    this._stopDanmakuLoop();
    this._clearDanmaku();
    if (this.hls) {
      try { this.hls.destroy(); } catch (e) { /* ignore */ }
      this.hls = null;
    }
    if (this.mpegts) {
      try { this.mpegts.pause(); } catch (e) { /* ignore */ }
      try { this.mpegts.unload(); } catch (e) { /* ignore */ }
      try { this.mpegts.detachMediaElement(); } catch (e) { /* ignore */ }
      try { this.mpegts.destroy(); } catch (e) { /* ignore */ }
      this.mpegts = null;
    }
    if (this.video) {
      try { this.video.pause(); } catch (e) { /* ignore */ }
      try { this.video.removeAttribute('src'); this.video.load(); } catch (e) { /* ignore */ }
    }
    this._hidePrompt();
    this._hideError();
    this._showLoading(false);
    this.usingTranscode = false;
    this.playToken = '';
    this.currentState = null;
    this.lastCommandSeq = 0;
    this.engine = '';
    this.loadSeq += 1;
    this.failed = false;
    this.startApplied = false;
    this.pendingStartMs = 0;
    setTimeout(() => { this.tearingDown = false; }, 60);
  }

  // ---------------- reporting ----------------

  _startReportTimer() {
    if (this.reportTimer) return;
    this.reportTimer = setInterval(() => {
      if (!this.playToken) { this._stopReportTimer(); return; }
      this._sendReport();
    }, 1000);
  }

  _stopReportTimer() {
    if (this.reportTimer) { clearInterval(this.reportTimer); this.reportTimer = null; }
  }

  _scheduleReport(delay = 160) {
    if (!this.playToken) return;
    if (this.reportDebounce) return;
    this.reportDebounce = setTimeout(() => {
      this.reportDebounce = null;
      this._sendReport();
    }, delay);
  }

  _sendReport(override = null) {
    if (!this.playToken || !this.video) return;
    const terminal = !!(override && (override.status === 'error' || override.status === 'ended'));
    if (!terminal) this._startReportTimer();
    const video = this.video;
    const duration = Number.isFinite(video.duration) && video.duration > 0 ? Math.round(video.duration * 1000) : 0;
    const patch = Object.assign({
      playToken: this.playToken,
      reportSeq: this.reportSeq,
      positionMs: Math.round((video.currentTime || 0) * 1000),
      durationMs: duration,
      paused: video.paused,
      status: video.ended ? 'ended' : video.error ? 'error' : (video.paused ? 'paused' : (video.readyState >= 2 ? 'playing' : 'loading')),
    }, override || {});
    this.reportSeq += 1;
    patch.reportSeq = this.reportSeq;
    if (this._videoInfo) patch.video = this._videoInfo;
    const token = this.playToken;
    post('/api/player/report', patch, { timeout: 15000 }).then((state) => {
      if (!state || token !== this.playToken) return;
      if (state.playToken !== token) return;
      if (this.onServerState) this.onServerState(state);
    }).catch(() => {});
  }

  // ---------------- direct actions (保持用户手势) ----------------

  pauseDirect() {
    if (this.video && this.playToken) {
      try { this.video.pause(); } catch (e) { /* ignore */ }
    }
  }

  resumeDirect() {
    if (!this.playToken) return;
    this._hidePrompt();
    this._attemptPlay();
  }

  toggleDirect() {
    if (!this.video) return;
    if (this.video.paused) this.resumeDirect();
    else this.pauseDirect();
  }

  seekDirect(positionMs) {
    if (!this.playToken) return;
    this.lastDirectSeek = { positionMs: Math.round(Number(positionMs) || 0), at: Date.now() };
    this._seek(positionMs);
  }

  seekByDirect(deltaMs) {
    if (!this.video) return;
    this.seekDirect((this.video.currentTime || 0) * 1000 + (Number(deltaMs) || 0));
  }

  setVolumeDirect(volume) {
    if (this.video) this.video.volume = clamp(Number(volume) / 100, 0, 1);
  }

  setMuteDirect(muted) {
    if (this.video) this.video.muted = !!muted;
  }

  setSpeedDirect(speed) {
    if (this.video) this.video.playbackRate = clamp(Number(speed) || 1, 0.25, 4);
  }

  fullscreenDirect() {
    const native = this.nativeFullscreen || !!(this.video && this.video.webkitDisplayingFullscreen);
    const pseudo = document.documentElement.classList.contains('bp-pseudo-fullscreen');
    this._setFullscreen(!(native || document.fullscreenElement || pseudo));
  }

  // ---------------- danmaku (Canvas overlay) ----------------

  _syncDanmaku(dm) {
    if (!dm || dm.status !== 'loaded' || !dm.contentId) {
      this._clearDanmaku();
      return;
    }
    if (dm.contentId === this.danmakuContentId || dm.contentId === this.danmakuRequestedId) return;
    this.danmakuRequestedId = dm.contentId;
    const requestSeq = ++this.danmakuRequestSeq;
    get('/api/danmaku/comments').then((data) => {
      if (requestSeq !== this.danmakuRequestSeq) return;
      const live = this.currentState && this.currentState.danmaku;
      if (!live || live.status !== 'loaded' || live.contentId !== dm.contentId) return;
      if (!data || data.id !== dm.contentId) { this.danmakuRequestedId = 0; return; }
      this.danmaku = data;
      this.danmakuContentId = dm.contentId;
      this._startDanmakuLoop();
    }).catch(() => {
      if (requestSeq === this.danmakuRequestSeq) this.danmakuRequestedId = 0;
    });
  }

  _clearDanmaku() {
    this.danmaku = null;
    this.danmakuContentId = 0;
    this.danmakuRequestedId = 0;
    this.danmakuRequestSeq += 1;
    this._clearCanvas();
  }

  _clearCanvas() {
    if (this.ctx && this.canvas) {
      this.ctx.clearRect(0, 0, this.canvas.width, this.canvas.height);
    }
  }

  _startDanmakuLoop() {
    if (this.raf) return;
    this.raf = requestAnimationFrame(this._tick);
  }

  _stopDanmakuLoop() {
    if (this.raf) {
      cancelAnimationFrame(this.raf);
      this.raf = 0;
    }
    this._clearCanvas();
  }

  _tick() {
    this.raf = 0;
    if (!this.playToken || !this.video || !this.canvas || !this.ctx) return;
    this._drawDanmaku();
    if (this.danmaku && Array.isArray(this.danmaku.items) && this.danmaku.items.length) {
      this.raf = requestAnimationFrame(this._tick);
    }
  }

  _drawDanmaku() {
    const canvas = this.canvas;
    const ctx = this.ctx;
    const video = this.video;
    if (!canvas || !ctx || !video) return;
    const rect = canvas.getBoundingClientRect();
    const cssW = Math.max(1, Math.round(rect.width));
    const cssH = Math.max(1, Math.round(rect.height));
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    if (canvas.width !== Math.round(cssW * dpr) || canvas.height !== Math.round(cssH * dpr)) {
      canvas.width = Math.round(cssW * dpr);
      canvas.height = Math.round(cssH * dpr);
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, cssW, cssH);
    const data = this.danmaku;
    if (!data || !Array.isArray(data.items) || !data.items.length) return;
    const items = data.items;
    const layoutW = Number(data.width) || 1920;
    const layoutH = Number(data.height) || 1080;
    const opacity = data.opacity === undefined ? 0.9 : clamp(Number(data.opacity), 0.2, 1);
    const vw = Number(video.videoWidth) || 0;
    const vh = Number(video.videoHeight) || 0;
    let contentW = cssW;
    let contentH = cssH;
    if (vw > 0 && vh > 0) {
      const fit = Math.min(cssW / vw, cssH / vh);
      contentW = vw * fit;
      contentH = vh * fit;
    }
    const ox = (cssW - contentW) / 2;
    const oy = (cssH - contentH) / 2;
    const sx = contentW / layoutW;
    const sy = contentH / layoutH;
    const fontScale = Math.min(sx, sy);
    const time = Number(video.currentTime) || 0;
    ctx.save();
    ctx.beginPath();
    ctx.rect(ox, oy, contentW, contentH);
    ctx.clip();
    ctx.textAlign = 'left';
    ctx.lineJoin = 'round';
    ctx.globalAlpha = opacity;
    let lo = 0;
    let hi = items.length;
    const cutoff = time - 16;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (items[mid].t < cutoff) lo = mid + 1;
      else hi = mid;
    }
    for (let i = lo; i < items.length; i += 1) {
      const item = items[i];
      if (item.t > time) break;
      if (item.t + item.d < time) continue;
      const progress = Math.min(1, Math.max(0, (time - item.t) / item.d));
      let xBase;
      if (item.mode === 'scroll') xBase = layoutW - (layoutW + item.width) * progress;
      else if (item.mode === 'reverse') xBase = -item.width + (layoutW + item.width) * progress;
      else xBase = (layoutW - item.width) / 2;
      const x = ox + xBase * sx;
      let y;
      let baseline = 'top';
      if (item.mode === 'scroll' || item.mode === 'reverse' || item.mode === 'top') {
        y = oy + item.y * sy;
        baseline = 'top';
      } else {
        y = oy + item.y * sy;
        baseline = 'bottom';
      }
      const fontPx = Math.max(8, item.fontSize * fontScale);
      ctx.font = '600 ' + fontPx.toFixed(1) + 'px "Noto Sans CJK SC", "Microsoft YaHei", "PingFang SC", sans-serif';
      ctx.textBaseline = baseline;
      ctx.lineWidth = Math.max(1.5, fontPx * 0.1);
      ctx.strokeStyle = 'rgba(0, 0, 0, 0.78)';
      ctx.strokeText(item.text, x, y);
      ctx.fillStyle = colorHex(item.color);
      ctx.fillText(item.text, x, y);
    }
    ctx.restore();
  }
}

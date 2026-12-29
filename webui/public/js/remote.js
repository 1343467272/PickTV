// PickTV 手机遥控器 —— Apple TV 风格触控遥控
import { get, post, connectEvents } from './api.js';

const R = {
  player: null,
  tvStatus: null,
  connected: false,
  progressDrag: false,
  busy: false,
};

function $(q) { return document.querySelector(q); }

function toast(message, level = 'info', timeout = 2600) {
  const container = document.getElementById('rm-toasts');
  if (!container) return;
  const el = document.createElement('div');
  el.className = `rm-toast ${level || 'info'}`;
  el.textContent = message;
  container.appendChild(el);
  setTimeout(() => el.remove(), timeout);
}

function fmtTime(ms) {
  if (!Number.isFinite(Number(ms)) || Number(ms) <= 0) return '0:00';
  const total = Math.floor(Number(ms) / 1000);
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}` : `${m}:${String(s).padStart(2, '0')}`;
}

async function sendKey(key) {
  if (R.busy) return;
  R.busy = true;
  navigator.vibrate && navigator.vibrate(12);
  try {
    await post('/api/tv/key', { key, source: 'remote' });
  } catch (error) {
    toast(error.message || '发送失败', 'error');
  } finally {
    R.busy = false;
  }
}

function setStatus(ok, text) {
  const dot = $('.rm-dot');
  const label = $('#rm-status-text');
  if (dot) dot.classList.toggle('ok', !!ok);
  if (label) label.textContent = text || (ok ? '已连接电视' : '连接中…');
}

function applyPlayer(data) {
  if (!data) return;
  R.player = data;
  renderNow();
}

function renderNow() {
  const p = R.player || {};
  const media = p.media || {};
  const status = p.status || '';
  const titleEl = $('#rm-now-title');
  const subEl = $('#rm-now-sub');
  const labelEl = $('.rm-now-label');
  const playing = ['playing', 'paused', 'loading'].includes(status) && !!media.vodName;
  if (playing) {
    if (labelEl) labelEl.textContent = status === 'paused' ? '已暂停' : '正在播放';
    if (titleEl) titleEl.textContent = media.vodName || media.title || '';
    if (subEl) subEl.textContent = media.episodeName || '';
    const pos = Number(p.positionMs) || 0;
    const dur = Number(p.durationMs) || 0;
    const pct = dur > 0 ? Math.min(100, Math.round((pos / dur) * 100)) : 0;
    const bar = $('#rm-progress-bar');
    if (bar) bar.style.width = pct + '%';
    const posEl = $('#rm-time-pos'); const durEl = $('#rm-time-dur');
    if (posEl) posEl.textContent = fmtTime(pos);
    if (durEl) durEl.textContent = fmtTime(dur);
    setPoster(media.vodPic || '');
  } else if (R.tvStatus && R.tvStatus.title) {
    if (labelEl) labelEl.textContent = '正在浏览';
    if (titleEl) titleEl.textContent = R.tvStatus.title;
    if (subEl) subEl.textContent = R.tvStatus.subtitle || '在电视大屏上选择影片';
    const bar = $('#rm-progress-bar'); if (bar) bar.style.width = '0%';
    const posEl = $('#rm-time-pos'); const durEl = $('#rm-time-dur');
    if (posEl) posEl.textContent = '0:00';
    if (durEl) durEl.textContent = '0:00';
    setPoster(R.tvStatus.poster || '');
  } else {
    if (labelEl) labelEl.textContent = 'PickTV TV';
    if (titleEl) titleEl.textContent = '准备就绪';
    if (subEl) subEl.textContent = '在电视上选择影片，或点下方按钮控制';
    setPoster('');
  }
  updateFullscreenButton();
}

function updateFullscreenButton() {
  const btn = $('#rm-fullscreen');
  if (!btn) return;
  const on = !!(R.player && R.player.fullscreen);
  btn.classList.toggle('active', on);
  btn.setAttribute('aria-pressed', on ? 'true' : 'false');
  btn.title = on ? '退出全屏' : '全屏';
  btn.setAttribute('aria-label', on ? '退出全屏' : '全屏');
}

function setPoster(url) {
  const el = $('#rm-now-poster');
  if (!el) return;
  if (!url) { el.textContent = '▶'; el.style.background = ''; return; }
  if (el.dataset.url === url) return;
  el.dataset.url = url;
  el.innerHTML = `<img src="${String(url).replace(/"/g, '&quot;')}" alt="" referrerpolicy="no-referrer" onerror="this.remove();this.parentElement.textContent='▶'">`;
}

// ---------------- touchpad ----------------

function wireTouchpad() {
  const pad = $('#rm-touch');
  if (!pad) return;
  let startX = 0, startY = 0, startAt = 0, moved = false;
  const arrows = {
    up: $('.rm-touch-arrow.up'), down: $('.rm-touch-arrow.down'),
    left: $('.rm-touch-arrow.left'), right: $('.rm-touch-arrow.right'),
  };
  const clearArrows = () => Object.values(arrows).forEach((el) => el && el.classList.remove('lit'));

  const down = (e) => {
    const point = e.touches ? e.touches[0] : e;
    startX = point.clientX; startY = point.clientY; startAt = Date.now(); moved = false;
  };
  const move = (e) => {
    if (!startAt) return;
    const point = e.touches ? e.touches[0] : e;
    const dx = point.clientX - startX;
    const dy = point.clientY - startY;
    if (Math.max(Math.abs(dx), Math.abs(dy)) < 26) return;
    e.preventDefault();
    const dir = Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? 'right' : 'left') : (dy > 0 ? 'down' : 'up');
    if (!moved) {
      moved = true;
      sendKey(dir);
      if (navigator.vibrate) navigator.vibrate(15);
    }
    clearArrows();
    if (arrows[dir]) arrows[dir].classList.add('lit');
  };
  const up = () => {
    if (!startAt) return;
    const quick = Date.now() - startAt < 320;
    if (!moved && quick) {
      pad.classList.add('tapped');
      setTimeout(() => pad.classList.remove('tapped'), 160);
      sendKey('select');
    }
    startAt = 0; moved = false;
    setTimeout(clearArrows, 140);
  };

  pad.addEventListener('touchstart', down, { passive: true });
  pad.addEventListener('touchmove', move, { passive: false });
  pad.addEventListener('touchend', up);
  pad.addEventListener('touchcancel', up);
  pad.addEventListener('pointerdown', (e) => { if (e.pointerType === 'mouse') down(e); });
  pad.addEventListener('pointermove', (e) => { if (e.pointerType === 'mouse') move(e); });
  pad.addEventListener('pointerup', (e) => { if (e.pointerType === 'mouse') up(e); });
}

function wireButtons() {
  document.querySelectorAll('[data-key]').forEach((btn) => {
    btn.addEventListener('click', () => sendKey(btn.dataset.key));
  });
  const searchBtn = $('[data-action="search"]');
  if (searchBtn) searchBtn.addEventListener('click', openSearch);
}

function openSearch() {
  const keyword = window.prompt('输入要搜索的片名：');
  if (!keyword || !keyword.trim()) return;
  post('/api/tv/search', { keyword: keyword.trim() })
    .then(() => toast('已发送搜索到电视', 'success'))
    .catch((error) => toast(error.message || '搜索失败', 'error'));
}

// ---------------- progress tap to seek ----------------

function wireProgress() {
  const bar = $('#rm-progress');
  if (!bar) return;
  bar.style.cursor = 'pointer';
  bar.addEventListener('click', async (e) => {
    const p = R.player || {};
    const dur = Number(p.durationMs) || 0;
    if (!dur) return;
    const rect = bar.getBoundingClientRect();
    const ratio = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
    try {
      // 与普通模式播放器一致：直接调用标准 /api/player/seek 接口
      await post('/api/player/seek', { positionMs: Math.round(dur * ratio) });
    } catch (error) {
      toast(error.message || '跳转失败', 'error');
    }
  });
}

// ---------------- boot ----------------

async function boot() {
  wireTouchpad();
  wireButtons();
  wireProgress();
  try {
    const state = await get('/state');
    if (state && state.player) applyPlayer(state.player);
    let tvState = state && state.tv;
    if (!tvState) {
      try { tvState = await get('/api/tv/state'); } catch (e) { tvState = null; }
    }
    if (tvState) { R.tvStatus = tvState.status; renderNow(); }
  } catch (error) {
    setStatus(false, '无法连接服务');
  }
  connectEvents({
    connection: (ok) => {
      R.connected = ok;
      setStatus(ok, ok ? '已连接电视' : '重连中…');
    },
    bootstrap: (data) => {
      if (data && data.player) applyPlayer(data.player);
      if (data && data.tv) { R.tvStatus = data.tv.status; renderNow(); }
    },
    player: (data) => applyPlayer(data),
    tv: (data) => {
      if (data && data.kind === 'status') { R.tvStatus = data.status; renderNow(); }
    },
  });
}

boot();

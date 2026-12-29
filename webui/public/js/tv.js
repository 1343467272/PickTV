// PickTV TV 模式交互层
//
// TV 模式与普通模式共用同一套 app.js（同一套接口、后端、播放器、弹窗与页面），
// 本文件只负责「大屏遥控」交互，不复制任何业务逻辑：
// - 方向键 / 手机遥控器的空间焦点导航（↑↓←→ 移动焦点，Enter/OK 触发，Esc/返回 回退）
// - 订阅 /api/events 的 tv 事件：处理遥控按键与遥控搜索
// - 向 /api/tv/report 上报当前浏览位置（供手机遥控器显示“正在浏览”）
// - 顶栏「手机遥控」弹窗：展示/复制局域网遥控地址
import { get, post, connectEvents } from './api.js';
import { esc, openModal, toast } from './ui.js';

const FOCUSABLE_SELECTOR = [
  'a[href]',
  'button:not([disabled])',
  'input:not([disabled]):not([type="hidden"])',
  'select:not([disabled])',
  'textarea:not([disabled])',
  '[tabindex]:not([tabindex="-1"])',
  '.poster-card[data-vod-id]',
  '.poster-card.clickable',
  '.pb-progress',
].join(',');

const NAV_KEYS = new Set(['up', 'down', 'left', 'right']);

const TV = {
  focusEl: null,
  focusedRoute: '',
  lastScope: null,
  modalReturnFocus: null,
  lastSeq: 0,
  reportTimer: 0,
  reportSig: '',
  ensureTimer: 0,
};

// ------------------------------------------------------------------ 工具

function isVisible(el) {
  if (!el || !el.isConnected) return false;
  if (el.disabled) return false;
  if (el.closest('.hidden, [hidden], .modal-backdrop:not(.show)')) return false;
  if (el.closest('#browser-player-host.bp-hidden')) return false;
  const rect = el.getBoundingClientRect();
  if (rect.width < 2 || rect.height < 2) return false;
  const style = getComputedStyle(el);
  return style.display !== 'none' && style.visibility !== 'hidden' && Number(style.opacity) !== 0;
}

function normalizeFocusables() {
  document.querySelectorAll('.poster-card[data-vod-id], .poster-card.clickable, .pb-progress').forEach((el) => {
    if (!el.hasAttribute('tabindex')) el.setAttribute('tabindex', '0');
  });
}

function topModal() {
  const list = document.querySelectorAll('#modal-root .modal-backdrop.show');
  return list.length ? list[list.length - 1] : null;
}

function activeScope() {
  return topModal() || document;
}

function candidatesIn(root) {
  if (!root) return [];
  return Array.from(root.querySelectorAll(FOCUSABLE_SELECTOR)).filter(isVisible);
}

function routeName() {
  const raw = (location.hash || '#/vod').replace(/^#/, '');
  const name = raw.split('?')[0].replace(/^\/+|\/+$/g, '') || 'vod';
  return name;
}

function textOf(selector, root = document) {
  const el = root.querySelector(selector);
  return el ? String(el.textContent || '').trim() : '';
}

function imgSrcOf(selector, root = document) {
  const img = root.querySelector(selector);
  return img ? String(img.getAttribute('src') || '') : '';
}

function scrollToEl(el, center) {
  try {
    el.scrollIntoView({ block: center ? 'center' : 'nearest', inline: center ? 'center' : 'nearest', behavior: 'smooth' });
  } catch (e) {
    try { el.scrollIntoView(); } catch (e2) { /* ignore */ }
  }
}

// ------------------------------------------------------------------ 焦点

function setFocus(el, { scroll = true, center = true } = {}) {
  if (!el || !el.isConnected || !isVisible(el)) return;
  if (TV.focusEl && TV.focusEl !== el) TV.focusEl.classList.remove('tv-focused');
  TV.focusEl = el;
  el.classList.add('tv-focused');
  try { el.focus({ preventScroll: true }); } catch (e) { try { el.focus(); } catch (e2) { /* ignore */ } }
  if (scroll) scrollToEl(el, center);
  scheduleReport();
}

function defaultCandidate(root) {
  const list = candidatesIn(root);
  if (!list.length) return null;
  const inModal = root !== document && root.matches && root.matches('.modal-backdrop');
  if (inModal) {
    const writable = list.find((el) => /^(INPUT|TEXTAREA)$/.test(el.tagName) && el.type !== 'checkbox' && el.type !== 'radio' && el.type !== 'range' && !el.readOnly);
    if (writable) return writable;
    const primary = list.find((el) => el.matches('.btn.primary, .btn.danger, [data-act="ok"]'));
    if (primary) return primary;
    const input = list.find((el) => /^(INPUT|SELECT|TEXTAREA)$/.test(el.tagName) && el.type !== 'checkbox' && el.type !== 'radio');
    if (input) return input;
    return list.find((el) => !el.matches('.modal-close')) || list[0];
  }
  const route = routeName();
  if (route === 'player') {
    return root.querySelector('#pl-play:not([disabled])') || root.querySelector('.player-card .btn') || list[0];
  }
  if (route === 'detail') {
    return root.querySelector('.detail-actions .btn.primary:not([disabled])')
      || root.querySelector('.detail-actions .btn:not([disabled])')
      || root.querySelector('.episode-btn:not([disabled])')
      || root.querySelector('.flag-tab')
      || list[0];
  }
  if (route === 'search') {
    return root.querySelector('#search-key') || root.querySelector('.search-form .btn.primary') || list[0];
  }
  const poster = list.find((el) => el.matches('.poster-card[data-vod-id], .poster-card.clickable'));
  if (poster) return poster;
  const primary = list.find((el) => el.matches('.btn.primary:not([disabled])'));
  if (primary) return primary;
  return list[0];
}

function ensureFocus() {
  normalizeFocusables();
  const scope = activeScope();
  const modal = scope !== document ? scope : null;

  // 新弹窗打开：记住之前焦点，聚焦弹窗内默认控件
  if (modal && TV.lastScope !== modal) {
    TV.modalReturnFocus = TV.focusEl && TV.focusEl.isConnected ? TV.focusEl : (document.activeElement !== document.body ? document.activeElement : null);
    TV.lastScope = modal;
    const first = defaultCandidate(modal);
    if (first) setFocus(first, { center: false });
    return;
  }

  // 弹窗全部关闭：优先恢复原焦点
  if (!modal && TV.lastScope && TV.lastScope !== document) {
    TV.lastScope = document;
    const back = TV.modalReturnFocus;
    TV.modalReturnFocus = null;
    if (back && back.isConnected && isVisible(back)) {
      setFocus(back, { scroll: false, center: false });
      return;
    }
  }

  // 路由切换：等页面内容就绪后聚焦页面内默认控件
  if (location.hash !== TV.focusedRoute) {
    const view = document.getElementById('view');
    const list = candidatesIn(view);
    if (list.length) {
      const pick = defaultCandidate(view) || list[0];
      if (pick) { setFocus(pick); TV.focusedRoute = location.hash; }
    }
    return;
  }

  const active = document.activeElement;
  if (active && active !== document.body && active.isConnected && isVisible(active) && active.matches && active.matches(FOCUSABLE_SELECTOR) && scope.contains(active)) {
    if (TV.focusEl !== active) {
      if (TV.focusEl) TV.focusEl.classList.remove('tv-focused');
      TV.focusEl = active;
      active.classList.add('tv-focused');
    }
    return;
  }

  // 当前焦点元素已被重绘移除：优先保持之前元素，否则回退到页面内默认控件
  if (TV.focusEl && TV.focusEl.isConnected && isVisible(TV.focusEl) && scope.contains(TV.focusEl)) {
    setFocus(TV.focusEl, { scroll: false, center: false });
    return;
  }
  const view = document.getElementById('view');
  const pick = defaultCandidate(view) || defaultCandidate(scope);
  if (pick) setFocus(pick, { center: false });
}

function scheduleEnsure() {
  if (TV.ensureTimer) return;
  TV.ensureTimer = setTimeout(() => {
    TV.ensureTimer = 0;
    ensureFocus();
  }, 24);
}

function moveFocus(dir) {
  const scope = activeScope();
  const list = candidatesIn(scope);
  if (!list.length) return;
  let cur = TV.focusEl && TV.focusEl.isConnected && isVisible(TV.focusEl) ? TV.focusEl : null;
  if (!cur) {
    const active = document.activeElement;
    if (active && active !== document.body && isVisible(active) && active.matches && active.matches(FOCUSABLE_SELECTOR)) cur = active;
  }
  if (!cur) {
    const pick = defaultCandidate(scope) || list[0];
    if (pick) setFocus(pick);
    return;
  }
  const curRect = cur.getBoundingClientRect();
  const cx = curRect.left + curRect.width / 2;
  const cy = curRect.top + curRect.height / 2;
  const horizontal = dir === 'left' || dir === 'right';
  let alignedBest = null;
  let alignedScore = Infinity;
  let fallbackBest = null;
  let fallbackScore = Infinity;
  for (const el of list) {
    if (el === cur || el.contains(cur) || cur.contains(el)) continue;
    const r = el.getBoundingClientRect();
    const ex = r.left + r.width / 2;
    const ey = r.top + r.height / 2;
    const dx = ex - cx;
    const dy = ey - cy;
    let primary;
    let perp;
    if (horizontal) {
      if (dir === 'right' ? dx <= 6 : dx >= -6) continue;
      primary = Math.abs(dx);
      perp = Math.max(0, curRect.top - r.bottom, r.top - curRect.bottom);
    } else {
      if (dir === 'down' ? dy <= 6 : dy >= -6) continue;
      primary = Math.abs(dy);
      perp = Math.max(0, curRect.left - r.right, r.left - curRect.right);
    }
    // 第一优先：与当前焦点在同一行/列的候选（垂直方向有重叠），按主方向距离取最近；
    // 若同一行/列没有候选，再按「主方向距离 + 侧向间隔惩罚」回退到最近的斜向候选。
    if (perp === 0 && primary < alignedScore) {
      alignedScore = primary;
      alignedBest = el;
    }
    const score = primary + perp * 3.2;
    if (score < fallbackScore) {
      fallbackScore = score;
      fallbackBest = el;
    }
  }
  const best = alignedBest || fallbackBest;
  if (best) setFocus(best);
}

function cycleSelect(select) {
  const options = Array.from(select.options || []).filter((opt) => !opt.disabled);
  if (!options.length) return;
  const current = select.selectedIndex >= 0 ? select.options[select.selectedIndex] : null;
  const index = current ? options.indexOf(current) : -1;
  const next = options[(index + 1) % options.length];
  if (!next) return;
  select.value = next.value;
  select.dispatchEvent(new Event('input', { bubbles: true }));
  select.dispatchEvent(new Event('change', { bubbles: true }));
  scheduleReport();
}

function activateFocus() {
  const el = (TV.focusEl && TV.focusEl.isConnected ? TV.focusEl : null)
    || (document.activeElement && document.activeElement !== document.body ? document.activeElement : null);
  if (!el) return;
  if (el.matches && el.matches('select')) { cycleSelect(el); return; }
  if (el.matches && el.matches('input[type="range"]')) return;
  if (el.matches && el.matches('input, textarea')) { try { el.focus(); } catch (e) { /* ignore */ } return; }
  if (typeof el.click === 'function') { try { el.click(); } catch (e) { /* ignore */ } }
}

// ------------------------------------------------------------------ 返回 / 主页 / 搜索

function closeTopModal() {
  const modal = topModal();
  if (!modal) return false;
  const close = modal.querySelector('.modal-close');
  if (close) { close.click(); return true; }
  return false;
}

function handleBack() {
  if (closeTopModal()) return;
  const active = document.activeElement;
  if (active && active !== document.body && active.matches && active.matches('input, textarea, select')) {
    try { active.blur(); } catch (e) { /* ignore */ }
    scheduleEnsure();
    return;
  }
  if (window.history.length > 1) {
    window.history.back();
    return;
  }
  goHome();
}

function goHome() {
  closeTopModal();
  if (location.hash === '#/vod' || location.hash === '' || location.hash === '#') {
    const view = document.getElementById('view');
    if (view) view.scrollTop = 0;
    TV.focusedRoute = '';
    scheduleEnsure();
    return;
  }
  location.hash = '#/vod';
}

function doRemoteSearch(keyword) {
  const key = String(keyword || '').trim();
  if (!key) return;
  closeTopModal();
  location.hash = `#/search?key=${encodeURIComponent(key)}&auto=1`;
}

function togglePlayback() {
  post('/api/player/toggle', {}, { timeout: 15000 }).catch(() => {});
}

// ------------------------------------------------------------------ 遥控事件 / 键盘

function handleTvEvent(data) {
  if (!data || data.kind !== 'command') return;
  const cmd = data.command || {};
  if (typeof cmd.seq === 'number') {
    if (cmd.seq <= TV.lastSeq) return;
    TV.lastSeq = cmd.seq;
  }
  const key = cmd.key;
  if (key === 'search') { doRemoteSearch(cmd.keyword); return; }
  if (NAV_KEYS.has(key)) { moveFocus(key); return; }
  if (key === 'select') { activateFocus(); return; }
  if (key === 'back' || key === 'menu') { handleBack(); return; }
  if (key === 'home') { goHome(); return; }
  // 播放控制键（playPause/stop/next/prev/volumeUp/volumeDown/mute/forward/backward）
  // 由服务端 App.tvKey 直接调用与普通模式相同的 App.control()，结果通过 player SSE 同步到本页。
}

function wireKeyboard() {
  document.addEventListener('keydown', (event) => {
    if (event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey) return;
    const ae = document.activeElement;
    const tag = ae && ae.tagName ? ae.tagName : '';
    const isTyping = ae && (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || ae.isContentEditable);
    if (isTyping) {
      // 输入框/下拉框保留原生按键；Esc 退出编辑态（弹窗的 Esc 关闭仍由 ui.js 处理）
      if (event.key === 'Escape' && tag !== 'SELECT') {
        if (ae.type !== 'checkbox' && ae.type !== 'radio' && ae.type !== 'range') {
          try { ae.blur(); } catch (e) { /* ignore */ }
          scheduleEnsure();
        }
      }
      return;
    }
    const map = { ArrowUp: 'up', ArrowDown: 'down', ArrowLeft: 'left', ArrowRight: 'right', Enter: 'select' };
    if (map[event.key]) {
      const key = map[event.key];
      event.preventDefault();
      if (key === 'select') activateFocus();
      else moveFocus(key);
      return;
    }
    if (event.key === 'Escape' || event.key === 'Backspace') {
      event.preventDefault();
      handleBack();
      return;
    }
    if (event.key === 'Home') {
      event.preventDefault();
      goHome();
      return;
    }
    if (event.key === ' ' || event.code === 'Space') {
      // 空格：焦点在按钮/链接等原生控件上时保持默认点击行为；在卡片/页面空白处切换播放
      const interactive = ae && ae !== document.body && ae.matches && ae.matches('button, a[href], input, select, textarea, [role="button"]');
      if (interactive) return;
      event.preventDefault();
      togglePlayback();
    }
  });
}

function wireFocusEvents() {
  document.addEventListener('focusin', (event) => {
    const el = event.target;
    if (!el || el.nodeType !== 1) return;
    if (el !== TV.focusEl && el.matches && el.matches(FOCUSABLE_SELECTOR)) {
      if (TV.focusEl) TV.focusEl.classList.remove('tv-focused');
      TV.focusEl = el;
      el.classList.add('tv-focused');
      scheduleReport();
    }
  });
  document.addEventListener('pointerdown', (event) => {
    const target = event.target && event.target.closest ? event.target.closest(FOCUSABLE_SELECTOR) : null;
    if (target && target !== TV.focusEl && isVisible(target)) {
      if (TV.focusEl) TV.focusEl.classList.remove('tv-focused');
      TV.focusEl = target;
      target.classList.add('tv-focused');
      scheduleReport();
    }
  }, true);
}

// ------------------------------------------------------------------ 状态上报（供手机遥控器“正在浏览”）

function scheduleReport() {
  clearTimeout(TV.reportTimer);
  TV.reportTimer = setTimeout(() => {
    TV.reportTimer = 0;
    reportStatus();
  }, 180);
}

function deriveStatus() {
  const route = routeName();
  const modal = topModal();
  if (modal) {
    const title = textOf('.modal-title', modal) || '弹窗';
    return { view: route, title, subtitle: '弹窗', poster: '' };
  }
  if (route === 'detail') {
    return {
      view: route,
      title: textOf('.detail-title'),
      subtitle: '详情 / 选集',
      poster: imgSrcOf('.detail-poster-img'),
    };
  }
  if (route === 'player') {
    const ep = textOf('#pl-episode');
    return {
      view: route,
      title: textOf('#pl-title'),
      subtitle: ep || '正在播放',
      poster: imgSrcOf('.pl-poster-img'),
    };
  }
  const focused = TV.focusEl && TV.focusEl.isConnected ? TV.focusEl : null;
  const card = focused && focused.closest ? focused.closest('.poster-card') : null;
  if (card) {
    const name = card.dataset.vodName || textOf('.poster-name', card);
    const img = card.querySelector('img.poster-img');
    return {
      view: route,
      title: name || textOf('.page-title') || textOf('#topbar-title'),
      subtitle: textOf('#topbar-title') || '浏览',
      poster: img ? String(img.getAttribute('src') || '') : '',
    };
  }
  const pageTitle = textOf('.page-title');
  const navTitle = textOf('#topbar-title');
  const title = pageTitle || navTitle || 'PickTV';
  const subtitle = navTitle && navTitle !== title ? navTitle : '浏览';
  return { view: route, title, subtitle, poster: '' };
}

function reportStatus() {
  const info = deriveStatus();
  const sig = JSON.stringify(info);
  if (sig === TV.reportSig) return;
  TV.reportSig = sig;
  if (!info.title && !info.subtitle) return;
  post('/api/tv/report', info).catch(() => {});
}

// ------------------------------------------------------------------ 手机遥控地址弹窗

function wireRemoteHelp() {
  const btn = document.getElementById('tv-remote-help');
  if (!btn) return;
  btn.addEventListener('click', async () => {
    const port = Number(location.port) || 8095;
    let info = { addresses: [], remoteUrl: '', tvUrl: '', port };
    try { info = await get('/api/tv/lan?port=' + encodeURIComponent(port)); } catch (e) { /* ignore */ }
    const modal = openModal({
      title: '手机遥控',
      html: `<div class="tv-remote-modal">
        <p class="card-desc">在同一局域网的手机浏览器打开下面的地址，即可用 Apple TV 风格的遥控器控制这台电视。电视大屏会实时同步方向键、选择、返回与播放控制。</p>
        <label class="field"><span class="field-label">手机遥控地址</span><input class="input" id="tv-remote-url" type="text" readonly value="${esc(info.remoteUrl || '')}"></label>
        <label class="field tv-remote-field"><span class="field-label">电视界面地址</span><input class="input" id="tv-url" type="text" readonly value="${esc(info.tvUrl || '')}"></label>
        <p class="hint">若地址为空或无法访问，请确认服务监听在 <code>0.0.0.0</code>（设置里开启「默认进入 TV 模式」后自动监听），并放行防火墙的 <code>${esc(String(info.port || port))}</code> 端口。仅应在可信局域网使用（WebUI 无登录鉴权）。</p>
        <div class="modal-actions">
          <button class="btn primary" id="tv-remote-copy" type="button">复制手机遥控地址</button>
          <a class="btn ghost" href="/remote.html" target="_blank" rel="noopener">打开遥控器页面</a>
          <button class="btn ghost" data-act="close" type="button">关闭</button>
        </div>
      </div>`,
    });
    const input = modal.body.querySelector('#tv-remote-url');
    const copy = modal.body.querySelector('#tv-remote-copy');
    copy.addEventListener('click', async () => {
      const value = (input && input.value) || '';
      if (!value) { toast('未找到可用的局域网地址', 'info'); return; }
      try {
        await navigator.clipboard.writeText(value);
        toast('遥控地址已复制', 'success');
      } catch (e) {
        if (input) { input.focus(); input.select(); }
        toast('复制失败，请手动复制', 'info');
      }
    });
    const closeBtn = modal.body.querySelector('[data-act="close"]');
    if (closeBtn) closeBtn.addEventListener('click', modal.close);
  });
}

// ------------------------------------------------------------------ boot

function boot() {
  normalizeFocusables();
  wireKeyboard();
  wireFocusEvents();
  wireRemoteHelp();
  connectEvents({
    tv: (data) => handleTvEvent(data),
  });
  window.addEventListener('hashchange', scheduleEnsure);
  const observer = new MutationObserver(scheduleEnsure);
  observer.observe(document.body, { childList: true, subtree: true });
  // openModal 在下一帧才给 .modal-backdrop 加 .show；额外监听 modal-root 的 class 变化以捕捉弹窗开/关。
  const modalRoot = document.getElementById('modal-root');
  if (modalRoot) {
    new MutationObserver(scheduleEnsure).observe(modalRoot, { childList: true, subtree: true, attributes: true, attributeFilter: ['class'] });
  }
  scheduleEnsure();
  // 页面切回前台时校正一次焦点（例如从其他窗口回到电视界面）
  document.addEventListener('visibilitychange', () => { if (!document.hidden) scheduleEnsure(); });
}

boot();

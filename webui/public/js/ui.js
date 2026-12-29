// 轻量 DOM / UI 工具：零依赖

export function esc(value) {
  return String(value == null ? '' : value)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

export function $(selector, root = document) {
  return root.querySelector(selector);
}

export function $$(selector, root = document) {
  return Array.from(root.querySelectorAll(selector));
}

export function on(selector, event, handler, root = document) {
  $$(selector, root).forEach((node) => node.addEventListener(event, handler));
}

export function pad2(n) {
  return n < 10 ? '0' + n : String(n);
}

export function fmtTime(ms) {
  if (!Number.isFinite(Number(ms)) || Number(ms) <= 0) return '0:00';
  const total = Math.floor(Number(ms) / 1000);
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  if (h > 0) return `${h}:${pad2(m)}:${pad2(s)}`;
  return `${m}:${pad2(s)}`;
}

export function fmtClock(ms) {
  const total = Math.max(0, Math.floor(Number(ms || 0) / 1000));
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  return h > 0 ? `${h}:${pad2(m)}:${pad2(s)}` : `${pad2(m)}:${pad2(s)}`;
}

export function fmtDate(ts) {
  if (!ts) return '';
  const d = new Date(ts);
  const now = new Date();
  const sameDay = d.toDateString() === now.toDateString();
  if (sameDay) return `今天 ${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
  const sameYear = d.getFullYear() === now.getFullYear();
  return `${sameYear ? '' : d.getFullYear() + '-'}${pad2(d.getMonth() + 1)}-${pad2(d.getDate())} ${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
}

export function debounce(fn, wait = 200) {
  let timer = null;
  return (...args) => {
    clearTimeout(timer);
    timer = setTimeout(() => fn(...args), wait);
  };
}

export const ICONS = {
  play: '<path d="M7 4.5v15l12-7.5z" fill="currentColor" stroke="none"/>',
  pause: '<rect x="6" y="4.5" width="4" height="15" rx="1" fill="currentColor" stroke="none"/><rect x="14" y="4.5" width="4" height="15" rx="1" fill="currentColor" stroke="none"/>',
  prev: '<path d="M18 5v14L8 12z" fill="currentColor" stroke="none"/><rect x="5" y="5" width="2.4" height="14" rx="1" fill="currentColor" stroke="none"/>',
  next: '<path d="M6 5v14l10-7z" fill="currentColor" stroke="none"/><rect x="16.6" y="5" width="2.4" height="14" rx="1" fill="currentColor" stroke="none"/>',
  stop: '<rect x="6" y="6" width="12" height="12" rx="2" fill="currentColor" stroke="none"/>',
  film: '<rect x="3" y="4" width="18" height="16" rx="2.5"/><path d="M8 4v16M16 4v16M3 9h5M3 15h5M16 9h5M16 15h5"/>',
  live: '<circle cx="12" cy="12" r="2.2" fill="currentColor" stroke="none"/><path d="M7.7 7.7a6 6 0 0 0 0 8.6M16.3 7.7a6 6 0 0 1 0 8.6M4.9 4.9a10 10 0 0 0 0 14.2M19.1 4.9a10 10 0 0 1 0 14.2"/>',
  search: '<circle cx="11" cy="11" r="6.5"/><path d="M16 16l4.5 4.5"/>',
  star: '<path d="M12 3.6l2.5 5.2 5.7.8-4.1 4 1 5.7L12 16.6l-5.1 2.7 1-5.7-4.1-4 5.7-.8z"/>',
  clock: '<circle cx="12" cy="12" r="8.5"/><path d="M12 7.5V12l3.2 2"/>',
  users: '<circle cx="9" cy="8.5" r="3.2"/><path d="M3 19.5c.4-3 2.8-5 6-5s5.6 2 6 5"/><path d="M16 5.6a3.2 3.2 0 0 1 0 5.8M17.5 14.8c1.9.7 3.2 2.3 3.5 4.7"/>',
  settings: '<circle cx="12" cy="12" r="3"/><path d="M19.4 13.5l1.4 1-1.6 2.8-1.7-.5a7.6 7.6 0 0 1-1.9 1.2l-.2 1.8h-3.2l-.2-1.8a7.6 7.6 0 0 1-1.9-1.2l-1.7.5-1.6-2.8 1.4-1a7.3 7.3 0 0 1 0-2.2l-1.4-1 1.6-2.8 1.7.5a7.6 7.6 0 0 1 1.9-1.2l.2-1.8h3.2l.2 1.8a7.6 7.6 0 0 1 1.9 1.2l1.7-.5 1.6 2.8-1.4 1a7.3 7.3 0 0 1 0 2.2z"/>',
  link: '<path d="M10 14a4.5 4.5 0 0 0 6.4 0l2.6-2.6a4.5 4.5 0 0 0-6.4-6.4L11.4 6"/><path d="M14 10a4.5 4.5 0 0 0-6.4 0L5 12.6a4.5 4.5 0 0 0 6.4 6.4l1.2-1.2"/>',
  external: '<path d="M14 4h6v6M20 4l-8.5 8.5M10 6H6a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-4"/>',
  volume: '<path d="M4 9.5h3.5L12 6v12l-4.5-3.5H4z"/><path d="M15.5 9a4.5 4.5 0 0 1 0 6M18 6.5a7.5 7.5 0 0 1 0 11"/>',
  mute: '<path d="M4 9.5h3.5L12 6v12l-4.5-3.5H4z"/><path d="M16 9.5l5 5M21 9.5l-5 5"/>',
  fullscreen: '<path d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5"/>',
  x: '<path d="M6 6l12 12M18 6L6 18"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  refresh: '<path d="M20 11a8 8 0 0 0-14.5-4.5L4 8M4 5v3.5h3.5M4 13a8 8 0 0 0 14.5 4.5L20 16M20 19v-3.5h-3.5"/>',
  trash: '<path d="M4 7h16M9 7V4.5h6V7M6.5 7l1 12.5h9l1-12.5M10 11v5M14 11v5"/>',
  chevronLeft: '<path d="M14.5 5.5L8 12l6.5 6.5"/>',
  chevronRight: '<path d="M9.5 5.5L16 12l-6.5 6.5"/>',
  chevronDown: '<path d="M5.5 9.5L12 16l6.5-6.5"/>',
  check: '<path d="M5 12.5l4.5 4.5L19 7.5"/>',
  warning: '<path d="M12 4l9 15.5H3z"/><path d="M12 9.5v4.5M12 17v.2"/>',
  info: '<circle cx="12" cy="12" r="8.5"/><path d="M12 11v5M12 7.8v.2"/>',
  danmaku: '<path d="M4 5.5h16v11H10l-4.5 3.5v-3.5H4z"/><path d="M8 9.5h8M8 12.5h5"/>',
  screen: '<rect x="3" y="4.5" width="18" height="12.5" rx="2"/><path d="M8.5 20h7M12 17v3"/>',
  folder: '<path d="M3.5 7a2 2 0 0 1 2-2h4l2 2.5h7a2 2 0 0 1 2 2V18a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z"/>',
  copy: '<rect x="8" y="8" width="11.5" height="11.5" rx="2"/><path d="M15.5 8V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v7.5a2 2 0 0 0 2 2h2"/>',
  globe: '<circle cx="12" cy="12" r="8.5"/><path d="M3.5 12h17M12 3.5c2.5 2.4 3.8 5.3 3.8 8.5s-1.3 6.1-3.8 8.5c-2.5-2.4-3.8-5.3-3.8-8.5s1.3-6.1 3.8-8.5z"/>',
  download: '<path d="M12 4v11M7.5 10.5L12 15l4.5-4.5M4.5 19.5h15"/>',
  send: '<path d="M4 11.5L20 4l-6.5 16-3-6.5z"/><path d="M10.5 13.5L20 4"/>',
  power: '<path d="M12 4v8"/><path d="M7.5 6.8a7.5 7.5 0 1 0 9 0"/>',
  spark: '<path d="M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8z"/>',
  wifi: '<path d="M4 9.5a12 12 0 0 1 16 0M7 12.8a7.6 7.6 0 0 1 10 0M10 16a3.2 3.2 0 0 1 4 0"/><circle cx="12" cy="19" r="1" fill="currentColor" stroke="none"/>',
  sun: '<circle cx="12" cy="12" r="4.2"/><path d="M12 2.8v2.4M12 18.8v2.4M2.8 12h2.4M18.8 12h2.4M5.5 5.5l1.7 1.7M16.8 16.8l1.7 1.7M18.5 5.5l-1.7 1.7M7.2 16.8l-1.7 1.7"/>',
  moon: '<path d="M20 13.6A8.4 8.4 0 0 1 10.4 4a8.4 8.4 0 1 0 9.6 9.6z"/>',
  monitor: '<rect x="3" y="4.5" width="18" height="12.5" rx="2"/><path d="M8.5 20h7M12 17v3"/><path d="M7 9l2.2 2.2L7 13.4M11.5 13.6h4"/>',
};

export function icon(name, size = 20) {
  const body = ICONS[name] || '';
  return `<svg class="icon" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${body}</svg>`;
}

export function posterHtml(vod, { wide = false, clickable = true, badge = '' } = {}) {
  const name = (vod && (vod.vod_name || vod.name)) || '';
  const rawPic = (vod && (vod.vod_pic || vod.pic)) || '';
  const pic = rawPic ? esc(rawPic) : '';
  const initial = esc(Array.from(name)[0] || '影');
  const remarks = badge || (vod && vod.vod_remarks) || '';
  const cls = `poster-card${wide ? ' wide' : ''}${clickable ? ' clickable' : ''}`;
  return `<div class="${cls}" ${vod && vod.vod_id ? `data-vod-id="${esc(vod.vod_id)}"` : ''} ${name ? `data-vod-name="${esc(name)}"` : ''}>
    <div class="poster-frame">
      <span class="poster-ph">${initial}</span>
      ${pic ? `<img class="poster-img" src="${pic}" loading="lazy" alt="${esc(name)}" referrerpolicy="no-referrer">` : ''}
      ${remarks ? `<span class="poster-badge">${esc(remarks)}</span>` : ''}
    </div>
    <div class="poster-name" title="${esc(name)}">${esc(name)}</div>
  </div>`;
}

/** Attach image error fallbacks after rendering html containing posterHtml(). */
export function wireImages(root = document) {
  $$('img.poster-img, img.detail-poster-img, img.mini-poster-img', root).forEach((img) => {
    if (img.dataset.wired) return;
    img.dataset.wired = '1';
    const fail = () => {
      img.classList.add('broken');
      img.parentElement && img.parentElement.classList.add('img-failed');
    };
    img.addEventListener('error', fail);
    if (img.complete && img.naturalWidth === 0) fail();
  });
}

export function toast(message, level = 'info', timeout = 3600) {
  const container = document.getElementById('toasts');
  if (!container) return;
  const el = document.createElement('div');
  el.className = `toast ${level || 'info'}`;
  const iconName = level === 'error' ? 'warning' : level === 'success' ? 'check' : 'info';
  el.innerHTML = `<span class="toast-icon">${icon(iconName, 18)}</span><span class="toast-text">${esc(message)}</span>`;
  container.appendChild(el);
  requestAnimationFrame(() => el.classList.add('show'));
  const remove = () => {
    el.classList.remove('show');
    setTimeout(() => el.remove(), 220);
  };
  el.addEventListener('click', remove);
  setTimeout(remove, timeout);
}

export function emptyState({ iconName = 'film', title = '暂无内容', text = '', actionHtml = '' } = {}) {
  return `<div class="empty-state">
    <div class="empty-icon">${icon(iconName, 34)}</div>
    <div class="empty-title">${esc(title)}</div>
    ${text ? `<div class="empty-text">${esc(text)}</div>` : ''}
    ${actionHtml ? `<div class="empty-action">${actionHtml}</div>` : ''}
  </div>`;
}

export function loadingBlock(text = '加载中…') {
  return `<div class="loading-block"><span class="spinner"></span><span>${esc(text)}</span></div>`;
}

export function skeletonGrid(count = 12) {
  return `<div class="poster-grid">${Array.from({ length: count }).map(() => '<div class="poster-card skeleton"><div class="poster-frame"></div><div class="poster-name sk-line"></div></div>').join('')}</div>`;
}

let modalStack = [];

export function openModal({ title = '', html = '', wide = false, className = '' } = {}) {
  const root = document.getElementById('modal-root');
  const backdrop = document.createElement('div');
  backdrop.className = 'modal-backdrop';
  backdrop.innerHTML = `<div class="modal ${wide ? 'wide' : ''} ${className}">
    <div class="modal-head">
      <div class="modal-title">${esc(title)}</div>
      <button class="icon-btn modal-close" type="button" aria-label="关闭">${icon('x', 20)}</button>
    </div>
    <div class="modal-body">${html}</div>
  </div>`;
  root.appendChild(backdrop);
  const close = () => {
    backdrop.classList.remove('show');
    const index = modalStack.indexOf(entry);
    if (index >= 0) modalStack.splice(index, 1);
    setTimeout(() => backdrop.remove(), 160);
    document.removeEventListener('keydown', onKey);
  };
  const onKey = (event) => {
    if (event.key === 'Escape' && modalStack[modalStack.length - 1] === entry) close();
  };
  const entry = { close, backdrop, body: backdrop.querySelector('.modal-body') };
  modalStack.push(entry);
  backdrop.querySelector('.modal-close').addEventListener('click', close);
  backdrop.addEventListener('mousedown', (event) => {
    if (event.target === backdrop) close();
  });
  document.addEventListener('keydown', onKey);
  requestAnimationFrame(() => backdrop.classList.add('show'));
  return entry;
}

export function confirmDialog({ title = '确认操作', message = '', okText = '确定', cancelText = '取消', danger = false } = {}) {
  return new Promise((resolve) => {
    const modal = openModal({
      title,
      html: `<div class="confirm-body"><p>${esc(message)}</p>
        <div class="modal-actions">
          <button class="btn ghost" data-act="cancel" type="button">${esc(cancelText)}</button>
          <button class="btn ${danger ? 'danger' : 'primary'}" data-act="ok" type="button">${esc(okText)}</button>
        </div></div>`,
    });
    let done = false;
    const finish = (value) => {
      if (done) return;
      done = true;
      modal.close();
      resolve(value);
    };
    modal.body.querySelector('[data-act="cancel"]').addEventListener('click', () => finish(false));
    modal.body.querySelector('[data-act="ok"]').addEventListener('click', () => finish(true));
    modal.backdrop.addEventListener('mousedown', (event) => { if (event.target === modal.backdrop) finish(false); });
  });
}

export function copyText(text) {
  if (navigator.clipboard && navigator.clipboard.writeText) {
    return navigator.clipboard.writeText(text).then(() => true).catch(() => false);
  }
  try {
    const input = document.createElement('textarea');
    input.value = text;
    input.style.position = 'fixed';
    input.style.opacity = '0';
    document.body.appendChild(input);
    input.select();
    const ok = document.execCommand('copy');
    input.remove();
    return Promise.resolve(ok);
  } catch (e) {
    return Promise.resolve(false);
  }
}

export function statusLabel(state) {
  switch (state) {
    case 'running': return '运行中';
    case 'idle': return '未启动';
    case 'downloading': return '下载校验文件';
    case 'verifying': return '校验脚本';
    case 'starting': return '启动运行时';
    case 'updating': return '检查更新';
    case 'error': return '出错';
    default: return state || '未知';
  }
}

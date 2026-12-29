import { get, post, put, postStream, connectEvents, watchWindow } from './api.js';
import { BrowserPlayer } from './browser-player.js';
import {
  esc, $, $$, on, icon, toast, posterHtml, wireImages, emptyState, loadingBlock, skeletonGrid,
  openModal, confirmDialog, copyText, fmtTime, fmtClock, fmtDate, statusLabel, debounce,
} from './ui.js';

// ------------------------------------------------------------------ state

const LS_SEARCH = 'picktv.searchHistory';

const S = {
  bootstrapped: false,
  version: '',
  dataDir: '',
  playbackMode: 'mpv',
  nodeRuntime: null,
  source: { status: { state: 'idle', stage: '', error: '', port: 0, id: '', url: '' }, activeId: '', sources: [], sites: [] },
  sitesVod: [],
  sitesLive: [],
  settings: null,
  mpv: { available: false, version: '', path: 'mpv', error: '' },
  player: null,
  party: { joined: false, participants: [], messages: [] },
  connected: true,
  ui: {
    route: { name: 'vod', params: {} },
    sel: { vodSite: '', liveSite: '' },
    vod: makeCatalogState(),
    live: makeCatalogState(),
    search: { key: '', quick: false, quickLookup: false, siteKey: '__all__', results: null, loading: false, error: '', progress: null, renderedSites: null, abort: null, history: loadSearchHistory(), seq: 0 },
    detail: { key: '', loading: false, data: null, error: '', flagIndex: 0, descOpen: false, busy: '', keeps: [], history: null, creatingParty: false },
    keeps: { items: null, loading: false, error: '' },
    history: { items: null, loading: false, error: '' },
    player: { renderedKey: '', progressDrag: false, volumeDrag: false, tracksSig: '', dmSig: '', stageKey: '', externalBase: null, autoExternalToken: '', forceBrowserToken: '' },
    party: { draftChat: '', busy: false, lastSig: '' },
    settings: { logsOpen: false, logs: '', saving: '' },
  },
};

function makeCatalogState() {
  return {
    siteKey: '', home: null, loading: false, error: '', view: 'home', tid: '', tidName: '',
    page: 1, pages: 1, filters: [], values: {}, list: [], catLoading: false, moreLoading: false, reqSeq: 0,
  };
}

function loadSearchHistory() {
  try {
    const raw = localStorage.getItem(LS_SEARCH);
    const list = raw ? JSON.parse(raw) : [];
    return Array.isArray(list) ? list.filter((item) => typeof item === 'string').slice(0, 12) : [];
  } catch (e) {
    return [];
  }
}

function saveSearchHistory(keyword) {
  const list = S.ui.search.history.filter((item) => item !== keyword);
  list.unshift(keyword);
  S.ui.search.history = list.slice(0, 12);
  try { localStorage.setItem(LS_SEARCH, JSON.stringify(S.ui.search.history)); } catch (e) { /* ignore */ }
}

const browserPlayer = new BrowserPlayer();

function syncBrowserPlayerPrefs() {
  browserPlayer.autoFullscreen = !!(S.settings && S.settings.playback && S.settings.playback.autoFullscreen);
}

/** Docker / 远程模式：设置页中的「外置 mpv 播放」开关（默认开启）。 */
function externalMpvEnabled() {
  const playback = S.settings && S.settings.playback;
  return !playback || playback.externalMpv !== false;
}

/** Docker / 远程模式：浏览器播放是否走服务端按需转码（默认开启）。 */
function serverTranscodeEnabled() {
  const playback = S.settings && S.settings.playback;
  return !playback || playback.serverTranscode !== false;
}

/**
 * 外置 mpv 播放模式（开关开启 + 手机/平板浏览器）：
 * 起播/切集直接交给外置 App，不再挂载浏览器 <video> 解码；返回网页后停在外置待机覆盖层。
 * 桌面浏览器无法唤起外置 App，仍回退浏览器解码。
 */
function shouldUseExternalOnly() {
  if (S.playbackMode !== 'browser' || !externalMpvEnabled()) return false;
  const platform = detectClientPlatform();
  return platform === 'android' || platform === 'ios';
}

/** 当前播放器是否处于「仅外置 mpv」模式（用户临时选择浏览器播放的本集除外）。 */
function isExternalOnlyPlayer(player) {
  return !!(player && player.headless && player.playToken
    && S.ui.player.forceBrowserToken !== player.playToken
    && shouldUseExternalOnly());
}

/** 外置 mpv 播放期间的本地时钟：服务端不再收到浏览器上报，界面按起播位置 + 墙钟外推进度。 */
function syncExternalClock(state) {
  const ext = state && state.external && state.external.active ? state.external : null;
  if (!ext) {
    S.ui.player.externalBase = null;
    return;
  }
  const prev = S.ui.player.externalBase;
  if (!prev || prev.since !== ext.since || prev.target !== ext.target) {
    S.ui.player.externalBase = {
      since: ext.since,
      target: ext.target,
      at: Date.now(),
      positionMs: Math.max(0, Number(ext.startPositionMs) || 0),
      speed: Number(state.speed) > 0 ? Number(state.speed) : 1,
      durationMs: Math.max(0, Number(state.durationMs) || 0),
    };
  } else {
    prev.speed = Number(state.speed) > 0 ? Number(state.speed) : 1;
    const durationMs = Number(state.durationMs) || 0;
    if (durationMs > 0) prev.durationMs = durationMs;
  }
}

function tickExternalPosition() {
  const player = S.player;
  const base = S.ui.player.externalBase;
  if (!player || !player.external || !player.external.active || !base) return;
  const elapsed = Math.max(0, Date.now() - base.at);
  let positionMs = base.positionMs + elapsed * (base.speed || 1);
  if (player.durationMs > 0) positionMs = Math.min(positionMs, player.durationMs);
  else if (base.durationMs > 0) positionMs = Math.min(positionMs, base.durationMs);
  player.positionMs = Math.max(0, Math.round(positionMs));
  updatePlayerBar();
  if (S.ui.route.name === 'player') updatePlayerDynamic();
}

/** 统一的播放器状态入口：同步 S.player 并驱动浏览器本地播放器（mpv 模式下为空操作）。 */
function applyPlayerState(state, opts) {
  if (!state || typeof state !== 'object') return;
  const prevPlayer = S.player;
  S.player = state;
  if (state.playbackMode) S.playbackMode = state.playbackMode;
  syncExternalClock(state);
  syncBrowserPlayerPrefs();
  if (isExternalOnlyPlayer(state)) {
    // 外置模式：绝不启动浏览器本地解码（外置进行中由覆盖层接管，待机时停在覆盖层）
    browserPlayer.suspendLocal();
    browserPlayer.currentState = state;
  } else {
    browserPlayer.sync(state, opts || {});
  }
  if (state.status === 'error' && prevPlayer && prevPlayer.playToken
      && prevPlayer.playToken === state.playToken && prevPlayer.status !== 'error'
      && sourcePromptErrorToken !== state.playToken) {
    const media = state.media || {};
    if (media.siteKey && media.siteKey !== '__direct__') {
      sourcePromptErrorToken = state.playToken;
      promptSearchOtherSource(media.vodName || media.title || '', {
        title: '播放出错',
        reason: state.error || '播放失败',
        force: true,
      }).catch(() => {});
    }
  }
}

/** 合并弹幕状态（这些接口只返回 danmaku 状态），保持播放器 DOM 不重绘、视频不中断。 */
function mergeDanmakuState(danmakuState) {
  if (!S.player || !danmakuState) return;
  applyPlayerState(Object.assign({}, S.player, { danmaku: danmakuState }));
  updatePlayerBar();
  if (S.ui.route.name === 'player') updatePlayerDynamic();
}

browserPlayer.onServerState = (state) => {
  if (!state || !state.headless) return;
  applyPlayerState(state);
  updatePlayerBar();
  if (S.ui.route.name === 'player') {
    if (S.ui.player.renderedKey && S.ui.player.renderedKey !== mediaIdentity(S.player)) renderPlayer();
    else updatePlayerDynamic();
  }
};

browserPlayer.onProgress = (patch) => {
  if (!S.player || !S.player.headless || !patch || patch.playToken !== S.player.playToken) return;
  S.player.positionMs = patch.positionMs;
  if (patch.durationMs > 0) S.player.durationMs = patch.durationMs;
  updatePlayerBar();
  if (S.ui.route.name === 'player') {
    if (S.ui.player.renderedKey && S.ui.player.renderedKey !== mediaIdentity(S.player)) renderPlayer();
    else updatePlayerDynamic();
  }
};

// 浏览器模式起播自动全屏：进入本地全屏后把状态同步给服务端，让播放条/遥控器保持一致。
browserPlayer.onAutoFullscreen = () => {
  if (S.party && S.party.joined && !S.party.canControl) return;
  post('/api/player/fullscreen', { fullscreen: true }, { timeout: 15000 }).catch(() => {});
};

function hasRunningSource() {
  return S.source && S.source.status && S.source.status.state === 'running';
}

function applySourceState(data) {
  if (!data) return;
  S.source = data;
  const sites = (data.sites || []).filter((site) => site.enabled !== 0 && !site.hide);
  S.sitesVod = sites.filter((site) => site.kind !== 'live');
  S.sitesLive = sites.filter((site) => site.kind === 'live');
  const savedUi = (S.settings && S.settings.ui) || {};
  if (!S.sitesVod.some((site) => site.key === S.ui.sel.vodSite)) {
    S.ui.sel.vodSite = S.sitesVod.some((site) => site.key === savedUi.vodSite) ? savedUi.vodSite : (S.sitesVod[0] ? S.sitesVod[0].key : '');
  }
  if (!S.sitesLive.some((site) => site.key === S.ui.sel.liveSite)) {
    S.ui.sel.liveSite = S.sitesLive.some((site) => site.key === savedUi.liveSite) ? savedUi.liveSite : (S.sitesLive[0] ? S.sitesLive[0].key : '');
  }
  updateSourceChip();
}

function sourceSignature(src) {
  if (!src) return '';
  return JSON.stringify([
    src.activeId || '', src.status.state, src.status.error || '', src.status.stage || '', src.status.port || 0,
    (src.sites || []).map((site) => site.key).join(','),
  ]);
}

function applyBootstrap(data) {
  S.version = data.version || '';
  S.dataDir = data.dataDir || S.dataDir || '';
  S.nodeRuntime = data.nodeRuntime || S.nodeRuntime;
  S.settings = data.settings || S.settings;
  S.mpv = data.mpv || S.mpv;
  S.playbackMode = data.playbackMode || S.playbackMode;
  // 首次加载页面时恢复已有播放状态，不应触发自动全屏
  if (data.player) applyPlayerState(data.player, { autoFullscreen: false });
  S.party = data.party || S.party;
  applySourceState(data.source);
}

function applyProfileFromSettings(settings) {
  if (!settings) return;
  S.settings = settings;
}

// ------------------------------------------------------------------ shell

const NAV_ITEMS = [
  ['vod', '点播', 'film'],
  ['live', '直播', 'live'],
  ['search', '搜索', 'search'],
  ['keeps', '收藏', 'star'],
  ['history', '历史', 'clock'],
  ['party', '一起看', 'users'],
  ['settings', '设置', 'settings'],
];

const ROUTE_TITLES = {
  vod: '点播', live: '直播', search: '搜索', keeps: '我的收藏', history: '观看历史',
  party: '一起看', settings: '设置', detail: '影片详情', player: '正在播放',
};

function buildShell() {
  const nav = $('#nav');
  nav.innerHTML = NAV_ITEMS.map(([name, label, iconName]) => (
    `<a class="nav-item" href="#/${name}" data-nav="${name}">${icon(iconName, 21)}<span>${label}</span></a>`
  )).join('');
  $('#source-chip').innerHTML = `${icon('folder', 16)}<span class="source-chip-text">加载中…</span>`;
  $('#source-chip').addEventListener('click', () => {
    if (!hasRunningSource() && S.ui.route.name !== 'vod') navigate('#/vod');
    else navigate('#/settings');
  });
  $('#btn-direct').innerHTML = `${icon('link', 17)}<span>打开链接</span>`;
  $('#btn-direct').addEventListener('click', openDirectModal);
  $('#btn-config-center').innerHTML = `${icon('globe', 17)}<span>配置中心</span>`;
  $('#btn-config-center').addEventListener('click', openConfigCenterModal);
  $('#btn-refresh').innerHTML = icon('refresh', 18);
  $('#btn-refresh').addEventListener('click', refreshCurrent);
  $('#btn-party-chip').addEventListener('click', () => navigate('#/party'));
  const backBtn = $('#btn-back');
  if (backBtn) {
    backBtn.innerHTML = icon('chevronLeft', 22);
    backBtn.addEventListener('click', goBack);
  }
  buildPlayerBar();
  updatePartyChip();
  updateConnIndicator();
}

// ------------------------------------------------------------------ theme

const THEME_VALUES = ['system', 'light', 'dark'];
const THEME_META = {
  system: { icon: 'monitor', label: '跟随系统' },
  light: { icon: 'sun', label: '亮色' },
  dark: { icon: 'moon', label: '深色' },
};

function systemPrefersLight() {
  return !!(window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches);
}

function currentThemePref() {
  const t = S.settings && S.settings.ui && S.settings.ui.theme;
  return THEME_VALUES.includes(t) ? t : 'system';
}

function resolvedTheme() {
  const pref = currentThemePref();
  return pref === 'system' ? (systemPrefersLight() ? 'light' : 'dark') : pref;
}

function applyTheme() {
  const resolved = resolvedTheme();
  const root = document.documentElement;
  root.dataset.theme = resolved;
  root.style.colorScheme = resolved;
  try { localStorage.setItem('picktv.theme', currentThemePref()); } catch (e) { /* ignore */ }
  const meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.content = resolved === 'light' ? '#f2f6fb' : '#0a0f1c';
  updateThemeButton();
}

function updateThemeButton() {
  const btn = $('#btn-theme');
  if (!btn) return;
  const pref = currentThemePref();
  const meta = THEME_META[pref];
  const resolved = resolvedTheme();
  btn.innerHTML = icon(meta.icon, 18);
  btn.title = `界面主题：${meta.label}${pref === 'system' ? `（当前${resolved === 'light' ? '亮色' : '深色'}）` : ''}，点击切换`;
}

async function cycleTheme() {
  const pref = currentThemePref();
  const next = THEME_VALUES[(THEME_VALUES.indexOf(pref) + 1) % THEME_VALUES.length];
  try {
    const res = await put('/api/settings', { ui: { theme: next } });
    if (res.settings) S.settings = res.settings;
    applyTheme();
    toast(`界面主题：${THEME_META[next].label}`, 'success', 1600);
  } catch (error) {
    toast(error.message || '切换主题失败', 'error');
  }
}

function initThemeWatcher() {
  if (window.matchMedia) {
    const mq = window.matchMedia('(prefers-color-scheme: light)');
    const onChange = () => { if (currentThemePref() === 'system') applyTheme(); };
    if (mq.addEventListener) mq.addEventListener('change', onChange);
    else if (mq.addListener) mq.addListener(onChange);
  }
  const btn = $('#btn-theme');
  if (btn) btn.addEventListener('click', cycleTheme);
}

function setActiveNav(name) {
  $$('.nav-item').forEach((node) => {
    node.classList.toggle('active', node.dataset.nav === name || (name === 'detail' && node.dataset.nav === 'vod') || (name === 'player' && node.dataset.nav === 'vod'));
  });
  $('#topbar-title').textContent = ROUTE_TITLES[name] || 'PickTV';
  // 供移动端样式判断是否显示顶栏返回键、隐藏播放页的迷你播放条等。
  document.body.dataset.route = name || '';
}

function goBack() {
  const route = S.ui.route.name;
  if (route === 'player') {
    const media = S.player && S.player.media;
    if (media && media.siteKey && media.vodId && media.siteKey !== '__direct__') {
      openDetailRoute(media.siteKey, media.vodId);
      return;
    }
  }
  if (history.length > 1) history.back();
  else navigate('#/vod');
}

function updateConnIndicator() {
  const el = $('#conn-indicator');
  if (!el) return;
  el.innerHTML = `<span class="dot ${S.connected ? 'ok' : 'warn'}"></span><span>${S.connected ? '实时连接' : '重连中…'}</span>`;
  el.title = S.connected ? '已连接本地服务（SSE 实时同步）' : '与本地服务的实时连接已断开，正在自动重连';
}

function updatePartyChip() {
  const btn = $('#btn-party-chip');
  if (!btn) return;
  const p = S.party || {};
  if (p.joined) {
    btn.classList.add('active');
    btn.innerHTML = `${icon('users', 16)}<span>房间 ${esc(p.roomCode)}${p.isHost ? ' · 房主' : p.isController ? ' · 同步' : ''}</span>`;
  } else {
    btn.classList.remove('active');
    btn.innerHTML = `${icon('users', 16)}<span>一起看</span>`;
  }
}

function updateSourceChip() {
  const el = $('#source-chip');
  if (!el) return;
  const st = S.source.status || {};
  const state = st.state || 'idle';
  const label = statusLabel(state);
  let detail = '';
  if (state === 'running') {
    try { detail = new URL(st.url).hostname; } catch (e) { detail = ''; }
  } else if (state === 'error') detail = '点此查看';
  el.innerHTML = `<span class="dot ${state === 'running' ? 'ok' : state === 'error' ? 'err' : 'warn'}"></span>${icon('folder', 15)}<span class="source-chip-text">${esc(detail || label)}</span>`;
  el.title = state === 'error' ? `视频源出错：${st.error || ''}` : `视频源：${st.url || '未配置'}（${label}）`;
}

// ------------------------------------------------------------------ router

function parseHash() {
  const raw = (location.hash || '#/vod').replace(/^#/, '');
  const [pathPart, queryPart] = raw.split('?');
  const name = pathPart.replace(/^\/+|\/+$/g, '') || 'vod';
  const params = {};
  new URLSearchParams(queryPart || '').forEach((value, key) => { params[key] = value; });
  return { name, params };
}

function navigate(hash) {
  if (location.hash === hash) renderRoute();
  else location.hash = hash;
}

function onHashChange() {
  const previous = S.ui.route.name;
  S.ui.route = parseHash();
  if (S.ui.route.name !== 'player') S.ui.player.progressDrag = false;
  if (previous !== S.ui.route.name) {
    // reset transient per-view state where needed
  }
  renderRoute();
  const view = $('#view');
  if (view) view.scrollTop = 0;
}

function renderRoute() {
  const route = S.ui.route;
  setActiveNav(route.name);
  // 任何页面重绘前先把浏览器播放器节点收回隐藏宿主，避免“正在播放”节点被 innerHTML 丢弃；
  // 进入播放页时 renderPlayer 会把它重新挂到可视化舞台。
  browserPlayer.mountHidden();
  const view = $('#view');
  switch (route.name) {
    case 'vod': enterCatalog('vod'); break;
    case 'live': enterCatalog('live'); break;
    case 'search': renderSearch(); maybeAutoSearch(); break;
    case 'keeps': loadKeepsAndRender(); break;
    case 'history': loadHistoryAndRender(); break;
    case 'party': renderParty(); break;
    case 'settings': renderSettings(); break;
    case 'detail': openDetail(route.params.site || '', route.params.id || ''); break;
    case 'player': renderPlayer(); break;
    default: navigate('#/vod'); break;
  }
}

async function refreshCurrent() {
  const route = S.ui.route;
  switch (route.name) {
    case 'vod':
    case 'live': {
      const kind = route.name;
      const st = S.ui[kind];
      if (st.view === 'category' && st.tid) loadCategory(kind, st.page, { reset: true });
      else loadCatalogHome(kind, { force: true });
      break;
    }
    case 'search':
      if (S.ui.search.key) runSearch(S.ui.search.key, { keepInput: true });
      break;
    case 'keeps': loadKeepsAndRender(); break;
    case 'history': loadHistoryAndRender(); break;
    case 'detail': openDetail(route.params.site || '', route.params.id || '', { force: true }); break;
    case 'party': renderParty(); break;
    case 'settings': renderSettings(); break;
    case 'player': renderPlayer(); break;
    default: break;
  }
}

// ------------------------------------------------------------------ onboarding / source helpers

function sourceProgressHtml() {
  const st = S.source.status || {};
  const state = st.state;
  if (state === 'downloading' || state === 'verifying' || state === 'starting' || state === 'updating') {
    const stage = st.stage || statusLabel(state);
    return `<div class="source-progress"><span class="spinner"></span><div><div class="source-progress-title">${esc(stage)}</div><div class="source-progress-url">${esc(st.url || '')}</div></div></div>`;
  }
  return '';
}

function sourceErrorHtml() {
  const st = S.source.status || {};
  if (st.state !== 'error') return '';
  return `<div class="source-error">
    <div class="source-error-title">${icon('warning', 18)} 点播源启动失败</div>
    <div class="source-error-text">${esc(st.error || '未知错误')}</div>
    <div class="source-error-url">${esc(st.url || '')}</div>
    <div class="source-error-actions">
      <button class="btn primary small js-source-retry" type="button">${icon('refresh', 15)} 重试</button>
      <button class="btn ghost small js-source-remove" type="button" data-id="${esc(st.id || '')}">${icon('trash', 15)} 移除该源</button>
    </div>
  </div>`;
}

function sourceFormHtml(prefix = 'onboard') {
  return `<div class="source-form">
    <label class="field-label" for="${prefix}-url">Node 点播源地址（.js.md5）</label>
    <div class="input-row">
      <input class="input" id="${prefix}-url" type="url" spellcheck="false" placeholder="https://example.com/cat/index.js.md5" autocomplete="off">
    </div>
    <label class="check-row"><input type="checkbox" id="${prefix}-trust"><span>我确认信任该 Node 点播源，并了解它会在内置 Node.js 18 中执行 JavaScript 脚本</span></label>
    <div class="form-actions">
      <button class="btn primary js-source-add" id="${prefix}-add" type="button" data-prefix="${prefix}">${icon('plus', 16)} 添加并启动</button>
      <span class="hint">仅支持以 <code>.js.md5</code> 结尾的 Node 点播源</span>
    </div>
  </div>`;
}

function onboardingHtml() {
  const st = S.source.status || {};
  const browserMode = S.playbackMode === 'browser';
  const sources = S.source.sources || [];
  const savedList = sources.length ? `<div class="saved-sources">
    <div class="section-subtitle">已保存的源</div>
    ${sources.map((item) => `<div class="saved-source-row">
      <div class="saved-source-info"><span class="saved-source-url" title="${esc(item.url)}">${esc(item.url)}</span><span class="muted small">${item.id === S.source.activeId ? '当前源' : ''}</span></div>
      <div class="saved-source-actions">
        ${item.id === S.source.activeId ? '' : `<button class="btn ghost small js-source-activate" type="button" data-id="${esc(item.id)}">启动</button>`}
        <button class="btn ghost small danger-text js-source-remove" type="button" data-id="${esc(item.id)}">删除</button>
      </div>
    </div>`).join('')}
  </div>` : '';
  return `<div class="onboarding">
    <div class="onboarding-hero">
      <div class="onboarding-logo">${icon('play', 34)}</div>
      <h1>PickTV <span>WebUI</span></h1>
      <p class="onboarding-sub">${browserMode ? 'Docker / 远程模式 · 浏览器本地解码 · 服务端解析与弹幕匹配' : 'Linux 原生网页界面 · 本机 mpv 播放 · 10bit / HDR 原生支持'}</p>
      <div class="feature-pills">
        <span class="pill">${icon('folder', 14)} 仅支持 .js.md5 Node 源</span>
        <span class="pill">${icon('screen', 14)} ${browserMode ? '浏览器本地解码视频' : 'mpv 原生解码 10bit'}</span>
        <span class="pill">${icon('users', 14)} 一起看同步</span>
      </div>
    </div>
    <div class="card onboarding-card">
      <div class="card-title">添加 Node 点播源</div>
      <p class="card-desc">输入一个以 <code>.js.md5</code> 结尾的源地址。WebUI 会下载校验文件、核对 MD5 后在内置 Node.js 18 中运行它，所有站点、搜索、播放解析与弹幕都由该源提供。</p>
      ${sourceProgressHtml()}
      ${sourceErrorHtml()}
      ${savedList}
      ${sourceFormHtml('onboard')}
      <div class="onboarding-note">${icon('info', 15)} <span>${browserMode
        ? '安全提示：Node 点播源是会在服务端（Docker 容器/主机）执行的 JavaScript 脚本，请只添加可信来源。浏览器播放时服务端默认按需转码为 H.264/AAC HLS（VAAPI/CPU + 完整原片时长进度条），也可在设置中关闭转码或改交外置 mpv 播放。'
        : '安全提示：Node 点播源是会在本机执行的 JavaScript 脚本，请只添加可信来源。播放画面由本机 <code>mpv</code> 原生窗口渲染，可正常播放 Linux 下 Chromium/Android 容器难以处理的 10bit HEVC 视频。'}</span></div>
    </div>
  </div>`;
}

function wireSourceForm(root, prefix) {
  const addBtn = $(`#${prefix}-add`, root) || $(`.js-source-add[data-prefix="${prefix}"]`, root);
  const urlInput = $(`#${prefix}-url`, root);
  const trustInput = $(`#${prefix}-trust`, root);
  if (addBtn) {
    addBtn.addEventListener('click', async () => {
      const url = (urlInput && urlInput.value || '').trim();
      if (!url) { toast('请输入 Node 点播源地址', 'error'); urlInput && urlInput.focus(); return; }
      if (!/\.js\.md5(\?|#|$)/i.test(url)) { toast('点播源地址需以 .js.md5 结尾', 'error'); urlInput && urlInput.focus(); return; }
      if (!trustInput || !trustInput.checked) { toast('请先勾选确认信任该 Node 点播源', 'error'); return; }
      const original = addBtn.innerHTML;
      addBtn.disabled = true;
      addBtn.innerHTML = `<span class="spinner small"></span> 正在下载并启动…`;
      try {
        const state = await post('/api/sources', { url, trust: true }, { timeout: 180000 });
        applySourceState(state);
        if (urlInput) urlInput.value = '';
        if (trustInput) trustInput.checked = false;
        toast('点播源已启动', 'success');
        handleSourceActivated();
      } catch (error) {
        toast(error.message || '添加失败', 'error');
        try {
          const latest = await get('/api/sources');
          applySourceState(latest);
          rerenderSourceArea();
        } catch (e) { /* ignore */ }
      } finally {
        addBtn.disabled = false;
        addBtn.innerHTML = original;
      }
    });
  }
}

function wireSourceActions(root) {
  $$('.js-source-retry', root).forEach((btn) => {
    btn.addEventListener('click', async () => {
      btn.disabled = true;
      try {
        const id = S.source.activeId;
        let state;
        if (S.source.sources && S.source.sources.some((s) => s.id === id)) {
          state = await post('/api/source/restart', {}, { timeout: 120000 });
        } else {
          state = await post('/api/sources/activate', { id }, { timeout: 120000 });
        }
        applySourceState(state);
        toast('点播源已重新启动', 'success');
        handleSourceActivated();
      } catch (error) {
        toast(error.message || '重试失败', 'error');
        try { applySourceState(await get('/api/sources')); } catch (e) { /* ignore */ }
        rerenderSourceArea();
      }
    });
  });
  $$('.js-source-remove', root).forEach((btn) => {
    btn.addEventListener('click', async () => {
      const id = btn.dataset.id || S.source.activeId;
      if (!id) return;
      const ok = await confirmDialog({ title: '移除点播源', message: '确定移除这个 Node 点播源吗？已缓存的脚本与站点数据可稍后重新添加。', okText: '移除', danger: true });
      if (!ok) return;
      try {
        const state = await post('/api/sources/remove', { id });
        applySourceState(state);
        toast('已移除点播源', 'success');
        rerenderSourceArea();
        if (S.ui.route.name === 'vod' || S.ui.route.name === 'live') renderRoute();
      } catch (error) {
        toast(error.message || '移除失败', 'error');
      }
    });
  });
  $$('.js-source-activate', root).forEach((btn) => {
    btn.addEventListener('click', async () => {
      btn.disabled = true;
      try {
        const state = await post('/api/sources/activate', { id: btn.dataset.id }, { timeout: 180000 });
        applySourceState(state);
        toast('点播源已启动', 'success');
        handleSourceActivated();
      } catch (error) {
        toast(error.message || '启动失败', 'error');
        try { applySourceState(await get('/api/sources')); } catch (e) { /* ignore */ }
        rerenderSourceArea();
      }
    });
  });
}

function wireOnboarding(root) {
  wireSourceForm(root, 'onboard');
  wireSourceActions(root);
}

function rerenderSourceArea() {
  const route = S.ui.route.name;
  if (route === 'vod' || route === 'live') {
    renderCatalog(route);
  } else if (route === 'settings') {
    const holder = $('#settings-source-card');
    if (holder) {
      holder.innerHTML = settingsSourceCardHtml();
      wireSettingsSourceCard(holder);
    }
  } else if (route === 'party' || route === 'player') {
    // keep current view; shell chip already updated
  }
}

function handleSourceActivated() {
  resetCatalog('vod');
  resetCatalog('live');
  const route = S.ui.route.name;
  if (route === 'vod' || route === 'live') {
    enterCatalog(route);
  } else if (route === 'settings') {
    rerenderSourceArea();
  }
  updateSourceChip();
}

// ------------------------------------------------------------------ catalog (vod / live)

function resetCatalog(kind) {
  const old = S.ui[kind];
  S.ui[kind] = makeCatalogState();
  S.ui[kind].reqSeq = (old.reqSeq || 0) + 1;
  S.ui[kind].siteKey = S.ui.sel[kind === 'live' ? 'liveSite' : 'vodSite'] || '';
}

function enterCatalog(kind) {
  const view = $('#view');
  if (!hasRunningSource()) {
    if (kind === 'vod' || !(S.source.sources || []).length) {
      view.innerHTML = onboardingHtml();
      wireOnboarding(view);
    } else {
      view.innerHTML = emptyState({ iconName: kind === 'live' ? 'live' : 'film', title: '请先启用点播源', text: '启用 .js.md5 点播源后即可浏览直播站点', actionHtml: `<button class="btn primary js-go-settings" type="button">前往设置</button>` });
      on('.js-go-settings', 'click', () => navigate('#/settings'), view);
    }
    return;
  }
  const sites = kind === 'live' ? S.sitesLive : S.sitesVod;
  if (!sites.length) {
    view.innerHTML = `<div class="page">${siteChipsHtml(kind)}
      ${emptyState({ iconName: kind === 'live' ? 'live' : 'film', title: kind === 'live' ? '当前源没有直播站点' : '当前源没有点播站点', text: kind === 'live' ? '配置中名称含有「直播」或斗鱼/虎牙的站点会显示在这里。' : '请检查点播源配置或切换其他源。' })}</div>`;
    wireSiteChips(kind);
    return;
  }
  const activeKey = kind === 'live' ? 'liveSite' : 'vodSite';
  if (!S.ui.sel[activeKey] || !sites.some((site) => site.key === S.ui.sel[activeKey])) {
    S.ui.sel[activeKey] = sites[0].key;
  }
  const st = S.ui[kind];
  if (!st.home || st.siteKey !== S.ui.sel[activeKey]) {
    loadCatalogHome(kind);
    return;
  }
  renderCatalog(kind);
}

function siteChipsHtml(kind) {
  const sites = kind === 'live' ? S.sitesLive : S.sitesVod;
  const activeKey = kind === 'live' ? 'liveSite' : 'vodSite';
  const current = S.ui.sel[activeKey];
  return `<div class="site-bar">
    <div class="site-chips" role="tablist">
      ${sites.map((site) => `<button class="site-chip ${site.key === current ? 'active' : ''}" type="button" data-site-chip="${esc(site.key)}">${esc(site.name)}</button>`).join('')}
    </div>
    <div class="site-count muted">${sites.length} 个${kind === 'live' ? '直播' : '点播'}站点</div>
  </div>`;
}

function wireSiteChips(kind) {
  const view = $('#view');
  $$('.site-chip', view).forEach((chip) => {
    chip.addEventListener('click', () => {
      const key = chip.dataset.siteChip;
      if (key === S.ui.sel[kind === 'live' ? 'liveSite' : 'vodSite']) return;
      S.ui[kind === 'live' ? 'liveSite' : 'vodSite'] = key;
      resetCatalog(kind);
      put('/api/settings', { ui: kind === 'live' ? { liveSite: key } : { vodSite: key } })
        .then((res) => { if (res && res.settings) S.settings = res.settings; })
        .catch(() => {});
      loadCatalogHome(kind);
    });
  });
}

function catalogClasses(st) {
  return (st.home && st.home.classes) || [];
}

async function loadCatalogHome(kind, { force = false } = {}) {
  const st = S.ui[kind];
  const siteKey = S.ui.sel[kind === 'live' ? 'liveSite' : 'vodSite'];
  if (!siteKey) { renderCatalog(kind); return; }
  if (!force && st.home && st.siteKey === siteKey && !st.error) { renderCatalog(kind); return; }
  st.siteKey = siteKey;
  const seq = ++st.reqSeq;
  st.loading = true;
  st.error = '';
  st.home = null;
  st.list = [];
  st.view = 'home';
  st.tid = '';
  st.tidName = '';
  st.filters = [];
  st.values = {};
  st.page = 1;
  st.pages = 1;
  if (S.ui.route.name === kind) renderCatalog(kind);
  try {
    const data = await post('/api/home', { siteKey, filter: true });
    if (seq !== st.reqSeq) return;
    st.home = data;
    st.classes = data.classes || [];
    st.filtersMap = data.filters || {};
    st.list = data.list || [];
    st.loading = false;
    st.error = '';
    // Some sites (especially live sites) return only categories on home — open the first category automatically.
    if (!st.list.length && st.classes.length) {
      openCategory(kind, st.classes[0]);
      return;
    }
  } catch (error) {
    if (seq !== st.reqSeq) return;
    st.loading = false;
    st.error = error.message || '加载失败';
  }
  if (S.ui.route.name === kind) renderCatalog(kind);
}

function categoryExtend(st) {
  const extend = {};
  for (const [key, value] of Object.entries(st.values || {})) {
    if (value !== '' && value !== undefined && value !== null) extend[key] = value;
  }
  return extend;
}

function openCategory(kind, cls) {
  const st = S.ui[kind];
  st.view = 'category';
  st.tid = cls.id;
  st.tidName = cls.name;
  st.values = {};
  st.filters = (st.home && st.home.filters && st.home.filters[cls.id]) || [];
  st.list = [];
  st.page = 1;
  st.pages = 1;
  st.error = '';
  loadCategory(kind, 1, { reset: true });
}

async function loadCategory(kind, page, { append = false } = {}) {
  const st = S.ui[kind];
  const siteKey = S.ui.sel[kind === 'live' ? 'liveSite' : 'vodSite'];
  if (!siteKey || !st.tid) return;
  const seq = ++st.reqSeq;
  const extend = categoryExtend(st);
  if (append) st.moreLoading = true;
  else { st.catLoading = true; st.error = ''; }
  if (S.ui.route.name === kind) renderCatalog(kind);
  try {
    const data = await post('/api/category', {
      siteKey, tid: st.tid, page, filter: Object.keys(extend).length > 0, extend,
    });
    if (seq !== st.reqSeq) return;
    if (append) st.list = st.list.concat(data.list || []);
    else {
      st.list = data.list || [];
      st.pages = data.pagecount || 1;
    }
    st.page = data.page || page;
    if (data.pagecount) st.pages = data.pagecount;
    st.error = '';
  } catch (error) {
    if (seq !== st.reqSeq) return;
    if (append) toast(error.message || '加载更多失败', 'error');
    else st.error = error.message || '加载失败';
  } finally {
    if (seq === st.reqSeq) {
      st.catLoading = false;
      st.moreLoading = false;
      if (S.ui.route.name === kind) renderCatalog(kind);
    }
  }
}

function catalogFiltersHtml(kind) {
  const st = S.ui[kind];
  if (st.view !== 'category' || !st.filters || !st.filters.length) return '';
  const groups = st.filters.map((group) => {
    const options = (group.value || []).map((opt) => `<option value="${esc(opt.v)}" ${String(st.values[group.key] || '') === String(opt.v) ? 'selected' : ''}>${esc(opt.n)}</option>`).join('');
    return `<label class="filter-group"><span>${esc(group.name)}</span><select class="select small filter-select" data-filter-key="${esc(group.key)}"><option value="">全部</option>${options}</select></label>`;
  }).join('');
  return `<div class="filter-bar">${groups}${Object.values(st.values).some((v) => v) ? '<button class="btn ghost small js-filter-clear" type="button">重置筛选</button>' : ''}</div>`;
}

function pagerHtml(kind) {
  const st = S.ui[kind];
  if (st.view !== 'category' || st.catLoading) return '';
  const pages = st.pages || 1;
  if (pages <= 1) return '';
  if (pages > 5000) {
    return `<div class="pager"><button class="btn ghost js-load-more" type="button" ${st.moreLoading ? 'disabled' : ''}>${st.moreLoading ? '加载中…' : '加载更多'}</button></div>`;
  }
  return `<div class="pager">
    <button class="btn ghost small js-page-prev" type="button" ${st.page <= 1 ? 'disabled' : ''}>${icon('chevronLeft', 16)} 上一页</button>
    <span class="pager-info">第 ${st.page} / ${pages} 页</span>
    <button class="btn ghost small js-page-next" type="button" ${st.page >= pages ? 'disabled' : ''}>下一页 ${icon('chevronRight', 16)}</button>
  </div>`;
}

function gridHtml(list, siteKey, kind) {
  if (!list || !list.length) return '';
  return `<div class="poster-grid ${kind === 'live' ? 'live-grid' : ''}" data-site-key="${esc(siteKey)}">
    ${list.map((item) => posterHtml(item, { wide: kind === 'live' })).join('')}
  </div>`;
}

function renderCatalog(kind) {
  const view = $('#view');
  if (!view) return;
  if (!hasRunningSource()) { enterCatalog(kind); return; }
  const st = S.ui[kind];
  const sites = kind === 'live' ? S.sitesLive : S.sitesVod;
  if (!sites.length) { enterCatalog(kind); return; }
  const siteKey = S.ui.sel[kind === 'live' ? 'liveSite' : 'vodSite'] || st.siteKey;
  const site = sites.find((item) => item.key === siteKey) || sites[0];
  const head = siteChipsHtml(kind);
  let body = '';
  if (st.loading && !st.home) {
    body = `<div class="catalog-status"><span class="spinner"></span> 正在加载「${esc(site ? site.name : '')}」…</div>${skeletonGrid(12)}`;
  } else if (st.error && !st.catLoading) {
    body = `<div class="error-banner"><div class="error-banner-icon">${icon('warning', 20)}</div><div class="error-banner-body"><div class="error-banner-title">加载失败</div><div class="error-banner-text">${esc(st.error)}</div></div><button class="btn ghost small js-retry-home" type="button">${icon('refresh', 15)} 重试</button></div>`;
  } else {
    const classes = catalogClasses(st);
    const tabsHtml = `<div class="class-tabs">
      <button class="class-tab ${st.view === 'home' ? 'active' : ''}" type="button" data-class-id="">首页推荐</button>
      ${classes.map((cls) => `<button class="class-tab ${st.view === 'category' && st.tid === cls.id ? 'active' : ''}" type="button" data-class-id="${esc(cls.id)}" data-class-name="${esc(cls.name)}">${esc(cls.name)}</button>`).join('')}
    </div>`;
    if (st.view === 'home') {
      body = `${tabsHtml}<div class="catalog-section-title">${esc(site ? site.name : '')} · 推荐</div>${st.list.length ? gridHtml(st.list, siteKey, kind) : emptyState({ iconName: 'film', title: '暂无推荐内容', text: '该站点首页没有返回影片，试试上方的分类，或换一个站点。' })}`;
    } else {
      body = `${tabsHtml}
        <div class="category-head"><div class="catalog-section-title">${esc(st.tidName || '分类')}</div>${catalogFiltersHtml(kind)}</div>
        ${st.catLoading ? `<div class="catalog-status"><span class="spinner"></span> 正在加载分类…</div>${skeletonGrid(8)}` : ''}
        ${!st.catLoading && st.error ? `<div class="error-banner"><div class="error-banner-icon">${icon('warning', 20)}</div><div class="error-banner-body"><div class="error-banner-title">分类加载失败</div><div class="error-banner-text">${esc(st.error)}</div></div><button class="btn ghost small js-retry-category" type="button">${icon('refresh', 15)} 重试</button></div>` : ''}
        ${!st.catLoading && !st.error ? (st.list.length ? gridHtml(st.list, siteKey, kind) : emptyState({ iconName: 'film', title: '该分类暂无内容', text: '可以调整筛选条件或切换其他分类。' })) : ''}
        ${!st.catLoading && !st.error ? pagerHtml(kind) : ''}`;
    }
  }
  view.innerHTML = `<div class="page catalog-page">${head}${body}</div>`;
  wireCatalog(kind);
  wireImages(view);
}

function wireCatalog(kind) {
  const view = $('#view');
  wireSiteChips(kind);
  const st = S.ui[kind];
  $$('.class-tab', view).forEach((tab) => {
    tab.addEventListener('click', () => {
      const id = tab.dataset.classId;
      if (!id) {
        if (st.view !== 'home') { st.view = 'home'; st.tid = ''; renderCatalog(kind); }
        return;
      }
      const cls = catalogClasses(st).find((item) => item.id === id) || { id, name: tab.dataset.className || id };
      openCategory(kind, cls);
    });
  });
  $$('.filter-select', view).forEach((select) => {
    select.addEventListener('change', () => {
      st.values[select.dataset.filterKey] = select.value;
      loadCategory(kind, 1, { reset: true });
    });
  });
  const clear = $('.js-filter-clear', view);
  if (clear) clear.addEventListener('click', () => { st.values = {}; loadCategory(kind, 1, { reset: true }); });
  const retry = $('.js-retry-home', view);
  if (retry) retry.addEventListener('click', () => loadCatalogHome(kind, { force: true }));
  const retryCat = $('.js-retry-category', view);
  if (retryCat) retryCat.addEventListener('click', () => loadCategory(kind, st.page || 1));
  const prev = $('.js-page-prev', view);
  if (prev) prev.addEventListener('click', () => { if (st.page > 1) loadCategory(kind, st.page - 1); });
  const next = $('.js-page-next', view);
  if (next) next.addEventListener('click', () => { if (st.page < st.pages) loadCategory(kind, st.page + 1); });
  const more = $('.js-load-more', view);
  if (more) more.addEventListener('click', () => { if (!st.moreLoading) loadCategory(kind, (st.page || 1) + 1, { append: true }); });
  wirePosterClicks(view);
}

function isConfigCenterVod(vod) {
  if (!vod) return false;
  const id = String(vod.vod_id || '');
  const name = String(vod.vod_name || '');
  return id.includes('/website') || id === 'config-center' || /配置\|?中心/.test(name) || name === '配置中心入口';
}

function wirePosterClicks(root) {
  $$('.poster-card[data-vod-id]', root).forEach((card) => {
    card.addEventListener('click', () => {
      const vodId = card.dataset.vodId;
      const siteKey = (card.closest('[data-site-key]') || {}).dataset ? card.closest('[data-site-key]').dataset.siteKey : '';
      if (/website/i.test(vodId) || card.dataset.configCenter === '1' || /config-center/i.test(vodId)) {
        openConfigCenterModal();
        return;
      }
      // 聚合推荐站点（如豆瓣首页）的条目 ID 为 msearch:...，本身没有详情/播放地址，
      // 与安卓端一致：不请求详情，改为按片名搜索可播放的站点。
      if (/^msearch:/i.test(String(vodId))) {
        openQuickSearch(card.dataset.vodName || '');
        return;
      }
      openDetailRoute(siteKey, vodId);
    });
  });
}

function openDetailRoute(siteKey, vodId) {
  navigate(`#/detail?site=${encodeURIComponent(siteKey)}&id=${encodeURIComponent(vodId)}`);
}

function openQuickSearch(keyword) {
  const key = String(keyword || '').trim();
  if (!key) { toast('该条目缺少片名，无法搜索播放源', 'info'); return; }
  const st = S.ui.search;
  if (st.abort) {
    try { st.abort.abort(); } catch (e) { /* ignore */ }
    st.abort = null;
  }
  st.seq++;
  st.key = key;
  st.siteKey = '__all__';
  st.quick = false;
  st.quickLookup = true;
  st.loading = true;
  st.error = '';
  st.progress = null;
  st.renderedSites = null;
  st.results = null;
  toast(`该推荐条目需按片名匹配播放源，正在搜索「${key}」…`, 'info', 2600);
  navigate(`#/search?key=${encodeURIComponent(key)}&auto=1`);
}

const noSourcePrompted = new Set();
let sourcePromptOpen = false;
let sourcePromptErrorToken = '';

function looksLikeNoSourceError(message) {
  return /(无播放源|没有可播放|未找到播放线路|未找到对应剧集|播放地址为空|播放地址需要解析器|没有可用|需要解析器|播放源未运行)/.test(String(message || ''));
}

/** 无播放源/播放失败时弹窗询问是否按片名搜索其他站点换源。 */
async function promptSearchOtherSource(title, opts = {}) {
  const keyword = String(title || '').trim();
  if (!keyword) return false;
  const dedupeKey = opts.dedupeKey ? String(opts.dedupeKey) : '';
  if (sourcePromptOpen) return false;
  if (dedupeKey && !opts.force && noSourcePrompted.has(dedupeKey)) return false;
  if (dedupeKey) noSourcePrompted.add(dedupeKey);
  sourcePromptOpen = true;
  try {
    const reason = String(opts.reason || '').trim();
    const ok = await confirmDialog({
      title: opts.title || '暂无播放源',
      message: `${reason ? reason + '。' : ''}是否按片名「${keyword}」搜索其他播放源？`,
      okText: '搜索换源',
      cancelText: opts.cancelText || '取消',
    });
    if (!ok) return false;
    openQuickSearch(keyword);
    return true;
  } finally {
    sourcePromptOpen = false;
  }
}

function maybeAutoSearch() {
  const params = (S.ui.route && S.ui.route.params) || {};
  if (params.auto !== '1') return;
  const key = String(params.key || S.ui.search.key || '').trim();
  delete params.auto;
  if (!key) return;
  try { history.replaceState(null, '', `#/search?key=${encodeURIComponent(key)}`); } catch (e) { /* ignore */ }
  runSearch(key);
}

// ------------------------------------------------------------------ detail

async function openDetail(siteKey, vodId, { force = false } = {}) {
  const key = `${siteKey}|${vodId}`;
  const d = S.ui.detail;
  if (!force && d.key === key && (d.data || d.loading)) {
    if (d.data) {
      if (Array.isArray(d.data.flags) && d.data.flags.length) {
        renderDetail();
        return;
      }
      // 缓存的详情没有可播放线路（上游可能临时失败）：重新强制拉取一次
      force = true;
    } else {
      return;
    }
  }
  S.ui.detail = { key, loading: true, data: null, error: '', flagIndex: 0, descOpen: false, busy: '', keeps: [], history: null, creatingParty: false };
  renderDetail();
  if (!hasRunningSource()) {
    S.ui.detail.loading = false;
    S.ui.detail.error = '点播源未运行，请先启用 .js.md5 点播源';
    if (S.ui.route.name === 'detail') renderDetail();
    return;
  }
  try {
    const [detail, keepsRes, historyRes] = await Promise.all([
      post('/api/detail', { siteKey, id: vodId, fresh: force }),
      get('/api/keeps').catch(() => ({ items: [] })),
      get('/api/history').catch(() => ({ items: [] })),
    ]);
    if (S.ui.detail.key !== key) return;
    const historyEntry = (historyRes.items || []).find((item) => item.siteKey === siteKey && item.vodId === detail.vod.vod_id)
      || (historyRes.items || []).find((item) => item.siteKey === siteKey && item.vodId === vodId) || null;
    S.ui.detail = {
      key, loading: false, data: detail, error: '', busy: '',
      flagIndex: 0, descOpen: false, keeps: keepsRes.items || [], history: historyEntry, creatingParty: false,
    };
    if (historyEntry) {
      const idx = detail.flags.findIndex((flag) => flag.name === historyEntry.flag);
      if (idx >= 0) S.ui.detail.flagIndex = idx;
    }
    const hasPlayable = (detail.flags || []).some((flag) => (flag.episodes || []).length);
    if (hasPlayable) noSourcePrompted.delete(`detail:${key}`);
    if (S.ui.route.name === 'detail') {
      renderDetail();
      if (!hasPlayable) {
        promptSearchOtherSource(detail.vod && detail.vod.vod_name, {
          dedupeKey: `detail:${key}`,
          reason: '该站点没有返回可播放线路',
        }).catch(() => {});
      }
    }
  } catch (error) {
    if (S.ui.detail.key !== key) return;
    S.ui.detail.loading = false;
    S.ui.detail.error = error.message || '加载详情失败';
    if (S.ui.route.name === 'detail') renderDetail();
  }
}

function detailHistoryProgress(entry) {
  if (!entry || !entry.durationMs) return 0;
  return Math.min(100, Math.max(0, Math.round((entry.positionMs / entry.durationMs) * 100)));
}

function renderDetail() {
  const view = $('#view');
  if (!view) return;
  const d = S.ui.detail;
  if (d.loading) {
    view.innerHTML = `<div class="page detail-page"><div class="detail-skeleton"><div class="detail-hero-skeleton"></div>${loadingBlock('正在加载影片详情…')}</div></div>`;
    return;
  }
  if (d.error || !d.data) {
    view.innerHTML = `<div class="page detail-page">${emptyState({ iconName: 'warning', title: '无法打开详情', text: d.error || '未知错误', actionHtml: '<button class="btn ghost js-detail-back" type="button">返回</button>' })}</div>`;
    const back = $('.js-detail-back', view);
    if (back) back.addEventListener('click', () => history.back());
    return;
  }
  const data = d.data;
  const vod = data.vod || {};
  const flags = data.flags || [];
  if (d.flagIndex >= flags.length) d.flagIndex = 0;
  const flag = flags[d.flagIndex] || { name: '', episodes: [] };
  const episodes = flag.episodes || [];
  const keepId = `${data.siteKey}|${vod.vod_id}`;
  const inKeep = (d.keeps || []).some((item) => item.id === keepId);
  const player = S.player || {};
  const playingMedia = player.media && (player.status === 'playing' || player.status === 'paused' || player.status === 'loading') ? player.media : null;
  const hist = d.history;
  const partyJoined = S.party && S.party.joined;
  const partyFollower = partyJoined && !S.party.canControl;
  const descLong = Array.from(vod.vod_content || '').length > 160;
  const isLive = data.kind === 'live';
  const poster = vod.vod_pic ? `<span class="poster-ph detail-ph">${esc(Array.from(vod.vod_name || '影')[0])}</span><img class="detail-poster-img" src="${esc(vod.vod_pic)}" alt="${esc(vod.vod_name || '')}" referrerpolicy="no-referrer">` : `<span class="poster-ph detail-ph">${esc(Array.from(vod.vod_name || '影')[0])}</span>`;
  const heroBg = vod.vod_pic ? `style="--hero-bg:url('${esc(vod.vod_pic)}')"` : '';
  const metaBits = [];
  if (vod.vod_year) metaBits.push(`<span class="meta-chip">${esc(vod.vod_year)}</span>`);
  if (vod.vod_area) metaBits.push(`<span class="meta-chip">${esc(vod.vod_area)}</span>`);
  if (vod.type_name) metaBits.push(`<span class="meta-chip accent">${esc(vod.type_name)}</span>`);
  if (vod.vod_score && vod.vod_score !== '0') metaBits.push(`<span class="meta-chip score">评分 ${esc(vod.vod_score)}</span>`);
  if (vod.vod_remarks) metaBits.push(`<span class="meta-chip">${esc(vod.vod_remarks)}</span>`);
  if (data.siteName) metaBits.push(`<span class="meta-chip muted-chip">${esc(data.siteName)}</span>`);

  let resumeHtml = '';
  if (hist) {
    const epLabel = hist.episodeName || `第 ${(hist.episodeIndex || 0) + 1} 集`;
    const progress = hist.durationMs ? ` · ${fmtTime(hist.positionMs)} / ${fmtTime(hist.durationMs)}（${detailHistoryProgress(hist)}%）` : '';
    resumeHtml = `<div class="resume-banner">
      <div class="resume-info">${icon('clock', 16)}<span>上次看到：<strong>${esc(epLabel)}</strong>${progress}</span></div>
      <div class="resume-actions">
        <button class="btn primary small js-resume-play" type="button" ${partyFollower ? 'disabled' : ''}>${icon('play', 14)} 继续播放</button>
        <button class="btn ghost small js-restart-play" type="button" ${partyFollower ? 'disabled' : ''}>从头播放</button>
      </div>
    </div>`;
  }

  const epButtons = episodes.map((ep, index) => {
    const active = playingMedia && playingMedia.siteKey === data.siteKey && playingMedia.vodId === vod.vod_id
      && playingMedia.flag === flag.name && (playingMedia.episodeIndex === index || playingMedia.episodeName === ep.name);
    const busy = d.busy === `${flag.name}|${index}`;
    return `<button class="episode-btn ${active ? 'active' : ''} ${busy ? 'busy' : ''}" type="button" data-ep-index="${index}" title="${esc(ep.name)}" ${d.busy || partyFollower ? 'disabled' : ''}>${busy ? '<span class="spinner small"></span>' : ''}<span>${esc(ep.name)}</span></button>`;
  }).join('');

  view.innerHTML = `<div class="page detail-page">
    <div class="detail-nav"><button class="btn ghost small js-detail-back" type="button">${icon('chevronLeft', 16)} 返回</button><span class="muted small">${esc(data.siteName || '')}</span></div>
    <div class="detail-hero" ${heroBg}>
      <div class="detail-hero-bg"></div>
      <div class="detail-hero-inner">
        <div class="detail-poster">${poster}</div>
        <div class="detail-info">
          <h1 class="detail-title">${esc(vod.vod_name || '')}</h1>
          <div class="meta-row">${metaBits.join('')}</div>
          <div class="detail-credits">
            ${vod.vod_director ? `<div><span class="credit-label">导演</span>${esc(vod.vod_director)}</div>` : ''}
            ${vod.vod_actor ? `<div><span class="credit-label">主演</span>${esc(vod.vod_actor)}</div>` : ''}
          </div>
          ${vod.vod_content ? `<p class="detail-desc ${d.descOpen ? 'open' : ''}">${esc(vod.vod_content)}</p>${descLong ? `<button class="link-btn js-desc-toggle" type="button">${d.descOpen ? '收起简介' : '展开全部简介'}</button>` : ''}` : '<p class="detail-desc muted">暂无简介</p>'}
          <div class="detail-actions">
            <button class="btn primary js-play-first" type="button" ${d.busy || partyFollower ? 'disabled' : ''}>${icon('play', 16)} ${isLive ? '播放该直播' : '播放第 1 集'}</button>
            ${isLive && !hist ? '' : ''}
            <button class="btn ghost ${inKeep ? 'active' : ''} js-keep-toggle" type="button">${icon('star', 16)} ${inKeep ? '已收藏' : '收藏'}</button>
            <button class="btn ghost js-detail-party" type="button" ${d.creatingParty || (partyJoined && !S.party.isHost) ? 'disabled' : ''}>${icon('users', 16)} ${d.creatingParty ? '正在创建房间…' : partyJoined ? '前往一起看房间' : '创建一起看房间'}</button>
          </div>
          ${partyFollower ? `<div class="notice-inline">${icon('info', 15)} 当前正在跟随房间同步，由房主/授权成员控制播放。</div>` : ''}
          ${resumeHtml}
        </div>
      </div>
    </div>
    <div class="detail-episodes card">
      <div class="episodes-head">
        <div class="section-title">${isLive ? '直播线路与清晰度' : '选集与线路'}</div>
        <div class="flag-tabs">
          ${flags.map((item, index) => `<button class="flag-tab ${index === d.flagIndex ? 'active' : ''}" type="button" data-flag-index="${index}">${esc(item.name)} <span class="flag-count">${item.episodes.length}</span></button>`).join('')}
        </div>
      </div>
      ${episodes.length ? `<div class="episode-grid">${epButtons}</div>` : emptyState({ iconName: 'film', title: '暂无可播放线路', text: '该站点没有返回播放地址，可以搜索其他播放源换源。', actionHtml: `<button class="btn primary small js-detail-search-source" type="button">${icon('search', 15)} 搜索其他播放源</button>` })}
    </div>
  </div>`;
  wireImages(view);
  wireDetail();
}

function wireDetail() {
  const view = $('#view');
  const d = S.ui.detail;
  const data = d.data;
  if (!data) return;
  const back = $('.js-detail-back', view);
  if (back) back.addEventListener('click', () => { if (history.length > 1) history.back(); else navigate('#/vod'); });
  const descToggle = $('.js-desc-toggle', view);
  if (descToggle) descToggle.addEventListener('click', () => { d.descOpen = !d.descOpen; renderDetail(); });
  $$('.flag-tab', view).forEach((tab) => {
    tab.addEventListener('click', () => {
      d.flagIndex = Number(tab.dataset.flagIndex) || 0;
      renderDetail();
    });
  });
  const flag = (data.flags || [])[d.flagIndex];
  const episodes = flag ? flag.episodes || [] : [];
  const detailSearchSource = $('.js-detail-search-source', view);
  if (detailSearchSource) detailSearchSource.addEventListener('click', () => openQuickSearch(data.vod && data.vod.vod_name));
  $$('.episode-btn', view).forEach((btn) => {
    btn.addEventListener('click', () => {
      const index = Number(btn.dataset.epIndex);
      const ep = episodes[index];
      if (!ep || !flag) return;
      playEpisode(flag, ep, index);
    });
  });
  const playFirst = $('.js-play-first', view);
  if (playFirst) playFirst.addEventListener('click', () => {
    if (!flag || !episodes.length) { toast('暂无可播放的剧集', 'error'); return; }
    playEpisode(flag, episodes[0], 0, { positionMs: 0 });
  });
  const resumeBtn = $('.js-resume-play', view);
  if (resumeBtn) resumeBtn.addEventListener('click', () => {
    const hist = d.history;
    if (!hist) return;
    const targetFlag = (data.flags || []).find((item) => item.name === hist.flag) || flag;
    if (!targetFlag) return;
    const idx = targetFlag.episodes.findIndex((ep) => ep.name === hist.episodeName);
    const epIdx = idx >= 0 ? idx : Math.min(Math.max(0, hist.episodeIndex || 0), targetFlag.episodes.length - 1);
    const ep = targetFlag.episodes[epIdx];
    if (ep) playEpisode(targetFlag, ep, epIdx);
  });
  const restartBtn = $('.js-restart-play', view);
  if (restartBtn) restartBtn.addEventListener('click', () => {
    if (!flag || !episodes.length) return;
    playEpisode(flag, episodes[0], 0, { positionMs: 0 });
  });
  const keepBtn = $('.js-keep-toggle', view);
  if (keepBtn) keepBtn.addEventListener('click', async () => {
    const vod = data.vod;
    try {
      const res = await post('/api/keeps/toggle', {
        siteKey: data.siteKey, siteName: data.siteName, vodId: vod.vod_id, vodName: vod.vod_name,
        vodPic: vod.vod_pic, vodPicRaw: vod.vod_pic_raw, remarks: vod.vod_remarks, typeName: vod.type_name,
      });
      d.keeps = res.items || [];
      toast(res.active ? '已加入收藏' : '已取消收藏', 'success');
      renderDetail();
    } catch (error) {
      toast(error.message || '操作失败', 'error');
    }
  });
  const partyBtn = $('.js-detail-party', view);
  if (partyBtn) partyBtn.addEventListener('click', async () => {
    if (S.party && S.party.joined) { navigate('#/party'); return; }
    if (!flag || !episodes.length) return;
    await createPartyFromDetail();
  });
}

async function createPartyFromDetail() {
  const d = S.ui.detail;
  const data = d.data;
  const settings = S.settings || {};
  const partyCfg = settings.party || {};
  if (!partyCfg.serverUrl || !partyCfg.nickname) {
    toast('请先在「一起看」页面填写服务端地址与昵称', 'info');
    navigate('#/party');
    return;
  }
  if (d.creatingParty) return;
  d.creatingParty = true;
  renderDetail();
  let partyError = '';
  try {
    const flag = data.flags[d.flagIndex];
    const episodes = flag ? flag.episodes || [] : [];
    const playingSame = S.player && S.player.media && (S.player.status === 'playing' || S.player.status === 'paused')
      && S.player.media.siteKey === data.siteKey && S.player.media.vodId === data.vod.vod_id;
    if (!playingSame) {
      if (!episodes.length) throw new Error('暂无可播放的剧集');
      const ep = episodes[0];
      const state = await post('/api/play', {
        siteKey: data.siteKey, vodId: data.vod.vod_id, vodName: data.vod.vod_name, vodPic: data.vod.vod_pic,
        vodPicRaw: data.vod.vod_pic_raw, flag: flag.name, episodeName: ep.name, episodeIndex: 0, kind: data.kind, positionMs: 0,
      });
      applyPlayerState(state);
      updatePlayerBar();
    }
    const partyState = await post('/api/party/create', {
      serverUrl: partyCfg.serverUrl, createKey: partyCfg.createKey || '', nickname: partyCfg.nickname,
      shareSources: partyCfg.shareSources !== false,
    });
    S.party = partyState;
    updatePartyChip();
    toast(`已创建一起看房间：${partyState.roomCode}`, 'success');
    navigate('#/party');
  } catch (error) {
    partyError = error.message || '创建房间失败';
    toast(partyError, 'error');
  } finally {
    d.creatingParty = false;
    if (S.ui.route.name === 'detail') renderDetail();
  }
  if (partyError && looksLikeNoSourceError(partyError)) {
    await promptSearchOtherSource(data.vod && data.vod.vod_name, { reason: partyError, force: true });
  }
}

async function playEpisode(flag, ep, index, opts = {}) {
  const d = S.ui.detail;
  const data = d.data;
  if (!data || !flag || !ep) return;
  if (S.party && S.party.joined && !S.party.canControl) {
    toast('当前正在跟随房间同步，由房主/授权成员控制播放', 'info');
    return;
  }
  if (d.busy) return;
  d.busy = `${flag.name}|${index}`;
  renderDetail();
  const body = {
    siteKey: data.siteKey, vodId: data.vod.vod_id, vodName: data.vod.vod_name, vodPic: data.vod.vod_pic,
    vodPicRaw: data.vod.vod_pic_raw, flag: flag.name, episodeName: ep.name, episodeIndex: index, kind: data.kind,
  };
  if (opts.positionMs !== undefined) body.positionMs = opts.positionMs;
  let playError = '';
  try {
    const state = await post('/api/play', body, { timeout: 90000 });
    applyPlayerState(state);
    updatePlayerBar();
    toast(`开始播放：${data.vod.vod_name} · ${ep.name}`, 'success', 2200);
    if (!opts.noNavigate) navigate('#/player');
  } catch (error) {
    playError = error.message || '播放失败';
    toast(playError, 'error');
  } finally {
    d.busy = '';
    if (S.ui.route.name === 'detail') renderDetail();
  }
  if (playError && looksLikeNoSourceError(playError)) {
    await promptSearchOtherSource(data.vod && data.vod.vod_name, { reason: playError, force: true });
  }
}

// ------------------------------------------------------------------ search

function normalizeSearchTitle(value) {
  return String(value || '').toLowerCase().replace(/[\s《》「」『』()（）\[\]【】:：·•\-—_,，.。!?！？'"“”‘’]/g, '');
}

function searchSectionHtml(item) {
  const count = item.list ? item.list.length : 0;
  return `<section class="search-section" data-site-key="${esc(item.siteKey)}">
    <div class="search-section-head">
      <div class="search-site-name">${esc(item.siteName)}</div>
      <div class="search-site-meta">${item.error ? `<span class="text-danger">搜索失败：${esc(item.error)}</span>` : `${count} 条结果`}</div>
    </div>
    ${count ? gridHtml(item.list, item.siteKey, 'vod') : `<div class="muted small search-section-empty">该站点没有找到结果</div>`}
  </section>`;
}

function quickLookupState(st, partial = false) {
  const raw = (st.results && st.results.results) || [];
  if (!st.quickLookup) return { results: raw, quickNote: '' };
  const keyNorm = normalizeSearchTitle((st.results && st.results.keyword) || st.key);
  const matched = raw
    .map((item) => Object.assign({}, item, {
      list: (item.list || []).filter((vod) => normalizeSearchTitle(vod.vod_name).includes(keyNorm)),
    }))
    .filter((item) => item.list.length);
  if (matched.length) {
    return {
      results: matched,
      quickNote: `<div class="notice-inline quick-search-note">${icon('info', 15)} 该条目来自推荐聚合站点，已按片名「${esc(st.key)}」筛选匹配的播放源。</div>`,
    };
  }
  // 搜索尚未完成时可能只是匹配的站点还没返回，不要提前提示“没有匹配”
  if (partial) return { results: [], quickNote: '' };
  const fallback = raw.filter((item) => item.list && item.list.length);
  if (!fallback.length) return { results: [], quickNote: '' };
  return {
    results: fallback,
    quickNote: `<div class="notice-inline quick-search-note">${icon('info', 15)} 没有片名完全匹配的播放源，以下为各站点的相关搜索结果，可修改关键词再搜索。</div>`,
  };
}

function searchResultsHtml(st) {
  if (st.error) {
    return `<div class="error-banner"><div class="error-banner-icon">${icon('warning', 20)}</div><div class="error-banner-body"><div class="error-banner-title">搜索失败</div><div class="error-banner-text">${esc(st.error)}</div></div></div>`;
  }
  if (!st.results) {
    if (!st.loading) return '';
    return `<div class="search-loading card"><span class="spinner"></span><div><div class="search-loading-title">正在搜索「${esc(st.key)}」…</div><div class="muted small">${st.siteKey === '__all__' ? '正在并发搜索可搜索站点，结果会按站点实时显示' : '正在搜索指定站点'}</div></div></div>`;
  }
  const { results, quickNote } = quickLookupState(st, st.loading);
  const hits = results.filter((item) => item.list && item.list.length);
  const total = hits.reduce((sum, item) => sum + item.list.length, 0);
  if (st.loading) {
    const progress = st.progress || {};
    const done = progress.completed || (st.results.results || []).length;
    const all = progress.total || done;
    const counter = all ? `已完成 ${done}/${all} 个站点` : '正在连接各站点';
    return `<div class="search-loading card compact"><span class="spinner small"></span><div><div class="search-loading-title">正在搜索「${esc(st.key)}」… <span class="muted">${counter}</span></div><div class="muted small">已找到 ${total} 条结果 · 来自 ${hits.length} 个站点（结果实时显示，无需等待全部站点）</div></div></div>${quickNote}${hits.map(searchSectionHtml).join('')}`;
  }
  if (!total && results.every((item) => !item.error)) {
    return emptyState({ iconName: 'search', title: '没有找到相关内容', text: `没有站点找到「${st.results.keyword || st.key}」，换个关键词或切换站点试试。` });
  }
  if (!total) {
    return emptyState({ iconName: 'warning', title: '所有站点都没有返回结果', text: '可能站点暂时不可用或搜索出错，可尝试切换单个站点搜索。' });
  }
  const sections = results.filter((item) => (item.list && item.list.length) || item.error);
  return `${quickNote}<div class="search-summary muted">找到 ${total} 条结果 · 来自 ${hits.length} 个站点</div>${sections.map(searchSectionHtml).join('')}`;
}

let searchRenderPending = false;
function scheduleSearchResultsUpdate() {
  if (searchRenderPending) return;
  searchRenderPending = true;
  const run = () => {
    searchRenderPending = false;
    updateSearchResults();
  };
  if (typeof requestAnimationFrame === 'function') requestAnimationFrame(run);
  else setTimeout(run, 30);
}

function updateSearchResults() {
  if (S.ui.route.name !== 'search') return;
  const view = $('#view');
  if (!view) return;
  const holder = $('.search-results', view);
  if (!holder) { renderSearch(); return; }
  const st = S.ui.search;
  if (st.loading && st.results) {
    if (holder.dataset.mode !== 'stream') {
      holder.dataset.mode = 'stream';
      holder.innerHTML = `<div class="search-stream-head">
        <div class="search-loading card compact"><span class="spinner small"></span><div>
          <div class="search-loading-title">正在搜索「${esc(st.key)}」… <span class="muted js-search-progress"></span></div>
          <div class="muted small js-search-hits"></div>
        </div></div>
        <div class="search-stream-quick"></div>
      </div><div class="search-stream-sections"></div>`;
      st.renderedSites = new Set();
    }
    const head = $('.search-stream-head', holder);
    const sections = $('.search-stream-sections', holder);
    const raw = st.results.results || [];
    const keyNorm = st.quickLookup ? normalizeSearchTitle(st.results.keyword || st.key) : '';
    let appended = false;
    for (const rawItem of raw) {
      if (!rawItem || !rawItem.siteKey || st.renderedSites.has(rawItem.siteKey)) continue;
      st.renderedSites.add(rawItem.siteKey);
      let item = rawItem;
      if (st.quickLookup) {
        const matchedList = (rawItem.list || []).filter((vod) => normalizeSearchTitle(vod.vod_name).includes(keyNorm));
        if (!matchedList.length) continue;
        item = Object.assign({}, rawItem, { list: matchedList });
      }
      if (!item.list || !item.list.length) continue;
      sections.insertAdjacentHTML('beforeend', searchSectionHtml(item));
      appended = true;
    }
    if (appended) {
      wireImages(sections);
      wirePosterClicks(sections);
    }
    const { results, quickNote } = quickLookupState(st, true);
    const hits = results.filter((item) => item.list && item.list.length);
    const total = hits.reduce((sum, item) => sum + item.list.length, 0);
    const progress = st.progress || {};
    const done = progress.completed || raw.length;
    const all = progress.total || done;
    if (head) {
      const progressEl = $('.js-search-progress', head);
      if (progressEl) progressEl.textContent = all ? `已完成 ${done}/${all} 个站点` : '正在连接各站点';
      const hitsEl = $('.js-search-hits', head);
      if (hitsEl) hitsEl.textContent = `已找到 ${total} 条结果 · 来自 ${hits.length} 个站点（结果实时显示，无需等待全部站点）`;
      const quickEl = $('.search-stream-quick', head);
      if (quickEl && st.quickLookup) quickEl.innerHTML = quickNote;
    }
    return;
  }
  holder.dataset.mode = 'full';
  holder.innerHTML = searchResultsHtml(st);
  wireImages(holder);
  wirePosterClicks(holder);
}

function renderSearch() {
  const view = $('#view');
  const st = S.ui.search;
  const sites = S.sitesVod.filter((site) => site.searchable !== 0);
  const chips = st.history.length ? `<div class="search-history"><span class="muted small">最近搜索</span>${st.history.map((kw) => `<button class="chip js-history-kw" type="button" data-kw="${esc(kw)}">${esc(kw)}</button>`).join('')}<button class="link-btn js-clear-history" type="button">清空</button></div>` : '';
  view.innerHTML = `<div class="page search-page">
    <div class="search-hero card">
      <div class="search-form">
        <div class="search-input-wrap">${icon('search', 20)}<input class="input search-input" id="search-key" type="search" placeholder="搜索影片、剧集、综艺…" value="${esc(st.key)}" autocomplete="off"></div>
        <select class="select search-site-select" id="search-site">
          <option value="__all__" ${st.siteKey === '__all__' ? 'selected' : ''}>全部站点（${sites.length}）</option>
          ${sites.map((site) => `<option value="${esc(site.key)}" ${st.siteKey === site.key ? 'selected' : ''}>${esc(site.name)}</option>`).join('')}
        </select>
        <label class="check-row inline"><input type="checkbox" id="search-quick" ${st.quick ? 'checked' : ''}><span>快速搜索</span></label>
        <button class="btn primary" id="search-btn" type="button">${icon('search', 16)} 搜索</button>
      </div>
      ${chips}
    </div>
    <div class="search-results">${searchResultsHtml(st)}</div>
  </div>`;
  wireImages(view);
  wireSearch();
  wirePosterClicks(view);
}

function wireSearch() {
  const view = $('#view');
  const st = S.ui.search;
  const input = $('#search-key', view);
  const siteSel = $('#search-site', view);
  const quick = $('#search-quick', view);
  const btn = $('#search-btn', view);
  const submit = () => {
    const key = (input.value || '').trim();
    if (!key) { toast('请输入搜索关键词', 'info'); input.focus(); return; }
    st.quick = quick.checked;
    st.siteKey = siteSel.value;
    st.quickLookup = false;
    runSearch(key);
  };
  if (btn) btn.addEventListener('click', submit);
  if (input) input.addEventListener('keydown', (event) => { if (event.key === 'Enter') submit(); });
  $$('.js-history-kw', view).forEach((chip) => {
    chip.addEventListener('click', () => { input.value = chip.dataset.kw; submit(); });
  });
  const clear = $('.js-clear-history', view);
  if (clear) clear.addEventListener('click', () => {
    st.history = [];
    try { localStorage.removeItem(LS_SEARCH); } catch (e) { /* ignore */ }
    renderSearch();
  });
}

async function runSearch(keyword, opts = {}) {
  const st = S.ui.search;
  const key = String(keyword || '').trim();
  if (!key) return;
  if (st.abort) {
    try { st.abort.abort(); } catch (e) { /* ignore */ }
    st.abort = null;
  }
  const seq = ++st.seq;
  const abort = typeof AbortController !== 'undefined' ? new AbortController() : null;
  st.abort = abort;
  st.key = key;
  st.loading = true;
  st.error = '';
  st.progress = { completed: 0, total: 0 };
  st.renderedSites = null;
  st.results = { keyword: key, quick: !!st.quick, results: [] };
  saveSearchHistory(key);
  if (S.ui.route.name === 'search') updateSearchResults();
  const body = { key, quick: !!st.quick, page: '1' };
  if (st.siteKey && st.siteKey !== '__all__') body.siteKey = st.siteKey;
  let streamError = '';
  try {
    await postStream('/api/search/stream', body, {
      signal: abort ? abort.signal : undefined,
      onEvent: (evt) => {
        if (seq !== st.seq || !evt) return;
        if (evt.type === 'start') {
          st.progress = { completed: 0, total: evt.total || 0 };
          if (evt.keyword) st.results.keyword = evt.keyword;
          scheduleSearchResultsUpdate();
        } else if (evt.type === 'site' && evt.result) {
          st.results.results.push(evt.result);
          st.progress = { completed: evt.completed || st.results.results.length, total: evt.total || st.progress.total || 0 };
          scheduleSearchResultsUpdate();
        } else if (evt.type === 'done') {
          st.progress = {
            completed: evt.completed || st.results.results.length,
            total: evt.totalSites || evt.completed || st.results.results.length,
            done: true,
            elapsedMs: evt.elapsedMs || 0,
          };
          st.loading = false;
          scheduleSearchResultsUpdate();
        } else if (evt.type === 'error') {
          streamError = evt.message || '搜索失败';
        }
      },
    });
    if (seq !== st.seq) return;
    if (streamError && !st.results.results.length) throw new Error(streamError);
    st.loading = false;
  } catch (error) {
    if (seq !== st.seq) return;
    if (error && error.name === 'AbortError') return;
    st.loading = false;
    if (st.results && st.results.results.length) {
      toast(error.message || '搜索中断', 'error');
    } else {
      st.results = null;
      st.error = (error && error.message) || '搜索失败';
    }
    if (S.ui.route.name === 'search') updateSearchResults();
    return;
  } finally {
    if (seq === st.seq && st.abort === abort) st.abort = null;
  }
  if (S.ui.route.name === 'search') updateSearchResults();
}

// ------------------------------------------------------------------ keeps & history

async function loadKeepsAndRender() {
  const st = S.ui.keeps;
  if (!st.items) { st.loading = true; renderKeeps(); }
  try {
    const data = await get('/api/keeps');
    st.items = data.items || [];
    st.error = '';
  } catch (error) {
    st.error = error.message || '加载收藏失败';
  } finally {
    st.loading = false;
    if (S.ui.route.name === 'keeps') renderKeeps();
  }
}

function renderKeeps() {
  const view = $('#view');
  const st = S.ui.keeps;
  if (st.loading && !st.items) { view.innerHTML = `<div class="page">${loadingBlock('正在加载收藏…')}</div>`; return; }
  const items = st.items || [];
  const body = st.error ? `<div class="error-banner"><div class="error-banner-icon">${icon('warning', 20)}</div><div class="error-banner-body"><div class="error-banner-title">加载失败</div><div class="error-banner-text">${esc(st.error)}</div></div><button class="btn ghost small js-retry-keeps" type="button">重试</button></div>`
    : items.length ? `<div class="poster-grid keeps-grid">${items.map((item) => `<div class="keep-item"><div data-site-key="${esc(item.siteKey)}">${posterHtml({ vod_id: item.vodId, vod_name: item.vodName, vod_pic: item.vodPic, vod_remarks: item.remarks }, {})}</div><div class="keep-meta"><span class="muted small">${esc(item.siteName || '')}</span><button class="link-btn danger-text js-keep-remove" type="button" data-id="${esc(item.id)}">移除</button></div></div>`).join('')}</div>`
      : emptyState({ iconName: 'star', title: '还没有收藏', text: '在影片详情页点击「收藏」即可把喜欢的影片收进这里。', actionHtml: '<button class="btn primary js-go-vod" type="button">去点播逛逛</button>' });
  view.innerHTML = `<div class="page"><div class="page-head"><div><h2 class="page-title">我的收藏</h2><div class="muted small">${items.length ? `共 ${items.length} 部影片` : '收藏的影片会显示在这里'}</div></div></div>${body}</div>`;
  wirePosterClicks(view);
  wireImages(view);
  const retry = $('.js-retry-keeps', view);
  if (retry) retry.addEventListener('click', () => { S.ui.keeps.items = null; loadKeepsAndRender(); });
  const goVod = $('.js-go-vod', view);
  if (goVod) goVod.addEventListener('click', () => navigate('#/vod'));
  $$('.js-keep-remove', view).forEach((btn) => {
    btn.addEventListener('click', async (event) => {
      event.stopPropagation();
      try {
        const res = await post('/api/keeps/remove', { id: btn.dataset.id });
        S.ui.keeps.items = res.items || [];
        toast('已移除收藏', 'success', 1800);
        renderKeeps();
      } catch (error) { toast(error.message || '移除失败', 'error'); }
    });
  });
}

async function loadHistoryAndRender({ autoSync = true } = {}) {
  const st = S.ui.history;
  if (!st.items) { st.loading = true; renderHistory(); }
  try {
    const data = await get('/api/history');
    st.items = data.items || [];
    st.error = '';
  } catch (error) {
    st.error = error.message || '加载历史失败';
  } finally {
    st.loading = false;
    if (S.ui.route.name === 'history') renderHistory();
  }
  const syncCfg = (S.settings && S.settings.sync) || {};
  if (autoSync && syncCfg.auto !== false && syncCfg.serverUrl) {
    post('/api/sync/auto-pull', {}, { timeout: 20000 }).then((res) => {
      if (res && res.result && res.result.changed && S.ui.route.name === 'history') {
        S.ui.history.items = null;
        loadHistoryAndRender({ autoSync: false });
      }
    }).catch(() => {});
  }
}

function renderHistory() {
  const view = $('#view');
  const st = S.ui.history;
  if (st.loading && !st.items) { view.innerHTML = `<div class="page">${loadingBlock('正在加载历史…')}</div>`; return; }
  const items = st.items || [];
  const partyFollower = S.party && S.party.joined && !S.party.canControl;
  let body = '';
  if (st.error) {
    body = `<div class="error-banner"><div class="error-banner-icon">${icon('warning', 20)}</div><div class="error-banner-body"><div class="error-banner-title">加载失败</div><div class="error-banner-text">${esc(st.error)}</div></div></div>`;
  } else if (!items.length) {
    body = emptyState({ iconName: 'clock', title: '还没有观看记录', text: '开始播放影片后，观看进度会自动记录在这里。', actionHtml: '<button class="btn primary js-go-vod" type="button">去点播逛逛</button>' });
  } else {
    body = `<div class="history-list">${items.map((item) => {
      const percent = item.durationMs ? Math.min(100, Math.max(0, Math.round((item.positionMs / item.durationMs) * 100))) : 0;
      const pic = item.vodPic ? `<span class="poster-ph">${esc(Array.from(item.vodName || '影')[0])}</span><img class="mini-poster-img" src="${esc(item.vodPic)}" alt="" loading="lazy">` : `<span class="poster-ph">${esc(Array.from(item.vodName || '影')[0])}</span>`;
      const epLabel = item.kind === 'live' ? '直播' : (item.episodeName || (item.episodeIndex !== undefined ? `第 ${item.episodeIndex + 1} 集` : '正片'));
      const progressText = item.durationMs ? `${fmtTime(item.positionMs)} / ${fmtTime(item.durationMs)}` : fmtTime(item.positionMs);
      return `<div class="history-item card">
        <div class="mini-poster">${pic}</div>
        <div class="history-info">
          <div class="history-title-row"><span class="history-title">${esc(item.vodName || '未知影片')}</span><span class="muted small">${esc(item.siteName || '')}</span></div>
          <div class="history-sub"><span class="history-ep">${esc(epLabel)}</span>${item.flag ? `<span class="muted small">· ${esc(item.flag)}</span>` : ''}<span class="muted small">· ${fmtDate(item.updatedAt)}</span></div>
          <div class="history-progress"><div class="progress-track"><div class="progress-fill" style="width:${percent}%"></div></div><span class="muted small">${esc(progressText)}</span></div>
        </div>
        <div class="history-actions">
          <button class="btn primary small js-history-resume" type="button" data-id="${esc(item.id)}" ${partyFollower ? 'disabled' : ''}>${icon('play', 14)} 继续播放</button>
          <button class="btn ghost small js-history-remove" type="button" data-id="${esc(item.id)}">${icon('trash', 14)} 删除</button>
        </div>
      </div>`;
    }).join('')}</div>`;
  }
  const hasItems = items.length > 0;
  view.innerHTML = `<div class="page">
    <div class="page-head"><div><h2 class="page-title">观看历史</h2><div class="muted small">${hasItems ? `共 ${items.length} 条记录，点击继续播放将从上次进度续播` : '自动记录播放进度与集数'}</div></div>
    <div class="form-actions" style="margin-top:0">
      <button class="btn ghost small js-history-sync" type="button">${icon('wifi', 15)} 同步服务器</button>
      ${hasItems ? `<button class="btn ghost small js-history-clear" type="button">${icon('trash', 15)} 清空历史</button>` : ''}
    </div></div>
    ${body}</div>`;
  wireImages(view);
  const goVod = $('.js-go-vod', view);
  if (goVod) goVod.addEventListener('click', () => navigate('#/vod'));
  const syncBtn = $('.js-history-sync', view);
  if (syncBtn) syncBtn.addEventListener('click', openSyncServerModal);
  const clear = $('.js-history-clear', view);
  if (clear) clear.addEventListener('click', async () => {
    const ok = await confirmDialog({ title: '清空观看历史', message: '确定清空全部观看记录吗？此操作不可撤销。', okText: '清空', danger: true });
    if (!ok) return;
    try {
      const res = await post('/api/history/clear');
      S.ui.history.items = res.items || [];
      toast('已清空历史', 'success');
      renderHistory();
    } catch (error) { toast(error.message || '操作失败', 'error'); }
  });
  $$('.js-history-remove', view).forEach((btn) => {
    btn.addEventListener('click', async () => {
      try {
        const res = await post('/api/history/remove', { id: btn.dataset.id });
        S.ui.history.items = res.items || [];
        renderHistory();
      } catch (error) { toast(error.message || '删除失败', 'error'); }
    });
  });
  $$('.js-history-resume', view).forEach((btn) => {
    btn.addEventListener('click', async () => {
      const item = (S.ui.history.items || []).find((entry) => entry.id === btn.dataset.id);
      if (!item) return;
      if (S.party && S.party.joined && !S.party.canControl) { toast('当前正在跟随房间同步，由房主/授权成员控制播放', 'info'); return; }
      btn.disabled = true;
      try {
        const body = {
          siteKey: item.siteKey, vodId: item.vodId, vodName: item.vodName, vodPic: item.vodPic, vodPicRaw: item.vodPicRaw,
          flag: item.flag || '', episodeName: item.episodeName || '', episodeIndex: item.episodeIndex || 0, kind: item.kind || 'vod',
        };
        if (item.siteKey === '__direct__') { body.url = item.vodId; body.title = item.vodName; }
        const state = await post('/api/play', body, { timeout: 90000 });
        applyPlayerState(state);
        updatePlayerBar();
        navigate('#/player');
      } catch (error) {
        const message = error.message || '播放失败';
        toast(message, 'error');
        if (item.siteKey !== '__direct__' && looksLikeNoSourceError(message)) {
          await promptSearchOtherSource(item.vodName, { reason: message, force: true });
        }
      } finally {
        btn.disabled = false;
      }
    });
  });
}

// ------------------------------------------------------------------ player

function mediaIdentity(player) {
  const m = player && player.media;
  if (!m) return 'idle';
  return [m.siteKey, m.vodId, m.flag, m.episodeIndex, m.episodeName, m.vodName, player.status === 'idle' ? 'idle' : 'active'].join('|');
}

function playerMediaTitle(player) {
  if (!player || !player.media) return '';
  return player.media.vodName || player.media.title || player.media.vodId || '';
}

function isTenBit(video) {
  const pf = String((video && video.pixelFormat) || '');
  return /10|p010|p016/i.test(pf);
}

function playerStatusText(player) {
  if (!player) return '';
  if (player.external && player.external.active) return '外置播放器播放中';
  switch (player.status) {
    case 'loading': return '正在打开…';
    case 'playing': return player.paused ? '已暂停' : '播放中';
    case 'paused': return '已暂停';
    case 'ended': return '播放结束';
    case 'error': return '播放出错';
    default: return '未播放';
  }
}

function danmakuText(dm) {
  if (!dm) return '未加载';
  switch (dm.status) {
    case 'loaded': return `已加载 ${dm.count} 条 · ${dm.source === 'manual' ? '手动选择' : '自动匹配'}${dm.provider ? '（' + dm.provider + '）' : ''}${dm.name ? ' · ' + dm.name : ''}`;
    case 'loading': return '正在加载弹幕…';
    case 'empty': return '没有找到弹幕' + (dm.name ? ' · ' + dm.name : '');
    case 'failed': return '弹幕加载失败' + (dm.error ? '：' + dm.error : '');
    case 'off': return '弹幕已关闭';
    default: return '弹幕未加载';
  }
}

function renderPlayer() {
  const view = $('#view');
  const player = S.player;
  if (!player || !player.media) {
    S.ui.player.renderedKey = 'idle';
    browserPlayer.mountHidden();
    view.innerHTML = `<div class="page player-page">${emptyState({
      iconName: 'screen', title: '当前没有正在播放的内容',
      text: S.playbackMode === 'browser'
        ? '从点播/直播里选择影片开始播放；视频将在当前浏览器本地解码，服务端只负责解析与签名流代理。'
        : '从点播/直播里选择影片开始播放；画面将由本机 mpv 独立窗口显示，支持 10bit/HDR 原生解码。',
      actionHtml: `<div class="empty-actions"><button class="btn primary js-go-vod" type="button">${icon('film', 16)} 去点播</button><button class="btn ghost js-open-direct" type="button">${icon('link', 16)} 打开链接 / 本地文件</button></div>`,
    })}</div>`;
    const goVod = $('.js-go-vod', view);
    if (goVod) goVod.addEventListener('click', () => navigate('#/vod'));
    const openDirect = $('.js-open-direct', view);
    if (openDirect) openDirect.addEventListener('click', openDirectModal);
    return;
  }
  S.ui.player.renderedKey = mediaIdentity(player);
  const media = player.media;
  const video = player.video || {};
  const tenBit = isTenBit(video);
  const headless = !!player.headless;
  const external = !!(headless && player.external && player.external.active);
  const externalAllowed = externalMpvEnabled();
  const externalOnly = isExternalOnlyPlayer(player);
  const externalActionVisible = !!(headless && externalAllowed && !externalOnly);
  const stageKey = external ? `${player.external.since}|${player.external.target}` : (externalOnly ? `standby|${player.playToken}` : '');
  S.ui.player.stageKey = stageKey;
  if (headless && (external || externalOnly) && browserPlayer.active) browserPlayer.suspendLocal();
  const dm = player.danmaku || {};
  const isParty = S.party && S.party.joined;
  const follower = isParty && !S.party.canControl;
  const partyInfo = media.party || null;
  const poster = media.vodPic ? `<img class="pl-poster-img" src="${esc(media.vodPic)}" alt="" referrerpolicy="no-referrer">` : '';
  view.innerHTML = `<div class="page player-page">
    <div class="player-layout">
      <div class="player-main">
        <div class="card player-card ${headless ? 'has-stage' : ''}">
          ${headless ? `<div class="player-stage${external || externalOnly ? ' is-external' : ''}" id="pl-stage">${external ? externalStageHtml(player) : (externalOnly ? externalStandbyStageHtml(player) : '')}</div>` : ''}
          <div class="player-media-head">
            <div class="pl-poster"><span class="poster-ph">${esc(Array.from(media.vodName || '影')[0])}</span>${poster}</div>
            <div class="player-media-info">
              <div class="player-title" id="pl-title">${esc(media.vodName || media.vodId || '')}</div>
              <div class="player-sub"><span id="pl-episode">${esc(media.episodeName || '')}</span>${media.flag ? `<span class="meta-chip">${esc(media.flag)}</span>` : ''}${media.kind === 'live' ? '<span class="meta-chip accent">直播</span>' : ''}<span class="status-pill" id="pl-status">${esc(playerStatusText(player))}</span></div>
              <div class="player-hint">${icon('screen', 15)} <span>${headless
                ? (external
                  ? `已交给手机上的外置 mpv 播放器（${esc(externalAppLabel(player))}）直接解码：视频流与弹幕 ASS 字幕由外置 App 拉取，网页不再解码；返回本页后自动停在外置进度，可继续外置播放或切回浏览器继续播放。`
                  : (externalOnly
                    ? `外置 mpv 播放已启用：本页不使用浏览器解码，起播/切集直接交给手机上的 ${esc(externalAppLabel(player))}；外置 App 返回后停在当前进度，可继续外置播放、切换上一集/下一集或临时改用浏览器。`
                    : (serverTranscodeEnabled()
                      ? '画面由服务端按需转码为 H.264/AAC HLS（优先 VAAPI 硬解硬编，完整原片时长与进度条，分片按需生成并预取缓存）后交给当前浏览器解码；弹幕在页面 Canvas 叠加。手机（Android / iOS 18+）可点播放控制条或下方「外置 mpv 播放」交给设备上的外置播放器解码。'
                      : '画面在当前浏览器本地解码渲染（视频流经服务端同源签名代理，服务端转码已在设置中关闭）；弹幕在页面 Canvas 叠加。可用编码取决于浏览器与系统，手机可改用「外置 mpv 播放」。')))
                : '画面在本机 <code>mpv</code> 原生窗口播放（支持 10bit/HDR、键盘与鼠标操作）；本页与底部播放条用于同步控制。'}</span></div>
            </div>
          </div>
          <div class="player-progress-row">
            <span class="time-label" id="pl-time-cur">${fmtClock(player.positionMs)}</span>
            <input class="range progress-range" id="pl-progress" type="range" min="0" max="${Math.max(1000, player.durationMs || 0)}" value="${Math.min(player.positionMs || 0, Math.max(1000, player.durationMs || 0))}" step="500" aria-label="播放进度">
            <span class="time-label" id="pl-time-dur">${fmtClock(player.durationMs)}</span>
          </div>
          <div class="player-controls">
            <div class="control-group">
              <button class="icon-btn lg" id="pl-prev" type="button" title="上一集" ${player.hasPrev ? '' : 'disabled'}>${icon('prev', 22)}</button>
              <button class="icon-btn xl primary" id="pl-play" type="button" title="播放 / 暂停" ${follower ? 'disabled' : ''}>${icon(player.paused ? 'play' : 'pause', 26)}</button>
              <button class="icon-btn lg" id="pl-next" type="button" title="下一集" ${player.hasNext ? '' : 'disabled'}>${icon('next', 22)}</button>
              <button class="icon-btn" id="pl-stop" type="button" title="停止播放" ${follower ? 'disabled' : ''}>${icon('stop', 18)}</button>
            </div>
            <div class="control-group">
              <button class="icon-btn" id="pl-mute" type="button" title="静音">${icon(player.muted ? 'mute' : 'volume', 19)}</button>
              <input class="range volume-range" id="pl-volume" type="range" min="0" max="${headless ? 100 : 150}" step="1" value="${Math.round(player.volume || 0)}" aria-label="音量">
              <span class="time-label small-label" id="pl-vol-val">${Math.round(player.volume || 0)}%</span>
              <select class="select small speed-select" id="pl-speed" aria-label="倍速">
                ${[0.5, 0.75, 1, 1.25, 1.5, 2].map((v) => `<option value="${v}" ${Math.abs((player.speed || 1) - v) < 0.01 ? 'selected' : ''}>${v}x</option>`).join('')}
              </select>
              <button class="icon-btn" id="pl-fullscreen" type="button" title="${headless ? '切换浏览器全屏' : '切换 mpv 全屏'}">${icon('fullscreen', 19)}</button>
              ${externalActionVisible ? `<button class="icon-btn${external ? ' active' : ''}" id="pl-external" type="button" title="外置 mpv 播放（交给手机上的 mpv-android / Outplayer）" aria-label="外置 mpv 播放" ${follower ? 'disabled' : ''}>${icon('external', 19)}</button>` : ''}
            </div>
          </div>
          <div class="notice-inline player-notice" ${follower ? '' : 'style="display:none"'}>${icon('users', 15)} 正在跟随一起看房间同步（同步设备：${esc(participantName(S.party.controllerId))}），播放由房主/授权成员控制。</div>
          ${player.error ? `<div class="error-banner compact"><div class="error-banner-icon">${icon('warning', 18)}</div><div class="error-banner-body"><div class="error-banner-text">${esc(player.error)}</div></div></div>` : ''}
        </div>
        <div class="card player-card">
          <div class="card-title-row"><div class="card-title">视频解码信息</div><span class="diag-badge ${tenBit || external || externalOnly ? 'ok' : ''}" id="pl-10bit-badge">${headless ? (external ? `外置 ${esc(externalAppLabel(player))} 解码` : (externalOnly ? `外置 ${esc(externalAppLabel(player))} 模式` : video.width && video.height ? `浏览器本地解码 ${video.width}×${video.height}` : '浏览器本地解码')) : (tenBit ? '10bit 已由 mpv 原生解码' : '8bit / 未检测到 10bit')}</span></div>
          <div class="diag-grid" id="pl-diag">
            ${diagHtml(player)}
          </div>
          <div class="hint diag-hint">${headless
            ? (external
              ? `当前由外置播放器（${esc(externalAppLabel(player))}）直接拉取签名流并在外置 App 内解码（mpv/ffmpeg 内核），可播放浏览器不支持的 MKV、HEVC 10bit、HDR 等；网页端已停止解码，解码信息以外部 App 为准。`
              : (externalOnly
                ? `外置 mpv 播放模式已开启：本页不会挂载浏览器视频解码器，播放/续播/切集都由 ${esc(externalAppLabel(player))} 完成；如需用浏览器解码，可在覆盖层点「临时改用浏览器播放」或在设置页关闭开关。`
                : (serverTranscodeEnabled()
                  ? 'Docker/远程模式：服务端按需把当前分片转成 H.264 High 8bit + AAC（优先 VAAPI，失败自动回退 CPU libx264），播放列表始终是原片完整时长，所以进度条/续播/历史都使用原始时间轴；分片在请求时生成并预取后续 2 片缓存。画面解码仍在浏览器本地完成。手机可改用「外置 mpv 播放」交给 mpv-android / Outplayer 直接播放原始流。'
                  : 'Docker/远程模式：服务端转码已在设置中关闭，视频流由签名代理直接转发给浏览器解码。可用编码取决于浏览器与系统（常见 H.264/AAC、VP9/AV1；HEVC/10bit 需浏览器支持）。手机可改用「外置 mpv 播放」交给 mpv-android / Outplayer 解码。')))
            : `Linux 下浏览器通常不支持 10bit HEVC 解码，这里完全绕过浏览器：由 <code>mpv</code> 直接解码并渲染画面${tenBit ? '，上面显示本次解码的像素格式。' : '。播放 10bit 片源时，此处的像素格式会显示为 p010 / yuv420p10 等。'}`}</div>
        </div>
        <div class="card player-card">
          <div class="card-title-row"><div class="card-title">音轨与字幕</div><button class="link-btn js-goto-settings" type="button">播放器设置</button></div>
          <div id="pl-tracks-wrap">${tracksHtml(player)}</div>
        </div>
      </div>
      <div class="player-side">
        <div class="card player-card">
          <div class="card-title-row"><div class="card-title">弹幕</div><span class="dm-pill dm-${esc(dm.status || 'off')}" id="pl-dm-pill">${esc(dm.status === 'loaded' ? '已加载' : dm.status === 'loading' ? '加载中' : dm.status === 'failed' ? '失败' : dm.status === 'empty' ? '暂无' : dm.status === 'off' ? '已关闭' : '未加载')}</span></div>
          <div id="pl-dm-wrap">${danmakuPanelHtml(player, dm)}</div>
        </div>
        <div class="card player-card">
          <div class="card-title-row"><div class="card-title">一起看</div>${isParty ? `<span class="badge ${S.party.isController ? 'badge-accent' : ''}">房间 ${esc(S.party.roomCode)}</span>` : ''}</div>
          <div id="pl-party-wrap">${partyMiniHtml(isParty, follower, partyInfo)}</div>
        </div>
        <div class="card player-card">
          <div class="card-title">快捷操作</div>
          <div class="quick-actions">
            ${externalActionVisible ? `<button class="btn ghost small js-open-external" type="button" ${follower ? 'disabled' : ''}>${icon('external', 15)} 外置 mpv 播放</button>` : ''}
            <button class="btn ghost small js-open-direct" type="button">${icon('link', 15)} 打开链接 / 本地文件</button>
            <button class="btn ghost small js-player-detail" type="button" ${media.siteKey === '__direct__' || !media.siteKey ? 'disabled' : ''}>${icon('film', 15)} 查看影片详情</button>
            <button class="btn ghost small js-goto-settings" type="button">${icon('settings', 15)} 播放器设置</button>
          </div>
        </div>
      </div>
    </div>
  </div>`;
  wireImages(view);
  wirePlayer();
  if (headless) {
    if (external || externalOnly) {
      wireExternalStage(view);
    } else {
      // 从「外置模式/待机覆盖层」重新进入浏览器播放时，需要按当前状态装载本地播放器
      if (!browserPlayer.active || browserPlayer.playToken !== player.playToken) {
        browserPlayer.sync(player, { autoFullscreen: false });
      }
      browserPlayer.attachTo($('#pl-stage', view));
    }
  }
  updatePlayerDynamic();
  maybeAutoStartExternal();
}

// ------------------------------------------------------------------ 外置 mpv 播放（Docker / 远程模式）

function externalAppLabel(player) {
  const ext = (player && player.external) || {};
  if (ext.label) return ext.label;
  if (ext.target === 'outplayer') return 'Outplayer';
  if (ext.target === 'mpv-android') return 'mpv-android';
  const platform = detectClientPlatform();
  if (platform === 'android') return 'mpv-android';
  if (platform === 'ios') return 'Outplayer';
  return '外置播放器';
}

function detectClientPlatform() {
  const ua = navigator.userAgent || '';
  if (/android/i.test(ua)) return 'android';
  if (/iphone|ipad|ipod/i.test(ua)) return 'ios';
  if (/macintosh/i.test(ua) && Number(navigator.maxTouchPoints) > 1) return 'ios';
  return 'other';
}

function externalStageHtml(player) {
  const label = esc(externalAppLabel(player));
  const media = player.media || {};
  const title = [media.vodName || '', media.episodeName || ''].filter(Boolean).join(' · ');
  return `<div class="external-stage" id="pl-external-stage">
    <div class="external-stage-icon">${icon('external', 34)}</div>
    <div class="external-stage-title">正在使用 ${label} 播放</div>
    ${title ? `<div class="external-stage-sub">${esc(title)}</div>` : ''}
    <div class="external-stage-time"><span id="pl-ext-time">${fmtClock(player.positionMs)}</span><span class="external-stage-dur"> / ${fmtClock(player.durationMs)}</span></div>
    <div class="external-stage-desc">视频流${player.danmaku && player.danmaku.status === 'loaded' ? '与弹幕 ASS 字幕' : ''}已交给手机上的外置 mpv 播放器，网页已停止解码；在外置 App 内可自由使用手势、音轨、字幕与 HDR 解码。</div>
    <div class="external-stage-actions">
      <button class="btn primary" id="pl-ext-reopen" type="button">${icon('external', 16)} 重新打开 ${label}</button>
      <button class="btn ghost" id="pl-ext-copy" type="button">${icon('link', 15)} 复制流地址</button>
      <button class="btn ghost" id="pl-ext-return" type="button">${icon('play', 15)} 切回网页播放</button>
    </div>
    <div class="hint external-stage-hint" id="pl-ext-hint">${icon('info', 14)} <span>若未自动跳到外置 App，请确认已安装 ${label}（Android 用 mpv-android，Chrome 浏览器；iPhone / iPad 用 iOS 18+ 的 Outplayer）后点「重新打开」，或复制流地址手动打开。返回本页会自动停在外置进度。</span></div>
  </div>`;
}

/** 外置模式待机覆盖层：未在外置 App 中播放（刚起播/从外置返回暂停）时停留在本页，不使用浏览器解码。 */
function externalStandbyStageHtml(player) {
  const label = esc(externalAppLabel(player));
  const media = player.media || {};
  const title = [media.vodName || '', media.episodeName || ''].filter(Boolean).join(' · ');
  const launching = player.status === 'playing' && !player.paused;
  return `<div class="external-stage external-stage-standby" id="pl-external-stage">
    <div class="external-stage-icon">${icon('external', 34)}</div>
    <div class="external-stage-title">${launching ? `正在交给 ${label} 播放` : '外置 mpv 播放已启用'}</div>
    ${title ? `<div class="external-stage-sub">${esc(title)}</div>` : ''}
    <div class="external-stage-time"><span id="pl-ext-time">${fmtClock(player.positionMs)}</span><span class="external-stage-dur"> / ${fmtClock(player.durationMs)}</span></div>
    <div class="external-stage-desc">当前为外置 mpv 模式：本页不会用浏览器解码或播放视频，起播、续播与切换上一集/下一集都会直接交给手机上的 ${label}。从外置 App 返回后会停在这里，保留返回时的播放进度。</div>
    <div class="external-stage-actions">
      <button class="btn primary" id="pl-ext-reopen" type="button">${icon('external', 16)} ${player.status === 'paused' ? `继续用 ${label} 播放` : `打开 ${label}`}</button>
      <button class="btn ghost" id="pl-ext-copy" type="button">${icon('link', 15)} 复制流地址</button>
      <button class="btn ghost" id="pl-ext-browser" type="button">${icon('play', 15)} 临时改用浏览器播放</button>
    </div>
    <div class="hint external-stage-hint" id="pl-ext-hint">${icon('info', 14)} <span>点「临时改用浏览器播放」只对当前这一集生效；设置页「启用外置 mpv 播放」已开启，下一集/重新起播仍会交给 ${label}。关闭该开关可恢复默认浏览器播放。</span></div>
  </div>`;
}

async function switchToBrowserPlayback() {
  const player = S.player;
  if (!player) return;
  S.ui.player.forceBrowserToken = player.playToken || '';
  if (player.external && player.external.active) {
    await finishExternalPlayback({}, { notice: '已切回网页播放' });
    return;
  }
  // 待机态：直接挂载浏览器播放器并按当前进度暂停加载
  S.ui.player.renderedKey = '';
  if (S.ui.route.name === 'player') renderPlayer();
  else {
    browserPlayer.sync(player, { autoFullscreen: false });
    applyPlayerState(player);
  }
}

function wireExternalStage(view) {
  const reopen = $('#pl-ext-reopen', view);
  if (reopen) reopen.addEventListener('click', () => openExternalPlayer());
  const copyBtn = $('#pl-ext-copy', view);
  if (copyBtn) copyBtn.addEventListener('click', async () => {
    copyBtn.disabled = true;
    try {
      const info = await post('/api/player/external', { platform: 'other', origin: location.origin }, { timeout: 15000 });
      const ok = await copyText(info.streamUrl || '');
      toast(ok ? '已复制视频流地址' : '复制失败，请手动复制', ok ? 'success' : 'error');
    } catch (error) {
      toast(error.message || '获取流地址失败', 'error');
    } finally {
      copyBtn.disabled = false;
    }
  });
  const ret = $('#pl-ext-return', view);
  if (ret) ret.addEventListener('click', () => switchToBrowserPlayback());
  const browserBtn = $('#pl-ext-browser', view);
  if (browserBtn) browserBtn.addEventListener('click', () => switchToBrowserPlayback());
}

/** 外置模式起播/自动下一集：页面渲染后自动把播放交给外置 App（无需先经过浏览器解码）。 */
function maybeAutoStartExternal() {
  if (S.ui.route.name !== 'player') return;
  const player = S.player;
  if (!isExternalOnlyPlayer(player)) return;
  if (!player.media || !player.playToken) return;
  if (player.status !== 'playing' || player.paused) return;
  if (player.external && player.external.active) return;
  if (S.ui.player.autoExternalToken === player.playToken) return;
  S.ui.player.autoExternalToken = player.playToken;
  const token = player.playToken;
  setTimeout(() => {
    const current = S.player;
    if (!current || current.playToken !== token) return;
    if (S.ui.route.name !== 'player') return;
    if (!isExternalOnlyPlayer(current)) return;
    if (current.status !== 'playing' || current.paused) return;
    if (current.external && current.external.active) return;
    openExternalPlayer();
  }, 100);
}

function openExternalInfoModal(res, opts = {}) {
  if (!res) return null;
  const platform = res.platform || 'other';
  const appHint = platform === 'ios'
    ? 'iPhone / iPad（iOS 18 及以上）：安装 Outplayer（mpv/ffmpeg 内核），点击「外置 mpv 播放」即可自动唤起并带入起播位置与弹幕字幕。'
    : platform === 'android'
      ? 'Android：安装 mpv-android（Chrome 浏览器支持 intent:// 直接唤起）；未安装时可在下方复制签名流地址到其他播放器打开。'
      : '当前浏览器不是 Android / iOS（手机/平板）环境，无法直接唤起外置 App。请在手机浏览器打开本页后点击「外置 mpv 播放」，或复制下方视频流地址到支持 mpv 的播放器打开（Android 推荐 mpv-android，iOS 18+ 推荐 Outplayer）。';
  const rows = [
    ['视频流地址（服务端签名代理，支持 Range / HLS 分片）', res.streamUrl || ''],
    res.subtitleUrl ? ['弹幕字幕地址（ASS，可在外置播放器中手动添加字幕）', res.subtitleUrl] : null,
  ].filter(Boolean);
  const modal = openModal({
    title: '外置 mpv 播放',
    html: `<div class="external-info">
      <p class="card-desc">${opts.fallback ? '未检测到 mpv-android，本次外置播放已取消。' : ''}${esc(appHint)}</p>
      ${rows.map(([title, value]) => `<label class="field"><span class="field-label">${esc(title)}</span><input class="input" type="text" readonly value="${esc(value)}" onclick="this.select()"></label>`).join('')}
      <div class="hint">${icon('info', 14)} 流地址已带本次播放会话的签名，所需 Referer / Cookie 由服务端代理注入，外置播放器无需再填请求头；地址在当前播放会话结束后失效，重新播放后请重新获取。</div>
      <div class="modal-actions"><button class="btn ghost" data-act="close" type="button">关闭</button>${res.streamUrl ? `<button class="btn primary" data-act="copy" type="button">${icon('link', 16)} 复制视频流地址</button>` : ''}</div>
    </div>`,
  });
  const copyBtn = modal.body.querySelector('[data-act="copy"]');
  if (copyBtn) copyBtn.addEventListener('click', async () => {
    const ok = await copyText(res.streamUrl || '');
    toast(ok ? '已复制视频流地址' : '复制失败，请长按输入框手动复制', ok ? 'success' : 'error');
  });
  const closeBtn = modal.body.querySelector('[data-act="close"]');
  if (closeBtn) closeBtn.addEventListener('click', modal.close);
  return modal;
}

let externalBusy = false;
let externalHintTimer = 0;

function scheduleExternalHint(res) {
  if (externalHintTimer) clearTimeout(externalHintTimer);
  externalHintTimer = setTimeout(() => {
    externalHintTimer = 0;
    if (document.visibilityState !== 'visible') return;
    const player = S.player;
    const since = res && res.player && res.player.external ? res.player.external.since : 0;
    if (!player || !player.external || !player.external.active || (since && player.external.since !== since)) return;
    const hint = document.getElementById('pl-ext-hint');
    if (!hint) return;
    const label = externalAppLabel(player);
    const where = res && res.platform === 'ios' ? 'iOS 18+ 的 Outplayer' : 'mpv-android（Chrome 浏览器）';
    hint.innerHTML = `${icon('warning', 14)} <span>页面仍未跳转：请确认已安装 ${esc(label)}（${esc(where)}）。可点「重新打开」，或复制流地址到播放器手动打开。</span>`;
  }, 2600);
}

/** 把当前播放交给手机上的外置 mpv 类 App（Android → mpv-android，iOS 18+ → Outplayer）。 */
async function openExternalPlayer() {
  if (!S.player || !S.player.headless || S.playbackMode !== 'browser') return;
  const active = !!(S.player.external && S.player.external.active);
  if (!active && !externalMpvEnabled()) {
    toast('外置 mpv 播放已在设置中关闭', 'error');
    return;
  }
  if (externalBusy) return;
  externalBusy = true;
  try {
    const platform = detectClientPlatform();
    const payload = { platform, origin: location.origin };
    if (!active) {
      payload.positionMs = browserPlayer.active ? browserPlayer.currentPositionMs() : Math.round(S.player.positionMs || 0);
    }
    const res = await post('/api/player/external', payload, { timeout: 15000 });
    if (res && res.player) applyPlayerState(res.player);
    updatePlayerBar();
    if (S.ui.route.name === 'player') {
      if (S.ui.player.renderedKey !== mediaIdentity(S.player)) renderPlayer();
      else updatePlayerDynamic();
    }
    if (res && res.launchUrl) {
      toast(`正在打开 ${res.label || '外置播放器'}…`, 'info', 1800);
      scheduleExternalHint(res);
      window.location.href = res.launchUrl;
    } else {
      openExternalInfoModal(res, {});
    }
  } catch (error) {
    toast(error.message || '无法启动外置播放器', 'error');
  } finally {
    externalBusy = false;
  }
}

/** 从外置 App 返回网页：结束外置状态，停在（可选的）回传进度，网页播放器可按此位置继续播放。 */
async function finishExternalPlayback(patch = {}, opts = {}) {
  const player = S.player;
  if (!player || !player.external || !player.external.active) return;
  if (externalBusy) return;
  externalBusy = true;
  try {
    const body = {};
    if (S.player && S.player.playToken) body.playToken = S.player.playToken;
    const hasPosition = patch && patch.positionMs !== undefined && patch.positionMs !== null && Number.isFinite(Number(patch.positionMs)) && Number(patch.positionMs) >= 0;
    if (hasPosition) body.positionMs = Math.round(Number(patch.positionMs));
    const hasDuration = patch && patch.durationMs !== undefined && patch.durationMs !== null && Number.isFinite(Number(patch.durationMs)) && Number(patch.durationMs) > 0;
    if (hasDuration) body.durationMs = Math.round(Number(patch.durationMs));
    const state = await post('/api/player/external/end', body, { timeout: 15000 });
    applyPlayerState(state);
    updatePlayerBar();
    if (S.ui.route.name === 'player') {
      if (S.ui.player.renderedKey !== mediaIdentity(S.player)) renderPlayer();
      else updatePlayerDynamic();
    }
    if (opts.notice) toast(opts.notice, 'info', 2200);
  } catch (error) {
    if (!opts.silent) toast(error.message || '切回网页播放失败', 'error');
  } finally {
    externalBusy = false;
  }
}

function parseExternalReturnParams() {
  let params;
  try { params = new URLSearchParams(location.search || ''); } catch (e) { return null; }
  // 部分外置 App 会把回调参数追加在 # 之后（#/player&position=123 之类），一并兼容
  const hashRaw = location.hash || '';
  const hashCut = hashRaw.search(/[?&]/);
  if (hashCut >= 0) {
    try {
      const extra = new URLSearchParams(hashRaw.slice(hashCut + 1));
      for (const [key, value] of extra.entries()) {
        if (!params.has(key)) params.append(key, value);
      }
    } catch (e) { /* ignore */ }
  }
  const flag = params.get('external') || '';
  if (!flag) return null;
  const num = (...keys) => {
    for (const key of keys) {
      const raw = params.get(key);
      if (raw === null || raw === '') continue;
      const value = Number(raw);
      if (Number.isFinite(value)) return value;
    }
    return null;
  };
  // Outplayer 关闭播放器后经 x-success 回传的播放信息（position / duration 为秒）
  const posSec = num('position', 'currentTime');
  const durSec = num('duration', 'totalTime');
  const positionMs = posSec !== null && posSec >= 0 && posSec < 86400 * 7 ? Math.round(posSec * 1000) : undefined;
  const durationMs = durSec !== null && durSec > 0 && durSec < 86400 * 7 ? Math.round(durSec * 1000) : undefined;
  const cleanHash = hashRaw.replace(/[?&].*$/, '');
  try { history.replaceState(null, '', location.pathname + cleanHash); } catch (e) { /* ignore */ }
  return { flag, positionMs, durationMs };
}

/** 把外置 App 回传的进度写回服务端（即使页面可见性已提前结束了外置会话，也会补正最近一次外置进度）。 */
async function applyExternalReturnProgress(info) {
  const player = S.player;
  if (!player) return;
  const active = !!(player.external && player.external.active);
  const hasPos = info && (info.positionMs !== undefined || info.durationMs !== undefined);
  if (active) {
    await finishExternalPlayback({ positionMs: info.positionMs, durationMs: info.durationMs }, { silent: true });
    return;
  }
  if (!hasPos || !player.playToken) return;
  const body = { playToken: player.playToken };
  if (info.positionMs !== undefined) body.positionMs = info.positionMs;
  if (info.durationMs !== undefined) body.durationMs = info.durationMs;
  try {
    const state = await post('/api/player/external/end', body, { timeout: 15000 });
    if (state && typeof state === 'object' && state.status) {
      applyPlayerState(state);
      updatePlayerBar();
      if (S.ui.route.name === 'player') {
        if (S.ui.player.renderedKey !== mediaIdentity(S.player)) renderPlayer();
        else updatePlayerDynamic();
      }
    }
  } catch (e) { /* ignore */ }
}

async function handleExternalUrlFlags() {
  const info = parseExternalReturnParams();
  if (!info) return;
  if (info.flag === 'return') {
    await applyExternalReturnProgress(info);
    if (S.ui.route.name === 'player') updatePlayerDynamic();
    return;
  }
  if (info.flag === 'fallback') {
    const player = S.player;
    if (player && player.external && player.external.active) {
      await finishExternalPlayback({}, { silent: true });
    }
    try {
      const res = await post('/api/player/external', { platform: 'other', origin: location.origin }, { timeout: 15000 });
      openExternalInfoModal(res, { fallback: true });
    } catch (error) {
      toast(error.message || '无法获取外置播放地址', 'error');
    }
  }
}

let externalReturnTimer = 0;
function cancelExternalReturnFinish() {
  if (!externalReturnTimer) return;
  clearTimeout(externalReturnTimer);
  externalReturnTimer = 0;
}

function scheduleExternalReturnFinish() {
  if (externalReturnTimer) return;
  // 回到本页时先等一小会儿：Outplayer 会通过 x-success 带着真实 position 回到本页并整页跳转，
  // 避免 visibilitychange 先用外推进度结束外置状态而丢掉回调里的真实进度。
  externalReturnTimer = setTimeout(() => {
    externalReturnTimer = 0;
    const player = S.player;
    if (document.visibilityState !== 'visible') return;
    if (player && player.external && player.external.active) finishExternalPlayback({}, { silent: true });
  }, 1800);
}

function wireExternalReturnWatchers() {
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState !== 'visible') return;
    const player = S.player;
    if (player && player.external && player.external.active) scheduleExternalReturnFinish();
  });
  window.addEventListener('pagehide', cancelExternalReturnFinish);
}

function diagHtml(player) {
  const v = player.video || {};
  const tenBit = isTenBit(v);
  if (player.headless) {
    const typeLabel = { hls: 'HLS (m3u8)', flv: 'HTTP-FLV', mpegts: 'MPEG-TS', file: '直接文件', dash: 'DASH (不支持)' }[player.streamType] || player.streamType || '—';
    const items = [
      ['分辨率', v.width && v.height ? `${v.width}×${v.height}` : '—'],
      ['流类型', player.format || typeLabel],
      ['视频编码', v.codec || '由浏览器识别'],
      ['像素格式', v.pixelFormat || '浏览器内部'],
      ['硬件解码', v.hwdec || '浏览器 / 系统'],
      ['帧率', v.fps ? `${v.fps} fps` : '—'],
      ['时长', fmtClock(player.durationMs)],
      ['播放器', player.external && player.external.active ? `外置 ${externalAppLabel(player)}（手机 App 解码）` : '浏览器 <video>（本地解码）'],
    ];
    const tc = player.transcode;
    if (tc && tc.url && !(player.external && player.external.active)) {
      const tcMode = tc.state === 'ready'
        ? (tc.mode === 'vaapi' ? 'VAAPI 硬解硬编' : 'CPU libx264')
        : '正在读取原片信息';
      const tcParts = [tcMode];
      if (tc.durationMs > 0 || player.durationMs > 0) tcParts.push(`原片 ${fmtClock(tc.durationMs || player.durationMs)}`);
      if (tc.segmentSec) tcParts.push(`${tc.segmentSec}s 分片`);
      if (tc.prefetch) tcParts.push(`预取 ${tc.prefetch} 片`);
      items.push(['服务端转码', tcParts.join(' · ')]);
    }
    return items.map(([label, value, cls]) => `<div class="diag-item"><div class="diag-label">${esc(label)}</div><div class="diag-value ${cls || ''}">${esc(value)}</div></div>`).join('');
  }
  const items = [
    ['分辨率', v.width && v.height ? `${v.width}×${v.height}` : '—'],
    ['视频编码', v.codec || '—'],
    ['像素格式', v.pixelFormat || '—', tenBit ? 'ok' : ''],
    ['硬件解码', v.hwdec || '—'],
    ['帧率', v.fps ? `${v.fps} fps` : '—'],
    ['色彩空间', [v.primaries, v.colormatrix, v.gamma].filter(Boolean).join(' / ') || '—'],
    ['HDR 元数据', v.hdr ? '检测到 HDR' : (v.primaries ? 'SDR' : '—')],
    ['时长', fmtClock(player.durationMs)],
    ['容器', player.format || '—'],
    ['播放器', (player.tracks && player.tracks.video && player.tracks.video.length) ? 'mpv (原生窗口)' : 'mpv'],
  ];
  return items.map(([label, value, cls]) => `<div class="diag-item"><div class="diag-label">${esc(label)}</div><div class="diag-value ${cls || ''}">${esc(value)}</div></div>`).join('');
}

function trackOptionsHtml(tracks, noneLabel) {
  const list = tracks || [];
  return `<option value="no">${esc(noneLabel)}</option>` + list.map((track, index) => {
    const bits = [];
    if (track.title) bits.push(track.title);
    if (track.lang) bits.push(track.lang);
    if (!track.title && !track.lang) bits.push(`轨道 ${index + 1}`);
    if (track.codec) bits.push(track.codec);
    if (track.external) bits.push('外挂');
    const label = bits.join(' · ');
    return `<option value="${track.id}" ${track.selected ? 'selected' : ''}>${esc(label)}</option>`;
  }).join('');
}

function tracksHtml(player) {
  const tracks = player.tracks || { audio: [], sub: [], video: [] };
  const subs = player.subs || [];
  if (player.headless) {
    return `<div class="hint">${icon('info', 14)} 浏览器本地解码模式下，视频内嵌音轨/字幕由浏览器自行处理；自动/手动弹幕由页面叠加渲染。远程模式暂不支持切换内嵌轨道与加载外挂字幕。</div>`;
  }
  const dmId = player.danmaku && player.danmaku.trackId;
  const subTracks = (tracks.sub || []).map((track) => Object.assign({}, track, { title: track.id === dmId ? '弹幕' : (track.title || '') }));
  return `<div class="tracks-grid">
    <label class="field"><span class="field-label">音轨</span><select class="select track-select" id="track-audio" data-kind="audio">${trackOptionsHtml(tracks.audio, tracks.audio && tracks.audio.length ? '关闭音轨' : '无音轨')}</select></label>
    <label class="field"><span class="field-label">字幕 / 弹幕轨道</span><select class="select track-select" id="track-sub" data-kind="sub">${trackOptionsHtml(subTracks, '关闭字幕')}</select></label>
    <label class="field"><span class="field-label">视频轨</span><select class="select track-select" id="track-video" data-kind="video">${trackOptionsHtml(tracks.video, '自动')}</select></label>
  </div>
  ${subs.length ? `<div class="subs-list"><div class="field-label">影片外挂字幕</div>${subs.map((sub, index) => `<div class="sub-row"><span>${esc(sub.name || '字幕')}${sub.lang ? ` <span class="muted small">${esc(sub.lang)}</span>` : ''}</span><button class="btn ghost small js-load-sub" type="button" data-sub-index="${index}">${icon('download', 14)} 加载到 mpv</button></div>`).join('')}</div>` : ''}`;
}

function danmakuPanelHtml(player, dm) {
  const status = dm.status || 'off';
  const loaded = status === 'loaded';
  const on = status !== 'off';
  return `<div class="dm-status dm-status-${esc(status)}">
      <div class="dm-status-title">${esc(danmakuText(dm))}</div>
      <div class="dm-status-desc muted small">${player.headless
        ? '自动/手动弹幕由服务端匹配后，在当前页面视频画面上叠加渲染（Canvas）。'
        : '自动/手动弹幕会转换为 ASS 字幕，由 mpv 叠加在 10bit 画面之上渲染。'}</div>
    </div>
    <div class="dm-actions">
      ${on ? `<button class="btn ghost small js-dm-toggle" type="button">${icon('x', 14)} 关闭弹幕</button>` : `<button class="btn primary small js-dm-enable" type="button">${icon('danmaku', 15)} 开启弹幕</button>`}
      <button class="btn ghost small js-dm-auto" type="button">${icon('refresh', 14)} 自动匹配</button>
      <button class="btn ghost small js-dm-manual" type="button">${icon('search', 14)} 手动搜索</button>
      ${on && !loaded ? `<button class="btn ghost small js-dm-manual" type="button">${icon('list', 14)} 选择分集</button>` : ''}
    </div>
    ${dm.name ? `<div class="dm-loaded muted small">当前弹幕：${esc(dm.name)}${loaded ? `（${dm.count} 条）` : ''}</div>` : ''}`;
}

function partyMiniHtml(isParty, follower, partyInfo) {
  if (!isParty) {
    return `<div class="muted small">还没有加入房间。可以先开始播放，再创建房间邀请其他人一起看；也可以输入 6 位房间码加入。</div>
      <div class="quick-actions"><button class="btn ghost small js-goto-party" type="button">${icon('users', 15)} 创建 / 加入一起看</button></div>`;
  }
  const p = S.party;
  return `<div class="party-mini">
    <div class="party-mini-row"><span class="muted small">房间</span><strong>${esc(p.roomCode)}</strong><span class="badge ${p.isHost ? 'badge-accent' : ''}">${p.isHost ? '房主' : p.isController ? '同步设备' : follower ? '跟随中' : '可控制'}</span></div>
    <div class="party-mini-row"><span class="muted small">同步状态</span><span>${p.playback && p.playback.playing ? '播放中' : '已暂停'} · ${p.playback && p.playback.idle ? '房间待播放' : '已加载影片'}</span></div>
    <div class="quick-actions"><button class="btn ghost small js-goto-party" type="button">${icon('users', 15)} 进入房间</button></div>
  </div>`;
}

function participantName(id) {
  const p = (S.party.participants || []).find((item) => item.id === id);
  return p ? p.nickname : (id === (S.party.participantId || '') ? '我' : '未知成员');
}


function wireDanmakuPanel(root) {
  $$('.js-dm-toggle', root).forEach((btn) => {
    btn.onclick = async () => {
      try { await post('/api/danmaku/disable'); toast('弹幕已关闭', 'info', 1600); }
      catch (error) { toast(error.message || '操作失败', 'error'); }
    };
  });
  $$('.js-dm-enable', root).forEach((btn) => {
    btn.onclick = async () => {
      try {
        const res = await post('/api/danmaku/enable');
        mergeDanmakuState(res.state);
        if (res.state.status === 'loaded') toast(`已加载 ${res.state.count} 条弹幕`, 'success');
        else if (res.state.status === 'empty') toast(res.state.error || '该影片没有可用弹幕', 'info');
        else toast('弹幕已开启', 'info');
        if (S.ui.route.name === 'player') renderPlayer();
      } catch (error) { toast(error.message || '开启弹幕失败', 'error'); }
    };
  });
  $$('.js-dm-auto', root).forEach((btn) => {
    btn.onclick = async () => {
      try {
        const res = await post('/api/danmaku/auto');
        mergeDanmakuState(res.state);
        toast(res.state.status === 'loaded' ? `已加载 ${res.state.count} 条弹幕` : (res.state.error || '没有找到弹幕'), res.state.status === 'loaded' ? 'success' : 'info');
        if (S.ui.route.name === 'player') renderPlayer();
      } catch (error) { toast(error.message || '自动匹配弹幕失败', 'error'); }
    };
  });
  $$('.js-dm-manual', root).forEach((btn) => { btn.onclick = openDanmakuModal; });
}

function wirePlayer() {
  const view = $('#view');
  const bind = (selector, event, handler) => { const node = $(selector, view); if (node) node.addEventListener(event, handler); };
  bind('#pl-play', 'click', () => playerAction('toggle'));
  bind('#pl-pause', 'click', () => playerAction('pause'));
  bind('#pl-prev', 'click', () => playerAction('prev'));
  bind('#pl-next', 'click', () => playerAction('next'));
  bind('#pl-stop', 'click', () => playerAction('stop'));
  bind('#pl-mute', 'click', () => playerAction('mute', { muted: !(S.player && S.player.muted) }));
  bind('#pl-fullscreen', 'click', () => playerAction('fullscreen', { fullscreen: !(S.player && S.player.fullscreen) }));
  bind('#pl-external', 'click', () => openExternalPlayer());
  bind('#pl-speed', 'change', (event) => playerAction('speed', { speed: Number(event.target.value) }));
  bind('#pl-volume', 'input', (event) => {
    S.ui.player.volumeDrag = true;
    const label = $('#pl-vol-val', view);
    if (label) label.textContent = `${Math.round(Number(event.target.value))}%`;
  });
  bind('#pl-volume', 'change', (event) => {
    S.ui.player.volumeDrag = false;
    playerAction('volume', { volume: Number(event.target.value) });
  });
  bind('#pl-progress', 'input', (event) => {
    S.ui.player.progressDrag = true;
    const label = $('#pl-time-cur', view);
    if (label) label.textContent = fmtClock(Number(event.target.value));
  });
  bind('#pl-progress', 'change', (event) => {
    S.ui.player.progressDrag = false;
    playerAction('seek', { positionMs: Number(event.target.value) });
  });
  $$('.track-select', view).forEach((select) => {
    select.addEventListener('change', () => {
      const value = select.value;
      const kind = select.dataset.kind;
      playerAction('track', { kind, id: value === 'no' ? 'no' : (/^\d+$/.test(value) ? Number(value) : value) });
    });
  });
  $$('.js-load-sub', view).forEach((btn) => {
    btn.addEventListener('click', async () => {
      const sub = ((S.player && S.player.subs) || [])[Number(btn.dataset.subIndex)];
      if (!sub) return;
      btn.disabled = true;
      try {
        await post('/api/player/sub', { url: sub.url, title: sub.name || '字幕' });
        toast('字幕已加载到 mpv', 'success', 2000);
      } catch (error) {
        toast(error.message || '加载字幕失败', 'error');
      } finally {
        btn.disabled = false;
      }
    });
  });
  wireDanmakuPanel(view);
  $$('.js-goto-party', view).forEach((btn) => btn.addEventListener('click', () => navigate('#/party')));
  $$('.js-goto-settings', view).forEach((btn) => btn.addEventListener('click', () => navigate('#/settings')));
  $$('.js-open-direct', view).forEach((btn) => btn.addEventListener('click', openDirectModal));
  $$('.js-open-external', view).forEach((btn) => btn.addEventListener('click', () => openExternalPlayer()));
  const detailBtn = $('.js-player-detail', view);
  if (detailBtn) detailBtn.addEventListener('click', () => {
    const media = S.player && S.player.media;
    if (media && media.siteKey && media.vodId && media.siteKey !== '__direct__') {
      openDetailRoute(media.siteKey, media.vodId);
    }
  });
}

const playerAction = async (action, payload = {}) => {
  const follower = S.party && S.party.joined && !S.party.canControl;
  const headless = !!(S.player && S.player.headless);
  // 外置 mpv 模式：播放/继续直接唤起外置 App，绝不回退到浏览器解码
  if (headless && !follower && isExternalOnlyPlayer(S.player)
      && !(S.player.external && S.player.external.active)
      && (action === 'resume' || action === 'toggle' || action === 'play')) {
    await openExternalPlayer();
    return;
  }
  // 浏览器模式下把 toggle 固化为当前视频状态对应的 pause/resume，避免“浏览器 pause 上报”与
  // 服务端 toggle 竞态导致暂停后又被恢复；同时让 API 与用户看到的本地动作一致。
  if (headless && browserPlayer.active && action === 'toggle' && !follower) {
    action = browserPlayer.isPaused() ? 'resume' : 'pause';
  }
  // 浏览器本地解码模式下，先同步 DOM 播放器再请求服务端：既保留用户手势（自动播放/全屏），
  // 也让暂停、拖动、音量、倍速立即生效；服务端随后下发的 command 是幂等的。
  if (headless && browserPlayer.active && !follower) {
    switch (action) {
      case 'pause': browserPlayer.pauseDirect(); break;
      case 'resume': browserPlayer.resumeDirect(); break;
      case 'toggle': browserPlayer.toggleDirect(); break;
      case 'seek': browserPlayer.seekDirect(Number(payload.positionMs) || 0); break;
      case 'seekBy': browserPlayer.seekByDirect(Number(payload.deltaMs) || 0); break;
      case 'volume': browserPlayer.setVolumeDirect(Number(payload.volume) || 0); break;
      case 'mute': browserPlayer.setMuteDirect(!!payload.muted); break;
      case 'speed': browserPlayer.setSpeedDirect(Number(payload.speed) || 1); break;
      case 'fullscreen': browserPlayer.fullscreenDirect(); break;
      default: break;
    }
  }
  try {
    const state = await post(`/api/player/${action}`, payload);
    if (state && typeof state === 'object' && state.status) {
      const next = action === 'stop'
        ? state
        : Object.assign({}, S.player || {}, state, { danmaku: (S.player && S.player.danmaku) || state.danmaku });
      applyPlayerState(next);
      updatePlayerBar();
      if (S.ui.route.name === 'player') {
        if (S.ui.player.renderedKey !== mediaIdentity(S.player)) renderPlayer();
        else updatePlayerDynamic();
      }
    }
  } catch (error) {
    toast(error.message || '操作失败', 'error');
  }
};

function updatePlayerDynamic() {
  if (S.ui.route.name !== 'player') return;
  const view = $('#view');
  const player = S.player;
  if (!view || !player || !player.media) return;
  const key = mediaIdentity(player);
  if (S.ui.player.renderedKey !== key) {
    renderPlayer();
    return;
  }
  const externalActive = !!(player.headless && player.external && player.external.active);
  const externalOnly = isExternalOnlyPlayer(player);
  const stageKey = externalActive ? `${player.external.since}|${player.external.target}` : (externalOnly ? `standby|${player.playToken}` : '');
  if ((S.ui.player.stageKey || '') !== stageKey) {
    renderPlayer();
    return;
  }
  const setText = (selector, text) => { const node = $(selector, view); if (node) node.textContent = text; };
  setText('#pl-status', playerStatusText(player));
  setText('#pl-time-dur', fmtClock(player.durationMs));
  setText('#pl-title', player.media.vodName || player.media.vodId || '');
  setText('#pl-episode', player.media.episodeName || '');
  if (externalActive || externalOnly) setText('#pl-ext-time', fmtClock(player.positionMs));
  const progress = $('#pl-progress', view);
  if (progress && !S.ui.player.progressDrag) {
    progress.max = String(Math.max(1000, player.durationMs || 0));
    progress.value = String(Math.min(player.positionMs || 0, Math.max(1000, player.durationMs || 0)));
    setText('#pl-time-cur', fmtClock(player.positionMs));
  } else if (progress && S.ui.player.progressDrag) {
    progress.max = String(Math.max(1000, player.durationMs || 0));
  } else {
    setText('#pl-time-cur', fmtClock(player.positionMs));
  }
  const playBtn = $('#pl-play', view);
  if (playBtn) {
    const follower = S.party && S.party.joined && !S.party.canControl;
    playBtn.disabled = !!follower;
    playBtn.innerHTML = icon(player.status === 'loading' ? 'stop' : player.paused ? 'play' : 'pause', 26);
  }
  const prevBtn = $('#pl-prev', view);
  if (prevBtn) prevBtn.disabled = !player.hasPrev;
  const nextBtn = $('#pl-next', view);
  if (nextBtn) nextBtn.disabled = !player.hasNext;
  const stopBtn = $('#pl-stop', view);
  if (stopBtn) stopBtn.disabled = !!(S.party && S.party.joined && !S.party.canControl);
  const volume = $('#pl-volume', view);
  if (volume && !S.ui.player.volumeDrag) volume.value = String(Math.round(player.volume || 0));
  if (!S.ui.player.volumeDrag) setText('#pl-vol-val', `${Math.round(player.volume || 0)}%`);
  const muteBtn = $('#pl-mute', view);
  if (muteBtn) muteBtn.innerHTML = icon(player.muted ? 'mute' : 'volume', 19);
  const speed = $('#pl-speed', view);
  if (speed && document.activeElement !== speed) {
    const value = String(player.speed || 1);
    if (Array.from(speed.options).some((opt) => Math.abs(Number(opt.value) - Number(value)) < 0.01)) speed.value = value;
    else if (Array.from(speed.options).some((opt) => opt.value === value)) speed.value = value;
  }
  const diag = $('#pl-diag', view);
  if (diag) diag.innerHTML = diagHtml(player);
  const badge = $('#pl-10bit-badge', view);
  if (badge) {
    if (player.headless) {
      const v = player.video || {};
      if (externalActive) {
        badge.className = 'diag-badge ok';
        badge.textContent = `外置 ${externalAppLabel(player)} 解码`;
      } else if (externalOnly) {
        badge.className = 'diag-badge ok';
        badge.textContent = `外置 ${externalAppLabel(player)} 模式`;
      } else {
        badge.className = `diag-badge ${v.width && v.height ? 'ok' : ''}`;
        badge.textContent = v.width && v.height ? `浏览器本地解码 ${v.width}×${v.height}` : '浏览器本地解码';
      }
    } else {
      const ten = isTenBit(player.video);
      badge.className = `diag-badge ${ten ? 'ok' : ''}`;
      badge.textContent = ten ? '10bit 已由 mpv 原生解码' : '8bit / 未检测到 10bit';
    }
  }
  const tracksSig = JSON.stringify([player.tracks, player.subs, player.danmaku && player.danmaku.trackId]);
  if (tracksSig !== S.ui.player.tracksSig) {
    S.ui.player.tracksSig = tracksSig;
    const wrap = $('#pl-tracks-wrap', view);
    if (wrap) {
      wrap.innerHTML = tracksHtml(player);
      wireTracksAgain(wrap);
    }
  }
  const dm = player.danmaku || {};
  const dmSig = JSON.stringify([dm.status, dm.count, dm.name, dm.source, dm.provider, dm.error, S.party && S.party.joined, S.party && S.party.canControl]);
  if (dmSig !== S.ui.player.dmSig) {
    S.ui.player.dmSig = dmSig;
    const pill = $('#pl-dm-pill', view);
    if (pill) {
      pill.className = `dm-pill dm-${esc(dm.status || 'off')}`;
      pill.textContent = dm.status === 'loaded' ? '已加载' : dm.status === 'loading' ? '加载中' : dm.status === 'failed' ? '失败' : dm.status === 'empty' ? '暂无' : dm.status === 'off' ? '已关闭' : '未加载';
    }
    const wrap = $('#pl-dm-wrap', view);
    if (wrap) {
      wrap.innerHTML = danmakuPanelHtml(player, dm);
      wireDanmakuPanel(wrap);
    }
  }
  const partyWrap = $('#pl-party-wrap', view);
  const partySig = JSON.stringify([S.party && S.party.joined, S.party && S.party.roomCode, S.party && S.party.canControl, S.party && S.party.isHost, S.party && S.party.isController, S.party && S.party.playback && S.party.playback.playing, S.party && S.party.playback && S.party.playback.idle]);
  if (partyWrap && partyWrap.dataset.sig !== partySig) {
    partyWrap.dataset.sig = partySig;
    const isParty = S.party && S.party.joined;
    const follower = isParty && !S.party.canControl;
    partyWrap.innerHTML = partyMiniHtml(isParty, follower, player.media.party);
    $$('.js-goto-party', partyWrap).forEach((btn) => {
      btn.onclick = () => navigate('#/party');
    });
  }
  const notice = $('.player-notice', view);
  if (notice) {
    const follower = S.party && S.party.joined && !S.party.canControl;
    notice.style.display = follower ? '' : 'none';
    if (follower) notice.innerHTML = `${icon('users', 15)} 正在跟随一起看房间同步（同步设备：${esc(participantName(S.party.controllerId))}），播放由房主/授权成员控制。`;
  }
  // 外置播放器播放期间：本页只保留「停止播放」与覆盖层里的重新打开/复制/切回，其他控制交给外置 App。
  if (externalActive) {
    ['#pl-play', '#pl-prev', '#pl-next', '#pl-mute', '#pl-volume', '#pl-speed', '#pl-fullscreen', '#pl-progress', '#pl-external'].forEach((selector) => {
      const node = $(selector, view);
      if (node) node.disabled = true;
    });
    $$('.js-open-external', view).forEach((btn) => { btn.disabled = true; });
    const extBtn = $('#pl-external', view);
    if (extBtn) extBtn.classList.add('active');
  }
  maybeAutoStartExternal();
}

function wireTracksAgain(root) {
  $$('.track-select', root).forEach((select) => {
    select.addEventListener('change', () => {
      const value = select.value;
      playerAction('track', { kind: select.dataset.kind, id: value === 'no' ? 'no' : (/^\d+$/.test(value) ? Number(value) : value) });
    });
  });
  $$('.js-load-sub', root).forEach((btn) => {
    btn.addEventListener('click', async () => {
      const sub = ((S.player && S.player.subs) || [])[Number(btn.dataset.subIndex)];
      if (!sub) return;
      btn.disabled = true;
      try {
        await post('/api/player/sub', { url: sub.url, title: sub.name || '字幕' });
        toast('字幕已加载到 mpv', 'success', 2000);
      } catch (error) {
        toast(error.message || '加载字幕失败', 'error');
      } finally {
        btn.disabled = false;
      }
    });
  });
}

// ------------------------------------------------------------------ player bar

function buildPlayerBar() {
  const bar = $('#playerbar');
  bar.innerHTML = `
    <div class="pb-poster" id="pb-poster"></div>
    <div class="pb-info">
      <div class="pb-title" id="pb-title">—</div>
      <div class="pb-sub" id="pb-sub"></div>
    </div>
    <button class="icon-btn" id="pb-prev" type="button" title="上一集">${icon('prev', 18)}</button>
    <button class="icon-btn primary" id="pb-play" type="button" title="播放 / 暂停">${icon('play', 20)}</button>
    <button class="icon-btn" id="pb-next" type="button" title="下一集">${icon('next', 18)}</button>
    <div class="pb-progress-wrap">
      <span class="pb-time" id="pb-cur">0:00</span>
      <div class="pb-progress" id="pb-progress"><div class="pb-progress-fill" id="pb-progress-fill"></div></div>
      <span class="pb-time" id="pb-dur">0:00</span>
    </div>
    <button class="icon-btn" id="pb-dm" type="button" title="弹幕状态">${icon('danmaku', 18)}<span class="pb-dot" id="pb-dm-dot"></span></button>
    <span class="pb-party" id="pb-party"></span>
    <button class="icon-btn" id="pb-expand" type="button" title="播放控制台">${icon('screen', 18)}</button>
    <button class="icon-btn" id="pb-stop" type="button" title="停止播放">${icon('x', 18)}</button>`;
  bar.classList.add('hidden');
  const openPlayer = () => navigate('#/player');
  $('#pb-poster').addEventListener('click', openPlayer);
  $('.pb-info', bar).addEventListener('click', openPlayer);
  $('#pb-play').addEventListener('click', () => {
    const p = S.player;
    if (!p) return;
    if (p.status === 'paused' || p.paused) playerAction('resume');
    else if (p.status === 'playing') playerAction('pause');
  });
  $('#pb-prev').addEventListener('click', () => playerAction('prev'));
  $('#pb-next').addEventListener('click', () => playerAction('next'));
  $('#pb-stop').addEventListener('click', () => playerAction('stop'));
  $('#pb-expand').addEventListener('click', () => navigate('#/player'));
  $('#pb-dm').addEventListener('click', () => navigate('#/player'));
  $('#pb-party').addEventListener('click', () => navigate('#/party'));
  $('#pb-progress').addEventListener('click', (event) => {
    const p = S.player;
    if (!p || !p.durationMs || p.status === 'idle' || (p.external && p.external.active)) return;
    const rect = event.currentTarget.getBoundingClientRect();
    const ratio = Math.min(1, Math.max(0, (event.clientX - rect.left) / rect.width));
    playerAction('seek', { positionMs: Math.round(ratio * p.durationMs) });
  });
}

function updatePlayerBar() {
  const bar = $('#playerbar');
  const p = S.player;
  if (!bar) return;
  if (!p || (!p.media && p.status === 'idle')) {
    bar.classList.add('hidden');
    document.body.classList.remove('has-player');
    return;
  }
  bar.classList.remove('hidden');
  document.body.classList.add('has-player');
  const media = p.media || {};
  const mini = $('#pb-poster');
  const picHtml = media.vodPic ? `<img class="mini-poster-img" src="${esc(media.vodPic)}" alt="">` : `<span class="poster-ph">${esc(Array.from(media.vodName || '影')[0])}</span>`;
  if (mini.dataset.pic !== (media.vodPic || '')) {
    mini.dataset.pic = media.vodPic || '';
    mini.innerHTML = picHtml;
    wireImages(bar);
  }
  $('#pb-title').textContent = media.vodName || '未知影片';
  const subParts = [];
  if (media.episodeName) subParts.push(media.episodeName);
  if (media.flag) subParts.push(media.flag);
  if (p.status && p.status !== 'idle') subParts.push(playerStatusText(p));
  $('#pb-sub').textContent = subParts.join(' · ');
  const externalActive = !!(p.headless && p.external && p.external.active);
  const playBtn = $('#pb-play');
  playBtn.innerHTML = icon(p.paused || p.status !== 'playing' ? 'play' : 'pause', 20);
  playBtn.disabled = externalActive;
  const prevBtn = $('#pb-prev');
  prevBtn.disabled = externalActive || !p.hasPrev;
  const nextBtn = $('#pb-next');
  nextBtn.disabled = externalActive || !p.hasNext;
  const stopBtn = $('#pb-stop');
  stopBtn.disabled = !!(S.party && S.party.joined && !S.party.canControl);
  const dur = p.durationMs || 0;
  $('#pb-cur').textContent = fmtTime(p.positionMs);
  $('#pb-dur').textContent = fmtTime(dur);
  $('#pb-progress-fill').style.width = `${dur > 0 ? Math.min(100, Math.max(0, (p.positionMs / dur) * 100)) : 0}%`;
  const dm = p.danmaku || {};
  const dot = $('#pb-dm-dot');
  if (dot) {
    dot.className = `pb-dot ${dm.status === 'loaded' ? 'ok' : dm.status === 'loading' ? 'load' : dm.status === 'failed' ? 'err' : 'off'}`;
  }
  const partyEl = $('#pb-party');
  if (partyEl) {
    partyEl.innerHTML = S.party && S.party.joined ? `${icon('users', 14)} ${esc(S.party.roomCode)}` : '';
    partyEl.style.display = S.party && S.party.joined ? '' : 'none';
  }
}

// ------------------------------------------------------------------ party view

async function renderParty() {
  const view = $('#view');
  const p = S.party || {};
  const prevScroll = (() => { const list = $('#party-chat-list', view); return list ? list.scrollTop : null; })();
  const active = document.activeElement;
  const focusId = active && active.id ? active.id : '';
  const draft = S.ui.party.draftChat;
  if (!p.joined) {
    const cfg = (S.settings && S.settings.party) || {};
    const hasMedia = S.player && S.player.media && S.player.media.party;
    view.innerHTML = `<div class="page party-page">
      <div class="page-head"><div><h2 class="page-title">一起看</h2><div class="muted small">和远端的朋友同步看同一部影片：各自用本机点播源解析视频，只同步播放状态、聊天与权限。</div></div></div>
      <div class="party-forms">
        <div class="card party-form-card">
          <div class="card-title">${icon('plus', 18)} 创建房间</div>
          <p class="card-desc">以当前正在播放的影片作为共享内容。${hasMedia ? '' : '当前尚未播放影片，请先开始播放，或在影片详情页点击「创建一起看房间」。'}</p>
          <div class="form-grid">
            <label class="field"><span class="field-label">一起看服务端地址</span><input class="input" id="party-server-url" type="url" placeholder="http://127.0.0.1:8090" value="${esc(cfg.serverUrl || '')}"></label>
            <label class="field"><span class="field-label">建房口令（createKey）</span><input class="input" id="party-create-key" type="text" placeholder="服务端配置的 CREATE_KEY" value="${esc(cfg.createKey || '')}" autocomplete="off"></label>
            <label class="field"><span class="field-label">昵称</span><input class="input" id="party-nickname" type="text" maxlength="24" placeholder="1-24 个字符" value="${esc(cfg.nickname || '')}"></label>
            <label class="field"><span class="field-label">房间码（可选）</span><input class="input" id="party-room-code" type="text" maxlength="6" placeholder="留空随机生成" autocomplete="off"></label>
          </div>
          <label class="check-row"><input type="checkbox" id="party-share-sources" ${cfg.shareSources !== false ? 'checked' : ''}><span>共享当前 .js.md5 点播源地址（方便对方自动导入配置；不会共享 Cookie 与凭据）</span></label>
          <div class="form-actions"><button class="btn primary" id="party-create-btn" type="button" ${hasMedia ? '' : 'disabled'}>${icon('users', 16)} 创建房间</button>${hasMedia ? '' : '<button class="link-btn js-goto-vod" type="button">去点播选片</button>'}</div>
        </div>
        <div class="card party-form-card">
          <div class="card-title">${icon('users', 18)} 加入房间</div>
          <p class="card-desc">输入 6 位房间码加入（字母 A-Z 与数字 0-9，不含 I、O）。加入后会自动用本机点播源解析房间里的影片，并跟随同步设备播放。</p>
          <div class="form-grid">
            <label class="field"><span class="field-label">一起看服务端地址</span><input class="input" id="party-join-server" type="url" placeholder="http://127.0.0.1:8090" value="${esc(cfg.serverUrl || '')}"></label>
            <label class="field"><span class="field-label">昵称</span><input class="input" id="party-join-name" type="text" maxlength="24" placeholder="1-24 个字符" value="${esc(cfg.nickname || '')}"></label>
            <label class="field"><span class="field-label">房间码</span><input class="input room-code-input" id="party-join-code" type="text" maxlength="6" placeholder="例如 ABC234" autocomplete="off"></label>
          </div>
          <div class="form-actions"><button class="btn primary" id="party-join-btn" type="button">${icon('users', 16)} 加入房间</button></div>
        </div>
      </div>
      <div class="card party-help-card">
        <div class="card-title">${icon('info', 18)} 说明</div>
        <ul class="help-list">
          <li>服务端可使用本仓库的 <code>watchparty-node</code>（<code>node index.js serve</code>，默认端口 8090）或 Docker 部署的 <code>watchparty-server</code>。</li>
          <li>房间只同步播放状态（媒体标识、进度、暂停/倍速、选集）、聊天与播放权限；视频 URL、Cookie、请求头始终留在本机，由各自点播源解析。</li>
          <li>WebUI 版只同步文字聊天与播控，不包含语音（LiveKit 音频）。</li>
          <li>房主可授权成员播放控制权、指定同步设备与踢人；非控制方无法在本地暂停或切集。</li>
        </ul>
      </div>
    </div>`;
    wirePartyForms(view);
    S.ui.party.lastSig = partySig(p);
    return;
  }

  // joined room view
  const playback = p.playback || {};
  const media = playback.media || {};
  const participants = p.participants || [];
  const messages = p.messages || [];
  const isHost = !!p.isHost;
  const canControl = !!p.canControl;
  const isController = !!p.isController;
  const mediaTitle = media.vodName || media.title || '—';
  const epLabel = media.episodeName || (media.episodeIndex !== undefined ? `第 ${Number(media.episodeIndex) + 1} 集` : '');
  const myName = participantName(p.participantId);
  const membersHtml = participants.map((member) => {
    const badges = [];
    if (member.id === p.hostId) badges.push('<span class="badge badge-accent">房主</span>');
    if (member.id === p.controllerId) badges.push('<span class="badge badge-ok">同步设备</span>');
    if (member.canControl && member.id !== p.hostId) badges.push('<span class="badge">可控制</span>');
    if (member.id === p.participantId) badges.push('<span class="badge badge-me">我</span>');
    let ops = '';
    if (isHost && member.id !== p.participantId) {
      ops = `<div class="member-ops">
        ${member.canControl && member.id !== p.hostId
          ? `<button class="btn ghost small js-party-revoke" type="button" data-id="${esc(member.id)}">收回控制</button>`
          : `<button class="btn ghost small js-party-grant" type="button" data-id="${esc(member.id)}">授权控制</button>`}
        ${member.id === p.controllerId ? '' : `<button class="btn ghost small js-party-transfer" type="button" data-id="${esc(member.id)}">设为同步设备</button>`}
        <button class="btn ghost small danger-text js-party-kick" type="button" data-id="${esc(member.id)}">踢出</button>
      </div>`;
    }
    return `<div class="member-row">
      <div class="member-avatar">${esc(Array.from(member.nickname || '?')[0])}</div>
      <div class="member-info"><div class="member-name">${esc(member.nickname || '成员')}</div><div class="member-badges">${badges.join('')}</div></div>
      ${ops}
    </div>`;
  }).join('');
  const chatHtml = messages.length ? messages.map((msg) => {
    const mine = msg.participantId === p.participantId;
    return `<div class="chat-msg ${mine ? 'mine' : ''}">
      <div class="chat-meta"><span class="chat-who">${esc(msg.nickname || '成员')}</span><span class="chat-time">${fmtDate(msg.createdAt)}</span></div>
      <div class="chat-bubble">${esc(msg.text || '')}</div>
    </div>`;
  }).join('') : '<div class="chat-empty muted small">还没有人说话，发一条消息打个招呼吧。</div>';
  const sourceBundle = p.sourceBundle && p.sourceBundle.vodConfigUrl ? `<div class="party-source-note muted small">${icon('globe', 14)} 房主共享的片源地址：<code>${esc(p.sourceBundle.vodConfigUrl)}</code></div>` : '';

  view.innerHTML = `<div class="page party-page">
    <div class="party-header card">
      <div class="party-code-block">
        <div class="muted small">房间码</div>
        <div class="party-code-row"><span class="room-code" id="party-code">${esc(p.roomCode)}</span><button class="icon-btn small-btn js-copy-code" type="button" title="复制房间码">${icon('copy', 16)}</button></div>
      </div>
      <div class="party-header-info">
        <div class="party-role-row">
          ${isHost ? '<span class="badge badge-accent">我是房主</span>' : ''}
          ${isController ? '<span class="badge badge-ok">我是当前同步设备</span>' : ''}
          ${canControl ? '<span class="badge badge-ok">可控制播放</span>' : '<span class="badge">跟随播放</span>'}
          <span class="badge ${p.wsConnected ? 'badge-ok' : ''}">${p.wsConnected ? '实时连接' : '轮询同步'}</span>
          <span class="muted small">我的昵称：${esc(myName)}</span>
        </div>
        <div class="muted small party-server-line">${icon('globe', 14)} ${esc(p.serverUrl || '')} · ${participants.length} 人在线${p.sourceBundle && p.sourceBundle.vodConfigUrl ? ' · 片源共享已开启' : ''}</div>
      </div>
      <div class="party-header-actions">
        <button class="btn ghost small js-party-leave" type="button">离开房间</button>
        ${isHost ? `<button class="btn danger small js-party-close" type="button">关闭房间</button>` : ''}
      </div>
    </div>
    ${!canControl ? `<div class="notice-inline party-follow-banner">${icon('info', 15)} <span>跟随同步中：播放由房主或授权成员控制。${isController ? '' : ''}</span><button class="btn ghost small js-party-request" type="button">请求控制权</button></div>` : ''}
    ${sourceBundle}
    <div class="party-layout">
      <div class="party-main">
        <div class="card party-playback-card">
          <div class="card-title-row"><div class="card-title">${icon('play', 17)} 房间播放</div><span class="status-pill" id="party-playback-status">—</span></div>
          <div class="party-media-title" id="party-media-title">${esc(mediaTitle)}</div>
          <div class="party-media-sub muted">${esc([epLabel, media.flag, media.siteKey && media.siteKey !== '__direct__' ? media.siteKey : (media.url ? '直链' : '')].filter(Boolean).join(' · '))}</div>
          <div class="party-playback-line" id="party-playback-line">—</div>
          <div class="quick-actions">
            <button class="btn ghost small js-party-open-player" type="button">${icon('screen', 15)} 打开播放控制台</button>
          </div>
        </div>
        <div class="card party-members-card">
          <div class="card-title-row"><div class="card-title">${icon('users', 17)} 成员（${participants.length}）</div></div>
          <div class="member-list">${membersHtml || '<div class="muted small">暂无成员</div>'}</div>
        </div>
      </div>
      <div class="card party-chat-card">
        <div class="card-title-row"><div class="card-title">${icon('danmaku', 17)} 聊天</div><span class="muted small">${messages.length} 条</span></div>
        <div class="chat-list" id="party-chat-list">${chatHtml}</div>
        <div class="chat-input-row">
          <input class="input" id="party-chat-input" type="text" maxlength="500" placeholder="说点什么…（回车发送）" value="${esc(draft)}" autocomplete="off">
          <button class="btn primary" id="party-chat-send" type="button">${icon('send', 16)} 发送</button>
        </div>
      </div>
    </div>
  </div>`;

  wirePartyRoom(view);
  updatePartyPlaybackLine();
  const chatList = $('#party-chat-list', view);
  if (chatList) {
    if (prevScroll === null || prevScroll + 120 >= chatList.scrollHeight - 200) chatList.scrollTop = chatList.scrollHeight;
    else chatList.scrollTop = prevScroll;
  }
  if (focusId === 'party-chat-input') {
    const input = $('#party-chat-input', view);
    if (input) {
      input.focus();
      try { input.setSelectionRange(input.value.length, input.value.length); } catch (e) { /* ignore */ }
    }
  }
  S.ui.party.lastSig = partySig(p);
}

function updatePartyPlaybackLine() {
  const el = $('#party-playback-line');
  const statusEl = $('#party-playback-status');
  const p = S.party;
  if (!el || !p || !p.joined) return;
  const pb = p.playback || {};
  const media = pb.media || {};
  if (!p.wsConnected) { /* keep poll mode indicator elsewhere */ }
  let statusText = '等待播放';
  if (pb.idle) statusText = '房间待播放';
  else if (pb.playing) statusText = '播放中';
  else if (pb && pb.media && (media.siteKey || media.url)) statusText = '已暂停';
  if (statusEl) {
    statusEl.textContent = statusText;
    statusEl.className = `status-pill ${pb.idle ? 'warn' : pb.playing ? 'ok' : ''}`;
  }
  const titleEl = $('#party-media-title');
  if (titleEl) {
    const t = media.vodName || media.title || (media.url || '—');
    if (titleEl.textContent !== t) titleEl.textContent = t;
  }
  if (pb.idle) {
    el.textContent = '房间当前没有正在播放的内容，等待房主重新开始播放。';
    return;
  }
  if (!media || (!media.siteKey && !media.url)) {
    el.textContent = '还没有选择共享影片。';
    return;
  }
  const speed = pb.speed || 1;
  const posText = fmtClock(pb.positionMs);
  const durText = pb.durationMs ? ` / ${fmtClock(pb.durationMs)}` : '';
  const controller = participantName(p.controllerId || p.hostId);
  el.textContent = `${posText}${durText} · ${speed}x · 同步设备：${controller}`;
}

function partySig(p) {
  if (!p) return '';
  return JSON.stringify([
    p.joined, p.roomCode, p.wsConnected, p.hostId, p.controllerId, p.participantId, p.canControl, p.isHost,
    (p.participants || []).map((m) => [m.id, m.nickname, m.canControl, m.active]),
    (p.messages || []).map((m) => m.id).slice(-3), (p.messages || []).length,
    p.playback ? [p.playback.idle, p.playback.playing, p.playback.media && p.playback.media.vodName, p.playback.media && p.playback.media.title, p.playback.media && p.playback.media.episodeName, p.playback.media && p.playback.media.flag, p.playback.media && p.playback.media.siteKey, p.playback.media && p.playback.media.url] : null,
    p.sourceBundle && p.sourceBundle.vodConfigUrl,
  ]);
}

function wirePartyForms(root) {
  const saveDefaults = async (values) => {
    try {
      const res = await put('/api/settings', { party: values });
      if (res && res.settings) S.settings = res.settings;
    } catch (e) { /* ignore */ }
  };
  const createBtn = $('#party-create-btn', root);
  if (createBtn) createBtn.addEventListener('click', async () => {
    if (S.ui.party.busy) return;
    const serverUrl = ($('#party-server-url', root).value || '').trim();
    const createKey = ($('#party-create-key', root).value || '').trim();
    const nickname = ($('#party-nickname', root).value || '').trim();
    const roomCode = ($('#party-room-code', root).value || '').trim();
    const shareSources = $('#party-share-sources', root).checked;
    if (!serverUrl) { toast('请填写一起看服务端地址', 'error'); return; }
    if (!nickname) { toast('请填写昵称', 'error'); return; }
    S.ui.party.busy = true;
    createBtn.disabled = true;
    createBtn.innerHTML = '<span class="spinner small"></span> 正在创建…';
    try {
      await saveDefaults({ serverUrl, createKey, nickname, shareSources });
      const state = await post('/api/party/create', { serverUrl, createKey, nickname, roomCode: roomCode || undefined, shareSources });
      S.party = state;
      updatePartyChip();
      toast(`已创建房间：${state.roomCode}`, 'success');
      renderParty();
    } catch (error) {
      toast(error.message || '创建房间失败', 'error');
    } finally {
      S.ui.party.busy = false;
      createBtn.disabled = false;
    }
  });
  const joinBtn = $('#party-join-btn', root);
  if (joinBtn) joinBtn.addEventListener('click', async () => {
    if (S.ui.party.busy) return;
    const serverUrl = ($('#party-join-server', root).value || '').trim();
    const nickname = ($('#party-join-name', root).value || '').trim();
    const roomCode = ($('#party-join-code', root).value || '').trim().toUpperCase();
    if (!serverUrl) { toast('请填写一起看服务端地址', 'error'); return; }
    if (!nickname) { toast('请填写昵称', 'error'); return; }
    if (roomCode.length !== 6) { toast('房间码应为 6 位（字母 A-Z 数字 0-9，不含 I/O）', 'error'); return; }
    S.ui.party.busy = true;
    joinBtn.disabled = true;
    joinBtn.innerHTML = '<span class="spinner small"></span> 正在加入…';
    try {
      await saveDefaults({ serverUrl, nickname });
      const state = await post('/api/party/join', { serverUrl, roomCode, nickname });
      S.party = state;
      updatePartyChip();
      toast(`已加入房间：${state.roomCode}`, 'success');
      renderParty();
    } catch (error) {
      toast(error.message || '加入房间失败', 'error');
    } finally {
      S.ui.party.busy = false;
      joinBtn.disabled = false;
      joinBtn.innerHTML = `${icon('users', 16)} 加入房间`;
    }
  });
  const goVod = $('.js-goto-vod', root);
  if (goVod) goVod.addEventListener('click', () => navigate('#/vod'));
}

function wirePartyRoom(root) {
  const p = S.party;
  const bind = (selector, event, handler) => { $$(selector, root).forEach((node) => node.addEventListener(event, handler)); };
  bind('.js-copy-code', 'click', async () => {
    const ok = await copyText(p.roomCode || '');
    toast(ok ? '房间码已复制' : '复制失败，请手动复制房间码', ok ? 'success' : 'error', 1800);
  });
  bind('.js-party-leave', 'click', async () => {
    try {
      const state = await post('/api/party/leave');
      S.party = state;
      updatePartyChip();
      toast('已离开房间', 'info');
      renderParty();
    } catch (error) { toast(error.message || '离开失败', 'error'); }
  });
  bind('.js-party-close', 'click', async () => {
    const ok = await confirmDialog({ title: '关闭一起看房间', message: '关闭后房间内所有成员都会断开，确定关闭吗？', okText: '关闭房间', danger: true });
    if (!ok) return;
    try {
      const state = await post('/api/party/close');
      S.party = state;
      updatePartyChip();
      toast('房间已关闭', 'success');
      renderParty();
    } catch (error) { toast(error.message || '关闭失败', 'error'); }
  });
  bind('.js-party-request', 'click', async () => {
    try {
      const state = await post('/api/party/request-control');
      S.party = state;
      toast('已向房主发送控制权请求', 'success');
    } catch (error) { toast(error.message || '请求失败', 'error'); }
  });
  bind('.js-party-open-player', 'click', () => navigate('#/player'));
  bind('.js-party-grant', 'click', async (event) => {
    try { S.party = await post('/api/party/control', { participantId: event.currentTarget.dataset.id, granted: true }); updatePartyChip(); renderParty(); }
    catch (error) { toast(error.message || '操作失败', 'error'); }
  });
  bind('.js-party-revoke', 'click', async (event) => {
    try { S.party = await post('/api/party/control', { participantId: event.currentTarget.dataset.id, granted: false }); updatePartyChip(); renderParty(); }
    catch (error) { toast(error.message || '操作失败', 'error'); }
  });
  bind('.js-party-transfer', 'click', async (event) => {
    try { S.party = await post('/api/party/transfer-control', { participantId: event.currentTarget.dataset.id }); updatePartyChip(); renderParty(); toast('已设置新的同步设备', 'success'); }
    catch (error) { toast(error.message || '操作失败', 'error'); }
  });
  bind('.js-party-kick', 'click', async (event) => {
    const id = event.currentTarget.dataset.id;
    const ok = await confirmDialog({ title: '踢出成员', message: '确定将该成员移出房间吗？', okText: '踢出', danger: true });
    if (!ok) return;
    try { S.party = await post('/api/party/kick', { participantId: id }); updatePartyChip(); renderParty(); }
    catch (error) { toast(error.message || '操作失败', 'error'); }
  });
  const chatInput = $('#party-chat-input', root);
  if (chatInput) {
    chatInput.addEventListener('input', () => { S.ui.party.draftChat = chatInput.value; });
    chatInput.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' && !event.isComposing) { event.preventDefault(); sendPartyChat(root); }
    });
  }
  const sendBtn = $('#party-chat-send', root);
  if (sendBtn) sendBtn.addEventListener('click', () => sendPartyChat(root));
}

async function sendPartyChat(root) {
  const input = $('#party-chat-input', root);
  const text = (input && input.value || S.ui.party.draftChat || '').trim();
  if (!text) return;
  if (text.length > 500) { toast('消息最多 500 个字符', 'error'); return; }
  if (input) input.value = '';
  S.ui.party.draftChat = '';
  try {
    await post('/api/party/chat', { text });
  } catch (error) {
    toast(error.message || '发送失败', 'error');
    if (input) { input.value = text; S.ui.party.draftChat = text; }
  }
}

function updatePartyViewFromEvent() {
  if (S.ui.route.name !== 'party') return;
  const sig = partySig(S.party);
  if (sig !== S.ui.party.lastSig) {
    S.ui.party.lastSig = sig;
    // preserve draft from DOM before re-render
    const input = $('#party-chat-input');
    if (input) S.ui.party.draftChat = input.value;
    renderParty();
  } else {
    updatePartyPlaybackLine();
  }
}

// ------------------------------------------------------------------ settings

function settingsSourceCardHtml() {
  const st = S.source.status || {};
  const sources = S.source.sources || [];
  const running = st.state === 'running';
  return `<div class="card-title-row">
      <div><div class="card-title">${icon('folder', 18)} 视频源（仅 .js.md5 Node 源）</div><div class="card-desc">点播、直播、搜索、播放解析与弹幕全部由当前 Node 点播源提供。</div></div>
      <span class="status-pill ${st.state === 'running' ? 'ok' : st.state === 'error' ? 'err' : 'warn'}"><span class="dot"></span>${esc(statusLabel(st.state))}${running && st.port ? ` · 端口 ${st.port}` : ''}</span>
    </div>
    ${sourceProgressHtml()}
    ${sourceErrorHtml()}
    ${running ? `<div class="active-source-box">
      <div class="active-source-url">${icon('check', 16)} <span>${esc(st.url || '')}</span></div>
      <div class="active-source-actions">
        <button class="btn ghost small js-source-update" type="button">${icon('refresh', 15)} 检查更新</button>
        <button class="btn ghost small js-source-restart" type="button">${icon('power', 15)} 重启运行时</button>
        <button class="btn ghost small js-source-clear" type="button">${icon('trash', 15)} 清理源缓存</button>
        <button class="btn ghost small js-open-config" type="button">${icon('globe', 15)} 打开配置中心</button>
      </div>
    </div>` : ''}
    ${sources.length ? `<div class="saved-sources">
      <div class="section-subtitle">已保存的源（${sources.length}）</div>
      ${sources.map((item) => `<div class="saved-source-row">
        <div class="saved-source-info"><span class="saved-source-url" title="${esc(item.url)}">${esc(item.url)}</span><span class="muted small">${item.id === S.source.activeId ? '当前源' : ''}</span></div>
        <div class="saved-source-actions">
          ${item.id === S.source.activeId ? '' : `<button class="btn ghost small js-source-activate" type="button" data-id="${esc(item.id)}">切换</button>`}
          <button class="btn ghost small danger-text js-source-remove" type="button" data-id="${esc(item.id)}">删除</button>
        </div>
      </div>`).join('')}
    </div>` : ''}
    <div class="settings-divider"></div>
    <div class="section-subtitle">添加新的点播源</div>
    ${sourceFormHtml('settings')}
    <div class="source-logs">
      <button class="link-btn js-source-logs-toggle" type="button">${S.ui.settings.logsOpen ? '收起运行日志' : '查看运行日志'}</button>
      <pre class="logs-pre ${S.ui.settings.logsOpen ? '' : 'hidden'}" id="settings-source-logs">${esc(S.ui.settings.logs || '')}</pre>
    </div>`;
}

function wireSettingsSourceCard(root) {
  wireSourceForm(root, 'settings');
  wireSourceActions(root);
  const card = root;
  const updateBtn = $('.js-source-update', card);
  if (updateBtn) updateBtn.addEventListener('click', async () => {
    if (S.ui.settings.saving) return;
    S.ui.settings.saving = 'update';
    updateBtn.disabled = true;
    try {
      const res = await post('/api/source/update', {}, { timeout: 180000 });
      applySourceState(res.source);
      toast(res.updated ? '发现新版本，已更新并重启运行时' : '已是最新版本', res.updated ? 'success' : 'info');
      handleSourceActivated();
    } catch (error) {
      toast(error.message || '检查更新失败', 'error');
      try { applySourceState(await get('/api/sources')); } catch (e) { /* ignore */ }
    } finally {
      S.ui.settings.saving = '';
      refreshSettingsSourceCard();
    }
  });
  const restartBtn = $('.js-source-restart', card);
  if (restartBtn) restartBtn.addEventListener('click', async () => {
    restartBtn.disabled = true;
    try {
      const state = await post('/api/source/restart', {}, { timeout: 120000 });
      applySourceState(state);
      toast('运行时已重启', 'success');
      handleSourceActivated();
    } catch (error) {
      toast(error.message || '重启失败', 'error');
      try { applySourceState(await get('/api/sources')); } catch (e) { /* ignore */ }
      refreshSettingsSourceCard();
    }
  });
  const clearBtn = $('.js-source-clear', card);
  if (clearBtn) clearBtn.addEventListener('click', async () => {
    const ok = await confirmDialog({ title: '清理源缓存', message: '将清空当前点播源的本地数据缓存（如登录态、缓存数据等）并重启运行时，确定继续吗？', okText: '清理并重启', danger: true });
    if (!ok) return;
    clearBtn.disabled = true;
    try {
      const state = await post('/api/source/clear-cache', {}, { timeout: 120000 });
      applySourceState(state);
      toast('缓存已清理，运行时已重启', 'success');
      handleSourceActivated();
    } catch (error) {
      toast(error.message || '清理失败', 'error');
      try { applySourceState(await get('/api/sources')); } catch (e) { /* ignore */ }
      refreshSettingsSourceCard();
    }
  });
  const configBtn = $('.js-open-config', card);
  if (configBtn) configBtn.addEventListener('click', openConfigCenterModal);
  const logsBtn = $('.js-source-logs-toggle', card);
  const logsPre = $('#settings-source-logs', card);
  if (logsBtn && logsPre) logsBtn.addEventListener('click', async () => {
    S.ui.settings.logsOpen = !S.ui.settings.logsOpen;
    logsPre.classList.toggle('hidden', !S.ui.settings.logsOpen);
    logsBtn.textContent = S.ui.settings.logsOpen ? '收起运行日志' : '查看运行日志';
    if (S.ui.settings.logsOpen) {
      try {
        const res = await get('/api/source/logs');
        S.ui.settings.logs = res.logs || '（暂无日志）';
        logsPre.textContent = S.ui.settings.logs;
        logsPre.scrollTop = logsPre.scrollHeight;
      } catch (e) { logsPre.textContent = '读取日志失败'; }
    }
  });
}

function refreshSettingsSourceCard() {
  const holder = $('#settings-source-card');
  if (!holder) return;
  holder.innerHTML = settingsSourceCardHtml();
  wireSettingsSourceCard(holder);
}

function sourceNodeRuntimeLabel() {
  const rt = S.nodeRuntime;
  if (!rt) return '内置 Node.js 18';
  if (rt.available === false) return '内置 Node.js 18 缺失（运行 scripts/install-node.sh）';
  return `内置 Node.js ${rt.version || '18'}`;
}

function renderSettings() {
  const view = $('#view');
  const s = S.settings || {};
  const mpv = s.mpv || {};
  const dm = s.danmaku || {};
  const playback = s.playback || {};
  const search = s.search || {};
  const party = s.party || {};
  const sync = s.sync || {};
  const tv = s.tv || {};
  const mpvInfo = S.mpv || {};
  const browserMode = S.playbackMode === 'browser';
  view.innerHTML = `<div class="page settings-page">
    <div class="page-head"><div><h2 class="page-title">设置</h2><div class="muted small">PickTV WebUI ${esc(S.version || '')} · ${browserMode ? 'Docker / 远程模式 · 浏览器本地解码' : '本机 mpv 原生播放'}</div></div></div>
    <div class="settings-grid">
      <div class="settings-col">
        <div class="card settings-card" id="settings-source-card">${settingsSourceCardHtml()}</div>

        ${browserMode ? `<div class="card settings-card">
          <div class="card-title-row"><div><div class="card-title">${icon('screen', 18)} 播放器（浏览器本地解码）</div><div class="card-desc">Docker / 远程模式：服务端负责点播源解析、弹幕匹配与签名流代理，并在浏览器播放时按需转码为 H.264/AAC HLS；手机也可把播放交给外置 mpv App。</div></div>
            <span class="status-pill ok">浏览器模式</span></div>
          <div class="hint">${icon('info', 14)} <b>服务端按需转码</b>（默认开启）：浏览器播放时，服务端先读取原片总时长并生成<b>完整时长的虚拟 HLS 播放列表</b>（所以进度条、续播、历史都是原片进度，而不是已转码片段）；分片只有被请求时才用 ffmpeg 转成 H.264 High 8bit + AAC（4 秒一片），随后并行预取后续分片并放入内存 LRU 缓存，因此可任意跳转到原片任意位置。优先使用 VAAPI 硬解硬编（需映射 <code>/dev/dri</code> 与 render 组），失败或不可用时自动降级 CPU libx264。播放页“视频解码信息”会显示转码模式与原始时长。</div>
          <label class="check-row"><input type="checkbox" id="set-server-transcode" ${playback.serverTranscode !== false ? 'checked' : ''}><span>启用服务端按需转码（浏览器播放统一转为 H.264/AAC HLS：完整原片进度条、任意跳转、VAAPI 硬解硬编 + 预取缓存；关闭后由浏览器直接解码原始流。下次开始播放生效）</span></label>
          <div class="hint">${icon('info', 14)} <b>外置 mpv 播放</b>：手机浏览器（Android 16 / iOS 18+）可在播放页点「外置 mpv 播放」，把签名流地址连同弹幕 ASS 字幕与续播位置交给设备上的外置 mpv 类 App 原生解码——Android 用 <b>mpv-android</b>（Chrome 通过 intent 直接唤起），iOS 用 <b>Outplayer</b>（x-callback-url 唤起，关闭后自动回到本页）。外置 App 始终直接拉取原始流，不经过服务端转码；镜像不需要安装 mpv。</div>
          <label class="check-row"><input type="checkbox" id="set-external-mpv" ${playback.externalMpv !== false ? 'checked' : ''}><span>启用外置 mpv 播放模式（手机/平板：起播、续播、切集自动交给外置 App，不再使用浏览器解码；关闭后恢复浏览器播放）</span></label>
          <div class="hint">${icon('info', 14)} <b>外置 mpv 播放模式</b>：开启后，Android / iOS 手机浏览器在点播、历史续播、自动下一集/上一集时直接唤起 outplayer / mpv-android，网页不再挂载 <code>&lt;video&gt;</code> 解码；从外置 App 返回后停在待机覆盖层，可继续外置、切集或临时改用浏览器播放本集。桌面浏览器无法唤起外置 App，仍回退浏览器播放。直播或服务端转码不可用时，浏览器播放会自动回退原始流地址。</div>
          <div class="hint">${icon('info', 14)} 该模式不使用 mpv：服务端无需安装 mpv 或桌面环境，也不需要挂载显示器。需要 mpv 原生 10bit/HDR 播放时，请在本机以 <code>--playback mpv</code>（默认）运行。</div>
          <div class="form-actions"><button class="btn primary" id="set-external-save" type="button">保存浏览器播放设置</button></div>
        </div>` : ''}
        <div class="card settings-card ${browserMode ? 'hidden' : ''}">
          <div class="card-title-row"><div><div class="card-title">${icon('screen', 18)} 播放器（mpv）</div><div class="card-desc">Linux 10bit/HDR 播放由本机 mpv 原生完成；修改后在下次开始播放时生效。</div></div>
            <span class="status-pill ${mpvInfo.available ? 'ok' : 'err'}">${mpvInfo.available ? 'mpv 可用' : '未检测到 mpv'}</span></div>
          ${mpvInfo.available ? `<div class="mpv-info-line muted small">${esc(mpvInfo.version || 'mpv')} · ${esc(mpvInfo.path || '')}</div>` : `<div class="source-error compact"><div class="source-error-text">${esc(mpvInfo.error || '未找到 mpv，请安装后再播放')}</div></div>`}
          <div class="form-grid two">
            <label class="field"><span class="field-label">mpv 可执行文件</span><input class="input" id="set-mpv-path" type="text" value="${esc(mpv.path || 'mpv')}" placeholder="mpv"></label>
            <label class="field"><span class="field-label">硬件解码（hwdec）</span><select class="select" id="set-mpv-hwdec">
              ${['auto-safe', 'auto', 'nvdec', 'vaapi', 'vaapi-copy', 'vdpau', 'no'].map((v) => `<option value="${v}" ${mpv.hwdec === v ? 'selected' : ''}>${v}${v === 'auto-safe' ? '（推荐）' : v === 'no' ? '（纯软件，10bit 最稳）' : ''}</option>`).join('')}
            </select></label>
            <label class="field"><span class="field-label">视频输出（vo）</span><select class="select" id="set-mpv-vo">
              ${['auto', 'gpu-next', 'gpu', 'xv', 'sdl', 'tct', 'wlshm'].map((v) => `<option value="${v}" ${mpv.vo === v ? 'selected' : ''}>${v}</option>`).join('')}
            </select></label>
            <label class="field"><span class="field-label">GPU API</span><select class="select" id="set-mpv-gpuapi">
              ${['auto', 'vulkan', 'opengl'].map((v) => `<option value="${v}" ${mpv.gpuApi === v ? 'selected' : ''}>${v}</option>`).join('')}
            </select></label>
            <label class="field"><span class="field-label">HDR 色调映射（tone-mapping）</span><select class="select" id="set-mpv-tone">
              ${['auto', 'bt.2390', 'bt.2446a', 'spline', 'hable', 'mobius', 'reinhard', 'clip'].map((v) => `<option value="${v}" ${mpv.toneMapping === v ? 'selected' : ''}>${v}${v === 'bt.2390' ? '（HDR 推荐）' : ''}</option>`).join('')}
            </select></label>
          </div>
          <label class="field"><span class="field-label">额外 mpv 参数（每行一个，例如 <code>--http-proxy=http://127.0.0.1:7890</code>）</span><textarea class="textarea" id="set-mpv-extra" rows="3" placeholder="--http-proxy=http://127.0.0.1:7890">${esc(mpv.extraArgs || '')}</textarea></label>
          <div class="hint">${icon('info', 14)} Linux 10bit 播放建议：<code>hwdec=auto-safe</code>（NVIDIA 会使用 nvdec / nvdec-copy；也可手动填 <code>nvdec</code>，出问题改 <code>no</code> 走软件解码），<code>vo=gpu-next</code> + <code>tone-mapping=bt.2390</code> 可改善 HDR 映射。进程环境中的系统代理已自动忽略，需要代理请用额外参数指定。</div>
          <div class="form-actions"><button class="btn primary" id="set-mpv-save" type="button">保存播放器设置</button></div>
        </div>
      </div>
      <div class="settings-col">
        <div class="card settings-card">
          <div class="card-title">${icon('monitor', 18)} 外观</div>
          <label class="field"><span class="field-label">界面主题</span>
            <select class="select" id="set-ui-theme">
              <option value="system" ${(s.ui || {}).theme === 'system' || !(s.ui || {}).theme ? 'selected' : ''}>跟随系统（自动切换亮/深色）</option>
              <option value="light" ${(s.ui || {}).theme === 'light' ? 'selected' : ''}>亮色</option>
              <option value="dark" ${(s.ui || {}).theme === 'dark' ? 'selected' : ''}>深色</option>
            </select>
          </label>
          <div class="hint">${icon('info', 14)} 选择后立即生效并保存；「跟随系统」会随操作系统的深/浅色模式自动切换。也可以点顶栏的主题按钮快速循环切换。</div>
        </div>

        <div class="card settings-card" id="settings-tv-card">
          <div class="card-title-row"><div><div class="card-title">${icon('screen', 18)} TV 模式（电视大屏 + 手机遥控）</div><div class="card-desc">大屏电视界面支持方向键/手机遥控操作；手机在同一局域网打开遥控器地址即可像 Apple TV 遥控器一样控制电视。</div></div></div>
          <label class="check-row"><input type="checkbox" id="set-tv-default" ${tv.defaultMode ? 'checked' : ''}><span>打开软件后默认进入 TV 模式（自动打开电视界面，并监听局域网 0.0.0.0 供手机访问）</span></label>
          <div class="hint" id="set-tv-hint">${icon('info', 14)} 开启后下次启动生效：软件会自动用默认浏览器打开电视界面，手机访问地址会在启动时打印在终端。当前会话可先点下方按钮进入 TV 模式体验。</div>
          <div class="form-actions">
            <button class="btn primary" id="set-tv-save" type="button">保存 TV 模式设置</button>
            <a class="btn ghost" href="/tv.html" target="_blank" rel="noopener">${icon('external', 15)} 打开电视界面</a>
            <a class="btn ghost" href="/remote.html" target="_blank" rel="noopener">${icon('external', 15)} 打开手机遥控器</a>
          </div>
        </div>

        <div class="card settings-card">
          <div class="card-title">${icon('danmaku', 18)} 弹幕</div>
          <div class="form-grid two">
            <label class="check-row"><input type="checkbox" id="set-dm-enabled" ${dm.enabled !== false ? 'checked' : ''}><span>启用弹幕（播放时自动加载）</span></label>
            <label class="check-row"><input type="checkbox" id="set-dm-auto" ${dm.auto !== false ? 'checked' : ''}><span>自动匹配弹幕（按片名与集数）</span></label>
          </div>
          <label class="field"><span class="field-label">弹幕字号 <span class="muted" id="set-dm-size-val">${Number(dm.size || 1).toFixed(2)}×</span></span><input class="range" id="set-dm-size" type="range" min="0.5" max="2" step="0.05" value="${Number(dm.size || 1)}"></label>
          <label class="field"><span class="field-label">不透明度 <span class="muted" id="set-dm-opacity-val">${Math.round(Number(dm.opacity || 0.9) * 100)}%</span></span><input class="range" id="set-dm-opacity" type="range" min="0.2" max="1" step="0.05" value="${Number(dm.opacity || 0.9)}"></label>
          <label class="field"><span class="field-label">弹幕速度 <span class="muted" id="set-dm-speed-val">${Number(dm.speed || 1).toFixed(2)}×</span></span><input class="range" id="set-dm-speed" type="range" min="0.5" max="2" step="0.05" value="${Number(dm.speed || 1)}"></label>
          <div class="form-grid two">
            <label class="check-row"><input type="checkbox" id="set-dm-associate" ${dm.autoSearchAssociate !== false ? 'checked' : ''}><span>自动失败时按片名严格关联 360kan 影视库</span></label>
            <label class="check-row"><input type="checkbox" id="set-dm-tmdb" ${dm.autoSearchTmdb ? 'checked' : ''}><span>英文片名用 TMDB 转换为中文再关联</span></label>
          </div>
          <label class="field"><span class="field-label">弹幕 API 接口（逗号或换行分隔，留空使用安卓同款默认）</span><textarea class="textarea" id="set-dm-api" rows="2" placeholder="${esc('https://danmu.cynn.top/cynnsq|炊烟袅袅,https://api.dandanplay.net')}" spellcheck="false">${esc(dm.apiServers || '')}</textarea></label>
          <label class="field"><span class="field-label">兜底节点（逗号或换行分隔，留空使用默认）</span><textarea class="textarea" id="set-dm-fallback" rows="2" placeholder="${esc('https://dmku.hls.one,https://danmaku-api.152468.xyz')}" spellcheck="false">${esc(dm.fallbackServers || '')}</textarea></label>
          <div class="hint">${icon('info', 14)} 默认弹幕匹配流程与安卓一致：B站/巴哈/芒果/爱奇艺/腾讯/优酷直链解析 → 已记住节点 → API 接口（extcomment）→ 兜底节点 → 目录搜索（默认 <code>danmu.cynn.top/cynnsq</code> + <code>api.dandanplay.net</code>）→ 360kan 严格关联；都未命中时回落到点播源弹幕接口。点播源配置里的 <code>danmaku</code> 字段优先于内置默认，界面填写会覆盖它。${browserMode ? '浏览器模式下弹幕由服务端匹配后交给页面 Canvas 叠加渲染；' : '弹幕会转成 ASS 字幕作为字幕轨加载到 mpv；'}修改后下次加载弹幕时生效。</div>
          <div class="form-actions"><button class="btn primary" id="set-dm-save" type="button">保存弹幕设置</button></div>
        </div>

        <div class="card settings-card">
          <div class="card-title">${icon('play', 18)} 播放与搜索</div>
          <div class="form-grid two">
            <label class="check-row"><input type="checkbox" id="set-auto-next" ${playback.autoNext !== false ? 'checked' : ''}><span>播放结束后自动播放下一集</span></label>
            <label class="check-row"><input type="checkbox" id="set-resume" ${playback.resume !== false ? 'checked' : ''}><span>记住进度并自动续播</span></label>
            <label class="check-row"><input type="checkbox" id="set-auto-fullscreen" ${playback.autoFullscreen === true ? 'checked' : ''}><span>打开视频、切集自动全屏</span></label>
            <label class="check-row"><input type="checkbox" id="set-search-agg" ${search.aggregate !== false ? 'checked' : ''}><span>搜索默认聚合全部站点</span></label>
            <label class="check-row"><input type="checkbox" id="set-search-quick" ${search.quick ? 'checked' : ''}><span>默认快速搜索</span></label>
          </div>
          <div class="hint">${icon('info', 14)} 「打开视频、切集自动全屏」在${browserMode ? '浏览器解码与 TV 大屏' : '本机 mpv 原生窗口'}下均生效：打开视频、续播、上一集/下一集、自动播放下一集时自动进入全屏；关闭后保持窗口模式。</div>
          <div class="form-actions"><button class="btn primary" id="set-play-save" type="button">保存播放与搜索设置</button></div>
        </div>

        <div class="card settings-card">
          <div class="card-title">${icon('wifi', 18)} 局域网同步服务器</div>
          <p class="card-desc">把观看历史上传到自建的 PickTV 同步服务器（本仓库 <code>sync-server/</code>，默认端口 9979）并合并其他设备的观看进度；直链/本地文件记录不会上传。</p>
          <label class="field"><span class="field-label">同步服务器地址</span><input class="input" id="set-sync-url" type="text" placeholder="http://192.168.1.10:9979 或 http://host:9979?token=xxx" value="${esc(sync.serverUrl || '')}" autocomplete="off" spellcheck="false"></label>
          <label class="check-row"><input type="checkbox" id="set-sync-auto" ${sync.auto !== false ? 'checked' : ''}><span>自动同步观看历史（启动/打开历史页时拉取，退出播放后上传，删除同步到服务器）</span></label>
          <div class="form-actions">
            <button class="btn primary" id="set-sync-save" type="button">保存同步设置</button>
            <button class="btn ghost js-sync-run" data-sync-action="all" type="button">双向同步</button>
            <button class="btn ghost js-sync-run" data-sync-action="push" type="button">仅上传</button>
            <button class="btn ghost js-sync-run" data-sync-action="pull" type="button">仅拉取</button>
          </div>
          <div class="hint" id="set-sync-status">${icon('info', 14)} 服务器地址可省略 <code>http://</code>；启用 TOKEN 时填写 <code>http://host:9979?token=xxx</code>。修改后点「保存同步设置」或直接点同步按钮。</div>
        </div>

        <div class="card settings-card">
          <div class="card-title">${icon('users', 18)} 一起看默认设置</div>
          <div class="form-grid two">
            <label class="field"><span class="field-label">服务端地址</span><input class="input" id="set-party-server" type="url" placeholder="http://127.0.0.1:8090" value="${esc(party.serverUrl || '')}"></label>
            <label class="field"><span class="field-label">建房口令（createKey）</span><input class="input" id="set-party-key" type="text" value="${esc(party.createKey || '')}" autocomplete="off"></label>
            <label class="field"><span class="field-label">昵称</span><input class="input" id="set-party-nick" type="text" maxlength="24" value="${esc(party.nickname || '')}"></label>
            <label class="check-row"><input type="checkbox" id="set-party-share" ${party.shareSources !== false ? 'checked' : ''}><span>创建房间时共享当前点播源地址</span></label>
          </div>
          <div class="form-actions"><button class="btn primary" id="set-party-save" type="button">保存一起看设置</button></div>
        </div>

        <div class="card settings-card">
          <div class="card-title">${icon('globe', 18)} 配置中心与关于</div>
          <p class="card-desc">配置中心由当前 .js.md5 点播源提供（<code>/website</code>），用于登录网盘、填写 Cookie 等。登录态保存在点播源的数据目录中。</p>
          <div class="quick-actions">
            <button class="btn ghost small js-open-config" type="button">${icon('globe', 15)} 打开配置中心</button>
            <a class="btn ghost small" href="/website" target="_blank" rel="noopener">${icon('external', 15)} 新窗口打开</a>
          </div>
          <div class="about-grid">
            <div><span class="muted small">数据目录</span><code>${esc(S.dataDir || '~/.local/share/picktv-webui')}</code></div>
            <div><span class="muted small">界面版本</span><span>PickTV WebUI ${esc(S.version || '')}</span></div>
            <div><span class="muted small">播放方式</span><span>${browserMode ? '服务端按需转码 HLS（VAAPI/CPU）+ 浏览器解码（Docker/远程）' : '本机 mpv 原生窗口 + IPC 控制'}</span></div>
            <div><span class="muted small">源类型</span><span>仅支持 <code>.js.md5</code> Node 点播源</span></div>
            <div><span class="muted small">点播源运行时</span><span>${esc(sourceNodeRuntimeLabel())}</span></div>
          </div>
        </div>
      </div>
    </div>
  </div>`;
  wireSettings(view);
}

function wireSettings(view) {
  wireSettingsSourceCard(view);
  const dmSize = $('#set-dm-size', view);
  const dmOpacity = $('#set-dm-opacity', view);
  const dmSpeed = $('#set-dm-speed', view);
  if (dmSize) dmSize.addEventListener('input', () => { $('#set-dm-size-val', view).textContent = `${Number(dmSize.value).toFixed(2)}×`; });
  if (dmOpacity) dmOpacity.addEventListener('input', () => { $('#set-dm-opacity-val', view).textContent = `${Math.round(Number(dmOpacity.value) * 100)}%`; });
  if (dmSpeed) dmSpeed.addEventListener('input', () => { $('#set-dm-speed-val', view).textContent = `${Number(dmSpeed.value).toFixed(2)}×`; });

  const saveSettings = async (patch, button, okMessage = '设置已保存') => {
    const original = button ? button.innerHTML : '';
    if (button) {
      button.disabled = true;
      button.innerHTML = '<span class="spinner small"></span> 保存中…';
    }
    try {
      const res = await put('/api/settings', patch);
      if (res.settings) S.settings = res.settings;
      if (res.mpv) S.mpv = res.mpv;
      syncBrowserPlayerPrefs();
      if (patch.playback) {
        S.ui.player.renderedKey = '';
        if (patch.playback.externalMpv !== undefined) {
          S.ui.player.autoExternalToken = '';
          S.ui.player.forceBrowserToken = '';
        }
      }
      toast(okMessage, 'success', 2000);
      if (patch.ui) applyTheme();
      if (patch.mpv) {
        // refresh mpv info line without wiping other unsaved fields
        const infoLine = $('.mpv-info-line', view);
        if (infoLine) infoLine.textContent = `${S.mpv.version || 'mpv'} · ${S.mpv.path || ''}`;
      }
    } catch (error) {
      toast(error.message || '保存失败', 'error');
    } finally {
      if (button) {
        button.disabled = false;
        button.innerHTML = original;
      }
    }
  };

  const themeSelect = $('#set-ui-theme', view);
  if (themeSelect) themeSelect.addEventListener('change', () => saveSettings({ ui: { theme: themeSelect.value } }, null, '外观设置已保存'));

  const tvSave = $('#set-tv-save', view);
  if (tvSave) tvSave.addEventListener('click', () => saveSettings({
    tv: { defaultMode: $('#set-tv-default', view).checked },
  }, tvSave, 'TV 模式设置已保存，下次启动生效'));

  const externalSave = $('#set-external-save', view);
  if (externalSave) externalSave.addEventListener('click', () => saveSettings({
    playback: { externalMpv: $('#set-external-mpv', view).checked, serverTranscode: $('#set-server-transcode', view).checked },
  }, externalSave, '浏览器播放设置已保存'));

  const mpvSave = $('#set-mpv-save', view);
  if (mpvSave) mpvSave.addEventListener('click', () => saveSettings({
    mpv: {
      path: ($('#set-mpv-path', view).value || 'mpv').trim(),
      hwdec: $('#set-mpv-hwdec', view).value,
      vo: $('#set-mpv-vo', view).value,
      gpuApi: $('#set-mpv-gpuapi', view).value,
      toneMapping: $('#set-mpv-tone', view).value,
      extraArgs: $('#set-mpv-extra', view).value,
    },
  }, mpvSave, '播放器设置已保存，下次播放生效'));
  const dmSave = $('#set-dm-save', view);
  if (dmSave) dmSave.addEventListener('click', () => saveSettings({
    danmaku: {
      enabled: $('#set-dm-enabled', view).checked,
      auto: $('#set-dm-auto', view).checked,
      size: Number(dmSize.value),
      opacity: Number(dmOpacity.value),
      speed: Number(dmSpeed.value),
      apiServers: ($('#set-dm-api', view).value || '').trim(),
      fallbackServers: ($('#set-dm-fallback', view).value || '').trim(),
      autoSearchAssociate: $('#set-dm-associate', view).checked,
      autoSearchTmdb: $('#set-dm-tmdb', view).checked,
    },
  }, dmSave, '弹幕设置已保存'));
  const playSave = $('#set-play-save', view);
  if (playSave) playSave.addEventListener('click', () => saveSettings({
    playback: {
      autoNext: $('#set-auto-next', view).checked,
      resume: $('#set-resume', view).checked,
      autoFullscreen: $('#set-auto-fullscreen', view).checked,
    },
    search: { aggregate: $('#set-search-agg', view).checked, quick: $('#set-search-quick', view).checked },
  }, playSave));
  const partySave = $('#set-party-save', view);
  if (partySave) partySave.addEventListener('click', () => saveSettings({
    party: {
      serverUrl: ($('#set-party-server', view).value || '').trim(),
      createKey: ($('#set-party-key', view).value || '').trim(),
      nickname: ($('#set-party-nick', view).value || '').trim(),
      shareSources: $('#set-party-share', view).checked,
    },
  }, partySave));
  const syncSave = $('#set-sync-save', view);
  if (syncSave) syncSave.addEventListener('click', () => saveSettings({
    sync: {
      serverUrl: ($('#set-sync-url', view).value || '').trim(),
      auto: $('#set-sync-auto', view).checked,
    },
  }, syncSave, '同步设置已保存'));
  const syncButtons = $$('.js-sync-run', view);
  syncButtons.forEach((btn) => btn.addEventListener('click', () => {
    const urlInput = $('#set-sync-url', view);
    const autoInput = $('#set-sync-auto', view);
    const statusEl = $('#set-sync-status', view);
    runSyncAction(btn.dataset.syncAction || 'all', {
      url: urlInput ? urlInput.value : '',
      auto: autoInput ? autoInput.checked : true,
      statusEl,
      button: btn,
      buttons: syncButtons,
    });
  }));
  $$('.js-open-config', view).forEach((btn) => btn.addEventListener('click', openConfigCenterModal));
}

// ------------------------------------------------------------------ modals

async function runSyncAction(action, { url, auto, statusEl, button, buttons, onDone } = {}) {
  const address = String(url || '').trim();
  const setStatus = (text, isError = false) => {
    if (!statusEl) return;
    statusEl.classList.toggle('text-danger', isError);
    statusEl.textContent = text;
  };
  if (!address) {
    setStatus('请先输入同步服务器地址', true);
    toast('请先输入同步服务器地址', 'error');
    return null;
  }
  const allButtons = buttons || (button ? [button] : []);
  const originals = allButtons.map((btn) => btn.innerHTML);
  allButtons.forEach((btn) => { btn.disabled = true; });
  if (button) button.innerHTML = `<span class="spinner small"></span> 同步中…`;
  setStatus('正在连接同步服务器…');
  try {
    const res = await post('/api/sync', { action, serverUrl: address, auto: !!auto }, { timeout: 45000 });
    if (res.settings) S.settings = res.settings;
    const message = res.message || '同步完成';
    setStatus(message);
    toast(message, 'success', 3800);
    if (S.ui.history) S.ui.history.items = null;
    if (S.ui.route.name === 'history') loadHistoryAndRender({ autoSync: false });
    if (onDone) onDone(res);
    return res;
  } catch (error) {
    const message = error.message || '同步失败';
    setStatus(message, true);
    toast(message, 'error', 4200);
    return null;
  } finally {
    allButtons.forEach((btn, index) => { btn.disabled = false; btn.innerHTML = originals[index]; });
  }
}

function openSyncServerModal() {
  const sync = (S.settings && S.settings.sync) || {};
  const modal = openModal({
    title: '同步服务器（局域网）',
    html: `<div class="sync-modal">
      <p class="card-desc">输入自建同步服务器地址（本仓库 <code>sync-server/</code>，默认端口 9979；启用 TOKEN 时在地址后加 <code>?token=xxx</code>）。双向同步会先上传本机历史，再拉取服务器历史合并。</p>
      <label class="field"><span class="field-label">同步服务器地址</span><input class="input" id="sync-server-url" type="text" placeholder="http://192.168.1.10:9979 或 http://host:9979?token=xxx" value="${esc(sync.serverUrl || '')}" autocomplete="off" spellcheck="false"></label>
      <label class="check-row"><input type="checkbox" id="sync-auto-enabled" ${sync.auto !== false ? 'checked' : ''}><span>自动同步观看历史（启动/打开历史页时拉取，退出播放后上传，删除同步到服务器）</span></label>
      <div class="modal-actions">
        <button class="btn ghost" data-act="cancel" type="button">取消</button>
        <button class="btn ghost js-modal-sync-run" data-sync-action="pull" type="button">仅拉取</button>
        <button class="btn ghost js-modal-sync-run" data-sync-action="push" type="button">仅上传</button>
        <button class="btn primary js-modal-sync-run" data-sync-action="all" type="button">双向同步</button>
      </div>
      <div class="hint" id="sync-modal-status">${icon('info', 14)} 失败时不会关闭窗口，可检查地址或 token 后重试。</div>
    </div>`,
  });
  const urlInput = modal.body.querySelector('#sync-server-url');
  const autoInput = modal.body.querySelector('#sync-auto-enabled');
  const statusEl = modal.body.querySelector('#sync-modal-status');
  const buttons = $$('.js-modal-sync-run', modal.body);
  buttons.forEach((btn) => btn.addEventListener('click', () => {
    runSyncAction(btn.dataset.syncAction || 'all', {
      url: urlInput ? urlInput.value : '',
      auto: autoInput ? autoInput.checked : true,
      statusEl,
      button: btn,
      buttons,
      onDone: () => modal.close(),
    });
  }));
  const cancel = modal.body.querySelector('[data-act="cancel"]');
  if (cancel) cancel.addEventListener('click', modal.close);
  setTimeout(() => { if (urlInput) urlInput.focus(); }, 60);
}

function openDirectModal() {
  const modal = openModal({
    title: '打开链接 / 本地文件',
    html: `<div class="direct-form">
      <p class="card-desc">${S.playbackMode === 'browser'
        ? '输入 http/https 视频直链，或服务端可访问的绝对文件路径（例如 <code>/media/movie.mp4</code>，必须位于容器环境变量 <code>PICKTV_WEBUI_MEDIA_DIRS</code> 指定的目录内）。视频流经服务端签名代理交给当前浏览器本地解码。'
        : '输入 http/https 视频直链，或本机绝对文件路径（例如 <code>/home/me/video.mkv</code>）。将直接交给本机 mpv 原生播放，支持 10bit/HDR。'}</p>
      <label class="field"><span class="field-label">视频地址或本地文件路径</span><input class="input" id="direct-url" type="text" placeholder="https://example.com/video.m3u8 或 /home/me/movie.mkv" autocomplete="off" spellcheck="false"></label>
      <label class="field"><span class="field-label">标题（可选）</span><input class="input" id="direct-title" type="text" placeholder="例如：10bit 测试片" maxlength="120"></label>
      <div class="modal-actions"><button class="btn ghost" data-act="cancel" type="button">取消</button><button class="btn primary" data-act="ok" type="button">${icon('play', 16)} 开始播放</button></div>
      <div class="hint">${icon('info', 14)} 本地文件无法共享到「一起看」房间；房间中仅支持 http/https 直链或点播源影片。</div>
    </div>`,
  });
  const input = modal.body.querySelector('#direct-url');
  const titleInput = modal.body.querySelector('#direct-title');
  const okBtn = modal.body.querySelector('[data-act="ok"]');
  setTimeout(() => input && input.focus(), 60);
  const submit = async () => {
    const url = (input.value || '').trim();
    const title = (titleInput.value || '').trim();
    if (!url) { toast('请输入视频地址或本地文件路径', 'error'); input.focus(); return; }
    okBtn.disabled = true;
    okBtn.innerHTML = '<span class="spinner small"></span> 正在打开…';
    try {
      const state = await post('/api/open', { url, title }, { timeout: 90000 });
      applyPlayerState(state);
      updatePlayerBar();
      modal.close();
      toast('已开始播放', 'success', 1800);
      navigate('#/player');
    } catch (error) {
      toast(error.message || '打开失败', 'error');
      okBtn.disabled = false;
      okBtn.innerHTML = `${icon('play', 16)} 开始播放`;
    }
  };
  okBtn.addEventListener('click', submit);
  input.addEventListener('keydown', (event) => { if (event.key === 'Enter') submit(); });
  modal.body.querySelector('[data-act="cancel"]').addEventListener('click', modal.close);
}

function openConfigCenterModal() {
  if (!hasRunningSource()) { toast('请先添加并启动 .js.md5 点播源', 'info'); return; }
  const modal = openModal({
    title: '配置中心（由当前点播源提供）',
    wide: true,
    className: 'config-modal',
    html: `<div class="config-frame-wrap"><iframe class="config-frame" src="/website" title="配置中心"></iframe></div>
      <div class="modal-actions between">
        <span class="hint">${icon('info', 14)} 配置中心用于登录网盘、填写 Cookie 等，页面与接口通过本地点播源代理加载（/website）。</span>
        <a class="btn ghost small" href="/website" target="_blank" rel="noopener">${icon('external', 15)} 新窗口打开</a>
      </div>`,
  });
  return modal;
}

function openDanmakuModal() {
  const player = S.player || {};
  const media = player.media || {};
  const defaultKeyword = media.vodName || '';
  const modal = openModal({
    title: '手动搜索弹幕',
    wide: true,
    html: `<div class="dm-modal">
      <div class="search-form compact">
        <div class="search-input-wrap">${icon('search', 18)}<input class="input" id="dm-keyword" type="search" placeholder="输入影片名称搜索弹幕" value="${esc(defaultKeyword)}" autocomplete="off"></div>
        <button class="btn primary" id="dm-search-btn" type="button">${icon('search', 15)} 搜索弹幕</button>
        <button class="btn ghost" id="dm-auto-btn" type="button">${icon('spark', 15)} 自动匹配当前影片</button>
      </div>
      <div class="dm-modal-hint muted small">选择一个弹幕作品，再选择对应的集数；加载后会替换当前弹幕，并记住该剧的选择，换集时自动沿用。</div>
      <div id="dm-results" class="dm-results"></div>
    </div>`,
  });
  const input = modal.body.querySelector('#dm-keyword');
  const searchBtn = modal.body.querySelector('#dm-search-btn');
  const autoBtn = modal.body.querySelector('#dm-auto-btn');
  const results = modal.body.querySelector('#dm-results');
  let seq = 0;
  const renderEmpty = (text) => { results.innerHTML = `<div class="dm-empty muted">${esc(text)}</div>`; };
  const doSearch = async () => {
    const keyword = (input.value || '').trim();
    if (!keyword) { toast('请输入要搜索的影片名称', 'info'); input.focus(); return; }
    const my = ++seq;
    results.innerHTML = loadingBlock(`正在搜索「${keyword}」的弹幕…`);
    try {
      const data = await post('/api/danmaku/search', { keyword }, { timeout: 30000 });
      if (my !== seq) return;
      if (!data.items || !data.items.length) { renderEmpty('没有找到匹配的弹幕作品，试试换个关键词或只输入片名。'); return; }
      renderItems(data, keyword, my);
    } catch (error) {
      if (my !== seq) return;
      results.innerHTML = `<div class="error-banner compact"><div class="error-banner-icon">${icon('warning', 18)}</div><div class="error-banner-body"><div class="error-banner-text">${esc(error.message || '搜索失败')}</div></div></div>`;
    }
  };
  const renderItems = (data, keyword, my) => {
    const items = data.items || [];
    results.innerHTML = `<div class="dm-items">${items.map((item, index) => `<div class="dm-item card-lite" data-item-index="${index}">
      <div class="dm-item-cover">${item.cover ? `<img src="${esc(item.cover)}" alt="" loading="lazy" referrerpolicy="no-referrer">` : `<span class="poster-ph">${esc(Array.from(item.name || '弹')[0])}</span>`}</div>
      <div class="dm-item-info">
        <div class="dm-item-name">${esc(item.name || '未命名作品')}</div>
        <div class="dm-item-meta muted small">${item.source ? `来源：${esc(item.source)}` : ''}${item.provider ? ` · ${esc(item.provider)}` : ''}</div>
        <div class="dm-item-actions"><button class="btn ghost small js-dm-episodes" type="button" data-item-index="${index}">${icon('list', 14)} 选择分集</button></div>
      </div>
      <div class="dm-item-episodes" id="dm-eps-${index}"></div>
    </div>`).join('')}</div>`;
    $$('.js-dm-episodes', results).forEach((btn) => {
      btn.addEventListener('click', async () => {
        const idx = Number(btn.dataset.itemIndex);
        const item = items[idx];
        const holder = $(`#dm-eps-${idx}`, results);
        if (!item || !holder) return;
        if (holder.dataset.loaded === '1') { holder.classList.toggle('hidden'); return; }
        btn.disabled = true;
        holder.classList.remove('hidden');
        holder.innerHTML = loadingBlock('正在加载分集…');
        try {
          const res = await post('/api/danmaku/episodes', { animeId: item.id }, { timeout: 20000 });
          if (my !== seq) return;
          const episodes = res.episodes || [];
          item.episodes = episodes;
          holder.dataset.loaded = '1';
          if (!episodes.length) { holder.innerHTML = '<div class="dm-empty muted">该作品没有可用分集</div>'; return; }
          holder.innerHTML = `<div class="dm-episode-grid">${episodes.map((ep, epIndex) => `<button class="episode-btn small-btn js-dm-episode" type="button" data-item-index="${idx}" data-ep-index="${epIndex}" title="${esc(ep.name)}"><span>${esc(ep.name)}</span></button>`).join('')}</div>`;
          $$('.js-dm-episode', holder).forEach((epBtn) => {
            epBtn.addEventListener('click', async () => {
              const ep = episodes[Number(epBtn.dataset.epIndex)];
              if (!ep) return;
              epBtn.disabled = true;
              epBtn.innerHTML = '<span class="spinner small"></span>';
              try {
                const res2 = await post('/api/danmaku/manual', { episodeKey: ep.key, episodes, keyword, item: { id: item.id, name: item.name } }, { timeout: 40000 });
                const state = res2.state || {};
                mergeDanmakuState(state);
                if (state.status === 'loaded') toast(`已加载弹幕：${state.name || ep.name}（${state.count} 条）`, 'success');
                else if (state.status === 'empty') toast('该集没有弹幕', 'info');
                else toast(state.error || '弹幕加载失败', state.status === 'failed' ? 'error' : 'info');
                modal.close();
              } catch (error) {
                toast(error.message || '加载弹幕失败', 'error');
                epBtn.disabled = false;
                epBtn.innerHTML = `<span>${esc(ep.name)}</span>`;
              }
            });
          });
        } catch (error) {
          holder.innerHTML = `<div class="muted small">加载分集失败：${esc(error.message || '')}</div>`;
        } finally {
          btn.disabled = false;
        }
      });
    });
  };
  searchBtn.addEventListener('click', doSearch);
  input.addEventListener('keydown', (event) => { if (event.key === 'Enter') doSearch(); });
  autoBtn.addEventListener('click', async () => {
    if (!S.player || !S.player.media || S.player.media.siteKey === '__direct__') { toast('当前播放的是直链/本地文件，请使用上方搜索选择弹幕', 'info'); return; }
    autoBtn.disabled = true;
    try {
      const res = await post('/api/danmaku/auto', {}, { timeout: 40000 });
      const state = res.state || {};
      mergeDanmakuState(state);
      if (state.status === 'loaded') { toast(`已自动匹配弹幕（${state.count} 条）`, 'success'); modal.close(); }
      else if (state.status === 'empty') toast('没有自动匹配到弹幕，试试手动搜索', 'info');
      else toast(state.error || '自动匹配失败', 'info');
    } catch (error) {
      toast(error.message || '自动匹配失败', 'error');
    } finally {
      autoBtn.disabled = false;
    }
  });
  const looksLikeFile = /\.(mp4|mkv|avi|mov|flv|ts|m3u8|webm|rmvb|wmv)$/i.test(defaultKeyword.trim());
  setTimeout(() => { if (input) input.focus(); if (defaultKeyword && !looksLikeFile) doSearch(); }, 60);
}

// ------------------------------------------------------------------ SSE handlers

function handleSseSource(data) {
  const before = S.source;
  const prevSig = sourceSignature(before);
  const prevRunning = hasRunningSource();
  applySourceState(data);
  const nextSig = sourceSignature(S.source);
  if (!S.bootstrapped) return;
  updateSourceChip();
  if (nextSig === prevSig) return;
  const nowRunning = hasRunningSource();
  const route = S.ui.route.name;
  if (route === 'vod' || route === 'live') {
    const activeChanged = (before.activeId || '') !== (S.source.activeId || '');
    if (nowRunning && (activeChanged || !prevRunning)) {
      resetCatalog('vod');
      resetCatalog('live');
      enterCatalog(route);
    } else {
      if (nowRunning) {
        // e.g. status message changed while running (stage) — only rerender if sites changed
        if ((before.sites || []).length !== (S.source.sites || []).length) {
          resetCatalog('vod');
          resetCatalog('live');
          enterCatalog(route);
        } else {
          renderCatalog(route);
        }
      } else {
        enterCatalog(route);
      }
    }
  } else if (route === 'settings') {
    refreshSettingsSourceCard();
  } else if (route === 'detail') {
    // keep detail; if source became idle, next action will show error
  }
}

function handleSsePlayer(data) {
  if (data) applyPlayerState(data);
  updatePlayerBar();
  if (S.ui.route.name === 'player') {
    if (S.player && S.ui.player.renderedKey && S.ui.player.renderedKey !== mediaIdentity(S.player) && !S.player.media) renderPlayer();
    else updatePlayerDynamic();
  }
  if (S.ui.route.name === 'detail') {
    // update episode active highlight occasionally? skip re-render to avoid flicker; refresh on return
  }
}

function handleSseParty(data) {
  const prev = S.party || {};
  const wasJoined = !!prev.joined;
  S.party = data || S.party;
  updatePartyChip();
  updatePlayerBar();
  if (S.ui.route.name === 'party') updatePartyViewFromEvent();
  if (S.ui.route.name === 'player' && S.ui.player.renderedKey) updatePlayerDynamic();
  if (wasJoined !== !!(S.party && S.party.joined)) {
    // joined/left state changes might affect player page controls; player SSE/poll covers, render when on player
    if (S.ui.route.name === 'player') renderPlayer();
  }
}

function handleSseNotice(data) {
  if (!data) return;
  toast(data.message || '', data.level || 'info');
}

function handleSseSettings(data) {
  if (!data) return;
  const wasExternalEnabled = externalMpvEnabled();
  if (data.settings) {
    S.settings = data.settings;
    applyTheme();
  }
  if (data.mpv) S.mpv = data.mpv;
  if (wasExternalEnabled !== externalMpvEnabled()) {
    // 开关变化：清空自动交接/临时浏览器标记并重建播放页
    S.ui.player.autoExternalToken = '';
    S.ui.player.forceBrowserToken = '';
    S.ui.player.renderedKey = '';
    if (S.ui.route.name === 'player' && S.player && S.player.media) renderPlayer();
  }
}

async function boot() {
  buildShell();
  applyTheme();
  initThemeWatcher();
  $('#view').innerHTML = `<div class="page">${loadingBlock('正在连接 PickTV WebUI…')}</div>`;
  try {
    const data = await get('/state');
    applyBootstrap(data);
    S.bootstrapped = true;
  } catch (error) {
    $('#view').innerHTML = `<div class="page">${emptyState({ iconName: 'warning', title: '无法连接到本地服务', text: error.message || '', actionHtml: '<button class="btn primary js-reload" type="button">重试</button>' })}</div>`;
    const retry = $('.js-reload');
    if (retry) retry.addEventListener('click', () => location.reload());
    return;
  }
  window.addEventListener('hashchange', onHashChange);
  connectEvents({
    connection: (ok) => { S.connected = ok; updateConnIndicator(); },
    bootstrap: (data) => {
      const prevSig = sourceSignature(S.source);
      const prevRunning = hasRunningSource();
      applyBootstrap(data);
      updatePartyChip();
      updateSourceChip();
      updateConnIndicator();
      updatePlayerBar();
      if (S.bootstrapped) {
        const nextSig = sourceSignature(S.source);
        if (nextSig !== prevSig) {
          if ((S.ui.route.name === 'vod' || S.ui.route.name === 'live')) handleSseSourceAfterBootstrap(prevSig, prevRunning);
          else if (S.ui.route.name === 'settings') refreshSettingsSourceCard();
        }
        if (S.ui.route.name === 'player') updatePlayerDynamic();
        if (S.ui.route.name === 'party') updatePartyViewFromEvent();
      }
    },
    source: handleSseSource,
    player: handleSsePlayer,
    party: handleSseParty,
    notice: handleSseNotice,
    settings: handleSseSettings,
    library: () => {
      const route = S.ui.route.name;
      if (route === 'keeps') { S.ui.keeps.items = null; loadKeepsAndRender(); }
      else if (route === 'history') { S.ui.history.items = null; loadHistoryAndRender({ autoSync: false }); }
    },
  });
  if (!location.hash) location.hash = '#/vod';
  onHashChange();
  handleExternalUrlFlags();
}

function handleSseSourceAfterBootstrap(prevSig, prevRunning) {
  // Re-evaluate current catalog view after a reconnect delivered a newer source state.
  const route = S.ui.route.name;
  if (route !== 'vod' && route !== 'live') return;
  if (hasRunningSource() && !prevRunning) {
    resetCatalog('vod'); resetCatalog('live'); enterCatalog(route);
  } else if (!hasRunningSource()) {
    enterCatalog(route);
  } else {
    resetCatalog('vod'); resetCatalog('live'); enterCatalog(route);
  }
}

// WebUI 窗口生命周期：关闭标签页/窗口时断开连接（最小化不会断开）。
let windowWatcher = watchWindow();
window.addEventListener('pagehide', () => { windowWatcher.close(); });
window.addEventListener('pageshow', (event) => {
  if (!event.persisted) return;
  windowWatcher.reconnect();
  if (typeof cancelExternalReturnFinish === 'function') cancelExternalReturnFinish();
  const player = S.player;
  if (player && player.external && player.external.active) finishExternalPlayback({}, { silent: true });
});
// 外置 mpv 播放：本地时钟推进进度、回到页面（visibilitychange）时自动结束外置状态。
setInterval(tickExternalPosition, 500);
wireExternalReturnWatchers();
boot();

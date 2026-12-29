'use strict';
/* 一起看 Web 界面：创建/加入房间、聊天、播控、成员与权限管理 */
const $ = (id) => document.getElementById(id);
const api = location.origin;
const wsUrl = (location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws';
const deviceId = (() => {
  let d = localStorage.getItem('wp_device_id');
  if (!d) { d = 'web-' + Array.from(crypto.getRandomValues(new Uint8Array(12))).map(b => b.toString(16).padStart(2, '0')).join(''); localStorage.setItem('wp_device_id', d); }
  return d;
})();

let state = null; // {code, token, claims, room, participants, playback, hostId, controllerId}
let ws = null;
let wsRetry = 0;
let heartbeatTimer = null;
let progressTimer = null;
let resolveTimer = null;

/* ---------- 基础请求 ---------- */
async function req(method, url, body, token) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers['Authorization'] = 'Bearer ' + token;
  const res = await fetch(api + url, { method, headers, body: body ? JSON.stringify(body) : undefined });
  if (res.status === 204) return null;
  const text = await res.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch (e) { data = null; }
  if (!res.ok) throw new Error((data && data.error && (data.error.message || data.error.code)) || ('HTTP ' + res.status));
  return data;
}

/* ---------- 视图切换 ---------- */
function showHome(msg) {
  leaveRoom(false);
  $('view-home').classList.remove('hidden');
  $('view-room').classList.add('hidden');
  $('header-info').textContent = msg || '';
  $('home-error').textContent = '';
}
function showRoom() {
  $('view-home').classList.add('hidden');
  $('view-room').classList.remove('hidden');
  $('room-code').textContent = state.code;
  $('header-info').textContent = '房间 ' + state.code;
}
function toast(msg) {
  const el = $('toast');
  el.textContent = msg;
  el.classList.remove('hidden');
  clearTimeout(toast._t);
  toast._t = setTimeout(() => el.classList.add('hidden'), 4000);
}
function fmt(ms) {
  if (!ms || ms < 0) ms = 0;
  const s = Math.floor(ms / 1000);
  return Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0');
}

/* ---------- 创建 / 加入 ---------- */
$('create-mode').addEventListener('change', toggleCreateMode);
toggleCreateMode();
function toggleCreateMode() {
  const m = $('create-mode').value;
  $('create-url-fields').classList.toggle('hidden', m !== 'url');
  $('create-site-fields').classList.toggle('hidden', m !== 'site');
}
// 拉取内部站点列表（下拉提示）
fetch(api + '/config').then((r) => r.json()).then((cfg) => {
  const sites = cfg && cfg.video && cfg.video.sites ? cfg.video.sites : [];
  if (sites.length) {
    $('sitekey-list').innerHTML = sites.map((s) => '<option value="' + esc(s.key) + '">' + esc(s.name) + '</option>').join('');
    $('home-hint').textContent = '已发现 PeekPro 内部站点 ' + sites.length + ' 个，可填入站点 key 使用软件内部资源';
  }
}).catch(() => {});

$('btn-create').addEventListener('click', async () => {
  const nickname = $('nickname').value.trim();
  const createKey = $('create-key').value.trim();
  if (!nickname) { $('home-error').textContent = '请填写昵称'; return; }
  const mode = $('create-mode').value;
  const media = {};
  if (mode === 'site') {
    const siteKey = $('create-sitekey').value.trim();
    const vodId = $('create-vodid').value.trim();
    const vodName = $('create-vodname').value.trim();
    if (!siteKey) { $('home-error').textContent = '请填写站点 key（PeekPro 内部站点）'; return; }
    if (!vodId) { $('home-error').textContent = '请填写影片 ID（vodId）'; return; }
    media.siteKey = siteKey;
    media.vodId = vodId;
    if (vodName) media.vodName = vodName;
  } else {
    const url = $('create-url').value.trim();
    const title = $('create-title').value.trim();
    if (!url) { $('home-error').textContent = '请填写媒体 URL'; return; }
    const episodes = [];
    for (const line of $('create-episodes').value.split(/\n+/)) {
      const t = line.trim(); if (!t) continue;
      const parts = t.split('|');
      episodes.push({ name: parts[0].trim(), url: (parts[1] || parts[0]).trim() });
    }
    media.url = url;
    if (title) media.title = title;
    if (episodes.length) { media.episodes = episodes; media.episodeIndex = 0; }
  }
  try {
    const data = await req('POST', '/v1/rooms', {
      createKey, nickname, deviceID: deviceId, media,
      peekproLocal: $('create-peekpro').checked,
    });
    session(data);
    showRoom();
  } catch (e) { $('home-error').textContent = '创建失败: ' + e.message; }
});

$('btn-join').addEventListener('click', async () => {
  const nickname = $('nickname').value.trim();
  const code = $('join-code').value.trim().toUpperCase();
  if (!nickname) { $('home-error').textContent = '请填写昵称'; return; }
  if (code.length !== 6) { $('home-error').textContent = '房间码应为 6 位'; return; }
  try {
    const data = await req('POST', '/v1/rooms/' + code + '/join', { nickname, deviceID: deviceId, peekproLocal: $('join-peekpro').checked });
    session(data);
    showRoom();
  } catch (e) { $('home-error').textContent = '加入失败: ' + e.message; }
});

/* ---------- 会话与状态 ---------- */
function session(data) {
  state = {
    code: data.roomCode, token: data.sessionToken,
    participantId: data.participantId,
    room: data.snapshot ? data.snapshot.room : null,
    participants: data.snapshot ? data.snapshot.participants : [],
    playback: data.snapshot && data.snapshot.room ? data.snapshot.room.playback : null,
    hostId: data.snapshot && data.snapshot.room ? data.snapshot.room.hostId : null,
    controllerId: data.snapshot && data.snapshot.room ? data.snapshot.room.controllerId : null,
  };
  localStorage.setItem('wp_token_' + state.code, JSON.stringify({ token: data.sessionToken, participantId: data.participantId }));
  connectWs();
  startHeartbeat();
  pollResolveStatus();
  renderAll();
}

function refreshRoom() {
  if (!state) return;
  req('GET', '/v1/rooms/' + state.code, null, state.token)
    .then((snap) => {
      state.room = snap.room; state.participants = snap.participants; state.playback = snap.room.playback;
      state.hostId = snap.room.hostId; state.controllerId = snap.room.controllerId;
      renderAll();
    }).catch(() => { /* 忽略瞬时错误 */ });
}

/* ---------- WebSocket ---------- */
function connectWs() {
  try { if (ws) ws.close(); } catch (e) { /* ignore */ }
  ws = new WebSocket(wsUrl);
  ws.onopen = () => {
    wsRetry = 0;
    ws.send(JSON.stringify({ type: 'hello', sessionToken: state.token }));
  };
  ws.onmessage = (ev) => {
    let env;
    try { env = JSON.parse(ev.data); } catch (e) { return; }
    handleEnv(env);
  };
  ws.onclose = () => {
    if (!state) return;
    const delay = Math.min(8000, 500 * Math.pow(2, wsRetry++));
    setTimeout(() => { if (state) connectWs(); }, delay);
  };
  ws.onerror = () => { try { ws.close(); } catch (e) { /* ignore */ } };
}

function handleEnv(env) {
  if (!state || env.roomId !== state.code) return;
  switch (env.type) {
    case 'PLAY':
    case 'PAUSE':
    case 'SEEK':
    case 'SET_SPEED':
    case 'LOAD':
    case 'CHANGE_EPISODE':
    case 'SNAPSHOT':
      state.playback = env.payload;
      renderPlayback();
      break;
    case 'CHAT':
      appendChat(env.payload);
      break;
    case 'PARTICIPANTS':
      state.participants = env.payload || [];
      renderMembers();
      break;
    case 'AUTHORITY':
      if (env.payload) {
        state.hostId = env.payload.hostId;
        state.controllerId = env.payload.controllerId;
      }
      renderMembers(); renderPlayback();
      break;
    case 'CONTROL_REQUEST':
      const who = state.participants.find(p => p.id === env.senderId);
      toast((who ? who.nickname : '成员') + ' 请求播放控制权');
      break;
    case 'ROOM_CLOSED':
      toast('房间已关闭' + (env.payload && env.payload.reason === 'playback_idle' ? '（播放空闲）' : ''));
      showHome();
      break;
  }
}

/* ---------- 心跳 ---------- */
function startHeartbeat() {
  clearInterval(heartbeatTimer);
  heartbeatTimer = setInterval(() => {
    if (!state) return;
    req('POST', '/v1/rooms/' + state.code + '/heartbeat', {}, state.token).catch(() => {});
  }, 15000);
}

/* ---------- 渲染 ---------- */
function renderAll() {
  renderPlayback();
  renderMembers();
  renderChat();
  $('member-count').textContent = state.participants.length;
}

function renderResolveStatus() {
  const el = $('p-resolve');
  if (!el) return;
  if (!state || !state.playback) { el.textContent = ''; return; }
  const media = state.playback.media || {};
  if (media.url) { el.textContent = media.siteKey ? '已解析（直连）' : ''; return; }
  el.textContent = media.siteKey ? '正在用内部站点解析 ' + media.siteKey + ' …' : '';
}
function pollResolveStatus() {
  clearInterval(resolveTimer);
  resolveTimer = setInterval(() => {
    if (!state) return;
    fetch(api + '/peekpro/resolve?room=' + state.code)
      .then((r) => r.json()).then((d) => {
        if (!d) return;
        const el = $('p-resolve');
        if (!el) return;
        if (d.active && d.resolved) el.textContent = d.siteName ? '已用内部站点解析：' + d.siteName : '已解析';
        else if (d.active && d.error) el.textContent = '解析失败：' + d.error;
        else el.textContent = d.siteKey ? '正在解析…' : '';
      }).catch(() => {});
  }, 5000);
}
function renderPlayback() {
  if (!state || !state.playback) return;
  renderResolveStatus();
  const pb = state.playback;
  const media = pb.media || {};
  const episodes = Array.isArray(media.episodes) ? media.episodes : [];
  const idx = typeof media.episodeIndex === 'number' ? media.episodeIndex : 0;
  const ep = episodes[idx];
  $('p-title').textContent = ep ? ep.name : (media.title || media.vodName || '—');
  const playing = pb.playing === true;
  $('p-play').textContent = playing ? '暂停' : '播放';
  const dur = pb.durationMs || 0;
  $('p-time').textContent = fmt(pb.positionMs) + ' / ' + fmt(dur);
  $('p-range').max = Math.max(1000, dur || 1000);
  $('p-meta').textContent = (episodes.length ? '共 ' + episodes.length + ' 集 · ' : '') + (playing ? '播放中' : '已暂停') + ' · ' + (pb.speed || 1) + 'x';
  if (document.activeElement !== $('p-range')) $('p-range').value = dur ? Math.min(1000, Math.round(pb.positionMs / dur * 1000)) : 0;
  if (episodes.length > 1) {
    $('p-prev').disabled = idx <= 0;
    $('p-next').disabled = idx >= episodes.length - 1;
  } else { $('p-prev').disabled = true; $('p-next').disabled = true; }
  $('p-speed').value = String(pb.speed || 1);
}

function renderMembers() {
  const list = $('member-list');
  list.innerHTML = '';
  if (!state) return;
  const isHost = state.participantId === state.hostId;
  for (const p of state.participants) {
    const row = document.createElement('div');
    row.className = 'member';
    const badges = [];
    if (p.id === state.hostId) badges.push('<span class="badge host">房主</span>');
    if (p.id === state.controllerId) badges.push('<span class="badge ctl">同步设备</span>');
    if (p.micBlocked) badges.push('<span class="badge muted">禁麦</span>');
    const me = p.id === state.participantId ? '（我）' : '';
    let ops = '';
    if (isHost && p.id !== state.participantId) {
      ops = '<div class="ops">' +
        (p.canControl ? '<button data-act="deny" data-id="' + p.id + '">收回</button>' : '<button data-act="grant" data-id="' + p.id + '">授权</button>') +
        '<button data-act="ctl" data-id="' + p.id + '">设为同步</button>' +
        '<button data-act="mute" data-id="' + p.id + '">' + (p.micBlocked ? '解麦' : '禁麦') + '</button>' +
        '<button data-act="kick" data-id="' + p.id + '">踢出</button>' +
        '</div>';
    }
    row.innerHTML = '<span class="name">' + esc(p.nickname) + me + '</span>' + badges.join('') + ops;
    list.appendChild(row);
  }
  const meRow = document.createElement('div');
  meRow.style.cssText = 'margin-top:10px;display:flex;gap:8px;flex-wrap:wrap;';
  meRow.innerHTML =
    (isHost ? '<button class="btn small" id="btn-mute-all">全员禁麦</button>' : '') +
    '<button class="btn small" id="btn-close-room">关闭房间</button>' +
    '<button class="btn small" id="btn-request-ctl">请求控制权</button>';
  list.appendChild(meRow);
  bindMemberOps();
}

function bindMemberOps() {
  const isHost = state.participantId === state.hostId;
  document.querySelectorAll('.member .ops button').forEach((btn) => {
    btn.addEventListener('click', async () => {
      const id = btn.dataset.id;
      try {
        if (btn.dataset.act === 'grant') await req('PUT', '/v1/rooms/' + state.code + '/controllers/' + id, { participantId: id }, state.token);
        if (btn.dataset.act === 'deny') await req('DELETE', '/v1/rooms/' + state.code + '/controllers/' + id, { participantId: id }, state.token);
        if (btn.dataset.act === 'ctl') await req('POST', '/v1/rooms/' + state.code + '/controller', { participantId: id }, state.token);
        if (btn.dataset.act === 'mute') {
          const p = state.participants.find(x => x.id === id);
          await req('POST', '/v1/rooms/' + state.code + '/moderation', { participantId: id, action: p && p.micBlocked ? 'allow_mic' : 'block_mic' }, state.token);
        }
        if (btn.dataset.act === 'kick') await req('POST', '/v1/rooms/' + state.code + '/moderation', { participantId: id, action: 'kick' }, state.token);
        refreshRoom();
      } catch (e) { toast('操作失败: ' + e.message); }
    });
  });
  const muteAll = $('btn-mute-all');
  if (muteAll) muteAll.addEventListener('click', async () => {
    try { await req('POST', '/v1/rooms/' + state.code + '/moderation', { action: 'mute_all' }, state.token); refreshRoom(); } catch (e) { toast(e.message); }
  });
  const closeBtn = $('btn-close-room');
  if (closeBtn) closeBtn.addEventListener('click', async () => {
    if (!confirm('确定关闭房间？')) return;
    try { await req('DELETE', '/v1/rooms/' + state.code, {}, state.token); showHome(); } catch (e) { toast(e.message); }
  });
  const reqCtl = $('btn-request-ctl');
  if (reqCtl) reqCtl.addEventListener('click', async () => {
    try { await req('POST', '/v1/rooms/' + state.code + '/controller/request', {}, state.token); toast('已向房主发起请求'); } catch (e) { toast(e.message); }
  });
}

function renderChat() {
  // 聊天已由 appendChat 增量渲染；首次渲染时清空占位
  if (!state._chatInitialized) {
    $('chat-list').innerHTML = '';
    state._chatInitialized = true;
    if (state.room && state.room._messagesLoaded) { /* noop */ }
  }
}
function appendChat(m) {
  if (!state) return;
  const list = $('chat-list');
  const div = document.createElement('div');
  div.className = 'chat-msg' + (m.participantId === state.participantId ? ' me' : '');
  div.innerHTML = '<span class="who">' + esc(m.nickname) + '</span>' + esc(m.text);
  list.appendChild(div);
  list.scrollTop = list.scrollHeight;
}

function esc(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

/* ---------- 播控 ---------- */
function currentMedia() {
  if (!state || !state.playback) return {};
  return state.playback.media || {};
}
function playbackState(overrides) {
  const pb = state.playback || {};
  return Object.assign({ media: currentMedia(), positionMs: pb.positionMs || 0, durationMs: pb.durationMs || 0, playing: pb.playing === true, speed: pb.speed || 1 }, overrides);
}
async function sendPlayback(type, st) {
  try { await req('POST', '/v1/rooms/' + state.code + '/playback', { type, state: st }, state.token); }
  catch (e) { toast('播放操作失败: ' + e.message); }
}
$('p-play').addEventListener('click', () => {
  const playing = state.playback.playing === true;
  sendPlayback(playing ? 'PAUSE' : 'PLAY', playbackState({ playing: !playing }));
});
$('p-seek-back').addEventListener('click', () => {
  const pos = Math.max(0, (state.playback.positionMs || 0) - 10000);
  sendPlayback('SEEK', playbackState({ positionMs: pos }));
});
$('p-seek-fwd').addEventListener('click', () => {
  const pos = (state.playback.positionMs || 0) + 10000;
  sendPlayback('SEEK', playbackState({ positionMs: pos }));
});
$('p-range').addEventListener('change', () => {
  const dur = state.playback.durationMs || 0;
  if (!dur) return;
  const pos = Math.round(Number($('p-range').value) / 1000 * dur);
  sendPlayback('SEEK', playbackState({ positionMs: pos }));
});
$('p-speed').addEventListener('change', () => {
  sendPlayback('SET_SPEED', playbackState({ speed: Number($('p-speed').value) }));
});
$('p-prev').addEventListener('click', () => changeEpisode(-1));
$('p-next').addEventListener('click', () => changeEpisode(1));
function changeEpisode(delta) {
  const media = currentMedia();
  const eps = Array.isArray(media.episodes) ? media.episodes : [];
  if (!eps.length) return;
  const idx = (typeof media.episodeIndex === 'number' ? media.episodeIndex : 0) + delta;
  if (idx < 0 || idx >= eps.length) return;
  const ep = eps[idx];
  sendPlayback('CHANGE_EPISODE', playbackState({
    playing: true, positionMs: 0, durationMs: 0,
    media: Object.assign({}, media, { episodeIndex: idx, currentIndex: idx, episodeName: ep.name, url: ep.url || media.url || '' }),
  }));
}

/* ---------- 聊天 ---------- */
$('btn-chat').addEventListener('click', sendChat);
$('chat-text').addEventListener('keydown', (e) => { if (e.key === 'Enter') sendChat(); });
async function sendChat() {
  const text = $('chat-text').value.trim();
  if (!text) return;
  $('chat-text').value = '';
  try {
    const m = await req('POST', '/v1/rooms/' + state.code + '/chat', { text }, state.token);
    if (m) appendChat(m);
  } catch (e) { toast(e.message); }
}

/* ---------- 离开 ---------- */
$('btn-leave').addEventListener('click', () => { req('POST', '/v1/rooms/' + state.code + '/leave', {}, state.token).catch(() => {}); showHome(); });
function leaveRoom(notifyServer) {
  if (notifyServer && state) req('POST', '/v1/rooms/' + state.code + '/leave', {}, state.token).catch(() => {});
  if (ws) { try { ws.close(); } catch (e) { /* ignore */ } ws = null; }
  clearInterval(heartbeatTimer);
  clearInterval(resolveTimer);
  if (progressTimer) { clearInterval(progressTimer); progressTimer = null; }
  if (state) localStorage.removeItem('wp_token_' + state.code);
  state = null;
  $('chat-list').innerHTML = '';
}

/* 周期性进度推进（本地显示） */
setInterval(() => {
  if (!state || !state.playback || state.playback.playing !== true) return;
  const d = 1000 * (state.playback.speed || 1);
  state.playback.positionMs = (state.playback.positionMs || 0) + d;
  if (document.activeElement !== $('p-range')) renderPlayback();
}, 1000);

/* 初始 */
const saved = location.hash && localStorage.getItem('wp_token_' + location.hash.slice(1).toUpperCase());
if (saved && confirm('恢复上次的房间会话？')) {
  const data = JSON.parse(saved);
  state = { code: location.hash.slice(1).toUpperCase(), token: data.token, participantId: data.participantId, room: null, participants: [], playback: null, hostId: null, controllerId: null };
  showRoom();
  refreshRoom();
  connectWs(); startHeartbeat();
} else {
  showHome(location.hash ? '粘贴的房间码: ' + location.hash.slice(1).toUpperCase() : '');
}